package moe.shizuku.manager.lab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

/**
 * Hardware & Gesture Trigger Service for Full-Page Screen X-Ray.
 *
 * Supports all 7 triggers across Pixel, Samsung, and all Android devices:
 * 1. Back Tap (Z-axis linear-acceleration double knock)
 * 2. Triple Tap (3 rapid screen taps via kernel `getevent -lt`)
 * 3. Volume Up + Power
 * 4. Double Tap Power
 * 5. Double Tap Volume Up
 * 6. Double Tap Volume Down
 * 7. Volume Up + Volume Down
 */
class XrayGestureTriggerService : Service(), SensorEventListener {

    enum class TriggerType(val key: String, val label: String, val usesGetevent: Boolean) {
        BACK_TAP("back_tap", "Back Tap", false),
        TRIPLE_TAP("triple_tap", "Triple Tap", true),
        VOL_UP_POWER("vol_up_power", "Volume Up + Power", true),
        DOUBLE_POWER("double_power", "Double Tap Power", true),
        DOUBLE_VOL_UP("double_vol_up", "Double Tap Volume Up", true),
        DOUBLE_VOL_DOWN("double_vol_down", "Double Tap Volume Down", true),
        VOL_UP_VOL_DOWN("vol_up_vol_down", "Volume Up + Volume Down", true)
    }

    companion object {
        private const val PREF_ENABLED_TRIGGERS = "secret_lab_xray_triggers"
        private const val PREF_FULL_PAGE_MODE = "secret_lab_xray_full_page"
        private const val PREF_CAPTURE_MODE = "secret_lab_xray_capture_mode"
        private const val CHANNEL_ID = "shizuku_xray_trigger_channel"
        private const val NOTIF_ID = 49212
        const val ACTION_SYNC = "moe.shizuku.manager.lab.XRAY_TRIGGER_SYNC"
        const val ACTION_STOP = "moe.shizuku.manager.lab.XRAY_TRIGGER_STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isOverlayOpen: Boolean = false

        fun getEnabledTriggers(): Set<TriggerType> {
            val raw = ShizukuSettings.getPreferences()?.getStringSet(PREF_ENABLED_TRIGGERS, emptySet()).orEmpty()
            return raw.mapNotNull { k -> TriggerType.entries.firstOrNull { it.key == k } }.toSet()
        }

        fun setEnabledTriggers(context: Context, triggers: Set<TriggerType>) {
            val keys = triggers.map { it.key }.toSet()
            ShizukuSettings.getPreferences()?.edit()?.putStringSet(PREF_ENABLED_TRIGGERS, keys)?.apply()
            if (triggers.isEmpty()) {
                stop(context)
            } else {
                syncService(context)
            }
        }

        fun getCaptureMode(): ShizukuSecretLabEngine.XrayCaptureMode {
            val saved = ShizukuSettings.getPreferences()?.getString(PREF_CAPTURE_MODE, null)
            if (saved != null) {
                return runCatching { ShizukuSecretLabEngine.XrayCaptureMode.valueOf(saved) }
                    .getOrDefault(ShizukuSecretLabEngine.XrayCaptureMode.AUTO_SCROLL)
            }
            return if (isFullPageMode()) ShizukuSecretLabEngine.XrayCaptureMode.AUTO_SCROLL
            else ShizukuSecretLabEngine.XrayCaptureMode.VISIBLE_ONLY
        }

        fun setCaptureMode(mode: ShizukuSecretLabEngine.XrayCaptureMode) {
            ShizukuSettings.getPreferences()?.edit()
                ?.putString(PREF_CAPTURE_MODE, mode.name)
                ?.putBoolean(PREF_FULL_PAGE_MODE, mode != ShizukuSecretLabEngine.XrayCaptureMode.VISIBLE_ONLY)
                ?.apply()
        }

        fun isFullPageMode(): Boolean =
            ShizukuSettings.getPreferences()?.getBoolean(PREF_FULL_PAGE_MODE, true) ?: true

        fun setFullPageMode(enabled: Boolean) {
            ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_FULL_PAGE_MODE, enabled)?.apply()
        }

        fun syncService(context: Context) {
            if (getEnabledTriggers().isEmpty()) {
                stop(context)
                return
            }
            val intent = Intent(context, XrayGestureTriggerService::class.java).apply {
                action = ACTION_SYNC
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, XrayGestureTriggerService::class.java)) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isCapturing = AtomicBoolean(false)
    private val alive = AtomicBoolean(true)

    @Volatile
    private var lastTriggerAtMs = 0L

    // Hardware Back-Tap accelerometer state
    private var sensorManager: SensorManager? = null
    private var sensorRegistered = false
    private var usingRawAccel = false
    private val gravity = FloatArray(3)
    private var lastBackImpulseMs = 0L
    private var backTapCount = 0

    // Kernel getevent reader state
    @Volatile
    private var geteventProcess: IRemoteProcess? = null
    @Volatile
    private var geteventThread: Thread? = null

    // Hardware button & touch timestamps
    private var lastPowerDownMs = 0L
    private var lastVolUpDownMs = 0L
    private var lastVolDownDownMs = 0L
    private var volUpPressed = false
    private var volDownPressed = false
    private var powerPressed = false

    private var touchDownAtMs = 0L
    private val recentTapUps = LongArray(3)
    private var tapUpIdx = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        alive.set(true)
        sensorManager = getSystemService(SENSOR_SERVICE) as? SensorManager
        startForegroundSafe()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafe()
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val active = getEnabledTriggers()
        if (active.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        reconfigureListeners(active)
        updateNotification(active)
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        alive.set(false)
        unregisterBackTapSensor()
        stopGeteventStream()
        serviceScope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun startForegroundSafe() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Screen X-Ray Triggers",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Listens for hardware & gesture triggers for Full-Page Screen X-Ray"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
        val notif = buildNotification(getEnabledTriggers())
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }
    }

    private fun buildNotification(triggers: Set<TriggerType>): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ShizukuSecretLabActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val summary = if (triggers.isEmpty()) {
            "Standing by"
        } else {
            triggers.joinToString(" · ") { it.label }
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle("Screen X-Ray Triggers Armed")
            .setContentText(summary)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pi)
            .build()
    }

    private fun updateNotification(triggers: Set<TriggerType>) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIF_ID, buildNotification(triggers)) }
    }

    private fun reconfigureListeners(active: Set<TriggerType>) {
        if (TriggerType.BACK_TAP in active) {
            registerBackTapSensor()
        } else {
            unregisterBackTapSensor()
        }

        if (active.any { it.usesGetevent }) {
            ensureGeteventStreamRunning()
        } else {
            stopGeteventStream()
        }
    }

    // --- 1. Hardware Back-Tap (Z-Axis Double-Knock Impulse Detector) ---

    private fun registerBackTapSensor() {
        if (sensorRegistered) return
        val sm = sensorManager ?: return
        val linear = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val target = linear ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        usingRawAccel = (linear == null)
        sensorRegistered = sm.registerListener(this, target, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun unregisterBackTapSensor() {
        if (!sensorRegistered) return
        runCatching { sensorManager?.unregisterListener(this) }
        sensorRegistered = false
        backTapCount = 0
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || !alive.get()) return
        if (TriggerType.BACK_TAP !in getEnabledTriggers()) return
        if (!isScreenInteractive()) return

        val ax: Float
        val ay: Float
        val az: Float
        if (usingRawAccel) {
            val alpha = 0.82f
            gravity[0] = alpha * gravity[0] + (1f - alpha) * event.values[0]
            gravity[1] = alpha * gravity[1] + (1f - alpha) * event.values[1]
            gravity[2] = alpha * gravity[2] + (1f - alpha) * event.values[2]
            ax = event.values[0] - gravity[0]
            ay = event.values[1] - gravity[1]
            az = event.values[2] - gravity[2]
        } else {
            ax = event.values[0]
            ay = event.values[1]
            az = event.values[2]
        }

        val absZ = abs(az)
        val maxHoriz = max(abs(ax), abs(ay))
        // Sharp back knock spikes predominantly along the Z axis (perpendicular to phone back)
        if (absZ >= 6.8f && absZ > maxHoriz * 1.15f) {
            val now = SystemClock.uptimeMillis()
            val dt = now - lastBackImpulseMs
            if (dt < 95L) return // debounce ringing of the same knock
            if (dt in 120L..560L && backTapCount == 1) {
                backTapCount = 0
                lastBackImpulseMs = now
                fireXrayCapture(TriggerType.BACK_TAP)
            } else {
                backTapCount = 1
                lastBackImpulseMs = now
            }
        }
    }

    // --- 2. Kernel Input Stream (`getevent -lt`) via Shizuku Binder ---

    private fun ensureGeteventStreamRunning() {
        val existing = geteventThread
        if (existing != null && existing.isAlive) return

        val t = Thread({
            var retryDelayMs = 2500L
            while (alive.get() && getEnabledTriggers().any { it.usesGetevent }) {
                if (!ShizukuShell.isAvailable()) {
                    SystemClock.sleep(retryDelayMs)
                    retryDelayMs = (retryDelayMs + 1500L).coerceAtMost(8000L)
                    continue
                }
                retryDelayMs = 2500L
                val binder = Shizuku.getBinder()
                if (binder == null || !binder.pingBinder()) {
                    SystemClock.sleep(2500L)
                    continue
                }

                var proc: IRemoteProcess? = null
                var inPfd: ParcelFileDescriptor? = null
                try {
                    val svc = IShizukuService.Stub.asInterface(binder)
                    proc = svc.newProcess(arrayOf("getevent", "-lt"), null, null)
                    geteventProcess = proc
                    inPfd = proc?.inputStream
                    if (proc == null || inPfd == null) {
                        SystemClock.sleep(3000L)
                        continue
                    }

                    ParcelFileDescriptor.AutoCloseInputStream(inPfd).use { ins ->
                        BufferedReader(InputStreamReader(ins)).use { reader ->
                            while (alive.get()) {
                                val line = reader.readLine() ?: break
                                handleGeteventLine(line)
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // Process interrupted or binder restarted; reconnect loop handles it cleanly
                } finally {
                    if (geteventProcess === proc) geteventProcess = null
                    runCatching { proc?.destroy() }
                    runCatching { inPfd?.close() }
                }
                if (alive.get()) SystemClock.sleep(2000L)
            }
        }, "ShizukuXrayGetevent").apply {
            isDaemon = true
            start()
        }
        geteventThread = t
    }

    private fun stopGeteventStream() {
        val proc = geteventProcess
        geteventProcess = null
        runCatching { proc?.destroy() }
        geteventThread?.interrupt()
        geteventThread = null
    }

    private fun handleGeteventLine(line: String) {
        if (!isScreenInteractive()) return
        val enabled = getEnabledTriggers()
        if (enabled.isEmpty()) return

        val now = SystemClock.uptimeMillis()

        when {
            line.contains("KEY_VOLUMEUP") -> {
                if (line.contains("DOWN")) {
                    volUpPressed = true
                    val prevUp = lastVolUpDownMs
                    lastVolUpDownMs = now

                    // Combo: Volume Up + Power
                    if (TriggerType.VOL_UP_POWER in enabled &&
                        (powerPressed || (now - lastPowerDownMs) in 0L..360L)
                    ) {
                        lastPowerDownMs = 0L
                        lastVolUpDownMs = 0L
                        fireXrayCapture(TriggerType.VOL_UP_POWER)
                        return
                    }
                    // Combo: Volume Up + Volume Down
                    if (TriggerType.VOL_UP_VOL_DOWN in enabled &&
                        (volDownPressed || (now - lastVolDownDownMs) in 0L..360L)
                    ) {
                        lastVolDownDownMs = 0L
                        lastVolUpDownMs = 0L
                        fireXrayCapture(TriggerType.VOL_UP_VOL_DOWN)
                        return
                    }
                    // Double Tap Volume Up
                    if (TriggerType.DOUBLE_VOL_UP in enabled && (now - prevUp) in 65L..460L) {
                        lastVolUpDownMs = 0L
                        fireXrayCapture(TriggerType.DOUBLE_VOL_UP)
                    }
                } else if (line.contains("UP")) {
                    volUpPressed = false
                }
            }

            line.contains("KEY_VOLUMEDOWN") -> {
                if (line.contains("DOWN")) {
                    volDownPressed = true
                    val prevDown = lastVolDownDownMs
                    lastVolDownDownMs = now

                    // Combo: Volume Up + Volume Down
                    if (TriggerType.VOL_UP_VOL_DOWN in enabled &&
                        (volUpPressed || (now - lastVolUpDownMs) in 0L..360L)
                    ) {
                        lastVolUpDownMs = 0L
                        lastVolDownDownMs = 0L
                        fireXrayCapture(TriggerType.VOL_UP_VOL_DOWN)
                        return
                    }
                    // Double Tap Volume Down
                    if (TriggerType.DOUBLE_VOL_DOWN in enabled && (now - prevDown) in 65L..460L) {
                        lastVolDownDownMs = 0L
                        fireXrayCapture(TriggerType.DOUBLE_VOL_DOWN)
                    }
                } else if (line.contains("UP")) {
                    volDownPressed = false
                }
            }

            line.contains("KEY_POWER") -> {
                if (line.contains("DOWN")) {
                    powerPressed = true
                    val prevPow = lastPowerDownMs
                    lastPowerDownMs = now

                    // Combo: Volume Up + Power
                    if (TriggerType.VOL_UP_POWER in enabled &&
                        (volUpPressed || (now - lastVolUpDownMs) in 0L..360L)
                    ) {
                        lastVolUpDownMs = 0L
                        lastPowerDownMs = 0L
                        fireXrayCapture(TriggerType.VOL_UP_POWER)
                        return
                    }
                    // Double Tap Power
                    if (TriggerType.DOUBLE_POWER in enabled && (now - prevPow) in 65L..500L) {
                        lastPowerDownMs = 0L
                        fireXrayCapture(TriggerType.DOUBLE_POWER)
                    }
                } else if (line.contains("UP")) {
                    powerPressed = false
                }
            }

            line.contains("BTN_TOUCH") -> {
                if (TriggerType.TRIPLE_TAP !in enabled) return
                if (line.contains("DOWN")) {
                    touchDownAtMs = now
                } else if (line.contains("UP")) {
                    val holdMs = now - touchDownAtMs
                    // Only count crisp taps (< 240ms), ignore swipes & long-presses
                    if (holdMs in 10L..240L) {
                        recentTapUps[tapUpIdx] = now
                        tapUpIdx = (tapUpIdx + 1) % 3
                        val oldest = recentTapUps[tapUpIdx]
                        if (oldest > 0L && (now - oldest) in 120L..740L) {
                            recentTapUps.fill(0L)
                            fireXrayCapture(TriggerType.TRIPLE_TAP)
                        }
                    }
                }
            }
        }
    }

    private fun isScreenInteractive(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    private fun fireXrayCapture(trigger: TriggerType) {
        val now = SystemClock.uptimeMillis()
        if (isOverlayOpen) return
        if (now - lastTriggerAtMs < 3500L) return
        if (!isCapturing.compareAndSet(false, true)) return
        lastTriggerAtMs = now

        vibrateConfirm()
        val mode = getCaptureMode()
        mainHandler.post {
            Toast.makeText(
                applicationContext,
                "X-Ray (${trigger.label}) · ${mode.shortLabel} capture…",
                Toast.LENGTH_SHORT
            ).show()
        }

        serviceScope.launch {
            try {
                // Brief 180ms settle so volume/power button HUD settles cleanly
                kotlinx.coroutines.delay(180L)
                val result = ShizukuSecretLabEngine.captureScreenXrayWithMode(
                    delaySeconds = 0,
                    mode = mode,
                    maxScrollPages = 16
                )
                mainHandler.post {
                    if (result.extractedTexts.isEmpty()) {
                        Toast.makeText(applicationContext, result.rawTreeSummary, Toast.LENGTH_LONG).show()
                    } else {
                        val intent = Intent(applicationContext, XrayResultOverlayActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra(XrayResultOverlayActivity.EXTRA_TRIGGER_LABEL, trigger.label)
                        }
                        runCatching { startActivity(intent) }
                    }
                }
            } finally {
                isCapturing.set(false)
            }
        }
    }

    private fun vibrateConfirm() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 28, 45, 36), intArrayOf(0, 160, 0, 220), -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(longArrayOf(0, 28, 45, 36), -1)
            }
        }
    }
}

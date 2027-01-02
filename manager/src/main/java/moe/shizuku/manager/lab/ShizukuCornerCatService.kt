package moe.shizuku.manager.lab

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Region
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withSave
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.ThemeHelper
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Optional Shizuku Cat Easter Egg overlay service.
 */
class ShizukuCornerCatService : Service() {

    companion object {
        private const val PREF_CORNER_CAT_ENABLED = "secret_lab_corner_cat_enabled"
        private const val PREF_CORNER_CAT_MUTED = "secret_lab_corner_cat_muted"
        private const val CHANNEL_ID = "shizuku_corner_cat_channel"
        private const val NOTIF_ID = 49208
        const val ACTION_START = "moe.shizuku.manager.lab.CORNER_CAT_START"
        const val ACTION_PEEK_NOW = "moe.shizuku.manager.lab.CORNER_CAT_PEEK_NOW"
        const val ACTION_STOP = "moe.shizuku.manager.lab.CORNER_CAT_STOP"

        private const val MIN_DELAY_MS = 5L * 60_000L
        private const val MAX_DELAY_MS = 10L * 60_000L
        private const val OVERLAY_SIZE_DP = 168
        private const val OVERLAY_MIN_DP = 148f
        private const val OVERLAY_MAX_DP = 210f

        // Exact boot-splash cat geometry (0..100 corner frame space)
        private const val LEFT_EYE_X = 14.0f
        private const val LEFT_EYE_Y = 60.6f
        private const val RIGHT_EYE_X = 39.7f
        private const val RIGHT_EYE_Y = 72.7f
        private const val EYE_RADIUS = 3.05f
        private const val MOUTH_U = (LEFT_EYE_X + RIGHT_EYE_X) * 0.5f - 0.441f * 6.8f
        private const val MOUTH_V = (LEFT_EYE_Y + RIGHT_EYE_Y) * 0.5f + 0.897f * 6.8f

        private val HEAD_TILT_DEG = Math.toDegrees(
            atan2((RIGHT_EYE_Y - LEFT_EYE_Y).toDouble(), (RIGHT_EYE_X - LEFT_EYE_X).toDouble())
        ).toFloat()

        @Volatile
        var isRunning: Boolean = false
            private set

        fun isEnabled(): Boolean =
            ShizukuSettings.getPreferences()?.getBoolean(PREF_CORNER_CAT_ENABLED, false) ?: false

        fun setEnabled(enabled: Boolean) {
            ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_CORNER_CAT_ENABLED, enabled)?.apply()
        }

        fun isMeowMuted(): Boolean =
            ShizukuSettings.getPreferences()?.getBoolean(PREF_CORNER_CAT_MUTED, false) ?: false

        fun setMeowMuted(muted: Boolean) {
            ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_CORNER_CAT_MUTED, muted)?.apply()
        }

        fun start(context: Context, peekImmediately: Boolean = false) {
            if (!Settings.canDrawOverlays(context)) return
            setEnabled(true)
            val intent = Intent(context, ShizukuCornerCatService::class.java).apply {
                action = if (peekImmediately) ACTION_PEEK_NOW else ACTION_START
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun peekNow(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, ShizukuCornerCatService::class.java).apply {
                action = ACTION_PEEK_NOW
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            setEnabled(false)
            runCatching { context.stopService(Intent(context, ShizukuCornerCatService::class.java)) }
        }
    }

    private enum class ScreenCorner(val mirrorX: Boolean, val mirrorY: Boolean) {
        BOTTOM_LEFT(false, false),
        BOTTOM_RIGHT(true, false),
        TOP_LEFT(false, true),
        TOP_RIGHT(true, true)
    }

    private lateinit var wm: WindowManager
    private var displayManager: DisplayManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeOverlayView: CornerPeekCatView? = null
    private var activeLayoutParams: WindowManager.LayoutParams? = null
    private var activeCorner: ScreenCorner = ScreenCorner.BOTTOM_LEFT
    private var activeScreenW: Int = 0
    private var activeScreenH: Int = 0
    private var isPeeking = false
    private val audioLock = Any()
    private var activeAudioTrack: AudioTrack? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            // Adaptive 120Hz LTPO displays fire onDisplayChanged on every single screen tap.
            // Ignore refresh-rate/brightness ticks completely; only re-anchor if physical
            // screen dimensions actually changed (rotation or foldable fold/unfold).
            if (!isPeeking) return
            mainHandler.post { repositionOverlayIfDisplayResized() }
        }
    }

    private val scheduledPeekRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!isEnabled() || !Settings.canDrawOverlays(this@ShizukuCornerCatService)) return
            val pm = getSystemService(POWER_SERVICE) as? PowerManager
            if (pm != null && !pm.isInteractive) {
                // Screen is off — retry smoothly in 45s instead of wasting a peek
                mainHandler.postDelayed(this, 45_000L)
                return
            }
            showCornerPeek()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isPeeking) {
            repositionOverlayIfDisplayResized()
        }
    }

    private fun repositionOverlayIfDisplayResized() {
        val view = activeOverlayView ?: return
        val lp = activeLayoutParams ?: return
        val (newW, newH) = getPhysicalDisplaySize()
        if (newW == activeScreenW && newH == activeScreenH) return

        activeScreenW = newW
        activeScreenH = newH
        val density = resources.displayMetrics.density
        val minSide = min(newW, newH).toFloat()
        val responsivePx = (minSide * 0.40f)
            .coerceIn(OVERLAY_MIN_DP * density, OVERLAY_MAX_DP * density)
        val sizePx = responsivePx.toInt().coerceAtLeast((OVERLAY_SIZE_DP * density).toInt().coerceAtMost(minSide.toInt()))
        lp.width = sizePx
        lp.height = sizePx
        lp.x = if (activeCorner.mirrorX) (newW - sizePx).coerceAtLeast(0) else 0
        lp.y = if (activeCorner.mirrorY) 0 else (newH - sizePx).coerceAtLeast(0)
        runCatching { wm.updateViewLayout(view, lp) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        displayManager = getSystemService(DISPLAY_SERVICE) as? DisplayManager
        runCatching { displayManager?.registerDisplayListener(displayListener, mainHandler) }
        isRunning = true
        startForegroundSafe()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafe()
        when (intent?.action) {
            ACTION_STOP -> {
                removeActiveOverlay()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PEEK_NOW -> {
                mainHandler.removeCallbacks(scheduledPeekRunnable)
                if (Settings.canDrawOverlays(this)) {
                    showCornerPeek()
                }
            }
            else -> {
                scheduleNextPeek()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        mainHandler.removeCallbacksAndMessages(null)
        removeActiveOverlay()
        releaseActiveAudioTrack()
        super.onDestroy()
    }

    private fun releaseActiveAudioTrack() {
        val old = synchronized(audioLock) { activeAudioTrack.also { activeAudioTrack = null } }
        if (old != null) {
            runCatching { if (old.playState == AudioTrack.PLAYSTATE_PLAYING) old.stop() }
            runCatching { old.release() }
        }
    }

    private fun startForegroundSafe() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Shizuku Cat",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Optional Shizuku Cat companion"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ShizukuSecretLabActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle("Shizuku Cat")
            .setContentText("Active")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pi)
            .build()

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }
    }

    private fun scheduleNextPeek() {
        mainHandler.removeCallbacks(scheduledPeekRunnable)
        if (!isEnabled()) return
        val delayMs = Random.nextLong(MIN_DELAY_MS, MAX_DELAY_MS + 1L)
        mainHandler.postDelayed(scheduledPeekRunnable, delayMs)
    }

    /**
     * Resolves the TRUE physical display bounds (ignoring status bar, gesture pill,
     * 3-button nav bar, Samsung edge bar, and foldable taskbar) across Pixel, Samsung,
     * and foldable devices (folded cover display or unfolded inner display).
     */
    private fun getPhysicalDisplaySize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val pt = android.graphics.Point()
        @Suppress("DEPRECATION")
        runCatching { wm.defaultDisplay?.getRealSize(pt) }
        return if (pt.x > 0 && pt.y > 0) {
            pt.x to pt.y
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun showCornerPeek() {
        if (!Settings.canDrawOverlays(this)) return
        removeActiveOverlay()

        val corner = ScreenCorner.entries[Random.nextInt(ScreenCorner.entries.size)]
        val density = resources.displayMetrics.density
        val (screenW, screenH) = getPhysicalDisplaySize()
        // Scale proportionally for compact phones, Pixel Pro XL, Samsung Ultra, and unfolded foldables
        val minSide = min(screenW, screenH).toFloat()
        val responsivePx = (minSide * 0.42f)
            .coerceIn(OVERLAY_MIN_DP * density, OVERLAY_MAX_DP * density)
        val sizePx = responsivePx.toInt().coerceAtLeast((OVERLAY_SIZE_DP * density).toInt().coerceAtMost(minSide.toInt()))

        val accentColor = resolveThemeGlowColor()
        val catView = runCatching {
            CornerPeekCatView(
                context = this,
                corner = corner,
                glowTintColor = accentColor,
                onMeow = { playMeowAudioAsync() },
                onPetted = {
                    playPurrAudioAsync()
                    playPurrHaptics()
                },
                onFinished = {
                    removeActiveOverlay()
                    scheduleNextPeek()
                }
            )
        }.getOrNull() ?: run {
            scheduleNextPeek()
            return
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // Anchor via absolute physical top-left coordinates so Pixel gesture pill, Samsung
        // 3-button/gesture nav bar, status bar, and foldable taskbars NEVER clip or lift the cat.
        val posX = if (corner.mirrorX) (screenW - sizePx).coerceAtLeast(0) else 0
        val posY = if (corner.mirrorY) 0 else (screenH - sizePx).coerceAtLeast(0)

        val lp = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = posX
            y = posY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Zero inset fitting: sit literally flush at the physical screen edge behind/over
                // navigation bars, gesture pills, foldable taskbars, and display cutouts.
                fitInsetsTypes = 0
                fitInsetsSides = 0
                isFitInsetsIgnoringVisibility = true
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val added = runCatching {
            wm.addView(catView, lp)
            true
        }.getOrDefault(false)
        if (!added) {
            scheduleNextPeek()
            return
        }

        activeOverlayView = catView
        activeLayoutParams = lp
        activeCorner = corner
        activeScreenW = screenW
        activeScreenH = screenH
        isPeeking = true
        catView.startPeekAnimation()
    }

    private fun resolveThemeGlowColor(): Int {
        return runCatching {
            val base = ThemeHelper.getBootEmblemColors(this).getOrElse(0) { 0xFF6B7AE8.toInt() }
            ColorUtils.blendARGB(base, Color.WHITE, 0.45f)
        }.getOrDefault(0xFFDCE4FF.toInt())
    }

    private fun removeActiveOverlay() {
        isPeeking = false
        activeLayoutParams = null
        val v = activeOverlayView
        activeOverlayView = null
        if (v != null) {
            v.cancelAnimations()
            runCatching { wm.removeViewImmediate(v) }
        }
    }

    /**
     * Exact boot-splash glowing cat vector view (no hexagon, no circle, no text)
     * with pure BLACK eyes/mouth, double blink, meow, final blink, exact 1s pause,
     * and interactive pet-to-purr happy closed eyes.
     */
    @SuppressLint("ViewConstructor")
    private class CornerPeekCatView(
        context: Context,
        private val corner: ScreenCorner,
        glowTintColor: Int,
        private val onMeow: () -> Unit,
        private val onPetted: () -> Unit,
        private val onFinished: () -> Unit
    ) : View(context) {

        // Timeline (ms): snappy boot-style peek -> blink 1 -> blink 2 -> meow -> final blink -> 1.0s pause -> crisp pop-back down into corner
        private val ENTER_START = 0f
        private val ENTER_END = 400f
        private val BLINK1_START = 450f
        private val BLINK1_END = 610f
        private val BLINK2_START = 690f
        private val BLINK2_END = 850f
        private val MEOW_START = 900f
        private val MEOW_END = 1350f
        private val BLINK3_START = 1430f
        private val BLINK3_END = 1590f
        // Exactly 1 second (1000ms) pause after the final blink finishes, then 440ms solid sink into corner
        private val EXIT_START = 2590f
        private val EXIT_END = 3030f

        private val PET_HOLD_MS = 1050f
        private val PET_EXIT_MS = 440f

        private val overshoot = OvershootInterpolator(1.35f)
        private val decelerate = DecelerateInterpolator(1.6f)
        private val accelerate = AccelerateInterpolator(1.45f)

        private val catPath = Path()
        private val ovalRect = RectF()

        private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ColorUtils.setAlphaComponent(glowTintColor, 215)
            maskFilter = BlurMaskFilter(11f, BlurMaskFilter.Blur.OUTER)
        }

        private val innerWhiteGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(175, 255, 255, 255)
            maskFilter = BlurMaskFilter(5f, BlurMaskFilter.Blur.OUTER)
        }

        private val catFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }

        // Pure BLACK (#000000) eyes & mouth
        private val faceBlackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.BLACK
        }

        // Driven strictly by Choreographer (postOnAnimation) + wall-clock SystemClock.uptimeMillis()
        // so Samsung / Android animator_duration_scale (0.5x or 0x) can NEVER cut off the exit animation!
        private var animRunning = false
        private var startUptimeMs = 0L
        private var petStartUptimeMs = 0L
        private var elapsedMs = 0f
        private var hasPlayedMeow = false
        private var isPetted = false
        private var petElapsedMs = 0f
        private var finishedNotified = false

        private val frameTicker: Runnable = object : Runnable {
            override fun run() {
                if (!animRunning) return
                val now = SystemClock.uptimeMillis()
                if (isPetted) {
                    val totalPetMs = PET_HOLD_MS + PET_EXIT_MS
                    petElapsedMs = (now - petStartUptimeMs).toFloat().coerceAtMost(totalPetMs)
                    invalidate()
                    if (petElapsedMs >= totalPetMs) {
                        animRunning = false
                        postOnAnimation { notifyFinishedOnce() }
                    } else {
                        postOnAnimation(this)
                    }
                } else {
                    elapsedMs = (now - startUptimeMs).toFloat().coerceAtMost(EXIT_END)
                    if (!hasPlayedMeow && elapsedMs >= MEOW_START) {
                        hasPlayedMeow = true
                        onMeow()
                    }
                    invalidate()
                    if (elapsedMs >= EXIT_END) {
                        animRunning = false
                        postOnAnimation { notifyFinishedOnce() }
                    } else {
                        postOnAnimation(this)
                    }
                }
            }
        }

        private val catHitRegion = Region()
        private val drawMatrix = Matrix()
        private val invMatrix = Matrix()
        private val touchPt = FloatArray(2)

        init {
            // Software layer guarantees crisp BlurMaskFilter glow across all Android GPUs
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            isClickable = true
            isFocusable = false
            buildBootSplashCatPath()
        }

        private fun buildBootSplashCatPath() {
            // Extended hidden flush-edge bleed (-14, 118) so the cat body NEVER detaches from
            // the physical bezel during overshoot, head tilt, or bob on any display aspect ratio.
            catPath.reset()
            catPath.moveTo(-14f, 118f)
            catPath.lineTo(-14f, 48.6f)
            catPath.lineTo(-2f, 48.6f)
            catPath.cubicTo(0.0f, 47.4f, 2.2f, 46.2f, 4.2f, 45.2f)
            catPath.cubicTo(4.8f, 39.2f, 8.8f, 32.8f, 13.2f, 31.4f)
            catPath.cubicTo(17.8f, 32.6f, 23.2f, 39.2f, 26.6f, 45.6f)
            catPath.cubicTo(33.8f, 46.4f, 40.8f, 49.0f, 45.8f, 53.8f)
            catPath.cubicTo(51.4f, 52.6f, 58.0f, 52.8f, 63.4f, 54.8f)
            catPath.cubicTo(63.0f, 60.4f, 60.4f, 66.8f, 56.5f, 71.6f)
            catPath.cubicTo(57.6f, 81.2f, 55.8f, 92.2f, 48.8f, 104f)
            catPath.lineTo(44.0f, 118f)
            catPath.close()
            catHitRegion.setPath(catPath, Region(-20, 0, 110, 125))
        }

        fun startPeekAnimation() {
            cancelAnimations()
            elapsedMs = 0f
            petElapsedMs = 0f
            hasPlayedMeow = false
            isPetted = false
            finishedNotified = false
            startUptimeMs = SystemClock.uptimeMillis()
            animRunning = true
            invalidate()
            postOnAnimation(frameTicker)
        }

        fun cancelAnimations() {
            animRunning = false
            removeCallbacks(frameTicker)
        }

        private fun notifyFinishedOnce() {
            if (!finishedNotified) {
                finishedNotified = true
                onFinished()
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_OUTSIDE) return false
            if (event.action == MotionEvent.ACTION_DOWN) {
                if (!isPetted && elapsedMs < EXIT_START && drawMatrix.invert(invMatrix)) {
                    touchPt[0] = event.x
                    touchPt[1] = event.y
                    invMatrix.mapPoints(touchPt)
                    if (catHitRegion.contains(touchPt[0].toInt(), touchPt[1].toInt())) {
                        triggerPetReaction()
                        return true
                    }
                }
            }
            return false
        }

        private fun triggerPetReaction() {
            if (isPetted) return
            isPetted = true
            petElapsedMs = 0f
            petStartUptimeMs = SystemClock.uptimeMillis()
            performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            onPetted()
            if (!animRunning) {
                animRunning = true
                postOnAnimation(frameTicker)
            }
            invalidate()
        }

        private fun progress(start: Float, end: Float): Float {
            if (elapsedMs <= start) return 0f
            if (elapsedMs >= end) return 1f
            return (elapsedMs - start) / (end - start)
        }

        private fun blinkEyeScaleY(start: Float, end: Float): Float {
            val p = progress(start, end)
            if (p <= 0f || p >= 1f) return 1f
            val closeAmt = sin(p * Math.PI).toFloat()
            return 1f - 0.92f * closeAmt
        }

        /**
         * Crisp pop-back-down curve: tiny upward anticipation pop (0..0.18),
         * then smooth solid plunge straight back down into the corner (0.18..1.0).
         */
        private fun computeSinkBackOffset(exitP: Float): Pair<Float, Float> {
            if (exitP <= 0f) return 0f to 0f
            return if (exitP < 0.18f) {
                val p = exitP / 0.18f
                val lift = sin(p * Math.PI).toFloat()
                (1.4f * lift) to (-2.8f * lift)
            } else {
                val p = ((exitP - 0.18f) / 0.82f).coerceIn(0f, 1f)
                val ease = accelerate.getInterpolation(p)
                (-38f * ease) to (96f * ease)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val unitScale = min(w, h) / 100f

            // Compute slide-in / idle / pet-nuzzle / solid pop-back-down transforms
            val catTx: Float
            val catTy: Float
            val catScale: Float
            val headTilt: Float
            val meowWave: Float

            if (isPetted) {
                val exitP = ((petElapsedMs - PET_HOLD_MS) / PET_EXIT_MS).coerceIn(0f, 1f)
                val (sinkX, sinkY) = computeSinkBackOffset(exitP)
                val purrNuzzle = sin((petElapsedMs / 240f) * PI).toFloat() * (1f - exitP)
                catTx = sinkX
                catTy = sinkY + purrNuzzle * 1.4f
                catScale = (1f + 0.055f * sin((petElapsedMs / PET_HOLD_MS).coerceIn(0f, 1f) * PI).toFloat()) * (1f - 0.16f * exitP)
                headTilt = purrNuzzle * 2.8f
                meowWave = 0f
            } else {
                val enterRaw = progress(ENTER_START, ENTER_END)
                val enterSlide = decelerate.getInterpolation(enterRaw)
                val enterEase = overshoot.getInterpolation(enterRaw)
                val exitRaw = progress(EXIT_START, EXIT_END)
                val (sinkX, sinkY) = computeSinkBackOffset(exitRaw)

                val meowP = progress(MEOW_START, MEOW_END)
                meowWave = if (meowP in 0f..1f && elapsedMs >= MEOW_START && elapsedMs <= MEOW_END) {
                    sin(meowP * PI).toFloat().coerceAtLeast(0f)
                } else 0f

                val headBobY = if (enterRaw >= 1f && exitRaw <= 0f) {
                    -1.2f * meowWave + 0.5f * sin((elapsedMs / 480f) * PI).toFloat()
                } else 0f

                catTx = (1f - enterSlide) * (-34f) + sinkX
                catTy = (1f - enterSlide) * 90f + sinkY + headBobY
                catScale = (0.84f + 0.16f * enterEase) * (1f - 0.16f * exitRaw)
                headTilt = -1.8f * meowWave
            }

            val alphaFactor = 1f

            // Record the exact view-to-cat transform matrix for pixel-accurate silhouette hit-testing
            drawMatrix.reset()
            if (corner.mirrorX || corner.mirrorY) {
                drawMatrix.preScale(
                    if (corner.mirrorX) -1f else 1f,
                    if (corner.mirrorY) -1f else 1f,
                    w * 0.5f,
                    h * 0.5f
                )
            }
            drawMatrix.preScale(unitScale, unitScale)
            drawMatrix.preTranslate(catTx, catTy)
            drawMatrix.preTranslate(0f, 100f)
            drawMatrix.preScale(catScale, catScale)
            drawMatrix.preRotate(headTilt)
            drawMatrix.preTranslate(0f, -100f)

            canvas.withSave {
                canvas.concat(drawMatrix)

                // Soft luminous double-layer outer glow around the cat silhouette
                outerGlowPaint.alpha = (210f * alphaFactor).toInt().coerceIn(0, 255)
                canvas.drawPath(catPath, outerGlowPaint)

                innerWhiteGlowPaint.alpha = (180f * alphaFactor).toInt().coerceIn(0, 255)
                canvas.drawPath(catPath, innerWhiteGlowPaint)

                // Pure white boot-splash cat body (no circle, no hexagon!)
                catFillPaint.alpha = (255f * alphaFactor).toInt().coerceIn(0, 255)
                canvas.drawPath(catPath, catFillPaint)

                if (isPetted) {
                    // Exact boot-splash blink-state eye closing animation (smoothly squashes into closed blink line, NOT arches!)
                    val closeProgress = (petElapsedMs / 130f).coerceIn(0f, 1f)
                    val petBlinkScaleY = 1f - 0.92f * decelerate.getInterpolation(closeProgress)
                    faceBlackPaint.alpha = (255f * alphaFactor).toInt().coerceIn(0, 255)
                    drawCatEye(canvas, LEFT_EYE_X, LEFT_EYE_Y, petBlinkScaleY)
                    drawCatEye(canvas, RIGHT_EYE_X, RIGHT_EYE_Y, petBlinkScaleY)
                } else {
                    val eyeScaleY = min(
                        min(
                            blinkEyeScaleY(BLINK1_START, BLINK1_END),
                            blinkEyeScaleY(BLINK2_START, BLINK2_END)
                        ),
                        blinkEyeScaleY(BLINK3_START, BLINK3_END)
                    )
                    faceBlackPaint.alpha = (255f * alphaFactor).toInt().coerceIn(0, 255)
                    drawCatEye(canvas, LEFT_EYE_X, LEFT_EYE_Y, eyeScaleY)
                    drawCatEye(canvas, RIGHT_EYE_X, RIGHT_EYE_Y, eyeScaleY)

                    if (meowWave > 0.02f) {
                        drawMeowMouth(canvas, meowWave)
                    }
                }
            }
        }

        private fun drawCatEye(canvas: Canvas, cx: Float, cy: Float, scaleY: Float) {
            val rx = if (scaleY < 0.99f) EYE_RADIUS * (1f + 0.14f * (1f - scaleY)) else EYE_RADIUS
            val ry = (EYE_RADIUS * scaleY).coerceAtLeast(0.28f)
            canvas.withSave {
                canvas.translate(cx, cy)
                canvas.rotate(HEAD_TILT_DEG)
                ovalRect.set(-rx, -ry, rx, ry)
                canvas.drawOval(ovalRect, faceBlackPaint)
            }
        }

        private fun drawMeowMouth(canvas: Canvas, openAmt: Float) {
            val rx = 1.95f * (0.45f + 0.55f * openAmt)
            val ry = 2.65f * openAmt
            canvas.withSave {
                canvas.translate(MOUTH_U, MOUTH_V)
                canvas.rotate(HEAD_TILT_DEG)
                ovalRect.set(-rx, -ry, rx, ry)
                canvas.drawOval(ovalRect, faceBlackPaint)
            }
        }
    }

    // --- Boot-Splash Matched Trill-Meow & Warm Synthesized Purr ---

    private fun isAudioAllowed(): Boolean {
        val am = getSystemService(AudioManager::class.java) ?: return true
        return am.ringerMode == AudioManager.RINGER_MODE_NORMAL
    }

    private fun playMeowAudioAsync() {
        if (isMeowMuted() || !isAudioAllowed()) return
        thread(name = "ShizukuCatMeow", isDaemon = true) {
            runCatching {
                val sampleRate = 22050
                val totalSamples = (0.58f * sampleRate).toInt()
                val out = FloatArray(totalSamples)
                val oSize = (0.50f * sampleRate).toInt()
                var ph = 0.0
                for (i in 0 until oSize) {
                    val t = i.toFloat() / oSize
                    val arch = sin(PI * t).toFloat().coerceAtLeast(0f)
                    val trill = if (t < 0.28f) sin(2 * PI * 28f * i / sampleRate).toFloat() * 45f else 0f
                    val f = 680f + 420f * sin(PI * t.pow(0.75f)).toFloat() + trill
                    ph += 2.0 * PI * f / sampleRate
                    val env = arch.pow(0.65f) * 0.42f
                    val tone = sin(ph).toFloat() * 0.65f +
                        sin(ph * 2.0).toFloat() * 0.22f +
                        sin(ph * 3.0).toFloat() * 0.09f
                    out[i] = tone * env
                }
                val pcm = ShortArray(totalSamples) { idx ->
                    (out[idx].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                }
                playPcmSamples(pcm)
            }
        }
    }

    private fun playPurrAudioAsync() {
        if (!isAudioAllowed()) return
        thread(name = "ShizukuCatPurr", isDaemon = true) {
            runCatching {
                val sampleRate = 22050
                val durationSec = 1.05f
                val totalSamples = (durationSec * sampleRate).toInt()
                val pcm = ShortArray(totalSamples)
                var phase1 = 0.0
                var phase2 = 0.0
                var phase3 = 0.0
                for (i in 0 until totalSamples) {
                    val t = i.toFloat() / totalSamples
                    val breath = 0.55f + 0.45f * sin(2.0 * PI * 2.35 * t).toFloat()
                    val fade = when {
                        t < 0.08f -> t / 0.08f
                        t > 0.85f -> (1f - t) / 0.15f
                        else -> 1f
                    }.coerceIn(0f, 1f)
                    val purrHz = 26.5 + 2.0 * sin(2.0 * PI * 1.4 * t)
                    phase1 += 2.0 * PI * purrHz / sampleRate
                    phase2 += 2.0 * PI * (purrHz * 2.0) / sampleRate
                    phase3 += 2.0 * PI * (purrHz * 3.0) / sampleRate
                    val rumble = 0.55f * sin(phase1).toFloat() +
                        0.32f * sin(phase2).toFloat() +
                        0.15f * sin(phase3).toFloat()
                    val pulseMod = 0.65f + 0.35f * sin(phase1 * 0.5).toFloat()
                    val sample = rumble * pulseMod * breath * fade * 0.58f
                    pcm[i] = (sample.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                }
                playPcmSamples(pcm)
            }
        }
    }

    private fun playPurrHaptics() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val timings = longArrayOf(0, 65, 35, 80, 35, 95, 45, 75, 40, 85, 45, 65)
                val amps = intArrayOf(0, 55, 0, 75, 0, 90, 0, 70, 0, 80, 0, 45)
                vibrator.vibrate(VibrationEffect.createWaveform(timings, amps, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(longArrayOf(0, 70, 40, 90, 40, 80), -1)
            }
        }
    }

    private fun playPcmSamples(pcm: ShortArray) {
        releaseActiveAudioTrack()
        val sampleRate = 22050
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return
        val bufBytes = minBuf.coerceAtLeast(pcm.size * 2)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        }.getOrNull() ?: return
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return
        }
        synchronized(audioLock) { activeAudioTrack = track }
        try {
            val written = track.write(pcm, 0, pcm.size)
            if (written <= 0) return
            track.play()
            val sleepMs = ((pcm.size.toLong() * 1000L) / sampleRate) + 120L
            Thread.sleep(sleepMs)
        } catch (_: Throwable) {
            // Audio focus or thread interruption — release safely below
        } finally {
            synchronized(audioLock) {
                if (activeAudioTrack === track) activeAudioTrack = null
            }
            runCatching { if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop() }
            runCatching { track.release() }
        }
    }
}

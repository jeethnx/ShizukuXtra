package moe.shizuku.manager.plugins.clipboard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine

/**
 * Lightweight opt-in Foreground Service for Clipboard Guardian:
 * - Listens to clipboard updates, classifies sensitive tokens/OTPs/cards locally
 * - Automatically strips tracking parameters from copied URLs when enabled
 * - Runs a precise auto-wipe countdown and clears the clipboard cleanly on expiry
 * - Exposes instant "Wipe Now" and "Stop" actions right from its silent status notification
 */
class ClipboardGuardianService : Service() {

    companion object {
        private const val CHANNEL_ID = "shizuku_clipboard_guardian"
        private const val ALERT_CHANNEL_ID = "shizuku_clipboard_peep_alerts"
        private const val NOTIF_ID = 49102
        const val ACTION_START = "moe.shizuku.manager.clipboard.ACTION_START"
        const val ACTION_WIPE_NOW = "moe.shizuku.manager.clipboard.ACTION_WIPE_NOW"
        const val ACTION_ALLOW_APP = "moe.shizuku.manager.clipboard.ACTION_ALLOW_APP"
        const val EXTRA_PACKAGE_NAME = "pkg"
        const val ACTION_STOP = "moe.shizuku.manager.clipboard.ACTION_STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            ClipboardGuardianEngine.setGuardianEnabled(true)
            val intent = Intent(context, ClipboardGuardianService::class.java).apply {
                action = ACTION_START
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            ClipboardGuardianEngine.setGuardianEnabled(false)
            ClipboardGuardianEngine.pendingWipeAtMs = 0L
            runCatching { context.stopService(Intent(context, ClipboardGuardianService::class.java)) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var clipboardManager: ClipboardManager? = null
    private var wipeJob: Job? = null
    private var peepSentinelJob: Job? = null
    private var lastObservedHash: Int = 0
    private var ignoreNextClipChangeUntilMs: Long = 0L

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        handleClipChanged()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ensureNotificationChannel()
        val statusText = if (ClipboardGuardianEngine.isProtectWithoutWiping()) {
            "Protected (No Wipe) · Encrypted Auto-Log & Snoop Guard"
        } else {
            "Monitoring clipboard · Auto-wipe & Snoop Guard ready"
        }
        startForegroundSafe(buildNotification(statusText))
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboardManager?.addPrimaryClipChangedListener(clipListener)
        startPeepSentinelLoop()
    }

    private fun startPeepSentinelLoop() {
        peepSentinelJob?.cancel()
        peepSentinelJob = scope.launch {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            // Establish baseline immediately on startup so stale historical ops never trigger alerts
            try {
                ClipboardGuardianEngine.scanForClipboardAccessEvents(applicationContext)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
            while (isActive) {
                delay(4_500L)
                if (!ClipboardGuardianEngine.isPeepGuardEnabled()) continue
                val interactive = runCatching { pm?.isInteractive ?: true }.getOrDefault(true)
                if (!interactive) continue
                val events = try {
                    ClipboardGuardianEngine.scanForClipboardAccessEvents(applicationContext)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    emptyList()
                }
                events.forEach { ev ->
                    postPasteAlertNotification(ev)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_WIPE_NOW -> {
                wipeJob?.cancel()
                ignoreNextClipChangeUntilMs = System.currentTimeMillis() + 800L
                ClipboardGuardianEngine.wipeClipboardNow(applicationContext)
                ClipboardGuardianEngine.recordWipe(wasSensitive = false)
                updateNotification("Clipboard wiped cleanly")
                Toast.makeText(applicationContext, "Clipboard wiped", Toast.LENGTH_SHORT).show()
            }
            ACTION_ALLOW_APP -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
                if (pkg.isNotBlank()) {
                    scope.launch {
                        val (_, msg) = ClipboardGuardianEngine.setAppClipboardMode(pkg, block = false)
                        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                    }
                    val nm = getSystemService(NotificationManager::class.java)
                    nm?.cancel(pkg.hashCode() and 0x7FFF + 50000)
                }
            }
            ACTION_STOP -> {
                ClipboardGuardianEngine.setGuardianEnabled(false)
                ClipboardGuardianEngine.pendingWipeAtMs = 0L
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val statusText = if (ClipboardGuardianEngine.isProtectWithoutWiping()) {
                    "Protected (No Wipe) · Encrypted Auto-Log & Snoop Guard"
                } else {
                    "Monitoring clipboard · Auto-wipe & Snoop Guard ready"
                }
                startForegroundSafe(buildNotification(statusText))
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        wipeJob?.cancel()
        peepSentinelJob?.cancel()
        ClipboardGuardianEngine.pendingWipeAtMs = 0L
        runCatching { clipboardManager?.removePrimaryClipChangedListener(clipListener) }
        scope.cancel()
        super.onDestroy()
    }

    private fun handleClipChanged() {
        val now = System.currentTimeMillis()
        if (now < ignoreNextClipChangeUntilMs) return

        val clip = runCatching { clipboardManager?.primaryClip }.getOrNull() ?: return
        if (clip.itemCount <= 0) return
        val rawText = runCatching { clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty() }.getOrDefault("")
        if (rawText.isBlank()) return

        var workingText = rawText
        var category = ClipboardGuardianEngine.classifyClip(workingText, clip.description)

        // Optional: automatically scrub tracking params from copied URLs
        if (category == ClipboardGuardianEngine.ClipCategory.URL && ClipboardGuardianEngine.isAutoScrubUrls()) {
            val (cleaned, stripped) = LinkInterceptorEngine.stripTrackersLocally(workingText)
            if (stripped.isNotEmpty() && cleaned != workingText) {
                workingText = cleaned
                ignoreNextClipChangeUntilMs = System.currentTimeMillis() + 900L
                ClipboardGuardianEngine.copyToClipboard(this, cleaned, markSensitive = false)
                ClipboardGuardianEngine.recordUrlScrubbed()
                Toast.makeText(
                    applicationContext,
                    "Clipboard Guardian scrubbed ${stripped.size} tracker(s) from copied link",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        // Auto-save every copied clip into the encrypted date/time Clipboard History log
        ClipboardGuardianEngine.recordClipboardCopy(applicationContext, workingText, category)

        // Save non-sensitive clip to encrypted local Quick-Vault
        if (!category.isSensitive) {
            ClipboardGuardianEngine.saveToVault(workingText, category)
        }

        val wipeSec = ClipboardGuardianEngine.getAutoWipeSeconds()
        val sensitiveOnly = ClipboardGuardianEngine.isSensitiveOnlyWipe()
        val shouldScheduleWipe = wipeSec > 0 && (!sensitiveOnly || category.isSensitive)

        wipeJob?.cancel()
        if (!shouldScheduleWipe) {
            ClipboardGuardianEngine.pendingWipeAtMs = 0L
            updateNotification("Saved & encrypted (${category.label}) · Protected until wiped")
            return
        }

        val clipHash = workingText.hashCode()
        lastObservedHash = clipHash
        ClipboardGuardianEngine.pendingClipCategory = category
        ClipboardGuardianEngine.pendingWipeAtMs = System.currentTimeMillis() + wipeSec * 1000L

        updateNotification("${category.label} copied · Auto-wiping in ${wipeSec}s")

        wipeJob = scope.launch {
            delay(wipeSec * 1000L)
            if (lastObservedHash == clipHash) {
                ignoreNextClipChangeUntilMs = System.currentTimeMillis() + 900L
                ClipboardGuardianEngine.wipeClipboardNow(applicationContext)
                ClipboardGuardianEngine.recordWipe(wasSensitive = category.isSensitive)
                updateNotification("Auto-wiped ${category.label} cleanly")
                runCatching {
                    sendBroadcast(
                        Intent(ClipboardGuardianEngine.ACTION_HISTORY_UPDATED).setPackage(packageName)
                    )
                }
            }
        }
    }

    private fun startForegroundSafe(notification: Notification) {
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        }.getOrDefault(false)
        if (!ok) {
            stopSelf()
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Clipboard Guardian",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Protects clipboard with encrypted auto-log and optional auto-wipe"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)

            val alertChannel = NotificationChannel(
                ALERT_CHANNEL_ID,
                "Clipboard Snooping & Paste Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts when an app reads or snoops your clipboard"
                setShowBadge(true)
            }
            nm.createNotificationChannel(alertChannel)
        }
    }

    private fun postPasteAlertNotification(ev: ClipboardGuardianEngine.PasteAlertEvent) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val openPi = PendingIntent.getActivity(
            this,
            (ev.packageName.hashCode() and 0x7FFF) + 40000,
            Intent(this, ClipboardGuardianActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_plugin_clipboard_guardian)
            .setAutoCancel(true)
            .setContentIntent(openPi)

        if (ev.blocked) {
            val allowPi = PendingIntent.getService(
                this,
                (ev.packageName.hashCode() and 0x7FFF) + 50000,
                Intent(this, ClipboardGuardianService::class.java).apply {
                    action = ACTION_ALLOW_APP
                    putExtra(EXTRA_PACKAGE_NAME, ev.packageName)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentTitle("Blocked clipboard snoop: ${ev.appLabel}")
                .setContentText("Background read (${ev.procState}) blocked automatically")
                .addAction(0, "Allow", allowPi)
        } else {
            builder
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setSilent(true)
                .setContentTitle("Direct paste: ${ev.appLabel}")
                .setContentText("Allowed foreground clipboard paste")
        }
        runCatching { nm.notify((ev.packageName.hashCode() and 0x7FFF) + 50000, builder.build()) }
    }

    private fun buildNotification(statusText: String): Notification {
        val openPi = PendingIntent.getActivity(
            this,
            10,
            Intent(this, ClipboardGuardianActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val wipePi = PendingIntent.getService(
            this,
            11,
            Intent(this, ClipboardGuardianService::class.java).apply { action = ACTION_WIPE_NOW },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this,
            12,
            Intent(this, ClipboardGuardianService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_plugin_clipboard_guardian)
            .setContentTitle("Clipboard Guardian Active")
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPi)
            .addAction(0, "Wipe Now", wipePi)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    private fun updateNotification(statusText: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIF_ID, buildNotification(statusText))
    }
}

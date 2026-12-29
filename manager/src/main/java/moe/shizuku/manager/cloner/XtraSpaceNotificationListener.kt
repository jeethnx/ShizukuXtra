package moe.shizuku.manager.cloner

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import moe.shizuku.manager.R

/**
 * Intercepts notifications from cloned XtraSpace apps (User 0 standalone clones and Private Space clones):
 * - SILENT: dismisses silently so nothing distracts or leaks.
 * - PRIVATE_MASK: replaces with a Shizuku notification saying "<App name> has a notification."
 *   with Open and Silence action buttons.
 * - CUSTOM: replaces with the user's custom template configured inside Notification Control.
 */
class XtraSpaceNotificationListener : NotificationListenerService() {

    private fun isRealAlertNotification(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification ?: return false
        if (sbn.isOngoing) return false
        val flags = n.flags
        if ((flags and android.app.Notification.FLAG_GROUP_SUMMARY) != 0) return false
        if ((flags and android.app.Notification.FLAG_FOREGROUND_SERVICE) != 0) return false
        if ((flags and android.app.Notification.FLAG_ONGOING_EVENT) != 0) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            @Suppress("DEPRECATION")
            if (n.priority <= android.app.Notification.PRIORITY_MIN) return false
        }
        return true
    }

    private fun extractUserId(sbn: StatusBarNotification): Int =
        runCatching { sbn.user.hashCode() }.getOrDefault(0)

    override fun onListenerConnected() {
        super.onListenerConnected()
        reconcileWithActiveShade()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) {
            reconcileWithActiveShade()
            return
        }
        val uid = extractUserId(sbn)
        val originalPkg = AppSpaceEngine.matchClonedAppForNotification(sbn.packageName, uid) ?: return
        val stillHasActive = runCatching {
            activeNotifications.orEmpty().any { active ->
                if (active.key == sbn.key) return@any false
                if (active.packageName == packageName) {
                    val notifId = active.id
                    return@any notifId == NOTIF_ID_BASE + (originalPkg.hashCode() and 0x3FFF)
                }
                val aUid = extractUserId(active)
                AppSpaceEngine.matchClonedAppForNotification(active.packageName, aUid) == originalPkg &&
                    isRealAlertNotification(active)
            }
        }.getOrDefault(false)
        if (!stillHasActive) {
            AppSpaceEngine.setPendingNotification(this, originalPkg, false)
        }
    }

    private fun reconcileWithActiveShade() {
        val activePkgs = runCatching {
            buildSet {
                activeNotifications.orEmpty().forEach { sbn ->
                    if (sbn.packageName == packageName) {
                        val id = sbn.id
                        if (id >= NOTIF_ID_BASE) {
                            AppSpaceEngine.getActiveCloneKeys().firstOrNull {
                                NOTIF_ID_BASE + (it.hashCode() and 0x3FFF) == id
                            }?.let { add(it) }
                        }
                        return@forEach
                    }
                    if (!isRealAlertNotification(sbn)) return@forEach
                    val orig = AppSpaceEngine.matchClonedAppForNotification(sbn.packageName, extractUserId(sbn))
                        ?: return@forEach
                    if (AppSpaceEngine.getCloneNotifPolicy(orig) != AppSpaceEngine.CloneNotifPolicy.SILENT) {
                        add(orig)
                    }
                }
            }
        }.getOrDefault(emptySet())
        AppSpaceEngine.reconcilePendingNotifications(this, activePkgs)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) return

        val sbnUid = extractUserId(sbn)
        val originalPkg = AppSpaceEngine.matchClonedAppForNotification(sbn.packageName, sbnUid) ?: return
        val policy = AppSpaceEngine.getCloneNotifPolicy(originalPkg)
        val realAlert = isRealAlertNotification(sbn)
        if (realAlert && policy != AppSpaceEngine.CloneNotifPolicy.SILENT) {
            AppSpaceEngine.setPendingNotification(this, originalPkg, true)
            playCustomVibrationPattern(this, AppSpaceEngine.getCloneAlertPattern(originalPkg))
        }
        if (policy == AppSpaceEngine.CloneNotifPolicy.NORMAL) return
        if (!realAlert && policy != AppSpaceEngine.CloneNotifPolicy.SILENT) return

        val isStandalone = AppSpaceEngine.isStandaloneClone(originalPkg)
        val uid = if (isStandalone) {
            AppSpaceEngine.getStandaloneCloneUserId(originalPkg)
        } else {
            sbnUid
        }

        // Remove the original notification so private content never leaks
        runCatching { cancelNotification(sbn.key) }

        if (policy == AppSpaceEngine.CloneNotifPolicy.SILENT) {
            return
        }

        val appLabel = AppSpaceEngine.getCustomLabel(originalPkg) ?: runCatching {
            packageManager.getApplicationInfo(originalPkg, 0).loadLabel(packageManager).toString()
        }.getOrDefault(originalPkg)

        ensureChannels(this)
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val notifId = NOTIF_ID_BASE + (originalPkg.hashCode() and 0x3FFF)

        val openIntent = Intent(this, AppSpaceActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(AppSpaceEngine.EXTRA_LAUNCH_PKG, originalPkg)
            putExtra(AppSpaceEngine.EXTRA_LAUNCH_USER_ID, uid)
        }
        val openPi = PendingIntent.getActivity(
            this,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val silenceIntent = Intent(this, XtraSpaceNotifActionReceiver::class.java).apply {
            action = XtraSpaceNotifActionReceiver.ACTION_SILENCE_CLONE
            putExtra(XtraSpaceNotifActionReceiver.EXTRA_PKG, originalPkg)
            putExtra(XtraSpaceNotifActionReceiver.EXTRA_USER_ID, uid)
            putExtra(XtraSpaceNotifActionReceiver.EXTRA_STANDALONE, isStandalone)
            putExtra(XtraSpaceNotifActionReceiver.EXTRA_NOTIF_ID, notifId)
        }
        val silencePi = PendingIntent.getBroadcast(
            this,
            notifId + 1,
            silenceIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = when (policy) {
            AppSpaceEngine.CloneNotifPolicy.CUSTOM -> {
                val tmpl = AppSpaceEngine.getCustomNotifTemplate(originalPkg)
                val alertPat = AppSpaceEngine.getCloneAlertPattern(originalPkg)
                val isSilent = (tmpl?.silent == true) || alertPat == AppSpaceEngine.CloneAlertPattern.SILENT
                val ch = if (isSilent) CHANNEL_SILENT else CHANNEL_PRIVATE
                NotificationCompat.Builder(this, ch)
                    .setSmallIcon(R.drawable.ic_app_space_24)
                    .setContentTitle(tmpl?.title?.ifBlank { appLabel } ?: appLabel)
                    .setContentText(tmpl?.body?.ifBlank { "$appLabel has a notification." } ?: "$appLabel has a notification.")
                    .apply {
                        if (!tmpl?.subText.isNullOrBlank()) setSubText(tmpl.subText)
                        if (isSilent) setSilent(true)
                    }
            }
            else -> {
                val isSilent = AppSpaceEngine.getCloneAlertPattern(originalPkg) == AppSpaceEngine.CloneAlertPattern.SILENT
                NotificationCompat.Builder(this, if (isSilent) CHANNEL_SILENT else CHANNEL_PRIVATE)
                    .setSmallIcon(R.drawable.ic_app_space_24)
                    .setContentTitle("Shizuku Xtra")
                    .setContentText("$appLabel has a notification.")
                    .apply { if (isSilent) setSilent(true) }
            }
        }

        val notif = builder
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, "Open", openPi)
            .addAction(0, "Silence", silencePi)
            .build()

        runCatching { nm.notify(notifId, notif) }
    }

    companion object {
        private const val CHANNEL_PRIVATE = "xtra_space_private_notif"
        private const val CHANNEL_SILENT = "xtra_space_private_silent"
        private const val NOTIF_ID_BASE = 46_000

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_PRIVATE) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_PRIVATE,
                        "XtraSpace Private Alerts",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "Privacy-masked alerts for XtraSpace apps"
                    }
                )
            }
            if (nm.getNotificationChannel(CHANNEL_SILENT) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_SILENT,
                        "XtraSpace Silent Custom Alerts",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Silent custom notifications for XtraSpace apps"
                        enableVibration(false)
                        setSound(null, null)
                    }
                )
            }
        }

        fun isListenerEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                ?: return false
            val cn = ComponentName(context, XtraSpaceNotificationListener::class.java).flattenToString()
            return flat.split(':').any { it.equals(cn, ignoreCase = true) }
        }

        fun openNotificationAccessSettings(context: Context) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }
        }

        fun playCustomVibrationPattern(context: Context, pattern: AppSpaceEngine.CloneAlertPattern) {
            if (pattern.timings.isEmpty()) return
            runCatching {
                val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
                } ?: return
                if (!vib.hasVibrator()) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vib.vibrate(android.os.VibrationEffect.createWaveform(pattern.timings, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(pattern.timings, -1)
                }
            }
        }

        /**
         * Builds the theme-matched circle bell badge that slowly pulses between the active theme's
         * primary color and white to signal a waiting notification.
         */
        fun createRedBellBadgeView(context: Context, sizeDp: Int = 18): android.widget.FrameLayout {
            val d = context.resources.displayMetrics.density
            val sz = (sizeDp * d).toInt()
            val iconSz = ((sizeDp - 6) * d).toInt()
            val primaryColor = com.google.android.material.color.MaterialColors.getColor(
                context,
                androidx.appcompat.R.attr.colorPrimary,
                android.graphics.Color.parseColor("#6B7AE8")
            )
            val whiteColor = android.graphics.Color.WHITE
            val bgDrawable = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(primaryColor)
                setStroke((1.5f * d).toInt().coerceAtLeast(1), whiteColor)
            }
            val iconView = android.widget.ImageView(context).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(iconSz, iconSz, android.view.Gravity.CENTER)
                setImageResource(R.drawable.ic_outline_notifications_active_24)
                setColorFilter(whiteColor)
            }
            val frame = android.widget.FrameLayout(context).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(sz, sz, android.view.Gravity.TOP or android.view.Gravity.END)
                background = bgDrawable
                elevation = 4f * d
                addView(iconView)
            }
            val evaluator = android.animation.ArgbEvaluator()
            val pulse = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1200L
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    val bg = evaluator.evaluate(f, primaryColor, whiteColor) as Int
                    val fg = evaluator.evaluate(f, whiteColor, primaryColor) as Int
                    bgDrawable.setColor(bg)
                    iconView.setColorFilter(fg)
                }
            }
            frame.tag = pulse
            frame.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: android.view.View) {
                    if (v.visibility == android.view.View.VISIBLE && !pulse.isStarted) pulse.start()
                }
                override fun onViewDetachedFromWindow(v: android.view.View) {
                    pulse.cancel()
                }
            })
            return frame
        }
    }
}

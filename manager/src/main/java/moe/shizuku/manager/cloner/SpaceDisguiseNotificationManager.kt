package moe.shizuku.manager.cloner

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Disguises any cloned Xtra Space app as a customizable ongoing persistent notification.
 * Supports:
 * - Original App disguise (original icon + custom text)
 * - Different App disguise (borrow any installed app's icon & name)
 * - Fully Custom notification (custom title, body, subtext, and system icon style)
 */
object SpaceDisguiseNotificationManager {

    private const val CHANNEL_ID = "shizuku_space_disguise_v1"
    private const val PREF_DISGUISES = "app_space_disguise_notifs_json"
    private const val NOTIF_ID_BASE = 41_000

    enum class DisguiseMode(val label: String) {
        ORIGINAL_APP("Original App"),
        DIFFERENT_APP("Different App"),
        FULLY_CUSTOM("Custom Notification")
    }

    enum class CustomIconStyle(val label: String, val iconRes: Int) {
        SYNC("System Sync", android.R.drawable.ic_popup_sync),
        INFO("System Info", android.R.drawable.ic_dialog_info),
        SETTINGS("Settings", android.R.drawable.ic_menu_preferences),
        BELL("Alert", android.R.drawable.ic_popup_reminder),
        CLOCK("Clock", android.R.drawable.ic_menu_recent_history),
        SHIELD("Security", android.R.drawable.ic_lock_lock)
    }

    data class DisguiseConfig(
        val targetPackage: String,
        val userId: Int,
        val mode: DisguiseMode = DisguiseMode.ORIGINAL_APP,
        val disguiseAppPackage: String = "",
        val title: String = "",
        val body: String = "Running in background",
        val subText: String = "",
        val customIcon: CustomIconStyle = CustomIconStyle.INFO,
        val active: Boolean = true
    )

    private fun notifIdFor(pkg: String): Int = NOTIF_ID_BASE + (pkg.hashCode() and 0x3FFF)

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "System Status and Sync",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent status notifications"
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    fun getAllDisguises(): List<DisguiseConfig> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_DISGUISES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val pkg = o.optString("targetPackage")
                    if (pkg.isBlank()) continue
                    val mode = runCatching { DisguiseMode.valueOf(o.optString("mode")) }
                        .getOrDefault(DisguiseMode.ORIGINAL_APP)
                    val icon = runCatching { CustomIconStyle.valueOf(o.optString("customIcon")) }
                        .getOrDefault(CustomIconStyle.INFO)
                    add(
                        DisguiseConfig(
                            targetPackage = pkg,
                            userId = o.optInt("userId", 10),
                            mode = mode,
                            disguiseAppPackage = o.optString("disguiseAppPackage", ""),
                            title = o.optString("title", ""),
                            body = o.optString("body", "Running in background"),
                            subText = o.optString("subText", ""),
                            customIcon = icon,
                            active = o.optBoolean("active", true)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun getDisguiseFor(packageName: String): DisguiseConfig? =
        getAllDisguises().firstOrNull { it.targetPackage == packageName }

    private fun saveAllDisguises(list: List<DisguiseConfig>) {
        val arr = JSONArray()
        list.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("targetPackage", d.targetPackage)
                    put("userId", d.userId)
                    put("mode", d.mode.name)
                    put("disguiseAppPackage", d.disguiseAppPackage)
                    put("title", d.title)
                    put("body", d.body)
                    put("subText", d.subText)
                    put("customIcon", d.customIcon.name)
                    put("active", d.active)
                }
            )
        }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_DISGUISES, arr.toString())?.apply()
    }

    fun postOrUpdateDisguise(context: Context, config: DisguiseConfig) {
        val list = getAllDisguises().filterNot { it.targetPackage == config.targetPackage }.toMutableList()
        if (config.active) {
            list.add(config)
        }
        saveAllDisguises(list)

        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val id = notifIdFor(config.targetPackage)
        if (!config.active) {
            nm.cancel(id)
            return
        }

        ensureChannel(context)
        val pm = context.packageManager

        val iconSourcePkg = when (config.mode) {
            DisguiseMode.ORIGINAL_APP -> config.targetPackage
            DisguiseMode.DIFFERENT_APP -> config.disguiseAppPackage.ifBlank { config.targetPackage }
            DisguiseMode.FULLY_CUSTOM -> ""
        }

        val largeIconBmp = if (iconSourcePkg.isNotBlank()) {
            runCatching { drawableToBitmap(pm.getApplicationIcon(iconSourcePkg)) }.getOrNull()
        } else null

        val fallbackTitle = if (iconSourcePkg.isNotBlank()) {
            runCatching { pm.getApplicationInfo(iconSourcePkg, 0).loadLabel(pm).toString() }
                .getOrDefault("System Service")
        } else {
            "System Service"
        }

        val launchIntent = Intent(context, AppSpaceActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(AppSpaceEngine.EXTRA_LAUNCH_PKG, config.targetPackage)
            putExtra(AppSpaceEngine.EXTRA_LAUNCH_USER_ID, config.userId)
        }
        val pi = PendingIntent.getActivity(
            context,
            id,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(if (config.mode == DisguiseMode.FULLY_CUSTOM) config.customIcon.iconRes else android.R.drawable.ic_dialog_info)
            .setContentTitle(config.title.ifBlank { fallbackTitle })
            .setContentText(config.body.ifBlank { "Active" })
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)

        if (config.subText.isNotBlank()) {
            builder.setSubText(config.subText)
        }
        if (largeIconBmp != null) {
            builder.setLargeIcon(largeIconBmp)
        }

        runCatching { nm.notify(id, builder.build()) }
    }

    fun removeDisguise(context: Context, packageName: String) {
        val list = getAllDisguises().filterNot { it.targetPackage == packageName }
        saveAllDisguises(list)
        val nm = context.getSystemService(NotificationManager::class.java)
        nm?.cancel(notifIdFor(packageName))
    }

    fun restoreAllActiveDisguises(context: Context) {
        if (ShizukuSettings.isEmergencyKillSwitchActive()) return
        getAllDisguises().filter { it.active }.forEach { cfg ->
            runCatching { postOrUpdateDisguise(context, cfg) }
        }
    }

    fun showDisguiseDialog(
        activity: Activity,
        targetPackage: String,
        targetLabel: String,
        userId: Int,
        onUpdated: () -> Unit
    ) {
        val dp = activity.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        val existing = getDisguiseFor(targetPackage)
        var mode = existing?.mode ?: DisguiseMode.ORIGINAL_APP
        var disguisePkg = existing?.disguiseAppPackage ?: ""
        var customIcon = existing?.customIcon ?: CustomIconStyle.INFO

        val onSurfaceVar = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)
        val primary = MaterialColors.getColor(activity, androidx.appcompat.R.attr.colorPrimary, Color.parseColor("#4253B4"))

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(18), d(8), d(18), d(4))
        }

        root.addView(TextView(activity).apply {
            text = "Pin '$targetLabel' as a persistent notification. Tapping the notification opens the cloned app (respecting Space Lock)."
            textSize = 12.5f
            setTextColor(onSurfaceVar)
            setPadding(0, 0, 0, d(10))
        })

        val modeGroup = ChipGroup(activity).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = d(6)
        }
        val modeScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(modeGroup)
        }
        root.addView(modeScroll)

        val pickAppBtn = MaterialButton(
            activity,
            null,
            com.google.android.material.R.attr.materialButtonTonalStyle
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = d(10) }
        }

        val iconGroup = ChipGroup(activity).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = d(6)
        }
        val iconScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, d(8), 0, 0)
            addView(iconGroup)
        }
        CustomIconStyle.entries.forEach { st ->
            iconGroup.addView(Chip(activity).apply {
                text = st.label
                isCheckable = true
                isChecked = st == customIcon
                setOnClickListener { customIcon = st }
            })
        }

        val titleInput = EditText(activity).apply {
            hint = "Notification title (leave blank to use app name)"
            setText(existing?.title ?: "")
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val bodyInput = EditText(activity).apply {
            hint = "Notification body text"
            setText(existing?.body ?: "Background sync active")
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val subTextInput = EditText(activity).apply {
            hint = "Optional subtext (e.g. System, Status)"
            setText(existing?.subText ?: "")
            inputType = InputType.TYPE_CLASS_TEXT
        }

        fun syncModeUi() {
            pickAppBtn.visibility = if (mode == DisguiseMode.DIFFERENT_APP) View.VISIBLE else View.GONE
            iconScroll.visibility = if (mode == DisguiseMode.FULLY_CUSTOM) View.VISIBLE else View.GONE
            val pickedName = if (disguisePkg.isNotBlank()) {
                runCatching {
                    activity.packageManager.getApplicationInfo(disguisePkg, 0).loadLabel(activity.packageManager).toString()
                }.getOrDefault(disguisePkg)
            } else "Tap to choose disguise app…"
            pickAppBtn.text = "Disguise App: $pickedName"
        }

        pickAppBtn.setOnClickListener {
            @Suppress("DEPRECATION")
            val apps = runCatching { activity.packageManager.getInstalledApplications(PackageManager.GET_META_DATA) }
                .getOrDefault(emptyList())
                .map { ai ->
                    val lbl = runCatching { ai.loadLabel(activity.packageManager).toString() }.getOrDefault(ai.packageName)
                    lbl to ai.packageName
                }
                .sortedBy { it.first.lowercase() }
            val labels = apps.map { "${it.first}\n${it.second}" }.toTypedArray()
            MaterialAlertDialogBuilder(activity)
                .setTitle("Pick Disguise App")
                .setItems(labels) { _, which ->
                    disguisePkg = apps[which].second
                    if (titleInput.text.isNullOrBlank()) {
                        titleInput.setText(apps[which].first)
                    }
                    syncModeUi()
                }
                .show()
        }

        DisguiseMode.entries.forEach { m ->
            modeGroup.addView(Chip(activity).apply {
                text = m.label
                isCheckable = true
                isChecked = m == mode
                setOnClickListener {
                    mode = m
                    syncModeUi()
                }
            })
        }

        root.addView(pickAppBtn)
        root.addView(iconScroll)
        root.addView(TextView(activity).apply {
            text = "Notification Content"
            textSize = 12f
            setTextColor(primary)
            setPadding(0, d(10), 0, d(2))
        })
        root.addView(titleInput)
        root.addView(bodyInput)
        root.addView(subTextInput)
        syncModeUi()

        val scroll = ScrollView(activity).apply { addView(root) }

        val dialogBuilder = MaterialAlertDialogBuilder(activity)
            .setTitle("Disguise as Persistent Notification")
            .setView(scroll)
            .setPositiveButton("Activate Disguise") { _, _ ->
                val cfg = DisguiseConfig(
                    targetPackage = targetPackage,
                    userId = userId,
                    mode = mode,
                    disguiseAppPackage = disguisePkg,
                    title = titleInput.text?.toString()?.trim().orEmpty(),
                    body = bodyInput.text?.toString()?.trim().orEmpty().ifEmpty { "Running in background" },
                    subText = subTextInput.text?.toString()?.trim().orEmpty(),
                    customIcon = customIcon,
                    active = true
                )
                postOrUpdateDisguise(activity.applicationContext, cfg)
                onUpdated()
                Toast.makeText(activity, "Persistent disguise notification active", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)

        if (existing != null && existing.active) {
            dialogBuilder.setNeutralButton("Remove Disguise") { _, _ ->
                removeDisguise(activity.applicationContext, targetPackage)
                onUpdated()
                Toast.makeText(activity, "Disguise notification removed", Toast.LENGTH_SHORT).show()
            }
        }
        dialogBuilder.show()
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(c)
        return bmp
    }
}

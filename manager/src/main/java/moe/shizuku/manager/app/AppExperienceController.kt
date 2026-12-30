package moe.shizuku.manager.app

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.settings.AppIconManager
import kotlin.random.Random

/**
 * Coordinates the Standard Shizuku vs Shizuku Xtra dual-mode experience:
 *  - First-boot clean chooser ("Launch Shizuku" / "Launch Shizuku Xtra") after the boot animation
 *  - Optional Biometric / PIN App Lock where a WRONG PIN silently falls back to Standard Shizuku
 *    (instead of failing or exposing Shizuku Xtra)
 *  - Randomized mode-switch confirmation dialogs (5-tap App Info Easter egg, 3-dots menu, Home footer)
 *  - Automatic Standard (no xtra) <-> Xtra launcher icon synchronization via deferred background swap
 */
object AppExperienceController {

    private val XTRA_TO_STANDARD_TITLES = listOf(
        "Too Much?",
        "Getting Lost?",
        "No Like?",
        "Want the Classic?",
        "Getting Homesick?",
        "Keeps Breaking?",
        "Accidentally Pressed Xtra?"
    )

    private val STANDARD_TO_XTRA_TITLES = listOf(
        "Bored?",
        "Confused?",
        "Accidentally Pressed Standard",
        "Need An Upgrade?",
        "More?",
        "Exploring?",
        "Just Curious?"
    )

    @Volatile
    var isWrongPinDecoySession: Boolean = false
        private set

    @Volatile
    var isUnlockedThisSession: Boolean = false
        private set

    @Volatile
    private var backgroundedAtMs: Long = 0L

    private const val RELOCK_BACKGROUND_GRACE_MS = 45_000L

    fun isEffectiveStandardMode(): Boolean =
        isWrongPinDecoySession || ShizukuSettings.isStandardMode()

    fun getDisplayAppName(context: Context): String =
        if (isEffectiveStandardMode()) "Shizuku" else context.getString(R.string.app_name)

    fun shouldShowFirstBootChooser(): Boolean =
        !ShizukuSettings.isFirstBootChooserCompleted() && !ShizukuSettings.isExperienceModeSelected()

    fun shouldShowAppLockGate(): Boolean =
        ShizukuSettings.isAppLockEnabled() &&
            !ShizukuSettings.isStandardMode() &&
            !isUnlockedThisSession &&
            (ShizukuSettings.hasAppLockPin() || ShizukuSettings.isAppLockBiometricEnabled())

    fun onAppBackgrounded() {
        backgroundedAtMs = android.os.SystemClock.elapsedRealtime()
    }

    fun onAppForegrounded() {
        val bgAt = backgroundedAtMs
        if (bgAt > 0L && (android.os.SystemClock.elapsedRealtime() - bgAt) >= RELOCK_BACKGROUND_GRACE_MS) {
            resetSessionUnlock()
        }
        backgroundedAtMs = 0L
    }

    fun resetSessionUnlock() {
        isUnlockedThisSession = false
        isWrongPinDecoySession = false
    }

    /**
     * Clean blank full-screen first-boot chooser shown immediately after the boot animation completes.
     * Displays ONLY two stacked buttons: "Launch Shizuku" and "Launch Shizuku Xtra" below it.
     */
    fun showFirstBootChooserOverlay(
        activity: Activity,
        immediate: Boolean = false,
        onChosen: (isStandard: Boolean) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing = content.findViewWithTag<View>("first_boot_mode_chooser")
        if (existing != null) return

        val dp = activity.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        val bgColor = MaterialColors.getColor(activity, android.R.attr.colorBackground, 0xFF121318.toInt())
        val primaryColor = MaterialColors.getColor(activity, androidx.appcompat.R.attr.colorPrimary, 0xFF4253B4.toInt())

        val overlay = FrameLayout(activity).apply {
            tag = "first_boot_mode_chooser"
            setBackgroundColor(bgColor)
            isClickable = true
            isFocusable = true
            elevation = 24f * dp
            alpha = if (immediate) 1f else 0f
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(d(32), d(24), d(32), d(24))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        fun selectMode(standard: Boolean) {
            if (ShizukuSettings.getAppHapticFeedback()) {
                overlay.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
            ShizukuSettings.markFirstBootChooserCompleted()
            ShizukuSettings.setExperienceMode(
                if (standard) ShizukuSettings.MODE_STANDARD else ShizukuSettings.MODE_XTRA
            )
            isWrongPinDecoySession = false
            isUnlockedThisSession = true
            AppIconManager.switchIconForExperienceMode(activity.applicationContext, toStandard = standard)
            overlay.animate()
                .alpha(0f)
                .setDuration(200L)
                .withEndAction {
                    (overlay.parent as? ViewGroup)?.removeView(overlay)
                    onChosen(standard)
                }
                .start()
        }

        val btnStandard = MaterialButton(
            activity,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "Launch Shizuku"
            textSize = 16f
            isAllCaps = false
            cornerRadius = d(28)
            minimumHeight = d(56)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                d(56)
            ).apply {
                bottomMargin = d(14)
            }
            setOnClickListener { selectMode(standard = true) }
        }

        val btnXtra = MaterialButton(activity).apply {
            text = "Launch Shizuku Xtra"
            textSize = 16f
            isAllCaps = false
            cornerRadius = d(28)
            minimumHeight = d(56)
            setBackgroundColor(primaryColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                d(56)
            )
            setOnClickListener { selectMode(standard = false) }
        }

        column.addView(btnStandard)
        column.addView(btnXtra)
        overlay.addView(column)
        content.addView(overlay)

        if (!immediate) {
            overlay.animate()
                .alpha(1f)
                .setDuration(220L)
                .start()
        }
    }

    /**
     * Full-screen Biometric / PIN gate.
     * - Correct PIN or Biometric unlock -> enters full Shizuku Xtra.
     * - Wrong PIN -> silently falls back to Standard Shizuku for this session (never shows error/lockout!).
     */
    fun showAppLockOverlay(
        activity: Activity,
        onResolved: (enteredStandardDecoy: Boolean) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing = content.findViewWithTag<View>("app_lock_gate_overlay")
        if (existing != null) return

        val dp = activity.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        val bgColor = MaterialColors.getColor(activity, android.R.attr.colorBackground, 0xFF121318.toInt())
        val surfaceHigh = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF1F222B.toInt())
        val primaryColor = MaterialColors.getColor(activity, androidx.appcompat.R.attr.colorPrimary, 0xFF4253B4.toInt())
        val onSurface = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val onSurfaceVar = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF9EA6B2.toInt())

        val overlay = FrameLayout(activity).apply {
            tag = "app_lock_gate_overlay"
            setBackgroundColor(bgColor)
            isClickable = true
            isFocusable = true
            elevation = 26f * dp
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        var finished = false
        var cancelSignal: CancellationSignal? = null

        fun finishGate(decoyStandard: Boolean) {
            if (finished) return
            finished = true
            runCatching { cancelSignal?.cancel() }
            isUnlockedThisSession = true
            isWrongPinDecoySession = decoyStandard
            overlay.animate()
                .alpha(0f)
                .setDuration(180L)
                .withEndAction {
                    (overlay.parent as? ViewGroup)?.removeView(overlay)
                    onResolved(decoyStandard)
                }
                .start()
        }

        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(d(32), d(24), d(32), d(24))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val iconView = ImageView(activity).apply {
            val shape = AppIconManager.IconPreviewShape.fromId(ShizukuSettings.getIconPreviewShape())
            val bmp = AppIconManager.renderShapedPreviewBitmap(
                activity,
                AppIconManager.STANDARD_OPTION.previewRes,
                shape,
                220
            )
            if (bmp != null) setImageBitmap(bmp) else setImageResource(R.drawable.ic_icon_preview_standard)
            layoutParams = LinearLayout.LayoutParams(d(72), d(72)).apply {
                bottomMargin = d(16)
            }
        }
        col.addView(iconView)

        col.addView(TextView(activity).apply {
            text = "Unlock Shizuku"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            gravity = Gravity.CENTER
        })

        col.addView(TextView(activity).apply {
            text = "Enter your PIN or use biometrics to continue"
            textSize = 13f
            setTextColor(onSurfaceVar)
            gravity = Gravity.CENTER
            setPadding(0, d(6), 0, d(20))
        })

        val pinInput = EditText(activity).apply {
            hint = "Enter PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(12))
            textSize = 20f
            letterSpacing = 0.25f
            gravity = Gravity.CENTER
            setTextColor(onSurface)
            setHintTextColor(onSurfaceVar)
            background = GradientDrawable().apply {
                cornerRadius = d(22).toFloat().toFloat()
                setColor(surfaceHigh)
                setStroke(d(1), ColorUtils.setAlphaComponent(primaryColor, 0x77))
            }
            setPadding(d(16), d(14), d(16), d(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = d(14)
            }
        }
        col.addView(pinInput)

        val btnContinue = MaterialButton(activity).apply {
            text = "Unlock"
            textSize = 15f
            isAllCaps = false
            cornerRadius = d(24)
            setBackgroundColor(primaryColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                d(52)
            )
            setOnClickListener {
                val entered = pinInput.text?.toString()?.trim().orEmpty()
                if (entered.isEmpty()) {
                    Toast.makeText(activity, "Enter a PIN", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (ShizukuSettings.hasAppLockPin() && ShizukuSettings.verifyAppLockPin(entered)) {
                    // Correct PIN -> full Shizuku Xtra!
                    finishGate(decoyStandard = false)
                } else {
                    // Wrong PIN -> silently open Standard Shizuku instead of failing!
                    finishGate(decoyStandard = true)
                }
            }
        }
        col.addView(btnContinue)

        val canBiometric = ShizukuSettings.isAppLockBiometricEnabled() && isBiometricAvailable(activity)
        // When biometric authentication is active, keep the PIN screen hidden until
        // biometric fails, errors, is canceled, or the user taps "Use PIN".
        var pinRevealed = !canBiometric
        col.visibility = if (pinRevealed) View.VISIBLE else View.GONE
        col.alpha = if (pinRevealed) 1f else 0f

        fun revealPinScreen() {
            if (finished || pinRevealed || activity.isFinishing || activity.isDestroyed) return
            pinRevealed = true
            activity.runOnUiThread {
                col.visibility = View.VISIBLE
                col.animate().alpha(1f).setDuration(180L).start()
            }
        }

        fun launchBiometric() {
            if (!canBiometric || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                revealPinScreen()
                return
            }
            val started = runCatching {
                val sig = CancellationSignal()
                cancelSignal = sig
                val executor = ContextCompat.getMainExecutor(activity)
                val builder = BiometricPrompt.Builder(activity)
                    .setTitle("Unlock Shizuku")
                    .setSubtitle("Verify your identity")
                    .setNegativeButton("Use PIN", executor) { _, _ ->
                        revealPinScreen()
                    }
                builder.build().authenticate(
                    sig,
                    executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            finishGate(decoyStandard = false)
                        }

                        override fun onAuthenticationFailed() {
                            revealPinScreen()
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            revealPinScreen()
                        }
                    }
                )
            }.isSuccess
            if (!started) {
                revealPinScreen()
            }
        }

        if (canBiometric) {
            val btnBio = MaterialButton(
                activity,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Use Biometrics"
                textSize = 14f
                isAllCaps = false
                cornerRadius = d(24)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    d(48)
                ).apply {
                    topMargin = d(10)
                }
                setOnClickListener { launchBiometric() }
            }
            col.addView(btnBio)
            overlay.post {
                if (!finished && !activity.isFinishing && !activity.isDestroyed) {
                    launchBiometric()
                }
            }
        }

        overlay.addView(col)
        content.addView(overlay)
    }

    fun isBiometricAvailable(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.USE_BIOMETRIC) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bm = context.getSystemService(BiometricManager::class.java) ?: return false
            val res = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            } else {
                @Suppress("DEPRECATION")
                bm.canAuthenticate()
            }
            return res == BiometricManager.BIOMETRIC_SUCCESS
        }
        return true
    }

    /**
     * Randomized mode-switch confirmation popup used by the 5-tap Settings App Info Easter egg,
     * the Home 3-dots menu, and the Home bottom switch button.
     */
    fun showModeSwitchDialog(
        activity: Activity,
        currentlyStandard: Boolean,
        onSwitched: (newIsStandard: Boolean) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        // If user is in a wrong-PIN decoy session and tries to jump back to Xtra, require auth!
        if (isWrongPinDecoySession && currentlyStandard && ShizukuSettings.isAppLockEnabled()) {
            showAppLockOverlay(activity) { stillDecoy ->
                if (!stillDecoy) {
                    onSwitched(false)
                }
            }
            return
        }

        val targetIsStandard = !currentlyStandard
        val title = if (targetIsStandard) {
            XTRA_TO_STANDARD_TITLES[Random.nextInt(XTRA_TO_STANDARD_TITLES.size)]
        } else {
            STANDARD_TO_XTRA_TITLES[Random.nextInt(STANDARD_TO_XTRA_TITLES.size)]
        }
        val message = if (targetIsStandard) {
            "Switch back to classic Standard Shizuku (core service status, authorized apps, and start methods) and use the default Shizuku icon."
        } else {
            "Switch to Shizuku Xtra to unlock all built-in modules, custom icons, themes, and advanced tools with the Shizuku Xtra icon."
        }
        val buttonLabel = if (targetIsStandard) "Switch to Standard" else "Switch to Xtra"

        val dlg = MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(buttonLabel) { _, _ ->
                ShizukuSettings.setExperienceMode(
                    if (targetIsStandard) ShizukuSettings.MODE_STANDARD else ShizukuSettings.MODE_XTRA
                )
                isWrongPinDecoySession = false
                isUnlockedThisSession = true
                AppIconManager.switchIconForExperienceMode(
                    activity.applicationContext,
                    toStandard = targetIsStandard
                )
                Toast.makeText(
                    activity,
                    if (targetIsStandard) "Switched to Standard Shizuku"
                    else "Switched to Shizuku Xtra",
                    Toast.LENGTH_SHORT
                ).show()
                onSwitched(targetIsStandard)
                // Hard-reset the task stack and boot fresh into the selected mode so pressing
                // or swiping Back never returns to the previous mode's activity stack.
                moe.shizuku.manager.home.ShizukuBootSplashView.resetPlayedFlag()
                val restartIntent = android.content.Intent(
                    activity.applicationContext,
                    moe.shizuku.manager.MainActivity::class.java
                ).apply {
                    action = android.content.Intent.ACTION_MAIN
                    addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                    flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK
                }
                activity.startActivity(restartIntent)
                activity.finishAffinity()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dlg.setCancelable(false)
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
    }

    /**
     * Dialog for setting or updating the custom App Lock PIN from Settings.
     */
    fun showSetPinDialog(activity: Activity, onPinSaved: (Boolean) -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        val dp = activity.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        val wrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(22), d(12), d(22), d(4))
        }
        val pin1 = EditText(activity).apply {
            hint = "New PIN (4–12 digits)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(12))
        }
        val pin2 = EditText(activity).apply {
            hint = "Confirm PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = d(10)
            }
        }
        val note = TextView(activity).apply {
            text = "Tip: Entering any wrong PIN at unlock silently opens classic Standard Shizuku instead of failing."
            textSize = 12f
            setPadding(0, d(10), 0, 0)
        }
        wrap.addView(pin1)
        wrap.addView(pin2)
        wrap.addView(note)

        MaterialAlertDialogBuilder(activity)
            .setTitle(if (ShizukuSettings.hasAppLockPin()) "Change App Lock PIN" else "Set App Lock PIN")
            .setView(wrap)
            .setPositiveButton("Save PIN") { _, _ ->
                val a = pin1.text?.toString()?.trim().orEmpty()
                val b = pin2.text?.toString()?.trim().orEmpty()
                if (a.length < 4) {
                    Toast.makeText(activity, "PIN must be at least 4 digits", Toast.LENGTH_SHORT).show()
                    onPinSaved(false)
                } else if (a != b) {
                    Toast.makeText(activity, "PINs do not match", Toast.LENGTH_SHORT).show()
                    onPinSaved(false)
                } else {
                    ShizukuSettings.setAppLockPin(a)
                    ShizukuSettings.setAppLockEnabled(true)
                    isUnlockedThisSession = true
                    Toast.makeText(activity, "App Lock PIN saved", Toast.LENGTH_SHORT).show()
                    onPinSaved(true)
                }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> onPinSaved(false) }
            .show()
    }
}

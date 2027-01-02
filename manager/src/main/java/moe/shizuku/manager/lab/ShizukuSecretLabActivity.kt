package moe.shizuku.manager.lab

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.MenuItem
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.utils.ShizukuShell

class ShizukuSecretLabActivity : AppBarActivity() {

    private lateinit var heroEnginePill: TextView
    private lateinit var metricGhostVal: TextView
    private lateinit var metricXrayVal: TextView
    private lateinit var metricCatVal: TextView

    private lateinit var ghostStatus: TextView
    private lateinit var swGhostMode: MaterialSwitch
    private lateinit var btnGhostModeStyle: MaterialButton

    private lateinit var cloakStatus: TextView
    private lateinit var xrayStatus: TextView
    private lateinit var btnXrayA11y: MaterialButton
    private lateinit var btnXrayScope: MaterialButton
    private lateinit var jobsStatus: TextView
    private lateinit var swCornerCat: MaterialSwitch
    private lateinit var swCatMuteMeow: MaterialSwitch

    private var currentCloaked: Set<String> = emptySet()
    private var bindingCatSwitch: Boolean = false
    private var bindingCatMuteSwitch: Boolean = false
    private var bindingGhostSwitch: Boolean = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.shizuku_secret_lab_activity)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.home_secret_lab_title)

        heroEnginePill = findViewById(R.id.lab_hero_engine_pill)
        metricGhostVal = findViewById(R.id.lab_metric_ghost_val)
        metricXrayVal = findViewById(R.id.lab_metric_cloak_val)
        metricCatVal = findViewById(R.id.lab_metric_cat_val)

        ghostStatus = findViewById(R.id.lab_ghost_status)
        swGhostMode = findViewById(R.id.sw_lab_ghost_mode)
        btnGhostModeStyle = findViewById(R.id.btn_lab_ghost_mode_style)

        cloakStatus = findViewById(R.id.lab_cloak_status)
        xrayStatus = findViewById(R.id.lab_xray_status)
        btnXrayA11y = findViewById(R.id.btn_lab_xray_a11y)
        btnXrayScope = findViewById(R.id.btn_lab_xray_scope)
        jobsStatus = findViewById(R.id.lab_jobs_status)
        swCornerCat = findViewById(R.id.sw_lab_corner_cat)
        swCatMuteMeow = findViewById(R.id.sw_lab_cat_mute_meow)

        styleMatteDeckSurfaces()
        setupCategoryFilter()
        setupControls()
        refreshState()
    }

    override fun onResume() {
        super.onResume()
        syncCatSwitchAndMetric()
        refreshGhostTelemetry()
        refreshXrayTriggerSummary()
    }

    private fun styleMatteDeckSurfaces() {
        val surfaceLow = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainerLow,
            0xFF151822.toInt()
        )
        val surfaceHigh = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            0xFF1F2433.toInt()
        )

        fun makeInsetBg(color: Int, radiusDp: Int = 16): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
        }

        listOf(R.id.lab_metric_ghost_box, R.id.lab_metric_cloak_box, R.id.lab_metric_cat_box).forEach { id ->
            findViewById<View>(id)?.background = makeInsetBg(surfaceHigh, 16)
        }

        listOf(
            R.id.lab_ghost_status,
            R.id.lab_cloak_status,
            R.id.lab_recon_status,
            R.id.lab_xray_status,
            R.id.lab_jobs_status,
            R.id.lab_cat_status
        ).forEach { id ->
            findViewById<View>(id)?.background = makeInsetBg(surfaceLow, 16)
        }

        applyEnginePillStyle(ShizukuShell.isAvailable())
    }

    private fun applyEnginePillStyle(running: Boolean) {
        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6B7AE8.toInt())
        val onPrimary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimary, Color.WHITE)
        heroEnginePill.text = if (running) "UID 2000 · LIVE" else "SHIZUKU OFF"
        if (running) {
            heroEnginePill.setTextColor(onPrimary)
            heroEnginePill.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(primary)
            }
        } else {
            val surfaceLow = MaterialColors.getColor(
                this,
                com.google.android.material.R.attr.colorSurfaceContainerLow,
                onPrimary
            )
            heroEnginePill.setTextColor(primary)
            heroEnginePill.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(surfaceLow)
                setStroke(dp(1), ColorUtils.setAlphaComponent(primary, 150))
            }
        }
    }

    private fun setupCategoryFilter() {
        val cardGhost = findViewById<View>(R.id.card_lab_ghost)
        val cardCloak = findViewById<View>(R.id.card_lab_cloak)
        val cardRecon = findViewById<View>(R.id.card_lab_recon)
        val cardXray = findViewById<View>(R.id.card_lab_xray)
        val cardJobs = findViewById<View>(R.id.card_lab_jobs)
        val cardCat = findViewById<View>(R.id.card_lab_cat)

        val chips = findViewById<ChipGroup>(R.id.lab_filter_chips)
        chips.setOnCheckedStateChangeListener { _, checkedIds ->
            val selected = checkedIds.firstOrNull() ?: R.id.chip_lab_all
            val all = selected == R.id.chip_lab_all
            cardGhost.visibility = if (all || selected == R.id.chip_lab_stealth) View.VISIBLE else View.GONE
            cardCloak.visibility = if (all || selected == R.id.chip_lab_stealth) View.VISIBLE else View.GONE
            cardRecon.visibility = if (all || selected == R.id.chip_lab_intel) View.VISIBLE else View.GONE
            cardXray.visibility = if (all || selected == R.id.chip_lab_intel) View.VISIBLE else View.GONE
            cardJobs.visibility = if (all || selected == R.id.chip_lab_system) View.VISIBLE else View.GONE
            cardCat.visibility = if (all || selected == R.id.chip_lab_system) View.VISIBLE else View.GONE
        }
    }

    private fun requireShizuku(): Boolean {
        if (!ShizukuShell.isAvailable()) {
            Toast.makeText(this, R.string.tool_requires_shizuku, Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun setupControls() {
        // 1. Ghost Mode (Data On · Calls Blocked)
        updateGhostModeStyleButton()
        swGhostMode.setOnCheckedChangeListener { _, checked ->
            if (bindingGhostSwitch) return@setOnCheckedChangeListener
            if (!requireShizuku()) {
                bindingGhostSwitch = true
                swGhostMode.isChecked = !checked
                bindingGhostSwitch = false
                return@setOnCheckedChangeListener
            }
            swGhostMode.isEnabled = false
            lifecycleScope.launch {
                val (ok, msg) = GhostModeEngine.setGhostMode(applicationContext, checked)
                if (isFinishing || isDestroyed) return@launch
                swGhostMode.isEnabled = true
                if (!ok) {
                    bindingGhostSwitch = true
                    swGhostMode.isChecked = !checked
                    bindingGhostSwitch = false
                }
                Toast.makeText(this@ShizukuSecretLabActivity, msg, Toast.LENGTH_LONG).show()
                refreshGhostTelemetry()
            }
        }
        btnGhostModeStyle.setOnClickListener {
            val next = !GhostModeEngine.isRejectMode()
            GhostModeEngine.setRejectMode(next)
            updateGhostModeStyleButton()
            refreshGhostTelemetry()
            Toast.makeText(
                this,
                if (next) "Ghost Mode will silently reject & hang up incoming calls"
                else "Ghost Mode will silently suppress ringer & call alerts",
                Toast.LENGTH_SHORT
            ).show()
        }
        findViewById<MaterialButton>(R.id.btn_lab_ghost_log).setOnClickListener {
            val report = GhostModeEngine.formatBlockedLogReport()
            MaterialAlertDialogBuilder(this)
                .setTitle("Ghost Mode Deflected Calls")
                .setMessage(report)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton("Clear Log") { _, _ ->
                    GhostModeEngine.clearBlockedCallLog()
                    refreshGhostTelemetry()
                    Toast.makeText(this, "Ghost Mode log cleared", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // 2. Cloak & Stealth Operations
        findViewById<MaterialButton>(R.id.btn_lab_icon_sculptor).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            showIconSculptorDialog()
        }
        findViewById<MaterialButton>(R.id.btn_lab_app_cloak).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            pickUserApp("Stealth-Cloak App (Hide from Launcher)") { name, pkg ->
                lifecycleScope.launch {
                    val (_, msg) = ShizukuSecretLabEngine.cloakPackage(pkg, true)
                    Toast.makeText(this@ShizukuSecretLabActivity, "$msg ($name)", Toast.LENGTH_LONG).show()
                }
            }
        }
        findViewById<MaterialButton>(R.id.btn_lab_app_uncloak).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            lifecycleScope.launch {
                val hidden = ShizukuSecretLabEngine.listCloakedOrDisabledPackages()
                if (isFinishing || isDestroyed) return@launch
                if (hidden.isEmpty()) {
                    Toast.makeText(this@ShizukuSecretLabActivity, "No cloaked apps found", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                MaterialAlertDialogBuilder(this@ShizukuSecretLabActivity)
                    .setTitle("Uncloak Hidden App (${hidden.size})")
                    .setItems(hidden.toTypedArray()) { _, which ->
                        val pkg = hidden.getOrNull(which) ?: return@setItems
                        lifecycleScope.launch {
                            val (_, msg) = ShizukuSecretLabEngine.cloakPackage(pkg, false)
                            Toast.makeText(this@ShizukuSecretLabActivity, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        findViewById<MaterialButton>(R.id.btn_lab_app_sensor_cloak).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            pickUserApp("Cloak or Restore App Sensors") { name, pkg ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("Sensor Cloak: $name")
                    .setItems(arrayOf("Cloak Camera, Mic, Clipboard & GPS", "Restore All Sensors")) { _, which ->
                        lifecycleScope.launch {
                            val (_, msg) = ShizukuSecretLabEngine.applyPrivacyCloakPreset(pkg, block = (which == 0))
                            Toast.makeText(this@ShizukuSecretLabActivity, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        findViewById<MaterialButton>(R.id.btn_lab_cloak_audit).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            lifecycleScope.launch {
                showReportDialog("Stealth & Cloak Posture Audit", ShizukuSecretLabEngine.runCloakPostureAudit())
            }
        }

        // 3. Reconnaissance & Intel Suite
        findViewById<MaterialButton>(R.id.btn_lab_recon_sockets).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            lifecycleScope.launch {
                showReportDialog("Live Network Sockets & Routes", ShizukuSecretLabEngine.reconNetworkSockets())
            }
        }
        findViewById<MaterialButton>(R.id.btn_lab_recon_sensors).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            lifecycleScope.launch {
                showReportDialog("Spy Sensors, Listeners & WakeLocks", ShizukuSecretLabEngine.reconSpySensorsAndListeners())
            }
        }
        findViewById<MaterialButton>(R.id.btn_lab_recon_surface).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            lifecycleScope.launch {
                showReportDialog("Exported Attack Surface & Services", ShizukuSecretLabEngine.reconExportedAttackSurface())
            }
        }
        findViewById<MaterialButton>(R.id.btn_lab_recon_radio).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            lifecycleScope.launch {
                showReportDialog("Wi-Fi & Cellular Radio Intel", ShizukuSecretLabEngine.reconRadioEnvironment())
            }
        }

        // 4. Full-Page Screen X-Ray & 7 Hardware Gesture Triggers
        findViewById<MaterialButton>(R.id.btn_lab_xray_triggers).setOnClickListener {
            showXrayTriggerPickerDialog()
        }
        btnXrayA11y.setOnClickListener {
            if (XrayAccessibilityService.isEnabled(applicationContext)) {
                XrayAccessibilityService.openAccessibilitySettings(this)
                return@setOnClickListener
            }
            if (ShizukuShell.isAvailable()) {
                lifecycleScope.launch {
                    val (ok, msg) = XrayAccessibilityService.enableViaShizuku(applicationContext)
                    Toast.makeText(this@ShizukuSecretLabActivity, msg, Toast.LENGTH_LONG).show()
                    if (!ok) XrayAccessibilityService.openAccessibilitySettings(this@ShizukuSecretLabActivity)
                    refreshXrayTriggerSummary()
                }
            } else {
                Toast.makeText(this, "Enable \"Shizuku Screen X-Ray\" in Accessibility Settings", Toast.LENGTH_LONG).show()
                XrayAccessibilityService.openAccessibilitySettings(this)
            }
        }
        btnXrayScope.setOnClickListener {
            val next = XrayGestureTriggerService.getCaptureMode().next()
            XrayGestureTriggerService.setCaptureMode(next)
            refreshXrayTriggerSummary()
            Toast.makeText(
                this,
                "X-Ray Mode: ${next.label}",
                Toast.LENGTH_SHORT
            ).show()
        }
        findViewById<MaterialButton>(R.id.btn_lab_xray_text).setOnClickListener {
            if (!XrayAccessibilityService.isEnabled(applicationContext) && !requireShizuku()) return@setOnClickListener
            val mode = XrayGestureTriggerService.getCaptureMode()
            Toast.makeText(
                this,
                "Switch to target app — ${mode.shortLabel} capture in 4s…",
                Toast.LENGTH_LONG
            ).show()
            lifecycleScope.launch {
                val xray = ShizukuSecretLabEngine.captureScreenXrayWithMode(delaySeconds = 4, mode = mode)
                if (isFinishing || isDestroyed) return@launch
                if (xray.extractedTexts.isEmpty()) {
                    Toast.makeText(this@ShizukuSecretLabActivity, xray.rawTreeSummary, Toast.LENGTH_LONG).show()
                } else {
                    startActivity(
                        Intent(this@ShizukuSecretLabActivity, XrayResultOverlayActivity::class.java).apply {
                            putExtra(XrayResultOverlayActivity.EXTRA_TRIGGER_LABEL, "4s Timer · ${mode.shortLabel}")
                        }
                    )
                }
            }
        }
        findViewById<MaterialButton>(R.id.btn_lab_xray_tree).setOnClickListener {
            if (!XrayAccessibilityService.isEnabled(applicationContext) && !requireShizuku()) return@setOnClickListener
            val mode = XrayGestureTriggerService.getCaptureMode()
            Toast.makeText(this, "Switch to target app — capturing UI Tree X-Ray in 4s…", Toast.LENGTH_LONG).show()
            lifecycleScope.launch {
                val xray = ShizukuSecretLabEngine.captureScreenXrayWithMode(delaySeconds = 4, mode = mode)
                if (!isFinishing && !isDestroyed) {
                    showReportDialog("Screen X-Ray (${mode.label})", xray.rawTreeSummary)
                }
            }
        }

        // 5. JobScheduler Hijacker & Force-Sync
        findViewById<MaterialButton>(R.id.btn_lab_jobs_browse).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            showJobHijackerDialog()
        }
        findViewById<MaterialButton>(R.id.btn_lab_jobs_dock).setOnClickListener {
            if (!requireShizuku()) return@setOnClickListener
            lifecycleScope.launch {
                val (_, msg) = ShizukuSecretLabEngine.triggerDockIdleMaintenance()
                Toast.makeText(this@ShizukuSecretLabActivity, msg, Toast.LENGTH_LONG).show()
            }
        }

        // 6. Easter Egg: Shizuku Cat
        syncCatSwitchAndMetric()
        swCornerCat.setOnCheckedChangeListener { _, checked ->
            if (bindingCatSwitch) return@setOnCheckedChangeListener
            if (checked) {
                if (!Settings.canDrawOverlays(this)) {
                    bindingCatSwitch = true
                    swCornerCat.isChecked = false
                    bindingCatSwitch = false
                    Toast.makeText(this, "Grant Display Over Other Apps to enable Shizuku Cat", Toast.LENGTH_LONG).show()
                    runCatching {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")
                            )
                        )
                    }
                    return@setOnCheckedChangeListener
                }
                ShizukuCornerCatService.start(applicationContext, peekImmediately = true)
                Toast.makeText(this, "Shizuku Cat enabled", Toast.LENGTH_SHORT).show()
            } else {
                ShizukuCornerCatService.stop(applicationContext)
                Toast.makeText(this, "Shizuku Cat disabled", Toast.LENGTH_SHORT).show()
            }
            syncCatSwitchAndMetric()
        }
        swCatMuteMeow.setOnCheckedChangeListener { _, muted ->
            if (bindingCatMuteSwitch) return@setOnCheckedChangeListener
            ShizukuCornerCatService.setMeowMuted(muted)
            Toast.makeText(
                this,
                if (muted) "Meow muted" else "Meow unmuted",
                Toast.LENGTH_SHORT
            ).show()
        }
        findViewById<MaterialButton>(R.id.btn_lab_cat_peek_now).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Grant Display Over Other Apps first", Toast.LENGTH_LONG).show()
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
                return@setOnClickListener
            }
            ShizukuCornerCatService.peekNow(applicationContext)
        }

        // Safety Reset All
        findViewById<MaterialButton>(R.id.btn_lab_reset_all).setOnClickListener {
            ShizukuCornerCatService.stop(applicationContext)
            XrayGestureTriggerService.setEnabledTriggers(applicationContext, emptySet())
            syncCatSwitchAndMetric()
            refreshXrayTriggerSummary()
            if (!requireShizuku()) return@setOnClickListener
            lifecycleScope.launch {
                if (GhostModeEngine.isGhostModeEnabled()) {
                    GhostModeEngine.setGhostMode(applicationContext, false)
                }
                val msg = ShizukuSecretLabEngine.resetAllLabOverrides()
                Toast.makeText(this@ShizukuSecretLabActivity, "$msg · Ghost Mode & X-Ray Triggers OFF", Toast.LENGTH_LONG).show()
                refreshState()
            }
        }
    }

    private fun showXrayTriggerPickerDialog() {
        val allTypes = XrayGestureTriggerService.TriggerType.entries
        val current = XrayGestureTriggerService.getEnabledTriggers()
        val labels = allTypes.map { it.label }.toTypedArray()
        val checked = allTypes.map { it in current }.toBooleanArray()

        MaterialAlertDialogBuilder(this)
            .setTitle("Full-Page Screen X-Ray Triggers")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Arm Triggers") { _, _ ->
                val selected = allTypes.indices.filter { checked[it] }.map { allTypes[it] }.toSet()
                if (selected.any { it.usesGetevent } && !ShizukuShell.isAvailable()) {
                    Toast.makeText(
                        this,
                        "Saved triggers · Start Shizuku for button & triple-tap kernel triggers",
                        Toast.LENGTH_LONG
                    ).show()
                }
                XrayGestureTriggerService.setEnabledTriggers(applicationContext, selected)
                refreshXrayTriggerSummary()
                Toast.makeText(
                    this,
                    if (selected.isEmpty()) "X-Ray triggers disarmed"
                    else "Armed ${selected.size} trigger(s): ${selected.joinToString(", ") { it.label }}",
                    Toast.LENGTH_LONG
                ).show()
            }
            .setNeutralButton("Disable All") { _, _ ->
                XrayGestureTriggerService.setEnabledTriggers(applicationContext, emptySet())
                refreshXrayTriggerSummary()
                Toast.makeText(this, "All X-Ray triggers disabled", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshXrayTriggerSummary() {
        val triggers = XrayGestureTriggerService.getEnabledTriggers()
        val mode = XrayGestureTriggerService.getCaptureMode()
        val a11yOn = XrayAccessibilityService.isEnabled(applicationContext)
        btnXrayA11y.text = if (a11yOn) "Fast A11y ✓" else "Fast A11y"
        btnXrayScope.text = "Scope: ${mode.shortLabel}"
        metricXrayVal.text = if (triggers.isEmpty()) {
            if (a11yOn) "FAST" else mode.shortLabel
        } else {
            "${triggers.size} ARMED"
        }

        val engineNote = if (a11yOn) {
            "Engine: Fast A11y (~15ms/page + auto-return) · Web Fast-Fetch ON"
        } else {
            "Engine: Shizuku fallback · Web Fast-Fetch ON (tap Fast A11y for 50× speed)"
        }
        xrayStatus.text = if (triggers.isEmpty()) {
            "Mode: ${mode.label}\n$engineNote"
        } else {
            "Mode: ${mode.label}\n$engineNote\nArmed (${triggers.size}): ${triggers.joinToString(" · ") { it.label }}"
        }
    }

    private fun updateGhostModeStyleButton() {
        btnGhostModeStyle.text = if (GhostModeEngine.isRejectMode()) {
            "Mode: Silent Reject"
        } else {
            "Mode: Silent Suppress"
        }
    }

    private fun syncCatSwitchAndMetric() {
        val catOn = ShizukuCornerCatService.isEnabled() && Settings.canDrawOverlays(this)
        bindingCatSwitch = true
        swCornerCat.isChecked = catOn
        bindingCatSwitch = false
        bindingCatMuteSwitch = true
        swCatMuteMeow.isChecked = ShizukuCornerCatService.isMeowMuted()
        bindingCatMuteSwitch = false
        metricCatVal.text = if (catOn) "ACTIVE" else "SLEEPING"
    }

    private fun refreshGhostTelemetry() {
        lifecycleScope.launch {
            val st = GhostModeEngine.inspectStatus(applicationContext)
            if (isFinishing || isDestroyed) return@launch
            bindingGhostSwitch = true
            swGhostMode.isChecked = st.enabled
            bindingGhostSwitch = false
            metricGhostVal.text = if (st.enabled) "GHOST ON" else "OFF"
            val modeText = if (st.rejectCalls) "Silent Reject" else "Silent Suppress"
            ghostStatus.text = if (st.enabled) {
                "${st.dataSummary} · Incoming Calls: BLOCKED ($modeText) · ${st.blockedCount} deflected"
            } else {
                "${st.dataSummary} · Standby · Toggle ON to keep data flowing while silently blocking all incoming calls."
            }
        }
    }

    private fun showJobHijackerDialog() {
        Toast.makeText(this, "Inspecting deferred JobScheduler queue…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val jobs = ShizukuSecretLabEngine.listScheduledUserJobs()
            if (isFinishing || isDestroyed) return@launch
            if (jobs.isEmpty()) {
                Toast.makeText(this@ShizukuSecretLabActivity, "No pending jobs parsed", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val labels = jobs.map { j ->
                "${j.packageName} · #${j.jobId}\n${j.serviceName} · ${j.stateSummary}"
            }.toTypedArray()
            MaterialAlertDialogBuilder(this@ShizukuSecretLabActivity)
                .setTitle("Force-Run Deferred Job (${jobs.size})")
                .setItems(labels) { _, which ->
                    val chosen = jobs[which]
                    lifecycleScope.launch {
                        val (_, msg) = ShizukuSecretLabEngine.forceRunScheduledJob(chosen.packageName, chosen.jobId)
                        Toast.makeText(this@ShizukuSecretLabActivity, msg, Toast.LENGTH_LONG).show()
                        refreshState()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun showIconSculptorDialog() {
        val pairs = ShizukuSecretLabEngine.STATUS_BAR_ICONS
        val labels = pairs.map { it.second }.toTypedArray()
        val checked = pairs.map { currentCloaked.contains(it.first) }.toBooleanArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Hide Status Bar Icons")
            .setMultiChoiceItems(labels, checked) { _, idx, isChecked ->
                checked[idx] = isChecked
            }
            .setPositiveButton("Apply") { _, _ ->
                val selected = pairs.indices.filter { checked[it] }.map { pairs[it].first }.toSet()
                lifecycleScope.launch {
                    ShizukuSecretLabEngine.setCloakedIcons(selected)
                    Toast.makeText(this@ShizukuSecretLabActivity, "Updated ${selected.size} hidden icon(s)", Toast.LENGTH_SHORT).show()
                    refreshState()
                }
            }
            .setNeutralButton("Restore All") { _, _ ->
                lifecycleScope.launch {
                    ShizukuSecretLabEngine.setCloakedIcons(emptySet())
                    Toast.makeText(this@ShizukuSecretLabActivity, "All status bar icons restored", Toast.LENGTH_SHORT).show()
                    refreshState()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showReportDialog(title: String, body: String) {
        if (isFinishing || isDestroyed) return
        val dp = resources.displayMetrics.density
        val tv = TextView(this).apply {
            text = body
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding((18 * dp).toInt(), (12 * dp).toInt(), (18 * dp).toInt(), (12 * dp).toInt())
        }
        val sc = ScrollView(this).apply { addView(tv) }
        runCatching {
            MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setView(sc)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton("Copy") { _, _ -> copyToClipboard(title, body) }
                .show()
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun pickUserApp(title: String, onPicked: (String, String) -> Unit) {
        val pm = packageManager
        val apps = pm.getInstalledApplications(0)
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && it.packageName != packageName }
            .map { pm.getApplicationLabel(it).toString() to it.packageName }
            .sortedBy { it.first.lowercase() }
        if (apps.isEmpty()) {
            Toast.makeText(this, "No user apps found", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = apps.map { "${it.first}\n${it.second}" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setItems(labels) { _, which ->
                val chosen = apps[which]
                onPicked(chosen.first, chosen.second)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshState() {
        val running = ShizukuShell.isAvailable()
        applyEnginePillStyle(running)
        refreshGhostTelemetry()
        refreshXrayTriggerSummary()
        syncCatSwitchAndMetric()

        if (!running) {
            cloakStatus.text = "Start Shizuku to unlock live Secret Lab telemetry and Binder overrides."
            return
        }
        lifecycleScope.launch {
            val snap = ShizukuSecretLabEngine.inspectState()
            if (isFinishing || isDestroyed) return@launch
            currentCloaked = snap.cloakedIcons
            cloakStatus.text = "Hidden status bar icons: ${snap.cloakedIcons.size} · Stealth cloak & sensor AppOps ready"
            jobsStatus.text = "System JobScheduler queue: ${snap.pendingJobCount} tracked job(s)"
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}

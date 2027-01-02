package moe.shizuku.manager.plugins.aiagent

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbPairingTutorialActivity
import moe.shizuku.manager.applog.AppLiveLogActivity
import moe.shizuku.manager.automation.AutomationActivity
import moe.shizuku.manager.automation.AutomationEngine
import moe.shizuku.manager.autostart.AutoStartActivity
import moe.shizuku.manager.battery.BatteryMonitorActivity
import moe.shizuku.manager.battery.BatteryMonitorEngine
import moe.shizuku.manager.debloater.DebloaterActivity
import moe.shizuku.manager.deviceinfo.DeviceInfoActivity
import moe.shizuku.manager.deviceinfo.DeviceInfoEngine
import moe.shizuku.manager.firewall.FirewallActivity
import moe.shizuku.manager.firewall.FirewallManager
import moe.shizuku.manager.firewall.FirewallMode
import moe.shizuku.manager.freezer.AppFreezerActivity
import moe.shizuku.manager.freezer.AppFreezerManager
import moe.shizuku.manager.health.HealthMonitorActivity
import moe.shizuku.manager.health.HealthMonitorEngine
import moe.shizuku.manager.home.ActiveOverridesEngine
import moe.shizuku.manager.lab.GhostModeEngine
import moe.shizuku.manager.lab.ShizukuSecretLabActivity
import moe.shizuku.manager.lab.ShizukuSecretLabEngine
import moe.shizuku.manager.permissions.PermissionManagerActivity
import moe.shizuku.manager.plugins.clipboard.ClipboardGuardianActivity
import moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine
import moe.shizuku.manager.plugins.clipboard.ClipboardGuardianService
import moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorActivity
import moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine
import moe.shizuku.manager.profiles.SystemProfilesActivity
import moe.shizuku.manager.profiles.SystemProfilesEngine
import moe.shizuku.manager.protection.DeviceProtectionEngine
import moe.shizuku.manager.protection.NetworkSecurityActivity
import moe.shizuku.manager.protection.TrackerCatalog
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.rish.RishTerminalActivity
import moe.shizuku.manager.settings.SettingsActivity
import moe.shizuku.manager.storage.StorageAnalyzerActivity
import moe.shizuku.manager.storage.StorageAnalyzerEngine
import moe.shizuku.manager.updater.AppUpdaterActivity
import moe.shizuku.manager.utils.DeviceProfileDetector
import moe.shizuku.manager.utils.DiagnosticsLogStore
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Native AI Agent Bridge Plugin Engine.
 *
 * Powers Android 16+ Gemini AppFunctions, Google Assistant / Gemini App Actions (`shortcuts.xml`),
 * the in-app live AI Command Console, and the authenticated local AI bridge across all Android versions.
 */
object AiAgentBridgeEngine {

    private const val PREF_PLUGIN_INSTALLED = "plugin_ai_agent_installed"
    private const val PREF_BRIDGE_ENABLED = "ai_agent_bridge_enabled"
    private const val PREF_ALLOW_DIAGNOSTICS = "ai_agent_allow_diagnostics"
    private const val PREF_ALLOW_AUTOMATIONS = "ai_agent_allow_automations"
    private const val PREF_ALLOW_MODULE_CONTROL = "ai_agent_allow_module_control"
    private const val PREF_ALLOW_SCREEN_OPEN = "ai_agent_allow_screen_open"
    private const val PREF_ALLOW_TERMINAL = "ai_agent_allow_terminal"
    private const val PREF_UNSHACKLED_MODE = "ai_agent_unshackled_mode"
    private const val PREF_CALL_COUNT = "ai_agent_total_calls"
    private const val PREF_AUDIT_LOG = "ai_agent_audit_log_json"
    private const val MAX_AUDIT_ENTRIES = 80

    private val DANGEROUS_SHELL_PATTERNS = listOf(
        Regex("""\brm\s+-[a-zA-Z]*r[a-zA-Z]*f?\s+/(?:\s|$|\*)"""),
        Regex("""\bmkfs\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdd\s+.*of=/dev/block""", RegexOption.IGNORE_CASE),
        Regex("""\breboot\s+(bootloader|recovery|edl|fastboot)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(fastboot|flash_image|wipe\s+data)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bfactory_reset\b""", RegexOption.IGNORE_CASE)
    )

    data class AuditEntry(
        val timestampMs: Long,
        val source: String,
        val tool: String,
        val summary: String,
        val success: Boolean
    )

    data class CommandExecutionResult(
        val success: Boolean,
        val title: String,
        val output: String,
        val launchedScreen: String = ""
    )

    data class TerminalExecSnapshot(
        val success: Boolean,
        val exitCode: Int,
        val output: String
    )

    fun isPluginInstalled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_PLUGIN_INSTALLED, false) ?: false

    fun installPlugin() {
        ShizukuSettings.getPreferences()?.edit()
            ?.putBoolean(PREF_PLUGIN_INSTALLED, true)
            ?.putBoolean(PREF_BRIDGE_ENABLED, true)
            ?.apply()
    }

    fun uninstallPlugin() {
        ShizukuSettings.getPreferences()?.edit()
            ?.putBoolean(PREF_PLUGIN_INSTALLED, false)
            ?.putBoolean(PREF_BRIDGE_ENABLED, false)
            ?.putBoolean(PREF_ALLOW_TERMINAL, false)
            ?.putBoolean(PREF_UNSHACKLED_MODE, false)
            ?.remove(PREF_AUDIT_LOG)
            ?.apply()
    }

    fun isBridgeEnabled(): Boolean =
        isPluginInstalled() && (ShizukuSettings.getPreferences()?.getBoolean(PREF_BRIDGE_ENABLED, true) ?: true)

    fun setBridgeEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_BRIDGE_ENABLED, enabled)?.apply()
    }

    fun isBridgeActive(): Boolean =
        isBridgeEnabled() &&
            !ShizukuSettings.isStandardMode() &&
            !ShizukuSettings.isEmergencyKillSwitchActive()

    fun isAppFunctionsPlatformSupported(): Boolean = Build.VERSION.SDK_INT >= 36

    fun isUnshackledMode(): Boolean =
        isBridgeActive() &&
            (ShizukuSettings.getPreferences()?.getBoolean(PREF_UNSHACKLED_MODE, false) ?: false)

    fun setUnshackledMode(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()
            ?.putBoolean(PREF_UNSHACKLED_MODE, enabled)
            ?.apply()
        recordAudit(
            "User",
            "unshackledAiMode",
            if (enabled) "UNSHACKLED AI MODE ENABLED — guidance & safety blocklists disabled"
            else "Unshackled AI Mode disabled — guidance & safety blocklists restored",
            true
        )
    }

    fun isDiagnosticsAllowedRaw(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_ALLOW_DIAGNOSTICS, true) ?: true

    fun isDiagnosticsAllowed(): Boolean = isUnshackledMode() || isDiagnosticsAllowedRaw()

    fun setDiagnosticsAllowed(allow: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_ALLOW_DIAGNOSTICS, allow)?.apply()
    }

    fun isAutomationsAllowedRaw(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_ALLOW_AUTOMATIONS, true) ?: true

    fun isAutomationsAllowed(): Boolean = isUnshackledMode() || isAutomationsAllowedRaw()

    fun setAutomationsAllowed(allow: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_ALLOW_AUTOMATIONS, allow)?.apply()
    }

    fun isModuleControlAllowedRaw(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_ALLOW_MODULE_CONTROL, true) ?: true

    fun isModuleControlAllowed(): Boolean = isUnshackledMode() || isModuleControlAllowedRaw()

    fun setModuleControlAllowed(allow: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_ALLOW_MODULE_CONTROL, allow)?.apply()
    }

    fun isScreenOpenAllowedRaw(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_ALLOW_SCREEN_OPEN, true) ?: true

    fun isScreenOpenAllowed(): Boolean = isUnshackledMode() || isScreenOpenAllowedRaw()

    fun setScreenOpenAllowed(allow: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_ALLOW_SCREEN_OPEN, allow)?.apply()
    }

    fun isTerminalAllowedRaw(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_ALLOW_TERMINAL, false) ?: false

    fun isTerminalAllowed(): Boolean = isUnshackledMode() || isTerminalAllowedRaw()

    fun setTerminalAllowed(allow: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_ALLOW_TERMINAL, allow)?.apply()
    }

    fun getTotalCalls(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_CALL_COUNT, 0) ?: 0

    fun recordAudit(source: String, tool: String, summary: String, success: Boolean) {
        val prefs = ShizukuSettings.getPreferences() ?: return
        val current = getAuditLog().toMutableList()
        current.add(0, AuditEntry(System.currentTimeMillis(), source, tool, summary.take(260), success))
        val trimmed = current.take(MAX_AUDIT_ENTRIES)
        val arr = JSONArray()
        trimmed.forEach { e ->
            arr.put(
                JSONObject()
                    .put("ts", e.timestampMs)
                    .put("src", e.source)
                    .put("tool", e.tool)
                    .put("sum", e.summary)
                    .put("ok", e.success)
            )
        }
        prefs.edit()
            .putString(PREF_AUDIT_LOG, arr.toString())
            .putInt(PREF_CALL_COUNT, getTotalCalls() + 1)
            .apply()
        DiagnosticsLogStore.record("AiBridge", "[$source] $tool -> ${if (success) "OK" else "ERR"}: ${summary.take(120)}")
    }

    fun getAuditLog(): List<AuditEntry> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_AUDIT_LOG, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        AuditEntry(
                            timestampMs = o.optLong("ts", 0L),
                            source = o.optString("src", "Agent"),
                            tool = o.optString("tool", ""),
                            summary = o.optString("sum", ""),
                            success = o.optBoolean("ok", true)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clearAuditLog() {
        ShizukuSettings.getPreferences()?.edit()?.remove(PREF_AUDIT_LOG)?.apply()
    }

    fun exportAuditReport(): String {
        val entries = getAuditLog()
        if (entries.isEmpty()) return "No AI Agent Bridge calls recorded yet."
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return buildString {
            appendLine("=== Shizuku Xtra AI Agent Bridge Audit (${entries.size} events) ===")
            entries.forEach { e ->
                val status = if (e.success) "OK" else "FAIL"
                appendLine("[${fmt.format(Date(e.timestampMs))}] ($status) ${e.source} · ${e.tool}")
                appendLine("  ${e.summary}")
            }
        }.trimEnd()
    }

    // ─── SHIZUKU LIFECYCLE (START / STOP / PAIR) ────────────────────────────

    suspend fun startShizukuService(context: Context, source: String = "Agent"): ModuleControlSnapshot =
        withContext(Dispatchers.IO) {
            if (ShizukuShell.isAvailable()) {
                val msg = "Shizuku is already running."
                recordAudit(source, "startShizuku", msg, true)
                return@withContext ModuleControlSnapshot("shizuku", "start", true, msg)
            }
            val started = runCatching {
                ShizukuReceiverStarter.start(context.applicationContext, forceStart = true)
                true
            }.getOrDefault(false)
            val msg = if (started) {
                "Triggered Shizuku startup sequence (Root / Wireless ADB auto-start). Open Home or Pairing if Wireless Debugging needs pairing."
            } else {
                "Could not auto-start Shizuku in the background. Open Wireless ADB Pairing or Home to start."
            }
            recordAudit(source, "startShizuku", msg, started)
            ModuleControlSnapshot("shizuku", "start", started, msg)
        }

    suspend fun stopShizukuService(source: String = "Agent"): ModuleControlSnapshot =
        withContext(Dispatchers.IO) {
            if (!ShizukuStateMachine.isRunning()) {
                val msg = "Shizuku is already stopped."
                recordAudit(source, "stopShizuku", msg, true)
                return@withContext ModuleControlSnapshot("shizuku", "stop", true, msg)
            }
            val ok = runCatching {
                ShizukuStateMachine.set(ShizukuStateMachine.State.STOPPING)
                Shizuku.exit()
                true
            }.getOrDefault(false)
            val msg = if (ok) "Sent stop signal to Shizuku daemon." else "Failed to stop Shizuku daemon."
            recordAudit(source, "stopShizuku", msg, ok)
            ModuleControlSnapshot("shizuku", "stop", ok, msg)
        }

    fun preparePairingFlow(context: Context, source: String = "Agent"): Pair<String, PendingIntent?> {
        val pi = createModulePendingIntent(context, "pairing")
        val msg = "Prepared Wireless ADB Pairing flow for Shizuku."
        recordAudit(source, "pairShizuku", msg, pi != null)
        return msg to pi
    }

    // ─── PRIVILEGED TERMINAL EXECUTION (OPT-IN / UNSHACKLED) ─────────────────

    suspend fun runTerminalCommand(
        command: String,
        source: String = "Agent"
    ): TerminalExecSnapshot = withContext(Dispatchers.IO) {
        val cmd = command.trim()
        if (cmd.isEmpty()) {
            return@withContext TerminalExecSnapshot(false, -1, "Command must not be empty.")
        }
        val unshackled = isUnshackledMode()
        if (!unshackled && DANGEROUS_SHELL_PATTERNS.any { it.containsMatchIn(cmd) }) {
            val msg = "Blocked potentially destructive shell command (Guidance Mode active)."
            recordAudit(source, "runTerminalCommand", "$msg ($cmd)", false)
            return@withContext TerminalExecSnapshot(false, -2, msg)
        }
        if (!ShizukuShell.isAvailable()) {
            val msg = "Shizuku is not running. Start or pair Shizuku first."
            recordAudit(source, "runTerminalCommand", msg, false)
            return@withContext TerminalExecSnapshot(false, -3, msg)
        }
        val res = ShizukuShell.exec(cmd, timeoutMs = 15_000L)
        val out = res.combined.trim().ifBlank { if (res.isSuccess) "(no output)" else "Exit code ${res.exitCode}" }.take(2400)
        val auditPrefix = if (unshackled) "[UNSHACKLED] " else ""
        recordAudit(source, "runTerminalCommand", "$auditPrefix${cmd.take(60)} -> exit=${res.exitCode}", res.isSuccess)
        TerminalExecSnapshot(res.isSuccess, res.exitCode, out)
    }

    // ─── SHARED CAPABILITY EXECUTORS ────────────────────────────────────────

    suspend fun inspectStatus(context: Context, source: String = "Agent"): ShizukuStatusSnapshot =
        withContext(Dispatchers.IO) {
            val running = ShizukuShell.isAvailable()
            val uid = if (running) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1
            val privilegeLabel = when {
                !running -> "Stopped"
                uid == 0 -> "Root (UID 0)"
                uid == 2000 -> "ADB Shell (UID 2000)"
                uid > 0 -> "UID $uid"
                else -> "Active"
            }
            val profile = DeviceProfileDetector.detect()
            val overridesCount = runCatching {
                if (running) ActiveOverridesEngine.collect(context, forceRefresh = false).activeCount else 0
            }.getOrDefault(0)
            val cachedHealth = HealthMonitorEngine.getCachedSummary()
            val setupIntent = if (!running) createModulePendingIntent(context, "pairing") else null
            val summary = buildString {
                append("Shizuku is ${if (running) "running ($privilegeLabel)" else "not running"}")
                append(" on ${profile.manufacturer} ${profile.model} (${profile.shortBadge}).")
                if (cachedHealth.score >= 0) {
                    append(" Last health score: ${cachedHealth.score}/100.")
                }
                if (overridesCount > 0) {
                    append(" Active overrides: $overridesCount.")
                }
                if (isUnshackledMode()) {
                    append(" [UNSHACKLED AI MODE ACTIVE — guidance & blocklists disabled]")
                }
            }
            recordAudit(source, "getShizukuStatus", summary, true)
            ShizukuStatusSnapshot(
                isRunning = running,
                uid = uid,
                privilegeLevel = privilegeLabel,
                deviceLabel = "${profile.manufacturer} ${profile.model}",
                activeOverridesCount = overridesCount,
                lastHealthScore = cachedHealth.score,
                summary = summary,
                setupOrPairingIntent = setupIntent
            )
        }

    suspend fun runDiagnostics(
        context: Context,
        autoFix: Boolean,
        source: String = "Agent"
    ): SystemDiagnosticsSnapshot = withContext(Dispatchers.IO) {
        val report: HealthMonitorEngine.SystemHealthReport
        val fixedCount: Int
        if (autoFix) {
            val (fixed, updated) = HealthMonitorEngine.autoFixAllIssues(context)
            fixedCount = fixed
            report = updated
        } else {
            fixedCount = 0
            report = HealthMonitorEngine.runFullHealthCheck(context)
        }
        val issues = report.checks
            .filter { it.state != HealthMonitorEngine.HealthState.HEALTHY }
            .map { "${it.title} [${it.state.name}]: ${it.detail}" }
        val summary = buildString {
            append("Health Score: ${report.overallScore}/100 (${report.healthyCount}/${report.checks.size} domains healthy).")
            if (autoFix) append(" Auto-fixed $fixedCount issue(s).")
            if (issues.isNotEmpty()) {
                append(" Issues: ${issues.take(5).joinToString(" | ")}")
            }
        }
        recordAudit(source, if (autoFix) "runSystemDiagnostics(autoFix)" else "runSystemDiagnostics", summary, true)
        SystemDiagnosticsSnapshot(
            score = report.overallScore,
            healthyDomains = report.healthyCount,
            totalDomains = report.checks.size,
            autoFixedCount = fixedCount,
            heapUsedMb = report.heapUsedMb,
            unresolvedCrashes = report.unresolvedCrashCount,
            issues = issues,
            summary = summary
        )
    }

    suspend fun collectTelemetry(context: Context, source: String = "Agent"): DeviceTelemetrySnapshot =
        withContext(Dispatchers.IO) {
            val info = DeviceInfoEngine.collect(context)
            val bat = if (ShizukuShell.isAvailable()) {
                runCatching { BatteryMonitorEngine.loadHardwareSnapshot() }.getOrNull()
            } else null

            val highlights = info.rows.take(28).map { "${it.label}: ${it.value}" }
            val batteryLine = if (bat != null) {
                "${bat.level}% · ${String.format(Locale.US, "%.1f°C", bat.tempC)} · ${bat.statusLabel} · Doze: ${bat.dozeState}"
            } else {
                "Battery hardware probe requires active Shizuku"
            }
            val summary = "${info.profile.manufacturer} ${info.profile.model} (${info.profile.shortBadge}) · ${info.rows.size} metrics · Battery: $batteryLine"
            recordAudit(source, "getDeviceTelemetry", summary, true)
            DeviceTelemetrySnapshot(
                deviceModel = "${info.profile.manufacturer} ${info.profile.model}",
                romBadge = info.profile.shortBadge,
                androidVersion = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                batterySummary = batteryLine,
                totalMetricsCollected = info.rows.size,
                keyMetrics = highlights,
                summary = summary
            )
        }

    fun readRecentLogs(limit: Int, source: String = "Agent"): DiagnosticsLogSnapshot {
        val safeLimit = limit.coerceIn(1, 50)
        val entries = DiagnosticsLogStore.getEntries().take(safeLimit)
        recordAudit(source, "getRecentDiagnosticsLogs", "Returned ${entries.size} log entry(ies)", true)
        return DiagnosticsLogSnapshot(
            entryCount = entries.size,
            entries = entries
        )
    }

    fun listAutomations(context: Context, source: String = "Agent"): List<AutomationItemInfo> {
        val rules = AutomationEngine.getRules(context)
        recordAudit(source, "listAutomations", "Listed ${rules.size} automation(s)", true)
        return rules.map { r ->
            AutomationItemInfo(
                id = r.id,
                name = r.name,
                description = r.description,
                category = r.category.name,
                trigger = r.trigger.name,
                enabled = r.enabled
            )
        }
    }

    suspend fun runAutomation(
        context: Context,
        idOrName: String,
        source: String = "Agent"
    ): AutomationRunSnapshot? = withContext(Dispatchers.IO) {
        val q = idOrName.trim()
        val rules = AutomationEngine.getRules(context)
        val match = rules.firstOrNull { it.id.equals(q, ignoreCase = true) }
            ?: rules.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: rules.firstOrNull { it.name.contains(q, ignoreCase = true) }
            ?: return@withContext null

        val ran = AutomationEngine.runRule(context, match.id, triggerSource = source)
            ?: return@withContext null
        val ok = ran.lastExitCode == 0
        val out = ran.lastOutput.trim().ifBlank { if (ok) "Completed cleanly" else "Exit code ${ran.lastExitCode}" }
        recordAudit(source, "runAutomation(${ran.name})", "exit=${ran.lastExitCode} · ${out.take(120)}", ok)
        AutomationRunSnapshot(
            id = ran.id,
            name = ran.name,
            success = ok,
            exitCode = ran.lastExitCode,
            output = out.take(1600)
        )
    }

    fun listAllModules(source: String = "Agent"): List<String> {
        val catalog = listOf(
            "home | Home & Shizuku Service Control",
            "pairing | Wireless ADB Pairing & Setup",
            "terminal | Privileged Interactive Shell Terminal",
            "health | 18-Domain System Health Monitor & Auto-Fix",
            "diagnostics | Live Diagnostics & Logcat Stream",
            "automation | Scheduled & On-Connect Automations",
            "firewall | Per-App Network Firewall (Blocklist / Lockdown)",
            "freezer | App Freezer & Deep Hibernation",
            "debloater | System & User App Debloater",
            "battery | Battery Hardware, Drainers, WakeLocks & Doze",
            "device_info | Hardware, Kernel, Radio & System Telemetry",
            "storage | Storage, Cache & Orphan Folder Analyzer",
            "autostart | Boot Receivers & JobScheduler Manager",
            "permissions | Runtime Permissions & AppOps Manager",
            "profiles | One-Tap System Profiles (Gaming, Battery, Privacy, Focus)",
            "network | Private DNS & Tracker Blocker",
            "secret_lab | Secret Lab (Ghost Mode, Screen X-Ray, Stealth & Recon)",
            "updater | App Updater & Repository Auto-Scraper",
            "clipboard | Clipboard Guardian Plugin",
            "links | Link Interceptor Plugin",
            "ai_agent | AI Agent Bridge Plugin",
            "settings | App Settings, Themes, Fonts & Plugins"
        )
        recordAudit(source, "listModules", "Explored ${catalog.size} modules", true)
        return catalog
    }

    suspend fun controlModule(
        context: Context,
        module: String,
        action: String,
        source: String = "Agent"
    ): ModuleControlSnapshot = withContext(Dispatchers.IO) {
        val mod = module.trim().lowercase(Locale.US)
        val act = action.trim().lowercase(Locale.US)
        val enable = act in setOf("on", "enable", "enabled", "start", "true", "active")
        val disable = act in setOf("off", "disable", "disabled", "stop", "false", "inactive")

        val (ok, msg) = when (mod) {
            "shizuku" -> {
                if (enable) {
                    val r = startShizukuService(context, source)
                    return@withContext r
                } else if (disable) {
                    val r = stopShizukuService(source)
                    return@withContext r
                } else false to "Use action 'start' or 'stop' for shizuku"
            }
            "ghost_mode", "ghost" -> {
                if (!enable && !disable) false to "Use action 'on' or 'off' for ghost_mode"
                else GhostModeEngine.setGhostMode(context, enable)
            }
            "firewall" -> {
                val targetMode = when {
                    act == "lockdown" || act == "allowlist" || act == "whitelist" -> FirewallMode.ALLOWLIST_LOCKDOWN
                    act == "blocklist" || act == "blacklist" || enable || disable -> FirewallMode.BLOCKLIST
                    else -> null
                }
                if (targetMode == null) {
                    false to "Use action 'blocklist' or 'lockdown' for firewall"
                } else {
                    val res = FirewallManager.setMode(context, targetMode)
                    res.isSuccess to "Firewall set to ${targetMode.label}"
                }
            }
            "private_dns", "dns" -> {
                val preset = when {
                    disable || act == "auto" -> TrackerCatalog.DnsPreset(
                        id = "system_auto",
                        title = "Automatic (System)",
                        subtitle = "System opportunistic DNS",
                        mode = "opportunistic",
                        hostname = ""
                    )
                    else -> TrackerCatalog.DNS_PRESETS.firstOrNull { p ->
                        p.id.contains(act, ignoreCase = true) ||
                            p.title.contains(act, ignoreCase = true) ||
                            p.hostname.equals(act, ignoreCase = true)
                    } ?: if (enable) TrackerCatalog.DNS_PRESETS.firstOrNull { it.id.contains("adguard", true) }
                        ?: TrackerCatalog.DNS_PRESETS.firstOrNull()
                    else null
                }
                if (preset == null) {
                    false to "Use action 'adguard', 'cloudflare', 'quad9', 'mullvad', 'google', or 'off' for private_dns"
                } else {
                    val res = DeviceProtectionEngine.setPrivateDns(preset)
                    res.isSuccess to "Private DNS set to ${preset.title}"
                }
            }
            "clipboard_guardian", "clipboard" -> {
                when {
                    act == "wipe" -> {
                        ClipboardGuardianEngine.wipeClipboardNow(context)
                        ClipboardGuardianEngine.recordWipe(false)
                        true to "Clipboard wiped"
                    }
                    enable -> {
                        ClipboardGuardianService.start(context)
                        true to "Clipboard Guardian started"
                    }
                    disable -> {
                        ClipboardGuardianService.stop(context)
                        true to "Clipboard Guardian stopped"
                    }
                    else -> false to "Use action 'on', 'off', or 'wipe' for clipboard_guardian"
                }
            }
            "link_interceptor", "links" -> {
                if (!enable && !disable) false to "Use action 'on' or 'off' for link_interceptor"
                else {
                    LinkInterceptorEngine.setInterceptorEnabled(context, enable)
                    true to "Link Interceptor ${if (enable) "enabled" else "disabled"}"
                }
            }
            "system_profile", "profile" -> {
                val profileId = SystemProfilesEngine.ProfileId.entries.firstOrNull {
                    it.name.equals(act, ignoreCase = true) || it.id.equals(act, ignoreCase = true)
                }
                if (profileId == null) {
                    val valid = SystemProfilesEngine.ProfileId.entries.joinToString(", ") { it.id }
                    false to "Unknown profile '$action'. Available: $valid"
                } else {
                    val res = SystemProfilesEngine.applyProfile(context, profileId)
                    res.success to res.message
                }
            }
            "battery_saver" -> {
                if (!enable && !disable) false to "Use action 'on' or 'off' for battery_saver"
                else {
                    val res = BatteryMonitorEngine.setBatterySaver(enable)
                    res.isSuccess to "System Battery Saver ${if (enable) "enabled" else "disabled"}"
                }
            }
            "deep_doze", "doze" -> {
                if (!enable && !disable) false to "Use action 'on' or 'off' for deep_doze"
                else {
                    val res = BatteryMonitorEngine.setDeepDoze(enable)
                    res.isSuccess to "Deep Doze ${if (enable) "forced idle" else "restored"}"
                }
            }
            else -> false to "Unsupported module '$module'. Supported: shizuku, ghost_mode, firewall, private_dns, clipboard_guardian, link_interceptor, system_profile, battery_saver, deep_doze"
        }

        recordAudit(source, "controlModule($mod -> $act)", msg, ok)
        ModuleControlSnapshot(
            module = mod,
            action = act,
            success = ok,
            message = msg
        )
    }

    suspend fun manageApp(
        context: Context,
        packageName: String,
        action: String,
        source: String = "Agent"
    ): ModuleControlSnapshot = withContext(Dispatchers.IO) {
        val pkg = packageName.trim()
        val act = action.trim().lowercase(Locale.US)
        if (!pkg.contains('.') || pkg.contains(' ')) {
            return@withContext ModuleControlSnapshot(pkg, act, false, "Invalid package name '$pkg'.")
        }
        val (ok, msg) = when (act) {
            "freeze", "suspend" -> {
                val res = AppFreezerManager.suspendPackage(pkg, suspend = true)
                res.isSuccess to "Suspended $pkg"
            }
            "unfreeze", "unsuspend" -> {
                val res = AppFreezerManager.deepFreezePackage(pkg, freeze = false)
                res.isSuccess to "Unfroze $pkg"
            }
            "clear_cache", "cache" -> {
                val res = StorageAnalyzerEngine.clearAppCache(pkg)
                res.isSuccess to "Cleared cache for $pkg"
            }
            "force_stop", "stop" -> {
                val res = ShizukuShell.exec("am force-stop ${ShizukuShell.shellQuote(pkg)}")
                res.isSuccess to "Force-stopped $pkg"
            }
            "disable" -> {
                if (!isUnshackledMode()) {
                    false to "Action 'disable' requires Unshackled AI Mode."
                } else {
                    val res = ShizukuShell.exec("pm disable-user --user 0 ${ShizukuShell.shellQuote(pkg)}")
                    res.isSuccess to if (res.isSuccess) "[UNSHACKLED] Disabled $pkg" else res.combined.take(140)
                }
            }
            "enable" -> {
                if (!isUnshackledMode()) {
                    false to "Action 'enable' requires Unshackled AI Mode."
                } else {
                    val res = ShizukuShell.exec("pm enable ${ShizukuShell.shellQuote(pkg)}")
                    res.isSuccess to if (res.isSuccess) "[UNSHACKLED] Enabled $pkg" else res.combined.take(140)
                }
            }
            "clear_data", "wipe_data" -> {
                if (!isUnshackledMode()) {
                    false to "Action 'clear_data' requires Unshackled AI Mode."
                } else {
                    val res = ShizukuShell.exec("pm clear ${ShizukuShell.shellQuote(pkg)}")
                    res.isSuccess to if (res.isSuccess) "[UNSHACKLED] Wiped data for $pkg" else res.combined.take(140)
                }
            }
            "uninstall" -> {
                if (!isUnshackledMode()) {
                    false to "Action 'uninstall' requires Unshackled AI Mode."
                } else {
                    val res = ShizukuShell.exec("pm uninstall --user 0 ${ShizukuShell.shellQuote(pkg)}")
                    res.isSuccess to if (res.isSuccess) "[UNSHACKLED] Uninstalled $pkg (user 0)" else res.combined.take(140)
                }
            }
            else -> {
                val allowed = if (isUnshackledMode()) {
                    "freeze, unfreeze, clear_cache, force_stop, disable, enable, clear_data, uninstall"
                } else {
                    "freeze, unfreeze, clear_cache, force_stop"
                }
                false to "Unsupported app action '$action'. Use: $allowed"
            }
        }
        recordAudit(source, "manageApp($pkg -> $act)", msg, ok)
        ModuleControlSnapshot(pkg, act, ok, msg)
    }

    suspend fun cleanStorageCaches(source: String = "Agent"): ModuleControlSnapshot =
        withContext(Dispatchers.IO) {
            if (!ShizukuShell.isAvailable()) {
                return@withContext ModuleControlSnapshot("storage", "clean_caches", false, "Shizuku is not running.")
            }
            val res = StorageAnalyzerEngine.trimGlobalCaches()
            val msg = if (res.isSuccess) "Trimmed system and external app caches cleanly." else res.combined.take(140)
            recordAudit(source, "cleanStorageCaches", msg, res.isSuccess)
            ModuleControlSnapshot("storage", "clean_caches", res.isSuccess, msg)
        }

    suspend fun runScreenXrayCapture(source: String = "Agent"): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val res = ShizukuSecretLabEngine.captureScreenXrayWithMode(
                delaySeconds = 0,
                mode = ShizukuSecretLabEngine.XrayCaptureMode.AUTO_SCROLL,
                maxScrollPages = 10
            )
            val ok = res.extractedTexts.isNotEmpty()
            val body = if (ok) {
                buildString {
                    appendLine("Captured ${res.extractedTexts.size} items (${res.captureEngine}):")
                    res.extractedTexts.take(40).forEach { appendLine("• $it") }
                }.trimEnd()
            } else {
                res.rawTreeSummary
            }
            recordAudit(source, "runScreenXray", if (ok) "${res.extractedTexts.size} items captured" else body.take(120), ok)
            ok to body
        }

    fun resolveModuleActivityClass(target: String): Pair<String, Class<*>>? {
        return when (target.trim().lowercase(Locale.US)) {
            "home", "start", "shizuku" -> "Home" to MainActivity::class.java
            "pairing", "pair", "wireless_adb", "adb" -> "Wireless ADB Pairing" to AdbPairingTutorialActivity::class.java
            "terminal", "shell", "rish" -> "Terminal" to RishTerminalActivity::class.java
            "health", "autofix" -> "Health Monitor" to HealthMonitorActivity::class.java
            "diagnostics", "logs", "logcat" -> "Live Diagnostics" to AppLiveLogActivity::class.java
            "firewall" -> "Firewall" to FirewallActivity::class.java
            "freezer", "hibernate" -> "App Freezer" to AppFreezerActivity::class.java
            "debloater", "bloat" -> "App Debloater" to DebloaterActivity::class.java
            "battery" -> "Battery Monitor" to BatteryMonitorActivity::class.java
            "device_info", "device", "hardware" -> "Device Info" to DeviceInfoActivity::class.java
            "automation", "automations" -> "Automations" to AutomationActivity::class.java
            "secret_lab", "lab", "xray", "ghost" -> "Secret Lab" to ShizukuSecretLabActivity::class.java
            "updater", "updates" -> "App Updater" to AppUpdaterActivity::class.java
            "permissions", "appops" -> "App Permissions" to PermissionManagerActivity::class.java
            "autostart", "boot" -> "Auto-Start Manager" to AutoStartActivity::class.java
            "storage", "cache" -> "Storage Analyzer" to StorageAnalyzerActivity::class.java
            "profiles", "system_profiles" -> "System Profiles" to SystemProfilesActivity::class.java
            "network", "dns", "security" -> "Network Security" to NetworkSecurityActivity::class.java
            "clipboard", "clipboard_guardian" -> "Clipboard Guardian" to ClipboardGuardianActivity::class.java
            "links", "link_interceptor" -> "Link Interceptor" to LinkInterceptorActivity::class.java
            "ai_agent", "agent" -> "AI Agent Bridge" to AiAgentBridgeActivity::class.java
            "settings" -> "Settings" to SettingsActivity::class.java
            else -> null
        }
    }

    fun createModulePendingIntent(context: Context, target: String): PendingIntent? {
        val (_, cls) = resolveModuleActivityClass(target) ?: return null
        val intent = Intent(context, cls).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            cls.name.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    /**
     * Built-in on-device natural-language command router used by the plugin's live console,
     * Google / Gemini App Actions trampoline, and the authenticated local AI bridge receiver.
     */
    suspend fun executeNaturalCommand(
        context: Context,
        rawPrompt: String,
        source: String = "Local Console"
    ): CommandExecutionResult = withContext(Dispatchers.IO) {
        val q = rawPrompt.trim()
        val lower = q.lowercase(Locale.US)
        if (lower.isBlank()) {
            return@withContext CommandExecutionResult(false, "Empty Command", "Enter a command or tap a quick action.")
        }

        return@withContext when {
            lower.startsWith("term ") || lower.startsWith("shell ") || lower.startsWith("sh ") -> {
                if (!isTerminalAllowed()) {
                    CommandExecutionResult(
                        false,
                        "Terminal Access Disabled",
                        "Enable 'Privileged Terminal (Opt-In)' below to let AI run shell commands."
                    )
                } else {
                    val cmd = q.substringAfter(' ').trim()
                    val r = runTerminalCommand(cmd, source)
                    CommandExecutionResult(r.success, "Terminal (exit ${r.exitCode})", r.output)
                }
            }
            lower == "start shizuku" || lower == "start" -> {
                val r = startShizukuService(context, source)
                CommandExecutionResult(r.success, "Start Shizuku", r.message)
            }
            lower == "stop shizuku" || lower == "stop" -> {
                val r = stopShizukuService(source)
                CommandExecutionResult(r.success, "Stop Shizuku", r.message)
            }
            lower.contains("pair") || lower.contains("wireless adb") -> {
                val (msg, pi) = preparePairingFlow(context, source)
                runCatching { pi?.send() }
                CommandExecutionResult(true, "Wireless ADB Pairing", msg, "pairing")
            }
            lower.contains("explore") || lower.contains("list modules") || lower == "modules" -> {
                val mods = listAllModules(source)
                CommandExecutionResult(true, "Shizuku Xtra Modules (${mods.size})", mods.joinToString("\n") { "• $it" })
            }
            lower.contains("clean cache") || lower.contains("trim cache") -> {
                val r = cleanStorageCaches(source)
                CommandExecutionResult(r.success, "Storage Cache Sweep", r.message)
            }
            lower == "xray" || lower.contains("screen xray") -> {
                val (ok, body) = runScreenXrayCapture(source)
                CommandExecutionResult(ok, "Screen X-Ray", body)
            }
            lower.startsWith("freeze ") -> {
                val r = manageApp(context, q.substring(7), "freeze", source)
                CommandExecutionResult(r.success, "Freeze App", r.message)
            }
            lower.startsWith("unfreeze ") -> {
                val r = manageApp(context, q.substring(9), "unfreeze", source)
                CommandExecutionResult(r.success, "Unfreeze App", r.message)
            }
            lower.contains("autofix") || lower.contains("auto-fix") || lower.contains("heal") ||
                (lower.contains("fix") && (lower.contains("health") || lower.contains("issue") || lower.contains("all"))) -> {
                val diag = runDiagnostics(context, autoFix = true, source = source)
                CommandExecutionResult(true, "Health Auto-Fix (${diag.score}/100)", formatDiagOutput(diag))
            }
            lower.contains("health") || lower.contains("diagnostic") || lower.contains("audit") -> {
                if (lower.contains("log")) {
                    val logs = readRecentLogs(20, source = source)
                    val body = if (logs.entries.isEmpty()) "No diagnostic logs recorded yet."
                    else logs.entries.joinToString("\n")
                    CommandExecutionResult(true, "Recent Diagnostic Logs (${logs.entryCount})", body)
                } else {
                    val diag = runDiagnostics(context, autoFix = false, source = source)
                    CommandExecutionResult(true, "System Diagnostics (${diag.score}/100)", formatDiagOutput(diag))
                }
            }
            lower.contains("status") || lower.contains("shizuku running") -> {
                val st = inspectStatus(context, source = source)
                CommandExecutionResult(true, "Shizuku Status", st.summary)
            }
            lower.contains("device") || lower.contains("telemetry") || lower.contains("battery") || lower.contains("hardware") -> {
                val tel = collectTelemetry(context, source = source)
                val body = buildString {
                    appendLine(tel.summary)
                    appendLine()
                    tel.keyMetrics.take(16).forEach { appendLine("• $it") }
                }.trimEnd()
                CommandExecutionResult(true, "Device Telemetry", body)
            }
            lower.contains("list automation") || lower == "automations" -> {
                val list = listAutomations(context, source = source)
                val body = if (list.isEmpty()) "No automations configured."
                else list.joinToString("\n") { "• ${it.name} (${it.trigger}) [${it.id}]" }
                CommandExecutionResult(true, "Automations (${list.size})", body)
            }
            lower.startsWith("run ") -> {
                val target = q.substring(4).trim()
                val res = runAutomation(context, target, source = source)
                if (res == null) {
                    CommandExecutionResult(false, "Automation Not Found", "No automation matching '$target'. Try 'list automations'.")
                } else {
                    CommandExecutionResult(res.success, "Ran: ${res.name}", res.output)
                }
            }
            lower.contains("ghost") && (lower.contains("on") || lower.contains("enable")) -> {
                val r = controlModule(context, "ghost_mode", "on", source)
                CommandExecutionResult(r.success, "Ghost Mode", r.message)
            }
            lower.contains("ghost") && (lower.contains("off") || lower.contains("disable")) -> {
                val r = controlModule(context, "ghost_mode", "off", source)
                CommandExecutionResult(r.success, "Ghost Mode", r.message)
            }
            lower.contains("wipe clipboard") || lower.contains("clear clipboard") -> {
                val r = controlModule(context, "clipboard_guardian", "wipe", source)
                CommandExecutionResult(r.success, "Clipboard Wipe", r.message)
            }
            lower.startsWith("open ") || lower.startsWith("launch ") -> {
                val target = lower.substringAfter(' ').trim().replace(' ', '_')
                val resolved = resolveModuleActivityClass(target)
                if (resolved != null) {
                    runCatching { createModulePendingIntent(context, target)?.send() }
                    recordAudit(source, "openModuleScreen($target)", "Opened ${resolved.first}", true)
                    CommandExecutionResult(true, "Opened ${resolved.first}", "Launched ${resolved.first} live on screen.", target)
                } else {
                    CommandExecutionResult(false, "Unknown Screen", "Try: open pairing, terminal, health, firewall, freezer, battery, device_info, automation, secret_lab, updater, settings.")
                }
            }
            else -> {
                val st = inspectStatus(context, source = source)
                CommandExecutionResult(
                    true,
                    "AI Bridge Ready",
                    "${st.summary}\n\nCommands:\n• start shizuku / stop shizuku / pair adb\n• status / explore / run diagnostics / autofix health\n• device info / clean cache / xray\n• list automations / run <name>\n• term <shell command> (when Terminal access is enabled)\n• open <module> (terminal, pairing, firewall, secret_lab…)"
                )
            }
        }
    }

    private fun formatDiagOutput(diag: SystemDiagnosticsSnapshot): String = buildString {
        appendLine(diag.summary)
        appendLine("Heap: ${diag.heapUsedMb} MB · Unresolved crashes: ${diag.unresolvedCrashes}")
        if (diag.issues.isNotEmpty()) {
            appendLine()
            diag.issues.forEach { appendLine("• $it") }
        }
    }.trimEnd()
}

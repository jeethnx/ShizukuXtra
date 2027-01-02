package moe.shizuku.manager.plugins.aiagent

import android.app.PendingIntent

/** Live status snapshot of the Shizuku daemon and device host. */
data class ShizukuStatusSnapshot(
    val isRunning: Boolean,
    val uid: Int,
    val privilegeLevel: String,
    val deviceLabel: String,
    val activeOverridesCount: Int,
    val lastHealthScore: Int,
    val summary: String,
    val setupOrPairingIntent: PendingIntent? = null
)

/** Result of a 16-domain system health diagnostic check and optional auto-fix pass. */
data class SystemDiagnosticsSnapshot(
    val score: Int,
    val healthyDomains: Int,
    val totalDomains: Int,
    val autoFixedCount: Int,
    val heapUsedMb: Int,
    val unresolvedCrashes: Int,
    val issues: List<String>,
    val summary: String
)

/** Device hardware, ROM, and battery telemetry snapshot. */
data class DeviceTelemetrySnapshot(
    val deviceModel: String,
    val romBadge: String,
    val androidVersion: String,
    val batterySummary: String,
    val totalMetricsCollected: Int,
    val keyMetrics: List<String>,
    val summary: String
)

/** Recent safe diagnostic log entries from Shizuku Xtra. */
data class DiagnosticsLogSnapshot(
    val entryCount: Int,
    val entries: List<String>
)

/** Metadata for a single user-configured Shizuku Xtra automation rule. */
data class AutomationItemInfo(
    val id: String,
    val name: String,
    val description: String,
    val category: String,
    val trigger: String,
    val enabled: Boolean
)

/** Execution outcome after running a Shizuku Xtra automation rule. */
data class AutomationRunSnapshot(
    val id: String,
    val name: String,
    val success: Boolean,
    val exitCode: Int,
    val output: String
)

/** Result of controlling an operational Shizuku Xtra module. */
data class ModuleControlSnapshot(
    val module: String,
    val action: String,
    val success: Boolean,
    val message: String
)

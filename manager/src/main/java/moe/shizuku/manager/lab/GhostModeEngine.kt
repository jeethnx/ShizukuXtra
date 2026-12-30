package moe.shizuku.manager.lab

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.ShizukuShell
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ghost Mode Engine — Keep 5G/LTE Mobile Data & Wi-Fi 100% online while blocking incoming voice calls.
 *
 * Uses Shizuku (uid=2000) to bind Android's native Telecom CallScreeningService role & OEM screener
 * (`cmd role add-role-holder android.app.role.CALL_SCREENING` + `cmd telecom set-test-call-screening-app`),
 * allowing [GhostCallScreeningService] to silently block/reject incoming calls at the Telecom layer
 * without ever toggling Airplane Mode or interrupting mobile data packets.
 */
object GhostModeEngine {

    private const val PREF_GHOST_ENABLED = "secret_lab_ghost_mode_enabled"
    private const val PREF_GHOST_REJECT_CALL = "secret_lab_ghost_mode_reject_call"
    private const val PREF_GHOST_PREV_SCREENER = "secret_lab_ghost_mode_prev_screener"
    private const val PREF_GHOST_BLOCKED_COUNT = "secret_lab_ghost_mode_blocked_count"
    private const val PREF_GHOST_LOG_JSON = "secret_lab_ghost_mode_log_json"

    data class BlockedCallRecord(
        val timestampMs: Long,
        val handle: String,
        val actionTaken: String
    )

    data class GhostStatus(
        val enabled: Boolean,
        val rejectCalls: Boolean,
        val roleBound: Boolean,
        val dataSummary: String,
        val blockedCount: Int
    )

    fun isGhostModeEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_GHOST_ENABLED, false) ?: false

    fun isRejectMode(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_GHOST_REJECT_CALL, true) ?: true

    fun setRejectMode(reject: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_GHOST_REJECT_CALL, reject)?.apply()
    }

    fun getBlockedCount(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_GHOST_BLOCKED_COUNT, 0) ?: 0

    fun recordBlockedCall(handle: String, actionTaken: String) {
        val prefs = ShizukuSettings.getPreferences() ?: return
        val nextCount = getBlockedCount() + 1
        val existing = getBlockedCallLog().toMutableList()
        existing.add(0, BlockedCallRecord(System.currentTimeMillis(), handle, actionTaken))
        val trimmed = existing.take(40)
        val arr = JSONArray()
        trimmed.forEach { rec ->
            arr.put(
                JSONObject()
                    .put("ts", rec.timestampMs)
                    .put("handle", rec.handle)
                    .put("act", rec.actionTaken)
            )
        }
        prefs.edit()
            .putInt(PREF_GHOST_BLOCKED_COUNT, nextCount)
            .putString(PREF_GHOST_LOG_JSON, arr.toString())
            .apply()
    }

    fun getBlockedCallLog(): List<BlockedCallRecord> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_GHOST_LOG_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        BlockedCallRecord(
                            timestampMs = o.optLong("ts"),
                            handle = o.optString("handle", "Unknown / Private"),
                            actionTaken = o.optString("act", "Blocked")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clearBlockedCallLog() {
        ShizukuSettings.getPreferences()?.edit()
            ?.putInt(PREF_GHOST_BLOCKED_COUNT, 0)
            ?.remove(PREF_GHOST_LOG_JSON)
            ?.apply()
    }

    fun formatBlockedLogReport(): String {
        val records = getBlockedCallLog()
        if (records.isEmpty()) {
            return "No incoming calls deflected yet while Ghost Mode was active.\n\nWhen Ghost Mode is ON, cellular/VoLTE/Wi-Fi calls are intercepted silently at the Telecom layer while your mobile data and Wi-Fi stay 100% online."
        }
        val fmt = SimpleDateFormat("dd MMM yyyy · HH:mm:ss", Locale.getDefault())
        return buildString {
            appendLine("=== GHOST MODE DEFLECTED CALLS (${records.size}) ===")
            appendLine()
            records.forEach { r ->
                appendLine("${fmt.format(Date(r.timestampMs))}")
                appendLine("  Caller : ${r.handle}")
                appendLine("  Action : ${r.actionTaken}")
                appendLine()
            }
        }.trimEnd()
    }

    fun describeLiveDataState(context: Context): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "Data Ready"
        val active = cm.activeNetwork
        val caps = if (active != null) cm.getNetworkCapabilities(active) else null
        return when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi + Cellular ONLINE"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data ONLINE"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi ONLINE"
            else -> "Network ONLINE"
        }
    }

    suspend fun inspectStatus(context: Context): GhostStatus = withContext(Dispatchers.IO) {
        val enabled = isGhostModeEnabled()
        val dataSummary = describeLiveDataState(context)
        val pkg = context.packageName
        var roleBound = false
        if (ShizukuShell.isAvailable()) {
            val holders = ShizukuShell.exec("cmd role get-role-holders android.app.role.CALL_SCREENING 2>/dev/null").stdout
            roleBound = holders.contains(pkg)
        }
        GhostStatus(
            enabled = enabled,
            rejectCalls = isRejectMode(),
            roleBound = roleBound,
            dataSummary = dataSummary,
            blockedCount = getBlockedCount()
        )
    }

    suspend fun setGhostMode(context: Context, enable: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!ShizukuShell.isAvailable()) {
            return@withContext false to "Start Shizuku first to bind Telecom Call Screening"
        }
        val pkg = context.packageName
        val prefs = ShizukuSettings.getPreferences()

        if (enable) {
            // Remember the user's previous call screener so turning Ghost Mode off restores it cleanly
            val prev = ShizukuShell.exec("cmd role get-role-holders --user 0 android.app.role.CALL_SCREENING 2>/dev/null || cmd role get-role-holders android.app.role.CALL_SCREENING 2>/dev/null")
                .stdout.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && it != pkg }.orEmpty()
            if (prev.isNotEmpty()) {
                prefs?.edit()?.putString(PREF_GHOST_PREV_SCREENER, prev)?.apply()
            }

            val cmd = buildString {
                append("cmd role set-bypassing-role-qualification true 2>/dev/null; ")
                append("cmd role add-role-holder --user 0 android.app.role.CALL_SCREENING $pkg 2>&1 || cmd role add-role-holder android.app.role.CALL_SCREENING $pkg 2>&1; ")
                append("cmd telecom set-test-call-screening-app $pkg 2>&1; ")
                append("cmd telecom set-test-oem-call-screening-app $pkg 2>/dev/null; ")
                append("cmd role set-bypassing-role-qualification false 2>/dev/null")
            }
            val res = ShizukuShell.exec(cmd)
            val verifyHolders = ShizukuShell.exec("cmd role get-role-holders --user 0 android.app.role.CALL_SCREENING 2>/dev/null || cmd role get-role-holders android.app.role.CALL_SCREENING 2>/dev/null").stdout
            val bound = verifyHolders.contains(pkg) || res.isSuccess

            if (bound) {
                prefs?.edit()?.putBoolean(PREF_GHOST_ENABLED, true)?.apply()
                val modeLabel = if (isRejectMode()) "Silent Reject" else "Silent Suppress"
                true to "Ghost Mode ON ($modeLabel) · Mobile Data stays 100% online"
            } else {
                false to "Could not bind Call Screening role: ${res.combined.take(120)}"
            }
        } else {
            prefs?.edit()?.putBoolean(PREF_GHOST_ENABLED, false)?.apply()
            val prev = prefs?.getString(PREF_GHOST_PREV_SCREENER, "").orEmpty()
            val cmd = buildString {
                append("cmd telecom set-test-call-screening-app default 2>/dev/null; ")
                append("cmd telecom set-test-oem-call-screening-app default 2>/dev/null; ")
                append("cmd role remove-role-holder --user 0 android.app.role.CALL_SCREENING $pkg 2>/dev/null; ")
                append("cmd role remove-role-holder android.app.role.CALL_SCREENING $pkg 2>/dev/null; ")
                if (prev.isNotBlank() && prev != pkg) {
                    append("cmd role add-role-holder --user 0 android.app.role.CALL_SCREENING $prev 2>/dev/null || cmd role add-role-holder android.app.role.CALL_SCREENING $prev 2>/dev/null")
                }
            }
            ShizukuShell.exec(cmd)
            true to "Ghost Mode OFF · Incoming calls restored normally"
        }
    }
}

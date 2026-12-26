package moe.shizuku.manager.battery

import android.content.Context
import android.content.pm.ApplicationInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.firewall.NetUsageEngine
import moe.shizuku.manager.utils.DiagnosticsLogStore
import moe.shizuku.manager.utils.ShellResult
import moe.shizuku.manager.utils.ShizukuShell
import java.util.Locale
import kotlin.math.abs

data class BatteryHealthMetric(
    val title: String,
    val subtitle: String,
    val detail: String,
    val badge: String,
    val isWarning: Boolean = false
)

data class BatteryHardwareSnapshot(
    val level: Int,
    val scale: Int,
    val statusLabel: String,
    val pluggedLabel: String,
    val healthLabel: String,
    val technology: String,
    val tempC: Float,
    val voltageMv: Int,
    val currentMa: Int?,
    val watts: Float?,
    val cycleCount: Int?,
    val designHealthPct: Int?,
    val lowPowerEnabled: Boolean,
    val dozeState: String,
    val thermalStatus: String,
    val designCapacityMah: Int? = null,
    val actualFullCapacityMah: Int? = null,
    val chargeCounterMah: Int? = null,
    val sohPct: Int? = null,
    val currentAvgMa: Int? = null,
    val maxChargeWatts: Float? = null,
    val chargeType: String = "",
    val capacityLevel: String = "",
    val resistanceMicroOhm: Long? = null,
    val mfgDate: String = "",
    val firstUseDate: String = ""
)

data class AppBatteryDrain(
    val uid: Int,
    val uidTag: String,
    val packageName: String,
    val label: String,
    val estimatedMah: Double,
    val detail: String,
    val isSystem: Boolean
)

data class WakeLockEntry(
    val packageName: String,
    val label: String,
    val wakeLockName: String,
    val durationText: String,
    val count: Int
)

data class BatteryFullReport(
    val hardware: BatteryHardwareSnapshot,
    val topDrainers: List<AppBatteryDrain>,
    val wakeLocks: List<WakeLockEntry>,
    val dozeWhitelist: List<Pair<String, String>>,
    val expandedHealthStats: List<BatteryHealthMetric> = emptyList(),
    val dataConsumers: List<NetUsageEngine.AppDataUsage> = emptyList()
)

/**
 * Shizuku-backed Battery & Power Monitor engine.
 * Reads live hardware metrics from `dumpsys battery` + `/sys/class/power_supply/battery`,
 * parses per-app mAh drain and WakeLock offenders from `dumpsys batterystats --charged`,
 * and provides privileged Doze, Battery Saver, and WakeLock restriction controls.
 */
object BatteryMonitorEngine {

    suspend fun loadHardwareSnapshot(): BatteryHardwareSnapshot = withContext(Dispatchers.IO) {
        val batOut = ShizukuShell.exec(
            "dumpsys battery; " +
                "echo '===SYSFS==='; " +
                "echo curr=$(cat /sys/class/power_supply/battery/current_now 2>/dev/null || echo ''); " +
                "echo curr_avg=$(cat /sys/class/power_supply/battery/current_avg 2>/dev/null || echo ''); " +
                "echo cyc=$(cat /sys/class/power_supply/battery/cycle_count 2>/dev/null || cat /sys/class/power_supply/bms/cycle_count 2>/dev/null || echo ''); " +
                "echo full=$(cat /sys/class/power_supply/battery/charge_full 2>/dev/null || cat /sys/class/power_supply/bms/charge_full 2>/dev/null || echo ''); " +
                "echo design=$(cat /sys/class/power_supply/battery/charge_full_design 2>/dev/null || cat /sys/class/power_supply/bms/charge_full_design 2>/dev/null || echo ''); " +
                "echo counter=$(cat /sys/class/power_supply/battery/charge_counter 2>/dev/null || echo ''); " +
                "echo soh=$(cat /sys/class/power_supply/battery/soh 2>/dev/null || cat /sys/class/power_supply/bms/soh 2>/dev/null || echo ''); " +
                "echo ctype=$(cat /sys/class/power_supply/usb/real_type 2>/dev/null || cat /sys/class/power_supply/battery/charge_type 2>/dev/null || echo ''); " +
                "echo vmax=$(cat /sys/class/power_supply/usb/voltage_max 2>/dev/null || cat /sys/class/power_supply/battery/voltage_max_design 2>/dev/null || echo ''); " +
                "echo imax=$(cat /sys/class/power_supply/usb/current_max 2>/dev/null || echo ''); " +
                "echo caplvl=$(cat /sys/class/power_supply/battery/capacity_level 2>/dev/null || echo ''); " +
                "echo res=$(cat /sys/class/power_supply/bms/resistance 2>/dev/null || cat /sys/class/power_supply/battery/resistance 2>/dev/null || echo ''); " +
                "echo mfg=$(cat /sys/class/power_supply/battery/manufacture_date 2>/dev/null || cat /sys/class/power_supply/bms/manufacture_date 2>/dev/null || echo ''); " +
                "echo firstuse=$(cat /sys/class/power_supply/battery/first_usage_date 2>/dev/null || echo ''); " +
                "echo low_power=$(settings get global low_power 2>/dev/null || echo 0); " +
                "echo doze=$(dumpsys deviceidle get deep 2>/dev/null | head -n 1); " +
                "echo thermal=$(dumpsys thermalservice 2>/dev/null | grep -i 'Current thermal status' | head -n 1)"
        ).stdout

        var level = 0
        var scale = 100
        var statusCode = 1
        var healthCode = 2
        var ac = false
        var usb = false
        var wireless = false
        var tempRaw = 0
        var voltageMv = 0
        var technology = "Li-ion"
        var currRaw: Long? = null
        var currAvgRaw: Long? = null
        var cycleCount: Int? = null
        var chargeFull: Long? = null
        var chargeDesign: Long? = null
        var chargeCounter: Long? = null
        var sohPct: Int? = null
        var chargeType = ""
        var usbVMaxRaw: Long? = null
        var usbIMaxRaw: Long? = null
        var capacityLevel = ""
        var resistanceRaw: Long? = null
        var mfgDate = ""
        var firstUseDate = ""
        var lowPower = false
        var dozeState = "ACTIVE"
        var thermalStatus = "NONE"

        var inSysfs = false
        batOut.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line == "===SYSFS===") {
                inSysfs = true
                return@forEach
            }
            if (!inSysfs) {
                when {
                    line.startsWith("AC powered:") -> ac = line.endsWith("true", true)
                    line.startsWith("USB powered:") -> usb = line.endsWith("true", true)
                    line.startsWith("Wireless powered:") -> wireless = line.endsWith("true", true)
                    line.startsWith("status:") -> statusCode = line.substringAfter(':').trim().toIntOrNull() ?: 1
                    line.startsWith("health:") -> healthCode = line.substringAfter(':').trim().toIntOrNull() ?: 2
                    line.startsWith("level:") -> level = line.substringAfter(':').trim().toIntOrNull() ?: 0
                    line.startsWith("scale:") -> scale = line.substringAfter(':').trim().toIntOrNull() ?: 100
                    line.startsWith("voltage:") -> {
                        val v = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        voltageMv = if (v > 100_000) v / 1000 else v
                    }
                    line.startsWith("temperature:") -> tempRaw = line.substringAfter(':').trim().toIntOrNull() ?: 0
                    line.startsWith("technology:") -> technology = line.substringAfter(':').trim().ifEmpty { "Li-ion" }
                    line.startsWith("Charge counter:") -> {
                        val cc = line.substringAfter(':').trim().toLongOrNull()
                        if (cc != null && cc > 0) chargeCounter = cc
                    }
                    line.startsWith("Max charging voltage:") -> {
                        val v = line.substringAfter(':').trim().toLongOrNull()
                        if (v != null && v > 0) usbVMaxRaw = v
                    }
                    line.startsWith("Max charging current:") -> {
                        val i = line.substringAfter(':').trim().toLongOrNull()
                        if (i != null && i > 0) usbIMaxRaw = i
                    }
                }
            } else {
                when {
                    line.startsWith("curr=") -> currRaw = line.substringAfter('=').trim().toLongOrNull()
                    line.startsWith("curr_avg=") -> currAvgRaw = line.substringAfter('=').trim().toLongOrNull()
                    line.startsWith("cyc=") -> cycleCount = line.substringAfter('=').trim().toIntOrNull()?.takeIf { it >= 0 }
                    line.startsWith("full=") -> chargeFull = line.substringAfter('=').trim().toLongOrNull()?.takeIf { it > 0 }
                    line.startsWith("design=") -> chargeDesign = line.substringAfter('=').trim().toLongOrNull()?.takeIf { it > 0 }
                    line.startsWith("counter=") -> {
                        val c = line.substringAfter('=').trim().toLongOrNull()?.takeIf { it > 0 }
                        if (c != null) chargeCounter = c
                    }
                    line.startsWith("soh=") -> sohPct = line.substringAfter('=').trim().removeSuffix("%").toIntOrNull()?.takeIf { it in 1..105 }
                    line.startsWith("ctype=") -> chargeType = line.substringAfter('=').trim()
                    line.startsWith("vmax=") -> {
                        val v = line.substringAfter('=').trim().toLongOrNull()?.takeIf { it > 0 }
                        if (v != null && usbVMaxRaw == null) usbVMaxRaw = v
                    }
                    line.startsWith("imax=") -> {
                        val i = line.substringAfter('=').trim().toLongOrNull()?.takeIf { it > 0 }
                        if (i != null && usbIMaxRaw == null) usbIMaxRaw = i
                    }
                    line.startsWith("caplvl=") -> capacityLevel = line.substringAfter('=').trim()
                    line.startsWith("res=") -> resistanceRaw = line.substringAfter('=').trim().toLongOrNull()?.takeIf { it > 0 }
                    line.startsWith("mfg=") -> mfgDate = line.substringAfter('=').trim()
                    line.startsWith("firstuse=") -> firstUseDate = line.substringAfter('=').trim()
                    line.startsWith("low_power=") -> lowPower = line.substringAfter('=').trim() == "1"
                    line.startsWith("doze=") -> dozeState = line.substringAfter('=').trim().ifEmpty { "ACTIVE" }
                    line.startsWith("thermal=") -> {
                        val rawT = line.substringAfter("thermal=").substringAfter(':').trim()
                        if (rawT.isNotEmpty()) thermalStatus = rawT
                    }
                }
            }
        }

        val currentMa = currRaw?.let { raw ->
            // Some kernels report microamps (~500000), others report milliamps (~500)
            val ma = if (abs(raw) > 25_000L) (raw / 1000L).toInt() else raw.toInt()
            ma
        }
        val watts = if (currentMa != null && voltageMv > 0) {
            (abs(currentMa) * voltageMv) / 1_000_000f
        } else null

        val designCapacityMah = chargeDesign?.let { if (it > 50_000L) (it / 1000L).toInt() else it.toInt() }
        val actualFullCapacityMah = chargeFull?.let { if (it > 50_000L) (it / 1000L).toInt() else it.toInt() }
        val chargeCounterMah = chargeCounter?.let { if (it > 50_000L) (it / 1000L).toInt() else it.toInt() }
        val currentAvgMa = currAvgRaw?.let { if (abs(it) > 20_000L) (it / 1000L).toInt() else it.toInt() }
        val maxChargeWatts = if (usbVMaxRaw != null && usbIMaxRaw != null) {
            val v = if (usbVMaxRaw > 100_000L) usbVMaxRaw / 1_000_000f else if (usbVMaxRaw > 1000L) usbVMaxRaw / 1000f else usbVMaxRaw.toFloat()
            val a = if (usbIMaxRaw > 100_000L) usbIMaxRaw / 1_000_000f else if (usbIMaxRaw > 1000L) usbIMaxRaw / 1000f else usbIMaxRaw.toFloat()
            (v * a).takeIf { it > 0.5f && it < 300f }
        } else null

        val designHealthPct = sohPct ?: if (actualFullCapacityMah != null && designCapacityMah != null && designCapacityMah > 0) {
            ((actualFullCapacityMah.toDouble() / designCapacityMah.toDouble()) * 100.0).toInt().coerceIn(1, 105)
        } else null

        val statusLabel = when (statusCode) {
            2 -> "Charging"
            3 -> "Discharging"
            4 -> "Not Charging"
            5 -> "Full"
            else -> "Unknown"
        }
        val pluggedLabel = when {
            ac -> "AC Adapter"
            usb -> "USB"
            wireless -> "Wireless"
            else -> "On Battery"
        }
        val healthLabel = when (healthCode) {
            2 -> "Good"
            3 -> "Overheat"
            4 -> "Dead"
            5 -> "Over Voltage"
            6 -> "Failure"
            7 -> "Cold"
            else -> "Unknown"
        }

        BatteryHardwareSnapshot(
            level = level,
            scale = scale.coerceAtLeast(1),
            statusLabel = statusLabel,
            pluggedLabel = pluggedLabel,
            healthLabel = healthLabel,
            technology = technology,
            tempC = tempRaw / 10f,
            voltageMv = voltageMv,
            currentMa = currentMa,
            watts = watts,
            cycleCount = cycleCount,
            designHealthPct = designHealthPct,
            lowPowerEnabled = lowPower,
            dozeState = dozeState,
            thermalStatus = thermalStatus,
            designCapacityMah = designCapacityMah,
            actualFullCapacityMah = actualFullCapacityMah,
            chargeCounterMah = chargeCounterMah,
            sohPct = sohPct,
            currentAvgMa = currentAvgMa,
            maxChargeWatts = maxChargeWatts,
            chargeType = chargeType,
            capacityLevel = capacityLevel,
            resistanceMicroOhm = resistanceRaw,
            mfgDate = mfgDate,
            firstUseDate = firstUseDate
        )
    }

    suspend fun loadFullReport(context: Context): BatteryFullReport = withContext(Dispatchers.IO) {
        val hardware = loadHardwareSnapshot()
        val pm = context.packageManager

        // Map UID -> (packageName, label, isSystem)
        val uidMap = HashMap<Int, Triple<String, String, Boolean>>()
        val pkgLabelMap = HashMap<String, String>()
        @Suppress("DEPRECATION")
        runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList()).forEach { ai ->
            val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName)
            val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            pkgLabelMap[ai.packageName] = label
            if (!uidMap.containsKey(ai.uid)) {
                uidMap[ai.uid] = Triple(ai.packageName, label, isSys)
            }
        }

        val statsOut = ShizukuShell.exec(
            "dumpsys batterystats --charged 2>/dev/null | grep -E 'Uid u0a|Uid 1000:|Estimated power use|Wake lock ' | head -n 450"
        ).stdout

        // Parse Estimated power use lines: "Uid u0a342: 45.2 ( cpu=12.1 ... )"
        val drainRegex = Regex("""Uid\s+([a-zA-Z0-9_]+):\s*([0-9]+(?:\.[0-9]+)?)\s*(.*)""")
        val drainByUid = LinkedHashMap<Int, AppBatteryDrain>()
        val wakeLocks = ArrayList<WakeLockEntry>()
        val wakeRegex = Regex("""Wake lock\s+([^\s:]+)(?::([^\s]+))?.*?:\s*([0-9a-zA-Z\s]+?)\s+partial\s+\((\d+)\s+times\)""")

        var lastUid = -1
        statsOut.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            val dm = drainRegex.find(line)
            if (dm != null) {
                val tag = dm.groupValues[1]
                val mah = dm.groupValues[2].toDoubleOrNull() ?: 0.0
                val extra = dm.groupValues[3].trim()
                val uid = parseAndroidUidTag(tag)
                if (uid > 0 && mah > 0.0) {
                    val info = uidMap[uid]
                    val pkg = info?.first ?: "uid.$uid"
                    val label = info?.second ?: when (uid) {
                        1000 -> "Android System"
                        0 -> "Kernel / Root"
                        else -> "UID $tag"
                    }
                    val isSys = info?.third ?: (uid < 10000)
                    val existing = drainByUid[uid]
                    if (existing == null || mah > existing.estimatedMah) {
                        drainByUid[uid] = AppBatteryDrain(
                            uid = uid,
                            uidTag = tag,
                            packageName = pkg,
                            label = label,
                            estimatedMah = mah,
                            detail = extra.removePrefix("(").removeSuffix(")").trim().take(90),
                            isSystem = isSys
                        )
                    }
                }
                return@forEach
            }

            // Track current UID section if present
            if (line.startsWith("u0a") && line.endsWith(":")) {
                lastUid = parseAndroidUidTag(line.removeSuffix(":"))
            }

            val wm = wakeRegex.find(line)
            if (wm != null && wakeLocks.size < 80) {
                val rawOwner = wm.groupValues[1]
                val lockName = wm.groupValues[2].ifEmpty { rawOwner }
                val durStr = wm.groupValues[3].trim()
                val cnt = wm.groupValues[4].toIntOrNull() ?: 1

                val resolvedUid = parseAndroidUidTag(rawOwner).takeIf { it > 0 } ?: lastUid
                val info = uidMap[resolvedUid]
                val pkg = if (rawOwner.contains('.')) rawOwner else (info?.first ?: rawOwner)
                val label = pkgLabelMap[pkg] ?: info?.second ?: pkg
                wakeLocks.add(
                    WakeLockEntry(
                        packageName = pkg,
                        label = label,
                        wakeLockName = lockName.take(64),
                        durationText = durStr,
                        count = cnt
                    )
                )
            }
        }

        // Also parse Doze whitelist
        val wlOut = ShizukuShell.exec("dumpsys deviceidle whitelist").stdout
        val whitelist = ArrayList<Pair<String, String>>()
        wlOut.lineSequence().forEach { line ->
            val parts = line.trim().split(',')
            if (parts.size >= 2) {
                val kind = parts[0].trim()
                val pkg = parts[1].trim()
                if (pkg.contains('.') && (kind == "user" || kind == "system-excludepower" || kind == "system")) {
                    val label = pkgLabelMap[pkg] ?: pkg
                    whitelist.add(pkg to "$label ($kind)")
                }
            }
        }

        val expandedStats = collectExpandedHealthStats(hardware)
        val dataUsage = NetUsageEngine.loadTopDataConsumers(context, limit = 40)

        BatteryFullReport(
            hardware = hardware,
            topDrainers = drainByUid.values.sortedByDescending { it.estimatedMah },
            wakeLocks = wakeLocks.sortedByDescending { it.count },
            dozeWhitelist = whitelist.distinctBy { it.first }.sortedBy { it.second.lowercase(Locale.US) },
            expandedHealthStats = expandedStats,
            dataConsumers = dataUsage
        )
    }

    private suspend fun collectExpandedHealthStats(hw: BatteryHardwareSnapshot): List<BatteryHealthMetric> =
        withContext(Dispatchers.IO) {
            val metrics = mutableListOf<BatteryHealthMetric>()

            // 1. Capacity & Wear / State of Health (SOH)
            val healthPct = hw.designHealthPct
            val healthGrade = when {
                healthPct == null -> hw.healthLabel
                healthPct >= 92 -> "Excellent ($healthPct%)"
                healthPct >= 84 -> "Good ($healthPct%)"
                healthPct >= 75 -> "Fair ($healthPct%)"
                else -> "Degraded ($healthPct%)"
            }
            val capDetail = buildString {
                if (hw.actualFullCapacityMah != null && hw.designCapacityMah != null) {
                    val lost = (hw.designCapacityMah - hw.actualFullCapacityMah).coerceAtLeast(0)
                    append("Actual ${hw.actualFullCapacityMah} mAh / Design ${hw.designCapacityMah} mAh · Est. wear: -${lost} mAh")
                } else if (hw.designCapacityMah != null) {
                    append("Design capacity: ${hw.designCapacityMah} mAh (full-charge gauge not exposed)")
                } else if (hw.chargeCounterMah != null && hw.level > 5) {
                    val estFull = (hw.chargeCounterMah * 100) / hw.level.coerceAtLeast(1)
                    append("Charge counter ${hw.chargeCounterMah} mAh → extrapolated ~${estFull} mAh full")
                } else {
                    append("OS reported health: ${hw.healthLabel} (${hw.technology})")
                }
            }
            metrics.add(
                BatteryHealthMetric(
                    title = "Battery Health and Wear",
                    subtitle = "State of Health (SOH) · ${hw.technology}",
                    detail = capDetail,
                    badge = healthGrade,
                    isWarning = healthPct != null && healthPct < 80
                )
            )

            // 2. Cycle Count & Manufacture / First Use
            val cycleStr = hw.cycleCount?.let { "$it cycles" } ?: "N/A"
            val ageMeta = listOfNotNull(
                hw.mfgDate.takeIf { it.isNotBlank() }?.let { "Mfg: $it" },
                hw.firstUseDate.takeIf { it.isNotBlank() }?.let { "First use: $it" },
                hw.capacityLevel.takeIf { it.isNotBlank() }?.let { "Level: $it" }
            ).joinToString(" · ").ifEmpty { "Kernel/BMS charge cycle counter" }
            metrics.add(
                BatteryHealthMetric(
                    title = "Charge Cycles and Cell Age",
                    subtitle = ageMeta,
                    detail = when {
                        hw.cycleCount == null -> "Cycle counter not exposed by this kernel"
                        hw.cycleCount < 300 -> "Low cycle wear (<300 cycles)"
                        hw.cycleCount < 600 -> "Moderate cycle wear (300–600 cycles)"
                        else -> "High cycle count (>600 cycles) — expect noticeable capacity drop"
                    },
                    badge = cycleStr,
                    isWarning = (hw.cycleCount ?: 0) >= 600
                )
            )

            // 3. Live Electrical Rail & Charging Negotiation
            val currNow = hw.currentMa?.let { "${it} mA" } ?: "--"
            val currAvg = hw.currentAvgMa?.let { " (avg ${it} mA)" } ?: ""
            val maxW = hw.maxChargeWatts?.let { String.format(Locale.US, "Max rail %.1fW", it) } ?: ""
            val railType = hw.chargeType.ifBlank { hw.pluggedLabel }
            metrics.add(
                BatteryHealthMetric(
                    title = "Live Power and Charging Rail",
                    subtitle = "$railType${if (maxW.isNotBlank()) " · $maxW" else ""}",
                    detail = "Voltage ${hw.voltageMv} mV · Current $currNow$currAvg",
                    badge = hw.watts?.let { String.format(Locale.US, "%.2f W", it) } ?: "${hw.voltageMv} mV"
                )
            )

            // 4. Charge Counter & Internal Resistance
            if (hw.chargeCounterMah != null || hw.resistanceMicroOhm != null) {
                val resText = hw.resistanceMicroOhm?.let {
                    String.format(Locale.US, "Internal resistance: %.1f mΩ", it / 1000.0)
                } ?: "Internal resistance not exposed"
                val ccText = hw.chargeCounterMah?.let { "$it mAh" } ?: "--"
                metrics.add(
                    BatteryHealthMetric(
                        title = "Fuel Gauge and Impedance",
                        subtitle = "Coulomb counter and BMS cell resistance",
                        detail = resText,
                        badge = ccText
                    )
                )
            }

            // 5. Thermal & Safety Posture
            metrics.add(
                BatteryHealthMetric(
                    title = "Thermal and Doze State",
                    subtitle = "Thermal status: ${hw.thermalStatus}",
                    detail = "Deep Doze: ${hw.dozeState} · Battery Saver: ${if (hw.lowPowerEnabled) "ON" else "OFF"}",
                    badge = String.format(Locale.US, "%.1f°C", hw.tempC),
                    isWarning = hw.tempC >= 40f
                )
            )

            // 6. Expanded dumpsys batterystats Session & Drain Rate Telemetry
            val summaryOut = ShizukuShell.exec(
                "dumpsys batterystats --charged 2>/dev/null | grep -E " +
                    "'Time on battery:|Screen on:|Screen off discharge:|Screen on discharge:|" +
                    "Discharge:|Deep doze time:|Light doze time:|Total full wakelock time:|" +
                    "Total partial wakelock time:|Estimated battery capacity:|Computed drain:' | head -n 25"
            ).stdout

            var timeOnBat = ""
            var screenOn = ""
            var screenOnDrainRate = ""
            var screenOffDrainRate = ""
            var deepDozeTime = ""
            var lightDozeTime = ""
            var computedDrain = ""
            var estCapacityStat = ""

            summaryOut.lineSequence().forEach { raw ->
                val line = raw.trim()
                when {
                    line.startsWith("Time on battery:") && timeOnBat.isEmpty() ->
                        timeOnBat = line.substringAfter(':').trim()
                    line.startsWith("Screen on:") && screenOn.isEmpty() ->
                        screenOn = line.substringAfter(':').trim()
                    line.startsWith("Screen on discharge:") && screenOnDrainRate.isEmpty() ->
                        screenOnDrainRate = line.substringAfter(':').trim()
                    line.startsWith("Screen off discharge:") && screenOffDrainRate.isEmpty() ->
                        screenOffDrainRate = line.substringAfter(':').trim()
                    line.startsWith("Deep doze time:") && deepDozeTime.isEmpty() ->
                        deepDozeTime = line.substringAfter(':').trim()
                    line.startsWith("Light doze time:") && lightDozeTime.isEmpty() ->
                        lightDozeTime = line.substringAfter(':').trim()
                    line.startsWith("Computed drain:") && computedDrain.isEmpty() ->
                        computedDrain = line.substringAfter(':').trim()
                    line.startsWith("Estimated battery capacity:") && estCapacityStat.isEmpty() ->
                        estCapacityStat = line.substringAfter(':').trim()
                }
            }

            if (timeOnBat.isNotBlank() || screenOn.isNotBlank()) {
                metrics.add(
                    BatteryHealthMetric(
                        title = "Session Runtime and Screen-On",
                        subtitle = "Since last full charge",
                        detail = "On battery: ${timeOnBat.ifEmpty { "--" }}\nScreen on: ${screenOn.ifEmpty { "--" }}",
                        badge = "SESSION"
                    )
                )
            }
            if (screenOnDrainRate.isNotBlank() || screenOffDrainRate.isNotBlank()) {
                metrics.add(
                    BatteryHealthMetric(
                        title = "Active vs Idle Drain Rates",
                        subtitle = "Collected batterystats discharge telemetry",
                        detail = "Screen-on drain: ${screenOnDrainRate.ifEmpty { "--" }}\nScreen-off drain: ${screenOffDrainRate.ifEmpty { "--" }}",
                        badge = "DRAIN"
                    )
                )
            }
            if (deepDozeTime.isNotBlank() || lightDozeTime.isNotBlank()) {
                metrics.add(
                    BatteryHealthMetric(
                        title = "Doze and Deep Sleep Efficiency",
                        subtitle = "Idle power-saving residency",
                        detail = "Deep Doze: ${deepDozeTime.ifEmpty { "0s" }} · Light Doze: ${lightDozeTime.ifEmpty { "0s" }}",
                        badge = "DOZE"
                    )
                )
            }
            if (computedDrain.isNotBlank() || estCapacityStat.isNotBlank()) {
                metrics.add(
                    BatteryHealthMetric(
                        title = "Computed Drain and OS Capacity",
                        subtitle = "Android PowerProfile model",
                        detail = "Computed drain: ${computedDrain.ifEmpty { "--" }} · Profile cap: ${estCapacityStat.ifEmpty { "--" }}",
                        badge = "STATS"
                    )
                )
            }

            metrics
        }

    private fun parseAndroidUidTag(tag: String): Int {
        tag.toIntOrNull()?.let { return it }
        val m = Regex("""u(\d+)a(\d+)""").matchEntire(tag)
        if (m != null) {
            val user = m.groupValues[1].toIntOrNull() ?: 0
            val appId = m.groupValues[2].toIntOrNull() ?: return -1
            return user * 100_000 + 10_000 + appId
        }
        return -1
    }

    suspend fun setBatterySaver(enabled: Boolean): ShellResult = withContext(Dispatchers.IO) {
        val v = if (enabled) 1 else 0
        val res = ShizukuShell.exec("settings put global low_power $v")
        DiagnosticsLogStore.record("BatteryMonitor", "Battery Saver set=$enabled (ok=${res.isSuccess})")
        res
    }

    suspend fun setDeepDoze(forceIdle: Boolean): ShellResult = withContext(Dispatchers.IO) {
        val cmd = if (forceIdle) "dumpsys deviceidle force-idle" else "dumpsys deviceidle unforce"
        val res = ShizukuShell.exec(cmd)
        DiagnosticsLogStore.record("BatteryMonitor", "Deep Doze force=$forceIdle (ok=${res.isSuccess})")
        res
    }

    suspend fun resetBatteryStats(): ShellResult = withContext(Dispatchers.IO) {
        val res = ShizukuShell.exec("dumpsys batterystats --reset")
        DiagnosticsLogStore.record("BatteryMonitor", "Reset batterystats (ok=${res.isSuccess})")
        res
    }

    suspend fun restrictDrainingApp(packageName: String): ShellResult = withContext(Dispatchers.IO) {
        val q = ShizukuShell.shellQuote(packageName)
        val res = ShizukuShell.exec(
            "am set-standby-bucket $q restricted; " +
                "appops set $q WAKE_LOCK ignore; " +
                "appops set $q RUN_ANY_IN_BACKGROUND ignore; " +
                "dumpsys deviceidle whitelist -$q"
        )
        DiagnosticsLogStore.record("BatteryMonitor", "Restricted battery drain for $packageName (ok=${res.isSuccess})")
        res
    }

    suspend fun toggleDozeWhitelist(packageName: String, whitelist: Boolean): ShellResult = withContext(Dispatchers.IO) {
        val q = ShizukuShell.shellQuote(packageName)
        val op = if (whitelist) "+" else "-"
        val res = ShizukuShell.exec("dumpsys deviceidle whitelist $op$q")
        DiagnosticsLogStore.record("BatteryMonitor", "Doze whitelist $op$packageName (ok=${res.isSuccess})")
        res
    }
}

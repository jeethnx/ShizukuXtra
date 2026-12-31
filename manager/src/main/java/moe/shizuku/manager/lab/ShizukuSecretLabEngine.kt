package moe.shizuku.manager.lab

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.utils.DiagnosticsLogStore
import moe.shizuku.manager.utils.ShellResult
import moe.shizuku.manager.utils.ShizukuShell
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SecretLabSnapshot(
    val cloakedIcons: Set<String>,
    val gpsSpoofActive: Boolean,
    val gpsSpoofLabel: String,
    val vibratorCount: Int,
    val brightnessNits: String,
    val brightnessPct: String,
    val enabledOverlayCount: Int,
    val totalOverlayCount: Int,
    val pendingJobCount: Int
)

data class RroOverlayItem(
    val packageName: String,
    val enabled: Boolean,
    val targetPackage: String
)

data class ScheduledJobItem(
    val packageName: String,
    val jobId: Int,
    val serviceName: String,
    val stateSummary: String
)

data class ScreenXrayResult(
    val extractedTexts: List<String>,
    val rawTreeSummary: String,
    val pagesScanned: Int = 1,
    val foregroundPackage: String = "",
    val sourceUrl: String = "",
    val captureEngine: String = ""
)

/**
 * Shizuku Secret Lab — Cloak & Stealth Operations, Live Reconnaissance & Intel Suite,
 * plus 6 unique uid=2000 Binder capabilities with zero overlap across other modules:
 *  1. GPS Teleport & Location Spoofer (`cmd location providers`)
 *  2. Haptic Waveform & Morse Code Synthesizer (`cmd vibrator_manager`)
 *  3. Universal Screen X-Ray & Uncopyable Text Extractor (`uiautomator dump`)
 *  4. System RRO Overlay Studio (`cmd overlay`)
 *  5. Background Job Hijacker & Force-Sync Engine (`cmd jobscheduler`)
 *  6. Precision Display Nits & Kelvin Color-Temp Lab (`cmd display`)
 */
object ShizukuSecretLabEngine {

    val STATUS_BAR_ICONS = listOf(
        "volte" to "VoLTE / HD Voice",
        "nfc" to "NFC Badge",
        "alarm_clock" to "Alarm Clock",
        "bluetooth" to "Bluetooth",
        "wifi" to "Wi-Fi",
        "mobile" to "Cellular Signal Bars",
        "vpn" to "VPN Key Icon",
        "hotspot" to "Hotspot / Tether",
        "location" to "GPS / Location Icon",
        "data_saver" to "Data Saver",
        "headset" to "Headset / Earphones",
        "cast" to "Cast / Screen Share",
        "rotate" to "Auto-Rotate Lock",
        "zen" to "Do Not Disturb",
        "volume" to "Vibrate / Mute Icon",
        "clock" to "Status Bar Clock",
        "battery" to "Battery Icon"
    )

    data class TeleportPreset(val name: String, val lat: Double, val lon: Double)

    val TELEPORT_PRESETS = listOf(
        TeleportPreset("Tokyo · Shibuya Crossing", 35.6595, 139.7004),
        TeleportPreset("London · Big Ben", 51.5007, -0.1246),
        TeleportPreset("New York · Times Square", 40.7580, -73.9855),
        TeleportPreset("Paris · Eiffel Tower", 48.8584, 2.2945),
        TeleportPreset("Reykjavik · Iceland", 64.1466, -21.9426),
        TeleportPreset("Sydney · Opera House", -33.8568, 151.2153),
        TeleportPreset("Area 51 · Groom Lake", 37.2350, -115.8111)
    )

    private val MORSE_TABLE = mapOf(
        'A' to ".-", 'B' to "-...", 'C' to "-.-.", 'D' to "-..", 'E' to ".",
        'F' to "..-.", 'G' to "--.", 'H' to "....", 'I' to "..", 'J' to ".---",
        'K' to "-.-", 'L' to ".-..", 'M' to "--", 'N' to "-.", 'O' to "---",
        'P' to ".--.", 'Q' to "--.-", 'R' to ".-.", 'S' to "...", 'T' to "-",
        'U' to "..-", 'V' to "...-", 'W' to ".--", 'X' to "-..-", 'Y' to "-.--",
        'Z' to "--..",
        '0' to "-----", '1' to ".----", '2' to "..---", '3' to "...--", '4' to "....-",
        '5' to ".....", '6' to "-....", '7' to "--...", '8' to "---..", '9' to "----."
    )

    @Volatile
    private var activeTeleportLabel: String = ""

    @Volatile
    var lastXrayResult: ScreenXrayResult? = null

    suspend fun inspectState(): SecretLabSnapshot = withContext(Dispatchers.IO) {
        val out = ShizukuShell.exec(
            """
            echo "ICONBL=$(settings get secure icon_blacklist 2>/dev/null)"
            echo "VIB=$(cmd vibrator_manager list 2>/dev/null | grep -cE '^[0-9]+')"
            echo "NITS=$(cmd display get-brightness --unit nits 2>/dev/null | head -n 1)"
            echo "PCT=$(cmd display get-brightness --unit percentage 2>/dev/null | head -n 1)"
            echo "OV_ON=$(cmd overlay list 2>/dev/null | grep -c '^\[x\]')"
            echo "OV_ALL=$(cmd overlay list 2>/dev/null | grep -cE '^\[[x ]\]')"
            echo "JOBS=$(dumpsys jobscheduler 2>/dev/null | grep -c 'JOB #')"
            echo "MOCK=$(dumpsys location 2>/dev/null | grep -ci 'TestProvider')"
            """.trimIndent(),
            timeoutMs = 9_000L
        ).stdout

        val kv = out.lineSequence().mapNotNull { line ->
            val idx = line.indexOf('=')
            if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }.toMap()

        val blacklistRaw = kv["ICONBL"].orEmpty().trim()
        val cloaked = if (blacklistRaw.isBlank() || blacklistRaw == "null") {
            emptySet()
        } else {
            blacklistRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }

        val nitsRaw = kv["NITS"].orEmpty().trim()
        val nitsClean = nitsRaw.toDoubleOrNull()?.let { String.format(Locale.US, "%.1f nits", it) }
            ?: nitsRaw.ifBlank { "Unavailable" }

        val pctRaw = kv["PCT"].orEmpty().trim()
        val pctClean = pctRaw.toDoubleOrNull()?.let { String.format(Locale.US, "%.0f%%", it * if (it <= 1.0) 100.0 else 1.0) }
            ?: pctRaw.ifBlank { "-" }

        val mockActive = (kv["MOCK"]?.toIntOrNull() ?: 0) > 0 || activeTeleportLabel.isNotBlank()

        SecretLabSnapshot(
            cloakedIcons = cloaked,
            gpsSpoofActive = mockActive,
            gpsSpoofLabel = if (mockActive) activeTeleportLabel.ifBlank { "Mock GPS Provider Active" } else "Real Hardware GPS",
            vibratorCount = kv["VIB"]?.toIntOrNull() ?: 1,
            brightnessNits = nitsClean,
            brightnessPct = pctClean,
            enabledOverlayCount = kv["OV_ON"]?.toIntOrNull() ?: 0,
            totalOverlayCount = kv["OV_ALL"]?.toIntOrNull() ?: 0,
            pendingJobCount = kv["JOBS"]?.toIntOrNull() ?: 0
        )
    }

    // ─── CLOAK & STEALTH OPERATIONS ─────────────────────────────────────────

    suspend fun setCloakedIcons(icons: Set<String>): ShellResult = withContext(Dispatchers.IO) {
        val cmd = if (icons.isEmpty()) {
            "settings delete secure icon_blacklist"
        } else {
            "settings put secure icon_blacklist ${ShizukuShell.shellQuote(icons.joinToString(","))}"
        }
        ShizukuShell.exec(cmd)
    }

    suspend fun cloakPackage(pkg: String, cloak: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val q = ShizukuShell.shellQuote(pkg)
        val cmd = if (cloak) {
            "pm hide $q 2>&1 || pm disable-user --user 0 $q 2>&1"
        } else {
            "pm unhide $q 2>&1; pm enable $q 2>&1"
        }
        val res = ShizukuShell.exec(cmd, timeoutMs = 8_000L)
        DiagnosticsLogStore.record("SecretLab", "App Cloak pkg=$pkg cloak=$cloak")
        val action = if (cloak) "Stealth-cloaked (hidden from launcher)" else "Uncloaked & restored"
        res.isSuccess to "$action: $pkg"
    }

    suspend fun listCloakedOrDisabledPackages(): List<String> = withContext(Dispatchers.IO) {
        val out = ShizukuShell.exec("pm list packages -d -3 2>/dev/null | sed 's/^package://'", timeoutMs = 6_000L).stdout
        out.lineSequence().map { it.trim() }.filter { it.contains('.') }.sorted().toList()
    }

    suspend fun applyPrivacyCloakPreset(pkg: String, block: Boolean = true): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val q = ShizukuShell.shellQuote(pkg)
            val mode = if (block) "ignore" else "allow"
            val res = ShizukuShell.exec(
                """
                appops set $q CAMERA $mode 2>/dev/null
                appops set $q RECORD_AUDIO $mode 2>/dev/null
                appops set $q READ_CLIPBOARD $mode 2>/dev/null
                appops set $q COARSE_LOCATION $mode 2>/dev/null
                appops set $q FINE_LOCATION $mode 2>/dev/null
                """.trimIndent()
            )
            DiagnosticsLogStore.record("SecretLab", "AppOps sensor cloak pkg=$pkg mode=$mode")
            res.isSuccess to if (block) {
                "Cloaked Camera, Mic, Clipboard & Location AppOps for $pkg"
            } else {
                "Restored Camera, Mic, Clipboard & Location AppOps for $pkg"
            }
        }

    suspend fun runCloakPostureAudit(): String = withContext(Dispatchers.IO) {
        val d = "$"
        val out = ShizukuShell.exec(
            """
            echo "=== Stealth and Cloak Posture Audit ==="
            echo "Dev Options       : ${d}(settings get global development_settings_enabled 2>/dev/null)"
            echo "USB Debugging     : ${d}(settings get global adb_enabled 2>/dev/null)"
            echo "Wireless ADB      : ${d}(settings get global adb_wifi_enabled 2>/dev/null)"
            echo "USB Config        : ${d}(getprop sys.usb.config 2>/dev/null)"
            echo "Private DNS Mode  : ${d}(settings get global private_dns_mode 2>/dev/null) (${d}(settings get global private_dns_specifier 2>/dev/null))"
            echo "Verified Boot     : ${d}(getprop ro.boot.verifiedbootstate 2>/dev/null) / flash=${d}(getprop ro.boot.flash.locked 2>/dev/null)"
            echo "SELinux Enforce   : ${d}(getenforce 2>/dev/null)"
            echo "Status Icon Cloak : ${d}(settings get secure icon_blacklist 2>/dev/null)"
            echo "Hostname          : ${d}(getprop net.hostname 2>/dev/null)"
            echo ""
            echo "=== Windows with FLAG_SECURE (Screenshot Cloaked) ==="
            dumpsys window windows 2>/dev/null | grep -E 'Window #|FLAG_SECURE' | grep -B 1 'FLAG_SECURE' | head -n 20
            """.trimIndent(),
            timeoutMs = 8_000L
        ).combined.trim()
        DiagnosticsLogStore.record("SecretLab", "Ran Cloak and Stealth Posture Audit")
        out.ifBlank { "No cloak posture output." }
    }

    // ─── RECONNAISSANCE & INTEL SUITE ───────────────────────────────────────

    suspend fun reconNetworkSockets(): String = withContext(Dispatchers.IO) {
        val out = ShizukuShell.exec(
            """
            echo "=== Listening TCP/TCP6/UDP Sockets (/proc/net) ==="
            if command -v ss >/dev/null 2>&1; then
                ss -tulnp 2>/dev/null | head -n 45
            else
                awk 'NR>1 && ${'$'}4=="0A" {printf "TCP4 LISTEN %s uid=%s\n", ${'$'}2, ${'$'}8}' /proc/net/tcp 2>/dev/null | head -n 25
                awk 'NR>1 && ${'$'}4=="0A" {printf "TCP6 LISTEN %s uid=%s\n", ${'$'}2, ${'$'}8}' /proc/net/tcp6 2>/dev/null | head -n 25
                awk 'NR>1 {printf "UDP4 %s uid=%s\n", ${'$'}2, ${'$'}8}' /proc/net/udp 2>/dev/null | head -n 15
            fi
            echo ""
            echo "=== Active Routes and DNS ==="
            ip route 2>/dev/null | head -n 12
            getprop | grep -E '\[net\.dns|\[dhcp\..*dns' | head -n 10
            """.trimIndent(),
            timeoutMs = 8_000L
        ).combined.trim()
        DiagnosticsLogStore.record("SecretLab", "Ran Live Network Socket Recon")
        out.ifBlank { "No network socket telemetry available." }
    }

    suspend fun reconSpySensorsAndListeners(): String = withContext(Dispatchers.IO) {
        val d = "$"
        val out = ShizukuShell.exec(
            """
            echo "=== Enabled Accessibility Services ==="
            echo "${d}(settings get secure enabled_accessibility_services 2>/dev/null)"
            echo ""
            echo "=== Notification Listeners ==="
            echo "${d}(settings get secure enabled_notification_listeners 2>/dev/null)"
            echo ""
            echo "=== Active Device Admins ==="
            dumpsys device_policy 2>/dev/null | grep -E 'AdminInfo|ComponentInfo' | head -n 20
            echo ""
            echo "=== Recent Camera / Mic / Location / Clipboard AppOps Activity ==="
            dumpsys appops 2>/dev/null | grep -E '(CAMERA|RECORD_AUDIO|FINE_LOCATION|READ_CLIPBOARD)' | grep -E 'Access:|running' | head -n 25
            echo ""
            echo "=== Active Kernel/Power WakeLocks ==="
            dumpsys power 2>/dev/null | grep -A 15 'Wake Locks:' | head -n 18
            """.trimIndent(),
            timeoutMs = 9_000L
        ).combined.trim()
        DiagnosticsLogStore.record("SecretLab", "Ran Spy-Sensor and Listener Recon")
        out.ifBlank { "No active spy sensors or listeners detected." }
    }

    suspend fun reconExportedAttackSurface(): String = withContext(Dispatchers.IO) {
        val out = ShizukuShell.exec(
            """
            echo "=== 3rd-Party Exported Deep-Link and Intent Attack Surface ==="
            dumpsys package resolvers 2>/dev/null | grep -E '(Scheme:|Authority:|com\.|org\.|io\.)' | head -n 55
            echo ""
            echo "=== Running 3rd-Party Services ==="
            dumpsys activity services 2>/dev/null | grep 'ServiceRecord{' | grep -v 'com.android.' | grep -v 'com.google.android.gms' | head -n 30
            """.trimIndent(),
            timeoutMs = 9_000L
        ).combined.trim()
        DiagnosticsLogStore.record("SecretLab", "Ran Exported Attack Surface Recon")
        out.ifBlank { "No exported surface details returned." }
    }

    suspend fun reconRadioEnvironment(): String = withContext(Dispatchers.IO) {
        val out = ShizukuShell.exec(
            """
            echo "=== Wi-Fi Radio and Link Recon ==="
            dumpsys wifi 2>/dev/null | grep -E '(mWifiInfo|SSID:|BSSID:|RSSI:|Link speed:|Frequency:|Wi-Fi standard:|Security type:)' | head -n 20
            echo ""
            echo "=== Cellular / Telephony Radio Recon ==="
            dumpsys telephony.registry 2>/dev/null | grep -E '(mServiceState=|mSignalStrength=|mDataConnectionState=|mDataNetworkType=)' | head -n 16
            """.trimIndent(),
            timeoutMs = 8_000L
        ).combined.trim()
        DiagnosticsLogStore.record("SecretLab", "Ran Wi-Fi and Cellular Radio Recon")
        out.ifBlank { "No radio telemetry returned." }
    }

    // ─── NEW LAB #1: GPS TELEPORT & LOCATION SPOOFER (`cmd location`) ───────

    suspend fun teleportGpsLocation(label: String, lat: Double, lon: Double): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val coords = String.format(Locale.US, "%.6f,%.6f", lat, lon)
            val res = ShizukuShell.exec(
                """
                appops set com.android.shell android:mock_location allow 2>/dev/null
                cmd location providers add-test-provider gps --supportsAltitude --supportsSpeed --supportsBearing 2>/dev/null
                cmd location providers set-test-provider-enabled gps true 2>/dev/null
                cmd location providers set-test-provider-location gps --location $coords --accuracy 3.0 2>&1
                """.trimIndent(),
                timeoutMs = 8_000L
            )
            val err = res.combined.trim()
            val ok = res.isSuccess && !err.contains("SecurityException", ignoreCase = true) && !err.contains("Error", ignoreCase = true)
            if (ok) {
                activeTeleportLabel = "$label ($coords)"
            }
            DiagnosticsLogStore.record("SecretLab", "GPS Teleport -> $label ($coords) ok=$ok")
            if (ok) true to "Teleported GPS to $label ($coords)"
            else false to "GPS teleport failed: ${err.ifBlank { "Provider rejected mock" }}"
        }

    suspend fun resetGpsToRealHardware(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val res = ShizukuShell.exec(
            """
            cmd location providers set-test-provider-enabled gps false 2>/dev/null
            cmd location providers remove-test-provider gps 2>/dev/null
            cmd location providers remove-test-provider network 2>/dev/null
            """.trimIndent()
        )
        activeTeleportLabel = ""
        DiagnosticsLogStore.record("SecretLab", "Restored real hardware GPS")
        res.isSuccess to "Returned to real hardware GPS"
    }

    suspend fun coldResetGnssAidingData(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val res = ShizukuShell.exec(
            """
            cmd location providers send-extra-command gps delete_aiding_data 2>&1
            cmd location providers send-extra-command gps force_time_injection 2>&1
            cmd location providers send-extra-command gps force_psds_injection 2>&1
            """.trimIndent()
        )
        DiagnosticsLogStore.record("SecretLab", "Cold-reset GNSS ephemeris + forced NTP/PSDS injection")
        res.isSuccess to "Cleared stale GNSS ephemeris & forced fresh satellite/NTP injection"
    }

    // ─── NEW LAB #2: HAPTIC WAVEFORM & MORSE CODE SYNTHESIZER ───────────────

    suspend fun vibrateMorseCode(message: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val clean = message.trim().uppercase(Locale.US).take(28)
        if (clean.isEmpty()) return@withContext false to "Enter text to transmit in Morse"

        // Build exact synced_timeline events in milliseconds
        val events = mutableListOf<String>()
        var cursorMs = 0
        val dot = 90
        val dash = 260
        val intraGap = 95
        val letterGap = 240
        val wordGap = 460

        clean.forEachIndexed { idx, ch ->
            if (ch == ' ') {
                cursorMs += wordGap
            } else {
                val pattern = MORSE_TABLE[ch] ?: return@forEachIndexed
                pattern.forEach { sym ->
                    val dur = if (sym == '-') dash else dot
                    events.add("$cursorMs oneshot -a 235 $dur")
                    cursorMs += dur + intraGap
                }
                if (idx < clean.lastIndex) cursorMs += letterGap
            }
        }
        if (events.isEmpty()) return@withContext false to "No Morse-transmittable letters or digits found"

        val timeline = events.joinToString(", ")
        val res = ShizukuShell.exec("cmd vibrator_manager synced_timeline -f -B $timeline 2>&1", timeoutMs = 8_000L)
        DiagnosticsLogStore.record("SecretLab", "Morse haptic transmission: \"$clean\" (${events.size} pulses)")
        res.isSuccess to "Transmitting \"$clean\" in Morse (${events.size} hardware pulses)"
    }

    suspend fun playHapticSynthPreset(presetId: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val (name, timeline) = when (presetId) {
            "heartbeat" -> "Heartbeat" to
                "0 oneshot -a 210 75, 165 oneshot -a 255 110, 720 oneshot -a 210 75, 885 oneshot -a 255 110, 1440 oneshot -a 210 75, 1605 oneshot -a 255 110"
            "sonar" -> "Sonar Ping" to
                "0 oneshot -a 255 45, 550 oneshot -a 180 40, 1100 oneshot -a 120 35, 1650 oneshot -a 75 30"
            "detonation" -> "Countdown Ramp" to
                "0 oneshot -a 90 50, 320 oneshot -a 125 50, 580 oneshot -a 165 55, 790 oneshot -a 205 60, 950 oneshot -a 240 65, 1080 oneshot -a 255 340"
            "percussion" -> "Rhythmic Percussion" to
                "0 oneshot -a 255 35, 140 oneshot -a 140 25, 280 oneshot -a 220 35, 420 oneshot -a 140 25, 520 oneshot -a 255 40, 660 oneshot -a 255 40, 820 oneshot -a 255 70"
            else -> "Resonance Sweep" to
                "0 oneshot -a 60 90, 100 oneshot -a 120 90, 200 oneshot -a 185 90, 300 oneshot -a 255 130, 440 oneshot -a 185 90, 540 oneshot -a 100 90"
        }
        val res = ShizukuShell.exec("cmd vibrator_manager synced_timeline -f -B $timeline 2>&1", timeoutMs = 6_000L)
        DiagnosticsLogStore.record("SecretLab", "Played Haptic Synth preset: $name")
        res.isSuccess to "Playing hardware LRA pattern: $name"
    }

    // ─── UNIVERSAL FULL-PAGE SCREEN X-RAY & UNCOPYABLE TEXT EXTRACTOR ───────

    enum class XrayCaptureMode(val key: String, val label: String, val shortLabel: String) {
        AUTO_SCROLL("auto_scroll", "Smart Full Page (Web + Auto-Scroll)", "Full Page"),
        NO_SCROLL_FULL("no_scroll_full", "Web Fast-Fetch + Visible", "Web / Fast"),
        VISIBLE_ONLY("visible_only", "Visible Only", "Visible");

        fun next(): XrayCaptureMode = when (this) {
            AUTO_SCROLL -> NO_SCROLL_FULL
            NO_SCROLL_FULL -> VISIBLE_ONLY
            VISIBLE_ONLY -> AUTO_SCROLL
        }
    }

    /**
     * Captures the active screen using the fastest available universal engine:
     * 1. Browser URL Fast-Fetch (zero scrolling): if a website URL is detected and mode != VISIBLE_ONLY,
     *    fetches & parses the HTML directly in one request. Falls back cleanly if blocked/JS-only.
     * 2. Fast in-process [XrayAccessibilityService]: reads `rootInActiveWindow` in ~5–20ms per page,
     *    auto-scrolls via `ACTION_SCROLL_FORWARD`, and auto-returns to the starting position.
     * 3. Shizuku `uiautomator dump` + `input swipe` fallback: universal backup when Accessibility
     *    is off or a custom scroll container ignores accessibility scroll actions.
     */
    suspend fun captureScreenXrayWithMode(
        delaySeconds: Int,
        mode: XrayCaptureMode,
        maxScrollPages: Int = 16
    ): ScreenXrayResult = withContext(Dispatchers.IO) {
        val delay = delaySeconds.coerceIn(0, 10)
        if (delay > 0) kotlinx.coroutines.delay(delay * 1000L)

        val allowWebFetch = mode != XrayCaptureMode.VISIBLE_ONLY
        val allowScroll = mode == XrayCaptureMode.AUTO_SCROLL

        // Fast path 1: in-process AccessibilityService (~5–20ms/page + zero-scroll web detection + auto-return)
        val a11y = XrayAccessibilityService.instance
        if (a11y != null) {
            if (allowWebFetch) {
                val (peekPkg, peekUrl) = a11y.peekForegroundAndUrl()
                if (!peekUrl.isNullOrBlank()) {
                    val fetched = XrayWebFetcher.fetchPage(peekUrl)
                    if (fetched != null) {
                        val webResult = ScreenXrayResult(
                            extractedTexts = fetched.lines,
                            rawTreeSummary = fetched.summary,
                            pagesScanned = 1,
                            foregroundPackage = peekPkg,
                            sourceUrl = fetched.url,
                            captureEngine = "Web Fast-Fetch"
                        )
                        lastXrayResult = webResult
                        DiagnosticsLogStore.record("SecretLab", "Screen X-Ray Web Fast-Fetch: ${fetched.lines.size} blocks from ${fetched.url}")
                        return@withContext webResult
                    }
                }
            }

            val a11yOut = a11y.capture(scrollFullPage = allowScroll, maxScrollPages = maxScrollPages)
            if (a11yOut != null && a11yOut.extractedTexts.isNotEmpty()) {
                val engineLabel = if (allowScroll) "A11y Auto-Scroll" else "A11y Fast"
                val result = ScreenXrayResult(
                    extractedTexts = a11yOut.extractedTexts,
                    rawTreeSummary = a11yOut.treeSummary,
                    pagesScanned = a11yOut.pagesScanned,
                    foregroundPackage = a11yOut.foregroundPackage,
                    sourceUrl = a11yOut.detectedUrl.orEmpty(),
                    captureEngine = engineLabel
                )
                lastXrayResult = result
                DiagnosticsLogStore.record("SecretLab", "Screen X-Ray ($engineLabel) captured ${result.extractedTexts.size} items across ${result.pagesScanned} page(s)")
                return@withContext result
            }
        }

        // Universal fallback: Shizuku uiautomator dump + Web Fast-Fetch + input swipe auto-scroll & return
        if (!ShizukuShell.isAvailable()) {
            val fail = ScreenXrayResult(
                extractedTexts = emptyList(),
                rawTreeSummary = "Enable Fast A11y X-Ray or start Shizuku to capture this screen.",
                pagesScanned = 0
            )
            lastXrayResult = fail
            return@withContext fail
        }

        return@withContext captureViaShizukuFallback(
            allowWebFetch = allowWebFetch,
            fullPage = allowScroll,
            maxScrollPages = maxScrollPages
        )
    }

    suspend fun captureScreenXray(
        delaySeconds: Int,
        fullPage: Boolean = true,
        maxScrollPages: Int = 16
    ): ScreenXrayResult = captureScreenXrayWithMode(
        delaySeconds = delaySeconds,
        mode = if (fullPage) XrayCaptureMode.AUTO_SCROLL else XrayCaptureMode.VISIBLE_ONLY,
        maxScrollPages = maxScrollPages
    )

    private suspend fun captureViaShizukuFallback(
        allowWebFetch: Boolean,
        fullPage: Boolean,
        maxScrollPages: Int
    ): ScreenXrayResult {
        val metaOut = ShizukuShell.exec(
            """
            wm size 2>/dev/null | tail -n 1
            echo "---FOCUS---"
            dumpsys activity activities 2>/dev/null | grep -m 2 -E 'topResumedActivity|mResumedActivity'
            dumpsys window 2>/dev/null | grep -m 2 -E 'mCurrentFocus|mFocusedApp'
            """.trimIndent(),
            timeoutMs = 5_000L
        ).stdout

        val sizeMatch = Regex("""(\d+)x(\d+)""").find(metaOut.substringBefore("---FOCUS---"))
        val screenW = sizeMatch?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(480, 4096) ?: 1080
        val screenH = sizeMatch?.groupValues?.getOrNull(2)?.toIntOrNull()?.coerceIn(800, 4096) ?: 2400

        val focusSection = metaOut.substringAfter("---FOCUS---", "")
        val initialPkg = Regex("""([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)/""").find(focusSection)?.groupValues?.getOrNull(1).orEmpty()

        val textAttrRegex = Regex("""(?:text|content-desc|hint)="([^"]+)"""")
        val nodeRegex = Regex("""<node [^>]+>""")
        val resIdRegex = Regex("""resource-id="([^"]+)"""")
        val clsRegex = Regex("""class="([^"]+)"""")
        val boundsRegex = Regex("""bounds="([^"]+)"""")
        val txtOnlyRegex = Regex("""text="([^"]*)"""")
        val descOnlyRegex = Regex("""content-desc="([^"]*)"""")

        fun unescapeXml(s: String): String = s
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#10;", "\n")
            .replace("&#13;", "")
            .trim()

        suspend fun dumpOnce(idx: Int): String {
            val tmpPath = "/data/local/tmp/shz_xray_$idx.xml"
            return ShizukuShell.exec(
                """
                rm -f $tmpPath
                uiautomator dump $tmpPath >/dev/null 2>&1
                if [ ! -s $tmpPath ]; then
                  sleep 0.25
                  uiautomator dump --compressed $tmpPath >/dev/null 2>&1
                fi
                cat $tmpPath 2>/dev/null
                rm -f $tmpPath
                """.trimIndent(),
                timeoutMs = 10_000L
            ).stdout
        }

        val uniqueTexts = LinkedHashSet<String>()
        val treeBuilder = StringBuilder()
        var totalTreeNodes = 0
        var pagesScanned = 0
        var scrollsDone = 0
        var drySwipes = 0
        val limit = if (fullPage) maxScrollPages.coerceIn(1, 14) else 1

        val swipeX = screenW / 2
        val swipeStartY = (screenH * 0.80f).toInt()
        val swipeEndY = (screenH * 0.16f).toInt()

        for (page in 1..limit) {
            val xml = dumpOnce(page)
            if (xml.isBlank()) {
                if (page == 1) {
                    val fail = ScreenXrayResult(
                        extractedTexts = emptyList(),
                        rawTreeSummary = "Could not capture screen hierarchy (secure/FLAG_SECURE window or accessibility contention). Try enabling Fast A11y X-Ray.",
                        pagesScanned = 0,
                        foregroundPackage = initialPkg
                    )
                    lastXrayResult = fail
                    return fail
                }
                break
            }

            // Even without Accessibility enabled, detect browser URLs on page 1 for zero-scroll web fetch!
            if (page == 1 && allowWebFetch) {
                val url = XrayWebFetcher.detectBrowserUrlFromXml(xml, initialPkg)
                if (!url.isNullOrBlank()) {
                    val fetched = XrayWebFetcher.fetchPage(url)
                    if (fetched != null) {
                        val webResult = ScreenXrayResult(
                            extractedTexts = fetched.lines,
                            rawTreeSummary = fetched.summary,
                            pagesScanned = 1,
                            foregroundPackage = initialPkg,
                            sourceUrl = fetched.url,
                            captureEngine = "Web Fast-Fetch"
                        )
                        lastXrayResult = webResult
                        DiagnosticsLogStore.record("SecretLab", "Screen X-Ray Web Fast-Fetch (fallback): ${fetched.lines.size} blocks")
                        return webResult
                    }
                }
            }

            pagesScanned++
            val beforeCount = uniqueTexts.size

            textAttrRegex.findAll(xml).forEach { m ->
                val clean = unescapeXml(m.groupValues[1])
                if (clean.isNotEmpty()) uniqueTexts.add(clean)
            }

            if (totalTreeNodes < 220) {
                treeBuilder.appendLine("--- Page $page ---")
                nodeRegex.findAll(xml).forEach { nm ->
                    if (totalTreeNodes >= 220) return@forEach
                    val tag = nm.value
                    val txt = unescapeXml(txtOnlyRegex.find(tag)?.groupValues?.getOrNull(1).orEmpty())
                    val desc = unescapeXml(descOnlyRegex.find(tag)?.groupValues?.getOrNull(1).orEmpty())
                    val rid = resIdRegex.find(tag)?.groupValues?.getOrNull(1).orEmpty().substringAfterLast('/')
                    val cls = clsRegex.find(tag)?.groupValues?.getOrNull(1).orEmpty().substringAfterLast('.')
                    val bnd = boundsRegex.find(tag)?.groupValues?.getOrNull(1).orEmpty()
                    if (txt.isNotBlank() || desc.isNotBlank() || rid.isNotBlank()) {
                        totalTreeNodes++
                        treeBuilder.append("• $cls")
                        if (rid.isNotBlank()) treeBuilder.append(" #$rid")
                        if (txt.isNotBlank()) treeBuilder.append(" \"$txt\"")
                        else if (desc.isNotBlank()) treeBuilder.append(" [$desc]")
                        if (bnd.isNotBlank()) treeBuilder.append(" $bnd")
                        treeBuilder.appendLine()
                    }
                }
            }

            if (!fullPage || page >= limit) break

            val newlyAdded = uniqueTexts.size - beforeCount
            if (page > 1 && newlyAdded == 0) {
                drySwipes++
                if (drySwipes >= 2) break
            } else {
                drySwipes = 0
            }

            ShizukuShell.exec(
                "input swipe $swipeX $swipeStartY $swipeX $swipeEndY 260",
                timeoutMs = 4_000L
            )
            scrollsDone++
            kotlinx.coroutines.delay(380L)
        }

        // Auto-return back to starting position after Shizuku fallback scrolling
        if (scrollsDone > 0) {
            for (i in 0 until scrollsDone) {
                ShizukuShell.exec(
                    "input swipe $swipeX $swipeEndY $swipeX $swipeStartY 200",
                    timeoutMs = 3_000L
                )
                kotlinx.coroutines.delay(140L)
            }
        }

        val engineLabel = if (fullPage) "Shizuku Auto-Scroll" else "Shizuku Dump"
        val header = buildString {
            appendLine("=== $engineLabel (${uniqueTexts.size} text items · $pagesScanned page${if (pagesScanned == 1) "" else "s"}) ===")
            if (initialPkg.isNotBlank()) appendLine("Source App: $initialPkg")
            if (scrollsDone > 0) appendLine("Returned to starting scroll position ($scrollsDone swipe${if (scrollsDone == 1) "" else "s"}).")
            appendLine()
            append(treeBuilder)
        }

        val result = ScreenXrayResult(
            extractedTexts = uniqueTexts.toList(),
            rawTreeSummary = header.trimEnd(),
            pagesScanned = pagesScanned,
            foregroundPackage = initialPkg,
            captureEngine = engineLabel
        )
        lastXrayResult = result
        DiagnosticsLogStore.record("SecretLab", "Screen X-Ray ($engineLabel) captured ${uniqueTexts.size} items across $pagesScanned page(s)")
        return result
    }

    // ─── NEW LAB #4: SYSTEM RRO OVERLAY STUDIO (`cmd overlay`) ──────────────

    suspend fun listRroOverlays(): List<RroOverlayItem> = withContext(Dispatchers.IO) {
        val out = ShizukuShell.exec("cmd overlay list 2>/dev/null", timeoutMs = 8_000L).stdout
        var currentTarget = "android"
        val items = mutableListOf<RroOverlayItem>()
        out.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("[x] ") -> {
                    items.add(RroOverlayItem(line.removePrefix("[x] ").trim(), true, currentTarget))
                }
                line.startsWith("[ ] ") -> {
                    items.add(RroOverlayItem(line.removePrefix("[ ] ").trim(), false, currentTarget))
                }
                line.isNotEmpty() && !line.startsWith("---") && !line.startsWith("[") -> {
                    currentTarget = line
                }
            }
        }
        items.sortedWith(compareByDescending<RroOverlayItem> { it.enabled }.thenBy { it.packageName })
    }

    suspend fun toggleRroOverlay(overlayPkg: String, enable: Boolean): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val action = if (enable) "enable" else "disable"
            val res = ShizukuShell.exec("cmd overlay $action ${ShizukuShell.shellQuote(overlayPkg)} 2>&1", timeoutMs = 8_000L)
            DiagnosticsLogStore.record("SecretLab", "RRO Overlay $action $overlayPkg (ok=${res.isSuccess})")
            val msg = if (res.isSuccess && !res.combined.contains("Error", ignoreCase = true)) {
                "${if (enable) "Enabled" else "Disabled"} RRO overlay: $overlayPkg"
            } else {
                res.combined.trim().ifBlank { "Overlay toggle rejected by Android (immutable system overlay)" }
            }
            (res.isSuccess && !res.combined.contains("Error", ignoreCase = true)) to msg
        }

    // ─── NEW LAB #5: BACKGROUND JOB HIJACKER (`cmd jobscheduler`) ───────────

    suspend fun listScheduledUserJobs(): List<ScheduledJobItem> = withContext(Dispatchers.IO) {
        val out = ShizukuShell.exec(
            "dumpsys jobscheduler 2>/dev/null | grep -E 'JOB #[a-z0-9]+/[0-9]+:' -A 2 | head -n 180",
            timeoutMs = 8_000L
        ).stdout
        val items = mutableListOf<ScheduledJobItem>()
        val jobHeader = Regex("""JOB #[a-z0-9]+/(-?\d+):\s+\S+\s+([a-zA-Z0-9_.]+)/([^\s]+)""")
        val lines = out.lines()
        for (i in lines.indices) {
            val m = jobHeader.find(lines[i]) ?: continue
            val jobId = m.groupValues[1].toIntOrNull() ?: continue
            val pkg = m.groupValues[2]
            val svc = m.groupValues[3].substringAfterLast('.')
            val detail = lines.getOrNull(i + 1)?.trim().orEmpty().take(72)
            items.add(ScheduledJobItem(pkg, jobId, svc, detail))
        }
        items.distinctBy { "${it.packageName}:${it.jobId}" }.take(60)
    }

    suspend fun forceRunScheduledJob(pkg: String, jobId: Int): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val res = ShizukuShell.exec("cmd jobscheduler run -f ${ShizukuShell.shellQuote(pkg)} $jobId 2>&1", timeoutMs = 8_000L)
        DiagnosticsLogStore.record("SecretLab", "Force-ran JobScheduler job $pkg#$jobId")
        val out = res.combined.trim().ifBlank { "Triggered job #$jobId for $pkg" }
        res.isSuccess to out.take(180)
    }

    suspend fun triggerDockIdleMaintenance(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val res = ShizukuShell.exec("cmd jobscheduler trigger-dock-state idle 2>&1", timeoutMs = 6_000L)
        DiagnosticsLogStore.record("SecretLab", "Triggered dock idle maintenance state")
        res.isSuccess to "Signaled idle dock maintenance state to Android JobScheduler"
    }

    // ─── NEW LAB #6: PRECISION DISPLAY NITS & KELVIN CCT LAB (`cmd display`) ─

    suspend fun setDisplayBrightnessNits(nits: Float): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val clamped = nits.coerceIn(1f, 1500f)
        val nitsStr = String.format(Locale.US, "%.1f", clamped)
        val res = ShizukuShell.exec("cmd display set-brightness $nitsStr --unit nits 2>&1")
        DiagnosticsLogStore.record("SecretLab", "Set display luminance -> $nitsStr nits")
        res.isSuccess to "Display luminance calibrated to $nitsStr nits"
    }

    suspend fun setDisplayColorTempKelvin(kelvin: Int): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val res = ShizukuShell.exec("cmd display dwb-set-cct $kelvin 2>&1")
        DiagnosticsLogStore.record("SecretLab", "Display white-balance CCT -> ${if (kelvin < 0) "AUTO" else "${kelvin}K"}")
        res.isSuccess to if (kelvin < 0) {
            "Display color temperature restored to automatic ambient sensor"
        } else {
            "Display ambient white-balance forced to ${kelvin}K"
        }
    }

    suspend fun resetDisplayCalibration(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val res = ShizukuShell.exec(
            """
            cmd display dwb-set-cct -1 2>/dev/null
            cmd display reset-brightness-configuration 2>/dev/null
            """.trimIndent()
        )
        DiagnosticsLogStore.record("SecretLab", "Reset display nits & white-balance calibration")
        res.isSuccess to "Restored stock brightness curve & white-balance"
    }

    // ─── COMPATIBILITY HELPERS USED BY HOME, GUARDIAN, KILL SWITCH & POWER TOOLS ──

    suspend fun setDeepDoze(forceDeep: Boolean): ShellResult = withContext(Dispatchers.IO) {
        if (forceDeep) ShizukuShell.exec("dumpsys deviceidle force-idle")
        else ShizukuShell.exec("dumpsys deviceidle unforce")
    }

    suspend fun setMonochromeFocus(enabled: Boolean): ShellResult = withContext(Dispatchers.IO) {
        if (enabled) {
            ShizukuShell.exec(
                "settings put secure accessibility_display_daltonizer_enabled 1; " +
                    "settings put secure accessibility_display_daltonizer 0"
            )
        } else {
            ShizukuShell.exec("settings put secure accessibility_display_daltonizer_enabled 0")
        }
    }

    suspend fun reclaimRamAndCaches(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val res = ShizukuShell.exec(
            """
            am kill-all 2>/dev/null
            pm trim-caches 999G 2>/dev/null
            """.trimIndent(),
            timeoutMs = 20_000L
        )
        DiagnosticsLogStore.record("SecretLab", "Reclaimed RAM and trimmed caches")
        res.isSuccess to "Trimmed system caches and flushed idle background processes"
    }

    suspend fun batchCompileTopApps(mode: String = "speed-profile"): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val m = if (mode in setOf("speed", "speed-profile", "everything")) mode else "speed-profile"
        val res = ShizukuShell.exec(
            """
            CNT=0
            for p in $(pm list packages -3 2>/dev/null | sed 's/^package://' | head -n 15); do
              cmd package compile -m $m "${'$'}p" >/dev/null 2>&1 && CNT=${'$'}((CNT+1))
            done
            echo "COMPILED=${'$'}CNT"
            """.trimIndent(),
            timeoutMs = 120_000L
        )
        val count = res.stdout.substringAfter("COMPILED=", "0").trim().takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        DiagnosticsLogStore.record("SecretLab", "Batch AOT compile ($m): $count user apps")
        (count > 0) to "AOT compiled $count user app(s) with $m profile"
    }

    suspend fun captureLosslessScreenshot(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = "/sdcard/Pictures/ShizukuXtra"
        val outPath = "$dir/ShizukuXtra_Cap_$ts.png"
        val res = ShizukuShell.exec("mkdir -p $dir && screencap -p $outPath 2>&1", timeoutMs = 12_000L)
        DiagnosticsLogStore.record("SecretLab", "Lossless screenshot -> $outPath (ok=${res.isSuccess})")
        if (res.isSuccess) true to "Saved screenshot to $outPath"
        else false to "Screenshot failed: ${res.combined.trim()}"
    }

    suspend fun resetAllLabOverrides(): String = withContext(Dispatchers.IO) {
        ShizukuShell.exec(
            """
            cmd location providers set-test-provider-enabled gps false 2>/dev/null
            cmd location providers remove-test-provider gps 2>/dev/null
            cmd location providers remove-test-provider network 2>/dev/null
            cmd display dwb-set-cct -1 2>/dev/null
            cmd display reset-brightness-configuration 2>/dev/null
            settings delete secure icon_blacklist 2>/dev/null
            dumpsys deviceidle unforce 2>/dev/null
            settings put secure accessibility_display_daltonizer_enabled 0 2>/dev/null
            """.trimIndent(),
            timeoutMs = 15_000L
        )
        activeTeleportLabel = ""
        DiagnosticsLogStore.record("SecretLab", "All Secret Lab overrides reset to stock")
        "All Secret Lab overrides cleanly restored to stock"
    }
}

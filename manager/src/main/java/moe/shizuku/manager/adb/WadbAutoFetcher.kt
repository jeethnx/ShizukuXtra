package moe.shizuku.manager.adb

import android.Manifest
import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.Observer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.DiagnosticsLogStore
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Discovers active local Wireless Debugging / TCP ports, persists the last working loopback port
 * for instant zero-LAN reconnects on launch, and guards Android 16/17 local-network permissions
 * so background auto-connect never pops up a "connect to devices on local network" picker.
 */
object WadbAutoFetcher {

    private const val TAG = "WadbAutoFetcher"
    const val LOOPBACK_HOST = "127.0.0.1"
    private const val CACHE_TTL_MS = 120_000L

    @Volatile
    private var cachedPort: Int = -1

    @Volatile
    private var cachedAtMs: Long = 0L

    @Volatile
    private var lastAutoFailureAtMs: Long = 0L

    private const val AUTO_RETRY_COOLDOWN_MS = 15_000L

    private val isAutoStarting = AtomicBoolean(false)

    /**
     * Runtime permission required for mDNS discovery of Wireless Debugging on Android 16/17.
     * Returns null on Android 15 and below where no runtime grant is needed.
     */
    fun localNetworkPermission(): String? = when {
        Build.VERSION.SDK_INT >= 37 -> "android.permission.ACCESS_LOCAL_NETWORK"
        Build.VERSION.SDK_INT >= 36 -> Manifest.permission.NEARBY_WIFI_DEVICES
        else -> null
    }

    fun hasLocalNetworkPermission(context: Context): Boolean {
        val perm = localNetworkPermission() ?: return true
        return context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
    }

    fun isWirelessDebuggingEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return runCatching {
            Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        }.getOrDefault(false)
    }

    fun cachePort(port: Int) {
        if (port in 1..65535) {
            cachedPort = port
            cachedAtMs = System.currentTimeMillis()
            runCatching { ShizukuSettings.setLastKnownWadbPort(port) }
        }
    }

    fun clearCache() {
        cachedPort = -1
        cachedAtMs = 0L
        runCatching { ShizukuSettings.setLastKnownWadbPort(-1) }
    }

    fun getCachedPort(): Int {
        val port = cachedPort
        if (port in 1..65535 && (System.currentTimeMillis() - cachedAtMs) <= CACHE_TTL_MS) {
            return port
        }
        val persisted = runCatching { ShizukuSettings.getLastKnownWadbPort() }.getOrDefault(-1)
        return if (persisted in 1..65535) persisted else -1
    }

    /**
     * Fast, zero-LAN loopback probe (127.0.0.1) against the in-memory or persisted last-known
     * Wireless Debugging / TCP port. Never touches NsdManager or the local Wi-Fi network.
     */
    suspend fun getReachableCachedPort(): Int? = withContext(Dispatchers.IO) {
        val candidates = linkedSetOf<Int>()
        val inMem = cachedPort
        if (inMem in 1..65535) candidates.add(inMem)
        val persisted = runCatching { ShizukuSettings.getLastKnownWadbPort() }.getOrDefault(-1)
        if (persisted in 1..65535) candidates.add(persisted)
        val configuredTcp = runCatching { ShizukuSettings.getTcpPort() }.getOrDefault(-1)
        if (ShizukuSettings.getTcpMode() && configuredTcp in 1..65535) candidates.add(configuredTcp)

        for (port in candidates) {
            if (isLoopbackPortOpen(port)) {
                cachePort(port)
                return@withContext port
            }
        }
        if (inMem > 0) {
            cachedPort = -1
            cachedAtMs = 0L
        }
        null
    }

    fun isLoopbackPortOpen(port: Int, timeoutMs: Int = 350): Boolean {
        if (port !in 1..65535) return false
        return runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(LOOPBACK_HOST, port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }

    fun isPaired(): Boolean {
        return runCatching {
            PreferenceAdbKeyStore(ShizukuSettings.getPreferences()).hasSavedKey()
        }.getOrDefault(false)
    }

    fun ensureWirelessAdbIfPermitted(context: Context): Boolean {
        if (context.checkSelfPermission(WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return false
        return runCatching {
            val cr = context.contentResolver
            Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 0) {
                    Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
                }
            }
            true
        }.onFailure {
            Log.w(TAG, "Unable to toggle adb_wifi_enabled", it)
        }.getOrDefault(false)
    }

    /**
     * Discovers a live local ADB port for THIS device only:
     * 1. Explicit ADB TCP port property (`service.adb.tcp.port` / `persist.adb.tcp.port`).
     * 2. Persisted/cached loopback port probed directly on 127.0.0.1 (no LAN scan).
     * 3. Android 11+ Wireless Debugging mDNS discovery (only when Wireless Debugging is ON and
     *    local-network permission is already granted so no surprise OS device picker appears).
     */
    suspend fun discoverPort(
        context: Context,
        timeoutMs: Long = 8_000L,
        enableWifiAdbIfPermitted: Boolean = true
    ): Int? {
        val appContext = context.applicationContext

        // 1. Check existing ADB TCP port when TCP mode is enabled
        val tcpPort = EnvironmentUtils.getAdbTcpPort()
        if (tcpPort > 0 && ShizukuSettings.getTcpMode()) {
            cachePort(tcpPort)
            return tcpPort
        }

        // 2. Check cached / persisted / configured loopback port directly (zero LAN traffic)
        getReachableCachedPort()?.let { return it }

        // 3. Android 11+ Wireless Debugging mDNS discovery
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !EnvironmentUtils.isTlsSupported()) {
            return tcpPort.takeIf { it > 0 }
        }

        if (enableWifiAdbIfPermitted) {
            ensureWirelessAdbIfPermitted(appContext)
        }

        // Don't scan the LAN if Wireless Debugging is off or if Android 16/17 local-network
        // permission hasn't been granted yet.
        if (!isWirelessDebuggingEnabled(appContext)) {
            Log.d(TAG, "Skipping mDNS discovery: Wireless Debugging (adb_wifi_enabled) is off")
            return null
        }
        if (!hasLocalNetworkPermission(appContext)) {
            Log.i(TAG, "Skipping mDNS discovery: ${localNetworkPermission()} not granted")
            return null
        }

        val discovered = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Int?> { cont ->
                val resumed = AtomicBoolean(false)
                var mdns: AdbMdns? = null

                val observer = Observer<Pair<String, Int>> { (_, port) ->
                    if (port in 1..65535 && resumed.compareAndSet(false, true)) {
                        runCatching { mdns?.stop() }
                        cachePort(port)
                        cont.resume(port)
                    }
                }

                mdns = AdbMdns(appContext, AdbMdns.TLS_CONNECT, observer)
                cont.invokeOnCancellation {
                    runCatching { mdns.stop() }
                }

                if (!mdns.start()) {
                    if (resumed.compareAndSet(false, true)) {
                        cont.resume(null)
                    }
                }
            }
        }

        if (discovered != null && discovered in 1..65535) {
            cachePort(discovered)
            return discovered
        }
        return null
    }

    /**
     * Attempts to auto-connect to THIS device's Wireless Debugging and start Shizuku in the background.
     * Never scans the local network if the device isn't paired, Wireless Debugging is off, or
     * Android 16/17 local-network permission is denied.
     */
    suspend fun tryAutoStartInBackground(
        context: Context,
        reason: String,
        timeoutMs: Long = 8_000L
    ): Boolean {
        if (ShizukuSettings.isEmergencyKillSwitchActive()) {
            Log.i(TAG, "Auto-fetch ($reason) blocked: Emergency Kill Switch is active")
            return false
        }
        val appContext = context.applicationContext
        if (ShizukuStateMachine.isRunning() || runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            return true
        }
        if (ShizukuStateMachine.get() == ShizukuStateMachine.State.STARTING) {
            return false
        }

        // Throttle passive resume loops so a failed lookup doesn't keep probing on every screen switch
        val isPassive = reason == "app_resume"
        if (isPassive && (System.currentTimeMillis() - lastAutoFailureAtMs) < AUTO_RETRY_COOLDOWN_MS) {
            return false
        }

        if (!isPaired() && EnvironmentUtils.getAdbTcpPort() <= 0) {
            Log.d(TAG, "Auto-fetch ($reason): device not paired yet; skipping background discovery")
            return false
        }

        if (!isAutoStarting.compareAndSet(false, true)) {
            return false
        }

        return try {
            val port = discoverPort(appContext, timeoutMs = timeoutMs, enableWifiAdbIfPermitted = true)
            if (port == null || port !in 1..65535) {
                lastAutoFailureAtMs = System.currentTimeMillis()
                Log.d(TAG, "Auto-fetch ($reason): no local Wireless ADB port ready")
                return false
            }

            Log.i(TAG, "Auto-fetch ($reason): starting Shizuku on 127.0.0.1:$port")
            DiagnosticsLogStore.record(TAG, "Auto-starting via Wireless ADB 127.0.0.1:$port ($reason)")

            withContext(Dispatchers.IO) {
                AdbStarter.startAdb(appContext, port)
                Starter.waitForBinder()
            }

            val ok = ShizukuStateMachine.update() == ShizukuStateMachine.State.RUNNING
            if (ok) {
                lastAutoFailureAtMs = 0L
                DiagnosticsLogStore.record(TAG, "Auto-start succeeded ($reason)")
            } else {
                lastAutoFailureAtMs = System.currentTimeMillis()
            }
            ok
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Throwable) {
            lastAutoFailureAtMs = System.currentTimeMillis()
            Log.w(TAG, "Auto-fetch ($reason) failed: ${e.javaClass.simpleName}: ${e.message}")
            DiagnosticsLogStore.record(TAG, "Auto-fetch ($reason): ${e.javaClass.simpleName}")
            ShizukuStateMachine.update()
            false
        } finally {
            isAutoStarting.set(false)
        }
    }
}

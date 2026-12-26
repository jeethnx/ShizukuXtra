package moe.shizuku.manager.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Strictly local-device Wireless Debugging mDNS discovery.
 *
 * Improvements over the legacy implementation:
 * - Guards discovery behind Android 16/17 local-network runtime permission so NsdManager never
 *   triggers unexpected OS "choose a device on local network" pickers in the background.
 * - Uses NsdManager.registerServiceInfoCallback on API 34+ (and a serialized resolve queue on
 *   API 30-33) so other Android devices on the same Wi-Fi never cause resolve collisions.
 * - Normalizes IPv6 zone IDs and verifies TCP reachability on loopback (127.0.0.1) so Shizuku
 *   only ever connects to THIS device's Wireless Debugging daemon, never a remote LAN device.
 */
@RequiresApi(Build.VERSION_CODES.R)
class AdbMdns(
    context: Context,
    private val serviceType: String,
    private val observer: Observer<Pair<String, Int>>
) {

    private val appContext = context.applicationContext
    private val nsdManager: NsdManager? = appContext.getSystemService(NsdManager::class.java)
    private val listener = DiscoveryListener(this)
    private val ioExecutor: Executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "shizuku-adb-mdns").apply { isDaemon = true }
    }

    @Volatile
    private var registered = false

    @Volatile
    private var running = false

    @Volatile
    private var serviceName: String? = null

    // Serialized resolve queue for API 30-33 to avoid FAILURE_ALREADY_ACTIVE collisions
    private val resolveLock = Any()
    private val pendingResolves = ArrayDeque<NsdServiceInfo>()
    private var resolveInFlight = false

    // Active ServiceInfoCallbacks for API 34+
    private val serviceInfoCallbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()

    fun start(): Boolean {
        if (running) return true
        val manager = nsdManager ?: run {
            Log.w(TAG, "NsdManager unavailable")
            return false
        }
        if (!WadbAutoFetcher.hasLocalNetworkPermission(appContext)) {
            Log.i(TAG, "Skipping mDNS start for $serviceType: local network permission not granted")
            return false
        }
        running = true
        if (!registered) {
            try {
                manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (t: Throwable) {
                Log.w(TAG, "discoverServices failed for $serviceType: ${t.javaClass.simpleName}: ${t.message}")
                running = false
                registered = false
                return false
            }
        }
        return true
    }

    fun stop() {
        if (!running && !registered && serviceInfoCallbacks.isEmpty()) return
        running = false
        synchronized(resolveLock) {
            pendingResolves.clear()
            resolveInFlight = false
        }
        val manager = nsdManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && manager != null) {
            val callbacks = serviceInfoCallbacks.values.toList()
            serviceInfoCallbacks.clear()
            for (cb in callbacks) {
                runCatching { manager.unregisterServiceInfoCallback(cb) }
            }
        }
        if (registered && manager != null) {
            try {
                manager.stopServiceDiscovery(listener)
            } catch (t: Throwable) {
                Log.v(TAG, "stopServiceDiscovery ignored: ${t.message}")
                registered = false
            }
        }
    }

    private fun onDiscoveryStart() {
        registered = true
        if (!running) {
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
    }

    private fun onDiscoveryStartFailed() {
        registered = false
        running = false
    }

    private fun onDiscoveryStop() {
        registered = false
    }

    private fun onDiscoveryStopFailed() {
        registered = false
    }

    private fun onServiceFound(info: NsdServiceInfo) {
        if (!running) return
        val manager = nsdManager ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val key = "${info.serviceName}|${info.serviceType}"
            if (serviceInfoCallbacks.containsKey(key)) return
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    serviceInfoCallbacks.remove(key)
                    Log.v(TAG, "ServiceInfoCallback registration failed ($errorCode) for ${info.serviceName}")
                }

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    if (!running) return
                    val addresses = serviceInfo.hostAddresses
                    handleResolved(serviceInfo.serviceName, addresses, serviceInfo.port)
                }

                override fun onServiceLost() {
                    serviceInfoCallbacks.remove(key)
                    if (info.serviceName == serviceName) {
                        serviceName = null
                        observer.onChanged("" to -1)
                    }
                }

                override fun onServiceInfoCallbackUnregistered() {
                    serviceInfoCallbacks.remove(key)
                }
            }
            serviceInfoCallbacks[key] = callback
            try {
                manager.registerServiceInfoCallback(info, ioExecutor, callback)
            } catch (t: Throwable) {
                serviceInfoCallbacks.remove(key)
                Log.v(TAG, "registerServiceInfoCallback failed: ${t.message}")
            }
        } else {
            synchronized(resolveLock) {
                if (pendingResolves.size < 16) {
                    pendingResolves.addLast(info)
                }
                pumpResolveQueue()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun pumpResolveQueue() {
        if (!running) {
            pendingResolves.clear()
            resolveInFlight = false
            return
        }
        if (resolveInFlight) return
        val next = pendingResolves.pollFirst() ?: return
        resolveInFlight = true
        try {
            nsdManager?.resolveService(next, ResolveListener(this))
        } catch (t: Throwable) {
            Log.v(TAG, "resolveService failed: ${t.message}")
            onResolveFinished()
        }
    }

    private fun onResolveFinished() {
        synchronized(resolveLock) {
            resolveInFlight = false
            pumpResolveQueue()
        }
    }

    private fun onServiceLost(info: NsdServiceInfo) {
        if (info.serviceName == serviceName) {
            serviceName = null
            observer.onChanged("" to -1)
        }
    }

    private fun onLegacyServiceResolved(resolvedService: NsdServiceInfo) {
        val host = @Suppress("DEPRECATION") resolvedService.host
        val addresses = if (host != null) listOf(host) else emptyList()
        val port = resolvedService.port
        val name = resolvedService.serviceName
        ioExecutor.execute {
            try {
                handleResolved(name, addresses, port)
            } finally {
                onResolveFinished()
            }
        }
    }

    private fun handleResolved(resolvedName: String?, addresses: List<InetAddress>, port: Int) {
        if (!running || port !in 1..65535 || addresses.isEmpty()) return

        val localAddresses = collectLocalInterfaceAddresses()
        val matchedAddress = addresses.firstOrNull { addr ->
            if (addr.isLoopbackAddress) return@firstOrNull true
            val normalized = normalizeAddress(addr.hostAddress)
            normalized.isNotEmpty() && normalized in localAddresses
        }

        if (matchedAddress == null) {
            Log.v(TAG, "Ignoring remote LAN service '$resolvedName' on port $port")
            return
        }

        // Always prefer loopback (127.0.0.1) so we strictly connect to THIS device, never another LAN host.
        val loopbackReachable = isLoopbackPortListening(port)
        if (!loopbackReachable) {
            // For TLS_CONNECT, adbd always listens on loopback as well; reject non-loopback matches.
            if (serviceType == TLS_CONNECT) {
                Log.v(TAG, "Ignoring '$resolvedName' port $port: not listening on 127.0.0.1")
                return
            }
            val matchedHost = matchedAddress.hostAddress ?: return
            if (!isHostPortListening(matchedHost, port)) return
            serviceName = resolvedName
            observer.onChanged(matchedHost to port)
            return
        }

        serviceName = resolvedName
        observer.onChanged(LOOPBACK_HOST to port)
    }

    private fun collectLocalInterfaceAddresses(): Set<String> {
        val result = HashSet<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val addrs = iface.inetAddresses ?: continue
                while (addrs.hasMoreElements()) {
                    val norm = normalizeAddress(addrs.nextElement().hostAddress)
                    if (norm.isNotEmpty()) result.add(norm)
                }
            }
        } catch (t: Throwable) {
            Log.v(TAG, "Failed to enumerate network interfaces: ${t.message}")
        }
        return result
    }

    private fun normalizeAddress(raw: String?): String =
        raw?.substringBefore('%')?.trim()?.lowercase().orEmpty()

    private fun isLoopbackPortListening(port: Int): Boolean =
        isHostPortListening(LOOPBACK_HOST, port, timeoutMs = 450)

    private fun isHostPortListening(host: String, port: Int, timeoutMs: Int = 500): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    } catch (_: Throwable) {
        false
    }

    internal class DiscoveryListener(private val adbMdns: AdbMdns) : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            Log.v(TAG, "onDiscoveryStarted: $serviceType")
            adbMdns.onDiscoveryStart()
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.v(TAG, "onStartDiscoveryFailed: $serviceType, $errorCode")
            adbMdns.onDiscoveryStartFailed()
        }

        override fun onDiscoveryStopped(serviceType: String) {
            Log.v(TAG, "onDiscoveryStopped: $serviceType")
            adbMdns.onDiscoveryStop()
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.v(TAG, "onStopDiscoveryFailed: $serviceType, $errorCode")
            adbMdns.onDiscoveryStopFailed()
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            Log.v(TAG, "onServiceFound: ${serviceInfo.serviceName}")
            adbMdns.onServiceFound(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            Log.v(TAG, "onServiceLost: ${serviceInfo.serviceName}")
            adbMdns.onServiceLost(serviceInfo)
        }
    }

    internal class ResolveListener(private val adbMdns: AdbMdns) : NsdManager.ResolveListener {
        override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, errorCode: Int) {
            Log.v(TAG, "onResolveFailed: ${nsdServiceInfo.serviceName}, $errorCode")
            adbMdns.onResolveFinished()
        }

        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) {
            adbMdns.onLegacyServiceResolved(nsdServiceInfo)
        }
    }

    companion object {
        const val LOOPBACK_HOST = "127.0.0.1"
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
        const val TAG = "AdbMdns"
    }
}

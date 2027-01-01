package dev.andkarabiner.app.direct

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.NetworkInterface
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Finds the ports of this phone's wireless debugging, which change every time and are announced on the local network. */
object WirelessDebugging {
    const val PAIRING = "_adb-tls-pairing._tcp"
    const val CONNECT = "_adb-tls-connect._tcp"

    /** Blocks until the port is found, or returns null after [timeoutMillis]. */
    fun findPort(context: Context, service: String, timeoutMillis: Long): Int? {
        val manager = context.getSystemService(NsdManager::class.java)
        val found = LinkedBlockingQueue<NsdServiceInfo>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { found += info }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        val end = System.currentTimeMillis() + timeoutMillis
        fun left() = (end - System.currentTimeMillis()).coerceAtLeast(0)
        manager.discoverServices(service, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            while (true) {
                val info = found.poll(left(), TimeUnit.MILLISECONDS) ?: return null
                val resolved = resolve(manager, info, left().coerceAtMost(3000))
                if (resolved == null) {
                    // Resolving fails now and then while the service is being announced.
                    if (left() > 0) found += info
                    Thread.sleep(200)
                } else if (isThisPhone(resolved)) {
                    return resolved.port
                }
            }
        } finally {
            runCatching { manager.stopServiceDiscovery(listener) }
        }
    }

    @Suppress("DEPRECATION") // The replacement needs Android 14.
    private fun resolve(manager: NsdManager, info: NsdServiceInfo, timeoutMillis: Long): NsdServiceInfo? {
        val result = LinkedBlockingQueue<Result<NsdServiceInfo>>()
        manager.resolveService(info, object : NsdManager.ResolveListener {
            override fun onServiceResolved(info: NsdServiceInfo) { result += Result.success(info) }
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) { result += Result.failure(Exception("$error")) }
        })
        return result.poll(timeoutMillis, TimeUnit.MILLISECONDS)?.getOrNull()
    }

    /** Other phones on the same network may be debugging too. */
    @Suppress("DEPRECATION")
    private fun isThisPhone(info: NsdServiceInfo): Boolean {
        val host = info.host ?: return false
        return NetworkInterface.getNetworkInterfaces().asSequence().any { net -> net.inetAddresses.asSequence().any { it.hostAddress?.substringBefore('%') == host.hostAddress?.substringBefore('%') } }
    }
}

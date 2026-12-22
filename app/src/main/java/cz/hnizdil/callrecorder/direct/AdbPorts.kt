package cz.hnizdil.callrecorder.direct

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.Executor
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

/** Telefon chvíli ohlašuje i port, který už zavřel; živý port pozná to, že si ho nejde zabrat. */
internal fun isInUse(port: Int): Boolean = port > 0 && try {
    ServerSocket().use { it.reuseAddress = false; it.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), port)) }
    false
} catch (e: IOException) {
    true
}

/** Porty bezdrátového ladění se mění při každém zapnutí; telefon je ohlašuje v místní síti. */
class AdbPorts(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)

    suspend fun pairing(timeoutMs: Long): Int? = find("_adb-tls-pairing._tcp", timeoutMs)
    suspend fun connection(timeoutMs: Long): Int? = find("_adb-tls-connect._tcp", timeoutMs)

    private suspend fun find(type: String, timeoutMs: Long): Int? = withTimeoutOrNull(timeoutMs) { ports(type).firstOrNull() }

    private fun ports(type: String) = callbackFlow {
        // Bez vlastního vlákna: systém posílá poslední zprávu ještě po odhlášení a ukončené vlákno by shodilo aplikaci.
        val executor = Executor(Runnable::run)
        val resolving = ArrayList<NsdManager.ServiceInfoCallback>()
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(service: NsdServiceInfo) {
                val callback = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceUpdated(info: NsdServiceInfo) {
                        // V síti může být víc telefonů s laděním, zajímá nás jen tento.
                        val ours = info.hostAddresses.any { NetworkInterface.getByInetAddress(it) != null }
                        if (ours && isInUse(info.port)) trySend(info.port)
                    }
                    override fun onServiceLost() = Unit
                    override fun onServiceInfoCallbackRegistrationFailed(error: Int) = Unit
                    override fun onServiceInfoCallbackUnregistered() = Unit
                }
                synchronized(resolving) { resolving += callback }
                nsd.registerServiceInfoCallback(service, executor, callback)
            }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) { close() }
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discovery)
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(discovery) }
            synchronized(resolving) { resolving.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } } }
        }
    }
}

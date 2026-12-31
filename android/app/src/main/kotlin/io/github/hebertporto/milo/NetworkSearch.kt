package io.github.hebertporto.milo

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

/** Finds the home computer by its network announcement. Returns "address:port". */
suspend fun findHome(context: Context): String? {
    val nsd = context.getSystemService(NsdManager::class.java) ?: return null
    return withTimeoutOrNull(6_000) {
        suspendCancellableCoroutine { c ->
            val search = object : NsdManager.DiscoveryListener {
                private fun search() = this
                private var seeing = false
                override fun onServiceFound(s: NsdServiceInfo) {
                    // Android resolves one at a time.
                    if (seeing) return
                    seeing = true
                    @Suppress("DEPRECATION")
                    nsd.resolveService(s, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(s: NsdServiceInfo) {
                            val e = s.host
                            seeing = false
                            if (e is Inet4Address && c.isActive) { nsd.stop(search()); c.resume("${e.hostAddress}:${s.port}") }
                        }
                        override fun onResolveFailed(s: NsdServiceInfo, error: Int) { seeing = false; Log.w("MiloHome", "did not resolve: $error") }
                    })
                }
                override fun onServiceLost(s: NsdServiceInfo) = Unit
                override fun onDiscoveryStarted(t: String) = Unit
                override fun onDiscoveryStopped(t: String) = Unit
                override fun onStartDiscoveryFailed(t: String, error: Int) { Log.w("MiloHome", "did not search: $error"); if (c.isActive) c.resume(null) }
                override fun onStopDiscoveryFailed(t: String, error: Int) = Unit
            }
            c.invokeOnCancellation { nsd.stop(search) }
            nsd.discoverServices("_milo-home._tcp", NsdManager.PROTOCOL_DNS_SD, search)
        }
    }
}

private fun NsdManager.stop(b: NsdManager.DiscoveryListener) { try { stopServiceDiscovery(b) } catch (_: IllegalArgumentException) { /* had already stopped */ } }

package br.casa.robo

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

/** Finds the home computer by its network announcement. Returns "address:port". */
suspend fun procurarCasa(contexto: Context): String? {
    val nsd = contexto.getSystemService(NsdManager::class.java) ?: return null
    return withTimeoutOrNull(6_000) {
        suspendCancellableCoroutine { c ->
            val busca = object : NsdManager.DiscoveryListener {
                private fun busca() = this
                private var vendo = false
                override fun onServiceFound(s: NsdServiceInfo) {
                    // Android resolves one at a time.
                    if (vendo) return
                    vendo = true
                    @Suppress("DEPRECATION")
                    nsd.resolveService(s, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(s: NsdServiceInfo) {
                            val e = s.host
                            vendo = false
                            if (e is Inet4Address && c.isActive) { nsd.parar(busca()); c.resume("${e.hostAddress}:${s.port}") }
                        }
                        override fun onResolveFailed(s: NsdServiceInfo, erro: Int) { vendo = false; Log.w("MiloCasa", "não resolveu: $erro") }
                    })
                }
                override fun onServiceLost(s: NsdServiceInfo) = Unit
                override fun onDiscoveryStarted(t: String) = Unit
                override fun onDiscoveryStopped(t: String) = Unit
                override fun onStartDiscoveryFailed(t: String, erro: Int) { Log.w("MiloCasa", "não procurou: $erro"); if (c.isActive) c.resume(null) }
                override fun onStopDiscoveryFailed(t: String, erro: Int) = Unit
            }
            c.invokeOnCancellation { nsd.parar(busca) }
            nsd.discoverServices("_milo-casa._tcp", NsdManager.PROTOCOL_DNS_SD, busca)
        }
    }
}

private fun NsdManager.parar(b: NsdManager.DiscoveryListener) { try { stopServiceDiscovery(b) } catch (_: IllegalArgumentException) { /* had already stopped */ } }

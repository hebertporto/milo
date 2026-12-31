package br.casa.robo

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import br.casa.robo.conversa.Rede
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AparelhoTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun `le bateria e rede do Android`() {
        @Suppress("DEPRECATION")
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 72).putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_USB).putExtra(BatteryManager.EXTRA_TEMPERATURE, 314))
        val redes = app.getSystemService(ConnectivityManager::class.java)
        val c = ShadowNetworkCapabilities.newInstance()
        shadowOf(c).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(redes).setNetworkCapabilities(redes.activeNetwork, c)
        val a = Aparelho(app).sistema(perdendoCarga = false)
        assertEquals(72 to true, a.carga to a.ligado); assertEquals(31.4f, a.temperatura!!, 0.01f)
        assertEquals(Rede.WIFI, a.rede); assertFalse(a.internet)
        shadowOf(c).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        assertTrue(Aparelho(app).sistema(false).internet)
        shadowOf(redes).setDefaultNetworkActive(false); shadowOf(redes).setActiveNetworkInfo(null)
        assertEquals(Rede.NENHUMA, Aparelho(app).sistema(false).rede)
    }
}

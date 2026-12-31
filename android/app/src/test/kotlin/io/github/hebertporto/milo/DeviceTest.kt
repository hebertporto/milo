package io.github.hebertporto.milo

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import io.github.hebertporto.milo.conversation.Network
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
class DeviceTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun `reads Android's battery and network`() {
        @Suppress("DEPRECATION")
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 72).putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_USB).putExtra(BatteryManager.EXTRA_TEMPERATURE, 314))
        val networks = app.getSystemService(ConnectivityManager::class.java)
        val c = ShadowNetworkCapabilities.newInstance()
        shadowOf(c).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(networks).setNetworkCapabilities(networks.activeNetwork, c)
        val a = Device(app).system(losingCharge = false)
        assertEquals(72 to true, a.charge to a.on); assertEquals(31.4f, a.temperature!!, 0.01f)
        assertEquals(Network.WIFI, a.network); assertFalse(a.internet)
        shadowOf(c).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        assertTrue(Device(app).system(false).internet)
        shadowOf(networks).setDefaultNetworkActive(false); shadowOf(networks).setActiveNetworkInfo(null)
        assertEquals(Network.NONE, Device(app).system(false).network)
    }
}

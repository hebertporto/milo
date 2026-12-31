package br.casa.robo

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DespertarTest {
    private val c: Context = RuntimeEnvironment.getApplication()
    private fun alarmes() = shadowOf(c.getSystemService(AlarmManager::class.java)).scheduledAlarms

    @Test fun `o proximo despertar e hoje antes da hora e amanha depois dela`() {
        val m = 6 * 60 + 40
        assertEquals(LocalDateTime.of(2026, 12, 28, 6, 40), Despertar.proximo(LocalDateTime.of(2026, 12, 28, 5, 40), m))
        assertEquals(LocalDateTime.of(2026, 12, 29, 6, 40), Despertar.proximo(LocalDateTime.of(2026, 12, 28, 6, 40), m))
    }

    @Test fun `acende a tela apagada, e marca so um alarme, o do dia seguinte`() {
        Despertar.marcar(c, 400); Despertar.marcar(c, 410)
        assertEquals(1, alarmes().size)
        val energia = c.getSystemService(PowerManager::class.java)
        shadowOf(energia).turnScreenOn(false)
        Despertar().onReceive(c, Intent())
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        assertEquals(1, alarmes().size)
    }

    @Test fun `com a tela ja acesa nao mexe nela`() {
        ShadowPowerManager.clearWakeLocks()
        shadowOf(c.getSystemService(PowerManager::class.java)).turnScreenOn(true)
        Despertar().onReceive(c, Intent())
        assertNull(ShadowPowerManager.getLatestWakeLock())
    }
}

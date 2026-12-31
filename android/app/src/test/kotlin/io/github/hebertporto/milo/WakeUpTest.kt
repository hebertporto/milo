package io.github.hebertporto.milo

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
class WakeUpTest {
    private val c: Context = RuntimeEnvironment.getApplication()
    private fun alarms() = shadowOf(c.getSystemService(AlarmManager::class.java)).scheduledAlarms

    @Test fun `the next wake-up is today before the hour and tomorrow after it`() {
        val m = 6 * 60 + 40
        assertEquals(LocalDateTime.of(2026, 12, 28, 6, 40), WakeUp.next(LocalDateTime.of(2026, 12, 28, 5, 40), m))
        assertEquals(LocalDateTime.of(2026, 12, 29, 6, 40), WakeUp.next(LocalDateTime.of(2026, 12, 28, 6, 40), m))
    }

    @Test fun `lights the dark screen, and sets only one alarm, the next day's`() {
        WakeUp.mark(c, 400); WakeUp.mark(c, 410)
        assertEquals(1, alarms().size)
        val energy = c.getSystemService(PowerManager::class.java)
        shadowOf(energy).turnScreenOn(false)
        WakeUp().onReceive(c, Intent())
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        assertEquals(1, alarms().size)
    }

    @Test fun `with the screen already lit it leaves it alone`() {
        ShadowPowerManager.clearWakeLocks()
        shadowOf(c.getSystemService(PowerManager::class.java)).turnScreenOn(true)
        WakeUp().onReceive(c, Intent())
        assertNull(ShadowPowerManager.getLatestWakeLock())
    }
}

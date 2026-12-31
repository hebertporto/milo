package io.github.hebertporto.milo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargeWatcherTest {
    private val v = ChargeWatcher()
    private fun see(vararg charges: Int, pluggedIn: Boolean = true) = charges.forEach { v.see(it, pluggedIn) }

    @Test fun `from 95 to 13 while plugged in warns early and few times`() {
        val notices = (95 downTo 13).filter { see(it); v.notify(it) != null }
        assertEquals(listOf(90, 75, 60, 45, 30, 15), notices)
    }

    @Test fun `swinging one point or dropping a little does not warn`() {
        see(100, 99, 100, 99, 98, 97, 96)
        assertFalse(v.falling); assertNull(v.notify(96))
    }

    @Test fun `unplugged a drop is normal, and plugging in starts over`() {
        see(90, 80, 70, pluggedIn = false)
        assertFalse(v.falling)
        see(70, 71, 72); assertFalse(v.falling)
    }

    @Test fun `with a new charger the warning goes away, and a new drop warns again`() {
        see(60, 54); assertTrue(v.falling); assertNotNull(v.notify(54))
        see(55); assertTrue(v.falling)
        see(56); assertFalse(v.falling)
        see(70, 65); assertNotNull(v.notify(65))
    }

    @Test fun `without a reading it concludes nothing`() { see(50, -1, 50); assertFalse(v.falling) }
}

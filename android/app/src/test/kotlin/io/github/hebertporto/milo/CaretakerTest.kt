package io.github.hebertporto.milo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaretakerTest {
    private val noon = 12 * 60
    private fun read(degrees: Float = 33f, status: Int = 0, minute: Int = noon, ms: Long = 0) = Reading(degrees, status, minute, ms)

    @Test fun `by day and cool he stays awake at 60 frames`() {
        val c = Caretaker().evaluate(read())
        assertFalse(c.goToSleep); assertEquals(1, c.step); assertEquals(Heat.NORMAL, c.heat)
    }

    @Test fun `warm saves power without sleeping and only returns with margin`() {
        val k = Caretaker()
        assertEquals(Heat.NORMAL, k.evaluate(read(38.9f)).heat)
        val c = k.evaluate(read(39f))
        assertEquals(Heat.WARM, c.heat); assertFalse(c.goToSleep); assertEquals(2, c.step)
        assertEquals(Heat.WARM, k.evaluate(read(37.5f)).heat)
        assertEquals(Heat.NORMAL, k.evaluate(read(36.9f)).heat)
    }

    @Test fun `hot sleeps even when tapped and steps down one level at a time`() {
        val k = Caretaker()
        k.tapped(0)
        assertTrue(k.evaluate(read(43f)).goToSleep)
        assertTrue(k.evaluate(read(41.5f)).goToSleep)
        assertEquals(Heat.WARM, k.evaluate(read(40.9f)).heat)
        assertEquals(Heat.NORMAL, k.evaluate(read(30f)).heat)
    }

    @Test fun `Android's warning counts even without a temperature`() {
        assertEquals(Heat.NORMAL, Caretaker().evaluate(read(Float.NaN)).heat)
        assertEquals(Heat.NORMAL, Caretaker().evaluate(read(36.1f, status = 1)).heat)
        assertEquals(Heat.WARM, Caretaker().evaluate(read(Float.NaN, status = 2)).heat)
        assertEquals(Heat.HOT, Caretaker().evaluate(read(Float.NaN, status = 3)).heat)
    }

    private fun clockAt(h: Int, m: Int) = h * 60 + m

    @Test fun `sleeps at 8 pm and wakes by himself at 6_40`() {
        val k = Caretaker()
        assertFalse(k.evaluate(read(minute = clockAt(19, 59))).goToSleep)
        for (m in listOf(clockAt(20, 0), clockAt(23, 59), 0, clockAt(6, 39))) assertTrue("$m", k.evaluate(read(minute = m)).goToSleep)
        assertFalse(k.evaluate(read(minute = clockAt(6, 40))).goToSleep)
        // Restarted in the small hours or in the morning, the clock is enough.
        assertTrue(Caretaker().evaluate(read(minute = clockAt(6, 39))).goToSleep)
        assertFalse(Caretaker().evaluate(read(minute = clockAt(6, 40))).goToSleep)
    }

    @Test fun `a tap at night wakes him until two minutes after the last interaction`() {
        val k = Caretaker()
        assertTrue(k.evaluate(read(minute = 60, ms = 1000)).goToSleep)
        k.tapped(2_000)
        val c = k.evaluate(read(minute = 60, ms = 3_000))
        assertFalse(c.goToSleep); assertTrue(c.night); assertTrue(c.brightness < 0.2f)
        assertFalse(k.evaluate(read(minute = 61, ms = 2_000 + 119_000)).goToSleep)
        k.tapped(100_000)
        assertFalse(k.evaluate(read(minute = 63, ms = 100_000 + 119_000)).goToSleep)
        assertTrue(k.evaluate(read(minute = 63, ms = 100_000 + 120_000)).goToSleep)
    }

    @Test fun `an interaction that crosses 8 pm ends before he sleeps`() {
        val k = Caretaker()
        k.tapped(0)
        assertFalse(k.evaluate(read(minute = clockAt(19, 58), ms = 1_000)).goToSleep)
        // The conversation goes on: the screen reports every round.
        k.tapped(180_000)
        assertFalse(k.evaluate(read(minute = clockAt(20, 1), ms = 180_000)).goToSleep)
        assertFalse(k.evaluate(read(minute = clockAt(20, 2), ms = 299_000)).goToSleep)
        assertTrue(k.evaluate(read(minute = clockAt(20, 3), ms = 300_000)).goToSleep)
    }

    @Test fun `an early routine wakes him before the hour`() {
        assertFalse(Caretaker().evaluate(read(minute = clockAt(6, 0)), busy = true).goToSleep)
    }

    @Test fun `the test applies to the next morning`() {
        val p = io.github.hebertporto.milo.faces.Person("x", "Mia", io.github.hebertporto.milo.faces.Role.ADULT, emptyList())
        val wakes = java.time.LocalTime.of(6, 40)
        assertEquals(java.time.LocalDate.of(2026, 12, 28), morningTest(p, java.time.LocalDateTime.of(2026, 12, 27, 21, 30), wakes).onlyOn)
        assertEquals(java.time.LocalDate.of(2026, 12, 28), morningTest(p, java.time.LocalDateTime.of(2026, 12, 28, 0, 30), wakes).onlyOn)
    }

    @Test fun `the log says why he slept or woke`() {
        val k = Caretaker()
        assertEquals("fell asleep: outside hours, no interaction", k.evaluate(read(minute = 60)).reason())
        k.tapped(0); assertEquals("woke up: interaction outside hours", k.evaluate(read(minute = 60, ms = 1)).reason())
        assertEquals("woke up: within hours", k.evaluate(read()).reason())
        assertEquals("fell asleep: heat", k.evaluate(read(44f)).reason())
    }
}

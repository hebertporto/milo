package io.github.hebertporto.milo.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import kotlin.random.Random

class TimeToSpeakTest {
    private val leo = Seen("l", "Leo", adult = false)
    private val mia = Seen("a", "Mia", adult = true)
    private val min = 60_000L
    private val second = LocalDateTime.of(2026, 12, 28, 8, 0)
    private var pending: Answer? = null
    private var lines = listOf("broken", "l\t2026-12-27")
    private val storage = object : Store { override fun read() = lines; override fun persist(additions: List<String>) { lines = additions } }
    private val withHello = mutableListOf<Boolean>()
    private fun open() = TimeToSpeak(luck = Random(1), storage = storage) { _, _, stranger, hello -> pending.takeIf { !stranger }.also { if (it != null) { pending = null; withHello += hello } } }
    private val h = open()

    private fun TimeToSpeak.see(t: Long, vararg who: Seen, start: LocalDateTime = second, can: Boolean = true, stranger: Boolean = false) =
        see(who.toList(), stranger, t, start.plusNanos(t * 1_000_000), can)
    /** Someone in view for [ms], four times per second. Returns what he did. */
    private fun visit(t: Long, ms: Long, vararg who: Seen, at: TimeToSpeak = h, start: LocalDateTime = second) =
        (t..t + ms step 250).mapNotNull { at.see(it, *who, start = start) }
    private fun List<Gesture>.reasons() = map { it.reason.removePrefix("spoke: ") }
    private fun sentence(g: Gesture) = (g as Gesture.Speak).answer.speech

    @Test fun `one hello by name per day, and only smiles for the rest of it`() {
        val day = (0..47).flatMap { visit(it * 15 * min, 3_000, leo) }
        assertEquals(listOf("hello") + List(47) { "only looked" }, day.reasons())
        assertTrue("Leo" in sentence(day.first()))
        assertEquals("past midnight", listOf("only looked"), visit(17 * 60 * min, 3_000, leo).reasons())
        assertEquals("another day", listOf("hello", "only looked"), (visit(22 * 60 * min, 3_000, leo) + visit(23 * 60 * min, 3_000, leo)).reasons())
    }

    @Test fun `the hello belongs to each person`() {
        visit(0, 3_000, leo)
        assertEquals(listOf("hello"), visit(5 * min, 3_000, mia).reasons())
        assertEquals(listOf("only looked"), visit(60 * min, 3_000, leo, mia).reasons())
    }

    @Test fun `with something pending the hello goes along, and the next reminder does not greet`() {
        pending = Answer("a"); visit(0, 3_000, leo)
        pending = Answer("b"); visit(60 * min, 3_000, leo)
        assertEquals(listOf(true, false), withHello)
        assertEquals(listOf("only looked"), visit(120 * min, 3_000, leo).reasons())
    }

    @Test fun `whoever he does not recognize hears nothing`() {
        for (t in 0..60_000L step 250) assertNull(h.see(t, stranger = true))
    }

    @Test fun `reopening the app does not repeat the hello`() {
        assertEquals(listOf("hello"), visit(0, 3_000, leo, at = open()).reasons())
        for (t in 1..10) assertEquals(listOf("only looked"), visit(t * 60 * min, 3_000, leo, at = open()).reasons())
        assertEquals(listOf("hello"), visit(24 * 60 * min, 3_000, leo, at = open()).reasons())
    }

    @Test fun `a half-second glimpse yields nothing`() = assertEquals(emptyList<Gesture>(), visit(0, 500, leo))

    @Test fun `pending things come first, also for passers-by, but not in front of a stranger`() {
        visit(0, 3_000, leo)
        pending = Answer("Hi, Leo! Don't forget: feed the dog.")
        assertNull(h.see(5 * min, leo, stranger = true))
        assertEquals("only looked", h.see(5 * min + 1_000, leo, stranger = true)?.reason)
        assertEquals("spoke: something pending", h.see(5 * min + 1_250, leo)?.reason)
        assertEquals(emptyList<Gesture>(), visit(5 * min + 1_500, 3_000, leo))
    }

    @Test fun `after the routine or a conversation there is no hello on the same visit, and only who heard it uses up the day's hello`() {
        h.see(0, leo); h.hasSpoken(listOf("l"))
        assertEquals(emptyList<Gesture>(), visit(250, 5_000, leo))
        for (t in 6_000L..min step 250) assertNull(h.see(t, leo, can = false))
        assertEquals(listOf("hello"), visit(30 * min, 3_000, leo).reasons())
        assertTrue(h.greet("a", second)); assertEquals(false, h.greet("a", second.plusHours(3)))
        assertEquals("the routine already greeted", listOf("only looked"), visit(40 * min, 3_000, mia).reasons())
    }

    @Test fun `quiet, he only smiles`() = assertEquals(listOf("only looked"), visit(0, 30_000, leo, at = TimeToSpeak(Rhythm.QUIET)).reasons())

    @Test fun `whoever arrives later is greeted alone, and together in one sentence`() {
        visit(0, 3_000, leo)
        val f = sentence(visit(3_250, 2_000, leo, mia).single())
        assertTrue(f, "Mia" in f && "Leo" !in f)
        assertTrue("Leo and Mia" in sentence(visit(24 * 60 * min, 2_000, leo, mia).single()))
    }
}

package io.github.hebertporto.milo.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

/** A school-day Tuesday, watch in hand. */
class HomeDayTest {
    private class InMemory : Store { var lines = emptyList<String>(); override fun read() = lines; override fun persist(lines: List<String>) { this.lines = lines } }
    private val tue = LocalDate.of(2027, 1, 12)
    private val week = DayOfWeek.entries.toSet() - setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
    private val storage = InMemory()
    private fun h(s: String, d: LocalDate = tue) = d.atTime(LocalTime.parse(s))
    private fun t(id: String, who: String, title: String, clockTime: String?, until: String? = null, speech: String = "it's time: ${title.lowercase()}.", later: Later = Later.REMEMBERS, count: Boolean = false, wakes: Boolean = false, date: LocalDate? = null) =
        Arranged(id, who, title, speech, clockTime?.let(LocalTime::parse), until?.let(LocalTime::parse), week, date, later, count, skipsDaysOff = true, wakes = wakes)
    private val people = listOf(Resident("a", "Mia", "#8fb0ff", false), Resident("b", "Zoe", "#8be0a4", false), Resident("r", "Sam", "#ffb27a", true), Resident("all", "Everyone", "#d9e3e6", true))
    private val morning = arrayOf(
        t("cafe", "a", "Breakfast", "06:50", "07:20"), t("rem", "a", "Medicine", "07:00", "07:20", later = Later.JUST_SAYS, count = true),
        t("lan", "b", "Lunch box in the backpack", "07:00", "07:20", later = Later.FORGETS), t("den", "a", "Brush your teeth", "07:10", "07:20"),
        t("go", "a", "Leave for school", "07:20", "07:25", later = Later.FORGETS),
    )
    private fun day(vararg l: Arranged, limits: Limits = Limits()) = HomeDay(storage, zone = { ZoneOffset.ofHours(-5) }).apply { receive(Calendar(people, l.toList(), limits = limits), tue, emptyMap(), h("05:00")) }
    /** Moves in 20-second steps and returns what he said, with the time. */
    private fun HomeDay.until(from: String, a: String, blocker: String? = null, d: LocalDate = tue): List<Pair<String, String>> {
        val speeches = mutableListOf<Pair<String, String>>(); var q = h(from, d)
        while (q <= h(a, d)) { walk(q, blocker)?.let { speeches += q.toLocalTime().toString() to it.speech }; q = q.plusSeconds(20) }
        return speeches
    }
    private fun HomeDay.what() = toSend(1000).map { "${it.task} ${it.what}" }

    @Test fun `calls on time, repeats once and goes quiet`() {
        val d = day(t("x", "a", "Feed the fish", "07:30", "08:00", "it's time to feed the fish."))
        assertEquals(listOf("07:30" to "Hey Mia, are you there? It's time to feed the fish.", "07:33" to "Mia, me again. It's time to feed the fish."), d.until("07:00", "09:00"))
        assertEquals(listOf("x called", "x called"), d.what())
    }

    @Test fun `a whole morning without answers has few lines, and mentions what is left`() {
        val speeches = day(*morning).until("06:40", "09:00")
        assertEquals(speeches.toString(), 5, speeches.count { "Mia" in it.second })
        assertEquals(speeches.toString(), 6, speeches.size)
        assertEquals("Mia, it's time: medicine. Still open: breakfast. Zoe, it's time: lunch box in the backpack.", speeches.first { it.first == "07:00" }.second)
        assertTrue(speeches.none { it.first > "07:25" })
    }

    @Test fun `the button stays five minutes past the deadline, then becomes a sign in the corner`() {
        val d = day(t("x", "a", "Feed the fish", "07:30", "08:00"))
        d.until("07:00", "08:04")
        assertEquals(listOf("Feed the fish"), d.panel(h("08:04")).buttons.map { it.title })
        d.until("08:04", "08:06")
        val p = d.panel(h("08:06"))
        assertEquals(0, p.buttons.size); assertEquals(listOf(PersonSign("a", "Mia", "#8fb0ff", 1)), p.signals)
        d.show("a", h("08:10"))
        assertEquals("From 7:30", d.panel(h("08:10")).buttons.single().line)
        assertEquals(0, d.panel(h("08:11")).buttons.size)
        assertEquals("That's everything. Great job!", d.run { show("a", h("08:12")); tap("x", h("08:12")) }!!.speech)
        assertEquals(0, d.panel(h("08:13")).signals.size)
    }

    @Test fun `tapping completes and tapping again undoes`() {
        val d = day(t("x", "a", "Feed the fish", "07:30", "08:00"), t("y", "b", "Read", "07:30", "08:00"))
        d.until("07:29", "07:30")
        assertEquals("Nice, Mia!", d.tap("x", h("07:31"))!!.speech)
        assertEquals(listOf(true, false), d.panel(h("07:31")).buttons.map { it.done })
        assertNull(d.tap("x", h("07:31")))
        assertEquals(listOf(false, false), d.panel(h("07:31")).buttons.map { it.done })
        d.tap("x", h("07:32"))
        assertEquals(listOf("Read"), d.panel(h("07:33")).buttons.map { it.title })
        assertTrue(d.until("07:32", "07:59").all { "Zoe" in it.second && "Mia" !in it.second })
    }

    @Test fun `up to three buttons, one per person first`() {
        val d = day(*morning, t("trash", "r", "Trash", "07:00", "07:30"))
        d.until("06:40", "07:10")
        val p = d.panel(h("07:10"))
        assertEquals(listOf("Brush your teeth", "Lunch box in the backpack", "Trash"), p.buttons.map { it.title })
        assertEquals(2, p.more)
    }

    @Test fun `reminds later once in the morning and once in the afternoon, and never orders anyone to take medicine`() {
        val d = day(*morning)
        d.until("06:40", "07:40")
        assertNull("whoever is leaving does not hear", d.remember("Mia", true, false, h("07:45")))
        assertNull("nor in front of the wrong person", d.remember("Mia", false, false, h("08:00")))
        assertEquals("Good morning, Mia! Don't forget, still open today: breakfast and brush your teeth. Medicine was not checked today.", d.remember("Mia", true, true, h("08:00"))!!.speech)
        assertNull(d.remember("Mia", true, false, h("08:10")))
        assertNull(d.remember("Mia", true, false, h("11:30")))
        assertNotNull(d.remember("mia", true, false, h("15:30")))
        assertNull(d.remember("Mia", true, false, h("19:00")))
        assertNull("Zoe only had what no longer made sense", d.remember("Zoe", true, false, h("16:00")))
        assertEquals("Sam, Mia: medicine was not checked today.", d.remember("Sam", true, false, h("16:00"))!!.speech)
        assertNull("tells the adult only once", d.remember("Sam", true, false, h("18:00")))
    }

    @Test fun `starts over the next day, without mentioning what was left`() {
        val d = day(*morning)
        d.until("06:40", "09:00")
        val fourth = tue.plusDays(1)
        d.walk(h("00:01", fourth))
        assertEquals(DayPanel(), d.panel(h("00:01", fourth)))
        assertNull(d.remember("Mia", true, false, h("06:45", fourth)))
        assertEquals("06:50", d.until("06:40", "06:51", d = fourth).single().first)
    }

    @Test fun `with no time set, speaks when he sees the person`() {
        val d = day(t("x", "r", "Buy poster board", null, date = tue))
        assertEquals(emptyList<Any>(), d.until("06:00", "09:00"))
        assertEquals("Good morning, Sam! Don't forget, still open today: buy poster board.", d.remember("Sam", true, true, h("09:00"))!!.speech)
        assertEquals("Any time today", d.panel(h("09:00")).buttons.single().line)
    }

    @Test fun `asleep he only calls if marked, and the rest is logged`() {
        val d = day(t("x", "a", "Swim practice", "05:30", "05:50", wakes = true), t("y", "a", "Water", "05:30", "05:50"))
        assertEquals("05:30", d.until("05:20", "05:31").single().first)
        assertTrue(d.counts(h("05:31")))
        assertFalse(d.counts(h("05:56")))
        assertEquals("he sleeps at that time", d.toSend().single { it.task == "y" }.note)
        assertEquals(h("05:30", tue.plusDays(1)), d.nextTime(h("05:31")))
    }

    @Test fun `busy, he calls as soon as he can, or tells why he did not`() {
        val x = t("x", "a", "Feed the fish", "07:30", "07:40")
        var d = day(x)
        assertEquals(emptyList<Any>(), d.until("07:29", "07:34", "someone was talking with him"))
        assertEquals(listOf("07:34", "07:37"), d.until("07:34", "07:50").map { it.first })
        storage.lines = emptyList(); d = day(x)
        d.until("07:29", "07:50", "settings were open")
        assertEquals(listOf("x mute"), d.what()); assertEquals("settings were open", d.toSend().single().note)
    }

    @Test fun `an app closed at the time tells later, and reopening does not repeat the call`() {
        val a = Calendar(people, listOf(t("x", "a", "Feed the fish", "07:30", "08:00")))
        val d = day(*a.tasks.toTypedArray())
        d.until("07:29", "07:33")
        val e = HomeDay(storage, zone = { ZoneOffset.ofHours(-5) }).apply { open(a) }
        assertEquals(emptyList<Any>(), e.until("07:33", "07:50"))
        assertEquals(2, e.toSend().size)
        val fourth = tue.plusDays(1)
        e.walk(h("09:00", fourth))
        assertEquals("the app was not running", e.toSend().last().note)
    }

    @Test fun `added after its time, it starts the next day`() {
        val d = HomeDay(storage, zone = { ZoneOffset.ofHours(-5) })
        d.receive(Calendar(people, listOf(*morning)), tue, emptyMap(), h("12:00"))
        assertEquals(emptyList<Any>(), d.until("12:00", "13:00"))
        assertEquals(DayPanel(), d.panel(h("13:00"))); assertEquals(0, d.toSend().size)
    }

    @Test fun `what the site marked counts here, except what the phone has not reported yet`() {
        val x = t("x", "a", "Feed the fish", "07:30", "08:00"); val a = Calendar(people, listOf(x))
        val d = day(x)
        d.receive(a, tue, mapOf("x" to Known(emptyList(), h("07:00"))), h("07:01"))
        assertEquals(emptyList<Any>(), d.until("07:29", "08:30"))
        d.receive(a, tue, mapOf("x" to Known(emptyList(), null)), h("07:29"))
        assertEquals(1, d.until("07:30", "07:31").size)
        d.tap("x", h("07:31"))
        d.receive(a, tue, mapOf("x" to Known(emptyList(), null)), h("07:31"))
        assertTrue("the old answer does not uncheck", d.panel(h("07:31")).buttons.single().done)
        d.sent(d.toSend().map { it.id })
        assertEquals(0, d.toSend().size)
        d.receive(a, tue, mapOf("x" to Known(listOf(LocalTime.of(7, 30)), null)), h("07:32"))
        assertFalse(d.panel(h("07:32")).buttons.single().done)
    }

    private fun conversation(d: HomeDay, list: TaskList, now: () -> LocalDateTime) = Conversation(list, now = now, day = d)

    @Test fun `done by voice completes the called task`() {
        var now = h("07:30")
        val d = day(t("x", "a", "Brush your teeth", "07:30", "08:00"), t("y", "b", "Make the bed", "07:45", "08:00"))
        val c = conversation(d, TaskList(InMemory())) { now }
        d.walk(now)
        assertEquals("That's everything. Great job!", c.answer(listOf("I'm done")).speech)
        assertEquals("Okay, I put it back.", c.answer(listOf("undo")).speech)
        assertEquals(1, d.panel(now).buttons.count { !it.done })
        now = h("07:46"); d.walk(now)
        assertEquals("Okay!", c.answer(listOf("not yet")).speech)
        assertEquals("Nice, Mia!", c.answer(listOf("I brushed my teeth")).speech)
        assertEquals(listOf("Make the bed"), d.panel(h("07:47")).buttons.map { it.title })
    }

    @Test fun `what is on the phone's list still belongs to it`() {
        val l = TaskList(InMemory())
        val d = day(t("x", "a", "Brush your teeth", "07:30", "08:00"))
        l.create("feed the dog", null, When(tue), Kind.TASK, h("07:00"))
        val c = conversation(d, l) { h("07:31") }
        c.answer(listOf("I fed the dog"))
        assertEquals(0, l.openTasks.size); assertEquals(listOf<String>(), d.what())
    }

    /** Installed in the evening with tasks for the next day: nothing is open, done or missed yet. */
    @Test fun `installed at night it ignores the past day and calls the next morning`() {
        val a = Calendar(people, listOf(t("cafe", "a", "Breakfast", "06:50", "07:20"), t("den", "b", "Brush your teeth", "07:10", "07:20")))
        val d = HomeDay(storage) { ZoneOffset.UTC }
        d.receive(a, tue, emptyMap(), h("21:24"))
        assertNull(d.walk(h("21:25")))
        d.summary(h("21:25")).let { assertTrue(it, "2 tasks, 2 today, open 0, done 0, missed 0, 0 facts" in it && "next 2027-01-13T06:50" in it) }
        val fourth = tue.plusDays(1)
        // The whole night, with the app reopened in the middle and the Mac mini sending the calendar again.
        var he = d; val speeches = mutableListOf<String>(); var m = h("21:26")
        while (m < h("07:30", fourth)) {
            if (m == h("03:00", fourth)) { he = HomeDay(storage) { ZoneOffset.UTC }; he.open(a) }
            if (m.minute % 5 == 0) he.receive(a, m.toLocalDate(), emptyMap(), m)
            he.walk(m)?.let { speeches += "${m.toLocalTime()} ${it.speech}" }
            m = m.plusMinutes(1)
        }
        assertEquals(listOf("06:50", "06:53", "07:10", "07:13"), speeches.map { it.take(5) })
        assertTrue(speeches[0], "Mia" in speeches[0] && "breakfast" in speeches[0])
        assertTrue("missed 2" in he.summary(m))
    }
}

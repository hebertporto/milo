package io.github.hebertporto.milo.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.random.Random

class RoutineTest {
    // Tuesday, 7 am.
    private var now = LocalDateTime.of(2027, 1, 12, 7, 0)
    private class Memory : Store { var l = emptyList<String>(); override fun read() = l; override fun persist(lines: List<String>) { l = lines } }
    private val memory = Memory()
    private val routine = Routine("leo", "Leo", listOf("Get dressed", "Eat breakfast", "Brush your teeth").map { RoutineStep(it) }, id = "r")
    private val routines = RoutineConductor(memory, Random(3)).also { it.save(routine) }
    private val milo = Conversation(TaskList(Memory()), { now }, Random(1), routines)

    /** Passes the time with the camera seeing these people and collects what he said. */
    private fun pass(seconds: Int, vararg who: String): List<Answer> = (1..seconds).mapNotNull {
        now = now.plusSeconds(1)
        routines.observe(who.toSet(), who.toSet() - "leo", now, canSpeak = true)
    }
    private fun say(s: String) = milo.answer(listOf(s))

    @Test fun `from arrival to the end, one step at a time`() {
        assertEquals(emptyList<Answer>(), pass(60))
        val hello = pass(10, "leo").single()
        assertTrue(hello.speech, "Hi, Leo! You have 59 minutes. First: get dressed." == hello.speech)
        assertTrue(hello.resume && hello.attentive)
        pass(120)
        val back = pass(10, "leo").single()
        assertTrue(back.speech, "Get dressed" in back.speech && back.attentive && back.resume)
        assertTrue("Next: eat breakfast." in say("yes").speech)
        assertTrue("Last one: brush your teeth." in say("I ate my breakfast").speech)
        assertTrue(routines.occupies("leo", now))
        val end = say("done")
        assertTrue(end.speech, "You did it, Leo!" in end.speech && "minutes" in end.speech && !end.resume)
        assertFalse(routines.occupies("leo", now))
        assertEquals(emptyList<Any>(), pass(2_400, "leo") + routines.frames(now))
        assertEquals("Leo, it's time to go! Have a great day!", pass(1_200, "leo").single().speech)
    }

    @Test fun `reminds little and calmly, and says when to leave`() {
        val speeches = pass(3_600, "leo").map { it.speech }
        assertEquals(speeches.toString(), 4, speeches.size)
        assertTrue(speeches[2], "5 minutes until you leave. Left: get dressed, eat breakfast and brush your teeth." in speeches[2])
        assertTrue(speeches[3], "time to go" in speeches[3])
        assertEquals(emptyList<Answer>(), pass(600, "leo"))
    }

    @Test fun `not yet, what is next and skip`() {
        pass(5, "leo"); pass(120); pass(5, "leo")
        assertTrue(say("not yet").let { !it.resume && "Next" !in it.speech })
        assertTrue("Now: get dressed." in say("what's next").speech)
        assertTrue("Next: eat breakfast." in say("skip it").speech)
        // Outside a question, the rest of the conversation stays the same.
        assertTrue("7:" in say("what time is it").speech)
        assertTrue("buy milk" in say("remind me to buy milk").speech)
    }

    @Test fun `starts by voice or tap without the camera`() {
        assertTrue("First: get dressed." in say("start my morning").speech)
        assertTrue("Next: eat breakfast." in routines.doneText("r", now)!!.speech)
        routines.save(Routine("zoe", "Zoe", listOf(RoutineStep("Find your shoes")), id = "b"))
        assertTrue("find your shoes" in say("start Zoe's morning").speech)
        assertEquals(listOf("Zoe", "Leo"), routines.frames(now).map { it.name })
        assertNotNull(routines.begin("r", now))
        assertEquals("Leo", routines.frames(now)[0].name)
    }

    @Test fun `quiet on weekends, days off and outside hours`() {
        now = LocalDateTime.of(2027, 1, 16, 7, 10)
        assertEquals(emptyList<Answer>(), pass(30, "leo"))
        now = LocalDateTime.of(2027, 1, 13, 7, 10)
        routines.changeDayOff(DayOff(LocalDate.of(2027, 1, 13), LocalDate.of(2027, 1, 14)))
        assertEquals(emptyList<Answer>(), pass(30, "leo"))
        now = LocalDateTime.of(2027, 1, 14, 6, 30)
        assertEquals(emptyList<Answer>(), pass(30, "leo"))
        now = LocalDateTime.of(2027, 1, 14, 8, 0)
        assertEquals(emptyList<Answer>(), pass(30, "leo"))
        now = LocalDateTime.of(2027, 1, 14, 7, 30)
        assertEquals(1, pass(30, "leo").size)
    }

    @Test fun `continues from where it stopped after reopening`() {
        pass(5, "leo"); say("done")
        routines.changeDayOff(DayOff(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 5)))
        val other = RoutineConductor(memory)
        assertEquals(routines.routines to routines.dayOff, other.routines to other.dayOff)
        assertEquals(routine, other.routines[0].copy(changedAt = null))
        assertEquals("Eat breakfast", other.frames(now).single().current?.text)
        assertEquals("Get dressed", other.frames(now.plusDays(1)).single().current?.text)
        assertEquals(LocalTime.of(8, 0), other.routines[0].exits)
    }

    @Test fun `another person does not start the routine, nor does someone just passing by`() {
        assertEquals(emptyList<Answer>(), pass(60, "mom"))
        assertEquals(emptyList<Answer>(), pass(1, "leo"))
        assertNull(routines.observe(emptySet(), emptySet(), now, true))
    }

    @Test fun `arrives at the last minute and uses the time left`() {
        now = LocalDateTime.of(2027, 1, 12, 7, 55, 30)
        val speeches = pass(300, "leo").map { it.speech }
        assertEquals(speeches.toString(), 2, speeches.size)
        assertTrue(speeches[0], "You have 5 minutes. First" in speeches[0])
    }

    @Test fun `nobody started, calls once at the set time`() {
        routines.save(routine.copy(calls = LocalTime.of(7, 10)))
        assertEquals(emptyList<Answer>(), pass(599))
        assertTrue("Are you here?" in pass(1_200).single().speech)
        assertTrue("First: get dressed." in say("I'm here").speech)
    }

    @Test fun `a check step never says to repeat and reaches the adult`() {
        routines.save(routine.copy(steps = listOf(RoutineStep("Feed the fish", check = true), RoutineStep("Eat breakfast"))))
        val hello = pass(5, "leo").single().speech
        assertTrue(hello, "a check: feed the fish. If you already did it, tell me. If you are not sure, ask a grown-up." in hello)
        assertTrue("ask a grown-up" in say("did I feed the fish").speech)
        val d = say("I don't remember")
        assertTrue(d.speech, "ask a grown-up" in d.speech && "eat breakfast" in d.speech)
        val note = pass(10, "mom").single()
        assertTrue(note.speech, "Feed the fish: I did not get a clear answer. Please check." in note.speech)
        assertEquals(emptyList<Answer>(), pass(60, "mom"))
    }

    @Test fun `a done check step has a time, can be undone and the adult knows`() {
        routines.save(routine.copy(steps = listOf(RoutineStep("Feed the fish", check = true), RoutineStep("Eat breakfast"))))
        pass(5, "leo")
        say("I fed the fish")
        assertTrue("told me it was done at 7:00 AM" in say("did I feed the fish").speech)
        assertTrue("a check: feed the fish" in say("no I didn't").speech)
        say("done")
        assertTrue("Leo said it was done at 7:00 AM" in pass(5, "mom").single().speech)
    }

    @Test fun `without an answer, the adult finds out after the time to leave`() {
        routines.save(routine.copy(steps = listOf(RoutineStep("Feed the fish", check = true))))
        assertEquals(emptyList<Answer>(), pass(30, "mom"))
        now = LocalDateTime.of(2027, 1, 12, 8, 30)
        assertTrue("Please check" in pass(10, "mom").single().speech)
        now = LocalDateTime.of(2027, 1, 16, 8, 30)
        assertEquals(emptyList<Answer>(), pass(10, "mom"))
    }

    private val facts = mutableListOf<String>()
    private fun test() = RoutineConductor(Memory(), Random(3), facts::add).also {
        it.save(Routine("me", "Mia", listOf("Drink a glass of water", "Open the blinds", "Check the milk").map { t -> RoutineStep(t) }, starts = LocalTime.of(6, 40), exits = null, onlyOn = LocalDate.of(2027, 1, 12)))
    }
    private fun RoutineConductor.pass(seconds: Int, vararg who: String) = (1..seconds).mapNotNull { now = now.plusSeconds(1); observe(who.toSet(), who.toSet(), now, true) }

    @Test fun `three tasks with no time to leave, one at a time`() {
        val c = test()
        val m = Conversation(TaskList(Memory()), { now }, Random(1), c)
        now = LocalDateTime.of(2027, 1, 11, 7, 0); assertEquals(emptyList<Answer>(), c.pass(20, "me"))
        now = LocalDateTime.of(2027, 1, 12, 6, 39); assertEquals(emptyList<Answer>(), c.pass(50, "me"))
        now = LocalDateTime.of(2027, 1, 12, 9, 0)
        assertEquals(emptyList<Answer>(), c.pass(20, "other"))
        val hello = c.pass(20, "me").single().speech
        assertTrue(hello, "Mia! I have 3 things for you. First: drink a glass of water." in hello)
        assertTrue("Next: open the blinds." in m.answer(listOf("done")).speech)
        // One reminder, and then silence while the person is around.
        assertEquals(1, c.pass(3_600, "me").size)
        // Gone for a few minutes and back: the pending one returns once.
        c.pass(400)
        assertTrue("Open the blinds" in c.pass(600, "me").single().speech)
        assertTrue("Last one: check the milk." in m.answer(listOf("yes I did")).speech)
        assertTrue("Mia!" in c.doneText(c.frames(now).single().id, now)!!.speech)
        assertEquals(emptyList<Answer>(), c.pass(3_600, "me"))
        assertEquals(listOf("confirmed step 1", "confirmed step 2", "confirmed step 3"), facts.filter { "confirmed" in it })
        assertTrue(facts.toString(), "finished" in facts && facts.none { "Mia" in it || "water" in it })
        now = now.plusDays(1); assertEquals(emptyList<Answer>(), c.pass(20, "me"))
    }

    @Test fun `being seen the night before or before dawn does not use up the morning's first time`() {
        // The app is updated in the middle of the night: everything comes back from the file.
        val file = Memory()
        var c = RoutineConductor(file, Random(3))
        c.save(Routine("me", "Mia", listOf("Drink a glass of water", "Open the blinds").map { RoutineStep(it) }, starts = LocalTime.of(6, 40), exits = null, onlyOn = LocalDate.of(2027, 1, 12), id = "r"))
        fun see(start: LocalDateTime, seconds: Int, canSpeak: Boolean) = (0 until seconds).mapNotNull { c.observe(setOf("me"), setOf("me"), start.plusSeconds(it.toLong()), canSpeak) }
        val day = LocalDate.of(2027, 1, 12)
        // Being allowed to speak is the worst case: at night, the app does not even let him.
        for (can in listOf(false, true)) {
            assertEquals(emptyList<Answer>(), see(day.minusDays(1).atTime(21, 13, 18), 120, can))
            assertEquals(emptyList<Answer>(), see(day.atTime(0, 5), 300, can))
            assertEquals(emptyList<Answer>(), see(day.atTime(6, 34), 359, can))
            assertNull(c.begin("r", day.atTime(2, 0)))
            c = RoutineConductor(file, Random(3))
        }
        val speech = see(day.atTime(7, 15), 10, true).single().speech
        assertTrue(speech, "2 things" in speech && "drink a glass of water" in speech)
    }

    @Test fun `reopened mid-routine, continues from the same step`() {
        val file = Memory()
        var c = RoutineConductor(file, Random(3))
        c.save(Routine("me", "Mia", listOf("Drink a glass of water", "Open the blinds").map { RoutineStep(it) }, starts = LocalTime.of(6, 40), exits = null, id = "r"))
        val clockTime = LocalDate.of(2027, 1, 12).atTime(7, 0)
        fun see(start: LocalDateTime) = (0 until 10).mapNotNull { c.observe(setOf("me"), setOf("me"), start.plusSeconds(it.toLong()), true) }
        see(clockTime); c.doneText("r", clockTime.plusSeconds(20))
        c = RoutineConductor(file, Random(3))
        val speech = see(clockTime.plusMinutes(1)).single().speech
        assertTrue(speech, "Open the blinds" in speech && "things for you" !in speech)
        assertEquals(listOf(true, false), c.frames(clockTime.plusMinutes(2)).single().steps.map { it.doneText })
    }

    /** The same morning with the model on: [say] shows whether the sentence went to it. */
    private val list = TaskList(Memory())
    private val withModel = Conversation(list, { now }, Random(1), routines, hasAssistant = { true })
    private fun goes(s: String) = withModel.answer(listOf(s)).lookup != null

    @Test fun `with the model, talk that only resembles a step goes to it`() {
        routines.save(routine.copy(steps = listOf("Drink a glass of water", "Check if we have milk", "Pack your lunch").map { RoutineStep(it) }))
        for (s in listOf("did we talk about our vacation", "did we talk about buying a dog", "did we buy milk", "have we met before", "did I take the trash out", "did I pack my lunch")) assertTrue("before: $s", goes(s))
        pass(5, "leo"); routines.doneText("r", now); routines.doneText("r", now)
        for (s in listOf(
            "did we talk about our vacation", "did we talk about buying a dog", "did we buy milk", "have we met before", "did we have fun today", "milo did we check the weather", "did I drink water",
            "how long do elephants live", "how much time is left on my timer", "what's next Tuesday", "what should I do for my birthday", "what else can you do", "start a story about my day", "I didn't sleep well",
            "skip to the end of the story", "yes but what about tomorrow", "no I said milk not bread", "wait what time is the game", "I think it will rain", "I have a new dog", "we have a lot of homework",
        )) assertTrue("during: $s", goes(s))
        for ((s, r) in listOf("what's next" to "pack your lunch", "how much time do I have" to "minutes", "what now" to "pack your lunch", "I packed my lunch" to "You did it", "no I didn't" to "took that back", "skip it" to "You did it")) withModel.answer(listOf(s)).let { assertTrue("$s: $it", it.lookup == null && r in it.speech) }
    }

    @Test fun `with the model, a short answer to the step stays on the phone, and a long one goes to it`() {
        pass(5, "leo"); pass(120); pass(5, "leo")
        assertTrue("Next: eat breakfast." in withModel.answer(listOf("yes I did")).speech)
        pass(120); pass(5, "leo")
        assertTrue(withModel.answer(listOf("not yet")).run { lookup == null && !resume })
        // Without an answer from the model, the open question still stands.
        pass(120); pass(200, "leo")
        routines.save(routine); pass(400); pass(5, "leo")
    }

    @Test fun `with the model, the check step never leaves the phone`() {
        routines.save(routine.copy(steps = listOf(RoutineStep("Feed the fish", check = true), RoutineStep("Eat breakfast"))))
        pass(5, "leo")
        for (s in listOf("did I feed the fish", "did I do it already", "have we fed the fish today")) withModel.answer(listOf(s)).let { assertTrue("$s: $it", it.lookup == null && "grown-up" in it.speech) }
        assertTrue("fish" !in routines.countSteps(now)!!)
        assertEquals("Morning steps today: eat breakfast, not done.", routines.countSteps(now))
        assertTrue("grown-up" in withModel.answer(listOf("I'm not sure")).speech)
    }

    @Test fun `without the model's answer the simple rules return, and the model knows about the routine`() {
        pass(5, "leo")
        val p = withModel.answer(listOf("so what do I do after that"))
        assertTrue(p.lookup != null)
        val q = withModel.answer(listOf("okay milo what's next for me on the list now"))
        assertTrue(q.lookup != null); assertTrue("Now: get dressed." in withModel.tell(q, null).speech)
        // The model understood "I put my clothes on" and asks to mark it: the step counts.
        val v = withModel.answer(listOf("I'm all dressed up")); assertTrue("breakfast" !in withModel.phoneTools.use("mark_done", mapOf("what" to "get dressed")).text)
        withModel.tell(v, Reply("Great!", true)).let { assertTrue("$it", "Next: eat breakfast." in it.speech && it.attentive && it.personal) }
        assertTrue("get dressed, done at 7:00 AM; eat breakfast, not done" in withModel.phoneTools.use("get_list", mapOf("list" to "done")).text)
    }

    /** The file was written by the code of 0.12.2. A new format must keep opening this one. */
    @Test fun `opens a saved file, and saving again loses nothing`() {
        val m = Memory().apply { l = RoutineTest::class.java.getResource("/routines.txt")!!.readText().lines().filter { it.isNotBlank() } }
        val before = m.l
        val c = RoutineConductor(m)
        val (r, single) = c.routines
        assertEquals("Léo & Mia" to listOf(RoutineStep("Eat breakfast"), RoutineStep("Feed the fish", true), RoutineStep("Pack 50% of your lunch + water")), r.name to r.steps)
        assertEquals(listOf(LocalTime.of(6, 40), LocalTime.of(7, 20), LocalTime.of(6, 50)), listOf(r.starts, r.exits, r.calls))
        assertEquals(LocalDate.of(2027, 1, 12) to null, single.onlyOn to single.exits)
        assertEquals(listOf(true, false, false), c.frames(LocalDateTime.of(2027, 1, 12, 6, 55)).first { it.id == "r1" }.steps.map { it.doneText })
        val s = c.summary(LocalDate.of(2027, 1, 13))
        assertTrue(s, "active on 2027-01-13: Léo & Mia" in s && "Feed the fish (check)" in s && "off on 2027-01-13: Zoe, only on 2027-01-12" in s && "off from 2027-02-01" in s)
        assertEquals("reading does not write", before, m.l)
        c.changeDayOff(c.dayOff); assertEquals(before, m.l)
    }

    @Test fun `whoever already heard the day's hello starts the routine without another`() {
        val heard = mutableSetOf<String>()
        val c = RoutineConductor(Memory(), Random(3), greet = { id, _ -> heard.add(id) })
        val day = LocalDate.of(2027, 1, 12)
        for (i in 1..2) c.save(Routine("p1", "Leo", listOf(RoutineStep("Eat")), starts = LocalTime.of(6, 40), exits = LocalTime.of(7, 20), onlyOn = day, id = "r$i"))
        c.save(Routine("p1", "Leo", listOf(RoutineStep("Eat")), starts = LocalTime.of(6, 40), exits = null, onlyOn = day, id = "r3"))
        val speeches = (1..3).map { c.begin("r$it", day.atTime(6, 45))!!.speech }
        assertTrue("$speeches", speeches[0].startsWith("Hi, Leo! You have") && speeches[1].startsWith("Leo, you have") && speeches[2].startsWith("Leo, I have one thing"))
    }
}

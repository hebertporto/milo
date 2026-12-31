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
import kotlin.random.Random

class ConversationTest {
    // Monday, December 28, 2026, 10 am.
    private var now = LocalDateTime.of(2026, 12, 28, 10, 0)
    private val today: LocalDate get() = now.toLocalDate()
    private val memory = object : Store {
        var lines = emptyList<String>()
        override fun read() = lines
        override fun persist(lines: List<String>) { this.lines = lines }
    }
    private val list = TaskList(memory)
    private val milo = Conversation(list, { now }, Random(1))
    private fun say(vararg s: String) = milo.answer(s.toList())
    private fun understand(s: String) = English.understand(s, now)
    private fun create(s: String) = understand(s) as Request.Create

    @Test fun `understands tasks with day and time`() {
        fun check(spoken: String, text: String, date: LocalDate?, clockTime: String?, toward: String? = null, rep: Recurrence? = null) {
            val p = create(spoken)
            assertEquals(spoken, listOf(text, date, clockTime?.let(LocalTime::parse), toward, rep), listOf(p.text, p.moment.date, p.moment.clockTime, p.toward, p.moment.recurrence))
        }
        check("remind me to feed the dog at 6", "feed the dog", today, "18:00")
        check("Hey Milo, can you remind me to call grandma tomorrow at 3:30 p.m.?", "call grandma", today.plusDays(1), "15:30")
        check("remind me tomorrow morning to pack my lunch", "pack my lunch", today.plusDays(1), "09:00")
        check("remind me in 10 minutes to check the oven", "check the oven", today, "10:10")
        check("remind me to check the oven in half an hour", "check the oven", today, "10:30")
        check("remind me to buy milk", "buy milk", null, null)
        check("remind mom to buy milk on Friday", "buy milk", LocalDate.of(2027, 1, 1), null, toward = "mom")
        check("add bread to my list", "bread", null, null)
        check("add clean my room to the list tomorrow", "clean my room", today.plusDays(1), null)
        check("don't forget to water the plants every day at 8 a.m.", "water the plants", today.plusDays(1), "08:00", rep = Recurrence.Daily)
        check("remind me to take out the trash every Tuesday night", "take out the trash", today.plusDays(1), "19:00", rep = Recurrence.Weekly(DayOfWeek.TUESDAY))
        check("remind me to pay the rent on the 5th of every month", "pay the rent", LocalDate.of(2027, 1, 5), null, rep = Recurrence.Monthly(5))
        check("remind me about the dentist on January 10th at 2", "the dentist", LocalDate.of(2027, 1, 10), "14:00")
        check("remind me to do my Portuguese homework tonight", "do my Portuguese homework", today, "19:00")
        check("remind me to call dad at 9", "call dad", today, "21:00")
        check("remind me to read in 2 days", "read", today.plusDays(2), null)
        check("remind me to call dad at half past 7", "call dad", today, "19:30")
        check("remind me to buy two apples", "buy two apples", null, null)
    }

    @Test fun `understands timers and alarms`() {
        for ((d, h) in listOf(
            "set a timer for 10 minutes" to "10:10", "set a 5 minute timer" to "10:05", "timer for one hour and 30 minutes" to "11:30",
            "start a timer for 30 seconds" to "10:00:30", "set a timer for half an hour" to "10:30", "timer 3 minutes" to "10:03",
        )) assertEquals(d, Kind.TIMER to LocalTime.parse(h), create(d).let { it.kind to it.moment.clockTime })
        assertEquals(When(today.plusDays(1), LocalTime.of(7, 0)), create("wake me up at 7 a.m.").moment)
        assertEquals(When(today.plusDays(1), LocalTime.of(6, 30)), create("set an alarm for 6:30 tomorrow morning").moment)
    }

    @Test fun `understands the rest`() {
        val cases = mapOf(
            "what time is it" to Request.WhatTime, "What's the date today?" to Request.WhatDay, "hi Milo" to Request.Hello, "Milo" to Request.Hello, "good morning Milo" to Request.Hello,
            "what do I have to do today" to Request.ShowList(Period.TODAY), "what are my chores" to Request.ShowList(Period.EVERYTHING), "what's on my list for tomorrow" to Request.ShowList(Period.TOMORROW),
            "is anything overdue" to Request.ShowList(Period.OVERDUE), "what do I need to do this week" to Request.ShowList(Period.WEEK), "what's on the list" to Request.ShowList(Period.EVERYTHING),
            "what did we do this week" to Request.DoneTasks(Period.WEEK), "what's done" to Request.DoneTasks(Period.TODAY),
            "I'm done" to Request.Complete(null), "done" to Request.Complete(null), "I did it" to Request.Complete(null), "I fed the dog" to Request.Complete("fed the dog"),
            "I already paid the electric bill" to Request.Complete("paid the electric bill"), "I'm done with my homework" to Request.Complete("my homework"),
            "I finished my homework" to Request.Complete("finished my homework"), "mark homework as done" to Request.Complete("homework"), "the laundry is done" to Request.Complete("laundry"),
            "cancel the timer" to Request.Cancel("timer"), "remove bread from my list" to Request.Cancel("bread"), "cancel that" to Request.Cancel(null),
            "undo" to Request.Undo, "thank you" to Request.Thanks, "bye Milo" to Request.Goodbye, "stop" to Request.Goodbye, "never mind" to Request.Not,
            "tell me a joke" to Request.Joke, "how are you" to Request.AllGood, "what's your name" to Request.WhoIs, "what can you do" to Request.Help, "I love you" to Request.Affection,
            "do you speak Portuguese" to Request.OtherLanguage, "why is the sky blue" to Request.Question, "how big is the moon" to Request.Question,
            "tomorrow at 5" to Request.Date(When(today.plusDays(1), LocalTime.of(17, 0))),
        )
        for ((spoken, expected) in cases) assertEquals(spoken, expected, understand(spoken))
    }

    @Test fun `another language leaves Milo confused`() {
        // Portuguese heard by an English recognizer, and Portuguese written as is.
        for (d in listOf("key or are some", "me lembra de comprar pão", "more lingua is so", "book yeah too do bang", "que horas são", "oi tudo bem", "kill a sour", "a Milo faz o dever", ""))
            assertEquals(d, Request.NotUnderstood, understand(d))
        val r1 = say("key or are some"); val r2 = say("more lingua is so")
        assertEquals(listOf(Tone.CONFUSED, Tone.CONFUSED), listOf(r1.tone, r2.tone))
        assertTrue(r1.speech, "understand" in r1.speech)
        assertTrue(r1.resume && !r2.resume)
    }

    @Test fun `uses the heard version that makes sense`() {
        val r = say("what I'm is it", "what time is it")
        assertEquals("It's 10:00 AM.", r.speech)
        assertEquals("what time is it", r.ear)
    }

    @Test fun `creates, asks for the day, lists and completes`() {
        assertEquals("Got it: feed your dog. When?", say("remind me to feed my dog").speech)
        assertEquals("Got it, today at 6:00 PM.", say("today at 6").speech)
        assertEquals("For today: feed your dog at 6:00 PM.", say("what do I have to do today").speech)
        assertEquals(Tone.HAPPY, say("I fed the dog").tone)
        assertTrue(list.openTasks.isEmpty())
        assertTrue("feed your dog" in say("what did I do today").speech)
        say("undo")
        assertEquals(1, list.openTasks.size)
    }

    @Test fun `asks which one when there are two`() {
        say("remind me to wash the car tomorrow"); say("remind me to wash the dishes tomorrow")
        val r = say("I washed")
        assertTrue(r.speech, r.speech.startsWith("I couldn't") || r.tone == Tone.CONFUSED || r.speech.startsWith("Which"))
        assertEquals("Which one: wash the car, or wash the dishes?", say("I'm done with the wash").speech)
        say("the dishes")
        assertEquals(listOf("wash the car"), list.openTasks.map { it.text })
    }

    @Test fun `overdue first, and another sentence in place of the day`() {
        say("remind me to pay the bill tomorrow")
        now = now.plusDays(2)
        assertEquals("Got it: buy milk. When?", say("remind me to buy milk").speech)
        val r = say("what's on my list")
        assertEquals("Overdue: pay the bill. On the list: buy milk.", r.speech)
        assertEquals(listOf("Pay the bill · overdue", "Buy milk"), r.items)
        assertEquals(Tone.WORRIED, r.tone)
    }

    @Test fun `reminds on time only once`() {
        say("set a timer for 10 minutes"); say("remind mom to call the school at 11 a.m.")
        assertNull(milo.notify())
        now = now.plusMinutes(10)
        assertEquals("Beep beep! Your 10 minute timer is done.", milo.notify()!!.speech)
        assertNull(milo.notify())
        now = now.plusMinutes(50)
        assertEquals("Mom, it's time: call the school.", milo.notify()!!.speech)
        say("done")
        assertTrue(list.openTasks.isEmpty())
    }

    @Test fun `an old reminder does not ring, but the task becomes overdue`() {
        say("remind me to call dad at 11 a.m.")
        now = now.plusHours(5)
        assertNull(milo.notify())
        assertTrue(list.openTasks.single().overdue(now))
    }

    @Test fun `a recurring task comes back the next day, done or not`() {
        say("remind me to feed the cat every day at 6 p.m.")
        now = LocalDateTime.of(2026, 12, 28, 18, 0)
        assertNotNull(milo.notify())
        now = now.plusDays(1)
        assertNotNull(milo.notify())
        say("I fed the cat")
        assertEquals(LocalDate.of(2026, 12, 30), list.openTasks.single().moment.date)
        assertEquals(1, list.completedSince(today.atStartOfDay()).size)
    }

    @Test fun `the list survives closing the app`() {
        val folder = kotlin.io.path.createTempDirectory().toFile()
        val file = java.io.File(folder, "a/tasks.txt")
        val l = TaskList(FileStore(file))
        l.create("buy bread\tand\nmilk", "Mia", When(today, LocalTime.NOON, Recurrence.Monthly(31)), Kind.TASK, now)
        l.complete(l.create("x", null, When(), Kind.TASK, now).id, now)
        file.appendText("9\tline from a future version\n")
        val loaded = TaskList(FileStore(file))
        assertEquals(l.openTasks, loaded.openTasks)
        assertEquals(1, loaded.completedSince(today.atStartOfDay()).size)
        loaded.create("y", null, When(), Kind.TASK, now)
        assertTrue("future version" in file.readText())
        assertFalse(java.io.File(file.path + ".new").exists())
        folder.deleteRecursively()
    }

    @Test fun `shopping list by voice`() {
        assertEquals("The shopping list is empty.", say("what's on the shopping list").speech)
        assertEquals("I added milk to the shopping list.", say("Hey Milo, we need to buy milk").speech)
        assertEquals("I added eggs, bread and peanut butter to the shopping list.", say("add eggs, bread and peanut butter to the shopping list").speech)
        assertEquals("Milk: already on the shopping list.", say("we need milk").speech)
        assertEquals("You need milk, eggs, bread and peanut butter.", say("what do we need to buy").speech)
        assertEquals("Got it, milk and eggs are off the shopping list.", say("I bought milk and eggs").speech)
        assertEquals("Got it, bread is off the shopping list.", say("take bread off the shopping list").speech)
        assertEquals("You need peanut butter.", say("what's on the grocery list").speech)
        say("we got everything")
        assertEquals("The shopping list is empty.", say("read the shopping list").speech)
        assertTrue(list.openTasks.isEmpty())
        // Shopping does not mix with tasks, and with a set day it is still a task.
        say("add rice to the shopping list")
        assertFalse("rice" in say("what's on my list").speech)
        assertEquals("buy milk" to today.plusDays(1), create("remind me to buy milk tomorrow").let { it.text to it.moment.date })
        assertEquals(Request.NotUnderstood, understand("we need to go"))
    }

    @Test fun `reads the list saved by the previous version`() {
        val old = "1\ta\tfeed+the+dog\t\t2026-12-28T09%3A00\t2026-12-28\t18%3A00\t\tTASK\t\t\tfalse"
        memory.lines = listOf(old)
        val l = TaskList(memory)
        assertEquals("feed the dog", l.openTasks.single().text)
        l.complete("a", now)
        assertNotNull(TaskList(memory).completedSince(now.minusDays(1)).single().changedAt)
    }

    private val mia = Seen("a", "Mia", adult = true)
    private val leo = Seen("l", "Leo", adult = false)
    private fun remember(who: Seen, vararg others: Seen, stranger: Boolean = false) = milo.remember(who, others.toList(), stranger, setOf("Mia", "Leo"))?.speech

    @Test fun `reminds the right person when they show up, and yes closes it`() {
        say("remind Leo to feed the dog today")
        assertNull("just asked", remember(leo))
        now = now.plusMinutes(10)
        assertNull("not Mia's", remember(mia))
        assertNull(remember(leo, stranger = true))
        assertNull("another child would hear", remember(leo, Seen("b", "Zoe", adult = false)))
        assertEquals("Hi, Leo! Don't forget: feed the dog. Is it done?", remember(leo, mia))
        assertTrue("later" in say("not yet").speech)
        assertNull("just heard it", remember(leo))
        now = now.plusHours(3)
        assertEquals("Leo, don't forget: feed the dog. Is it done?", milo.remember(leo, emptyList(), false, setOf("Mia", "Leo"), withHello = false)?.speech)
        val r = say("yes I did")
        assertTrue(r.speech, "feed the dog" in r.speech && !r.resume)
        assertEquals(0, list.openTasks.size)
    }

    @Test fun `home tasks go to an adult, an hour before, at most three times a day`() {
        say("remind me to take out the trash at 7 pm")
        assertNull(remember(mia))
        now = now.withHour(18).withMinute(15)
        assertNull(remember(leo))
        assertEquals("Hi, Mia! Don't forget: take out the trash at 7:00 PM.", remember(mia))
        now = now.withHour(8).withMinute(0).plusDays(1)
        assertEquals(3, (0..5).count { i -> now = now.withHour(7 + i * 3 % 17); remember(mia) != null })
        now = now.plusDays(5)
        assertNull("too old to insist", remember(mia))
    }

    @Test fun `whoever heard the reminder on time does not hear it again right after, and whoever arrives later does`() {
        say("remind mom to call grandma at 11 am")
        now = now.withHour(11)
        assertNotNull(milo.notify())
        assertNull(remember(mia))
        now = now.plusMinutes(12)
        assertEquals("Hi, Mia! Don't forget: Mom: call grandma. Is it done?", remember(mia))
        assertTrue("grandma" in say("done").speech)
    }

    @Test fun `a task without a day is never brought up on its own`() { say("remind me to buy a lamp"); assertNull(remember(mia)) }

    @Test fun `with the home computer the model interprets, and known sentences are the fallback`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        for (s in listOf("remind me to feed the dog at 6", "what do I have to do today", "what time is it", "hello", "tell me a joke", "do fish sleep", "key or are some"))
            assertEquals(s, c.answer(listOf(s)).lookup)
        for (s in listOf("goodbye", "thank you", "no")) assertNull(s, c.answer(listOf(s)).lookup)
        assertTrue(c.before.isEmpty()); assertEquals("thinking alone does not change the list", 0, list.openTasks.size)
        // Without an answer, the known sentences apply.
        assertTrue("feed the dog" in c.tell(c.answer(listOf("remind me to feed the dog at 6")), null).speech)
        assertEquals(1, list.openTasks.size)
        c.tell(c.answer(listOf("do fish sleep")), null).run { assertTrue("turned on" in speech); assertFalse(learned) }
        assertEquals(Tone.CONFUSED, c.tell(c.answer(listOf("key or are some")), null).tone)
        // A sensitive subject that is only a note on the list stays with the phone; a question goes to the grown-up.
        assertTrue("done" in c.tell(c.answer(listOf("I fed the dog")), Reply("Ask a grown-up.", false, Reply.SENSITIVE)).speech.lowercase().replace("off the list", "done"))
        assertEquals("Ask a grown-up.", c.tell(c.answer(listOf("how many can I take")), Reply("Ask a grown-up.", false, Reply.SENSITIVE)).speech)
        assertEquals(Tone.CONFUSED, c.tell(c.answer(listOf("something strange")), Reply("Sorry.", false, Reply.NOT_UNDERSTOOD)).tone)
    }

    @Test fun `with no computer connected he says what is missing and where to connect`() {
        for (r in listOf(milo.answer(listOf("do fish sleep")), listOf(1, 2).map { milo.answer(listOf("key or are some")) }.last()))
            assertTrue(r.speech, "home computer" in r.speech && "Settings" in r.speech)
    }

    @Test fun `the tools change the list with the usual dates, and only tell what is in it`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        fun use(name: String, vararg a: Pair<String, Any?>) = c.phoneTools.use(name, mapOf(*a))
        fun task(t: String) = list.openTasks.single { it.text == t }
        val today = now.toLocalDate()
        use("add_reminder", "what" to "feed the cat", "when" to "tomorrow morning at eight").run { assertTrue(text, ready && "tomorrow at 8:00 AM" in text) }
        use("add_reminder", "what" to "do the laundry", "when" to "in 20 minutes")
        assertEquals(now.plusMinutes(20).toLocalTime().withNano(0), task("do the laundry").moment.clockTime)
        use("add_reminder", "what" to "put the recycling out", "when" to "every Tuesday at 7 pm")
        assertTrue(task("put the recycling out").moment.recurrence is Recurrence.Weekly)
        use("add_reminder", "what" to "soccer practice", "when" to "Friday at 6:30 pm", "who" to "mom")
        assertEquals("mom", task("soccer practice").toward)
        assertEquals("To do: feed the cat, tomorrow at 8:00 AM. Not for that time, but also on the list: do the laundry, today at 10:20 AM; Mom: soccer practice, on Friday at 6:30 PM.", use("get_list", "list" to "reminders", "period" to "tomorrow").text.replace("put the recycling out, every Tuesday at 7:00 PM; ", "").replace("; put the recycling out, every Tuesday at 7:00 PM", ""))
        // Without a date he asks, and the answer belongs to the phone.
        c.answer(listOf("remind me to call Mia")); assertTrue("When?" in use("add_reminder", "what" to "call Mia", "when" to "").text)
        assertNull(c.answer(listOf("tomorrow at 5 pm")).lookup); assertEquals(today.plusDays(1), task("call Mia").moment.date)
        use("add_shopping", "items" to listOf("rice", "eggs"))
        assertEquals("Shopping list: rice; eggs.", use("get_list", "list" to "shopping").text)
        assertTrue("rice" in use("mark_done", "what" to "picked up the rice").text)
        assertTrue("eggs" in use("remove", "what" to "eggs").text)
        assertEquals("The shopping list is empty.", use("get_list", "list" to "shopping").text)
        use("mark_done", "what" to "feed the cat")
        assertEquals("Done today: feed the cat.", use("get_list", "list" to "done").text)
        use("mark_done", "what" to "brush my teeth").run { assertTrue(text, !ready && "not on any list" in text) }
        use("set_timer", "minutes" to 0.5).run { assertTrue(text, "30 seconds" in text) }
        for ((n, a) in listOf("set_timer" to mapOf("minutes" to -1), "add_reminder" to emptyMap<String, Any?>(), "nothing" to emptyMap(), "add_shopping" to mapOf("items" to "x"))) assertFalse(c.phoneTools.use(n, a).knows)
        for (n in listOf("phone_status", "get_list", "add_reminder", "add_shopping", "mark_done", "remove", "set_timer")) assertTrue(n, "\"name\": \"$n\"" in c.phoneTools.tools)
    }

    @Test fun `the timer the model asks for exists, shows, rings and can be stopped`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        assertTrue(c.phoneTools.use("set_timer", mapOf("minutes" to "5 minutes")).knows)
        assertEquals(listOf(now.plusMinutes(5).withNano(0)), c.timers()); assertTrue(c.summary(), "TIMER: 5 minute timer" in c.summary())
        assertEquals("Timers running: the 5 minute timer rings in 5 minutes.", c.phoneTools.use("get_list", mapOf("list" to "timers")).text)
        assertEquals("Okay, I stopped the 5 minute timer.", c.phoneTools.use("remove", mapOf("what" to "timer")).text)
        assertEquals("No timer is running.", c.phoneTools.use("get_list", mapOf("list" to "timers")).text)
        c.phoneTools.use("set_timer", mapOf("minutes" to 5)); now = now.plusMinutes(5).plusSeconds(1)
        assertTrue(c.notify()!!.insist); assertEquals(emptyList<LocalDateTime>(), c.timers())
    }

    @Test fun `what the model makes up does not become a task, and timers stop together or one at a time`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        fun use(name: String, vararg a: Pair<String, Any?>) = c.phoneTools.use(name, mapOf(*a))
        for (s in listOf("create a task", "a new reminder", "do something", "task for me")) use("add_reminder", "what" to s, "when" to "today").run { assertFalse(s, knows || ready) }
        assertEquals(emptyList<Task>(), list.openTasks)
        assertTrue("When?" in use("add_reminder", "what" to "wash the car", "when" to "today at 10:00 AM").text)
        use("add_reminder", "what" to "call Mia", "when" to "tomorrow at 9 am")
        assertTrue("on the list: wash the car, no date" in use("get_list", "list" to "reminders", "period" to "tomorrow").text)
        c.answer(listOf("stop the timer")); use("set_timer", "minutes" to 5); now = now.plusSeconds(5); use("set_timer", "minutes" to 10)
        assertEquals("Which one: the 5 minute timer, or the 10 minute timer?", use("remove", "what" to "the timer").text); assertEquals(2, c.timers().size)
        assertEquals("Okay, I stopped the 10 minute timer. 1 still running.", c.answer(listOf("the 10 minute one")).speech)
        use("set_timer", "minutes" to 3); assertEquals("Okay, I stopped all 2 timers.", use("remove", "what" to "timers").text)
        use("remove", "what" to "timer").run { assertFalse(knows); assertEquals("No timer is running.", text) }
        val p = c.answer(listOf("remember that my favorite color is blue"))
        assertEquals("Blue is nice!", c.tell(p, Reply("Blue is nice!", true)).speech); assertEquals(2, list.openTasks.size)
    }

    @Test fun `each timer has a name, and only the requested one stops`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        fun send(sentence: String, name: String, vararg a: Pair<String, Any?>): String { c.answer(listOf(sentence)); return c.phoneTools.use(name, mapOf(*a)).text }
        assertEquals("Okay, pasta timer, 10 minutes, starting now!", send("set a timer for 10 minutes for the pasta", "set_timer", "minutes" to 10))
        assertEquals("Okay, rice timer, 20 minutes, starting now!", send("rice needs 20 minutes", "set_timer", "minutes" to 20, "name" to "rice"))
        assertEquals("Okay, 5 minutes, starting now!", send("5 minutes please", "set_timer", "minutes" to 5, "name" to "5 minutes"))
        assertTrue("The pasta timer rings in 10 minutes." in send("how long", "get_list", "list" to "timers"))
        assertEquals("I don't have a pizza timer. Running now: the 5 minute timer, the pasta timer and the rice timer.", send("cancel the pizza timer", "remove", "what" to "pizza timer"))
        assertEquals("Okay, I stopped the pasta timer. 2 still running.", send("cancel the pasta timer", "remove", "what" to "timer"))
        assertEquals("Okay, I stopped the 5 minute timer. 1 still running.", send("stop the five minute timer", "remove", "what" to "five minute timer"))
        now = now.plusMinutes(20).plusSeconds(1); assertEquals("Beep beep! Your rice timer is done.", c.notify()!!.speech)
        for ((f, n) in listOf("set a pasta timer for 10 minutes" to "pasta timer", "start a 5 minute timer for the eggs please" to "eggs timer", "set a timer" to null, "set a 5 minute timer" to null, "set a timer for two minutes" to null, "timer 10 minutes for eggs and 5 minutes for tea" to null))
            assertEquals(f, n, English.timerName(f))
    }

    @Test fun `tells what is left without needing a day, and removes what was already done`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        list.create("water the test plant", null, When(), Kind.TASK, now).let { list.complete(it.id, now) }
        list.create("wash the car", null, When(), Kind.TASK, now)
        c.answer(listOf("what is still left to do"))
        assertEquals("You have one thing to do: wash the car, no date.", c.phoneTools.use("get_list", mapOf("list" to "reminders", "period" to "today")).text)
        c.answer(listOf("remove water the test plant"))
        assertEquals("Okay, I took water the test plant off the done list.", c.phoneTools.use("remove", mapOf("what" to "water the test plant")).text)
        assertFalse("test plant" in c.summary()); assertEquals(1, list.openTasks.size)
        assertFalse(c.phoneTools.use("remove", mapOf("what" to "water the test plant")).knows)
        assertFalse(c.phoneTools.testing); c.answer(listOf("hi"), test = true); assertTrue(c.phoneTools.testing); c.answer(listOf("hi")); assertFalse(c.phoneTools.testing)
    }

    @Test fun `similar names, each request changes only the right item`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        fun send(sentence: String, name: String, what: String) = c.answer(listOf(sentence)).let { c.phoneTools.use(name, mapOf("what" to what)).text }
        fun openTasks() = list.openTasks.map { it.text }.toSet()
        for (t in listOf("check the test box", "water the test plant", "milk the cow", "test box")) list.create(t, null, When(), Kind.TASK, now)
        c.answer(listOf("5 minutes for the test")); c.phoneTools.use("set_timer", mapOf("minutes" to 5, "name" to "test"))
        list.buy(listOf("test sponges", "test soap", "milk", "oat milk", "dish soap", "shopping bags", "bread"), now)
        assertEquals("Okay, I took test sponges off the shopping list.", send("remove the test sponges from the shopping list", "remove", "test sponges from the shopping list"))
        assertEquals("Okay, I took milk off the shopping list.", send("remove milk", "remove", "milk")); assertTrue("milk the cow" in openTasks() && "oat milk" in openTasks())
        assertEquals("Which one: test soap, or dish soap?", send("take the soap off the shopping list", "remove", "soap"))
        assertEquals("Okay, I took dish soap off the list.", c.answer(listOf("the dish soap")).speech)
        assertEquals("Okay, I took test soap and bread off the shopping list.", send("remove the test soap and the bread", "remove", "test soap and bread"))
        assertEquals("I couldn't find pizza on the shopping list.", send("remove pizza from the shopping list", "remove", "pizza"))
        assertEquals("Okay, I took test box off the list.", send("remove the test box", "remove", "test box"))
        assertEquals("Okay, I took check the test box off the list.", send("remove check the test box", "remove", "check the test box"))
        assertEquals("Got it, oat milk is off the shopping list.", send("I bought the oat milk", "mark_done", "oat milk"))
        assertEquals(setOf("water the test plant", "milk the cow", "test timer", "shopping bags"), openTasks())
    }

    @Test fun `whoever asks for the whole list hears the list, not the model's version`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        fun read(sentence: String, which: String = "reminders", period: String = "today") = c.answer(listOf(sentence)).let { c.phoneTools.use("get_list", mapOf("list" to which, "period" to period)) }
        assertEquals("Your list is empty. There's nothing left to do.", read("what is still left to do").text)
        list.create("check the test box", null, When(now.toLocalDate().plusDays(1), java.time.LocalTime.of(17, 0)), Kind.TASK, now)
        read("what is still left to do").run { assertTrue(ready); assertEquals("You have one thing to do: check the test box, tomorrow at 5:00 PM.", text) }
        assertEquals("There's nothing for today. Still on the list: check the test box, tomorrow at 5:00 PM.", read("What do I have to do today?").text)
        assertEquals("You have one thing to do for tomorrow: check the test box, tomorrow at 5:00 PM.", read("and what about tomorrow", period = "tomorrow").text)
        assertEquals("Nothing is overdue.", read("is anything overdue", period = "overdue").text)
        list.buy(listOf("milk", "eggs"), now); assertEquals("You need milk and eggs.", read("what's on the shopping list", "shopping").text)
        assertFalse(read("do we have any milk on the shopping list", "shopping").ready); assertFalse(read("did I check the box").ready)
    }

    @Test fun `if the phone cannot save, he does not say he did it`() {
        var full = false
        val g = object : Store { override fun read() = emptyList<String>(); override fun persist(lines: List<String>) { if (full) throw java.io.IOException("no space") } }
        val l = TaskList(g); val c = Conversation(l, { now }, Random(1), hasAssistant = { false })
        full = true
        c.phoneTools.use("set_timer", mapOf("minutes" to 5)).run { assertFalse(knows); assertTrue("couldn't save" in text) }
        assertTrue("couldn't save" in c.answer(listOf("remind me to feed the dog at 6 pm")).speech)
        assertEquals(emptyList<Task>(), l.openTasks)
        full = false
        assertTrue(c.phoneTools.use("set_timer", mapOf("minutes" to 5)).knows); assertEquals(1, l.openTasks.size)
    }

    @Test fun `the model neither loses a reminder nor makes up its time`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        val chat = Reply("Sounds fun!", true)
        assertTrue("feed the dog" in c.tell(c.answer(listOf("remind me to feed the dog at 6 pm")), chat).speech)
        val r = c.answer(listOf("I fed the dog")); c.phoneTools.use("get_list", mapOf("list" to "reminders"))
        c.tell(r, chat); assertEquals(0, list.openTasks.size)
        for (s in listOf("I fed the cat", "tell me a joke", "what do I have to do today")) assertEquals(s, "Sounds fun!", c.tell(c.answer(listOf(s)), chat).speech)
        c.answer(listOf("remind me to fix the bike"))
        assertTrue("When?" in c.phoneTools.use("add_reminder", mapOf("what" to "fix the bike", "when" to "today at 9:44 PM")).text)
        assertNull(list.openTasks.single().moment.date)
    }

    @Test fun `if the network drops after the tool, he tells what he did and does not repeat it`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        val r = c.answer(listOf("we need milk"))
        val f = c.phoneTools.use("add_shopping", mapOf("items" to listOf("milk")))
        assertEquals(f.text, c.tell(r, null).speech); assertEquals(1, list.openTasks.size)
    }

    @Test fun `in front of a stranger the lists neither show nor change`() {
        var stranger = false; var pairing = false
        val c = Conversation(list, { now }, Random(1), hasAssistant = { pairing }, withStranger = { stranger })
        c.answer(listOf("we need milk"))
        stranger = true
        for (s in listOf("what's on the shopping list", "we need eggs", "I bought the milk", "what do I have to do today", "remind me to feed the dog at 6", "undo"))
            assertTrue(s, "family" in c.answer(listOf(s)).speech)
        assertTrue("starting" in c.answer(listOf("set a timer for 5 minutes")).speech)
        pairing = true
        for ((n, a) in listOf("get_list" to mapOf("list" to "shopping"), "add_shopping" to mapOf("items" to listOf("eggs")), "mark_done" to mapOf("what" to "milk"), "remove" to mapOf("what" to "milk"), "add_reminder" to mapOf("what" to "x", "when" to "today")))
            assertFalse(n, c.phoneTools.use(n, a).run { knows || !ready || "milk" in text })
        assertEquals(listOf("milk"), list.openTasks.filter { it.kind == Kind.PURCHASE }.map { it.text })
    }

    @Test fun `with the model, only a complete goodbye stays on the phone`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        fun goes(s: String) = c.answer(listOf(s)).lookup != null
        for (s in listOf("thanks", "Thank you, Milo!", "okay thanks", "no thank you", "bye", "good night Milo", "stop", "nothing", "never mind", "that's all, thanks", "no", "undo that")) assertFalse(s, goes(s))
        for (s in listOf("thanks what's the weather", "nothing much what about you", "stop the pasta timer", "no I said milk", "good night is a funny thing to say", "that's all my toys", "see you at the park tomorrow is that right", "no more milk", "cancel the dentist", "that's wrong whales are mammals", "not now remind me later")) assertTrue(s, goes(s))
    }

    @Test fun `with the model, the open question only takes a short answer`() {
        val c = Conversation(list, { now }, Random(1), hasAssistant = { true })
        fun day() { c.phoneTools.use("add_reminder", mapOf("what" to "wash the car", "when" to "")) }
        day(); assertTrue(c.answer(listOf("no what's the weather")).lookup != null)
        day(); assertEquals("Okay, no date. It's on the list.", c.answer(listOf("no thanks")).speech)
        day(); assertTrue("tomorrow" in c.answer(listOf("tomorrow")).speech)
        // "Remember" and "we need" also come up in conversation: unless a reminder or purchase is asked for explicitly, the model decides.
        for (s in listOf("remember when we went to the beach", "we need a bigger house")) c.answer(listOf(s)).let { assertEquals(s, "Fun!", c.tell(it, Reply("Fun!", true)).speech) }
        c.answer(listOf("we need to buy eggs")).let { assertTrue("eggs" in c.tell(it, Reply("Fun!", true)).speech) }
    }
}

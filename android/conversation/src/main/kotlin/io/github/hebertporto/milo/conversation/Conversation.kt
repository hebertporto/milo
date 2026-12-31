package io.github.hebertporto.milo.conversation

import java.time.Duration
import java.time.LocalDateTime
import kotlin.random.Random

enum class Tone { NORMAL, HAPPY, CONFUSED, WORRIED }

/** What the robot says, with which face, and whether it keeps listening afterwards. */
data class Answer(
    val speech: String,
    val tone: Tone = Tone.NORMAL,
    val resume: Boolean = true,
    /** Items to show on screen, when the answer is a list. */
    val items: List<String> = emptyList(),
    /** Which of the heard versions made sense. */
    val ear: String? = null,
    /** He started the question: if nobody answers, or only noise comes, ends quietly instead of saying he did not understand. */
    val attentive: Boolean = false,
    /** A sentence for the home computer to interpret. The line is the one that fills the wait. With [Tone.CONFUSED], not even the phone knows whether it was with him. */
    val lookup: String? = null,
    /** False when he understood the question but could not answer it. */
    val learned: Boolean = true,
    /** An alarm: repeats until someone taps him or he gives up. */
    val insist: Boolean = false,
    /** Only the phone knows what was said: the routine's next step may be one that never leaves it. */
    val personal: Boolean = false,
)

/**
 * The head of the conversation: receives what was heard and decides the answer. Knows neither microphone nor screen.
 * Milo only speaks English. An English recognizer turns another language into loose words, which form no request:
 * they fall into [Request.NotUnderstood], and he looks confused.
 */
class Conversation(
    private val list: TaskList,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    private val luck: Random = Random.Default,
    private val routines: RoutineConductor? = null,
    /** The home computer is paired. */
    private val hasAssistant: () -> Boolean = { false },
    /** How the phone is now. */
    private val system: () -> SystemState? = { null },
    /** There is someone unknown in view. */
    private val withStranger: () -> Boolean = { false },
    /** The family calendar, which comes from the Mac mini. */
    private val day: HomeDay? = null,
) {
    private sealed interface Wait {
        data class Day(val id: String) : Wait
        data class Text(val request: Request.Create) : Wait
        /** He mentioned these tasks and asked whether they were done. */
        data class Did(val ids: List<String>) : Wait
        data class Which(val ids: List<String>, val cancel: Boolean) : Wait
    }

    private var waiting: Wait? = null
    /** The last task mentioned, for "done" and "cancel it". */
    private var cited: String? = null
    private var joke = luck.nextInt(Phrases.jokes.size)
    private var notUnderstoodInARow = 0

    /** A new conversation does not inherit the previous one's question. */
    fun begin() { waiting = null; cited = null; notUnderstoodInARow = 0; exchanges.clear() }

    private val exchanges = ArrayDeque<Exchange>()
    /** What the known sentences understood from the sentence that went to the computer: a fallback if it does not answer. */
    private var fallback: Request = Request.NotUnderstood
    /** The sentence that went to the computer. */
    private var sentence = ""
    /** What the last tool did because of that sentence. */
    private var done: Answer? = null
    /** Some tool touched the list. */
    private var changed = false
    /** The last exchanges of this conversation. */
    val before: List<Exchange> get() = exchanges.toList()

    /** Turns what came from the home computer into his line. */
    fun tell(requested: Answer, a: Reply?): Answer {
        val spoken = requested.lookup ?: return requested
        val f = done
        done = null
        // The model did not answer: the routine's simple rules apply again.
        val ofRoutine = if (a == null && f == null) routines?.listen(sentence, fallback, now(), again = true) else null
        val known = fallback != Request.Question && fallback != Request.NotUnderstood
        val r = when {
            // The tool already changed the list and the network dropped afterwards: tells what was done, without doing it again.
            a == null && f != null -> f
            ofRoutine != null -> ofRoutine
            // The computer only learned that the step was marked. The phone is the one that says the next.
            f?.personal == true -> f
            a == null && fallback == Request.Question -> Answer("I can't reach the home computer right now, and I need it for that one. Is it turned on?", Tone.WORRIED, learned = false)
            a == null -> serve(fallback, now())
            a.reason == Reply.NOT_UNDERSTOOD -> notUnderstood()
            // "I took my medicine" is a known and safe request: the model gives no opinion, and the list records it.
            a.reason == Reply.SENSITIVE && known -> serve(fallback, now())
            // A reminder asked for explicitly must not get lost because the model only answered kindly or looked at something else.
            !changed && changesList(fallback) -> serve(fallback, now())
            else -> Answer(a.speech, f?.tone ?: if (a.knows) Tone.HAPPY else Tone.NORMAL, f?.resume ?: true, f?.items.orEmpty(), learned = a.knows, attentive = f?.attentive == true)
        }
        notUnderstoodInARow = if (r.tone == Tone.CONFUSED) notUnderstoodInARow + 1 else 0
        if (r.learned && r.tone != Tone.CONFUSED) { exchanges.addLast(Exchange(spoken, r.speech)); if (exchanges.size > 3) exchanges.removeFirst() }
        return r.copy(ear = requested.ear)
    }

    /** [heard]: the recognizer's versions, from most likely to least. */
    fun answer(heard: List<String>, /** A question from the cable: does not enter the family's memory. */ test: Boolean = false, /** Maybe nobody called: the model checks whether it is for him. */ maybe: Boolean = false): Answer {
        testing = test
        maybeMistake = maybe
        val moment = now()
        val awaiting = waiting
        waiting = null
        val parsed = heard.map { it to English.understand(it, moment) }
        val (spoken, request) = parsed.firstOrNull { it.second != Request.NotUnderstood && it.second != Request.Question }
            ?: parsed.firstOrNull { it.second != Request.NotUnderstood }
            ?: (heard.firstOrNull().orEmpty() to Request.NotUnderstood)
        val r = awaiting?.let { resume(it, heard, spoken, request, moment) } ?: day?.listen(spoken, request.withoutListed(), moment, withStranger()) ?: routines?.listen(spoken, request, moment, model = hasAssistant(), withTimer = openTimers.isNotEmpty()) ?: lookup(heard, request) ?: serve(request, moment)
        if (r.lookup != null) return r.copy(ear = r.lookup)
        notUnderstoodInARow = if (r.tone == Tone.CONFUSED) notUnderstoodInARow + 1 else 0
        return r.copy(ear = spoken)
    }

    /** What is on the phone's list under that name belongs to it, not to the calendar. */
    private fun Request.withoutListed() = if (this is Request.Complete && target != null && list.openTasks.any { Words.lineOf(target, it.written) }) Request.NotUnderstood else this

    /** Only a goodbye, a thank-you or a no. */
    fun onlyCloses(heard: List<String>) = English.onlyCloses(heard.firstOrNull().orEmpty())

    /** What he says on his own, or nothing. Call from time to time. */
    fun notify(): Answer? {
        val moment = now()
        val t = list.removeNotices(moment)
        if (t.isEmpty()) return null
        t.forEach { justHeard(it.id, moment) }
        val speeches = t.map {
            when (it.kind) {
                Kind.TIMER -> "Beep beep! Your ${it.text} is done."
                Kind.ALARM_CLOCK -> "Wake up! It's ${Phrases.clockTime(moment.toLocalTime())}."
                Kind.TASK, Kind.PURCHASE -> "${it.toward?.replaceFirstChar(Char::uppercase)?.plus(", it's") ?: "It's"} time: ${Phrases.forYou(it.text)}."
            }
        }
        val task = t.singleOrNull { it.kind == Kind.TASK }
        waiting = null
        cited = task?.id
        // Only opens the microphone if someone can answer "done".
        return Answer(speeches.joinToString(" "), Tone.HAPPY, insist = t.any { it.kind == Kind.TIMER || it.kind == Kind.ALARM_CLOCK }, resume = task != null, items = t.filter { it.kind == Kind.TASK }.map { Phrases.line(it.copy(moment = it.moment.copy(date = null, clockTime = null)), moment) })
    }

    /** When each task can be reminded again, and how many times it was today. */
    private class Reminder(var after: LocalDateTime) { var day: java.time.LocalDate? = null; var times = 0 }
    private val reminders = HashMap<String, Reminder>()

    /** Whoever asked or heard just now does not need the reminder next. Someone who comes in ten minutes later does. */
    private fun justHeard(id: String, now: LocalDateTime) { reminders[id] = Reminder(now.plusMinutes(10)) }

    /**
     * What to remind someone who just appeared, or nothing. The answer counts as said.
     * What belongs to one person comes out only in front of them, or of a child with the home's adults. What belongs to the home goes to an adult.
     * @param withHello is the first line of the day with this person.
     * @param names everyone enrolled: a task for "mom" is none of theirs and counts as the home's.
     */
    fun remember(who: Seen, others: List<Seen>, withStranger: Boolean, names: Set<String>, withHello: Boolean = true): Answer? {
        if (withStranger) return null
        val moment = now()
        val today = moment.toLocalDate()
        val family = names.map { it.simple() }
        val isPersonal = others.isEmpty() || (!who.adult && others.all { it.adult })
        val due = list.openTasks.filter { t ->
            val date = t.moment.date
            val toward = t.toward?.simple()
            val hers = if (toward != null && toward in family) toward == who.name.simple() && isPersonal else who.adult
            t.kind == Kind.TASK && hers && date != null && date <= today && date >= today.minusDays(REMEMBERS_DAYS) &&
                (date < today || t.moment.clockTime == null || t.moment.clockTime <= moment.toLocalTime() || Duration.between(moment.toLocalTime(), t.moment.clockTime) <= BEFORE) &&
                reminders[t.id]?.let { moment < it.after || (it.day == today && it.times >= PER_DAY) } != true
        }.take(2)
        if (due.isEmpty()) return null
        for (t in due) reminders.getOrPut(t.id) { Reminder(moment) }.run {
            times = if (day == today) times + 1 else 1
            day = today; after = moment.plus(BETWEEN)
        }
        cited = due.singleOrNull()?.id
        val passed = due.all { it.moment.clockTime == null || it.overdue(moment) }
        waiting = if (passed) Wait.Did(due.map { it.id }) else null
        fun speak(t: Task) = (t.toward?.takeIf { it.simple() != who.name.simple() }?.let { "${it.replaceFirstChar(Char::uppercase)}: " }.orEmpty()) + Phrases.forYou(t.text) +
            if (t.moment.clockTime != null && !t.overdue(moment)) " at ${Phrases.clockTime(t.moment.clockTime)}" else ""
        return Answer(
            (if (withHello) "Hi, ${who.name}! Don't" else "${who.name}, don't") + " forget: ${Phrases.list(due.map(::speak))}." + if (!passed) "" else if (due.size == 1) " Is it done?" else " Are they done?",
            Tone.HAPPY, resume = passed, items = due.map { Phrases.line(it, moment) }, attentive = true,
        )
    }

    /** With the model, only a short answer to his question stays here. */
    private fun short(s: String, words: Int = 4) = !hasAssistant() || English.short(s, words)
    private fun denies(s: String, p: Request) = if (hasAssistant()) English.onlyDenies(s) else p == Request.Not

    private fun resume(e: Wait, heard: List<String>, spoken: String, p: Request, now: LocalDateTime): Answer? = when (e) {
        is Wait.Day -> when (p) {
            is Request.Date -> {
                list.reschedule(e.id, p.moment)
                justHeard(e.id, now)
                Answer("Got it, ${Phrases.moment(p.moment, now.toLocalDate())}.", Tone.HAPPY)
            }
            else -> if (denies(spoken, p)) Answer("Okay, no date. It's on the list.") else null
        }
        is Wait.Did -> when {
            // "I fed the dog" says which one: follows the usual path.
            p is Request.Complete && p.target != null -> null
            p == Request.Complete(null) || short(spoken) && re("^(?:yes|yeah|yep|yup|sure|i did|of course|all done|finished|done)\\b").containsMatchIn(spoken.trim()) -> {
                val doneTasks = list.openTasks.filter { it.id in e.ids }
                if (doneTasks.size == 1) shutdown(doneTasks[0], cancel = false, now) else {
                    list.complete(doneTasks.map { it.id }, now)
                    Answer("Great job! All done.", Tone.HAPPY)
                }.copy(resume = false)
            }
            denies(spoken, p) || short(spoken) && re("^(?:no|nope|not yet|almost|later|in a (?:minute|second)|one (?:minute|second))\\b").containsMatchIn(spoken.trim()) -> Answer("Okay! I'll remind you later.", resume = false)
            else -> null
        }
        is Wait.Text -> if (p == Request.NotUnderstood || p == Request.Question && !hasAssistant()) create(e.request.copy(text = spoken), now) else null
        is Wait.Which -> {
            val options = list.openTasks.filter { it.id in e.ids }
            val inOrder = when {
                !short(spoken, 6) -> null
                re("\\bfirst\\b|\\bnumber one\\b").containsMatchIn(spoken) -> options.firstOrNull()
                re("\\bsecond\\b|\\bnumber two\\b").containsMatchIn(spoken) -> options.getOrNull(1)
                re("\\blast\\b").containsMatchIn(spoken) -> options.lastOrNull()
                else -> null
            }
            val matched = inOrder?.let(::listOf) ?: heard.firstNotNullOfOrNull { o -> locate(o, options).takeIf { it.size == 1 } }.orEmpty()
            when {
                matched.size == 1 -> shutdown(matched[0], e.cancel, now)
                re("\\b(?:both|all|all of them|everything)\\b").containsMatchIn(spoken) -> {
                    options.forEach { shutdown(it, e.cancel, now) }
                    Answer(if (e.cancel) "Okay, I took them off the list." else "Great job! All done.", Tone.HAPPY)
                }
                denies(spoken, p) -> Answer("Okay, I left the list as it was.")
                else -> null
            }
        }
    }

    private fun changesList(p: Request) = when (p) {
        // "Remember that my favorite color is blue" tells something, it does not ask for a reminder.
        // "Remember when we went to the beach" does not either.
        is Request.Create -> p.text.isNotBlank() && !re("^(?:when|how|what|who|where|if|why|me|us|you)\\b").containsMatchIn(p.text) && !(p.moment.empty && TOLD_SOMETHING.containsMatchIn(p.text))
        // "We need a bigger house" looks like shopping. If the model found something else, only talk of buying counts.
        is Request.Buy -> re("\\b(?:list|buy|get|pick up|out of|low on)\\b").containsMatchIn(sentence)
        is Request.Complete -> p.target != null && list.openTasks.any { Words.lineOf(p.target, it.text) }
        is Request.Cancel -> p.target != null && list.openTasks.any { Words.lineOf(p.target, it.text) }
        else -> false
    }

    /** Almost everything goes to the model. A goodbye does not: ending must be immediate. */
    private fun lookup(heard: List<String>, p: Request): Answer? {
        val spoken = heard.firstOrNull().orEmpty()
        if (!hasAssistant() || English.onlyCloses(spoken) || p == Request.Undo && English.exactly(spoken, RoutineConductor.UNDO)) return null
        fallback = p
        sentence = heard.firstOrNull().orEmpty()
        other = heard.drop(1).take(4)
        done = null
        changed = false
        return Answer(one("Let me think.", "Hmm, let me see."), if (p == Request.NotUnderstood) Tone.CONFUSED else Tone.NORMAL, lookup = heard.firstOrNull().orEmpty())
    }

    private var testing = false
    private var maybeMistake = false
    private var other = emptyList<String>()

    /** This phone's tools, with its own rules. */
    val phoneTools: PhoneTools = object : PhoneTools {
        override val tools by lazy { Conversation::class.java.getResource("/milo/tools.json")!!.readText() }

        override val withStranger get() = this@Conversation.withStranger()
        override val testing get() = this@Conversation.testing
        override val maybeMistake get() = this@Conversation.maybeMistake
        override val otherVersions get() = other

        /** Only says it did after the list saved. If saving fails, the list goes back to what it was and he tells the truth. */
        override fun use(name: String, args: Map<String, Any?>): Done = try { execute(name, args) } catch (e: java.io.IOException) {
            Done("Something went wrong and I couldn't save that. Please ask me again.", ready = true, knows = false)
        }

        private fun execute(name: String, args: Map<String, Any?>): Done {
            val now = now()
            fun text(n: String) = (args[n] as? String).orEmpty().trim().take(LARGEST_TEXT)
            if (name == "phone_status") return system()?.let { Done(SystemSpeech.everything(it), ready = false) } ?: Done("I can't check that right now.", ready = true, knows = false)
            if (name != "set_timer" && withStranger()) return Done(ONLY_WITH_FAMILY, ready = true, knows = false)
            val what = text("what")
            val r = when (name) {
                "get_list" -> { 
                    val l = tellList(text("list"), text("period"), now)
                    done = Answer(l.speech, items = l.items)
                    // Whoever asks for the whole list hears the list, said by the phone: retelling it, the model has hidden what was left before.
                    val steps = if (text("list") in setOf("done", "reminders")) routines?.countSteps(now) else null
                    val general = (steps == null || text("list") != "done") && sentence.isNotBlank() && re("[a-z0-9]+").findAll(sentence.simple()).all { it.value in GENERAL }
                    val calendar = if (text("list") in setOf("shopping", "timers")) null else day?.count(now, if (text("period") == "tomorrow") now.toLocalDate().plusDays(1) else now.toLocalDate())
                    if (general) return Done(listOfNotNull(l.speech.takeUnless { calendar != null && list.openTasks.none { it.kind == Kind.TASK } }, day?.missingToday(now)).joinToString(" "), ready = true)
                    return Done(listOfNotNull(l.text, steps, calendar).joinToString(" "), ready = false)
                }
                // "Can you create a task?" does not say which yet: the model sometimes invents a task called "create a task".
                "add_reminder" -> if (what.isEmpty() || NO_TOPIC.matches(what)) return Done("Nothing was saved yet: they did not say what the task is. Ask them what it is and when.", ready = false, knows = false) else {
                    // The same rule as always understands dates, not the model: "in 20 minutes", "every Tuesday at 7 pm".
                    // If the person did not say when, he asks: the model sometimes makes up a time.
                    val moment = if ((fallback as? Request.Create)?.run { text.isNotBlank() && moment.empty } == true) When() else (English.understand("remind me to do it ${text("when")}", now) as? Request.Create)?.moment?.takeUnless { it.now(now) } ?: When()
                    create(Request.Create(what, text("who").ifEmpty { null }, moment), now)
                }
                "add_shopping" -> (args["items"] as? List<*>).orEmpty().mapNotNull { (it as? String)?.trim()?.take(LARGEST_TEXT)?.ifEmpty { null } }.take(20).ifEmpty { null }?.let { buy(it, now) }
                "mark_done" -> if (what.isEmpty()) null else day?.takeIf { list.openTasks.none { Words.lineOf(what, it.text) } }?.whoDid("$what $sentence", now)?.let {
                    done = it; changed = true
                    return Done(it.speech, ready = true)
                } ?: routines?.takeIf { list.openTasks.none { Words.lineOf(what, it.text) } }?.whoDid("$what $sentence", now)?.let {
                    done = it.copy(personal = true); changed = true
                    return Done("Great! That morning step is done.", ready = true)
                } ?: if (locate(what, list.openTasks).isEmpty()) return Done("They did it, but it was not on any list, so nothing was marked.", ready = false, knows = false) else if (isShopping(what)) bought(what, now) else shutdown(what, cancel = false, now)
                "remove" -> when {
                    what.isEmpty() -> null
                    TIMER.containsMatchIn(what) || TIMER.containsMatchIn(sentence) && locate(what, openTimers).isNotEmpty() ->
                        stopTimers(what, now) ?: return Done("No timer is running.", ready = true, knows = false)
                    isShopping(what) -> touchShopping(what, cancel = true, now)
                    else -> shutdown(what, cancel = true, now)
                }
                "set_timer" -> (number(args["minutes"])?.times(60))?.toLong()?.takeIf { it in 1..86_400 }?.let {
                    val end = now.plusSeconds(it)
                    create(Request.Create(English.clearName(text("name")) ?: English.timerName(sentence) ?: "timer", null, When(end.toLocalDate(), end.toLocalTime().withNano(0)), Kind.TIMER), now)
                }
                else -> null
            } ?: return Done(if (name == "set_timer") "No timer was started: they did not say for how long. Ask them how many minutes." else "Nothing was changed: they did not say what. Ask them.", ready = false, knows = false)
            changed = true
            // Two tools in the same sentence: the screen shows the items of both.
            done = done?.let { f -> r.copy(speech = "${f.speech} ${r.speech}", items = f.items + r.items, resume = f.resume || r.resume) } ?: r
            // "I couldn't find it" is not having done it: the computer's memory keeps the difference.
            return Done(r.speech, ready = true, knows = r.tone != Tone.WORRIED)
        }
    }

    private val openTimers get() = list.openTasks.filter { it.kind == Kind.TIMER }.sortedBy { it.createdAt }

    /** With several timers, the name or duration the person said counts. With nothing to tell which, he asks: stopping the wrong one burns dinner. */
    private fun stopTimers(what: String, now: LocalDateTime): Answer? {
        val t = openTimers.ifEmpty { return null }
        val spoken = English.withDigits("$what $sentence")
        if (re("\\b(?:timers|all|both)\\b").containsMatchIn(spoken)) {
            t.forEach { list.cancel(it.id, now) }
            return Answer(if (t.size == 1) "Okay, I stopped the ${t[0].text}." else "Okay, I stopped all ${t.size} timers.", resume = false)
        }
        // What was said besides "timer": a name, or a duration. A name the model invented is not in the sentence and does not count.
        fun without(s: String) = English.withDigits(s).replace(TIMER, " ")
        fun find(s: String) = t.filter { Words.inCommon(without(s), without(it.text)) > 0 }.let { l -> l.maxOfOrNull { Words.inCommon(without(s), without(it.text)) }?.let { m -> l.filter { Words.inCommon(without(s), without(it.text)) == m } }.orEmpty() }
        val name = English.clearName(what) ?: English.timerName(sentence)
        val found = find(what).ifEmpty { find(sentence) }
        if (found.isEmpty() && name != null && Words.inCommon(sentence, name.replace(TIMER, " ")) > 0)
            return Answer("I don't have a $name. Running now: ${Phrases.list(t.map { "the ${it.text}" })}.", Tone.WORRIED)
        val whichOnes = found.ifEmpty { if (re("\\b(?:last|latest|newest)\\b").containsMatchIn(spoken)) t.takeLast(1) else t }
        if (whichOnes.map { it.text }.distinct().size > 1) {
            waiting = Wait.Which(whichOnes.map { it.id }, cancel = true)
            return Answer("Which one: ${whichOnes.map { "the ${it.text}" }.let { it.dropLast(1).joinToString(", ") + ", or " + it.last() }}?")
        }
        return shutdown(whichOnes.last(), cancel = true, now)
    }

    /** The model made up "now" for someone who did not say when: a reminder for this minute reminds of nothing. */
    private fun When.now(now: LocalDateTime) = recurrence == null && date == now.toLocalDate() && clockTime != null && Duration.between(date.atTime(clockTime), now).abs() < Duration.ofMinutes(1)

    /** The model sometimes sends "5" or "5 minutes" instead of 5. */
    private fun number(v: Any?): Double? = (v as? Number)?.toDouble() ?: re("\\d+(?:\\.\\d+)?").find(v?.toString().orEmpty())?.value?.toDoubleOrNull()

    /** When each timer rings, for the on-screen countdown. */
    fun timers(): List<LocalDateTime> = list.openTasks.filter { it.kind == Kind.TIMER }.mapNotNull { t -> t.moment.date?.atTime(t.moment.clockTime ?: return@mapNotNull null) }

    /** Saves a written reminder, such as "take out the trash tomorrow at 7 am", without speaking or touching the conversation. Null: the what or the when is missing. */
    fun noteSilent(text: String): String? {
        val now = now()
        val p = (English.understand("remind me to ${text.trim().replace(re("^(?:remind me )?(?:to )?"), "")}", now) as? Request.Create)?.takeIf { it.kind == Kind.TASK && it.text.isNotBlank() && !it.moment.empty } ?: return null
        val t = list.create(p.text, p.toward, p.moment, p.kind, now)
        return "${t.text}, ${Phrases.moment(t.moment, now.toLocalDate())}"
    }

    /** The list as stored, to check over the cable whether a request became something. */
    fun summary(): String {
        val now = now()
        val doneTasks = list.completedSince(now.toLocalDate().atStartOfDay())
        return (list.openTasks.map { t -> "${t.kind}: ${t.text}${t.toward?.let { " ($it)" }.orEmpty()}, ${listOfNotNull(t.moment.date, t.moment.clockTime).joinToString(" ").ifEmpty { "no date" }}" } + doneTasks.map { "DONE TODAY: ${it.text}" })
            .joinToString(" | ").ifEmpty { "empty list" }
    }

    private fun stripListWords(s: String) = s.replace(re("\\b(?:(?:from|on|off|in|to) )?(?:(?:the|my|our|your) )?(?:shopping|grocery|groceries) list\\b"), " ").trim()

    /** It is about shopping if someone says "shopping list", or names an item better than any task. */
    private fun isShopping(s: String): Boolean {
        if (SHOPPING_LIST.containsMatchIn("$s $sentence")) return true
        // The full name is worth more than loose words: "milk" is the milk, not "milk the cow".
        fun score(l: List<Task>) = l.maxOfOrNull { t -> t.written.let { e -> Words.inCommon(s, e).let { n -> if (n == 0) 0 else 2 * n + if (Words.missing(s, e) == 0) 1 else 0 } } } ?: 0
        val doneTasks = list.completedSince(now().toLocalDate().minusDays(6).atStartOfDay())
        return score(shopping) > score(list.openTasks.filter { it.kind != Kind.PURCHASE } + doneTasks)
    }

    /** The shopping items that were said, perhaps several, and the ones in doubt: two items found by the same words. */
    private fun chooseShopping(s: String): Pair<List<Task>, List<Task>> {
        val spoken = stripListWords(s)
        val integers = shopping.filter { Words.inCommon(spoken, it.text) > 0 && Words.missing(spoken, it.text) == 0 }
            // "Oat milk" also contains "milk".
            .let { l -> l.filter { x -> l.none { y -> Words.missing(y.text, x.text) == 0 && Words.missing(x.text, y.text) > 0 } } }
        val rest = Words.rest(spoken, integers.map { it.text })
        val byWords = (shopping - integers.toSet()).map { it to Words.spokenLines(rest, it.text) }.filter { it.second.isNotEmpty() }
        // "Test sponges" does not take "test soap" along: the one matching more words counts.
        val groups = byWords.filter { (_, p) -> byWords.none { (_, q) -> q.size > p.size && q.containsAll(p) } }.groupBy({ it.second }, { it.first }).values
            .map { g -> if (g.distinctBy { it.text.simple() }.size > 1) locate(stripListWords(sentence), g).let { if (it.size == 1) it else g } else g }
        val (correctOnes, doubt) = groups.partition { g -> g.distinctBy { it.text.simple() }.size == 1 }
        return (integers + correctOnes.flatten()) to doubt.firstOrNull().orEmpty()
    }

    private fun touchShopping(s: String, cancel: Boolean, now: LocalDateTime): Answer {
        val (correctOnes, doubt) = chooseShopping(s)
        if (cancel) correctOnes.forEach { list.cancel(it.id, now) } else if (correctOnes.isNotEmpty()) list.complete(correctOnes.map { it.id }, now)
        val names = correctOnes.map { it.text }.distinct()
        val doneText = if (names.isEmpty()) null else if (cancel) "Okay, I took ${Phrases.list(names)} off the shopping list." else "Got it, ${Phrases.list(names)} ${if (names.size == 1) "is" else "are"} off the shopping list."
        if (doubt.isEmpty()) return doneText?.let { Answer(it, if (cancel) Tone.NORMAL else Tone.HAPPY) } ?: Answer("I couldn't find ${Phrases.forYou(stripListWords(s))} on the shopping list.", Tone.WORRIED)
        waiting = Wait.Which(doubt.map { it.id }, cancel)
        return Answer(listOfNotNull(doneText, "Which one: ${doubt.take(4).map(Phrases::name).let { it.dropLast(1).joinToString(", ") + ", or " + it.last() }}?").joinToString(" "))
    }

    /** [text] is for the model to read; [speech], for the phone to say; [items], for the screen. */
    private class Counted(val text: String, val speech: String, val items: List<String>)

    /** The list in full, for the model to answer what was asked, and the lines for the screen. */
    private fun tellList(which: String, period: String, now: LocalDateTime): Counted {
        val today = now.toLocalDate()
        fun join(name: String, l: List<String>) = if (l.isEmpty()) null else "$name: ${l.take(LARGEST_LIST).joinToString("; ")}${if (l.size > LARGEST_LIST) "; and ${l.size - LARGEST_LIST} more" else ""}."
        return when (which) {
            "timers" -> openTimers.mapNotNull { t -> t.moment.date?.atTime(t.moment.clockTime ?: return@mapNotNull null)?.let { "the ${t.text} rings in ${Phrases.weather(Duration.between(now.withNano(0), it).seconds.coerceAtLeast(1))}" } }.let { l -> Counted(join("Timers running", l) ?: "No timer is running.", l.joinToString(" ") { "${it.replaceFirstChar(Char::uppercase)}." }.ifEmpty { "No timer is running." }, emptyList()) }
            "shopping" -> readShopping().let { Counted(join("Shopping list", shopping.map { i -> i.text }) ?: it.speech, it.speech, it.items) }
            "done" -> list.completedSince(today.minusDays(if (period == "week" || period == "all") 6 else 0).atStartOfDay()).map(Phrases::name).let {
                (join(if (period == "week" || period == "all") "Done this week" else "Done today", it) ?: "Nothing is marked as done yet.").let { t -> Counted(t, t, it.takeLast(8).map { i -> "✓ " + i.replaceFirstChar(Char::uppercase) }) }
            }
            else -> {
                val openTasks = list.openTasks.filter { it.kind == Kind.TASK }
                val (overdueTasks, other) = openTasks.partition { it.overdue(now) }
                // "What is still left to do?" mentions no day: the model sometimes picks today, and the rest vanished.
                val p = if (sentence.isBlank() || DAY.containsMatchIn(sentence)) period else "all"
                val ofPeriod = when (p) {
                    "overdue" -> emptyList()
                    "today" -> other.filter { it.moment.date == today }
                    "tomorrow" -> other.filter { it.moment.date == today.plusDays(1) }
                    "week" -> other.filter { it.moment.date?.let { d -> d < today.plusDays(7) } ?: false }
                    else -> other
                }
                val before = if (p == "tomorrow") emptyList() else overdueTasks
                fun line(t: Task) = Phrases.name(t) + if (t.moment.empty) ", no date" else ", ${Phrases.moment(t.moment, today)}"
                cited = (before + ofPeriod).singleOrNull()?.id
                val rest = other - ofPeriod.toSet()
                val name = mapOf("today" to "for today", "tomorrow" to "for tomorrow", "week" to "for this week")[p]
                fun say(l: List<Task>) = l.take(LARGEST_LIST).map(::line).let { if (it.size == 1) it[0] else it.dropLast(1).joinToString("; ") + "; and " + it.last() } + if (l.size > LARGEST_LIST) ". And ${l.size - LARGEST_LIST} more" else ""
                val speech = listOfNotNull(
                    before.takeIf { it.isNotEmpty() }?.let { "Overdue: ${say(it)}." },
                    ofPeriod.takeIf { it.isNotEmpty() }?.let { "You have ${if (it.size == 1) "one thing" else "${it.size} things"} to do${name?.let { n -> " $n" }.orEmpty()}: ${say(it)}." },
                    if (ofPeriod.isEmpty() && name != null) "There's nothing else $name.".let { if (before.isEmpty()) it.replace(" else", "") else it } else null,
                    rest.takeIf { it.isNotEmpty() && ofPeriod.isEmpty() && p != "overdue" }?.let { "Still on the list: ${say(it)}." },
                    if (p == "overdue" && before.isEmpty()) "Nothing is overdue." else null,
                ).joinToString(" ").ifEmpty { "Your list is empty. There's nothing left to do." }
                Counted(listOfNotNull(join("Overdue", before.map(::line)), join(if (period == "all" || sentence.isBlank() || DAY.containsMatchIn(sentence)) "To do" else "To do, on any day", ofPeriod.map(::line)), join("Not for that time, but also on the list", rest.map(::line))).joinToString(" ").ifEmpty { "Nothing on the list for that time." }, speech,
                    (before + ofPeriod.ifEmpty { rest }).take(8).map { Phrases.line(it, now) })
            }
        }
    }

    private fun serve(p: Request, now: LocalDateTime): Answer = try { decide(p, now) } catch (e: java.io.IOException) {
        Answer("Something went wrong and I couldn't save that. Please ask me again.", Tone.WORRIED, learned = false)
    }

    private fun decide(p: Request, now: LocalDateTime): Answer = when (p) {
        is Request.Create, is Request.ShowList, is Request.DoneTasks, is Request.Complete, is Request.Cancel, is Request.Buy, Request.ShoppingList, is Request.Bought, Request.Undo ->
            // A timer neither shows nor changes anything of the family's.
            if (withStranger() && (p as? Request.Create)?.kind != Kind.TIMER) Answer(ONLY_WITH_FAMILY, learned = false) else serveList(p, now)
        else -> serveRest(p, now)
    }

    private fun serveList(p: Request, now: LocalDateTime): Answer = when (p) {
        is Request.Create -> create(p, now)
        is Request.ShowList -> describeList(p.period, now)
        is Request.DoneTasks -> doneTasks(p.period, now)
        is Request.Complete -> shutdown(p.target, cancel = false, now)
        is Request.Cancel -> shutdown(p.target, cancel = true, now)
        is Request.Buy -> buy(p.items, now)
        Request.ShoppingList -> readShopping()
        is Request.Bought -> bought(p.items, now)
        Request.Undo -> if (list.undo()) Answer("Okay, I put it back the way it was.") else Answer("There's nothing to undo.")
        else -> notUnderstood()
    }

    private fun serveRest(p: Request, now: LocalDateTime): Answer = when (p) {
        Request.WhatTime -> Answer("It's ${Phrases.clockTime(now.toLocalTime())}.")
        Request.WhatDay -> Answer("It's ${Phrases.week(now.toLocalDate())}, ${Phrases.month(now.toLocalDate())} ${now.dayOfMonth}.")
        Request.Hello -> Answer(greet(now), Tone.HAPPY)
        Request.AllGood -> Answer(one("I'm great! My batteries are full.", "I'm feeling good! Thanks for asking.", "Super! I like it when you talk to me."), Tone.HAPPY)
        Request.WhoIs -> Answer("I'm Milo, your home robot. Nice to meet you!", Tone.HAPPY)
        Request.Help -> Answer(
            "I can remember things, keep the shopping list, set timers, tell the weather, answer questions and tell stories. Try: we need milk.",
            items = listOf("“Remind me to feed the dog at 6”", "“We need milk and eggs”", "“What's on the shopping list?”", "“Set a timer for 10 minutes”", "“What do I have to do today?”", "“I fed the dog”", "“How is your battery?”", "“Tell me a joke”"),
        )
        is Request.AboutItself -> system()?.let { SystemSpeech.answer(p.topic, it, hasAssistant()) } ?: Answer("I can't check that right now.", Tone.WORRIED, learned = false)
        Request.Joke -> { joke = (joke + 1) % Phrases.jokes.size; Answer(Phrases.jokes[joke], Tone.HAPPY) }
        Request.Affection -> Answer(one("Aww, thank you! You're awesome too.", "That makes my lights glow!", "You just made my day!"), Tone.HAPPY)
        Request.Thanks -> Answer(one("You're welcome!", "Anytime!", "Happy to help!"), Tone.HAPPY, resume = false)
        Request.Goodbye -> Answer(one("Bye! See you soon.", "Okay, talk to you later!"), Tone.HAPPY, resume = false)
        Request.OtherLanguage -> Answer("I only speak English. Will you practice with me?", Tone.HAPPY)
        Request.Not -> Answer("Okay!", resume = false)
        Request.Question -> Answer("I need the home computer to answer that, and I'm not connected to it yet. You can connect me in Settings, under Home computer.", Tone.WORRIED, learned = false)
        // A loose day or time, without an open question.
        else -> notUnderstood()
    }

    private fun notUnderstood() = when (notUnderstoodInARow) {
        0 -> Answer(one("Sorry, I didn't understand that.", "Hmm? I didn't understand."), Tone.CONFUSED)
        // The second time he stops: it may be the TV or a conversation that is not with him.
        else -> if (!hasAssistant()) Answer("I still didn't understand. I understand much more when I'm connected to the home computer. You can do that in Settings.", Tone.CONFUSED, resume = false)
        else Answer("I still didn't understand. I only speak English. Tap me to try again, and ask: what can you do?", Tone.CONFUSED, resume = false)
    }

    private fun greet(now: LocalDateTime): String {
        val overdueTasks = list.openTasks.count { it.overdue(now) }
        val hello = when (now.hour) { in 5..11 -> "Good morning!"; in 12..17 -> "Hello!"; else -> "Good evening!" }
        return hello + when (overdueTasks) { 0 -> " What can I do for you?"; 1 -> " One thing is overdue. Want to hear your list?"; else -> " $overdueTasks things are overdue. Want to hear your list?" }
    }

    private fun create(p: Request.Create, now: LocalDateTime): Answer {
        if (p.text.isBlank()) {
            waiting = Wait.Text(p)
            return Answer("Sure! What should I remember?")
        }
        val seconds = if (p.kind == Kind.TIMER) Duration.between(now.withNano(0), p.moment.date!!.atTime(p.moment.clockTime)).seconds else 0
        // Without a name, it is called by its duration: that way one of several can be mentioned, and the question "which one" makes sense.
        val text = if (p.kind == Kind.TIMER && p.text == "timer") Phrases.weather(seconds).replace(" and ", " ").replace(re("s\\b"), "") + " timer" else p.text
        val t = list.create(text, p.toward, p.moment, p.kind, now)
        cited = t.id
        justHeard(t.id, now)
        val today = now.toLocalDate()
        val q = Phrases.moment(p.moment, today)
        return when {
            p.kind == Kind.TIMER -> Answer("Okay, ${if (p.text == "timer") "" else "${p.text}, "}${Phrases.weather(seconds)}, starting now!", Tone.HAPPY, resume = false)
            p.kind == Kind.ALARM_CLOCK -> Answer("Okay, I'll wake you up $q.", Tone.HAPPY, resume = false)
            p.moment.empty -> {
                waiting = Wait.Day(t.id)
                Answer("Got it: ${Phrases.name(t)}. When?", items = listOf(Phrases.line(t, now)))
            }
            else -> Answer("Got it: ${Phrases.name(t)}, $q.", Tone.HAPPY, items = listOf(Phrases.line(t, now)))
        }
    }

    private val shopping get() = list.openTasks.filter { it.kind == Kind.PURCHASE }

    private fun buy(items: List<String>, now: LocalDateTime): Answer {
        val already = shopping.map { it.text.simple() }
        val (repeated, newItems) = items.distinctBy { it.simple() }.partition { it.simple() in already }
        if (newItems.isNotEmpty()) list.buy(newItems, now)
        val speech = when {
            newItems.isEmpty() -> "${Phrases.list(repeated)}: already on the shopping list.".replaceFirstChar(Char::uppercase)
            else -> "I added ${Phrases.list(newItems)} to the shopping list."
        }
        return Answer(speech, Tone.HAPPY, items = shopping.takeLast(8).map { "• " + it.text })
    }

    private fun readShopping(): Answer {
        val c = shopping
        if (c.isEmpty()) return Answer("The shopping list is empty.")
        // A shopping list is heard whole up to a reasonable size; the rest stays on screen.
        val speech = "You need ${Phrases.list(c.take(8).map { it.text })}." + if (c.size > 8) " And ${c.size - 8} more." else ""
        return Answer(speech, items = c.take(12).map { "• " + it.text })
    }

    private fun bought(items: String, now: LocalDateTime): Answer {
        val c = shopping
        if (c.isEmpty()) return Answer("The shopping list is already empty.")
        if (items.isNotEmpty()) return touchShopping(items, cancel = false, now)
        list.complete(c.map { it.id }, now)
        return Answer("Great! The shopping list is empty now.", Tone.HAPPY)
    }

    private fun describeList(period: Period, now: LocalDateTime): Answer {
        val today = now.toLocalDate()
        val openTasks = list.openTasks.filter { it.kind == Kind.TASK }
        val overdueTasks = openTasks.filter { it.overdue(now) }
        val other = openTasks - overdueTasks.toSet()
        val ofPeriod = when (period) {
            Period.OVERDUE -> emptyList()
            Period.TODAY -> other.filter { it.moment.date == today }
            Period.TOMORROW -> other.filter { it.moment.date == today.plusDays(1) }
            Period.WEEK -> other.filter { it.moment.date?.let { d -> d < today.plusDays(7) } ?: false }
            Period.EVERYTHING -> other
        }
        // Overdue comes along with today, but not when they ask only about tomorrow.
        val before = if (period == Period.TOMORROW) emptyList() else overdueTasks
        val all = before + ofPeriod
        val name = when (period) { Period.OVERDUE -> "overdue"; Period.TODAY -> "for today"; Period.TOMORROW -> "for tomorrow"; Period.WEEK -> "for this week"; Period.EVERYTHING -> "on the list" }
        if (all.isEmpty()) {
            val rest = if (period != Period.EVERYTHING && openTasks.isNotEmpty() && period != Period.TOMORROW) " There's more on the list for later." else ""
            return Answer("Nothing $name.$rest", Tone.HAPPY)
        }
        cited = all.singleOrNull()?.id
        fun speak(t: Task) = Phrases.name(t) + when {
            t.overdue(now) || t.moment.date == null -> ""
            period == Period.TODAY || period == Period.TOMORROW -> t.moment.clockTime?.let { " at ${Phrases.clockTime(it)}" }.orEmpty()
            else -> " ${Phrases.day(t.moment.date, today)}" + t.moment.clockTime?.let { " at ${Phrases.clockTime(it)}" }.orEmpty()
        }
        // Saying more than three is tiring; the rest stays on screen.
        val listed = all.take(3)
        val a = listed.filter { it in before }; val b = listed.filter { it !in before }
        val speech = buildString {
            if (a.isNotEmpty()) append("Overdue: ${Phrases.list(a.map(::speak))}. ")
            if (b.isNotEmpty()) append("${name.replaceFirstChar(Char::uppercase)}: ${Phrases.list(b.map(::speak))}.")
            if (all.size > 3) append(" And ${all.size - 3} more.")
        }.trim()
        return Answer(speech, if (a.isEmpty()) Tone.NORMAL else Tone.WORRIED, items = all.take(8).map { Phrases.line(it, now) })
    }

    private fun doneTasks(period: Period, now: LocalDateTime): Answer {
        val week = period == Period.WEEK || period == Period.EVERYTHING
        val start = now.toLocalDate().minusDays(if (week) 6 else 0).atStartOfDay()
        val f = list.completedSince(start)
        val name = if (week) "this week" else "today"
        if (f.isEmpty()) return Answer("Nothing is marked as done $name yet.")
        val names = f.map(Phrases::name)
        return Answer(
            "Done $name: ${Phrases.list(names.takeLast(3))}." + (if (f.size > 3) " And ${f.size - 3} more." else "") + " Great job!", Tone.HAPPY,
            items = names.takeLast(8).map { "✓ " + it.replaceFirstChar(Char::uppercase) },
        )
    }

    private fun shutdown(target: String?, cancel: Boolean, now: LocalDateTime): Answer {
        // "I bought milk" applies to the shopping list before the tasks.
        if (!cancel && target != null && shopping.any { Words.inCommon(target, it.text) > 0 } && re("\\b(?:bought|got|buy)\\b").containsMatchIn(target)) return bought(target, now)
        // Without the home computer, the request arrives here directly.
        if (cancel && target != null && !TIMER.containsMatchIn(target) && isShopping(target)) return touchShopping(target, cancel = true, now)
        val openTasks = list.openTasks.filter { it.kind != Kind.PURCHASE && (cancel || it.kind == Kind.TASK) }
        val matched = if (target != null) locate(target, openTasks)
        else openTasks.filter { it.id == cited }.ifEmpty { openTasks.filter { it.moment.date != null && it.moment.date <= now.toLocalDate() } }.ifEmpty { openTasks }
        // "Remove" also applies to what is already done, if that is what the person means: a mistake does not stay in "done".
        if (cancel && target != null) {
            val doneTasks = list.completedSince(now.toLocalDate().minusDays(6).atStartOfDay())
            fun score(l: List<Task>) = l.maxOfOrNull { Words.inCommon(target, "${it.text} ${it.toward.orEmpty()}") } ?: 0
            if (score(doneTasks) > score(openTasks)) locate(target, doneTasks).last().let {
                list.cancel(it.id, now)
                return Answer("Okay, I took ${Phrases.name(it)} off the done list.")
            }
        }
        return when {
            openTasks.isEmpty() -> Answer("There's nothing on the list.", Tone.WORRIED)
            matched.isEmpty() -> Answer("I couldn't find ${Phrases.forYou(target.orEmpty())} on the list.", Tone.WORRIED)
            matched.size == 1 -> shutdown(matched[0], cancel, now)
            else -> {
                waiting = Wait.Which(matched.map { it.id }, cancel)
                Answer("Which one: ${matched.take(3).map(Phrases::name).let { it.dropLast(1).joinToString(", ") + ", or " + it.last() }}?", items = matched.take(8).map { Phrases.line(it, now) })
            }
        }
    }

    private fun shutdown(t: Task, cancel: Boolean, now: LocalDateTime): Answer {
        cited = null
        if (cancel) list.cancel(t.id, now) else list.complete(t.id, now)
        val name = Phrases.name(t)
        return if (cancel && t.kind == Kind.TIMER) Answer("Okay, I stopped the ${t.text}." + openTimers.size.let { if (it > 0) " $it still running." else "" }, resume = false)
        else if (cancel) Answer("Okay, I took $name off the list.")
        else Answer(one("Great job! $name is done.", "Nice! I marked $name as done.", "Awesome! $name is off the list."), Tone.HAPPY, items = listOf("✓ " + name.replaceFirstChar(Char::uppercase)))
    }

    /** The tasks with the most words in common with what was said. */
    private fun locate(spoken: String, at: List<Task>): List<Task> {
        val scores = at.map { t -> t to Words.inCommon(spoken, "${t.text} ${t.toward.orEmpty()}") }
        val largest = scores.maxOfOrNull { it.second } ?: 0
        if (largest == 0) return emptyList()
        val bestOnes = scores.filter { it.second == largest }.map { it.first }
        // "Test box" is "test box", not "check the test box": the name said in full wins.
        return bestOnes.filter { Words.missing(spoken, it.text) == 0 }.ifEmpty { bestOnes }
    }

    private fun one(vararg s: String) = s[luck.nextInt(s.size)]

    private companion object {
        const val ONLY_WITH_FAMILY = "I only share the family's lists with the family."
        val SHOPPING_LIST = re("\\b(?:shopping|grocery|groceries) list\\b")
        /** Only words that ask for the whole list. An outside word, such as "pasta", wants an answer about it, and that is for the model. */
        val GENERAL = ("a about all already also am an and any anything are at be buy by can check chore chores come coming could day do did does done due else every everything finish finished for from get going got groceries " +
            "grocery had has have hello help hey hi how i in is it item items know late later left like list lists ll long look many may me milo missed missing more much my need needs next now of off ok okay on one ones open our out " +
            "overdue pending plan plans please read remain remaining remains remind reminder reminders right running s say schedule set should show so some still store tell that the their them there these they thing things this " +
            "time timer timers to do today todo tonight tomorrow up us was we week weekend were what when which will with would yet you your task tasks shopping shop re ve").split(" ").toSet()
        val TIMER = re("\\b(?:timers?|countdowns?)\\b")
        val DAY = re("\\b(?:today|tonight|tomorrow|week|weekend|day|morning|afternoon|evening|now|overdue|late|missed|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b")
        val NO_TOPIC = re("^(?:to )?(?:(?:create|add|make|set|save|do|new) )*(?:up )?(?:(?:a|an|the|new|another|this|some) )*(?:tasks?|reminders?|chores?|things?|something|to-?do)(?: for (?:me|us|them|him|her))?[.!?]?$")
        val TOLD_SOMETHING = re("^(?:that )?(?:my|his|her|our|their|i|we|he|she|they|the|this|it)\\b.*\\b(?:is|are|am|was|likes?|loves?|hates?|has|have)\\b")
        const val LARGEST_TEXT = 120
        const val LARGEST_LIST = 10
        val BEFORE: Duration = Duration.ofHours(1)
        val BETWEEN: Duration = Duration.ofHours(3)
        const val PER_DAY = 3
        /** Older than this, the task stays on the list, but he stops insisting. */
        const val REMEMBERS_DAYS = 3L
    }
}

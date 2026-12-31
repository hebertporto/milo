package io.github.hebertporto.milo.conversation

import java.net.URLDecoder
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID
import kotlin.random.Random

/**
 * @param check an adult needs to know. He only asks whether it was already done, never tells anyone to do it again,
 * sends them to ask an adult when in doubt and tells the first adult he recognizes.
 */
data class RoutineStep(val text: String, val check: Boolean = false)

/** What someone does before leaving, one step at a time. The parents write the steps, in Settings. */
data class Routine(
    /** The id in :faces: the camera starts the routine when it sees this person. Null: starts only by voice, tap or time. */
    val person: String?,
    val name: String,
    val steps: List<RoutineStep>,
    val days: Set<DayOfWeek> = DayOfWeek.entries.toSet() - setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
    /** Before this time he does not bring up the routine. */
    val starts: LocalTime = LocalTime.of(7, 0),
    /** Time to leave home. After it, silence. Null: valid all day, without counting minutes, and it comes up again when the person reappears. */
    val exits: LocalTime? = LocalTime.of(8, 0),
    /** If nobody has started by now, he calls once aloud. Null: just waits. */
    val calls: LocalTime? = null,
    /** Only valid on this date, instead of [days]. */
    val onlyOn: LocalDate? = null,
    val id: String = UUID.randomUUID().toString(),
    /** For syncing later: the newest change wins. */
    val changedAt: Instant? = null,
)

/** Days without school: from [from] to the eve of [back]. */
data class DayOff(val from: LocalDate, val back: LocalDate) {
    operator fun contains(d: LocalDate) = d >= from && d < back
}

/** What the screen shows during the routine. */
data class RoutineBoard(
    val id: String,
    val name: String,
    val steps: List<Item>,
    /** Null: no time to finish. */
    val minutesToLeave: Int?,
    /** False: nobody has started yet, and the screen only offers the start. */
    val started: Boolean,
) {
    data class Item(val text: String, val doneText: Boolean)
    val current get() = steps.firstOrNull { !it.doneText }
}

/**
 * Leads the routine: says a step, waits, asks calmly and celebrates.
 * Says little on purpose: one question per late step, the five-minute warning and the time to leave.
 */
class RoutineConductor(
    private val storage: Store,
    private val luck: Random = Random.Default,
    /** Receives what happened, to check later. Steps go by number, without name or text. */
    private val log: (String) -> Unit = {},
    /** Uses up a person's hello of the day and says whether they had not heard it yet: a second routine does not greet again. */
    private val greet: (String, LocalDateTime) -> Boolean = { _, _ -> true },
) {
    private class Progress(val day: LocalDate) {
        var started = false
        /** The time the person said they did it. */
        val doneItems = LinkedHashMap<String, LocalTime>()
        /** Steps to check that got no certain answer. The routine goes on, and an adult finds out. */
        val doubts = mutableSetOf<String>()
        /** What was already told to an adult. */
        val counted = mutableSetOf<String>()
        var spokeAt: LocalDateTime? = null
        var reminded = false
        var called = false
        var warnedFive = false
        var warnedLeave = false
        fun passed(p: RoutineStep) = p.text in doneItems || p.text in doubts
    }
    private class Presence(var since: LocalDateTime, var seen: LocalDateTime, var returned: Boolean = true, var returnedFromAfar: Boolean = false)
    private enum class Question { DID, IS_HERE }

    private val unknown = mutableListOf<String>()
    private val progresses = HashMap<String, Progress>()
    private val presences = HashMap<String, Presence>()
    /** The last routine he talked about: it is the one a "done" with nothing else refers to. */
    private var inFocus: String? = null
    private var question: Question? = null
    private var lastDone: Pair<String, String>? = null
    /** The question open at the last sentence: it stands again if the model does not answer. */
    private var questionInSentence: Question? = null

    var routines: List<Routine> = emptyList()
        private set
    var dayOff: DayOff? = null
        private set

    init {
        for (l in storage.read()) {
            val c = l.split("\t").map { URLDecoder.decode(it, "UTF-8") }
            runCatching {
                when (c[0]) {
                    "routine1" -> routines = routines + Routine(
                        c[2].ifEmpty { null }, c[3], c[8].lines().map { RoutineStep(it.drop(1), it[0] == '!') },
                        c[4].map { DayOfWeek.of(it.digitToInt()) }.toSet(), LocalTime.parse(c[5]), c[6].ifEmpty { null }?.let(LocalTime::parse), c[7].ifEmpty { null }?.let(LocalTime::parse), c[10].ifEmpty { null }?.let(LocalDate::parse), c[1], c[9].ifEmpty { null }?.let(Instant::parse),
                    )
                    "dayoff1" -> dayOff = DayOff(LocalDate.parse(c[1]), LocalDate.parse(c[2]))
                    "day1" -> progresses[c[1]] = Progress(LocalDate.parse(c[2])).apply {
                        started = true
                        c[3].lines().forEach { doneItems[it.substringAfter(' ')] = LocalTime.parse(it.substringBefore(' ')) }
                        doubts += c[4].lines(); counted += c[5].lines()
                    }
                    else -> error("unknown line")
                }
            }.onFailure { unknown += l }
        }
    }

    fun save(updated: Routine) {
        val r = updated.copy(changedAt = Instant.now())
        routines = if (routines.any { it.id == r.id }) routines.map { if (it.id == r.id) r else it } else routines + r
        persist()
    }

    fun erase(id: String) { routines = routines.filter { it.id != id }; progresses.remove(id); persist() }

    fun changeDayOff(f: DayOff?) { dayOff = f; persist() }

    private fun isDay(r: Routine, d: LocalDate) = r.steps.isNotEmpty() && if (r.onlyOn != null) d == r.onlyOn else d.dayOfWeek in r.days && dayOff?.contains(d) != true

    /** The ones that apply now: right day, with school, between the start and leaving times. */
    private fun valid(now: LocalDateTime) = routines.filter { isDay(it, now.toLocalDate()) && now.toLocalTime() >= it.starts && (it.exits == null || now.toLocalTime() < it.exits) }

    private fun progress(r: Routine, now: LocalDateTime): Progress =
        progresses[r.id]?.takeIf { it.day == now.toLocalDate() } ?: Progress(now.toLocalDate()).also { progresses[r.id] = it }

    private fun missing(r: Routine, now: LocalDateTime) = progress(r, now).let { a -> r.steps.filterNot(a::passed) }
    private fun pending(now: LocalDateTime) = valid(now).filter { missing(it, now).isNotEmpty() }

    /** There is a routine at this time: he stays awake, even if it is early. */
    fun counts(now: LocalDateTime) = valid(now).any { it.exits != null }

    /** Whoever is in the middle of the routine does not get the ordinary hello. */
    fun occupies(person: String, now: LocalDateTime) = pending(now).any { it.person == person }

    /** For the screen: the routine in focus first, then the others still left. */
    fun frames(now: LocalDateTime): List<RoutineBoard> = pending(now).sortedByDescending { it.id == inFocus }.map { r ->
        val a = progress(r, now)
        RoutineBoard(r.id, r.name, r.steps.map { RoutineBoard.Item(it.text, a.passed(it)) }, minutes(r, now), a.started)
    }

    /**
     * Call several times per second with who the camera recognizes, even during a conversation. The answer counts as said.
     * @param adults which of the [present] may receive the message about a step to check.
     */
    fun observe(present: Set<String>, adults: Set<String>, now: LocalDateTime, canSpeak: Boolean): Answer? {
        for (id in present) {
            val p = presences.getOrPut(id) { if (routines.any { it.person == id }) log("seen for the first time"); Presence(now, now) }
            val outside = Duration.between(p.seen, now)
            // Negative: the clock went back, as at the end of daylight saving time.
            if (outside >= VANISHED || outside.isNegative) p.since = now
            if (outside >= LEFT) p.returned = true
            if (outside >= LEFT_FROM_AFAR) p.returnedFromAfar = true
            if (outside >= LEFT && routines.any { it.person == id }) log("came back after ${outside.toMinutes()} min")
            p.seen = now
        }
        if (!canSpeak) return null
        for (r in valid(now)) conduct(r, present, now)?.let { return it }
        if (adults.any { stopped(it, now) }) return count(now)
        return null
    }

    private fun stopped(id: String, now: LocalDateTime) = presences[id]?.let { it.seen == now && Duration.between(it.since, now) >= STOPPED } == true

    private fun conduct(r: Routine, present: Set<String>, now: LocalDateTime): Answer? {
        val a = progress(r, now)
        val missing = missing(r, now)
        val here = r.person != null && r.person in present && stopped(r.person, now)
        if (!a.started) {
            if (here) return begin(r, now)
            if (r.calls == null || a.called || now.toLocalTime() < r.calls) return null
            a.called = true
            return say(r, now, Answer("${r.name}! Are you here? Let's start your morning.", attentive = true)).also { question = Question.IS_HERE }
        }
        // The two time warnings go out even with nobody in the camera: the person may be near, putting shoes on.
        val remain = minutes(r, now) ?: NO_TIME
        if (remain <= 1 && !a.warnedLeave) {
            a.warnedLeave = true; a.warnedFive = true
            return say(r, now, Answer("${r.name}, it's time to go! ${rest(missing)}Have a great day!", Tone.HAPPY, resume = false))
        }
        if (missing.isEmpty()) return null
        if (remain <= 5 && !a.warnedFive) {
            a.warnedFive = true
            return say(r, now, Answer("${r.name}, $remain minutes until you leave. ${rest(missing)}".trim(), resume = false))
        }
        if (!here || remain <= 5) return null
        val p = presences.getValue(r.person)
        // Already reminded: with no time to finish, only brings it up again when the person leaves and reappears.
        if (a.reminded && !(r.exits == null && p.returnedFromAfar)) return null
        val silent = Duration.between(a.spokeAt ?: now.minus(LONGEST_WAIT), now)
        // Each step has its share of the time left. Someone who just came back probably finished earlier.
        val part = if (r.exits == null) SHORTEST_WAIT else Duration.ofMinutes(remain.toLong()).dividedBy(missing.size.toLong()).coerceIn(SHORTEST_WAIT, LONGEST_WAIT)
        if (silent < (if (p.returned) RETURN_WAIT else part)) return null
        p.returned = false
        p.returnedFromAfar = false
        a.reminded = true
        log("reminded step ${number(r, missing[0])}")
        question = Question.DID
        val f = missing[0]
        return say(r, now, Answer(if (f.check) "${r.name}, a quick check. ${sentence(f)}: did you already do that?" else one("Hey ${r.name}! ${sentence(f)}. Is it done?", "How is it going, ${r.name}? ${sentence(f)}: done?"), attentive = true))
    }

    /** Tells an adult what they need to check, once. Without an answer, waits for the leaving time. */
    private fun count(now: LocalDateTime): Answer? {
        for (r in routines) {
            val a = progresses[r.id]?.takeIf { it.day == now.toLocalDate() } ?: Progress(now.toLocalDate())
            if (!isDay(r, a.day)) continue
            val ended = r.exits != null && now.toLocalTime() >= r.exits
            val newItems = r.steps.filter { it.check && it.text !in a.counted && (a.passed(it) || ended) }
            if (newItems.isEmpty()) continue
            progresses[r.id] = a
            a.started = true
            a.counted += newItems.map { it.text }
            persist()
            val (doneItems, uncertain) = newItems.partition { it.text in a.doneItems }
            return Answer(
                "A quick note about ${r.name}. " +
                    doneItems.joinToString("") { "${sentence(it)}: ${r.name} said it was done at ${Phrases.clockTime(a.doneItems.getValue(it.text))}. " } +
                    uncertain.joinToString("") { "${sentence(it)}: I did not get a clear answer. Please check. " }.trimEnd(),
                if (uncertain.isEmpty()) Tone.NORMAL else Tone.WORRIED, resume = false,
            )
        }
        return null
    }

    /** The stored routines and whether they apply on [day], to check over the cable. Read only. */
    fun summary(day: LocalDate): String = routines.joinToString(" | ") { r ->
        val moment = if (isDay(r, day)) "active" else "off"
        val days = r.onlyOn?.let { "only on $it" } ?: r.days.sorted().joinToString(",") { it.name.take(3) }
        "[${r.id}] $moment on $day: ${r.name}, $days, from ${r.starts} to ${r.exits ?: "the end of the day"}, calls ${r.calls?.let { "at $it" } ?: "never"}, ${r.steps.size} steps: " + r.steps.joinToString("; ") { it.text + if (it.check) " (check)" else "" }
    }.ifEmpty { "no routine saved" } + (dayOff?.let { " | off from ${it.from}, back on ${it.back}" } ?: "")

    /** The on-screen buttons. */
    fun begin(id: String, now: LocalDateTime): Answer? = pending(now).find { it.id == id }?.let { begin(it, now) }
    fun doneText(id: String, now: LocalDateTime): Answer? = pending(now).find { it.id == id }?.let { log("Done button"); complete(it, missing(it, now)[0], now) }

    /**
     * Is what was said about the routine? Null: the ordinary conversation answers.
     * @param model there is a model to interpret. Then only short answers to what he asked, commands said
     * in full and the steps to check, which never leave the phone, stay here. The rest is the model's.
     * @param again the model did not answer this same sentence.
     */
    internal fun listen(spoken: String, request: Request, now: LocalDateTime, model: Boolean = false, again: Boolean = false, withTimer: Boolean = false): Answer? {
        if (!again) questionInSentence = question
        val asked = questionInSentence
        question = null
        val t = spoken.trim()
        fun has(p: String) = re(p).containsMatchIn(t)
        /** With the model, the whole sentence counts; without it, the beginning is enough. */
        fun said(whole: String, loose: String) = if (model) English.exactly(t, whole) else has(loose)
        fun short(n: Int = 4) = !model || English.short(t, n)

        if (has("^(?:(?:milo|hey|so|and) )*(?:did|have) (?:i|we)\\b")) hasDone(t, now, onlyCheck = model)?.let { return it }
        lastDone?.let { (id, text) ->
            if (request == Request.Undo && (!model || English.exactly(t, UNDO)) || English.exactly(t, "(?:no )?i (?:didn't|did not|haven't)(?: (?:do|done|finish|finished))?(?: (?:it|that|this))?(?: yet)?") || has("^(?:no )?i (?:didn't|did not|haven't)\\b") && Words.lineOf(t, text)) {
                lastDone = null
                val r = routines.find { it.id == id }?.takeIf { it in valid(now) } ?: return@let
                progress(r, now).run { doneItems.remove(text); counted.remove(text) }
                persist()
                return step(r, "Okay, I took that back. Now", now)
            }
        }
        val pending = pending(now)
        if (pending.isEmpty()) return null
        if (said("(?:(?:let's|can you|can we|could you|please|i want to|time to) )*(?:start|begin)(?: [a-z']+){0,3} (?:morning|routine|day|steps)", "\\b(?:start|begin)\\b.*\\b(?:morning|routine|day|steps)\\b")) {
            val target = pending.filter { it.name.simple() in t.simple() }
                .ifEmpty { pending.filter { r -> presences[r.person]?.let { Duration.between(it.seen, now) < VANISHED } == true } }.ifEmpty { pending }
            return target.singleOrNull()?.let { begin(it, now) } ?: Answer("Whose morning? Say: start ${target[0].name}'s morning.")
        }
        val r = pending.find { it.id == inFocus } ?: pending.singleOrNull() ?: return null
        if (asked == Question.IS_HERE && short() && (request == Request.Hello || has("$YES|\\b(?:here|coming|let's go|okay|ok)\\b"))) return begin(r, now)
        if (!progress(r, now).started) return null
        val current = missing(r, now)[0]
        val did = asked == Question.DID
        return when {
            current.check && short(8) && has("\\b(?:don't know|do not know|don't remember|do not remember|not sure|maybe|i think|i forgot)\\b") || current.check && said(SKIP, "^skip\\b") -> doubt(r, current, now)
            request == Request.Complete(null) || (did && short() && has(YES)) -> complete(r, current, now)
            did && short(6) && has("^(?:no|nope|not yet|almost|wait|not really|in a (?:minute|second)|one (?:minute|second)|hold on|i'm (?:doing|working))\\b") ->
                say(r, now, Answer(one("No problem. Keep going, you've got this!", "Okay! I'm cheering for you!"), Tone.HAPPY, resume = false))
            said("(?:what's|what is|whats) (?:next|left|the next (?:one|step|thing))(?: for me)?|what (?:now|else)|what (?:do|should) i do(?: next)?", "\\b(?:what's|what is|whats) (?:next|left|the next)\\b|\\bwhat (?:now|do i do|should i do|else)\\b") -> step(r, "Now", now)
            !(model && (withTimer || r.exits == null)) && said("how (?:much time|many minutes|long)(?: more)?(?: (?:do (?:i|we) have|is|are|until|till|before|left|(?:i|we) (?:leave|go)|school|to go))*", "\\bhow (?:much time|many minutes|long)\\b") -> say(r, now, Answer((minutes(r, now)?.let { "You have ${weather(it)}. " } ?: "No rush. ") + rest(missing(r, now)).trim(), resume = false))
            said(SKIP, "^skip\\b") -> complete(r, current, now, skipped = true)
            request is Request.Complete -> missing(r, now).filter { if (model) Words.lineOf(t, it.text) else Words.inCommon(request.target.orEmpty(), it.text) > 0 }.let { l -> l.find { it == current } ?: l.singleOrNull() }?.let { complete(r, it, now) }
            else -> null
        }
    }

    /** What the model may know of today's routine. A step to check does not leave here: [hasDone] answers for it. */
    internal fun countSteps(now: LocalDateTime): String? = routines.filter { isDay(it, now.toLocalDate()) }.mapNotNull { r ->
        val a = progress(r, now)
        r.steps.filterNot { it.check }.ifEmpty { null }?.joinToString("; ", "Morning steps${if (routines.size > 1) " of ${r.name}" else ""} today: ", ".") { p -> lower(p) + (a.doneItems[p.text]?.let { ", done at ${Phrases.clockTime(it)}" } ?: ", not done") }
    }.joinToString(" ").ifEmpty { null }

    /** The model understood someone did something, and that is a step missing now. */
    internal fun whoDid(what: String, now: LocalDateTime): Answer? = pending(now).filter { progress(it, now).started }.sortedByDescending { it.id == inFocus }
        .firstNotNullOfOrNull { r -> missing(r, now).singleOrNull { Words.lineOf(what, it.text) }?.let { complete(r, it, now) } }

    /** "Did I ...?": answers with the noted time. Without a record, does not guess. */
    private fun hasDone(t: String, now: LocalDateTime, onlyCheck: Boolean): Answer? {
        // "Did I take it?" does not say the name, and the most serious doubt is about the step to check.
        val unnamed = English.exactly(t, "(?:did|have) (?:i|we) (?:already |just )?(?:take|taken|do|done|have|had) (?:it|that|them|mine)(?: (?:already|yet|today|this morning))?")
        fun speech(p: RoutineStep) = if (unnamed) p.check else (p.check || !onlyCheck) && Words.lineOf(t, p.text)
        val r = (routines.filter { it.id == inFocus } + routines).filter { isDay(it, now.toLocalDate()) }.firstOrNull { it.steps.any(::speech) } ?: return null
        val p = r.steps.filter(::speech).maxBy { Words.inCommon(t, it.text) }
        val clockTime = progress(r, now).doneItems[p.text]
        return when {
            clockTime != null -> Answer("${sentence(p)}: you told me it was done at ${Phrases.clockTime(clockTime)}.", resume = false)
            p.check -> Answer("${sentence(p)}: I don't have that as done today. Please ask a grown-up before you do anything.", Tone.WORRIED, resume = false)
            else -> Answer("${sentence(p)}: not yet, I think.", resume = false)
        }
    }

    private fun begin(r: Routine, now: LocalDateTime): Answer {
        val a = progress(r, now)
        val firstOne = !a.started
        a.started = true
        r.person?.let { presences[it]?.run { returned = false; returnedFromAfar = false } }
        persist()
        if (!firstOne) return step(r, "Now", now)
        log("started")
        val hello = r.person == null || greet(r.person, now)
        val m = minutes(r, now)
        if (m == null) {
            val n = r.steps.size
            return step(r, (if (hello) one("Good morning", "Hi", "Hey").let { if (now.hour < 12) it else "Hi" } + ", ${r.name}! " else "${r.name}, ") + if (n == 1) "I have one thing for you" else "I have $n things for you. First", now)
        }
        // Arrived just in time: the start already tells the time, and the five-minute warning would be repetition.
        if (m <= 6) a.warnedFive = true
        return step(r, (if (hello) "Hi, ${r.name}! You" else "${r.name}, you") + " have ${weather(m)}. First", now)
    }

    private fun step(r: Routine, before: String, now: LocalDateTime): Answer {
        progress(r, now).reminded = false
        val p = missing(r, now)[0]
        // Does not tell anyone to do it: whoever cannot remember must not hear an order to repeat it.
        val speech = if (p.check) "$before, a check: ${lower(p)}. If you already did it, tell me. If you are not sure, ask a grown-up." else "$before: ${lower(p)}."
        log("said step ${number(r, p)}")
        // Whoever does it right away answers "done". If nobody answers, the microphone closes quietly.
        return say(r, now, Answer(speech, Tone.HAPPY, attentive = true))
    }

    private fun number(r: Routine, p: RoutineStep) = r.steps.indexOf(p) + 1

    private fun doubt(r: Routine, p: RoutineStep, now: LocalDateTime): Answer {
        progress(r, now).doubts += p.text
        persist()
        val notice = "Okay. Please ask a grown-up about that one first."
        return if (missing(r, now).isEmpty()) say(r, now, Answer(notice, Tone.WORRIED, resume = false)) else step(r, "$notice After that", now).copy(tone = Tone.WORRIED)
    }

    private fun complete(r: Routine, p: RoutineStep, now: LocalDateTime, skipped: Boolean = false): Answer {
        val a = progress(r, now)
        a.started = true
        a.doneItems[p.text] = now.toLocalTime().withNano(0)
        lastDone = r.id to p.text
        persist()
        log((if (skipped) "skipped" else "confirmed") + " step ${number(r, p)}")
        val missing = missing(r, now)
        if (missing.isEmpty()) {
            val m = minutes(r, now)
            log("finished")
            if (m == null) return say(r, now, Answer(one("You did it, ${r.name}! All ${r.steps.size} done. High five!", "That's everything, ${r.name}! You're a star. Have a great day!"), Tone.HAPPY, resume = false))
            val end = if (m >= SPARE_FOR_NOTICE) "You still have ${weather(m)}." else "You're ready to go. Have a great day!"
            if (m < SPARE_FOR_NOTICE) a.warnedLeave = true
            return say(r, now, Answer("You did it, ${r.name}! $end", Tone.HAPPY, resume = false))
        }
        val alive = if (skipped) "Okay, skipping that." else one("Nice work!", "Awesome!", "Way to go!", "Great job, ${r.name}!", "Yes! High five!")
        return step(r, "$alive " + if (missing.size == 1) "Last one" else "Next", now)
    }

    private fun say(r: Routine, now: LocalDateTime, answer: Answer): Answer {
        inFocus = r.id
        progress(r, now).spokeAt = now
        return answer
    }

    private fun rest(missing: List<RoutineStep>) = when (missing.size) {
        0 -> ""
        1 -> "One thing left: ${lower(missing[0])}. "
        2, 3 -> "Left: ${Phrases.list(missing.map(::lower))}. "
        else -> "Left: ${missing.take(2).joinToString(", ") { lower(it) }} and ${missing.size - 2} more. "
    }

    private fun minutes(r: Routine, now: LocalDateTime) = r.exits?.let { ((Duration.between(now.toLocalTime(), it).seconds + 59) / 60).toInt() }
    private fun weather(m: Int) = if (m == 1) "1 minute" else "$m minutes"
    private fun sentence(p: RoutineStep) = p.text.trim().trimEnd('.', '!').replaceFirstChar(Char::uppercase)
    private fun lower(p: RoutineStep) = p.text.trim().trimEnd('.', '!').let { if (it.startsWith("I ") || it.startsWith("I'") || it.take(2).all(Char::isUpperCase)) it else it.replaceFirstChar(Char::lowercase) }
    private fun one(vararg s: String) = s[luck.nextInt(s.size)]

    private fun persist() = storage.persist(
        unknown +
            routines.map { r ->
                line("routine1", r.id, r.person, r.name, r.days.map { it.value }.sorted().joinToString(""), r.starts, r.exits, r.calls, r.steps.joinToString("\n") { (if (it.check) "!" else "-") + it.text }, r.changedAt, r.onlyOn)
            } +
            listOfNotNull(dayOff?.let { line("dayoff1", it.from, it.back) }) +
            progresses.filterValues { it.started }.map { (id, a) ->
                line("day1", id, a.day, a.doneItems.entries.joinToString("\n") { "${it.value} ${it.key}" }, a.doubts.joinToString("\n"), a.counted.joinToString("\n"))
            },
    )

    private fun line(vararg c: Any?) = c.joinToString("\t") { URLEncoder.encode(it?.toString().orEmpty(), "UTF-8") }
    private fun String.lines() = split("\n").filter { it.isNotBlank() }

    companion object {
        private const val YES = "^(?:yes|yeah|yep|yup|sure|uh huh|i did|of course|all done|ready|finished|done)\\b"
        internal const val UNDO = "undo(?: (?:it|that|this))?|(?:put|take) (?:it|that) back"
        private const val SKIP = "skip(?: (?:it|that|this|this one|that one|this step|that step))?"
        /** Waits a moment before speaking: someone just passing is not called, and a mix-up of people corrects itself. */
        val STOPPED: Duration = Duration.ofSeconds(2)
        val VANISHED: Duration = Duration.ofMillis(2_500)
        /** Time away that looks like having gone to do the step. */
        val LEFT: Duration = Duration.ofSeconds(45)
        val RETURN_WAIT: Duration = Duration.ofSeconds(90)
        val SHORTEST_WAIT: Duration = Duration.ofMinutes(2)
        val LONGEST_WAIT: Duration = Duration.ofMinutes(6)
        const val SPARE_FOR_NOTICE = 4
        private const val NO_TIME = Int.MAX_VALUE
        val LEFT_FROM_AFAR: Duration = Duration.ofMinutes(5)
    }
}

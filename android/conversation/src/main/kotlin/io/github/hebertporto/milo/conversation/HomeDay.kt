package io.github.hebertporto.milo.conversation

import java.net.URLDecoder
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Someone in the family calendar. [ALL] is the whole household. */
data class Resident(val id: String, val name: String, val color: String, val adult: Boolean)

/** What to do with what is past its deadline. */
enum class Later { /** Remind later. */ REMEMBERS, /** Only says it was not checked, without telling anyone to do it. */ JUST_SAYS, /** No longer makes sense. */ FORGETS }

/** A task from the site: the rule, not each day's turn. */
data class Arranged(
    val id: String, val who: String, val title: String,
    /** What he says, in the middle of the sentence: "it's time for breakfast." */
    val speech: String,
    val clockTime: LocalTime?, /** After this he no longer calls. */ val until: LocalTime?,
    val days: Set<DayOfWeek>, /** Only valid on this date, instead of [days]. */ val date: LocalDate? = null,
    val later: Later = Later.REMEMBERS, /** Tell an adult if it was not done. */ val count: Boolean = false,
    val skipsDaysOff: Boolean = false, /** Calls even with him asleep. */ val wakes: Boolean = false,
    val changedAt: Instant? = null,
)

data class Limits(val calls: Int = 2, val interval: Long = 3, val lateReminders: Int = 2, val sleeps: LocalTime = LocalTime.of(20, 0), val wakes: LocalTime = LocalTime.of(6, 40))

/** The calendar as the Mac mini sent it. The phone keeps a copy and carries on alone without a network. */
data class Calendar(val residents: List<Resident>, val tasks: List<Arranged>, val daysOff: List<DayOff> = emptyList(), val limits: Limits = Limits())

/** One line of the record. The [id] is born here: sending twice does not count twice. */
data class Fact(val id: String, val moment: String, val day: LocalDate, val task: String, val who: String, val what: String, val by: String, val note: String = "")

/** What the Mac mini knows about one of today's tasks: it may have been marked on the site. */
data class Known(val calls: List<LocalTime>, val doneAt: LocalDateTime?)

data class TaskButton(val id: String, val title: String, val name: String, val color: String, val line: String, val done: Boolean)
data class PersonSign(val id: String, val name: String, val color: String, val howMany: Int)
/** What the screen shows of the day. Buttons and signs never appear together. */
data class DayPanel(val buttons: List<TaskButton> = emptyList(), val more: Int = 0, val title: String? = null, val signals: List<PersonSign> = emptyList())

/**
 * The family's day on the phone: when to call, when to remind later and when to be quiet. Only arithmetic with the clock, no AI, and everything
 * with the time coming from outside, so a whole morning can be tested in an instant. Whoever speaks, draws and uses the network stays outside.
 */
class HomeDay(private val storage: Store, private val log: (String) -> Unit = {}, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    private enum class State { OPEN, DONE, MISSED }
    private class Turn(var state: State) {
        val calls = mutableListOf<LocalTime>()
        var doneAt: LocalDateTime? = null
        /** Why he could not call. */
        var blocked: String? = null
    }
    /** Today's late reminders for one person. */
    private class Late { var morning = false; var afternoon = false; var last: LocalDateTime? = null }

    var calendar: Calendar? = null
        private set
    private var day: LocalDate = LocalDate.MIN
    private var since: LocalDateTime? = null
    private val times = LinkedHashMap<String, Turn>()
    private val lateReminders = HashMap<String, Late>()
    /** What was already told to an adult. */
    private val counted = mutableSetOf<String>()
    private val queue = LinkedHashMap<String, Fact>()

    /** Done just now: the button stays a few seconds, to undo. */
    private val recent = HashMap<String, LocalDateTime>()
    /** Someone's list, opened on screen by a late reminder or by the corner sign. */
    private var opened: Pair<String, LocalDateTime>? = null
    /** The last call's tasks, for a "done" with nothing else. */
    private var cited: Pair<List<String>, LocalDateTime>? = null
    private var lastByVoice: Pair<String, LocalDateTime>? = null

    init {
        for (l in storage.read()) runCatching {
            val c = l.split("\t").map { URLDecoder.decode(it, "UTF-8") }
            when (c[0]) {
                "since" -> since = LocalDateTime.parse(c[1])
                "day" -> day = LocalDate.parse(c[1])
                "turn" -> times[c[1]] = Turn(State.valueOf(c[2])).apply { c[3].split(",").filter { it.isNotEmpty() }.mapTo(calls, LocalTime::parse); doneAt = c[4].ifEmpty { null }?.let(LocalDateTime::parse) }
                "late" -> lateReminders[c[1]] = Late().apply { morning = c[2].toBoolean(); afternoon = c[3].toBoolean(); last = c[4].ifEmpty { null }?.let(LocalDateTime::parse) }
                "counted" -> counted += c[1]
                "fact" -> queue[c[1]] = Fact(c[1], c[2], LocalDate.parse(c[3]), c[4], c[5], c[6], c[7], c[8])
            }
        }
    }

    private fun persist() {
        fun line(vararg v: Any?) = v.joinToString("\t") { URLEncoder.encode(it?.toString().orEmpty(), "UTF-8") }
        val everything = listOfNotNull(since?.let { line("since", it) }, line("day", day)) +
            times.map { (id, v) -> line("turn", id, v.state, v.calls.joinToString(","), v.doneAt) } +
            lateReminders.map { (id, t) -> line("late", id, t.morning, t.afternoon, t.last) } + counted.map { line("counted", it) } +
            queue.values.map { line("fact", it.id, it.moment, it.day, it.task, it.who, it.what, it.by, it.note) }
        // Without saving, he goes on with what is in memory: silencing the morning because of the disk would be worse.
        try { storage.persist(everything) } catch (e: java.io.IOException) { log("the day was not saved: ${e.javaClass.simpleName}") }
    }

    // ---- Calendar

    /** The saved copy, when the app opens. */
    fun open(a: Calendar) { calendar = a }

    /**
     * The new calendar, with what the Mac mini already knows of today. What the phone has not managed to report yet is worth more than what it says.
     */
    fun receive(a: Calendar, day: LocalDate, known: Map<String, Known>, now: LocalDateTime) {
        rotate(now)
        calendar = a
        if (since == null) since = now
        if (day == this.day) for ((id, s) in known) {
            if (queue.values.any { it.task == id && it.day == day }) continue
            val v = times[id]
            if (s.doneAt != null && v?.state != State.DONE) (v ?: updated(id)).run { state = State.DONE; doneAt = s.doneAt }
            else if (s.doneAt == null && v?.state == State.DONE) uncheck(id, now)
            if (s.calls.size > (times[id]?.calls?.size ?: 0)) (times[id] ?: updated(id)).calls.run { clear(); addAll(s.calls) }
        }
        persist()
    }

    /** What is left to report to the Mac mini, oldest to newest. */
    fun toSend(until: Int = 40): List<Fact> = queue.values.take(until)
    fun sent(ids: Collection<String>) { if (queue.keys.removeAll(ids.toSet())) persist() }

    private fun record(r: Arranged, what: String, by: String, now: LocalDateTime, note: String = "") {
        val f = Fact(UUID.randomUUID().toString(), now.atZone(zone()).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), now.toLocalDate(), r.id, r.who, what, by, note)
        queue[f.id] = f
        // Weeks without the Mac mini: keeps the newest.
        while (queue.size > LARGEST_QUEUE) queue.remove(queue.keys.first())
    }

    private fun rotate(now: LocalDateTime) {
        if (now.toLocalDate() == day) return
        day = now.toLocalDate()
        times.clear(); lateReminders.clear(); counted.clear(); recent.clear(); opened = null; cited = null; lastByVoice = null
        persist()
    }

    private fun updated(id: String) = Turn(State.OPEN).also { times[id] = it }
    private fun Arranged.validOn(d: LocalDate) = if (date != null) date == d else d.dayOfWeek in days && !(skipsDaysOff && calendar!!.daysOff.any { d in it })
    private fun sleeps(h: LocalTime) = calendar!!.limits.run { if (sleeps > wakes) h >= sleeps || h < wakes else h >= sleeps && h < wakes }
    private fun today() = calendar?.tasks.orEmpty().filter { it.validOn(day) }
    private fun resident(id: String) = calendar!!.residents.find { it.id == id } ?: Resident(id, if (id == ALL) "Everyone" else "Someone", "#d9e3e6", true)
    private fun rule(id: String) = calendar?.tasks?.find { it.id == id }
    private fun Arranged.start() = day.atTime(clockTime)
    private fun Arranged.end() = maxOf(until ?: LocalTime.MAX, clockTime!!.plusMinutes(1).takeIf { it > clockTime } ?: LocalTime.MAX).let(day::atTime)
    private fun state(r: Arranged) = times[r.id]?.state
    /** Created or changed after its time, or from before the phone knew the calendar: starts the next day. */
    private fun Arranged.arrivedLate() = listOfNotNull(changedAt?.atZone(zone())?.toLocalDateTime(), since).any { it > start() }

    // ---- Calling on time

    /**
     * Moves with the clock. Call always, a few times per second: only returns something when it is time to speak, and the line counts as said.
     * @param blocker why he cannot speak now, or null if he can.
     */
    fun walk(now: LocalDateTime, blocker: String? = null): Answer? {
        if (calendar == null) return null
        rotate(now)
        val l = calendar!!.limits
        val list = today().filter { it.clockTime != null }
        val call = mutableListOf<Arranged>()
        var changed = false
        for (r in list) {
            var v = times[r.id]
            if (now < r.start()) continue
            if (v == null) {
                if (r.arrivedLate() && now >= r.end()) continue
                val passed = now >= r.end().plus(BUTTON_GRACE)
                val slept = sleeps(r.clockTime!!) && !r.wakes
                v = updated(r.id); changed = true
                if (slept || passed) {
                    v.state = State.MISSED
                    record(r, "mute", "milo", now, if (slept) "he sleeps at that time" else "the app was not running")
                    log("task without a call: ${if (slept) "time to sleep" else "app closed"}")
                    continue
                }
            }
            if (v.state != State.OPEN) continue
            // After the deadline he goes quiet. The button stays a few more minutes.
            if (now >= r.end().plus(BUTTON_GRACE)) {
                v.state = State.MISSED; changed = true
                if (v.calls.isEmpty()) record(r, "mute", "milo", now, v.blocked ?: "the app was not running")
                log("task without an answer: time ran out, ${v.calls.size} calls")
                continue
            }
            val lastSeen = v.calls.lastOrNull()?.let(day::atTime)
            if (now >= r.end() || v.calls.size >= l.calls || now < r.start().plusMinutes(l.interval * v.calls.size) || lastSeen != null && now < lastSeen.plusMinutes(l.interval)) continue
            // Does not repeat if the same person is about to be called: the next call mentions what was left.
            if (lastSeen != null && list.any { it.id != r.id && it.who == r.who && it.start() > now && it.start() <= now.plus(SOON) && state(it) != State.DONE && (!sleeps(it.clockTime!!) || it.wakes) }) continue
            if (blocker != null) { v.blocked = blocker; continue }
            call += r
        }
        if (call.isEmpty()) { if (changed) persist(); return null }
        val firstOne = call.all { times[it.id]!!.calls.isEmpty() }
        val speech = sentence(call, firstOne)
        val h = now.toLocalTime().withNano(0)
        for (r in call) { times[r.id]!!.calls += h; record(r, "called", "milo", now) }
        for (r in list) if (r !in call && state(r) == State.OPEN && call.any { it.who == r.who }) { times[r.id]!!.calls += h; record(r, "mentioned", "milo", now) }
        cited = call.map { it.id } to now
        opened = null
        persist()
        log("called: ${call.size} task(s), ${if (firstOne) "first time" else "again"}")
        return Answer(speech, if (firstOne) Tone.NORMAL else Tone.WORRIED, attentive = true, personal = true)
    }

    /** Someone just called by name already got the day's hello. */
    fun currentCalls(): List<Resident> = cited?.first.orEmpty().mapNotNull(::rule).map { resident(it.who) }.distinct()

    private fun sentence(call: List<Arranged>, firstOne: Boolean): String {
        val by = call.groupBy { it.who }
        fun text(who: String): String {
            val leftover = today().filter { it.who == who && it.clockTime != null && state(it) == State.OPEN && it !in call }
            return by.getValue(who).joinToString(" And ") { it.speech } + when { leftover.size > 2 -> " And ${leftover.size} more are still open."; leftover.isNotEmpty() -> " Still open: ${Phrases.list(leftover.map(::low))}."; else -> "" }
        }
        fun name(who: String) = if (who == ALL) "everyone" else resident(who).name
        val alone = by.keys.singleOrNull() ?: return by.keys.joinToString(" ") { "${uppercase(name(it))}, ${text(it)}" }
        return when {
            alone == ALL -> "Hey everyone, ${text(alone)}"
            firstOne -> "Hey ${name(alone)}, are you there? ${uppercase(text(alone))}"
            else -> "${name(alone)}, me again. ${uppercase(text(alone))}"
        }
    }
    private fun low(r: Arranged) = r.title.replaceFirstChar(Char::lowercase)
    private fun uppercase(s: String) = s.replaceFirstChar(Char::uppercase)

    // ---- Reminding later

    /** What is left of the day for this person and still counts. What belongs to the whole home stays with the adults. */
    private fun stayed(who: String): List<Arranged> = today().filter { r ->
        (r.who == who || r.who == ALL && resident(who).adult) && if (r.clockTime != null) state(r) == State.MISSED && r.later != Later.FORGETS else state(r) != State.DONE
    }

    /**
     * The camera recognized someone: what to remind, or nothing. The answer counts as said. Once in the morning and once after noon, at most.
     * @param name as in the face enrollment. The calendar has its own numbers, and the name links the two.
     * @param isPersonal it is fine to mention what belongs only to this person.
     */
    fun remember(name: String, isPersonal: Boolean, withHello: Boolean, now: LocalDateTime): Answer? {
        if (calendar == null) return null
        rotate(now)
        val who = calendar!!.residents.find { it.id != ALL && it.name.simple() == name.simple() } ?: return null
        if (!isPersonal || sleeps(now.toLocalTime()) || times.values.any { it.state == State.OPEN }) return null
        val hers = stayed(who.id)
        val ofOthers = if (!who.adult) emptyList() else today().filter { it.count && it.who != who.id && it.who != ALL && it.clockTime != null && state(it) == State.MISSED && it.id !in counted }
        val t = lateReminders.getOrPut(who.id) { Late() }
        val morning = now.hour < 12
        val end = hers.maxOfOrNull { if (it.clockTime != null) it.end() else LocalDateTime.MIN }
        val can = end != null && now >= (if (end == LocalDateTime.MIN) end else end.plus(WAIT)) && !(if (morning) t.morning else t.afternoon) &&
            listOf(t.morning, t.afternoon).count { it } < calendar!!.limits.lateReminders && t.last?.let { now < it.plus(BETWEEN) } != true
        if (!can && ofOthers.isEmpty()) return null
        val speak = if (can) hers.filter { it.later != Later.JUST_SAYS || it.clockTime == null } else emptyList()
        val say = if (can) hers - speak.toSet() else emptyList()
        val text = listOfNotNull(
            when { speak.size > 3 -> "you still have ${speak.size} things to finish today."; speak.isNotEmpty() -> "don't forget, still open today: ${Phrases.list(speak.map(::low))}."; else -> null },
            say.takeIf { it.isNotEmpty() }?.let { "${uppercase(Phrases.list(it.map(::low)))} ${if (it.size == 1) "was" else "were"} not checked today." },
            ofOthers.takeIf { it.isNotEmpty() }?.groupBy { it.who }?.map { (q, l) -> "${resident(q).name}: ${Phrases.list(l.map(::low))} ${if (l.size == 1) "was" else "were"} not checked today." }?.joinToString(" "),
        ).joinToString(" ")
        if (can) {
            if (morning) t.morning = true else t.afternoon = true
            t.last = now
            hers.forEach { record(it, "nudged", "milo", now) }
            opened = who.id to now.plus(LIST_ON_SCREEN)
            cited = hers.map { it.id } to now
        }
        ofOthers.forEach { counted += it.id }
        persist()
        log("reminded later: ${hers.size} pending, ${ofOthers.size} for someone else")
        return Answer((if (withHello) "${Phrases.greeting(now.toLocalTime())}, ${who.name}! ${uppercase(text)}" else "${who.name}, $text"), Tone.NORMAL, resume = can && speak.isNotEmpty(), attentive = true, personal = true)
    }

    // ---- Completing

    /** The tap on the button: completes, or undoes what was already done. */
    fun tap(id: String, now: LocalDateTime): Answer? {
        val r = rule(id) ?: return null
        rotate(now)
        opened = opened?.let { it.first to now.plus(LIST_ON_SCREEN) }
        if (state(r) == State.DONE) { uncheck(id, now); record(r, "undone", "screen", now); persist(); return null }
        return complete(listOf(r), "screen", now)
    }

    private fun complete(whichOnes: List<Arranged>, by: String, now: LocalDateTime): Answer {
        for (r in whichOnes) {
            (times[r.id] ?: updated(r.id)).run { state = State.DONE; doneAt = now }
            recent[r.id] = now.plus(UNDO)
            record(r, "done", by, now)
        }
        cited = cited?.let { (ids, q) -> (ids - whichOnes.map { it.id }.toSet()) to q }
        persist()
        log("done: ${whichOnes.size}, $by")
        val who = whichOnes.map { it.who }.distinct().singleOrNull()
        val leftover = today().any { state(it) == State.OPEN } || opened?.let { stayed(it.first).isNotEmpty() } == true
        return Answer(if (!leftover) "That's everything. Great job!" else if (who == null || who == ALL) "Nice!" else "Nice, ${resident(who).name}!", Tone.HAPPY, resume = false, personal = true)
    }

    private fun uncheck(id: String, now: LocalDateTime) {
        val r = rule(id); val v = times[id] ?: return
        recent.remove(id)
        v.doneAt = null
        // Marked before its time: waits for it again.
        if (r?.clockTime == null || now < r.start()) times.remove(id)
        else v.state = if (now >= r.end().plus(BUTTON_GRACE)) State.MISSED else State.OPEN
    }

    /** The corner sign: shows the person's list for a few seconds. */
    fun show(who: String, now: LocalDateTime) { opened = who to now.plus(LIST_ON_SCREEN) }

    /** There is a task at this time: it is day, even if he should still be asleep. */
    fun counts(now: LocalDateTime): Boolean = calendar != null && now.toLocalDate() == day && today().any {
        it.clockTime != null && (!sleeps(it.clockTime) || it.wakes) && state(it) != State.DONE && state(it) != State.MISSED && now >= it.start() && now < it.end().plus(BUTTON_GRACE)
    }

    /** The next time he needs the screen on. */
    fun nextTime(now: LocalDateTime): LocalDateTime? = calendar?.let { a ->
        (0L..7L).firstNotNullOfOrNull { n ->
            val d = now.toLocalDate().plusDays(n)
            a.tasks.filter { it.validOn(d) && it.clockTime != null && (!sleeps(it.clockTime) || it.wakes) && !(d == day && state(it) == State.DONE) }.map { d.atTime(it.clockTime) }.filter { it > now }.minOrNull()
        }
    }

    // ---- Screen

    fun panel(now: LocalDateTime): DayPanel {
        if (calendar == null || now.toLocalDate() != day) return DayPanel()
        val list = today()
        val openTasks = list.filter { state(it) == State.OPEN && it.clockTime != null }
        val alive = (openTasks + list.filter { r -> state(r) == State.DONE && recent[r.id]?.let { now < it } == true }).toMutableList()
        var title: String? = null
        opened?.takeIf { now < it.second && openTasks.isEmpty() }?.let { (who, _) ->
            stayed(who).forEach { if (it !in alive) alive += it }
            if (alive.isNotEmpty()) title = "${resident(who).name}, still open today"
        }
        if (alive.isEmpty()) return DayPanel(signals = if (sleeps(now.toLocalTime())) emptyList() else calendar!!.residents.mapNotNull { m ->
            val n = if (m.id == ALL) 0 else stayed(m.id).count { it.who == m.id }
            (if (m.id == ALL) today().count { it.who == ALL && (if (it.clockTime != null) state(it) == State.MISSED && it.later != Later.FORGETS else state(it) != State.DONE) } else n).takeIf { it > 0 }?.let { PersonSign(m.id, m.name, m.color, it) }
        })
        // One from each person first, the youngest in front; then the rest.
        val order = alive.sortedByDescending { it.clockTime ?: LocalTime.MIN }
        val firsts = order.distinctBy { it.who }.sortedBy { r -> calendar!!.residents.indexOfFirst { it.id == r.who } }
        val all = firsts + (order - firsts.toSet())
        return DayPanel(all.take(ON_SCREEN).map { r ->
            val m = resident(r.who); val e = state(r)
            val line = when { e == State.DONE -> "Done"; r.clockTime == null -> "Any time today"; e == State.MISSED -> if (r.later == Later.JUST_SAYS) "Not checked" else "From ${clock(r.clockTime)}"; else -> clock(r.clockTime) }
            TaskButton(r.id, r.title, m.name, m.color, line, e == State.DONE)
        }, (all.size - ON_SCREEN).coerceAtLeast(0), title)
    }
    private fun clock(h: LocalTime) = "%d:%02d".format((h.hour + 11) % 12 + 1, h.minute)

    // ---- Voice

    /**
     * What they said, if it is about a calendar task. Null: not from here.
     * @param withStranger there is someone he does not know: only the "done" of whoever was just called counts.
     */
    internal fun listen(spoken: String, request: Request, now: LocalDateTime, withStranger: Boolean = false): Answer? {
        if (calendar == null || now.toLocalDate() != day) return null
        val awaiting = cited?.takeIf { now < it.second.plus(ANSWER) }?.first.orEmpty().mapNotNull(::rule).filter { state(it) != State.DONE }
        if (request == Request.Undo) lastByVoice?.takeIf { now < it.second.plus(ANSWER) }?.let { (id, _) ->
            lastByVoice = null
            uncheck(id, now); rule(id)?.let { record(it, "undone", "voice", now) }; persist()
            return Answer("Okay, I put it back.", resume = false, personal = true)
        }
        if (awaiting.isNotEmpty()) {
            if (request == Request.Complete(null) || English.exactly(spoken, YES)) return if (awaiting.size == 1) byVoice(awaiting, now)
                else Answer("Great! Tap each one on my screen, so I get it right.", Tone.HAPPY, resume = false, personal = true).also { show(awaiting[0].who, now) }
            if (English.exactly(spoken, NOT)) { cited = null; return Answer("Okay!", resume = false, personal = true) }
        }
        return (request as? Request.Complete)?.target?.takeUnless { withStranger }?.let { whoDid(it, now) }
    }

    /** "I brushed my teeth": searches among today's that are not done yet. */
    internal fun whoDid(what: String, now: LocalDateTime): Answer? {
        if (calendar == null || now.toLocalDate() != day) return null
        val matched = today().filter { state(it) != State.DONE && Words.lineOf(what, it.title) }
        val r = matched.singleOrNull() ?: matched.filter { state(it) == State.OPEN }.let { l ->
            if (l.isEmpty() && matched.isEmpty()) return null
            l.singleOrNull() ?: return Answer("Great! Who did it? Tap the name on my screen.", Tone.HAPPY, resume = false, personal = true).also { matched.firstOrNull()?.let { show(it.who, now) } }
        }
        return byVoice(listOf(r), now)
    }

    private fun byVoice(whichOnes: List<Arranged>, now: LocalDateTime) = complete(whichOnes, "voice", now).also { lastByVoice = whichOnes.last().id to now }

    /** The calendar in full, for the model to answer what is left. */
    fun count(now: LocalDateTime, d: LocalDate = now.toLocalDate()): String? {
        if (calendar == null) return null
        val l = calendar!!.tasks.filter { it.validOn(d) }.sortedBy { it.clockTime ?: LocalTime.MAX }.ifEmpty { return null }
        return "Family calendar for ${if (d == now.toLocalDate()) "today" else Phrases.day(d, now.toLocalDate())}: " + l.joinToString("; ") { r ->
            "${resident(r.who).name}: ${r.title}" + r.clockTime?.let { " at ${Phrases.clockTime(it)}" }.orEmpty() + if (d == day && state(r) == State.DONE) ", done" else if (d == day && state(r) == State.MISSED) ", not done yet" else ""
        } + "."
    }

    /** What is left today, for him to say. */
    internal fun missingToday(now: LocalDateTime): String? {
        if (calendar == null || now.toLocalDate() != day) return null
        val l = today().filter { state(it) != State.DONE && !(state(it) == State.MISSED && it.later == Later.FORGETS) }.sortedBy { it.clockTime ?: LocalTime.MAX }
        if (l.isEmpty()) return if (today().isEmpty()) null else "Everything on today's family calendar is done."
        return "On today's family calendar: " + l.take(6).joinToString("; ") { r -> "${resident(r.who).name}, ${low(r)}" + r.clockTime?.let { " at ${Phrases.clockTime(it)}" }.orEmpty() } + (if (l.size > 6) "; and ${l.size - 6} more" else "") + "."
    }

    /** The day as it is, to check over the cable. Without names or titles. */
    fun summary(now: LocalDateTime): String {
        val a = calendar ?: return "calendar: not received yet"
        rotate(now)
        return "calendar: ${a.tasks.size} tasks, ${today().size} today, ${State.entries.joinToString { e -> "${e.name.lowercase()} ${times.values.count { it.state == e }}" }}, ${queue.size} facts to send, next ${nextTime(now) ?: "none"}"
    }

    companion object {
        const val ALL = "all"
        private const val ON_SCREEN = 3
        private const val LARGEST_QUEUE = 1_000
        /** The button continues after the deadline. */
        private val BUTTON_GRACE = Duration.ofMinutes(5)
        private val SOON = Duration.ofMinutes(10)
        /** Someone leaving home does not want to hear what was left. */
        private val WAIT = Duration.ofMinutes(30)
        private val BETWEEN = Duration.ofHours(1)
        private val UNDO = Duration.ofSeconds(5)
        private val LIST_ON_SCREEN = Duration.ofSeconds(22)
        private val ANSWER = Duration.ofMinutes(3)
        private const val YES = "(?:yes|yeah|yep|yup|sure|of course|okay|ok)(?: (?:i did|it is|it's done|done|i'm done|all done))?|i did|done|all done|finished"
        private const val NOT = "(?:no|nope|not yet|almost|later|in a (?:minute|second)|one (?:minute|second)|wait|i'm going|i am going|i'm coming)(?: (?:not yet|wait))?"
    }
}

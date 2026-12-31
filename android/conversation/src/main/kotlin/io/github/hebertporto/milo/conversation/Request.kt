package io.github.hebertporto.milo.conversation

enum class Period { OVERDUE, TODAY, TOMORROW, WEEK, EVERYTHING }

/** What the person meant. */
sealed interface Request {
    data class Create(val text: String, val toward: String?, val moment: When, val kind: Kind = Kind.TASK) : Request
    data class ShowList(val period: Period) : Request
    data class DoneTasks(val period: Period) : Request
    /** Without a target: "done". */
    data class Complete(val target: String?) : Request
    data class Cancel(val target: String?) : Request
    /** Just a day or a time, as an answer to "when?". */
    data class Date(val moment: When) : Request
    data class Buy(val items: List<String>) : Request
    data object ShoppingList : Request
    /** Empty: bought everything. */
    data class Bought(val items: String) : Request
    data object Undo : Request
    data object WhatTime : Request
    data object WhatDay : Request
    data object Hello : Request
    data object AllGood : Request
    data object WhoIs : Request
    data object Help : Request
    /** A question about the phone itself. */
    data class AboutItself(val topic: Topic) : Request
    data object Joke : Request
    data object Affection : Request
    data object Thanks : Request
    data object Goodbye : Request
    data object Not : Request
    /** "Do you speak Portuguese?" */
    data object OtherLanguage : Request
    /** English, but outside what he knows today. */
    data object Question : Request
    /** Another language, noise or a stray sentence. */
    data object NotUnderstood : Request
}

internal fun re(pattern: String) = Regex(pattern, setOf(RegexOption.IGNORE_CASE))

/** Compares words without accents or case. */
internal fun String.simple() = java.text.Normalizer.normalize(lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

/** Text from which what was already understood is removed bit by bit. */
internal class Leftover(var text: String) {
    fun remove(r: Regex): MatchResult? {
        val m = r.find(text) ?: return null
        text = text.removeRange(m.range.first, m.range.last + 1).let { it.take(m.range.first) + " " + it.drop(m.range.first) }.replace(Regex("\\s+"), " ").trim()
        return m
    }
}

/** Joins a loose day and time into a single date. */
internal class BuildsWhen(private val now: java.time.LocalDateTime) {
    enum class Part { MORNING, AFTERNOON, NIGHT }
    var date: java.time.LocalDate? = null
    var recurrence: Recurrence? = null
    var part: Part? = null
    private var clockTime: Int? = null
    private var minute = 0
    private var exact = false

    /** [exact]: the person said am or pm, or used 24 hours. */
    fun mark(h: Int, m: Int, exact: Boolean): Boolean {
        if (h !in 0..23 || m !in 0..59) return false
        clockTime = h; minute = m; this.exact = exact || h > 12 || h == 0
        return true
    }

    fun fromNow(minutes: Long): When {
        val target = now.plusMinutes(minutes)
        return When(target.toLocalDate(), target.toLocalTime().withNano(0))
    }

    fun close(): When {
        var h = clockTime
        val today = now.toLocalDate()
        if (h != null && !exact) {
            h = when {
                part == Part.MORNING -> if (h == 12) 0 else h
                part != null -> if (h < 12) h + 12 else h
                // Nobody books the dentist at 3 in the morning.
                h in 1..6 -> h + 12
                h in 7..11 && (date == null || date == today) && recurrence == null && java.time.LocalTime.of(h, minute) <= now.toLocalTime() -> h + 12
                else -> h
            }
        }
        val moment = h?.let { java.time.LocalTime.of(it, minute) } ?: when (part) {
            Part.MORNING -> java.time.LocalTime.of(9, 0)
            Part.AFTERNOON -> java.time.LocalTime.of(15, 0)
            Part.NIGHT -> java.time.LocalTime.of(19, 0)
            null -> null
        }
        val passed = moment != null && moment <= now.toLocalTime()
        val r = recurrence
        val day = date ?: when {
            r != null -> today.minusDays(1).let(r::nextDate).let { if (it == today && passed) r.nextDate(today) else it }
            moment != null -> if (passed) today.plusDays(1) else today
            else -> null
        }
        return When(day, moment, r)
    }
}

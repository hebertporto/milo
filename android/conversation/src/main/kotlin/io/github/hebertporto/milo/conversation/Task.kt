package io.github.hebertporto.milo.conversation

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** How often a task comes back. */
sealed interface Recurrence {
    fun nextDate(after: LocalDate): LocalDate

    data object Daily : Recurrence {
        override fun nextDate(after: LocalDate): LocalDate = after.plusDays(1)
    }

    data class Weekly(val day: DayOfWeek) : Recurrence {
        override fun nextDate(after: LocalDate): LocalDate = after.next(day)
    }

    data class Monthly(val day: Int) : Recurrence {
        override fun nextDate(after: LocalDate): LocalDate {
            val inThis = after.onDay(day)
            return if (inThis > after) inThis else after.withDayOfMonth(1).plusMonths(1).onDay(day)
        }
    }
}

/** Always after today: on a Friday, "Friday" is next week's. */
internal fun LocalDate.next(d: DayOfWeek): LocalDate = plusDays(((d.value - dayOfWeek.value + 6) % 7 + 1).toLong())

/** The 31st in a short month becomes the last day of the month. */
internal fun LocalDate.onDay(day: Int): LocalDate = withDayOfMonth(day.coerceIn(1, lengthOfMonth()))

data class When(val date: LocalDate? = null, val clockTime: LocalTime? = null, val recurrence: Recurrence? = null) {
    val empty get() = date == null && clockTime == null && recurrence == null
}

/** Timers and alarms end by themselves on ringing; a task waits for someone to say it was done. */
enum class Kind { TASK, TIMER, ALARM_CLOCK, /** A shopping list item. */ PURCHASE }

data class Task(
    val id: String,
    val text: String,
    val createdAt: LocalDateTime,
    /** Who it is for, as said ("mom", "Mia"). Null: the home's. */
    val toward: String? = null,
    val moment: When = When(),
    val kind: Kind = Kind.TASK,
    val completedAt: LocalDateTime? = null,
    val canceledAt: LocalDateTime? = null,
    val notified: Boolean = false,
    /** For syncing later: the newest change wins. */
    val changedAt: Instant? = null,
) {
    val opened get() = completedAt == null && canceledAt == null

    /** What is written, with who it is for: this is where what was said is searched. */
    val written get() = "$text ${toward.orEmpty()}"

    fun overdue(now: LocalDateTime): Boolean {
        val date = moment.date ?: return false
        return if (moment.clockTime == null) date < now.toLocalDate() else date.atTime(moment.clockTime) < now
    }
}

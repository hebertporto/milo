package io.github.hebertporto.milo.conversation

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/** How Milo talks about days, times and tasks. */
internal object Phrases {
    fun greeting(h: LocalTime): String = when (h.hour) { in 5..11 -> "Good morning"; in 12..17 -> "Good afternoon"; else -> "Good evening" }

    fun clockTime(h: LocalTime): String = when {
        h.minute == 0 && h.hour == 12 -> "noon"
        else -> "${(h.hour + 11) % 12 + 1}:%02d ${if (h.hour < 12) "AM" else "PM"}".format(h.minute)
    }

    fun day(d: LocalDate, today: LocalDate): String = when (today.until(d, java.time.temporal.ChronoUnit.DAYS)) {
        -1L -> "yesterday"
        0L -> "today"
        1L -> "tomorrow"
        in 2..6 -> "on ${week(d)}"
        7L -> "next ${week(d)}, ${month(d)} ${d.dayOfMonth}"
        else -> "on ${month(d)} ${d.dayOfMonth}"
    }

    fun week(d: LocalDate): String = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)
    fun month(d: LocalDate): String = d.month.getDisplayName(TextStyle.FULL, Locale.US)

    fun moment(q: When, today: LocalDate): String {
        val clockAt = q.clockTime?.let { " at ${clockTime(it)}" }.orEmpty()
        return when (val r = q.recurrence) {
            null -> q.date?.let { day(it, today) + clockAt }.orEmpty()
            Recurrence.Daily -> "every day$clockAt"
            is Recurrence.Weekly -> "every ${r.day.getDisplayName(TextStyle.FULL, Locale.US)}$clockAt"
            is Recurrence.Monthly -> "every month on day ${r.day}$clockAt"
        }
    }

    /** The speaker says "my dog"; the one answering says "your dog". */
    fun forYou(s: String): String = s.replace(re("\\b(?:my|me|i|mine|our|us|myself)\\b")) {
        when (it.value.lowercase()) { "my", "our" -> "your"; "mine" -> "yours"; "myself" -> "yourself"; else -> "you" }
    }

    fun name(t: Task): String = (t.toward?.let { "${it.replaceFirstChar(Char::uppercase)}: " }.orEmpty()) + forYou(t.text)

    /** For the screen: short and with the deadline. */
    fun line(t: Task, now: LocalDateTime): String {
        val q = moment(t.moment, now.toLocalDate())
        val deadline = when {
            q.isEmpty() -> ""
            t.overdue(now) -> " · overdue"
            else -> " · ${q.removePrefix("on ")}"
        }
        return name(t).replaceFirstChar(Char::uppercase) + deadline
    }

    fun list(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        else -> items.dropLast(1).joinToString(", ") + " and " + items.last()
    }

    fun weather(seconds: Long): String {
        fun un(n: Long, s: String) = if (n == 1L) "1 $s" else "$n ${s}s"
        return listOfNotNull(
            (seconds / 3600).takeIf { it > 0 }?.let { un(it, "hour") },
            (seconds % 3600 / 60).takeIf { it > 0 }?.let { un(it, "minute") },
            (seconds % 60).takeIf { it > 0 }?.let { un(it, "second") },
        ).joinToString(" and ")
    }

    val jokes = listOf(
        "Why did the robot go on vacation? To recharge its batteries!",
        "What do you call a sleeping dinosaur? A dino-snore!",
        "Why was six afraid of seven? Because seven, eight, nine!",
        "What kind of music do robots love? Heavy metal!",
        "Why did the cookie go to the doctor? Because it felt crumbly!",
        "What do you get when you cross a snowman and a vampire? Frostbite!",
        "Why can't your nose be twelve inches long? Because then it would be a foot!",
        "What did the zero say to the eight? Nice belt!",
        "Why did the banana go to the doctor? It was not peeling well!",
        "What do you call a bear with no teeth? A gummy bear!",
        "How do you make an octopus laugh? With ten tickles!",
        "Why did the bicycle fall over? It was two tired!",
        "What do elves learn in school? The elf-abet!",
        "What do you call cheese that is not yours? Nacho cheese!",
        "Why do bees have sticky hair? Because they use honeycombs!",
        "How does the ocean say hello? It waves!",
        "What is a robot's favorite snack? Computer chips!",
        "Why did the math book look sad? It had too many problems!",
        "What has ears but cannot hear? A cornfield!",
        "Where do cows go for fun? To the moo-vies!",
    )
}

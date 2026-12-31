package br.casa.robo.conversa

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/** How Milo talks about days, times and tasks. */
internal object Falas {
    fun saudacao(h: LocalTime): String = when (h.hour) { in 5..11 -> "Good morning"; in 12..17 -> "Good afternoon"; else -> "Good evening" }

    fun hora(h: LocalTime): String = when {
        h.minute == 0 && h.hour == 12 -> "noon"
        else -> "${(h.hour + 11) % 12 + 1}:%02d ${if (h.hour < 12) "AM" else "PM"}".format(h.minute)
    }

    fun dia(d: LocalDate, hoje: LocalDate): String = when (hoje.until(d, java.time.temporal.ChronoUnit.DAYS)) {
        -1L -> "yesterday"
        0L -> "today"
        1L -> "tomorrow"
        in 2..6 -> "on ${semana(d)}"
        7L -> "next ${semana(d)}, ${mes(d)} ${d.dayOfMonth}"
        else -> "on ${mes(d)} ${d.dayOfMonth}"
    }

    fun semana(d: LocalDate): String = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)
    fun mes(d: LocalDate): String = d.month.getDisplayName(TextStyle.FULL, Locale.US)

    fun quando(q: Quando, hoje: LocalDate): String {
        val as_ = q.hora?.let { " at ${hora(it)}" }.orEmpty()
        return when (val r = q.repeticao) {
            null -> q.data?.let { dia(it, hoje) + as_ }.orEmpty()
            Repeticao.Diaria -> "every day$as_"
            is Repeticao.Semanal -> "every ${r.dia.getDisplayName(TextStyle.FULL, Locale.US)}$as_"
            is Repeticao.Mensal -> "every month on day ${r.dia}$as_"
        }
    }

    /** The speaker says "my dog"; the one answering says "your dog". */
    fun paraVoce(s: String): String = s.replace(re("\\b(?:my|me|i|mine|our|us|myself)\\b")) {
        when (it.value.lowercase()) { "my", "our" -> "your"; "mine" -> "yours"; "myself" -> "yourself"; else -> "you" }
    }

    fun nome(t: Tarefa): String = (t.para?.let { "${it.replaceFirstChar(Char::uppercase)}: " }.orEmpty()) + paraVoce(t.texto)

    /** For the screen: short and with the deadline. */
    fun linha(t: Tarefa, agora: LocalDateTime): String {
        val q = quando(t.quando, agora.toLocalDate())
        val prazo = when {
            q.isEmpty() -> ""
            t.atrasada(agora) -> " · overdue"
            else -> " · ${q.removePrefix("on ")}"
        }
        return nome(t).replaceFirstChar(Char::uppercase) + prazo
    }

    fun lista(itens: List<String>): String = when (itens.size) {
        0 -> ""
        1 -> itens[0]
        else -> itens.dropLast(1).joinToString(", ") + " and " + itens.last()
    }

    fun tempo(segundos: Long): String {
        fun un(n: Long, s: String) = if (n == 1L) "1 $s" else "$n ${s}s"
        return listOfNotNull(
            (segundos / 3600).takeIf { it > 0 }?.let { un(it, "hour") },
            (segundos % 3600 / 60).takeIf { it > 0 }?.let { un(it, "minute") },
            (segundos % 60).takeIf { it > 0 }?.let { un(it, "second") },
        ).joinToString(" and ")
    }

    val piadas = listOf(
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

package br.casa.robo.conversa

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** How often a task comes back. */
sealed interface Repeticao {
    fun proxima(depoisDe: LocalDate): LocalDate

    data object Diaria : Repeticao {
        override fun proxima(depoisDe: LocalDate): LocalDate = depoisDe.plusDays(1)
    }

    data class Semanal(val dia: DayOfWeek) : Repeticao {
        override fun proxima(depoisDe: LocalDate): LocalDate = depoisDe.proximo(dia)
    }

    data class Mensal(val dia: Int) : Repeticao {
        override fun proxima(depoisDe: LocalDate): LocalDate {
            val neste = depoisDe.noDia(dia)
            return if (neste > depoisDe) neste else depoisDe.withDayOfMonth(1).plusMonths(1).noDia(dia)
        }
    }
}

/** Always after today: on a Friday, "Friday" is next week's. */
internal fun LocalDate.proximo(d: DayOfWeek): LocalDate = plusDays(((d.value - dayOfWeek.value + 6) % 7 + 1).toLong())

/** The 31st in a short month becomes the last day of the month. */
internal fun LocalDate.noDia(dia: Int): LocalDate = withDayOfMonth(dia.coerceIn(1, lengthOfMonth()))

data class Quando(val data: LocalDate? = null, val hora: LocalTime? = null, val repeticao: Repeticao? = null) {
    val vazio get() = data == null && hora == null && repeticao == null
}

/** Timers and alarms end by themselves on ringing; a task waits for someone to say it was done. */
enum class Tipo { TAREFA, TIMER, DESPERTADOR, /** A shopping list item. */ COMPRA }

data class Tarefa(
    val id: String,
    val texto: String,
    val criadaEm: LocalDateTime,
    /** Who it is for, as said ("mom", "Ana"). Null: the home's. */
    val para: String? = null,
    val quando: Quando = Quando(),
    val tipo: Tipo = Tipo.TAREFA,
    val concluidaEm: LocalDateTime? = null,
    val canceladaEm: LocalDateTime? = null,
    val avisada: Boolean = false,
    /** For syncing later: the newest change wins. */
    val mudadaEm: Instant? = null,
) {
    val aberta get() = concluidaEm == null && canceladaEm == null

    /** What is written, with who it is for: this is where what was said is searched. */
    val escrito get() = "$texto ${para.orEmpty()}"

    fun atrasada(agora: LocalDateTime): Boolean {
        val data = quando.data ?: return false
        return if (quando.hora == null) data < agora.toLocalDate() else data.atTime(quando.hora) < agora
    }
}

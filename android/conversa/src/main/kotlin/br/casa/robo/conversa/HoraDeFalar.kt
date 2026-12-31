package br.casa.robo.conversa

import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.random.Random

/** How much he starts conversations. Routine, timers and what someone asked to be reminded of do not depend on this. */
enum class Ritmo(val texto: String, val explicacao: String) {
    NATURAL("Natural", "Hi, by name, when someone he knows comes by. Once a day for each person."),
    QUIETO("Quiet", "Only a smile, and the things you asked him to remember."),
}

/** Who the camera recognizes now. */
data class Visto(val id: String, val nome: String, val adulto: Boolean)

/** What he does on seeing someone. The [motivo] goes into the log, without a name. */
sealed interface Gesto {
    val motivo: String
    data class Falar(val resposta: Resposta, override val motivo: String) : Gesto
    /** Smiles and follows with his eyes, without voice. */
    data class Olhar(override val motivo: String) : Gesto
}

/**
 * Decides between speaking, only looking and staying quiet on seeing someone: first something pending for the person, and along with it the hello by name, which
 * each one hears once a day. With nothing pending, after the hello he stays quiet. Whoever he does not recognize hears nothing. The routine, timers and sleep are decided before, outside here.
 */
class HoraDeFalar(
    var ritmo: Ritmo = Ritmo.NATURAL,
    private val sorte: Random = Random.Default,
    /** When each person got the day's hello, so an update or an app restart does not repeat it. Only the person's number and the time. */
    private val guarda: Guarda? = null,
    /** What to remind this person, in front of the others, or nothing. The answer counts as said, with the hello included if it is the day's first. */
    private val lembrar: (Visto, outros: List<Visto>, comEstranho: Boolean, comOi: Boolean) -> Resposta? = { _, _, _, _ -> null },
) {
    private class Ficha(var desde: Long, var vistoEm: Long) {
        /** On this visit he already spoke, or already decided only to smile. */
        var falou = false; var sorriu = false
    }
    private val fichas = HashMap<String, Ficha>()
    private val ois = HashMap<String, LocalDateTime>().apply {
        guarda?.ler()?.forEach { l -> runCatching { put(l.substringBefore('\t'), LocalDateTime.parse(l.substringAfter('\t'))) } }
    }

    /**
     * Call always, even with nobody and even during a conversation, so he knows who is still there.
     * @param comEstranho there is a face he does not know: nothing personal aloud.
     * @param podeFalar if true, the answer counts as said.
     */
    fun ver(presentes: List<Visto>, comEstranho: Boolean, agoraMs: Long, quando: LocalDateTime, podeFalar: Boolean = true): Gesto? {
        for (p in presentes) {
            val f = fichas.getOrPut(p.id) { Ficha(agoraMs, agoraMs) }
            val fora = agoraMs - f.vistoEm
            if (fora >= VISITA_MS) { f.falou = false; f.sorriu = false }
            if (fora >= SUMIU_MS) f.desde = agoraMs
            f.vistoEm = agoraMs
        }
        if (!podeFalar) return null
        val aqui = presentes.filter { p -> ficha(p).run { vistoEm - desde } >= CHEGOU_MS }
        if (aqui.isEmpty()) return null

        for (p in aqui) lembrar(p, presentes - p, comEstranho, !ouviuOi(p.id, quando))?.let { r ->
            jaFalou(listOf(p.id)); cumprimentar(p.id, quando)
            return Gesto.Falar(r, "falou: algo pendente")
        }
        // The hello is for those arriving: whoever already talked to him on this visit does not get one in the middle of it.
        val chegaram = aqui.filter { !ficha(it).falou && !ficha(it).sorriu }.ifEmpty { return null }
        val novos = if (ritmo == Ritmo.QUIETO) emptyList() else chegaram.filterNot { ouviuOi(it.id, quando) }
        if (novos.isEmpty()) {
            chegaram.forEach { ficha(it).sorriu = true }
            return Gesto.Olhar("só olhou")
        }
        jaFalou(novos.map { it.id })
        novos.forEach { cumprimentar(it.id, quando) }
        return Gesto.Falar(Resposta(oi(novos, quando.toLocalTime()), Tom.FELIZ, continuar = false), "falou: oi")
    }

    /** He already spoke in front of these people for another reason, such as the routine or a conversation: no hello on this visit. Does not use up the day's hello. */
    fun jaFalou(ids: Collection<String>) = ids.forEach { fichas[it]?.falou = true }

    /** Uses up this person's hello of the day. True if they had not heard it yet. */
    fun cumprimentar(id: String, quando: LocalDateTime): Boolean {
        if (ouviuOi(id, quando)) return false
        ois[id] = quando
        guarda?.gravar(ois.filterValues { it > quando.minusDays(1) }.map { (i, d) -> "$i\t$d" })
        return true
    }

    private fun ouviuOi(id: String, quando: LocalDateTime) = ois[id]?.let { dia(it) == dia(quando) } == true
    /** Someone passing through the kitchen at half past midnight is still in the previous day. */
    private fun dia(d: LocalDateTime) = d.minusHours(DIA_COMECA).toLocalDate()

    /** Everyone counts as just arriving. The day's hello stays used up. */
    fun esquecer() = fichas.clear()

    private fun ficha(p: Visto) = fichas.getValue(p.id)

    private fun oi(quem: List<Visto>, h: LocalTime): String {
        val nome = Falas.lista(quem.map { it.nome })
        return listOf("${Falas.saudacao(h)}, $nome!", "Hi, $nome!", "Hey, $nome!", "Hello, $nome!").random(sorte)
    }

    companion object {
        /** Recognized for a moment: can already hear something that matters. People entering a room usually take it well. */
        const val CHEGOU_MS = 1_000L
        /** Gaps shorter than this are just the camera losing the face for an instant. */
        const val SUMIU_MS = 2_500L
        /** Away for less than this, it is the same visit. */
        const val VISITA_MS = 2 * 60_000L
        /** The time the day's hello comes back. */
        const val DIA_COMECA = 4L
    }
}

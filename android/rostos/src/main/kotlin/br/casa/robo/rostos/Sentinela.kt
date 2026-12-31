package br.casa.robo.rostos

import kotlin.math.hypot

/** Someone recognized. [chegouEm] only changes when the person disappears for some minutes and returns. */
data class Presente(val pessoa: Pessoa, val chegouEm: Long)

/** The single state the rest of the app consults. */
data class QuemEstaAqui(
    /** How many faces the camera sees now, recognized or not. */
    val rostos: Int = 0,
    val pessoas: List<Presente> = emptyList(),
    val desconhecidos: Int = 0,
    /** They look like family, but without certainty. It is time to ask who it is. */
    val emDuvida: Int = 0,
)

/** Where a face is in the image. Center and width go from 0 to 1, in image widths. */
data class Lugar(val x: Float, val y: Float, val largura: Float)

/** A face followed from image to image. */
class Trilha internal constructor(internal var lugar: Lugar, internal var vistoEm: Long) {
    internal val votos = ArrayDeque<Palpite>()
    internal var votouEm = Long.MIN_VALUE / 2
    /** The face jumped or vanished for an instant: it may be another person, so check soon. */
    internal var suspeita = false

    // To measure, at home, from how far and how fast he recognizes.
    val surgiuEm = vistoEm
    val larguraInicial = lugar.largura
    var larguraMaxima = lugar.largura
        internal set
    var reconhecidoEm: Long? = null
        internal set
    var larguraAoReconhecer: Float? = null
        internal set
    var notaMaxima = -1f
        internal set
    var comparacoes = 0
        internal set
    /** How many images of this face could not be compared, by reason. */
    val descartes = java.util.EnumMap<Descarte, Int>(Descarte::class.java)
    fun descartar(d: Descarte) { descartes[d] = (descartes[d] ?: 0) + 1 }
    /** The detector's lowest confidence that this is a face. Always low: perhaps it is an object. */
    var certezaDeRosto = 1f
        private set
    fun visto(certeza: Float) { certezaDeRosto = minOf(certezaDeRosto, certeza) }
    val sumiuEm get() = vistoEm
    var pessoa: Pessoa? = null
        internal set
    var conclusao: Certeza? = null
        internal set
}

/**
 * Joins the guesses of several images before stating who it is.
 * One bad image does not swap the person, and a face already recognized is only checked now and then.
 */
class Sentinela(private val aoSumir: (Trilha) -> Unit = {}) {
    private val trilhas = mutableListOf<Trilha>()
    private class Visita(var chegouEm: Long, var vistoEm: Long)
    private val visitas = HashMap<String, Visita>()

    /** Links each face in this image to the nearest face in the previous one. The answer follows the input order. */
    fun acompanhar(lugares: List<Lugar>, agoraMs: Long): List<Trilha> {
        limpar(agoraMs)
        val livres = trilhas.toMutableList()
        val pares = lugares.indices.flatMap { i -> livres.map { t -> Triple(i, t, hypot(lugares[i].x - t.lugar.x, lugares[i].y - t.lugar.y)) } }
            // Someone walking sideways at three meters covers the width of their own face in under two tenths of a second.
            .filter { (i, t, d) -> d < maxOf(lugares[i].largura, t.lugar.largura) * (PERTO + ANDA * (agoraMs - t.vistoEm) / 1000f).coerceAtMost(SALTO_MAX) }
            .sortedBy { it.third }
        val resposta = arrayOfNulls<Trilha>(lugares.size)
        for ((i, t, _) in pares) if (resposta[i] == null && t in livres) { resposta[i] = t; livres.remove(t) }
        return lugares.mapIndexed { i, l ->
            (resposta[i] ?: Trilha(l, agoraMs).also { trilhas += it }).also {
                if (agoraMs - it.vistoEm > PISCOU_MS || hypot(l.x - it.lugar.x, l.y - it.lugar.y) > PERTO * maxOf(l.largura, it.lugar.largura)) it.suspeita = true
                it.lugar = l; it.vistoEm = agoraMs
                it.larguraMaxima = maxOf(it.larguraMaxima, l.largura)
            }
        }
    }

    /** Comparing is expensive and heats up: whoever is recognized is only checked every few seconds. */
    fun precisaComparar(t: Trilha, agoraMs: Long) =
        t.suspeita || (t.pessoa != null && t.votos.lastOrNull()?.let { !confirma(it, t) } == true) ||
            agoraMs - t.votouEm >= if (t.conclusao == Certeza.CERTO) CONFERE_MS else if (t.conclusao != null) INSISTE_MS else 0

    private fun confirma(p: Palpite, t: Trilha) = p.certeza == Certeza.CERTO && p.pessoa?.id == t.pessoa?.id
    private fun contradiz(p: Palpite, t: Trilha) = p.certeza == Certeza.DESCONHECIDO || (p.certeza == Certeza.CERTO && p.pessoa?.id != t.pessoa?.id)

    fun votar(t: Trilha, p: Palpite, agoraMs: Long) {
        t.votouEm = agoraMs
        t.suspeita = false
        t.comparacoes++
        t.notaMaxima = maxOf(t.notaMaxima, p.nota)
        t.votos.addLast(p)
        if (t.votos.size > MEMORIA) t.votos.removeFirst()

        val certos = t.votos.filter { it.certeza == Certeza.CERTO }
        val candidato = certos.lastOrNull()?.pessoa
        if (t.pessoa != null) {
            // Three images against in a row undo it. Doubt weighs less, because the person may have turned their face,
            // but it does not last forever: it may be a sibling who took their place.
            fun ultimos(n: Int, teste: (Palpite) -> Boolean) = t.votos.size >= n && t.votos.takeLast(n).all(teste)
            if (!ultimos(PARA_AFIRMAR) { contradiz(it, t) } && !ultimos(PARA_LARGAR) { !confirma(it, t) }) return
            t.pessoa = null; t.conclusao = null
            t.votos.clear()
            return
        }
        val unanime = candidato != null && certos.count { it.pessoa?.id == candidato.id } >= PARA_AFIRMAR && certos.all { it.pessoa?.id == candidato.id }
        // Nobody is in two places: if there is already a face with this name, the second stays in doubt.
        val repetido = trilhas.any { it !== t && it.pessoa?.id == candidato?.id && it.pessoa != null && it.vistoEm == t.vistoEm }
        t.conclusao = when {
            unanime && !repetido -> {
                t.pessoa = candidato
                if (t.reconhecidoEm == null) { t.reconhecidoEm = agoraMs; t.larguraAoReconhecer = t.lugar.largura }
                Certeza.CERTO
            }
            t.votos.size < MEMORIA -> t.conclusao
            t.votos.count { it.certeza == Certeza.DESCONHECIDO } >= MEMORIA - 1 -> Certeza.DESCONHECIDO
            else -> Certeza.DUVIDA
        }
    }

    fun concluir(agoraMs: Long): QuemEstaAqui {
        limpar(agoraMs)
        val vivas = trilhas
        val presentes = vivas.mapNotNull { it.pessoa }.distinctBy { it.id }.map { p ->
            val v = visitas.getOrPut(p.id) { Visita(agoraMs, agoraMs) }
            if (agoraMs - v.vistoEm > SAIU_MS) v.chegouEm = agoraMs
            v.vistoEm = agoraMs
            Presente(p, v.chegouEm)
        }
        return QuemEstaAqui(
            rostos = vivas.size, pessoas = presentes,
            desconhecidos = vivas.count { it.conclusao == Certeza.DESCONHECIDO },
            emDuvida = vivas.count { it.conclusao == Certeza.DUVIDA },
        )
    }

    /** After changing the family, or with the camera off for a while, nobody stays recognized under the old enrollment. */
    fun esquecerRostos() { trilhas.forEach(aoSumir); trilhas.clear() }

    private fun limpar(agoraMs: Long) {
        val velhas = trilhas.filter { agoraMs - it.vistoEm > ESQUECE_MS }
        trilhas.removeAll(velhas)
        velhas.forEach(aoSumir)
    }

    companion object {
        const val PARA_AFIRMAR = 3
        const val PARA_LARGAR = 5
        const val MEMORIA = 8
        const val ESQUECE_MS = 1_800L
        /** In widths of the face itself: still, walking per second, and the maximum accepted between two images. */
        const val PERTO = 0.8f
        const val ANDA = 6f
        const val SALTO_MAX = 3f
        const val PISCOU_MS = 900L
        const val CONFERE_MS = 3_000L
        const val INSISTE_MS = 1_000L
        const val SAIU_MS = 2 * 60_000L
    }
}

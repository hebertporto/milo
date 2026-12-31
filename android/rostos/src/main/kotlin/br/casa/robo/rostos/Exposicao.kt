package br.casa.robo.rostos

import kotlin.math.pow

/**
 * Chooses how long each photo lasts and the camera's sensitivity.
 * The phone's automatic mode lengthens the photo and spares sensitivity, which blurs people walking. Here it is the opposite:
 * the photo is short, and only lengthens once sensitivity has gone up a lot.
 * The times are multiples of 1/120 s, so lamps on 60 Hz mains do not flicker in the image.
 */
class Exposicao(private val isoMin: Int, private val isoMax: Int, private val tempoMinNs: Long, tempoMaxNs: Long) {
    data class Ajuste(val tempoNs: Long, val iso: Int)

    private val degraus = listOf(CURTA to 800, CURTA * 2 to 1600, CURTA * 4 to isoMax)
        .filter { it.first <= tempoMaxNs }.ifEmpty { listOf(tempoMaxNs to isoMax) }
    /** Time times sensitivity: the amount of light the photo records. */
    private var luz: Double? = null

    /** Starts from what the automatic mode chose, so there is no jump in brightness. */
    fun comecar(tempoNs: Long, iso: Int): Ajuste { luz = tempoNs.toDouble() * iso; return repartir() }

    /** @param media average brightness of what matters in the image, from 0 to 255. Null if already good. */
    fun corrigir(media: Float): Ajuste? {
        val l = luz ?: return null
        if (media in ALVO - TOLERANCIA..ALVO + TOLERANCIA) return null
        // The image does not respond to light in a straight line; the power compensates, and the limit keeps it from oscillating.
        val fator = (ALVO.toDouble() / media.coerceAtLeast(4f)).pow(1.6).coerceIn(0.5, 2.0)
        val antes = repartir()
        val teto = degraus.last().let { it.first.toDouble() * minOf(it.second, isoMax) }
        luz = (l * fator).coerceIn(tempoMinNs.toDouble() * isoMin, teto)
        return repartir().takeIf { it != antes }
    }

    private fun repartir(): Ajuste {
        val l = luz!!
        for ((tempo, limite) in degraus) {
            val iso = l / tempo
            if (iso <= minOf(limite, isoMax)) return if (iso >= isoMin) Ajuste(tempo, iso.toInt())
            // Too much light even for the lowest sensitivity: then the photo gets even shorter.
            else Ajuste((l / isoMin).toLong().coerceAtLeast(tempoMinNs), isoMin)
        }
        return Ajuste(degraus.last().first, isoMax)
    }

    companion object {
        const val CURTA = 8_333_333L
        const val ALVO = 112f
        const val TOLERANCIA = 22f
    }
}

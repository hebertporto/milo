package br.casa.robo.olhos

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Computes the outline of the eye and pupil as two curves, the upper and the lower.
 * The eyelids deform the shape itself. That way no clipping is needed, which on Android 10 makes the edge jagged.
 *
 * Units: x from -1 to 1 across the eye's width, y from -1 (top) to 1 (bottom).
 */
class Contorno {
    /** Pairs x, y: first the top edge, left to right, then the bottom one coming back. */
    val pontos = FloatArray(LADO * 4)

    private var cima = 1f
    private var baixo = 1f
    private var inclinacao = 0f
    private var curva = 0f
    private var fecho = 0f
    private var fora = 1f

    /** @param fora 1 when the outer corner is on the right, -1 on the left. */
    fun preparar(o: QuadroDoOlho, curva: Float, fora: Float) {
        cima = o.palpebraCima; baixo = o.palpebraBaixo; inclinacao = o.inclinacao
        this.curva = curva; fecho = o.fechamento; this.fora = fora
    }

    fun bordaDeCima(x: Float): Float = borda(x, true)
    fun bordaDeBaixo(x: Float): Float = borda(x, false)

    private fun borda(x: Float, deCima: Boolean): Float {
        val forma = (1f - abs(x).pow(FORMA)).coerceAtLeast(0f).pow(1f / FORMA)
        val abreCima = cima - inclinacao * (0.5f + 0.5f * x * fora)
        // The two eyelids never cross: a slit always remains.
        val abreBaixo = max(baixo, -abreCima + 0.12f)
        val dobra = curva * (x * x - 0.33f)
        val aberta = (if (deCima) -forma * abreCima else forma * abreBaixo) + dobra
        val linha = LINHA_Y + LINHA_CURVA * (1f - x * x) - LINHA_CURVA * 0.6f
        val y = aberta + (linha - aberta) * fecho
        // Rounded ends and a minimum thickness: closed, the eye becomes a rounded stroke.
        // In the smile's arc the stroke thickens, so the ends do not get sharp.
        val traco = ESPESSURA + ARCO * ((0.3f - baixo) / 0.54f).coerceIn(0f, 1f) * (1f - fecho.coerceIn(0f, 1f))
        val raio = traco * 1.35f
        val ponta = ((abs(x) - (1f - raio)) / raio).coerceIn(0f, 1f)
        val esp = traco * sqrt(1f - ponta * ponta)
        return if (deCima) y - esp else y + esp
    }

    fun olho() {
        for (i in 0 until LADO) {
            val x = XS[i]
            por(i, x, bordaDeCima(x), bordaDeBaixo(x))
        }
    }

    /** An ellipse limited by the eyelids, for the pupil and the reflections. False if nothing visible is left. */
    fun elipse(cx: Float, cy: Float, rx: Float, ry: Float, folga: Float): Boolean {
        var maior = 0f
        for (i in 0 until LADO) {
            val u = XS[i]
            val x = (cx + u * rx).coerceIn(-1f, 1f)
            val h = ry * sqrt((1f - u * u).coerceAtLeast(0f))
            var a = max(cy - h, bordaDeCima(x) + folga)
            var b = min(cy + h, bordaDeBaixo(x) - folga)
            if (b < a) { val m = (a + b) / 2f; a = m; b = m }
            maior = max(maior, b - a)
            por(i, x, a, b)
        }
        return maior > 0.012f
    }

    /** True if the whole ellipse shows, with no eyelid over it. */
    fun cabe(cx: Float, cy: Float, rx: Float, ry: Float, folga: Float): Boolean {
        for (i in 0 until LADO step 4) {
            val u = XS[i]
            val x = (cx + u * rx).coerceIn(-1f, 1f)
            val h = ry * sqrt((1f - u * u).coerceAtLeast(0f))
            if (cy - h < bordaDeCima(x) + folga || cy + h > bordaDeBaixo(x) - folga) return false
        }
        return true
    }

    /** Free vertical space between the eyelids across a small ellipse, so it flattens without clipping. */
    fun topoLivre(cx: Float, rx: Float, folga: Float) =
        max(bordaDeCima(cx), max(bordaDeCima((cx - rx * 0.7f).coerceIn(-1f, 1f)), bordaDeCima((cx + rx * 0.7f).coerceIn(-1f, 1f)))) + folga

    fun fundoLivre(cx: Float, rx: Float, folga: Float) =
        min(bordaDeBaixo(cx), min(bordaDeBaixo((cx - rx * 0.7f).coerceIn(-1f, 1f)), bordaDeBaixo((cx + rx * 0.7f).coerceIn(-1f, 1f)))) - folga

    private fun por(i: Int, x: Float, a: Float, b: Float) {
        pontos[i * 2] = x; pontos[i * 2 + 1] = a
        val j = (2 * LADO - 1 - i) * 2
        pontos[j] = x; pontos[j + 1] = b
    }

    companion object {
        const val LADO = 49
        const val ESPESSURA = 0.055f
        private const val ARCO = 0.085f
        private const val FORMA = 2.7f
        private const val LINHA_Y = 0.30f
        private const val LINHA_CURVA = 0.16f
        /** Points closer together at the ends, where the curve is tighter. */
        private val XS = FloatArray(LADO) { -cos(PI * it / (LADO - 1)).toFloat() }
    }
}

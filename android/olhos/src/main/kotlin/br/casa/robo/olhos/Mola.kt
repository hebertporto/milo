package br.casa.robo.olhos

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A damped spring solved by the exact formula, not by frame-by-frame approximation.
 * The motion is the same at 30, 60 or 120 frames per second and a late frame does not destabilize it.
 *
 * @param frequencia how many oscillations per second it would make if free; higher is faster.
 * @param amortecimento 1 arrives without overshooting; below 1 it goes slightly past and comes back.
 */
class Mola(valor: Float, var frequencia: Float, var amortecimento: Float) {
    var valor = valor
        private set
    var velocidade = 0f
        private set
    var alvo = valor

    fun avancar(dt: Float, ritmo: Float = 1f) {
        if (dt <= 0f) return
        val w = 2.0 * PI * frequencia * ritmo
        val z = amortecimento.toDouble().coerceIn(0.05, 1.0)
        val x0 = (valor - alvo).toDouble()
        val v0 = velocidade.toDouble()
        val t = dt.toDouble()
        val queda = exp(-z * w * t)
        val x: Double
        val v: Double
        if (z > 0.999) {
            val b = v0 + w * x0
            x = (x0 + b * t) * queda
            v = (b - w * (x0 + b * t)) * queda
        } else {
            val wd = w * sqrt(1 - z * z)
            val b = (v0 + z * w * x0) / wd
            val c = cos(wd * t)
            val s = sin(wd * t)
            x = queda * (x0 * c + b * s)
            v = queda * ((b * wd - z * w * x0) * c - (x0 * wd + z * w * b) * s)
        }
        valor = (alvo + x).toFloat()
        velocidade = v.toFloat()
    }

    /** Only for the first frame. During the animation, change the [alvo]. */
    fun iniciarEm(v: Float) {
        valor = v; alvo = v; velocidade = 0f
    }
}

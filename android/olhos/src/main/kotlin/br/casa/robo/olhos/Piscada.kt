package br.casa.robo.olhos

import kotlin.math.pow
import kotlin.random.Random

/** A randomly drawn blink. Times are in seconds. */
class Piscada(
    val inicio: Double,
    val fecha: Float,
    val segura: Float,
    val abre: Float,
    val atrasoE: Float,
    val atrasoD: Float,
) {
    val duracao get() = fecha + segura + abre + maxOf(atrasoE, atrasoD)

    fun fechamentoE(agora: Double) = fechamento((agora - inicio).toFloat() - atrasoE)
    fun fechamentoD(agora: Double) = fechamento((agora - inicio).toFloat() - atrasoD)

    /** 0 open, 1 closed. Goes slightly below 0 at the end: the small overshoot when opening. */
    fun fechamento(t: Float): Float = when {
        t <= 0f -> 0f
        t < fecha -> (t / fecha).pow(1.9f) // the eyelid falls, accelerating
        t < fecha + segura -> 1f
        t < fecha + segura + abre -> 1f - abrirComExcesso((t - fecha - segura) / abre)
        else -> 0f
    }

    private fun abrirComExcesso(x: Float): Float {
        // Leaves rest without a jerk, overshoots by about 5% and settles.
        val u = x.pow(1.35f) - 1f
        return 1f + (EXCESSO + 1f) * u * u * u + EXCESSO * u * u
    }

    companion object {
        private const val EXCESSO = 1.15f

        fun sortear(inicio: Double, r: Random): Piscada {
            val atraso = r.entre(0.010f, 0.020f)
            val esquerdoAtrasa = r.nextBoolean()
            return Piscada(
                inicio,
                fecha = r.entre(0.070f, 0.100f),
                segura = 0.030f,
                abre = r.entre(0.160f, 0.240f),
                atrasoE = if (esquerdoAtrasa) atraso else 0f,
                atrasoD = if (esquerdoAtrasa) 0f else atraso,
            )
        }
    }
}

internal fun Random.entre(a: Float, b: Float) = a + nextFloat() * (b - a)

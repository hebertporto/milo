package io.github.hebertporto.milo.eyes

import kotlin.math.pow
import kotlin.random.Random

/** A randomly drawn blink. Times are in seconds. */
class Blink(
    val start: Double,
    val closes: Float,
    val holds: Float,
    val opens: Float,
    val delayL: Float,
    val delayR: Float,
) {
    val duration get() = closes + holds + opens + maxOf(delayL, delayR)

    fun closingL(now: Double) = closing((now - start).toFloat() - delayL)
    fun closingR(now: Double) = closing((now - start).toFloat() - delayR)

    /** 0 open, 1 closed. Goes slightly below 0 at the end: the small overshoot when opening. */
    fun closing(t: Float): Float = when {
        t <= 0f -> 0f
        t < closes -> (t / closes).pow(1.9f) // the eyelid falls, accelerating
        t < closes + holds -> 1f
        t < closes + holds + opens -> 1f - openWithOverflow((t - closes - holds) / opens)
        else -> 0f
    }

    private fun openWithOverflow(x: Float): Float {
        // Leaves rest without a jerk, overshoots by about 5% and settles.
        val u = x.pow(1.35f) - 1f
        return 1f + (OVERFLOW + 1f) * u * u * u + OVERFLOW * u * u
    }

    companion object {
        private const val OVERFLOW = 1.15f

        fun draw(start: Double, r: Random): Blink {
            val delay = r.between(0.010f, 0.020f)
            val leftLags = r.nextBoolean()
            return Blink(
                start,
                closes = r.between(0.070f, 0.100f),
                holds = 0.030f,
                opens = r.between(0.160f, 0.240f),
                delayL = if (leftLags) delay else 0f,
                delayR = if (leftLags) 0f else delay,
            )
        }
    }
}

internal fun Random.between(a: Float, b: Float) = a + nextFloat() * (b - a)

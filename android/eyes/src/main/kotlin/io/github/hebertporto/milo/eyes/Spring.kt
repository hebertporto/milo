package io.github.hebertporto.milo.eyes

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A damped spring solved by the exact formula, not by frame-by-frame approximation.
 * The motion is the same at 30, 60 or 120 frames per second and a late frame does not destabilize it.
 *
 * @param frequency how many oscillations per second it would make if free; higher is faster.
 * @param damping 1 arrives without overshooting; below 1 it goes slightly past and comes back.
 */
class Spring(value: Float, var frequency: Float, var damping: Float) {
    var value = value
        private set
    var speed = 0f
        private set
    var target = value

    fun advance(dt: Float, rhythm: Float = 1f) {
        if (dt <= 0f) return
        val w = 2.0 * PI * frequency * rhythm
        val z = damping.toDouble().coerceIn(0.05, 1.0)
        val x0 = (value - target).toDouble()
        val v0 = speed.toDouble()
        val t = dt.toDouble()
        val drop = exp(-z * w * t)
        val x: Double
        val v: Double
        if (z > 0.999) {
            val b = v0 + w * x0
            x = (x0 + b * t) * drop
            v = (b - w * (x0 + b * t)) * drop
        } else {
            val wd = w * sqrt(1 - z * z)
            val b = (v0 + z * w * x0) / wd
            val c = cos(wd * t)
            val s = sin(wd * t)
            x = drop * (x0 * c + b * s)
            v = drop * ((b * wd - z * w * x0) * c - (x0 * wd + z * w * b) * s)
        }
        value = (target + x).toFloat()
        speed = v.toFloat()
    }

    /** Only for the first frame. During the animation, change the [target]. */
    fun startIn(v: Float) {
        value = v; target = v; speed = 0f
    }
}

package io.github.hebertporto.milo.eyes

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
class Outline {
    /** Pairs x, y: first the top edge, left to right, then the bottom one coming back. */
    val points = FloatArray(SIDE * 4)

    private var top = 1f
    private var low = 1f
    private var tilt = 0f
    private var curve = 0f
    private var closure = 0f
    private var outside = 1f

    /** @param outside 1 when the outer corner is on the right, -1 on the left. */
    fun prepare(o: EyeFrame, curve: Float, outside: Float) {
        top = o.upperLid; low = o.lowerLid; tilt = o.tilt
        this.curve = curve; closure = o.closing; this.outside = outside
    }

    fun upperEdge(x: Float): Float = edge(x, true)
    fun lowerEdge(x: Float): Float = edge(x, false)

    private fun edge(x: Float, fromTop: Boolean): Float {
        val form = (1f - abs(x).pow(FORM)).coerceAtLeast(0f).pow(1f / FORM)
        val openUpper = top - tilt * (0.5f + 0.5f * x * outside)
        // The two eyelids never cross: a slit always remains.
        val openLower = max(low, -openUpper + 0.12f)
        val bend = curve * (x * x - 0.33f)
        val opened = (if (fromTop) -form * openUpper else form * openLower) + bend
        val line = LINE_Y + SHORT_LINE * (1f - x * x) - SHORT_LINE * 0.6f
        val y = opened + (line - opened) * closure
        // Rounded ends and a minimum thickness: closed, the eye becomes a rounded stroke.
        // In the smile's arc the stroke thickens, so the ends do not get sharp.
        val stroke = THICKNESS + ARC * ((0.3f - low) / 0.54f).coerceIn(0f, 1f) * (1f - closure.coerceIn(0f, 1f))
        val radius = stroke * 1.35f
        val tip = ((abs(x) - (1f - radius)) / radius).coerceIn(0f, 1f)
        val lineWidth = stroke * sqrt(1f - tip * tip)
        return if (fromTop) y - lineWidth else y + lineWidth
    }

    fun eye() {
        for (i in 0 until SIDE) {
            val x = XS[i]
            by(i, x, upperEdge(x), lowerEdge(x))
        }
    }

    /** An ellipse limited by the eyelids, for the pupil and the reflections. False if nothing visible is left. */
    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float, slack: Float): Boolean {
        var largest = 0f
        for (i in 0 until SIDE) {
            val u = XS[i]
            val x = (cx + u * rx).coerceIn(-1f, 1f)
            val h = ry * sqrt((1f - u * u).coerceAtLeast(0f))
            var a = max(cy - h, upperEdge(x) + slack)
            var b = min(cy + h, lowerEdge(x) - slack)
            if (b < a) { val m = (a + b) / 2f; a = m; b = m }
            largest = max(largest, b - a)
            by(i, x, a, b)
        }
        return largest > 0.012f
    }

    /** True if the whole ellipse shows, with no eyelid over it. */
    fun fits(cx: Float, cy: Float, rx: Float, ry: Float, slack: Float): Boolean {
        for (i in 0 until SIDE step 4) {
            val u = XS[i]
            val x = (cx + u * rx).coerceIn(-1f, 1f)
            val h = ry * sqrt((1f - u * u).coerceAtLeast(0f))
            if (cy - h < upperEdge(x) + slack || cy + h > lowerEdge(x) - slack) return false
        }
        return true
    }

    /** Free vertical space between the eyelids across a small ellipse, so it flattens without clipping. */
    fun freeTop(cx: Float, rx: Float, slack: Float) =
        max(upperEdge(cx), max(upperEdge((cx - rx * 0.7f).coerceIn(-1f, 1f)), upperEdge((cx + rx * 0.7f).coerceIn(-1f, 1f)))) + slack

    fun freeBottom(cx: Float, rx: Float, slack: Float) =
        min(lowerEdge(cx), min(lowerEdge((cx - rx * 0.7f).coerceIn(-1f, 1f)), lowerEdge((cx + rx * 0.7f).coerceIn(-1f, 1f)))) - slack

    private fun by(i: Int, x: Float, a: Float, b: Float) {
        points[i * 2] = x; points[i * 2 + 1] = a
        val j = (2 * SIDE - 1 - i) * 2
        points[j] = x; points[j + 1] = b
    }

    companion object {
        const val SIDE = 49
        const val THICKNESS = 0.055f
        private const val ARC = 0.085f
        private const val FORM = 2.7f
        private const val LINE_Y = 0.30f
        private const val SHORT_LINE = 0.16f
        /** Points closer together at the ends, where the curve is tighter. */
        private val XS = FloatArray(SIDE) { -cos(PI * it / (SIDE - 1)).toFloat() }
    }
}

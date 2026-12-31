package io.github.hebertporto.milo

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import io.github.hebertporto.milo.eyes.Outline
import io.github.hebertporto.milo.eyes.Frame
import io.github.hebertporto.milo.eyes.EyeFrame
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Draws a [Frame]. Everything is created once and reused: nothing is allocated during the animation,
 * so the garbage collector does not steal frames. Uses only operations Android 10's GPU does well,
 * without blur and without clipping.
 */
class FacePainter {
    private val outline = Outline()
    private val filePath = Path()
    private val mouth = FloatArray(MOUTH_POINTS * 4)

    /** The hairline stroke changes the path the GPU takes and keeps small shapes from vanishing. */
    private val mouthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE; strokeWidth = 0.5f; strokeJoin = Paint.Join.ROUND
    }
    private val litEye = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val pupil = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(3, 8, 16) }
    private val reflection = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val halo = Paint(Paint.DITHER_FLAG)
    private var gradientColor = 0

    /** @param free how far down the free space goes. The face moves up to fit above it. */
    /** @param docking 0: centered. 1: smaller, at the top and to the left, to make room for the tasks.
     * @param rotation how many degrees the head turned toward the list. */
    fun draw(c: Canvas, width: Float, height: Float, q: Frame, free: Float = height, docking: Float = 0f, rotation: Float = 0f) {
        rotate(rotation)
        // The face fits any screen: the size comes from the real space, never from the phone model.
        // In portrait, the width is the limit.
        val u = min(width, height / 1.5f) * (1f - (1f - DOCKED_SIZE) * docking)
        fun between(a: Float, b: Float) = a + (b - a) * docking
        // Slow drift to spare the AMOLED screen. In portrait, there is more room to move vertically.
        val cx = between(width / 2f, width * 14f / 360f + u * 0.44f) + q.wanderX * u * 0.010f + q.faceX * u * 0.030f
        val center = height * CENTER_Y + (q.wanderY * 0.045f + q.drift * 0.075f) * u
        val cy = between(min(center, free - u * BELOW_CENTER), width * 38f / 360f + u * (0.42f + q.wanderY * 0.012f)) + q.faceY * u * between(0.075f, 0.03f) + (q.height - q.breath * 0.35f) * u

        c.save()
        c.translate(cx, cy)
        c.rotate(q.rotationDeg + rotation * 0.22f)
        val breathes = 1f + q.breath
        c.scale(breathes, breathes)

        val color = mix(q)
        prepareGradients(color)
        eye(c, u, -1f, q.left, q, color)
        eye(c, u, 1f, q.rightSide, q, color)
        mouth(c, u, q, color, docking)
        c.restore()
    }

    private fun eye(c: Canvas, u: Float, side: Float, o: EyeFrame, q: Frame, color: Int) {
        // The eye on the side being looked at grows a little, as on a turning head.
        val near = 1f + 0.05f * q.faceX * side
        val closure = max(0f, o.closing)
        val i = if (side < 0f) 0 else 1
        val rx = u * RADIUS_X * o.size * near * eyeWidth[i] * (1f + 0.13f * closure)
        val ry = u * RADIUS_Y * o.size * near * eyeHeight[i]

        c.save()
        c.translate(u * eyePlace[i] + q.lookX * u * 0.012f, u * EYES_Y + q.lookY * u * 0.026f)

        // The halo follows the lit part: it flattens when the eye closes and rises with the smile's arc.
        val middle = (o.lowerLid - o.upperLid) / 2f
        val openness = ((o.lowerLid + o.upperLid) / 2f).coerceIn(0f, 1.1f)
        val light = (q.brightness * (1f - 0.45f * closure) * 92f).toInt().coerceIn(0, 255)
        halo.alpha = light
        c.save()
        c.translate(0f, ry * (middle + (0.3f - middle) * closure))
        c.scale(rx * 2.0f, ry * (0.85f + 0.9f * openness * (1f - closure)))
        c.drawCircle(0f, 0f, 1f, halo)
        c.restore()

        c.scale(rx, ry)
        outline.prepare(o, q.curve, side)
        outline.eye()
        trace(outline.points); c.drawPath(filePath, litEye)

        if (q.pupil > 0.02f) {
            val ratio = rx / ry
            val pr = 0.56f * q.pupil
            val px = q.lookX * 0.40f
            val py = q.lookY * 0.34f + 0.02f
            val pry = pr * ratio * 1.22f
            val slack = Outline.THICKNESS * 1.3f
            val whole = outline.fits(px, py, pr, pry, slack)
            if (whole || outline.ellipse(px, py, pr, pry, slack)) {
                // A ready-made ellipse is lighter than a path; the path only comes in when the eyelid cuts the pupil.
                if (whole) c.drawOval(px - pr, py - pry, px + pr, py + pry, pupil)
                else { trace(outline.points); c.drawPath(filePath, pupil) }
                // The reflections move less than the pupil: that is what gives the impression of glass.
                val brightness = (q.brightness * 235f).toInt().coerceIn(0, 245)
                point(c, px * 0.72f - pr * 0.34f, py * 0.72f - pr * ratio * 0.52f, pr * 0.30f, ratio, brightness)
                point(c, px * 0.72f + pr * 0.36f, py * 0.72f + pr * ratio * 0.50f, pr * 0.14f, ratio, brightness * 6 / 10)
            }
        }
        c.restore()
    }

    private val eyePlace = floatArrayOf(-SPACING, SPACING)
    private val eyeWidth = floatArrayOf(1f, 1f)
    private val eyeHeight = floatArrayOf(1f, 1f)
    private var mouthTurn = 1f
    private var mouthOffset = 0f

    /** Each eye sits on a sphere, and the viewer is close: when turning, the one moving away shrinks and narrows. */
    private fun rotate(rotation: Float) {
        val t = Math.toRadians(rotation.toDouble())
        val a = asin(SPACING.toDouble() / SPHERE)
        fun near(q: Double) = 1.0 / (DISTANCE - SPHERE * cos(q))
        val middle = SPHERE * (sin(a + t) + sin(t - a)) / 2
        for (i in 0..1) {
            val q = (if (i == 0) -a else a) + t
            val p = near(q) / near(a)
            eyePlace[i] = (SPHERE * sin(q) - middle).toFloat()
            eyeWidth[i] = ((1 + (cos(q) / cos(a) - 1) * 0.65) * p).toFloat()
            eyeHeight[i] = p.toFloat()
        }
        mouthTurn = cos(t).toFloat(); mouthOffset = (0.05 * sin(t)).toFloat()
    }

    private fun point(c: Canvas, x: Float, y: Float, r: Float, ratio: Float, alpha: Int) {
        // Drawn as an ellipse, never as a path: on the S9+ a small path, new every frame, sometimes disappears.
        val slack = Outline.THICKNESS * 1.8f
        val a = max(y - r * ratio, outline.freeTop(x, r, slack))
        val b = min(y + r * ratio, outline.freeBottom(x, r, slack))
        if (b - a < 0.012f) return
        reflection.alpha = alpha
        c.drawOval(x - r, a, x + r, b, reflection)
    }

    private fun mouth(c: Canvas, u: Float, q: Frame, color: Int, docking: Float) {
        val half = u * 0.125f * q.mouthWidth * mouthTurn
        val lineWidth = u * 0.0125f
        val opens = u * 0.105f * q.mouthOpening
        val curve = u * 0.062f * q.mouthCurve
        val smile = q.mouthCurve.coerceIn(0f, 1f)
        c.save()
        c.translate(q.lookX * u * 0.012f + u * mouthOffset, u * (MOUTH_Y - 0.02f * docking) + q.lookY * u * 0.008f)
        for (i in 0 until MOUTH_POINTS) {
            val x = MOUTH_XS[i]
            val middle = curve * (1f - x * x) - curve * 0.5f + q.mouthTilt * u * 0.05f * x
            // Smiling, it opens only downward. Serious, it opens in an "O".
            val span = opens * ((1f - x * x) * smile + sqrt((1f - x * x).coerceAtLeast(0f)) * (1f - smile))
            val px = x * half
            // Rounded ends, with a radius equal to the thickness.
            val tip = ((abs(px) - (half - lineWidth)) / lineWidth).coerceIn(0f, 1f)
            val e = lineWidth * sqrt(1f - tip * tip)
            mouth[i * 2] = px; mouth[i * 2 + 1] = middle - span * 0.75f * (1f - smile) - e
            val j = (2 * MOUTH_POINTS - 1 - i) * 2
            mouth[j] = px; mouth[j + 1] = middle + span + e
        }
        mouthPaint.color = color
        mouthPaint.alpha = (150f + 90f * (q.brightness - 0.3f)).toInt().coerceIn(120, 235)
        trace(mouth); c.drawPath(filePath, mouthPaint)
        c.restore()
    }

    private fun trace(p: FloatArray) {
        filePath.rewind()
        // Curves through the midpoints: the edge stays smooth up close, without straight stretches.
        val n = p.size
        filePath.moveTo((p[n - 2] + p[0]) / 2f, (p[n - 1] + p[1]) / 2f)
        var i = 0
        while (i < n) {
            val j = if (i + 2 < n) i + 2 else 0
            filePath.quadTo(p[i], p[i + 1], (p[i] + p[j]) / 2f, (p[i + 1] + p[j + 1]) / 2f)
            i += 2
        }
        filePath.close()
    }

    private fun mix(q: Frame): Int {
        val k = (0.42f + 0.58f * q.brightness).coerceIn(0f, 1f)
        val white = ((q.brightness - 1f) * 0.5f).coerceIn(0f, 0.15f)
        fun channel(v: Float) = ((v + (1f - v) * white) * k * 255f).toInt().coerceIn(0, 255)
        return Color.rgb(channel(q.r), channel(q.g), channel(q.b))
    }

    /** The gradients are only rebuilt when the color really changes, in steps the eye does not see. */
    private fun prepareGradients(color: Int) {
        val c = color and 0xFFFCFCFC.toInt()
        if (c == gradientColor) return
        gradientColor = c
        fun a(alpha: Int) = Color.argb(alpha, Color.red(c), Color.green(c), Color.blue(c))
        halo.shader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(a(255), a(150), a(58), a(14), a(0)), floatArrayOf(0f, 0.38f, 0.64f, 0.86f, 1f), Shader.TileMode.CLAMP,
        )
        // Light from above and shadow below give the eye volume.
        litEye.shader = LinearGradient(
            0f, -1f, 0f, 1f,
            intArrayOf(merge(c, Color.WHITE, 0.41f), c, c, merge(c, Color.rgb(0, 10, 40), 0.37f)),
            floatArrayOf(0f, 0.42f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
    }

    private fun merge(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    companion object {
        /** The size of the face and the turn of the head with tasks on screen. */
        const val DOCKED_SIZE = 0.74f
        const val TURN = 35f
        private const val SPHERE = 0.55
        private const val DISTANCE = 1.45
        private const val RADIUS_X = 0.183f
        private const val RADIUS_Y = 0.285f
        private const val SPACING = 0.232f
        private const val EYES_Y = -0.10f
        private const val MOUTH_Y = 0.39f
        /** A little above the middle, where you expect to find someone's eyes. */
        private const val CENTER_Y = 0.445f
        /** From the center to below the mouth, with room for it to open and for the face to look down. */
        private const val BELOW_CENTER = 0.60f
        private const val MOUTH_POINTS = 33
        private val MOUTH_XS = FloatArray(MOUTH_POINTS) { -cos(Math.PI * it / (MOUTH_POINTS - 1)).toFloat() }
    }
}

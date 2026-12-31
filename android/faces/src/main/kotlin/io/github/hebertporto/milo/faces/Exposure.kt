package io.github.hebertporto.milo.faces

import kotlin.math.pow

/**
 * Chooses how long each photo lasts and the camera's sensitivity.
 * The phone's automatic mode lengthens the photo and spares sensitivity, which blurs people walking. Here it is the opposite:
 * the photo is short, and only lengthens once sensitivity has gone up a lot.
 * The times are multiples of 1/120 s, so lamps on 60 Hz mains do not flicker in the image.
 */
class Exposure(private val isoMin: Int, private val isoMax: Int, private val minTimeNs: Long, maxTimeNs: Long) {
    data class Setting(val timeNs: Long, val iso: Int)

    private val steps = listOf(SHORT to 800, SHORT * 2 to 1600, SHORT * 4 to isoMax)
        .filter { it.first <= maxTimeNs }.ifEmpty { listOf(maxTimeNs to isoMax) }
    /** Time times sensitivity: the amount of light the photo records. */
    private var light: Double? = null

    /** Starts from what the automatic mode chose, so there is no jump in brightness. */
    fun begin(timeNs: Long, iso: Int): Setting { light = timeNs.toDouble() * iso; return split() }

    /** @param media average brightness of what matters in the image, from 0 to 255. Null if already good. */
    fun correct(average: Float): Setting? {
        val l = light ?: return null
        if (average in TARGET - TOLERANCE..TARGET + TOLERANCE) return null
        // The image does not respond to light in a straight line; the power compensates, and the limit keeps it from oscillating.
        val factor = (TARGET.toDouble() / average.coerceAtLeast(4f)).pow(1.6).coerceIn(0.5, 2.0)
        val before = split()
        val ceiling = steps.last().let { it.first.toDouble() * minOf(it.second, isoMax) }
        light = (l * factor).coerceIn(minTimeNs.toDouble() * isoMin, ceiling)
        return split().takeIf { it != before }
    }

    private fun split(): Setting {
        val l = light!!
        for ((weather, limit) in steps) {
            val iso = l / weather
            if (iso <= minOf(limit, isoMax)) return if (iso >= isoMin) Setting(weather, iso.toInt())
            // Too much light even for the lowest sensitivity: then the photo gets even shorter.
            else Setting((l / isoMin).toLong().coerceAtLeast(minTimeNs), isoMin)
        }
        return Setting(steps.last().first, isoMax)
    }

    companion object {
        const val SHORT = 8_333_333L
        const val TARGET = 112f
        const val TOLERANCE = 22f
    }
}

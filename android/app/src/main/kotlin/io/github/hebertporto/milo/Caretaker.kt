package io.github.hebertporto.milo

/** What the phone reports about itself. */
data class Reading(
    /** Battery temperature, in degrees Celsius. NaN when the device does not report it. */
    val temperature: Float,
    /** PowerManager.THERMAL_STATUS_*: 0 normal, 1 light, 2 moderate, 3 severe or more.
     * Light is ignored: on the S9+ it appears at 36 °C, right after boot, without really heating up. */
    val statusThermal: Int,
    val minuteOfDay: Int,
    /** Time since the phone turned on. Does not change with the clock. */
    val nowMs: Long,
)

enum class Heat { NORMAL, WARM, HOT }

data class Care(
    val heat: Heat,
    val night: Boolean,
    val goToSleep: Boolean,
    /** Brightness of the app's window, from 0 to 1. The phone's setting stays as it is. */
    val brightness: Float,
    /** Draws once every this many screen refreshes: 1 gives 60 frames per second, 2 gives 30. */
    val step: Int,
) {
    /** For the log: why he just fell asleep or woke up. */
    fun reason() = when {
        goToSleep && heat == Heat.HOT -> "fell asleep: heat"
        goToSleep -> "fell asleep: outside hours, no interaction"
        night -> "woke up: interaction outside hours"
        else -> "woke up: within hours"
    }
}

/**
 * Decides how the face saves itself. Knows nothing of Android, so it can be tested with any clock.
 *
 * Warm: half the frames and less brightness, but the face stays awake.
 * Hot: sleeps until it cools down, even if someone taps.
 * Night: sleeps with low brightness; a tap wakes him for a few minutes.
 */
class Caretaker(
    var sleepsAt: Int = 20 * 60,
    var wakesAt: Int = 6 * 60 + 40,
) {
    private var heat = Heat.NORMAL
    private var lastTap: Long? = null

    fun tapped(nowMs: Long) { lastTap = nowMs }

    /** [busy]: there is a routine now, so it is day even if it is early. */
    fun evaluate(l: Reading, busy: Boolean = false): Care {
        heat = measureHeat(l)
        val night = !busy && if (sleepsAt > wakesAt) l.minuteOfDay >= sleepsAt || l.minuteOfDay < wakesAt else l.minuteOfDay in sleepsAt until wakesAt
        val touched = lastTap?.let { l.nowMs - it < AWAKE_MS } ?: false
        val goToSleep = heat == Heat.HOT || (night && !touched)
        return Care(
            heat = heat,
            night = night,
            goToSleep = goToSleep,
            brightness = when {
                goToSleep -> 0.04f
                night -> 0.15f
                heat == Heat.WARM -> 0.35f
                else -> 0.55f
            },
            step = if (goToSleep || heat != Heat.NORMAL) 2 else 1,
        )
    }

    /** Goes up at once and only comes down with some slack, so as not to flip back and forth at the limit. */
    private fun measureHeat(l: Reading): Heat {
        fun level(slack: Float) = when {
            l.statusThermal >= 3 || l.temperature >= HOT - slack -> Heat.HOT
            l.statusThermal >= 2 || l.temperature >= WARM - slack -> Heat.WARM
            else -> Heat.NORMAL
        }
        val climbing = level(0f)
        return if (climbing >= heat) climbing else minOf(heat, level(DAY_OFF))
    }

    companion object {
        const val WARM = 39f
        const val HOT = 43f
        const val DAY_OFF = 2f
        const val AWAKE_MS = 2 * 60_000L
    }
}

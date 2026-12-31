package io.github.hebertporto.milo.faces

import kotlin.random.Random

/** Where the eyes point on screen, from -1 to 1. X grows to the right of whoever sees the screen, Y downward. */
data class Look(val x: Float, val y: Float) {
    companion object {
        /**
         * @param l in the raw camera image, not mirrored.
         * @param height image height divided by width.
         */
        fun toward(l: Place, height: Float): Look {
            // Camera and screen look the same way: the image's left is the right of whoever is in front.
            val x = (0.5f - l.x) * 2f * GAIN_X
            // The camera is at the top of the phone and the eyes about 7 cm below. Up close, that changes the direction;
            // the face's width, about 15 cm, gives the scale.
            val y = (l.y - height / 2f - l.width * 7f / 15f) * 2f * GAIN_Y
            return Look(x.coerceIn(-0.85f, 0.85f), y.coerceIn(-0.6f, 0.6f))
        }

        private const val GAIN_X = 0.85f
        private const val GAIN_Y = 0.7f
    }
}

/** Chooses whom to look at: whoever is closest, with a glance at the others now and then. */
class Attention(private val luck: Random = Random.Default) {
    private var current: Track? = null
    private var switchAt = 0L

    fun choose(seenPeople: List<Pair<Track, Place>>, nowMs: Long): Place? {
        val near = seenPeople.maxByOrNull { it.second.width } ?: run { current = null; return null }
        val thisOne = seenPeople.firstOrNull { it.first === current }
        val newOne = when {
            thisOne == null -> near
            // Only lets go of who is being looked at if the other is much closer.
            seenPeople.size > 1 && nowMs >= switchAt -> if (thisOne.first === near.first) seenPeople.filter { it !== thisOne }.random(luck) else near
            else -> thisOne
        }
        if (newOne.first !== current) {
            current = newOne.first
            // The glance at someone farther away is short.
            switchAt = nowMs + if (newOne.first === near.first) luck.nextLong(4_000, 9_000) else luck.nextLong(900, 1_800)
        }
        return newOne.second
    }
}

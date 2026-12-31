package io.github.hebertporto.milo.faces

/**
 * With nobody in view, the camera can work slower: on all day, it is the biggest drain.
 * At the first face it returns to full pace at once, because a slow photo blurs people walking.
 */
class Economy {
    private var seenAt: Long? = null

    /** True when it is time to save. */
    fun save(hasFace: Boolean, nowMs: Long): Boolean {
        val v = seenAt
        if (hasFace || v == null) { seenAt = nowMs; return false }
        return nowMs - v >= ALONE_MS
    }

    companion object {
        const val ALONE_MS = 20_000L

        /** Images per second, minimum and maximum, for when people are there: the highest minimum gives the shortest photo. */
        fun full(bands: List<Pair<Int, Int>>) = bands.filter { it.second <= 30 }.maxWithOrNull(compareBy({ it.first }, { it.second }))

        /** For when nobody is there: up to 15, and never below 10, to still notice arrivals. Null if the camera does not offer it. */
        fun saved(bands: List<Pair<Int, Int>>) = bands.filter { it.first >= 10 && it.second <= 15 }.maxWithOrNull(compareBy({ it.first }, { -it.second }))
    }
}

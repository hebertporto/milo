package br.casa.robo.rostos

/**
 * With nobody in view, the camera can work slower: on all day, it is the biggest drain.
 * At the first face it returns to full pace at once, because a slow photo blurs people walking.
 */
class Economia {
    private var vistoEm: Long? = null

    /** True when it is time to save. */
    fun poupar(temRosto: Boolean, agoraMs: Long): Boolean {
        val v = vistoEm
        if (temRosto || v == null) { vistoEm = agoraMs; return false }
        return agoraMs - v >= SOZINHO_MS
    }

    companion object {
        const val SOZINHO_MS = 20_000L

        /** Images per second, minimum and maximum, for when people are there: the highest minimum gives the shortest photo. */
        fun cheio(faixas: List<Pair<Int, Int>>) = faixas.filter { it.second <= 30 }.maxWithOrNull(compareBy({ it.first }, { it.second }))

        /** For when nobody is there: up to 15, and never below 10, to still notice arrivals. Null if the camera does not offer it. */
        fun poupado(faixas: List<Pair<Int, Int>>) = faixas.filter { it.first >= 10 && it.second <= 15 }.maxWithOrNull(compareBy({ it.first }, { -it.second }))
    }
}

package br.casa.robo.rostos

import kotlin.random.Random

/** Where the eyes point on screen, from -1 to 1. X grows to the right of whoever sees the screen, Y downward. */
data class Olhar(val x: Float, val y: Float) {
    companion object {
        /**
         * @param l in the raw camera image, not mirrored.
         * @param altura image height divided by width.
         */
        fun para(l: Lugar, altura: Float): Olhar {
            // Camera and screen look the same way: the image's left is the right of whoever is in front.
            val x = (0.5f - l.x) * 2f * GANHO_X
            // The camera is at the top of the phone and the eyes about 7 cm below. Up close, that changes the direction;
            // the face's width, about 15 cm, gives the scale.
            val y = (l.y - altura / 2f - l.largura * 7f / 15f) * 2f * GANHO_Y
            return Olhar(x.coerceIn(-0.85f, 0.85f), y.coerceIn(-0.6f, 0.6f))
        }

        private const val GANHO_X = 0.85f
        private const val GANHO_Y = 0.7f
    }
}

/** Chooses whom to look at: whoever is closest, with a glance at the others now and then. */
class Atencao(private val sorte: Random = Random.Default) {
    private var atual: Trilha? = null
    private var trocaEm = 0L

    fun escolher(vistos: List<Pair<Trilha, Lugar>>, agoraMs: Long): Lugar? {
        val perto = vistos.maxByOrNull { it.second.largura } ?: run { atual = null; return null }
        val este = vistos.firstOrNull { it.first === atual }
        val novo = when {
            este == null -> perto
            // Only lets go of who is being looked at if the other is much closer.
            vistos.size > 1 && agoraMs >= trocaEm -> if (este.first === perto.first) vistos.filter { it !== este }.random(sorte) else perto
            else -> este
        }
        if (novo.first !== atual) {
            atual = novo.first
            // The glance at someone farther away is short.
            trocaEm = agoraMs + if (novo.first === perto.first) sorte.nextLong(4_000, 9_000) else sorte.nextLong(900, 1_800)
        }
        return novo.second
    }
}

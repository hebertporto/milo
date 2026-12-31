package br.casa.robo.rostos

/**
 * Decides what to do when the camera stops sending images. On the S9+, Android's camera service has
 * crashed and come back by itself, and the robot stayed awake and blind until someone reopened the app.
 * Attempts spread out, so a fault that does not go away does not turn into heat.
 */
class Retomada {
    enum class Acao { ESPERAR, REFAZER, DESISTIR }

    var tentativas = 0
        private set
    private var ultima = 0L

    /** An image arrived. Only forgets the crashes after a while of seeing well: the camera may come back and crash again. */
    fun vendo(agora: Long) { if (tentativas > 0 && agora - ultima >= FIRME_MS) tentativas = 0 }

    /** There should be an image and there is none. Each answer other than ESPERAR counts as an attempt. */
    fun cega(agora: Long): Acao {
        // After a night with the camera off, it is another story.
        if (tentativas > 0 && agora - ultima >= OUTRA_HISTORIA_MS) tentativas = 0
        if (tentativas > 0 && agora - ultima < ESPERAS_MS[minOf(tentativas, ESPERAS_MS.size) - 1]) return Acao.ESPERAR
        tentativas++
        ultima = agora
        return if (tentativas > ESPERAS_MS.size - 1) Acao.DESISTIR else Acao.REFAZER
    }

    companion object {
        /** Wait after the first attempt, the second, the third, and from then on. */
        private val ESPERAS_MS = longArrayOf(15_000, 30_000, 60_000, 300_000)
        private const val FIRME_MS = 60_000L
        private const val OUTRA_HISTORIA_MS = 900_000L
    }
}

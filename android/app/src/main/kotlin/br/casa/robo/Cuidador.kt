package br.casa.robo

/** What the phone reports about itself. */
data class Leitura(
    /** Battery temperature, in degrees Celsius. NaN when the device does not report it. */
    val temperatura: Float,
    /** PowerManager.THERMAL_STATUS_*: 0 normal, 1 light, 2 moderate, 3 severe or more.
     * Light is ignored: on the S9+ it appears at 36 °C, right after boot, without really heating up. */
    val statusTermico: Int,
    val minutoDoDia: Int,
    /** Time since the phone turned on. Does not change with the clock. */
    val agoraMs: Long,
)

enum class Calor { NORMAL, MORNO, QUENTE }

data class Cuidado(
    val calor: Calor,
    val noite: Boolean,
    val dormir: Boolean,
    /** Brightness of the app's window, from 0 to 1. The phone's setting stays as it is. */
    val brilho: Float,
    /** Draws once every this many screen refreshes: 1 gives 60 frames per second, 2 gives 30. */
    val passo: Int,
) {
    /** For the log: why he just fell asleep or woke up. */
    fun motivo() = when {
        dormir && calor == Calor.QUENTE -> "dormiu: calor"
        dormir -> "dormiu: fora do horário, sem interação"
        noite -> "acordou: interação fora do horário"
        else -> "acordou: dentro do horário"
    }
}

/**
 * Decides how the face saves itself. Knows nothing of Android, so it can be tested with any clock.
 *
 * Warm: half the frames and less brightness, but the face stays awake.
 * Hot: sleeps until it cools down, even if someone taps.
 * Night: sleeps with low brightness; a tap wakes him for a few minutes.
 */
class Cuidador(
    var dormeAs: Int = 20 * 60,
    var acordaAs: Int = 6 * 60 + 40,
) {
    private var calor = Calor.NORMAL
    private var ultimoToque: Long? = null

    fun tocou(agoraMs: Long) { ultimoToque = agoraMs }

    /** [ocupado]: there is a routine now, so it is day even if it is early. */
    fun avaliar(l: Leitura, ocupado: Boolean = false): Cuidado {
        calor = medirCalor(l)
        val noite = !ocupado && if (dormeAs > acordaAs) l.minutoDoDia >= dormeAs || l.minutoDoDia < acordaAs else l.minutoDoDia in dormeAs until acordaAs
        val chamado = ultimoToque?.let { l.agoraMs - it < ACORDADO_MS } ?: false
        val dormir = calor == Calor.QUENTE || (noite && !chamado)
        return Cuidado(
            calor = calor,
            noite = noite,
            dormir = dormir,
            brilho = when {
                dormir -> 0.04f
                noite -> 0.15f
                calor == Calor.MORNO -> 0.35f
                else -> 0.55f
            },
            passo = if (dormir || calor != Calor.NORMAL) 2 else 1,
        )
    }

    /** Goes up at once and only comes down with some slack, so as not to flip back and forth at the limit. */
    private fun medirCalor(l: Leitura): Calor {
        fun nivel(folga: Float) = when {
            l.statusTermico >= 3 || l.temperatura >= QUENTE - folga -> Calor.QUENTE
            l.statusTermico >= 2 || l.temperatura >= MORNO - folga -> Calor.MORNO
            else -> Calor.NORMAL
        }
        val subindo = nivel(0f)
        return if (subindo >= calor) subindo else minOf(calor, nivel(FOLGA))
    }

    companion object {
        const val MORNO = 39f
        const val QUENTE = 43f
        const val FOLGA = 2f
        const val ACORDADO_MS = 2 * 60_000L
    }
}

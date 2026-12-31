package br.casa.robo.rostos

import kotlin.math.abs

/** Why a found face was not compared. A bad photo would give a bad guess. */
enum class Descarte { LONGE, DE_LADO, ESCURO, CLARO, BORRADO }

object Filtro {
    /** In pixels. Smaller than this, the comparison is guessing. */
    const val LARGURA_MIN = 38f
    const val GIRO_MAX = 0.45f
    const val LUZ_MIN = 35f
    const val LUZ_MAX = 240f
    const val NITIDEZ_MIN = 25f

    /** Before cropping, which takes time. */
    fun peloLugar(larguraPx: Float, giro: Float) = when {
        larguraPx < LARGURA_MIN -> Descarte.LONGE
        abs(giro) > GIRO_MAX -> Descarte.DE_LADO
        else -> null
    }

    /** Light comes first: too dark or too bright, the photo also loses sharpness. */
    fun pelaFoto(luz: Float, nitidez: Float) = when {
        luz < LUZ_MIN -> Descarte.ESCURO
        luz > LUZ_MAX -> Descarte.CLARO
        nitidez < NITIDEZ_MIN -> Descarte.BORRADO
        else -> null
    }
}

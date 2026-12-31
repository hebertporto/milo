package io.github.hebertporto.milo.faces

import kotlin.math.abs

/** Why a found face was not compared. A bad photo would give a bad guess. */
enum class Discard { FAR, SIDEWAYS, DARK, LIGHT, BLURRY }

object Filter {
    /** In pixels. Smaller than this, the comparison is guessing. */
    const val WIDTH_MIN = 38f
    const val TURN_MAX = 0.45f
    const val LIGHT_MIN = 35f
    const val LIGHT_MAX = 240f
    const val SHARPNESS_MIN = 25f

    /** Before cropping, which takes time. */
    fun byPlace(widthPx: Float, rotation: Float) = when {
        widthPx < WIDTH_MIN -> Discard.FAR
        abs(rotation) > TURN_MAX -> Discard.SIDEWAYS
        else -> null
    }

    /** Light comes first: too dark or too bright, the photo also loses sharpness. */
    fun byPhoto(light: Float, sharpness: Float) = when {
        light < LIGHT_MIN -> Discard.DARK
        light > LIGHT_MAX -> Discard.LIGHT
        sharpness < SHARPNESS_MIN -> Discard.BLURRY
        else -> null
    }
}

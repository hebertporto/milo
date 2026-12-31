package io.github.hebertporto.milo.faces

import kotlin.math.sqrt

// Milo speaks only English with the family, so what appears on screen is English too.
enum class Role(val text: String) { GUARDIAN("Parent"), ADULT("Adult"), CHILD("Child") }

/**
 * Someone in the family. The [id] does not change, not even when the face is redone.
 * The [signatures] are numbers describing the face, one per enrollment position. They never leave the phone.
 */
class Person(val id: String, val name: String, val role: Role, val signatures: List<FloatArray>)

enum class Certainty { SURE, DOUBT, UNKNOWN }

/** What a single image says. Alone it decides nothing: the [Sentinel] decides. */
data class Guess(val certainty: Certainty, val person: Person?, val score: Float)

object Comparer {
    /**
     * Measured with photos of adults: the same person always stayed above 0.47 and different people below 0.45.
     * OpenCV suggests 0.363 to accept. This is stricter, because siblings look alike.
     */
    const val SURE = 0.50f
    const val LOOKS_LIKE = 0.36f
    /** Minimum distance to the second most similar person. */
    const val DAY_OFF = 0.06f

    fun normalize(v: FloatArray): FloatArray {
        var sum = 0f
        for (x in v) sum += x * x
        val n = sqrt(sum)
        return if (n < 1e-6f) v else FloatArray(v.size) { v[it] / n }
    }

    /** From -1 to 1. Expects signatures already normalized. */
    fun similarity(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    fun average(vectors: List<FloatArray>): FloatArray = normalize(FloatArray(vectors[0].size) { i -> vectors.sumOf { it[i].toDouble() }.toFloat() })

    fun score(signature: FloatArray, p: Person) = p.signatures.maxOfOrNull { similarity(signature, it) } ?: -1f

    fun compare(signature: FloatArray, family: List<Person>): Guess {
        var best: Person? = null
        var score = -1f
        var second = -1f
        for (p in family) {
            val n = score(signature, p)
            if (n > score) { second = score; score = n; best = p } else if (n > second) second = n
        }
        val certainty = when {
            best == null || score < LOOKS_LIKE -> Certainty.UNKNOWN
            score >= SURE && score - second >= DAY_OFF -> Certainty.SURE
            else -> Certainty.DOUBT
        }
        return Guess(certainty, best, score)
    }
}

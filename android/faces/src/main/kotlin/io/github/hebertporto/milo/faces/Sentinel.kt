package io.github.hebertporto.milo.faces

import kotlin.math.hypot

/** Someone recognized. [arrivedAt] only changes when the person disappears for some minutes and returns. */
data class Present(val person: Person, val arrivedAt: Long)

/** The single state the rest of the app consults. */
data class WhoIsHere(
    /** How many faces the camera sees now, recognized or not. */
    val faces: Int = 0,
    val people: List<Present> = emptyList(),
    val unknown: Int = 0,
    /** They look like family, but without certainty. It is time to ask who it is. */
    val inDoubt: Int = 0,
)

/** Where a face is in the image. Center and width go from 0 to 1, in image widths. */
data class Place(val x: Float, val y: Float, val width: Float)

/** A face followed from image to image. */
class Track internal constructor(internal var place: Place, internal var seenAt: Long) {
    internal val votes = ArrayDeque<Guess>()
    internal var votedAt = Long.MIN_VALUE / 2
    /** The face jumped or vanished for an instant: it may be another person, so check soon. */
    internal var suspicion = false

    // To measure, at home, from how far and how fast he recognizes.
    val appearedAt = seenAt
    val initialWidth = place.width
    var maxWidth = place.width
        internal set
    var recognizedAt: Long? = null
        internal set
    var widthWhenRecognized: Float? = null
        internal set
    var maxScore = -1f
        internal set
    var comparisons = 0
        internal set
    /** How many images of this face could not be compared, by reason. */
    val discards = java.util.EnumMap<Discard, Int>(Discard::class.java)
    fun discard(d: Discard) { discards[d] = (discards[d] ?: 0) + 1 }
    /** The detector's lowest confidence that this is a face. Always low: perhaps it is an object. */
    var faceCertainty = 1f
        private set
    fun seen(certainty: Float) { faceCertainty = minOf(faceCertainty, certainty) }
    val vanishedAt get() = seenAt
    var person: Person? = null
        internal set
    var completion: Certainty? = null
        internal set
}

/**
 * Joins the guesses of several images before stating who it is.
 * One bad image does not swap the person, and a face already recognized is only checked now and then.
 */
class Sentinel(private val onVanish: (Track) -> Unit = {}) {
    private val tracks = mutableListOf<Track>()
    private class Visit(var arrivedAt: Long, var seenAt: Long)
    private val visits = HashMap<String, Visit>()

    /** Links each face in this image to the nearest face in the previous one. The answer follows the input order. */
    fun track(places: List<Place>, nowMs: Long): List<Track> {
        clear(nowMs)
        val free = tracks.toMutableList()
        val pairs = places.indices.flatMap { i -> free.map { t -> Triple(i, t, hypot(places[i].x - t.place.x, places[i].y - t.place.y)) } }
            // Someone walking sideways at three meters covers the width of their own face in under two tenths of a second.
            .filter { (i, t, d) -> d < maxOf(places[i].width, t.place.width) * (NEAR + MOVES * (nowMs - t.seenAt) / 1000f).coerceAtMost(JUMP_MAX) }
            .sortedBy { it.third }
        val answer = arrayOfNulls<Track>(places.size)
        for ((i, t, _) in pairs) if (answer[i] == null && t in free) { answer[i] = t; free.remove(t) }
        return places.mapIndexed { i, l ->
            (answer[i] ?: Track(l, nowMs).also { tracks += it }).also {
                if (nowMs - it.seenAt > BLINKED_MS || hypot(l.x - it.place.x, l.y - it.place.y) > NEAR * maxOf(l.width, it.place.width)) it.suspicion = true
                it.place = l; it.seenAt = nowMs
                it.maxWidth = maxOf(it.maxWidth, l.width)
            }
        }
    }

    /** Comparing is expensive and heats up: whoever is recognized is only checked every few seconds. */
    fun needsComparison(t: Track, nowMs: Long) =
        t.suspicion || (t.person != null && t.votes.lastOrNull()?.let { !confirms(it, t) } == true) ||
            nowMs - t.votedAt >= if (t.completion == Certainty.SURE) CHECK_MS else if (t.completion != null) INSISTS_MS else 0

    private fun confirms(p: Guess, t: Track) = p.certainty == Certainty.SURE && p.person?.id == t.person?.id
    private fun contradicts(p: Guess, t: Track) = p.certainty == Certainty.UNKNOWN || (p.certainty == Certainty.SURE && p.person?.id != t.person?.id)

    fun vote(t: Track, p: Guess, nowMs: Long) {
        t.votedAt = nowMs
        t.suspicion = false
        t.comparisons++
        t.maxScore = maxOf(t.maxScore, p.score)
        t.votes.addLast(p)
        if (t.votes.size > MEMORY) t.votes.removeFirst()

        val correctOnes = t.votes.filter { it.certainty == Certainty.SURE }
        val candidate = correctOnes.lastOrNull()?.person
        if (t.person != null) {
            // Three images against in a row undo it. Doubt weighs less, because the person may have turned their face,
            // but it does not last forever: it may be a sibling who took their place.
            fun lastOnes(n: Int, test: (Guess) -> Boolean) = t.votes.size >= n && t.votes.takeLast(n).all(test)
            if (!lastOnes(TO_AFFIRM) { contradicts(it, t) } && !lastOnes(TO_RELEASE) { !confirms(it, t) }) return
            t.person = null; t.completion = null
            t.votes.clear()
            return
        }
        val unanimous = candidate != null && correctOnes.count { it.person?.id == candidate.id } >= TO_AFFIRM && correctOnes.all { it.person?.id == candidate.id }
        // Nobody is in two places: if there is already a face with this name, the second stays in doubt.
        val repeated = tracks.any { it !== t && it.person?.id == candidate?.id && it.person != null && it.seenAt == t.seenAt }
        t.completion = when {
            unanimous && !repeated -> {
                t.person = candidate
                if (t.recognizedAt == null) { t.recognizedAt = nowMs; t.widthWhenRecognized = t.place.width }
                Certainty.SURE
            }
            t.votes.size < MEMORY -> t.completion
            t.votes.count { it.certainty == Certainty.UNKNOWN } >= MEMORY - 1 -> Certainty.UNKNOWN
            else -> Certainty.DOUBT
        }
    }

    fun complete(nowMs: Long): WhoIsHere {
        clear(nowMs)
        val alive = tracks
        val present = alive.mapNotNull { it.person }.distinctBy { it.id }.map { p ->
            val v = visits.getOrPut(p.id) { Visit(nowMs, nowMs) }
            if (nowMs - v.seenAt > LEFT_MS) v.arrivedAt = nowMs
            v.seenAt = nowMs
            Present(p, v.arrivedAt)
        }
        return WhoIsHere(
            faces = alive.size, people = present,
            unknown = alive.count { it.completion == Certainty.UNKNOWN },
            inDoubt = alive.count { it.completion == Certainty.DOUBT },
        )
    }

    /** After changing the family, or with the camera off for a while, nobody stays recognized under the old enrollment. */
    fun forgetFaces() { tracks.forEach(onVanish); tracks.clear() }

    private fun clear(nowMs: Long) {
        val old = tracks.filter { nowMs - it.seenAt > FORGETS_MS }
        tracks.removeAll(old)
        old.forEach(onVanish)
    }

    companion object {
        const val TO_AFFIRM = 3
        const val TO_RELEASE = 5
        const val MEMORY = 8
        const val FORGETS_MS = 1_800L
        /** In widths of the face itself: still, walking per second, and the maximum accepted between two images. */
        const val NEAR = 0.8f
        const val MOVES = 6f
        const val JUMP_MAX = 3f
        const val BLINKED_MS = 900L
        const val CHECK_MS = 3_000L
        const val INSISTS_MS = 1_000L
        const val LEFT_MS = 2 * 60_000L
    }
}

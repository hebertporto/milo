package io.github.hebertporto.milo.faces

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Where the face points, in proportions of the face itself. Independent of distance and of a tilted head.
 * [rotation] grows to the image's right; [climb] grows downward.
 */
data class Pose(val rotation: Float, val climb: Float) {
    companion object {
        /** Ten numbers: eye, eye, nose, mouth corner, mouth corner, from the image's left to right. */
        fun from(p: FloatArray): Pose {
            val ex = p[2] - p[0]; val ey = p[3] - p[1]
            val d = hypot(ex, ey).coerceAtLeast(1e-3f)
            val ux = ex / d; val uy = ey / d
            val eyeX = (p[0] + p[2]) / 2; val eyeY = (p[1] + p[3]) / 2
            val mouthX = (p[6] + p[8]) / 2 - eyeX; val mouthY = (p[7] + p[9]) / 2 - eyeY
            val noseX = p[4] - eyeX; val noseY = p[5] - eyeY
            // Height of the nose between eyes and mouth, and how far it leaves the line joining the two.
            val height = -mouthX * uy + mouthY * ux
            val t = (-noseX * uy + noseY * ux) / (if (abs(height) < 1e-3f) 1e-3f else height)
            return Pose((ux * (noseX - mouthX * t) + uy * (noseY - mouthY * t)) / d, t)
        }
    }
}

/** Target in screen units: x to the right, y down. */
enum class Step(val text: String, val targetX: Float, val targetY: Float) {
    FRONT("Look at the camera", 0f, 0f),
    RIGHT("Slowly turn your face to the right", 1f, 0f),
    LEFT("Now to the left", -1f, 0f),
    TOP("Lift your chin a little", 0f, -1f),
    LOW("Lower your chin a little", 0f, 1f),
    CHECK("Look at the camera again", 0f, 0f),
}

/** What is still needed for the image to be usable. */
enum class Notice(val text: String) {
    SEARCHING("Looking for your face"),
    ONLY_ONE("One person at a time, please"),
    CLOSER("Come a little closer"),
    FARTHER("Move back a little"),
    IN_THE_MIDDLE("Put your face in the middle of the circle"),
    DARK("It is too dark. Find more light"),
    TOO_BRIGHT("Too much light on your face"),
    FACING("Turn your face to the camera"),
    TO_TARGET("Move the dot to the target"),
    IDLE("Hold still for a moment"),
    ANOTHER_PERSON("That looks like someone else. Only one person can sign up"),
    NOT_RECOGNIZED("I do not recognize you yet. Hold still, with light on your face"),
}

/** A face as the front camera sees it, already mirrored: what is on the person's right is on the screen's right. */
class CameraFace(val centerX: Float, val centerY: Float, val width: Float, val pose: Pose, val light: Float, val sharpness: Float)

data class GuideState(
    val step: Step,
    /** Null when everything is right. */
    val notice: Notice? = null,
    /** Where the face points now, in the target's same unit. Null without a face. */
    val pointX: Float? = null,
    val pointY: Float? = null,
    /** How much of this step has been captured, from 0 to 1. */
    val progress: Float = 0f,
    val doneItems: Set<Step> = emptySet(),
    /** The step was just confirmed. Stays this way for a moment, for the person to see. */
    val confirmed: Boolean = false,
    val canSkip: Boolean = false,
    val ready: Boolean = false,
)

/**
 * Leads enrollment, one step at a time. Only accepts an image with a single face, in place, lit, sharp and turned to the target.
 * In the last step, recognizes the person with what it just learned. It is the proof that enrollment works.
 */
class EnrollmentGuide {
    var state = GuideState(Step.FRONT, Notice.SEARCHING)
        private set
    val signatures: List<FloatArray> get() = byStep.toSortedMap().values.toList()

    private val byStep = HashMap<Step, FloatArray>()
    private val ofStep = mutableListOf<FloatArray>()
    private var front: Pose? = null
    private val poses = mutableListOf<Pose>()
    private var lastSeen = Long.MIN_VALUE / 2
    private var startedAt: Long? = null
    private var confirmedAt: Long? = null

    /** @param sign only called when the image is usable, because it is expensive. */
    fun look(seenPeople: List<CameraFace>, nowMs: Long, sign: () -> FloatArray): GuideState {
        // Someone passing in the background does not get in the way.
        val faces = seenPeople.filter { it.width > 0.5f * seenPeople.maxOf { v -> v.width } }
        if (state.ready) return state
        confirmedAt?.let { if (nowMs - it < PAUSE_MS) return state; advance() }
        val start = startedAt ?: nowMs.also { startedAt = it }
        val step = state.step
        val r = faces.singleOrNull()
        val base = front
        // Before knowing what this person's front looks like, uses an average face.
        val x = r?.let { (it.pose.rotation - (base?.rotation ?: 0f)) / TURN }
        val y = r?.let { (it.pose.climb - (base?.climb ?: CLIMB_AVERAGE)) / CLIMB }
        var notice = noticeFor(faces, step, x, y)
        if (notice == null && nowMs - lastSeen >= INTERVAL_MS) {
            val a = sign()
            if (!samePerson(a, step)) {
                notice = if (step == Step.CHECK) Notice.NOT_RECOGNIZED else Notice.ANOTHER_PERSON
                if (step == Step.CHECK) ofStep.clear()
            } else {
                lastSeen = nowMs
                ofStep += a
                if (step == Step.FRONT) poses += r!!.pose
                if (ofStep.size >= IMAGES) {
                    if (step == Step.FRONT) front = Pose(poses.map { it.rotation }.average().toFloat(), poses.map { it.climb }.average().toFloat())
                    if (step != Step.CHECK) byStep[step] = Comparer.average(ofStep)
                    confirmedAt = nowMs
                }
            }
        }
        val confirmed = confirmedAt != null
        state = state.copy(
            notice = notice, pointX = x, pointY = y,
            progress = (ofStep.size.toFloat() / IMAGES).coerceAtMost(1f),
            doneItems = if (confirmed) state.doneItems + step else state.doneItems,
            confirmed = confirmed,
            canSkip = !confirmed && step !in REQUIRED && nowMs - start > DELAY_MS,
        )
        return state
    }

    /** For someone who cannot manage a position. The front and the final check cannot be skipped. */
    fun skip() { if (state.step !in REQUIRED && confirmedAt == null) advance() }

    private fun advance() {
        ofStep.clear(); confirmedAt = null; startedAt = null
        val next = Step.entries.getOrNull(state.step.ordinal + 1)
        state = if (next == null) state.copy(ready = true, confirmed = true)
        else GuideState(next, pointX = state.pointX, pointY = state.pointY, doneItems = state.doneItems)
    }

    private fun samePerson(a: FloatArray, step: Step): Boolean {
        val limit = when (step) {
            Step.FRONT -> return ofStep.isEmpty() || Comparer.similarity(a, ofStep.first()) >= Comparer.SURE
            Step.CHECK -> return byStep.values.maxOf { Comparer.similarity(a, it) } >= Comparer.SURE
            else -> Comparer.LOOKS_LIKE // From the side, the same person scores lower.
        }
        return byStep.values.maxOf { Comparer.similarity(a, it) } >= limit
    }

    private fun noticeFor(faces: List<CameraFace>, step: Step, x: Float?, y: Float?): Notice? {
        if (faces.size > 1) return Notice.ONLY_ONE
        if (faces.isEmpty() || x == null || y == null) return Notice.SEARCHING
        val r = faces[0]
        return when {
            r.width < 0.26f -> Notice.CLOSER
            r.width > 0.68f -> Notice.FARTHER
            abs(r.centerX - 0.5f) > 0.16f || abs(r.centerY - 0.5f) > 0.16f -> Notice.IN_THE_MIDDLE
            r.light < 50f -> Notice.DARK
            r.light > 230f -> Notice.TOO_BRIGHT
            !onTarget(step, x, y) -> if (step == Step.FRONT || step == Step.CHECK) Notice.FACING else Notice.TO_TARGET
            r.sharpness < SHARPNESS_MIN -> Notice.IDLE
            else -> null
        }
    }

    private fun onTarget(p: Step, x: Float, y: Float) = when {
        p.targetX != 0f -> x * p.targetX in 0.58f..1.8f && abs(y) < 1.1f
        p.targetY != 0f -> y * p.targetY in 0.58f..2.1f && abs(x) < 0.6f
        else -> abs(x) < 0.45f && abs(y) < if (p == Step.FRONT) 1.3f else 0.9f
    }

    companion object {
        const val IMAGES = 4
        const val INTERVAL_MS = 180L
        const val PAUSE_MS = 900L
        const val DELAY_MS = 10_000L
        const val SHARPNESS_MIN = 40f
        /** A turn of about 25 degrees and a rise of about 15, in the units of [Pose]. */
        const val TURN = 0.26f
        const val CLIMB = 0.13f
        const val CLIMB_AVERAGE = 0.56f
        private val REQUIRED = setOf(Step.FRONT, Step.CHECK)
    }
}

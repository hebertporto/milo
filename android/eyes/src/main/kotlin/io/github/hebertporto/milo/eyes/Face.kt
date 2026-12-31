package io.github.hebertporto.milo.eyes

import io.github.hebertporto.milo.eyes.Parameter.*
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** An eye ready to draw, in the eye's own units. */
class EyeFrame {
    var upperLid = 1f
    var lowerLid = 1f
    var tilt = 0f
    /** 0 open, 1 closed, slightly negative in the blink's overshoot. */
    var closing = 0f
    var size = 1f
}

/** The face ready to draw. A single object, reused, so no garbage is made every frame. */
class Frame {
    val left = EyeFrame()
    val rightSide = EyeFrame()
    var curve = 0f
    var lookX = 0f
    var lookY = 0f
    var faceX = 0f
    var faceY = 0f
    var pupil = 1f
    var brightness = 1f
    var rotationDeg = 0f
    var height = 0f
    var breath = 0f
    var mouthCurve = 0f
    var mouthOpening = 0f
    var mouthWidth = 1f
    var mouthTilt = 0f
    var r = 0f
    var g = 0f
    var b = 0f
    /** Slow drift of the whole face, from -1 to 1, so it does not burn into the AMOLED screen. */
    var wanderX = 0f
    var wanderY = 0f
    /** Background shift, over about an hour. Moves the center of the drift, not just its edge. */
    var drift = 0f
}

/**
 * The animation engine. [advance] is called once per frame, always on the same thread.
 * Camera, voice and AI run on others and only leave messages with [requestMood] and [voiceVolume].
 */
class Face(private val r: Random = Random.Default, initial: Mood = Mood.ATTENTIVE) {
    val frame = Frame()
    @Volatile var mood = initial
        private set

    /** Voice volume, from 0 to 1. Without a value (NaN), the mouth improvises syllables. */
    @Volatile var voiceVolume = Float.NaN

    /** Someone to follow with the eyes: x and y from -1 to 1, as in the gaze. Null when nobody is there. */
    private val person = AtomicReference<FloatArray?>(null)
    private val focus = AtomicReference<FloatArray?>(null)
    private var following = false
    private var personX = 0f
    private var personY = 0f
    private var offsetX = 0f
    private var offsetY = 0f
    private var peeking = false
    private var nextPeek = 0.0

    private val note = AtomicReference<Mood?>(null)
    @Volatile private var blinkRequest = false

    private val springs = Array(Parameter.entries.size) {
        val p = Parameter.entries[it]
        Spring(initial.target(p), p.frequency, p.damping)
    }
    private val lookX = Spring(0f, 9.5f, 0.84f)
    private val lookY = Spring(0f, 9.5f, 0.84f)
    private val faceX = Spring(0f, 2.1f, 0.70f)
    private val faceY = Spring(0f, 2.1f, 0.70f)

    private var now = 0.0
    private var moodStart = 0.0
    private var anticipationEnd = 0.0

    var blink: Blink? = null
        private set
    private var lastBlink = 0.0
    private var nextBlink = r.between(2f, 7f).toDouble()
    private var secondBlink = Double.POSITIVE_INFINITY

    private var nextLook = 0.5
    private var side = 1f

    private var breathPhase = 0f
    private var breathPeriod = r.between(initial.periodMin, initial.periodMax)
    private val breath = Spring(initial.breath, 0.4f, 1f)

    private var nextSyllable = 0.0
    private var syllablesInPhrase = 0
    private var syllable = 0f
    private val seed = r.nextFloat() * 100f

    init { computeFrame() }

    /** Can be called from any thread. */
    fun requestMood(h: Mood) = note.set(h)
    /** Can be called from any thread, a few times per second. The path between one and the next is smooth. */
    fun follow(x: Float, y: Float) = person.set(floatArrayOf(x, y))
    fun stopFollowing() = person.set(null)
    /** Looks at a fixed point, such as the on-screen list, even with someone in view. Null goes back to looking at people. */
    fun pin(point: FloatArray?) = focus.set(point)
    fun requestBlink() { blinkRequest = true }

    fun advance(rawDt: Float) {
        // After a long pause, continues where it left off instead of chasing the lost time.
        val dt = rawDt.coerceIn(0f, 0.1f)
        now += dt
        note.getAndSet(null)?.let(::enterIn)
        if (mood == Mood.SURPRISED && now - moodStart > 2.6) enterIn(Mood.ATTENTIVE)
        if (mood == Mood.WAKING && now - moodStart > WAKE_UP_DURATION) enterIn(Mood.ATTENTIVE)

        setTargets()
        if (!track(dt)) moveLook()
        tendBlink()

        val rhythm = if (now < anticipationEnd) 1.6f else mood.rhythm
        for (i in springs.indices) springs[i].advance(dt, if (i == MOUTH_OPENING.ordinal) 1f else rhythm)
        val gazeRhythm = if (mood.rhythm < 1f) (0.4f + 0.6f * mood.rhythm) else 1f
        lookX.advance(dt, gazeRhythm); lookY.advance(dt, gazeRhythm)
        faceX.target = lookX.target; faceY.target = lookY.target
        faceX.advance(dt); faceY.advance(dt)
        breathe(dt)
        computeFrame()
    }

    private fun enterIn(h: Mood) {
        if (h == mood) return
        mood = h
        moodStart = now
        anticipationEnd = if (h.anticipates) now + ANTICIPATION else 0.0
        // The gaze goes to the new focus soon, but not at the same instant as the rest of the face.
        nextLook = now + r.between(0.05f, 0.18f)
        nextSyllable = now + 0.15
        syllablesInPhrase = r.nextInt(4, 10)
        syllable = 0f
        if (h.look.switchesSide > 0f) side = if (r.nextBoolean()) 1f else -1f
        if (!h.anticipates && r.nextFloat() < 0.5f) hurryBlink()
    }

    private fun setTargets() {
        for (p in PARAMETERS) springs[p.ordinal].target = mood.target(p)
        if (now < anticipationEnd) {
            // Before growing, it crouches: smaller, lower and with squeezed eyes.
            target(SIZE_L, 0.88f); target(SIZE_R, 0.88f)
            target(UPPER_LID_L, 0.70f); target(UPPER_LID_R, 0.70f)
            target(LOWER_LID_L, 0.74f); target(LOWER_LID_R, 0.74f)
            target(HEIGHT, 0.028f)
            target(MOUTH_WIDTH, 0.7f); target(MOUTH_OPENING, 0f)
            target(PUPIL, 0.9f)
        }
        when (mood) {
            Mood.WAKING -> wakeUp((now - moodStart).toFloat())
            Mood.TALKING -> speak()
            // Speaks with another face, such as doubt: only the mouth moves.
            else -> voiceVolume.let { if (!it.isNaN()) target(MOUTH_OPENING, maxOf(mood.target(MOUTH_OPENING), it.coerceIn(0f, 1f) * 0.5f)) }
        }
    }

    /** Opens a little, gives up, tries again with one eye ahead, stretches and wakes. */
    private fun wakeUp(t: Float) {
        val e: Float; val d: Float; val brightness: Float
        when {
            t < 0.9f -> { e = 0.72f; d = 0.80f; brightness = 0.45f }
            t < 1.5f -> { e = 0.97f; d = 1f; brightness = 0.45f }
            t < 2.4f -> { e = 0.40f; d = 0.58f; brightness = 0.7f }
            t < 2.75f -> { e = 1f; d = 1f; brightness = 0.75f }
            else -> { e = 0f; d = 0f; brightness = 1.05f }
        }
        target(CLOSING_L, e); target(CLOSING_R, d); target(BRIGHTNESS, brightness)
        if (t > 2.75f) { target(SIZE_L, 1.08f); target(SIZE_R, 1.08f); target(HEIGHT, -0.02f) }
        else { target(HEIGHT, 0.03f); target(MOUTH_WIDTH, 0.6f); target(MOUTH_CURVE, 0.1f) }
        if (t in 1.6f..2.5f) { target(MOUTH_OPENING, 0.55f); target(MOUTH_WIDTH, 0.5f) } // yawn
    }

    private fun speak() {
        val volume = voiceVolume
        if (!volume.isNaN()) {
            syllable = volume.coerceIn(0f, 1f) * 0.7f
        } else if (now >= nextSyllable) {
            if (syllablesInPhrase-- > 0) {
                syllable = if (syllable > 0.3f) r.between(0.06f, 0.24f) else r.between(0.34f, 0.66f)
                nextSyllable = now + r.between(0.075f, 0.16f)
            } else {
                syllable = 0f
                syllablesInPhrase = r.nextInt(5, 13)
                nextSyllable = now + r.between(0.28f, 0.7f)
            }
        }
        target(MOUTH_OPENING, syllable)
        target(MOUTH_WIDTH, 0.98f - syllable * 0.5f)
        // The face follows the speech: emphasis lifts the eyes a little.
        target(UPPER_LID_L, 1f + syllable * 0.06f); target(UPPER_LID_R, 1f + syllable * 0.06f)
        target(HEIGHT, -syllable * 0.014f)
    }

    /**
     * Looks at the person. A big change is a jump, like a real eye's; a small change glides.
     * Stays alive: trembles a little around the point and, now and then, peeks elsewhere and comes back.
     */
    private fun track(dt: Float): Boolean {
        val p = focus.get() ?: person.get()
        // Asleep he does not see, waking he has not focused yet, and thinking he looks up, as people do.
        if (p == null || mood.look.idle || mood == Mood.WAKING || mood == Mood.THINKING) {
            if (following) { following = false; nextLook = now + r.between(0.2f, 0.6f) }
            return false
        }
        val far = hypot(p[0] - personX, p[1] - personY)
        if (!following || far > JUMP) {
            if (far > 0.5f && r.nextFloat() < 0.6f) hurryBlink()
            if (!following) nextPeek = now + r.between(5f, 11f)
            personX = p[0]; personY = p[1]
            following = true; peeking = false; offsetX = 0f; offsetY = 0f
            nextLook = now + r.between(0.5f, 1.4f)
        } else {
            val k = 1f - exp(-dt * 7f)
            personX += (p[0] - personX) * k; personY += (p[1] - personY) * k
        }
        if (now >= nextLook) {
            if (!peeking && now >= nextPeek) {
                peeking = true
                offsetX = r.between(0.25f, 0.5f) * if (personX > 0f) -1f else 1f
                offsetY = r.between(-0.2f, 0.15f)
                nextLook = now + r.between(0.35f, 0.8f)
            } else {
                if (peeking) { peeking = false; nextPeek = now + r.between(6f, 13f) }
                offsetX = r.between(-0.045f, 0.045f); offsetY = r.between(-0.03f, 0.03f)
                nextLook = now + r.between(0.6f, 2.2f)
            }
        }
        lookX.target = (personX + offsetX).coerceIn(-1f, 1f)
        lookY.target = (personY + offsetY).coerceIn(-1f, 1f)
        return true
    }

    private fun moveLook() {
        if (now < nextLook) return
        val o = mood.look
        if (o.idle) {
            lookX.target = o.centerX; lookY.target = o.centerY
            nextLook = now + 0.5
            return
        }
        if (o.switchesSide > 0f && r.nextFloat() < o.switchesSide) side = -side
        val x: Float; val y: Float
        if (r.nextFloat() < 0.45f) {
            // Microsaccade: the eye never stays completely still, even when it fixates.
            x = lookX.target + r.between(-0.06f, 0.06f)
            y = lookY.target + r.between(-0.04f, 0.04f)
        } else {
            // The average of two draws favors the center and keeps the extremes rare.
            x = o.centerX * side + (r.between(-1f, 1f) + r.between(-1f, 1f)) / 2f * o.reachX * 1.3f
            y = o.centerY + (r.between(-1f, 1f) + r.between(-1f, 1f)) / 2f * o.reachY * 1.3f
        }
        val nx = x.coerceIn(o.centerX * side - o.reachX, o.centerX * side + o.reachX).coerceIn(-1f, 1f)
        val ny = y.coerceIn(o.centerY - o.reachY, o.centerY + o.reachY).coerceIn(-1f, 1f)
        // People usually blink along with a big jump of the gaze.
        if (hypot(nx - lookX.target, ny - lookY.target) > 0.5f && r.nextFloat() < 0.6f) hurryBlink()
        lookX.target = nx; lookY.target = ny
        nextLook = now + r.between(o.pauseMin, o.pauseMax)
    }

    /** Brings the next blink to now, without breaking the minimum interval. */
    private fun hurryBlink() {
        if (now - lastBlink >= INTERVAL_MIN) nextBlink = now
    }

    private fun tendBlink() {
        val current = blink
        if (current != null) {
            if (now - current.start < current.duration) return
            blink = null
        }
        val requested = blinkRequest
        blinkRequest = false
        val second = now >= secondBlink
        if (!requested && !second && now < nextBlink) return
        // With eyes closed, or in the crouch before a fright, there is nothing to blink.
        if (mood == Mood.ASLEEP || mood == Mood.WAKING || now < anticipationEnd + 0.25) {
            secondBlink = Double.POSITIVE_INFINITY
            if (now >= nextBlink) nextBlink = now + 0.4
            return
        }
        val updated = Blink.draw(now, r)
        blink = updated
        if (second) {
            secondBlink = Double.POSITIVE_INFINITY
        } else {
            lastBlink = now
            nextBlink = now + r.between(INTERVAL_MIN, INTERVAL_MAX)
            if (r.nextFloat() < DOUBLE_CHANCE) secondBlink = now + updated.duration + r.between(0.05f, 0.12f)
        }
    }

    private fun breathe(dt: Float) {
        breath.target = mood.breath
        breath.advance(dt)
        breathPhase += dt / breathPeriod
        if (breathPhase >= 1f) {
            breathPhase -= 1f
            breathPeriod = r.between(mood.periodMin, mood.periodMax)
        }
        // Inhales in 42% of the cycle and lets go slowly in the rest.
        val f = breathPhase
        val wave = if (f < INHALES) smooth(f / INHALES) else 1f - smooth((f - INHALES) / (1f - INHALES))
        frame.breath = wave * breath.value
    }

    private fun computeFrame() {
        val q = frame
        val p = blink
        val t = now.toFloat() + seed
        // A slow, nearly invisible tremor in the eyelids, with periods that do not coincide.
        val alive = 1f - v(CLOSING_L).coerceIn(0f, 1f)
        val waveL = (sin(t * 0.83f) + sin(t * 1.37f + 1f)) * 0.008f * alive
        val waveR = (sin(t * 0.79f + 2f) + sin(t * 1.49f)) * 0.008f * alive
        // Looking down, the upper eyelid comes down too; looking up, it rises.
        val follows = -lookY.value * if (lookY.value > 0f) 0.24f else 0.10f

        q.left.upperLid = v(UPPER_LID_L) + follows + waveL
        q.rightSide.upperLid = v(UPPER_LID_R) + follows + waveR
        q.left.lowerLid = v(LOWER_LID_L)
        q.rightSide.lowerLid = v(LOWER_LID_R)
        q.left.tilt = v(TILT_L)
        q.rightSide.tilt = v(TILT_R)
        q.left.size = v(SIZE_L)
        q.rightSide.size = v(SIZE_R)
        q.left.closing = join(v(CLOSING_L), p?.closingL(now) ?: 0f)
        q.rightSide.closing = join(v(CLOSING_R), p?.closingR(now) ?: 0f)
        q.curve = v(CURVE)
        q.lookX = lookX.value; q.lookY = lookY.value
        q.faceX = faceX.value; q.faceY = faceY.value
        q.pupil = v(PUPIL).coerceAtLeast(0f)
        q.brightness = v(BRIGHTNESS).coerceAtLeast(0f)
        q.rotationDeg = v(ROTATION) + sin(t * 0.41f) * 0.35f
        q.height = v(HEIGHT)
        q.mouthCurve = v(MOUTH_CURVE)
        q.mouthOpening = v(MOUTH_OPENING).coerceAtLeast(0f)
        q.mouthWidth = v(MOUTH_WIDTH).coerceAtLeast(0.1f)
        q.mouthTilt = v(MOUTH_TILT)
        q.r = v(COLOR_R).coerceIn(0f, 1f); q.g = v(COLOR_G).coerceIn(0f, 1f); q.b = v(COLOR_B).coerceIn(0f, 1f)
        q.wanderX = sin(now * 2 * PI / 421).toFloat()
        q.wanderY = sin(now * 2 * PI / 673).toFloat()
        q.drift = sin(now * 2 * PI / 3907).toFloat()
    }

    private fun join(closure: Float, blink: Float): Float {
        val f = closure.coerceIn(-0.05f, 1f)
        return if (blink <= 0f) f + blink * (1f - f) else 1f - (1f - f) * (1f - blink)
    }

    private fun v(p: Parameter) = springs[p.ordinal].value
    private fun target(p: Parameter, value: Float) { springs[p.ordinal].target = value }
    private fun smooth(x: Float) = (0.5 - 0.5 * kotlin.math.cos(PI * x)).toFloat()

    companion object {
        /** Above this the eye jumps instead of gliding. */
        const val JUMP = 0.22f
        const val INTERVAL_MIN = 2f
        const val INTERVAL_MAX = 7f
        const val DOUBLE_CHANCE = 0.16f
        const val ANTICIPATION = 0.13
        const val WAKE_UP_DURATION = 3.6
        private const val INHALES = 0.42f
        private val PARAMETERS = Parameter.entries.toTypedArray()
    }
}

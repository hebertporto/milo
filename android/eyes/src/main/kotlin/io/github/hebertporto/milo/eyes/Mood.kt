package io.github.hebertporto.milo.eyes

/** Everything that moves on the face. Each item has its own spring. E and D are the left and right sides of the screen. */
enum class Parameter(val neutral: Float, val frequency: Float, val damping: Float) {
    UPPER_LID_L(1f, 5.0f, 0.72f),
    UPPER_LID_R(1f, 4.8f, 0.72f),
    /** Negative raises the lower eyelid past the middle: the eye becomes a smiling arc. */
    LOWER_LID_L(1f, 4.5f, 0.75f),
    LOWER_LID_R(1f, 4.3f, 0.75f),
    /** Positive drops the outer corner: a worried expression. */
    TILT_L(0f, 4.0f, 0.70f),
    TILT_R(0f, 4.0f, 0.70f),
    /** 0 open, 1 closed. Separate from the blink, for sleep. */
    CLOSING_L(0f, 3.4f, 0.90f),
    CLOSING_R(0f, 3.2f, 0.90f),
    SIZE_L(1f, 3.6f, 0.52f),
    SIZE_R(1f, 3.5f, 0.52f),
    CURVE(0f, 4.0f, 0.65f),
    PUPIL(1f, 2.8f, 0.72f),
    BRIGHTNESS(1f, 1.6f, 1.0f),
    ROTATION(0f, 1.8f, 0.60f),
    HEIGHT(0f, 2.2f, 0.60f),
    MOUTH_CURVE(0.28f, 3.8f, 0.60f),
    MOUTH_OPENING(0f, 9.0f, 0.80f),
    MOUTH_WIDTH(1f, 4.2f, 0.65f),
    MOUTH_TILT(0f, 3.0f, 0.65f),
    COLOR_R(0.42f, 1.4f, 1.0f),
    COLOR_G(0.91f, 1.4f, 1.0f),
    COLOR_B(1.00f, 1.4f, 1.0f),
}

/** How the gaze wanders in each mood. X: -1 left to 1 right. Y: -1 up to 1 down. */
class GazeStyle(
    val centerX: Float = 0f,
    val centerY: Float = 0f,
    val reachX: Float = 0.6f,
    val reachY: Float = 0.3f,
    val pauseMin: Float = 0.6f,
    val pauseMax: Float = 2.4f,
    /** Chance of switching the side of the center, like someone searching for an answer. */
    val switchesSide: Float = 0f,
    val idle: Boolean = false,
)

enum class Mood(
    val label: String,
    val look: GazeStyle = GazeStyle(),
    /** Multiplies the speed of every spring: sleep is slow, a fright is fast. */
    val rhythm: Float = 1f,
    /** Shrinks before opening, like a jump that starts with a crouch. */
    val anticipates: Boolean = false,
    val breath: Float = 0.014f,
    val periodMin: Float = 4.2f,
    val periodMax: Float = 5.4f,
    vararg targets: Pair<Parameter, Float>,
) {
    ASLEEP(
        "Sleeping", GazeStyle(centerY = 0.25f, idle = true), rhythm = 0.38f,
        breath = 0.02f, periodMin = 5.4f, periodMax = 6f,
        targets = arrayOf(
            Parameter.CLOSING_L to 1f, Parameter.CLOSING_R to 1f, Parameter.BRIGHTNESS to 0.30f,
            Parameter.HEIGHT to 0.045f, Parameter.ROTATION to 2.5f, Parameter.SIZE_L to 0.95f, Parameter.SIZE_R to 0.95f,
            Parameter.MOUTH_CURVE to 0.14f, Parameter.MOUTH_WIDTH to 0.55f,
            Parameter.COLOR_R to 0.40f, Parameter.COLOR_G to 0.62f, Parameter.COLOR_B to 1f,
        ),
    ),
    WAKING("Waking up", GazeStyle(centerY = 0.15f, reachX = 0.35f, reachY = 0.1f, pauseMin = 0.7f, pauseMax = 1.3f), rhythm = 0.6f),
    ATTENTIVE("Awake"),
    LISTENING(
        "Listening", GazeStyle(reachX = 0.10f, reachY = 0.07f, pauseMin = 0.9f, pauseMax = 2.6f),
        targets = arrayOf(
            Parameter.SIZE_L to 1.07f, Parameter.SIZE_R to 1.05f, Parameter.PUPIL to 1.16f, Parameter.ROTATION to 5f,
            Parameter.BRIGHTNESS to 1.12f, Parameter.MOUTH_WIDTH to 0.62f, Parameter.MOUTH_CURVE to 0.20f,
            Parameter.COLOR_R to 0.42f, Parameter.COLOR_G to 1f, Parameter.COLOR_B to 0.86f,
        ),
    ),
    THINKING(
        "Thinking", GazeStyle(centerX = 0.62f, centerY = -0.62f, reachX = 0.22f, reachY = 0.16f, pauseMin = 0.7f, pauseMax = 1.9f, switchesSide = 0.28f),
        targets = arrayOf(
            Parameter.UPPER_LID_L to 0.84f, Parameter.UPPER_LID_R to 0.94f,
            Parameter.LOWER_LID_L to 0.66f, Parameter.LOWER_LID_R to 0.76f,
            Parameter.ROTATION to -3.5f, Parameter.MOUTH_CURVE to -0.05f, Parameter.MOUTH_WIDTH to 0.48f, Parameter.MOUTH_TILT to 0.12f,
            Parameter.COLOR_R to 0.66f, Parameter.COLOR_G to 0.78f, Parameter.COLOR_B to 1f,
        ),
    ),
    TALKING(
        "Talking", GazeStyle(reachX = 0.32f, reachY = 0.14f, pauseMin = 0.7f, pauseMax = 2.2f),
        targets = arrayOf(Parameter.BRIGHTNESS to 1.08f, Parameter.MOUTH_CURVE to 0.22f, Parameter.MOUTH_WIDTH to 0.9f),
    ),
    HAPPY(
        "Happy", GazeStyle(reachX = 0.3f, reachY = 0.1f, pauseMin = 0.8f, pauseMax = 2f), rhythm = 1.15f, anticipates = true,
        targets = arrayOf(
            Parameter.UPPER_LID_L to 0.60f, Parameter.UPPER_LID_R to 0.60f,
            Parameter.LOWER_LID_L to -0.24f, Parameter.LOWER_LID_R to -0.24f, Parameter.CURVE to 0.30f,
            Parameter.SIZE_L to 1.06f, Parameter.SIZE_R to 1.06f, Parameter.PUPIL to 0f, Parameter.BRIGHTNESS to 1.2f,
            Parameter.HEIGHT to -0.012f, Parameter.MOUTH_CURVE to 0.85f, Parameter.MOUTH_WIDTH to 1.25f, Parameter.MOUTH_OPENING to 0.22f,
            Parameter.COLOR_R to 1f, Parameter.COLOR_G to 0.84f, Parameter.COLOR_B to 0.46f,
        ),
    ),
    WORRIED(
        "Worried", GazeStyle(centerY = 0.18f, reachX = 0.45f, reachY = 0.14f, pauseMin = 0.35f, pauseMax = 1.2f), rhythm = 0.85f,
        targets = arrayOf(
            Parameter.TILT_L to 0.62f, Parameter.TILT_R to 0.62f,
            Parameter.LOWER_LID_L to 0.86f, Parameter.LOWER_LID_R to 0.86f, Parameter.PUPIL to 1.08f,
            Parameter.BRIGHTNESS to 0.86f, Parameter.MOUTH_CURVE to -0.50f, Parameter.MOUTH_WIDTH to 0.72f,
            Parameter.COLOR_R to 0.60f, Parameter.COLOR_G to 0.74f, Parameter.COLOR_B to 1f,
        ),
    ),
    IN_DOUBT(
        "Confused", GazeStyle(centerX = 0.28f, reachX = 0.2f, reachY = 0.12f, pauseMin = 0.7f, pauseMax = 1.8f, switchesSide = 0.2f),
        targets = arrayOf(
            Parameter.UPPER_LID_L to 0.42f, Parameter.LOWER_LID_L to 0.76f, Parameter.SIZE_L to 0.96f,
            Parameter.UPPER_LID_R to 1.08f, Parameter.SIZE_R to 1.09f, Parameter.ROTATION to 6f,
            Parameter.MOUTH_CURVE to -0.10f, Parameter.MOUTH_WIDTH to 0.6f, Parameter.MOUTH_TILT to -0.24f,
        ),
    ),
    SURPRISED(
        "Surprised", GazeStyle(reachX = 0.05f, reachY = 0.04f, pauseMin = 0.5f, pauseMax = 1f), rhythm = 1.45f, anticipates = true,
        targets = arrayOf(
            Parameter.UPPER_LID_L to 1.08f, Parameter.UPPER_LID_R to 1.08f, Parameter.SIZE_L to 1.10f, Parameter.SIZE_R to 1.10f,
            Parameter.PUPIL to 0.66f, Parameter.BRIGHTNESS to 1.25f, Parameter.HEIGHT to -0.03f,
            Parameter.MOUTH_OPENING to 0.62f, Parameter.MOUTH_WIDTH to 0.38f, Parameter.MOUTH_CURVE to 0f,
        ),
    );

    private val targets = FloatArray(Parameter.entries.size) { Parameter.entries[it].neutral }
        .also { a -> targets.forEach { (p, v) -> a[p.ordinal] = v } }

    fun target(p: Parameter) = targets[p.ordinal]
}

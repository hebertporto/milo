package io.github.hebertporto.milo.faces

/**
 * Decides what to do when the camera stops sending images. On the S9+, Android's camera service has
 * crashed and come back by itself, and the robot stayed awake and blind until someone reopened the app.
 * Attempts spread out, so a fault that does not go away does not turn into heat.
 */
class Recovery {
    enum class Action { WAIT, REDO, GIVE_UP }

    var attempts = 0
        private set
    private var lastSeen = 0L

    /** An image arrived. Only forgets the crashes after a while of seeing well: the camera may come back and crash again. */
    fun seeing(now: Long) { if (attempts > 0 && now - lastSeen >= STEADY_MS) attempts = 0 }

    /** There should be an image and there is none. Each answer other than WAIT counts as an attempt. */
    fun blind(now: Long): Action {
        // After a night with the camera off, it is another story.
        if (attempts > 0 && now - lastSeen >= ANOTHER_STORY_MS) attempts = 0
        if (attempts > 0 && now - lastSeen < WAITS_MS[minOf(attempts, WAITS_MS.size) - 1]) return Action.WAIT
        attempts++
        lastSeen = now
        return if (attempts > WAITS_MS.size - 1) Action.GIVE_UP else Action.REDO
    }

    companion object {
        /** Wait after the first attempt, the second, the third, and from then on. */
        private val WAITS_MS = longArrayOf(15_000, 30_000, 60_000, 300_000)
        private const val STEADY_MS = 60_000L
        private const val ANOTHER_STORY_MS = 900_000L
    }
}

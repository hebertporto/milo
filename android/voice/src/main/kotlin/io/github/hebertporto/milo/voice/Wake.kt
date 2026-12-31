package io.github.hebertporto.milo.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log

/**
 * Waits for "Hey Milo", "Hi Milo" or "Hello Milo" with the microphone open. "Milo" alone counts only when someone is in front of him: the name comes up in any conversation.
 * The sound is analyzed on the device and discarded: nothing is recorded or sent.
 * Call from the main thread. The speech recognizer may only open the microphone after [stop].
 */
class Wake(private val context: Context, /** There is a face in view now. Called from another thread. */ private val someoneInView: () -> Boolean = { false }, private val onWakeCall: (Call) -> Unit) {
    /** Numbers to tell a real call from a mistake later. No sound is kept. */
    data class Call(val score: Float, /** The loudest of the last 2 seconds. 0 is the microphone's maximum. */ val volumeDb: Int, /** Only the name, without "Hey". */ val nameOnly: Boolean = false)

    private class Listening(val line: Thread) { @Volatile var on = true }

    private val main = Handler(Looper.getMainLooper())
    private var current: Listening? = null
    /** Without a free microphone, waits before trying again. */
    private var nextAttempt = 0L

    /** Turns on or off. Repeating the same request does nothing. */
    fun waitFor(yes: Boolean) { if (!yes) stop() else if (current == null && SystemClock.elapsedRealtime() >= nextAttempt) begin() }

    /** Returns only with the microphone closed, or after a short limit. */
    fun stop() {
        val e = current ?: return
        current = null
        e.on = false
        e.line.join(CLOSE_MS)
        if (e.line.isAlive) Log.w(TAG, "Hey Milo: the microphone was slow to close")
    }

    private fun begin() {
        lateinit var e: Listening
        e = Listening(Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val wasCalled = try { listen(e) } catch (x: Exception) { Log.w(TAG, "Hey Milo stopped: ${x.javaClass.simpleName} ${x.message}"); null }
            main.post {
                // If it was already stopped or restarted, this result is old.
                if (current !== e) return@post
                current = null
                if (wasCalled != null) onWakeCall(wasCalled) else nextAttempt = SystemClock.elapsedRealtime() + TRY_MS
            }
        }, "hey-milo"))
        current = e
        e.line.start()
    }

    /** Null: asked to stop. The microphone is already closed on return. */
    private fun listen(e: Listening): Call? = detector(context).let { d -> synchronized(d) { listen(e, d) } }

    @SuppressLint("MissingPermission") // The caller checks the permission; without it the microphone just does not open.
    private fun listen(e: Listening, d: Detector): Call? {
        if (!e.on) return null
        d.restart()
        val trigger = Trigger()
        val ofName = Trigger(Trigger.NAME_LIMIT)
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE))
        try {
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "microphone did not open" }
            mic.startRecording()
            val sound = ShortArray(Detector.CHUNK)
            val volumes = IntArray(25) { -99 }
            var chunk = 0
            var spent = 0L; var laps = 0; var largest = 0f
            while (e.on) {
                var n = 0
                while (n < sound.size && e.on) {
                    val parsed = mic.read(sound, n, sound.size - n)
                    check(parsed > 0) { "reading $parsed" }
                    n += parsed
                }
                if (!e.on) return null
                volumes[chunk++ % volumes.size] = decibels(sound)
                val t = System.nanoTime()
                val score = d.listen(sound)
                // With nobody in view, the second network does not even run.
                val name = if (someoneInView()) d.ofName() else null
                spent += System.nanoTime() - t
                largest = maxOf(largest, score ?: 0f)
                if (trigger.called(score)) { Log.i(TAG, "Hey Milo: called, score ${"%.2f".format(score)}"); return Call(score ?: 0f, volumes.max()) }
                if (ofName.called(name)) { Log.i(TAG, "Milo: called by name, score ${"%.2f".format(name)}"); return Call(name ?: 0f, volumes.max(), nameOnly = true) }
                if (++laps == PER_MINUTE) {
                    Log.i(TAG, "Hey Milo: %.1f ms every 80 ms, best score %.2f".format(spent / 1e6 / laps, largest))
                    spent = 0; laps = 0; largest = 0f
                }
            }
            return null
        } finally {
            runCatching { mic.stop() }
            mic.release()
        }
    }

    private companion object {
        const val TAG = "MiloVoice"
        const val RATE = 16_000
        const val CLOSE_MS = 400L
        const val TRY_MS = 5_000L
        const val PER_MINUTE = 750

        /** Stays in memory: opening the networks for every conversation would delay the listening. */
        private var ready: Detector? = null

        @Synchronized fun detector(c: Context): Detector = ready ?: run {
            fun read(n: String) = c.applicationContext.assets.open(n).use { it.readBytes() }
            Detector(read("wake-mel.onnx"), read("wake-sound.onnx"), read("wake-milo.bin"), read("wake-name.bin")).also { ready = it }
        }
    }
}

internal fun decibels(sound: ShortArray): Int {
    val average = sound.sumOf { it.toDouble() * it } / sound.size
    return if (average < 1) -99 else (10 * kotlin.math.log10(average / (32768.0 * 32768.0))).toInt()
}

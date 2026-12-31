package io.github.hebertporto.milo.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.exp

/**
 * Says, every 80 ms of sound, how much the last two seconds resemble a call. Everything runs on the device.
 *
 * Sound → spectrum (mel) → a vector of 96 numbers per chunk → two small networks: one for "Hey", "Hi" and "Hello Milo", another that also accepts "Milo" alone.
 * The first two networks come from openWakeWord. Not to be used by two threads at once.
 */
internal class Detector(mel: ByteArray, sound: ByteArray, sentence: ByteArray, name: ByteArray) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1); setInterOpNumThreads(1) }
    private val melNetwork = environment.createSession(mel, options)
    private val soundNetwork = environment.createSession(sound, options)
    private val head = Head(sentence)
    private val nameHead = Head(name)

    /** The new chunk and the end of the previous one, which the spectrum needs to join them. */
    private val audio = FloatArray(CHUNK + SPLICE)
    private val spectrum = FloatArray(LINES * BANDS)
    private val vectors = FloatArray(WINDOW * VECTOR)
    private var chunks = 0

    /** Forgets what it heard. */
    fun restart() { chunks = 0; audio.fill(0f) }

    /** [sound]: [CHUNK] samples at 16 kHz. Returns 0 to 1, or null while it has not heard enough. */
    fun listen(sound: ShortArray): Float? {
        require(sound.size == CHUNK)
        audio.copyInto(audio, 0, CHUNK)
        for (i in sound.indices) audio[SPLICE + i] = sound[i].toFloat()
        chunks++
        // The first chunk has nothing to join to.
        if (chunks == 1) return null
        val lines = run(melNetwork, audio, longArrayOf(1, audio.size.toLong()))
        check(lines.size == NEW * BANDS) { "mel ${lines.size}" }
        push(spectrum, FloatArray(lines.size) { lines[it] / 10 + 2 })
        if ((chunks - 1) * NEW < LINES) return null
        push(vectors, run(soundNetwork, spectrum, longArrayOf(1, LINES.toLong(), BANDS.toLong(), 1)))
        return if (chunks >= WARM_UP) head.score(vectors) else null
    }

    /** The score of "Milo" alone for the same chunk [listen] just received. */
    fun ofName(): Float? = if (chunks >= WARM_UP) nameHead.score(vectors) else null

    private fun run(network: OrtSession, data: FloatArray, form: LongArray): FloatArray =
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), form).use { t ->
            network.run(mapOf(network.inputNames.first() to t)).use { r -> (r[0] as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also(b::get) } }
        }

    private fun push(queue: FloatArray, newItems: FloatArray) {
        queue.copyInto(queue, 0, newItems.size)
        newItems.copyInto(queue, queue.size - newItems.size)
    }

    override fun close() { melNetwork.close(); soundNetwork.close(); options.close() }

    companion object {
        const val CHUNK = 1280
        private const val SPLICE = 480
        private const val BANDS = 32
        /** Spectrum rows each chunk adds. */
        private const val NEW = 8
        private const val LINES = 76
        private const val VECTOR = 96
        private const val WINDOW = 16
        /** Chunks until the spectrum (10) and the vector window are full, plus the first. */
        const val WARM_UP = 1 + 10 + WINDOW - 1
    }
}

/** The network trained for the phrase: mean and deviation of each number, then simple layers. */
private class Head(bytes: ByteArray) {
    private class Layer(val enters: Int, val exits: Int, val weights: FloatArray, val base: FloatArray)
    private val average: FloatArray
    private val offset: FloatArray
    private val layers: List<Layer>

    init {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun numbers(n: Int) = FloatArray(n) { b.float }
        val howMany = b.int
        average = numbers(96); offset = numbers(96)
        layers = List(howMany) { val enters = b.int; val exits = b.int; Layer(enters, exits, numbers(enters * exits), numbers(exits)) }
    }

    fun score(vectors: FloatArray): Float {
        var x = FloatArray(vectors.size) { (vectors[it] - average[it % 96]) / offset[it % 96] }
        layers.forEachIndexed { i, c ->
            x = FloatArray(c.exits) { j ->
                var s = c.base[j]
                for (k in 0 until c.enters) s += x[k] * c.weights[j * c.enters + k]
                if (i < layers.lastIndex) maxOf(s, 0f) else s
            }
        }
        return 1 / (1 + exp(-x[0]))
    }
}

/**
 * A household sound may score high for an instant; "Hey Milo" holds the score for almost half a second.
 * Five of seven 80 ms chunks count. After answering, it rests.
 */
internal class Trigger(private val limit: Float = LIMIT, private val restTime: Int = 25) {
    private val recentOnes = ArrayDeque<Boolean>()
    private var pause = 0

    fun called(score: Float?): Boolean {
        if (pause > 0) { pause--; return false }
        recentOnes.addLast(score != null && score >= limit)
        if (recentOnes.size > WINDOW) recentOnes.removeFirst()
        if (recentOnes.count { it } < NEEDS) return false
        recentOnes.clear(); pause = restTime
        return true
    }

    companion object { const val LIMIT = 0.7f; /** "Milo" alone is short and comes up in conversation: only with near certainty. */ const val NAME_LIMIT = 0.98f; const val NEEDS = 5; const val WINDOW = 7 }
}

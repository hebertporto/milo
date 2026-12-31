package io.github.hebertporto.milo.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Runs the real networks, on the computer, with synthetic voices that were not in the training. */
class DetectorTest {
    private fun network(n: String) = File("src/main/assets/$n").readBytes()
    private val detector = Detector(network("wake-mel.onnx"), network("wake-sound.onnx"), network("wake-milo.bin"), network("wake-name.bin"))
    private fun sound(n: String): List<ShortArray> {
        val b = ByteBuffer.wrap(javaClass.getResource("/$n.pcm")!!.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(b.remaining()).also(b::get).toList().chunked(Detector.CHUNK).map { it.toShortArray() }
    }
    private fun expected(n: String) = javaClass.getResource("/$n.txt")!!.readText().trim().lines().map { it.toFloat() }
    /** On the phone the microphone closes when he answers. Here the calls come back to back, so the rest is shorter than the pause between them. */
    private fun served(n: String): Int { val g = Trigger(restTime = 10); return sound(n).count { g.called(detector.listen(it)) } }

    private fun answeredToName(n: String): Int { val g = Trigger(Trigger.NAME_LIMIT, restTime = 10); return sound(n).count { detector.listen(it); g.called(detector.ofName()) } }

    @Test fun `gives the same scores as training`() {
        for (n in listOf("calls", "name", "conversation")) {
            detector.restart()
            val scores = mutableListOf<Float>(); val ofName = mutableListOf<Float>()
            for (p in sound(n)) { detector.listen(p)?.let(scores::add); detector.ofName()?.let(ofName::add) }
            for ((correct, obtained) in listOf(expected(n) to scores, expected("$n-name") to ofName)) {
                assertEquals(correct.size, obtained.size)
                for (i in obtained.indices) assertEquals("$n $i", correct[i], obtained[i], 0.02f)
            }
        }
    }

    @Test fun `answers Hey, Hi and Hello Milo and ignores conversation`() {
        assertEquals(6, served("calls"))
        detector.restart()
        assertEquals(0, served("conversation"))
    }

    @Test fun `just Milo is the name network's job`() {
        // One of the three voices also passes the other network. Measured on 150: 2 pass it, 121 pass the name one.
        assertEquals(1, served("name"))
        detector.restart()
        assertEquals(3, answeredToName("name"))
        detector.restart()
        assertEquals(0, answeredToName("conversation"))
    }

    @Test fun `silence does not call`() {
        assertFalse(List(100) { ShortArray(Detector.CHUNK) }.any { (detector.listen(it) ?: 0f) > 0.5f })
    }

    @Test fun `a short high-scoring sound is not enough, and after answering it rests`() {
        val g = Trigger()
        repeat(4) { assertFalse(g.called(0.99f)) }; repeat(3) { assertFalse(g.called(0.1f)) }
        repeat(2) { assertFalse(g.called(0.99f)) }; assertFalse(g.called(null)); repeat(2) { assertFalse(g.called(0.85f)) }; assertTrue(g.called(0.9f))
        assertFalse(List(25) { g.called(1f) }.any { it })
        repeat(4) { assertFalse(g.called(1f)) }; assertTrue(g.called(1f))
    }

    @Test fun `volume in decibels`() {
        assertEquals(-99, decibels(ShortArray(1280))); assertEquals(0, decibels(ShortArray(1280) { Short.MIN_VALUE })); assertEquals(-20, decibels(ShortArray(1280) { 3276 }))
    }
}

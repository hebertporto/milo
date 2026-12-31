package io.github.hebertporto.milo.eyes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class FaceTest {
    private val dt = 1f / 60f

    private fun values(q: Frame) = listOf(
        q.left.upperLid, q.rightSide.upperLid, q.left.lowerLid, q.rightSide.lowerLid,
        q.left.tilt, q.rightSide.tilt, q.left.size, q.rightSide.size, q.curve, q.pupil, q.brightness,
        q.mouthCurve, q.mouthWidth, q.mouthTilt, q.r, q.g, q.b, q.height, q.faceX, q.faceY, q.rotationDeg / 6f,
    )

    @Test fun `the spring gives the same result at 30, 60 and 120 frames`() {
        fun at(fps: Int) = Spring(0f, 4f, 0.6f).also { m -> m.target = 1f; repeat(fps / 2) { m.advance(1f / fps) } }.value
        assertEquals(at(60), at(30), 1e-3f)
        assertEquals(at(60), at(120), 1e-3f)
    }

    @Test fun `changing mood never jumps, in every pair`() {
        // Compares each step with half the step: a jump does not shrink when the time does.
        for (from in Mood.entries) for (toward in Mood.entries) {
            fun largestStep(fps: Int): Float {
                val r = Face(Random(7), from)
                repeat(fps) { r.advance(1f / fps) }
                r.requestMood(toward)
                var before = values(r.frame)
                var largest = 0f
                repeat(fps * 2) {
                    r.advance(1f / fps)
                    val later = values(r.frame)
                    before.zip(later).forEach { (a, b) -> largest = maxOf(largest, abs(a - b)) }
                    before = later
                }
                return largest
            }
            val whole = largestStep(480); val half = largestStep(960)
            assertTrue("$from to $toward: step $whole, with half the time $half", half < 0.012f || half < whole * 0.62f)
        }
    }

    @Test fun `the blink keeps its timings and overshoots a little on opening`() {
        val r = Random(1)
        repeat(2000) {
            val p = Blink.draw(0.0, r)
            assertTrue(p.closes in 0.070f..0.100f)
            assertEquals(0.030f, p.holds, 0f)
            assertTrue(p.opens in 0.160f..0.240f)
            assertTrue(abs(p.delayL - p.delayR) in 0.0099f..0.0201f)
            assertEquals(1f, p.closing(p.closes + 0.01f), 0f)
            val smallest = (0..400).minOf { i -> p.closing(i / 1000f) }
            assertTrue("overflow $smallest", smallest in -0.08f..-0.02f)
            assertEquals(0f, p.closing(p.closes + p.holds + p.opens - 1e-5f), 1e-3f)
        }
    }

    @Test fun `intervals between blinks stay between 2 and 7 seconds and vary`() {
        val r = Face(Random(3))
        val starts = mutableListOf<Double>()
        var lastSeen: Blink? = null
        repeat(60 * 60 * 30) {
            r.advance(dt)
            r.blink?.let { p -> if (p !== lastSeen) { starts += p.start; lastSeen = p } }
        }
        val intervals = starts.zipWithNext { a, b -> b - a }
        val doubles = intervals.count { it < 1.0 }
        val normal = mutableListOf<Double>()
        var base = starts.first()
        starts.drop(1).forEach { if (it - base >= 1.0) { normal += it - base; base = it } }
        assertTrue("min ${normal.min()} max ${normal.max()}", normal.min() >= 1.98 && normal.max() <= 7.05)
        assertTrue("doubles $doubles of ${starts.size}", doubles.toFloat() / starts.size in 0.07f..0.22f)
        assertTrue(normal.map { (it * 10).toInt() }.toSet().size > 20)
    }

    @Test fun `breathing goes from 1 to 2 percent in 4 to 6 seconds`() {
        for (h in Mood.entries) {
            assertTrue(h.breath in 0.01f..0.02f)
            assertTrue(h.periodMin >= 4f && h.periodMax <= 6f)
        }
        val r = Face(Random(5))
        var largest = 0f; var smallest = 1f
        repeat(60 * 12) { r.advance(dt); largest = maxOf(largest, r.frame.breath); smallest = minOf(smallest, r.frame.breath) }
        assertEquals(0.014f, largest - smallest, 0.001f)
    }

    @Test fun `happy and surprised shrink before growing`() {
        for (h in listOf(Mood.HAPPY, Mood.SURPRISED)) {
            val r = Face(Random(2)); repeat(60) { r.advance(dt) }
            r.requestMood(h)
            val t = List(60) { r.advance(dt); r.frame.left.size }
            assertTrue("$h ${t.min()}", t.min() < 0.97f)
            assertTrue(t.max() > 1.05f && t.indexOf(t.min()) < t.indexOf(t.max()))
        }
    }

    @Test fun `waking ends attentive, and asleep the eyes stay closed`() {
        val r = Face(Random(4), Mood.ASLEEP)
        repeat(300) { r.advance(dt); assertTrue(r.frame.left.closing > 0.99f) }
        r.requestMood(Mood.WAKING)
        repeat(60 * 5) { r.advance(dt) }
        assertEquals(Mood.ATTENTIVE, r.mood)
    }

    @Test fun `the gaze jumps fast and then rests`() {
        val r = Face(Random(9))
        var idle = 0; val total = 60 * 60
        var before = 0f; var peak = 0f
        repeat(total) {
            r.advance(dt)
            val v = abs(r.frame.lookX - before) / dt; before = r.frame.lookX
            if (v < 0.05f) idle++
            peak = maxOf(peak, v)
        }
        assertTrue("idle ${idle * 100 / total}%", idle > total * 0.6)
        assertTrue("peak $peak", peak > 5f)
    }

    @Test fun `the outline never crosses itself in any mood`() {
        val c = Outline()
        for (h in Mood.entries) {
            val r = Face(Random(11), h)
            repeat(60 * 20) {
                r.advance(dt)
                for ((o, outside) in listOf(r.frame.left to -1f, r.frame.rightSide to 1f)) {
                    c.prepare(o, r.frame.curve, outside)
                    for (i in -20..20) assertTrue("$h", c.lowerEdge(i / 20f) - c.upperEdge(i / 20f) >= -1e-4f)
                }
            }
        }
    }

    @Test fun `a long pause does not break the animation`() {
        val r = Face(Random(6)); r.requestMood(Mood.HAPPY); r.advance(600f); repeat(120) { r.advance(dt) }
        assertTrue(values(r.frame).all { it.isFinite() && abs(it) < 3f })
    }

    @Test fun `follows the person smoothly and stays alive`() {
        val r = Face(Random(5), Mood.ATTENTIVE)
        repeat(60) { r.advance(1 / 60f) }
        var largest = 0f; var near = 0; var before = 0f; var blinks = 0; var blinking = false
        val seenPeople = HashSet<Int>()
        for (i in 0 until 40 * 60) {
            // The camera reports about seven times a second; the person walks slowly back and forth.
            val x = 0.7f * kotlin.math.sin(i / 60f * 0.6f)
            if (i % 9 == 0) r.follow(x, -0.2f)
            r.advance(1 / 60f)
            if (i > 60) { largest = maxOf(largest, kotlin.math.abs(r.frame.lookX - before)); if (kotlin.math.abs(r.frame.lookX - x) < 0.2f) near++ }
            before = r.frame.lookX
            seenPeople += (r.frame.lookY * 200).toInt()
            if (r.blink != null && !blinking) blinks++
            blinking = r.blink != null
        }
        assertTrue("follows in ${near * 100 / 2340}% of the time", near > 2340 * 0.85)
        assertTrue("largest step in one frame: $largest", largest < 0.2f)
        assertTrue("gaze too still", seenPeople.size > 10)
        assertTrue("blinked $blinks times", blinks in 5..25)
        r.stopFollowing()
        var far = 0
        repeat(20 * 60) { r.advance(1 / 60f); if (kotlin.math.abs(r.frame.lookY + 0.2f) > 0.12f) far++ }
        assertTrue("did not go back to wandering", far > 100)
    }

    @Test fun `asleep he follows nobody`() {
        val r = Face(Random(5), Mood.ASLEEP)
        r.follow(0.8f, 0f)
        repeat(300) { r.advance(1 / 60f) }
        assertTrue(kotlin.math.abs(r.frame.lookX) < 0.05f)
    }
}

package io.github.hebertporto.milo.faces

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class FacesTest {
    /** A vector with the requested similarity to the axis [axis]. The rest goes to an axis of its own. */
    private fun v(axis: Int, score: Float = 1f, rest: Int = 30) =
        FloatArray(32).also { it[axis] = score; it[rest] = sqrt(1 - score * score) }

    private val mia = Person("a", "Mia", Role.ADULT, listOf(v(0)))
    private val leo = Person("l", "Léo", Role.CHILD, listOf(v(1)))
    private val family = listOf(mia, leo)
    private val here = Place(0.5f, 0.5f, 0.3f)

    private fun Sentinel.see(now: Long, vararg xs: Pair<Place, FloatArray>): WhoIsHere {
        track(xs.map { it.first }, now).forEachIndexed { i, t -> if (needsComparison(t, now)) vote(t, Comparer.compare(xs[i].second, family), now) }
        return complete(now)
    }

    @Test fun `compares with certainty, doubt and unknown`() {
        assertEquals(Certainty.SURE, Comparer.compare(v(0, 0.7f), family).certainty)
        assertEquals(Certainty.DOUBT, Comparer.compare(v(0, 0.42f), family).certainty)
        assertEquals(Certainty.UNKNOWN, Comparer.compare(v(0, 0.2f), family).certainty)
        assertEquals(Certainty.UNKNOWN, Comparer.compare(v(0), emptyList()).certainty)
        val betweenBoth = Comparer.normalize(FloatArray(32).also { it[0] = 1f; it[1] = 0.96f })
        assertEquals("similar siblings stay in doubt", Certainty.DOUBT, Comparer.compare(betweenBoth, family).certainty)
    }

    @Test fun `only affirms after three images`() {
        val s = Sentinel()
        assertTrue(s.see(0, here to v(0, 0.7f)).people.isEmpty())
        assertTrue(s.see(200, here to v(0, 0.7f)).people.isEmpty())
        val q = s.see(400, here to v(0, 0.7f))
        assertEquals("Mia", q.people.single().person.name)
        assertEquals(400L, q.people.single().arrivedAt)
    }

    @Test fun `one bad image does not swap the person, three do`() {
        val s = Sentinel()
        for (i in 0..2) s.see(i * 200L, here to v(0, 0.7f))
        var t = 400L
        var q = WhoIsHere()
        fun pass(x: FloatArray, times: Int) = repeat(times) { t += 200; q = s.see(t, here to x) }
        pass(v(0, 0.7f), 16)
        pass(v(1, 0.8f), 1); assertEquals("Mia", q.people.single().person.name)
        pass(v(0, 0.8f), 16); assertEquals("Mia", q.people.single().person.name)
        pass(v(1, 0.8f), 22); assertEquals("Léo", q.people.single().person.name)
    }

    @Test fun `follows someone walking by and records the distance`() {
        val end = mutableListOf<Track>()
        val s = Sentinel { end += it }
        var q = WhoIsHere()
        // One meter per second, sideways, at three meters: the face takes 6% of the width.
        for (i in 0..5) q = s.see(i * 220L, Place(0.1f + i * 0.09f, 0.5f, 0.06f + i * 0.002f) to v(0, 0.6f))
        assertEquals(1, q.faces); assertEquals("Mia", q.people.single().person.name)
        s.see(5_000)
        val t = end.single()
        assertEquals(440L, t.recognizedAt!! - t.appearedAt); assertEquals(0.064f, t.widthWhenRecognized!!, 0.001f)
    }

    @Test fun `whoever takes another's place is checked at once`() {
        val s = Sentinel(); var q = WhoIsHere()
        for (i in 0..5) q = s.see(i * 200L, here to v(0, 0.7f))
        assertEquals("Mia", q.people.single().person.name)
        // Mia leaves and Léo appears nearby, a second later.
        for (i in 0..5) q = s.see(2_000 + i * 200L, Place(0.8f, 0.5f, 0.3f) to v(1, 0.7f))
        assertEquals("Léo", q.people.single().person.name)
    }

    @Test fun `a lookalike who takes the place does not get the name`() {
        val s = Sentinel(); var q = WhoIsHere()
        for (i in 0..5) q = s.see(i * 200L, here to v(0, 0.8f))
        for (i in 6..7) q = s.see(i * 200L, here to v(0, 0.45f))
        assertEquals("two doubts do not bring it down", 1, q.people.size)
        for (i in 8..40) q = s.see(i * 200L, here to v(0, 0.45f))
        assertTrue(q.people.isEmpty()); assertEquals(1, q.inDoubt)
    }

    @Test fun `stranger and doubt only after eight images`() {
        val s = Sentinel(); var q = WhoIsHere()
        for (i in 0..6) q = s.see(i * 200L, here to v(5))
        assertEquals(0, q.unknown); assertEquals(1, q.faces)
        q = s.see(1400, here to v(5)); assertEquals(1, q.unknown)
        val d = Sentinel()
        for (i in 0..7) q = d.see(i * 200L, here to v(0, 0.42f))
        assertEquals(1, q.inDoubt); assertTrue(q.people.isEmpty())
    }

    @Test fun `two people at the same time, each on their own track`() {
        val s = Sentinel(); var q = WhoIsHere()
        val there = Place(0.15f, 0.5f, 0.2f); val here = Place(0.8f, 0.5f, 0.2f)
        for (i in 0..3) q = if (i % 2 == 0) s.see(i * 200L, there to v(0, .7f), here to v(1, .7f)) else s.see(i * 200L, here to v(1, .7f), there to v(0, .7f))
        assertEquals(setOf("Mia", "Léo"), q.people.map { it.person.name }.toSet()); assertEquals(2, q.faces)
    }

    @Test fun `leaving and coming right back is not a new arrival, coming back later is`() {
        val s = Sentinel()
        fun arrive(t: Long): Long { var q = WhoIsHere(); for (i in 0..2) q = s.see(t + i * 200, here to v(0, 0.7f)); return q.people.single().arrivedAt }
        val firstOne = arrive(0)
        assertTrue(s.see(5000).people.isEmpty())
        assertEquals(firstOne, arrive(30_000))
        assertEquals(400_400L, arrive(400_000))
    }

    /** An average 3D face, in centimeters, rotated and projected. Positive degrees: to the image's right and up. */
    private fun points(rotation: Double, rises: Double, tips: Double = 0.0): FloatArray {
        val g = Math.toRadians(rotation); val c = Math.toRadians(rises); val r = Math.toRadians(tips)
        val p = listOf(Triple(-3.15, 0.0, 0.0), Triple(3.15, 0.0, 0.0), Triple(0.0, 3.6, 3.5), Triple(-2.45, 6.7, 0.4), Triple(2.45, 6.7, 0.4))
        return p.flatMap { (x, y, z) ->
            val y1 = y * cos(c) - z * sin(c); val z1 = y * sin(c) + z * cos(c)
            val x2 = x * cos(g) + z1 * sin(g)
            listOf((x2 * cos(r) - y1 * sin(r)).toFloat() * 20 + 300, (x2 * sin(r) + y1 * cos(r)).toFloat() * 20 + 300)
        }.toFloatArray()
    }

    private fun face(rotation: Double = 0.0, rises: Double = 0.0, width: Float = 0.4f, light: Float = 120f, sharpness: Float = 500f, x: Float = 0.5f) =
        CameraFace(x, 0.5f, width, Pose.from(points(rotation, rises)), light, sharpness)

    @Test fun `the pose does not change with a tilted head`() {
        val a = Pose.from(points(20.0, 0.0)); val b = Pose.from(points(20.0, 0.0, tips = 18.0))
        assertEquals(a.rotation, b.rotation, 0.01f); assertEquals(a.climb, b.climb, 0.01f)
    }

    private fun EnrollmentGuide.keep(r: CameraFace, from: Long, by: Long, a: FloatArray = v(0)): Long {
        var t = from
        while (t < from + by) { look(listOf(r), t) { a }; t += 60 }
        return t
    }

    @Test fun `the whole enrollment advances with the right turns`() {
        val g = EnrollmentGuide(); var t = 0L
        val script = listOf(0.0 to 0.0, 25.0 to 0.0, -25.0 to 0.0, 0.0 to 15.0, 0.0 to -15.0, 0.0 to 0.0)
        for ((i, r) in script.withIndex()) {
            assertEquals(Step.entries[i], g.state.step)
            t = g.keep(face(r.first, r.second), t, 750)
            assertTrue("step $i: ${g.state}", g.state.confirmed)
            t = g.keep(face(), t, 900)
        }
        assertTrue(g.state.ready); assertEquals(5, g.signatures.size)
    }

    @Test fun `turning the wrong way does not confirm`() {
        val g = EnrollmentGuide()
        var t = g.keep(face(), 0, 1800)
        assertEquals(Step.RIGHT, g.state.step)
        t = g.keep(face(-25.0), t, 3000)
        assertFalse(g.state.confirmed); assertEquals(Notice.TO_TARGET, g.state.notice); assertTrue(g.state.pointX!! < -0.5f)
        t = g.keep(face(7.0), t, 3000); assertFalse(g.state.confirmed)
        g.keep(face(25.0), t, 750); assertTrue(g.state.confirmed)
    }

    @Test fun `explains what is missing`() {
        fun notice(vararg r: CameraFace) = EnrollmentGuide().look(r.toList(), 0) { error("should not compare") }.notice
        assertEquals(Notice.SEARCHING, notice())
        assertEquals(Notice.ONLY_ONE, notice(face(), face()))
        assertEquals(Notice.CLOSER, notice(face(width = 0.1f)))
        assertEquals(Notice.IN_THE_MIDDLE, notice(face(x = 0.8f)))
        assertEquals(Notice.DARK, notice(face(light = 20f)))
        assertEquals(Notice.FACING, notice(face(rotation = 25.0)))
        assertEquals(Notice.IDLE, notice(face(sharpness = 5f)))
    }

    @Test fun `another person does not slip into the middle of the enrollment`() {
        val g = EnrollmentGuide()
        val t = g.keep(face(), 0, 1800)
        g.keep(face(25.0), t, 2000, a = v(3))
        assertFalse(g.state.confirmed); assertEquals(Notice.ANOTHER_PERSON, g.state.notice)
    }

    @Test fun `skip only appears after a delay and never on the front step`() {
        val g = EnrollmentGuide()
        g.look(emptyList(), 0) { v(0) }
        assertFalse(g.look(emptyList(), 20_000) { v(0) }.canSkip)
        g.skip(); assertEquals(Step.FRONT, g.state.step); assertNull(g.state.pointX)
        val t = g.keep(face(), 21_000, 1800)
        assertFalse(g.state.canSkip)
        g.keep(face(), t, 10_500); assertTrue(g.state.canSkip)
        g.skip(); assertEquals(Step.LEFT, g.state.step)
    }

    @Test fun `the eyes point to the right side of the screen`() {
        val a = 4f / 3f
        assertTrue("the raw image's left is the screen's right", Look.toward(Place(0.1f, 0.6f, 0.05f), a).x > 0.5f)
        assertTrue(Look.toward(Place(0.9f, 0.6f, 0.05f), a).x < -0.5f)
        assertTrue(Look.toward(Place(0.5f, 0.2f, 0.05f), a).y < -0.3f)
        val far = Look.toward(Place(0.5f, a / 2, 0.03f), a); val near = Look.toward(Place(0.5f, a / 2, 0.4f), a)
        assertEquals(0f, far.y, 0.05f); assertTrue("up close, someone level with the camera is above the eyes", near.y < -0.15f)
    }

    @Test fun `looks at the closest and peeks at the other now and then`() {
        val s = Sentinel(); val at = Attention(kotlin.random.Random(4))
        val ls = listOf(Place(0.2f, 0.6f, 0.1f), Place(0.8f, 0.6f, 0.2f))
        val choices = (0..600).map { i -> val t = i * 100L; at.choose(s.track(ls, t).zip(ls), t)!!.x }
        assertEquals(0.8f, choices.first(), 0f)
        val nearby = choices.count { it == 0.8f } / 601f
        assertTrue("$nearby", nearby in 0.65f..0.95f)
        assertNull(at.choose(emptyList(), 70_000))
    }

    /** A fake camera: brightness follows the scene's light, with cameras' usual curve. */
    private fun brightness(a: Exposure.Setting, scene: Double) = (255 * Math.pow((a.timeNs * a.iso * scene).coerceAtMost(1.0), 1 / 2.2)).toFloat()

    @Test fun `trades a long photo for sensitivity, with the brightness measured on the S9`() {
        val a = Exposure(50, 3200, 100_000, 100_000_000).begin(33_300_000, 133)
        assertEquals(Exposure.SHORT, a.timeNs); assertEquals(531, a.iso)
    }

    @Test fun `gets the brightness right from sun to night without oscillating`() {
        for ((name, scene) in mapOf("sun" to 1e-8, "day" to 4e-10, "lamp" to 3e-11, "night" to 1e-11)) {
            val e = Exposure(50, 3200, 100_000, 100_000_000)
            var a = e.begin(33_300_000, 133)
            repeat(12) { e.correct(brightness(a, scene))?.let { n -> a = n } }
            assertEquals(name, 112f, brightness(a, scene), 24f)
            repeat(5) { assertNull("$name oscillates", e.correct(brightness(a, scene))) }
            if (name == "day") assertTrue("$a", a.timeNs <= Exposure.SHORT)
        }
    }

    @Test fun `in the dark it stops at the limit`() {
        val e = Exposure(50, 1600, 100_000, 100_000_000); var a = e.begin(33_300_000, 1600)
        repeat(10) { e.correct(3f)?.let { a = it } }
        assertEquals(Exposure.Setting(Exposure.SHORT * 4, 1600), a); assertNull(e.correct(3f))
    }

    /** Asks every 10 s, as the app does, and returns at which second each attempt happened. */
    private fun Recovery.blindedBy(ofS: Int, untilS: Int) = (ofS..untilS step 10).mapNotNull { s -> blind(s * 1_000L).takeIf { it != Recovery.Action.WAIT }?.let { s to it } }

    @Test fun `a dead camera is rebuilt three times, then asks for a restart, ever more slowly`() {
        val t = Recovery().blindedBy(100, 1_000)
        assertEquals(listOf(100, 120, 150, 210, 510, 810), t.map { it.first })
        assertEquals(List(3) { Recovery.Action.REDO } + List(3) { Recovery.Action.GIVE_UP }, t.map { it.second })
    }

    @Test fun `a camera that returns and soon drops does not reset the count`() {
        val r = Recovery()
        assertEquals(Recovery.Action.REDO, r.blind(100_000))
        r.seeing(110_000)
        assertEquals(1, r.attempts); assertEquals(Recovery.Action.WAIT, r.blind(110_000))
        assertEquals(Recovery.Action.REDO, r.blind(120_000)); assertEquals(2, r.attempts)
        r.seeing(180_000)
        assertEquals(0, r.attempts); assertEquals(Recovery.Action.REDO, r.blind(190_000)); assertEquals(1, r.attempts)
    }

    @Test fun `after the night it starts again by rebuilding`() {
        val r = Recovery(); r.blindedBy(100, 600)
        assertEquals(Recovery.Action.REDO, r.blind(30_000_000))
    }

    @Test fun `says why it did not compare`() {
        assertEquals(Discard.FAR, Filter.byPlace(30f, 0f))
        assertEquals(Discard.SIDEWAYS, Filter.byPlace(500f, -0.6f)); assertNull(Filter.byPlace(500f, 0.4f))
        assertEquals(Discard.DARK, Filter.byPhoto(20f, 5f)); assertEquals(Discard.LIGHT, Filter.byPhoto(250f, 5f))
        assertEquals(Discard.BLURRY, Filter.byPhoto(120f, 24f)); assertNull(Filter.byPhoto(120f, 25f))
    }

    @Test fun `rests the camera with nobody around and returns at once with a face`() {
        val e = Economy()
        assertEquals(false, e.save(false, 5_000)); assertEquals(false, e.save(false, 24_000))
        assertTrue(e.save(false, 25_000)); assertTrue(e.save(false, 90_000))
        assertEquals(false, e.save(true, 91_000)); assertEquals(false, e.save(false, 110_000)); assertTrue(e.save(false, 111_000))
    }

    @Test fun `chooses among the rates the camera offers`() {
        val f = listOf(8 to 15, 15 to 15, 10 to 24, 10 to 30, 24 to 24, 30 to 30, 60 to 60)
        assertEquals(30 to 30, Economy.full(f)); assertEquals(15 to 15, Economy.saved(f))
        assertNull(Economy.saved(listOf(7 to 30, 30 to 30, 5 to 5)))
    }
}

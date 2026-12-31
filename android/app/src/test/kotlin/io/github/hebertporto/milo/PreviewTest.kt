package io.github.hebertporto.milo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import io.github.hebertporto.milo.eyes.Mood
import io.github.hebertporto.milo.eyes.Face
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.nio.ByteBuffer
import kotlin.random.Random

/** Uses the app's own engine and painter, with the real Skia. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-port-xhdpi")
class PreviewTest {
    private val width = 540
    private val height = 1110

    @Test fun `each mood draws a face inside the screen`() {
        val painter = FacePainter()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (h in Mood.entries) {
            val r = Face(Random(3), h)
            repeat(130) { r.advance(1 / 60f) }
            bmp.eraseColor(Color.BLACK)
            painter.draw(Canvas(bmp), width.toFloat(), height.toFloat(), r.frame)
            var lit = 0
            for (x in 0 until width step 4) for (y in 0 until height step 4) if (Color.luminance(bmp.getPixel(x, y)) > 0.05f) lit++
            assertTrue("$h lit $lit pixels", lit > 150)
            for (x in 0 until width) assertTrue("$h touches the edge", Color.luminance(bmp.getPixel(x, 0)) < 0.05f && Color.luminance(bmp.getPixel(x, height - 1)) < 0.05f)
            for (y in 0 until height) assertTrue("$h touches the side", Color.luminance(bmp.getPixel(0, y)) < 0.05f && Color.luminance(bmp.getPixel(width - 1, y)) < 0.05f)
            System.getProperty("preview")?.let { File(it, "${h.ordinal}_$h.png").outputStream().use { s -> bmp.compress(Bitmap.CompressFormat.PNG, 90, s) } }
        }
    }

    @Test fun `the screen opens`() {
        // The animation asks for frames without end; paused, the clock only moves when the test says so.
        ShadowChoreographer.setPaused(true)
        val c = Robolectric.buildActivity(FaceActivity::class.java).setup()
        assertTrue(c.get().window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        c.pause().stop().destroy()
    }

    @Test fun `the whole wander fits on the screen`() {
        val painter = FacePainter()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val q = Face(Random(3), Mood.SURPRISED).also { r -> repeat(130) { r.advance(1 / 60f) } }.frame
        for (s in listOf(-1f, 1f)) {
            q.wanderX = s; q.wanderY = s; q.drift = s; q.faceX = s; q.faceY = s
            bmp.eraseColor(Color.BLACK)
            painter.draw(Canvas(bmp), width.toFloat(), height.toFloat(), q)
            for (x in 0 until width) for (y in listOf(0, height - 1)) assertTrue("wander $s leaves the screen", Color.luminance(bmp.getPixel(x, y)) < 0.05f)
        }
    }

    @Test fun `with the panel open the whole face stays above it`() {
        val painter = FacePainter()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // On the S9+, the panel starts at y=1400 of 2220. The same proportion applies here, at the worst point of the drift.
        val top = height * 1400 / 2220
        for (h in Mood.entries) {
            val q = Face(Random(3), h).also { r -> repeat(130) { r.advance(1 / 60f) } }.frame
            for (s in listOf(-1f, 1f)) {
                q.wanderY = s; q.drift = s
                bmp.eraseColor(Color.BLACK)
                painter.draw(Canvas(bmp), width.toFloat(), height.toFloat(), q, free = top.toFloat())
                for (x in 0 until width) {
                    assertTrue("$h goes over the top", Color.luminance(bmp.getPixel(x, 0)) < 0.05f)
                    for (y in top until height) assertTrue("$h enters the panel", Color.luminance(bmp.getPixel(x, y)) < 0.05f)
                }
            }
        }
    }

    @Test fun `turned to the list, the face stays up and the eye on that side shrinks`() {
        val painter = FacePainter()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // Speech starts at 270 of 360 points of width.
        val speech = width * 284 / 360 // The band starts at 270; the first line is below this.
        for (h in Mood.entries) {
            val r = Face(Random(3), h).apply { pin(floatArrayOf(0.6f, 1f)) }
            repeat(130) { r.advance(1 / 60f) }
            for (s in listOf(-1f, 1f)) {
                r.frame.wanderX = s; r.frame.wanderY = s
                bmp.eraseColor(Color.BLACK)
                painter.draw(Canvas(bmp), width.toFloat(), height.toFloat(), r.frame, docking = 1f, rotation = FacePainter.TURN)
                for (x in 0 until width) { assertTrue("$h goes over the top", Color.luminance(bmp.getPixel(x, 0)) < 0.05f); for (y in speech until height) assertTrue("$h covers the speech at $y", Color.luminance(bmp.getPixel(x, y)) < 0.05f) }
                for (y in 0 until height) assertTrue("$h goes over the side", Color.luminance(bmp.getPixel(0, y)) < 0.05f)
            }
            if (h == Mood.ATTENTIVE) {
                fun width(from: Int, until: Int) = (from until until).count { x -> (0 until speech).any { y -> Color.luminance(bmp.getPixel(x, y)) > 0.4f } }
                val middle = (60 until 380).minBy { x -> (0 until width * 170 / 360).count { y -> Color.luminance(bmp.getPixel(x, y)) > 0.4f } + if (x in 130..300) 0 else 999 }
                assertTrue("the eye nearest the list is the one that recedes", width(0, middle) > width(middle, width) * 1.15f)
            }
        }
    }

    @Test fun `installing does not change the home screen, only the button does`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val initial = HomeScreen(app)
        assertTrue(!initial.available && !initial.chosen)
        initial.offer()
        assertTrue(initial.available)
        initial.undo()
        assertTrue(!initial.available && !initial.chosen)
    }

    /** gradle :app:testReleaseUnitTest -Dpreview=/folder --tests '*film*' writes raw BGRA frames for ffmpeg. */
    @Test fun `preview film`() {
        val folder = System.getProperty("preview")
        assumeNotNull(folder)
        val painter = FacePainter()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val screen = Canvas(bmp)
        val bytes = ByteBuffer.allocate(width * height * 4)
        val r = Face(Random(21), Mood.ASLEEP)
        val script = listOf(
            2.5f to Mood.WAKING, 11f to Mood.LISTENING, 15f to Mood.THINKING, 20f to Mood.TALKING, 25f to Mood.HAPPY,
            29.5f to Mood.IN_DOUBT, 34f to Mood.WORRIED, 38.5f to Mood.SURPRISED, 43f to Mood.ASLEEP,
        )
        var next = 0
        File(folder, "film.bgra").outputStream().buffered(1 shl 20).use { output ->
            for (i in 0 until 47 * 60) {
                if (next < script.size && i / 60f >= script[next].first) r.requestMood(script[next++].second)
                r.advance(1 / 60f)
                bmp.eraseColor(Color.BLACK)
                painter.draw(screen, width.toFloat(), height.toFloat(), r.frame)
                bytes.rewind(); bmp.copyPixelsToBuffer(bytes); output.write(bytes.array())
            }
        }
    }
}

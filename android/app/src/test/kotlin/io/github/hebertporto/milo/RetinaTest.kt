package io.github.hebertporto.milo

import io.github.hebertporto.milo.camera.Image
import io.github.hebertporto.milo.camera.Retina
import io.github.hebertporto.milo.faces.Certainty
import io.github.hebertporto.milo.faces.Comparer
import io.github.hebertporto.milo.faces.Role
import io.github.hebertporto.milo.faces.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File

/**
 * Runs the real models on the computer, with photos from outside the project:
 * gradle :app:testReleaseUnitTest --tests '*RetinaTest*' -Dphotos=/folder
 * The folder has one file per photo, named "person_number.jpg".
 */
class RetinaTest {
    private fun rgba(bgr: Mat) = Mat().also { Imgproc.cvtColor(bgr, it, Imgproc.COLOR_BGR2RGBA) }

    @Test fun `the upright chunk equals that of the whole upright image`() {
        nu.pattern.OpenCV.loadLocally()
        val sideways = Mat(48, 64, CvType.CV_8UC4).also { Core.randu(it, 0.0, 255.0) }
        val turns = mapOf(0 to null, 90 to Core.ROTATE_90_CLOCKWISE, 180 to Core.ROTATE_180, 270 to Core.ROTATE_90_COUNTERCLOCKWISE)
        for ((degrees, rotation) in turns) {
            val whole = Mat().also { Imgproc.cvtColor(sideways, it, Imgproc.COLOR_RGBA2BGR) }.let { b -> if (rotation == null) b else Mat().also { Core.rotate(b, it, rotation) } }
            val i = Image(sideways, degrees)
            assertEquals(whole.cols() to whole.rows(), i.width to i.height)
            assertEquals("$degrees degrees", 0.0, Core.norm(i.chunk(5, 9, 20, 13), whole.submat(Rect(5, 9, 20, 13)), Core.NORM_INF), 0.0)
            val p = Mat(); i.shrinkTo(64, p)
            assertEquals(0.0, Core.norm(p, whole, Core.NORM_INF), 0.0)
        }
    }

    @Test fun `recognizes each one and mixes nobody up`() {
        val folder = System.getProperty("photos")
        assumeNotNull(folder)
        nu.pattern.OpenCV.loadLocally()
        val retina = Retina("src/main/assets/yunet.onnx", "src/main/assets/sface.onnx")
        val photos = File(folder!!).listFiles()!!.filter { it.extension == "jpg" }.sorted().mapNotNull { f ->
            val im = Image(rgba(Imgcodecs.imread(f.path)), 0)
            retina.find(im, 320).firstOrNull()?.let { a -> f.name.substringBefore('_') to retina.sign(retina.crop(im, a)) }
        }.groupBy({ it.first }, { it.second }).filter { it.value.size >= 2 }
        assertTrue("found only ${photos.size} people", photos.size >= 5)
        // Half of the photos enroll, the other half test.
        val family = photos.map { (name, a) -> Person(name, name, Role.ADULT, a.take((a.size + 1) / 2).take(5)) }
        val tests = photos.flatMap { (name, a) -> a.drop((a.size + 1) / 2).map { name to it } }
        val accounts = tests.groupingBy { (name, a) ->
            val p = Comparer.compare(a, family); if (p.certainty == Certainty.SURE && p.person!!.id != name) "WRONG" else p.certainty.name
        }.eachCount()
        val strangers = tests.groupingBy { (name, a) -> Comparer.compare(a, family.filter { it.id != name }).certainty }.eachCount()
        println("RETINA people=${family.size} photos=${tests.size} known=$accounts strangers=$strangers")
        assertEquals(null, accounts["WRONG"])
        assertEquals("a stranger was accepted", null, strangers[Certainty.SURE])
        assertTrue((accounts["PAIRED"] ?: 0) >= tests.size * 0.9)
    }

    /** The device's whole path: a large frame, lying down, with a small face in the middle. */
    @Test fun `finds and recognizes a small face in a sideways camera frame`() {
        val folder = System.getProperty("photos")
        assumeNotNull(folder)
        nu.pattern.OpenCV.loadLocally()
        val retina = Retina("src/main/assets/yunet.onnx", "src/main/assets/sface.onnx")
        val photos = File(folder!!).listFiles()!!.filter { it.extension == "jpg" }.sorted().filterIndexed { i, _ -> i % 5 == 0 }
        for ((width, height, side) in listOf(Triple(1920, 2560, 640), Triple(960, 1280, 480), Triple(960, 1280, 320))) for (px in listOf(32, 40, 50, 60, 90)) {
            var foundCount = 0; var right = 0; var ms = 0L
            for (f in photos) {
                val near = Image(rgba(Imgcodecs.imread(f.path)), 0)
                val a = retina.find(near, 320).first()
                val signature = retina.sign(retina.crop(near, a))
                val small = Mat(); val e = px / a.width.toDouble()
                Imgproc.resize(Imgcodecs.imread(f.path), small, Size(), e, e, Imgproc.INTER_AREA)
                val frame = Mat(height, width, CvType.CV_8UC3, Scalar(96.0, 104.0, 110.0))
                val w = minOf(small.cols(), width); val h = minOf(small.rows(), height)
                small.submat(Rect(0, 0, w, h)).copyTo(frame.submat(Rect((width - w) / 2, (height - h) / 2, w, h)))
                val rotated = Mat().also { Core.rotate(frame, it, Core.ROTATE_90_CLOCKWISE) }
                val img = Image(rgba(rotated), 270)
                val t = System.nanoTime()
                val b = retina.find(img, side).firstOrNull()
                ms += (System.nanoTime() - t) / 1_000_000
                if (b != null && kotlin.math.abs(b.width - px) < px * 0.4f) {
                    foundCount++
                    if (Comparer.similarity(signature, retina.sign(retina.crop(img, b))) >= Comparer.SURE) right++
                }
            }
            println("RETINA frame=${width}x$height search=$side face=${px}px: found $foundCount and recognized $right of ${photos.size}, ${ms / photos.size} ms")
            if (px >= 90) { assertEquals(photos.size, foundCount); assertEquals(photos.size, right) }
        }
    }
}

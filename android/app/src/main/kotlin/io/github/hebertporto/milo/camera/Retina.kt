package io.github.hebertporto.milo.camera

import io.github.hebertporto.milo.faces.Comparer
import io.github.hebertporto.milo.faces.Pose
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import org.opencv.objdetect.FaceRecognizerSF

/** A face found in the image, in full-image pixels. */
class Found(val x: Float, val y: Float, val width: Float, val height: Float, val points: FloatArray, val certainty: Float = 1f) {
    val pose = Pose.from(points)
}

/** A face's aligned crop and what is known about it before comparing. */
class Crop(val image: Mat, val light: Float, val sharpness: Float)

/**
 * Finds faces (YuNet) and computes each one's signature (SFace), all on the phone.
 * Knows nothing of Android and cannot be used by two threads at once.
 */
class Retina(yunetPath: String, sfacePath: String) {
    private val detector = FaceDetectorYN.create(yunetPath, "", Size(320.0, 320.0), 0.75f, 0.3f, 50)
    private val recognizer = FaceRecognizerSF.create(sfacePath, "")
    private val shrinkTo = Mat()
    private val output = Mat()
    private val gray = Mat()
    private val edges = Mat()
    private val average = MatOfDouble()
    private val offset = MatOfDouble()

    init {
        // A single thread: the others stay free for the animation.
        Core.setNumThreads(1)
    }

    /**
     * Searches a small copy, which is fast, and answers in full-image measurements. The largest come first.
     * The detector only sees faces about 10 pixels wide in the copy: a larger [side] finds people farther away and takes longer.
     */
    fun find(image: Image, side: Int): List<Found> {
        image.shrinkTo(side, shrinkTo)
        val scale = shrinkTo.cols() / image.width.toFloat()
        detector.inputSize = shrinkTo.size()
        detector.detect(shrinkTo, output)
        val line = FloatArray(15)
        return (0 until output.rows()).map { i ->
            output.get(i, 0, line)
            Found(line[0] / scale, line[1] / scale, line[2] / scale, line[3] / scale, FloatArray(10) { line[4 + it] / scale }, line[14])
        }.sortedByDescending { it.width }
    }

    /** Brightness of the last small copy: of the face [a], if any, because with a window behind that is what matters; otherwise, of everything. */
    fun brightness(image: Image, a: Found?): Float {
        val e = shrinkTo.cols() / image.width.toFloat()
        val part = a?.let {
            val x = (it.x * e).toInt().coerceIn(0, shrinkTo.cols() - 2); val y = (it.y * e).toInt().coerceIn(0, shrinkTo.rows() - 2)
            shrinkTo.submat(Rect(x, y, (it.width * e).toInt().coerceIn(2, shrinkTo.cols() - x), (it.height * e).toInt().coerceIn(2, shrinkTo.rows() - y)))
        }
        val m = Core.mean(part ?: shrinkTo).`val`
        part?.release()
        return (0.114 * m[0] + 0.587 * m[1] + 0.299 * m[2]).toFloat()
    }

    /** Uses only the piece around the face, with the original pixels. */
    fun crop(image: Image, a: Found): Crop {
        val x = (a.x - a.width * 0.6f).toInt().coerceIn(0, image.width - 2); val y = (a.y - a.height * 0.6f).toInt().coerceIn(0, image.height - 2)
        val l = (a.width * 2.2f).toInt().coerceIn(2, image.width - x); val h = (a.height * 2.2f).toInt().coerceIn(2, image.height - y)
        val chunk = image.chunk(x, y, l, h)
        val points = FloatArray(10) { a.points[it] - if (it % 2 == 0) x else y }
        return crop(chunk, Found(a.x - x, a.y - y, a.width, a.height, points)).also { chunk.release() }
    }

    private fun crop(bgr: Mat, a: Found): Crop {
        val line = Mat(1, 15, CvType.CV_32F)
        line.put(0, 0, floatArrayOf(a.x, a.y, a.width, a.height) + a.points + 1f)
        val cropped = Mat()
        recognizer.alignCrop(bgr, line, cropped)
        line.release()
        Imgproc.cvtColor(cropped, gray, Imgproc.COLOR_BGR2GRAY)
        val light = Core.mean(gray).`val`[0].toFloat()
        Imgproc.Laplacian(gray, edges, CvType.CV_64F)
        Core.meanStdDev(edges, average, offset)
        val d = offset.get(0, 0)[0]
        return Crop(cropped, light, (d * d).toFloat())
    }

    /** 128 numbers that describe the face. The photo cannot be rebuilt from the app. */
    fun sign(r: Crop): FloatArray {
        val m = Mat()
        recognizer.feature(r.image, m)
        return FloatArray(m.cols()).also { m.get(0, 0, it); m.release() }.let(Comparer::normalize)
    }
}

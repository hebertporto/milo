package io.github.hebertporto.milo.camera

import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * The image as it leaves the camera, lying down and in RGBA. Converts and turns upright only what is used:
 * on a five-megapixel image, doing that to everything would cost more than finding the face.
 * Sizes and positions are always those of the upright image.
 */
class Image(private val rgba: Mat, private val degrees: Int) {
    private val sideways = degrees == 90 || degrees == 270
    val width = if (sideways) rgba.rows() else rgba.cols()
    val height = if (sideways) rgba.cols() else rgba.rows()

    fun shrinkTo(side: Int, destination: Mat) {
        val e = minOf(1.0, side.toDouble() / maxOf(rgba.cols(), rgba.rows()))
        val smallest = Mat()
        Imgproc.resize(rgba, smallest, Size(Math.round(rgba.cols() * e).toDouble(), Math.round(rgba.rows() * e).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        upright(smallest, destination)
        smallest.release()
    }

    fun chunk(x: Int, y: Int, l: Int, h: Int): Mat {
        val r = when (degrees) {
            90 -> Rect(y, rgba.rows() - x - l, h, l)
            180 -> Rect(rgba.cols() - x - l, rgba.rows() - y - h, l, h)
            270 -> Rect(rgba.cols() - y - h, x, h, l)
            else -> Rect(x, y, l, h)
        }
        val part = rgba.submat(r)
        return Mat().also { upright(part, it); part.release() }
    }

    private fun upright(from: Mat, toward: Mat) {
        val rotation = when (degrees) { 90 -> Core.ROTATE_90_CLOCKWISE; 180 -> Core.ROTATE_180; 270 -> Core.ROTATE_90_COUNTERCLOCKWISE; else -> null }
        if (rotation == null) return Imgproc.cvtColor(from, toward, Imgproc.COLOR_RGBA2BGR)
        val bgr = Mat()
        Imgproc.cvtColor(from, bgr, Imgproc.COLOR_RGBA2BGR)
        Core.rotate(bgr, toward, rotation)
        bgr.release()
    }
}

package br.casa.robo.camera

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
class Imagem(private val rgba: Mat, private val graus: Int) {
    private val deitada = graus == 90 || graus == 270
    val largura = if (deitada) rgba.rows() else rgba.cols()
    val altura = if (deitada) rgba.cols() else rgba.rows()

    fun pequena(lado: Int, destino: Mat) {
        val e = minOf(1.0, lado.toDouble() / maxOf(rgba.cols(), rgba.rows()))
        val menor = Mat()
        Imgproc.resize(rgba, menor, Size(Math.round(rgba.cols() * e).toDouble(), Math.round(rgba.rows() * e).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        emPe(menor, destino)
        menor.release()
    }

    fun pedaco(x: Int, y: Int, l: Int, h: Int): Mat {
        val r = when (graus) {
            90 -> Rect(y, rgba.rows() - x - l, h, l)
            180 -> Rect(rgba.cols() - x - l, rgba.rows() - y - h, l, h)
            270 -> Rect(rgba.cols() - y - h, x, h, l)
            else -> Rect(x, y, l, h)
        }
        val parte = rgba.submat(r)
        return Mat().also { emPe(parte, it); parte.release() }
    }

    private fun emPe(de: Mat, para: Mat) {
        val giro = when (graus) { 90 -> Core.ROTATE_90_CLOCKWISE; 180 -> Core.ROTATE_180; 270 -> Core.ROTATE_90_COUNTERCLOCKWISE; else -> null }
        if (giro == null) return Imgproc.cvtColor(de, para, Imgproc.COLOR_RGBA2BGR)
        val bgr = Mat()
        Imgproc.cvtColor(de, bgr, Imgproc.COLOR_RGBA2BGR)
        Core.rotate(bgr, para, giro)
        bgr.release()
    }
}

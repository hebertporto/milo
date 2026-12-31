package br.casa.robo.camera

import br.casa.robo.rostos.Comparador
import br.casa.robo.rostos.Pose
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
class Achado(val x: Float, val y: Float, val largura: Float, val altura: Float, val pontos: FloatArray, val certeza: Float = 1f) {
    val pose = Pose.de(pontos)
}

/** A face's aligned crop and what is known about it before comparing. */
class Recorte(val imagem: Mat, val luz: Float, val nitidez: Float)

/**
 * Finds faces (YuNet) and computes each one's signature (SFace), all on the phone.
 * Knows nothing of Android and cannot be used by two threads at once.
 */
class Retina(caminhoYunet: String, caminhoSface: String) {
    private val detector = FaceDetectorYN.create(caminhoYunet, "", Size(320.0, 320.0), 0.75f, 0.3f, 50)
    private val reconhecedor = FaceRecognizerSF.create(caminhoSface, "")
    private val pequena = Mat()
    private val saida = Mat()
    private val cinza = Mat()
    private val bordas = Mat()
    private val media = MatOfDouble()
    private val desvio = MatOfDouble()

    init {
        // A single thread: the others stay free for the animation.
        Core.setNumThreads(1)
    }

    /**
     * Searches a small copy, which is fast, and answers in full-image measurements. The largest come first.
     * The detector only sees faces about 10 pixels wide in the copy: a larger [lado] finds people farther away and takes longer.
     */
    fun achar(imagem: Imagem, lado: Int): List<Achado> {
        imagem.pequena(lado, pequena)
        val escala = pequena.cols() / imagem.largura.toFloat()
        detector.inputSize = pequena.size()
        detector.detect(pequena, saida)
        val linha = FloatArray(15)
        return (0 until saida.rows()).map { i ->
            saida.get(i, 0, linha)
            Achado(linha[0] / escala, linha[1] / escala, linha[2] / escala, linha[3] / escala, FloatArray(10) { linha[4 + it] / escala }, linha[14])
        }.sortedByDescending { it.largura }
    }

    /** Brightness of the last small copy: of the face [a], if any, because with a window behind that is what matters; otherwise, of everything. */
    fun brilho(imagem: Imagem, a: Achado?): Float {
        val e = pequena.cols() / imagem.largura.toFloat()
        val parte = a?.let {
            val x = (it.x * e).toInt().coerceIn(0, pequena.cols() - 2); val y = (it.y * e).toInt().coerceIn(0, pequena.rows() - 2)
            pequena.submat(Rect(x, y, (it.largura * e).toInt().coerceIn(2, pequena.cols() - x), (it.altura * e).toInt().coerceIn(2, pequena.rows() - y)))
        }
        val m = Core.mean(parte ?: pequena).`val`
        parte?.release()
        return (0.114 * m[0] + 0.587 * m[1] + 0.299 * m[2]).toFloat()
    }

    /** Uses only the piece around the face, with the original pixels. */
    fun recortar(imagem: Imagem, a: Achado): Recorte {
        val x = (a.x - a.largura * 0.6f).toInt().coerceIn(0, imagem.largura - 2); val y = (a.y - a.altura * 0.6f).toInt().coerceIn(0, imagem.altura - 2)
        val l = (a.largura * 2.2f).toInt().coerceIn(2, imagem.largura - x); val h = (a.altura * 2.2f).toInt().coerceIn(2, imagem.altura - y)
        val pedaco = imagem.pedaco(x, y, l, h)
        val pontos = FloatArray(10) { a.pontos[it] - if (it % 2 == 0) x else y }
        return recortar(pedaco, Achado(a.x - x, a.y - y, a.largura, a.altura, pontos)).also { pedaco.release() }
    }

    private fun recortar(bgr: Mat, a: Achado): Recorte {
        val linha = Mat(1, 15, CvType.CV_32F)
        linha.put(0, 0, floatArrayOf(a.x, a.y, a.largura, a.altura) + a.pontos + 1f)
        val recorte = Mat()
        reconhecedor.alignCrop(bgr, linha, recorte)
        linha.release()
        Imgproc.cvtColor(recorte, cinza, Imgproc.COLOR_BGR2GRAY)
        val luz = Core.mean(cinza).`val`[0].toFloat()
        Imgproc.Laplacian(cinza, bordas, CvType.CV_64F)
        Core.meanStdDev(bordas, media, desvio)
        val d = desvio.get(0, 0)[0]
        return Recorte(recorte, luz, (d * d).toFloat())
    }

    /** 128 numbers that describe the face. The photo cannot be rebuilt from the app. */
    fun assinar(r: Recorte): FloatArray {
        val m = Mat()
        reconhecedor.feature(r.imagem, m)
        return FloatArray(m.cols()).also { m.get(0, 0, it); m.release() }.let(Comparador::normalizar)
    }
}

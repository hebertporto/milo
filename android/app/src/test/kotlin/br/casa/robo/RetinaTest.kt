package br.casa.robo

import br.casa.robo.camera.Imagem
import br.casa.robo.camera.Retina
import br.casa.robo.rostos.Certeza
import br.casa.robo.rostos.Comparador
import br.casa.robo.rostos.Papel
import br.casa.robo.rostos.Pessoa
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
 * gradle :app:testReleaseUnitTest --tests '*RetinaTest*' -Dfotos=/folder
 * The folder has one file per photo, named "person_number.jpg".
 */
class RetinaTest {
    private fun rgba(bgr: Mat) = Mat().also { Imgproc.cvtColor(bgr, it, Imgproc.COLOR_BGR2RGBA) }

    @Test fun `o pedaco em pe e igual ao da imagem inteira em pe`() {
        nu.pattern.OpenCV.loadLocally()
        val deitada = Mat(48, 64, CvType.CV_8UC4).also { Core.randu(it, 0.0, 255.0) }
        val giros = mapOf(0 to null, 90 to Core.ROTATE_90_CLOCKWISE, 180 to Core.ROTATE_180, 270 to Core.ROTATE_90_COUNTERCLOCKWISE)
        for ((graus, giro) in giros) {
            val inteira = Mat().also { Imgproc.cvtColor(deitada, it, Imgproc.COLOR_RGBA2BGR) }.let { b -> if (giro == null) b else Mat().also { Core.rotate(b, it, giro) } }
            val i = Imagem(deitada, graus)
            assertEquals(inteira.cols() to inteira.rows(), i.largura to i.altura)
            assertEquals("$graus graus", 0.0, Core.norm(i.pedaco(5, 9, 20, 13), inteira.submat(Rect(5, 9, 20, 13)), Core.NORM_INF), 0.0)
            val p = Mat(); i.pequena(64, p)
            assertEquals(0.0, Core.norm(p, inteira, Core.NORM_INF), 0.0)
        }
    }

    @Test fun `reconhece cada um e nao confunde`() {
        val pasta = System.getProperty("fotos")
        assumeNotNull(pasta)
        nu.pattern.OpenCV.loadLocally()
        val retina = Retina("src/main/assets/yunet.onnx", "src/main/assets/sface.onnx")
        val fotos = File(pasta!!).listFiles()!!.filter { it.extension == "jpg" }.sorted().mapNotNull { f ->
            val im = Imagem(rgba(Imgcodecs.imread(f.path)), 0)
            retina.achar(im, 320).firstOrNull()?.let { a -> f.name.substringBefore('_') to retina.assinar(retina.recortar(im, a)) }
        }.groupBy({ it.first }, { it.second }).filter { it.value.size >= 2 }
        assertTrue("achou só ${fotos.size} pessoas", fotos.size >= 5)
        // Half of the photos enroll, the other half test.
        val familia = fotos.map { (nome, a) -> Pessoa(nome, nome, Papel.ADULTO, a.take((a.size + 1) / 2).take(5)) }
        val testes = fotos.flatMap { (nome, a) -> a.drop((a.size + 1) / 2).map { nome to it } }
        val contas = testes.groupingBy { (nome, a) ->
            val p = Comparador.comparar(a, familia); if (p.certeza == Certeza.CERTO && p.pessoa!!.id != nome) "ERRADO" else p.certeza.name
        }.eachCount()
        val estranhos = testes.groupingBy { (nome, a) -> Comparador.comparar(a, familia.filter { it.id != nome }).certeza }.eachCount()
        println("RETINA pessoas=${familia.size} fotos=${testes.size} conhecidos=$contas estranhos=$estranhos")
        assertEquals(null, contas["ERRADO"])
        assertEquals("um estranho foi aceito", null, estranhos[Certeza.CERTO])
        assertTrue((contas["CERTO"] ?: 0) >= testes.size * 0.9)
    }

    /** The device's whole path: a large frame, lying down, with a small face in the middle. */
    @Test fun `acha e reconhece um rosto pequeno num quadro deitado da camera`() {
        val pasta = System.getProperty("fotos")
        assumeNotNull(pasta)
        nu.pattern.OpenCV.loadLocally()
        val retina = Retina("src/main/assets/yunet.onnx", "src/main/assets/sface.onnx")
        val fotos = File(pasta!!).listFiles()!!.filter { it.extension == "jpg" }.sorted().filterIndexed { i, _ -> i % 5 == 0 }
        for ((largura, altura, lado) in listOf(Triple(1920, 2560, 640), Triple(960, 1280, 480), Triple(960, 1280, 320))) for (px in listOf(32, 40, 50, 60, 90)) {
            var achou = 0; var certo = 0; var ms = 0L
            for (f in fotos) {
                val perto = Imagem(rgba(Imgcodecs.imread(f.path)), 0)
                val a = retina.achar(perto, 320).first()
                val assinatura = retina.assinar(retina.recortar(perto, a))
                val pequeno = Mat(); val e = px / a.largura.toDouble()
                Imgproc.resize(Imgcodecs.imread(f.path), pequeno, Size(), e, e, Imgproc.INTER_AREA)
                val quadro = Mat(altura, largura, CvType.CV_8UC3, Scalar(96.0, 104.0, 110.0))
                val w = minOf(pequeno.cols(), largura); val h = minOf(pequeno.rows(), altura)
                pequeno.submat(Rect(0, 0, w, h)).copyTo(quadro.submat(Rect((largura - w) / 2, (altura - h) / 2, w, h)))
                val deitado = Mat().also { Core.rotate(quadro, it, Core.ROTATE_90_CLOCKWISE) }
                val img = Imagem(rgba(deitado), 270)
                val t = System.nanoTime()
                val b = retina.achar(img, lado).firstOrNull()
                ms += (System.nanoTime() - t) / 1_000_000
                if (b != null && kotlin.math.abs(b.largura - px) < px * 0.4f) {
                    achou++
                    if (Comparador.semelhanca(assinatura, retina.assinar(retina.recortar(img, b))) >= Comparador.CERTO) certo++
                }
            }
            println("RETINA quadro=${largura}x$altura busca=$lado rosto=${px}px: achou $achou e reconheceu $certo de ${fotos.size}, ${ms / fotos.size} ms")
            if (px >= 90) { assertEquals(fotos.size, achou); assertEquals(fotos.size, certo) }
        }
    }
}

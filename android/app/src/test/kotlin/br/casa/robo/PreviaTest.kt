package br.casa.robo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import br.casa.robo.olhos.Humor
import br.casa.robo.olhos.Rosto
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
class PreviaTest {
    private val largura = 540
    private val altura = 1110

    @Test fun `cada humor desenha um rosto dentro da tela`() {
        val pintor = PintorDoRosto()
        val bmp = Bitmap.createBitmap(largura, altura, Bitmap.Config.ARGB_8888)
        for (h in Humor.entries) {
            val r = Rosto(Random(3), h)
            repeat(130) { r.avancar(1 / 60f) }
            bmp.eraseColor(Color.BLACK)
            pintor.desenhar(Canvas(bmp), largura.toFloat(), altura.toFloat(), r.quadro)
            var acesos = 0
            for (x in 0 until largura step 4) for (y in 0 until altura step 4) if (Color.luminance(bmp.getPixel(x, y)) > 0.05f) acesos++
            assertTrue("$h acendeu $acesos pontos", acesos > 150)
            for (x in 0 until largura) assertTrue("$h encosta na borda", Color.luminance(bmp.getPixel(x, 0)) < 0.05f && Color.luminance(bmp.getPixel(x, altura - 1)) < 0.05f)
            for (y in 0 until altura) assertTrue("$h encosta no lado", Color.luminance(bmp.getPixel(0, y)) < 0.05f && Color.luminance(bmp.getPixel(largura - 1, y)) < 0.05f)
            System.getProperty("previa")?.let { File(it, "${h.ordinal}_$h.png").outputStream().use { s -> bmp.compress(Bitmap.CompressFormat.PNG, 90, s) } }
        }
    }

    @Test fun `a tela abre`() {
        // The animation asks for frames without end; paused, the clock only moves when the test says so.
        ShadowChoreographer.setPaused(true)
        val c = Robolectric.buildActivity(RostoActivity::class.java).setup()
        assertTrue(c.get().window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        c.pause().stop().destroy()
    }

    @Test fun `o passeio inteiro cabe na tela`() {
        val pintor = PintorDoRosto()
        val bmp = Bitmap.createBitmap(largura, altura, Bitmap.Config.ARGB_8888)
        val q = Rosto(Random(3), Humor.SURPRESO).also { r -> repeat(130) { r.avancar(1 / 60f) } }.quadro
        for (s in listOf(-1f, 1f)) {
            q.passeioX = s; q.passeioY = s; q.deriva = s; q.rostoX = s; q.rostoY = s
            bmp.eraseColor(Color.BLACK)
            pintor.desenhar(Canvas(bmp), largura.toFloat(), altura.toFloat(), q)
            for (x in 0 until largura) for (y in listOf(0, altura - 1)) assertTrue("passeio $s sai da tela", Color.luminance(bmp.getPixel(x, y)) < 0.05f)
        }
    }

    @Test fun `com o painel aberto o rosto inteiro fica acima dele`() {
        val pintor = PintorDoRosto()
        val bmp = Bitmap.createBitmap(largura, altura, Bitmap.Config.ARGB_8888)
        // On the S9+, the panel starts at y=1400 of 2220. The same proportion applies here, at the worst point of the drift.
        val topo = altura * 1400 / 2220
        for (h in Humor.entries) {
            val q = Rosto(Random(3), h).also { r -> repeat(130) { r.avancar(1 / 60f) } }.quadro
            for (s in listOf(-1f, 1f)) {
                q.passeioY = s; q.deriva = s
                bmp.eraseColor(Color.BLACK)
                pintor.desenhar(Canvas(bmp), largura.toFloat(), altura.toFloat(), q, livre = topo.toFloat())
                for (x in 0 until largura) {
                    assertTrue("$h sai por cima", Color.luminance(bmp.getPixel(x, 0)) < 0.05f)
                    for (y in topo until altura) assertTrue("$h entra no painel", Color.luminance(bmp.getPixel(x, y)) < 0.05f)
                }
            }
        }
    }

    @Test fun `virado para a lista, o rosto fica no alto e o olho de la encolhe`() {
        val pintor = PintorDoRosto()
        val bmp = Bitmap.createBitmap(largura, altura, Bitmap.Config.ARGB_8888)
        // Speech starts at 270 of 360 points of width.
        val fala = largura * 284 / 360 // The band starts at 270; the first line is below this.
        for (h in Humor.entries) {
            val r = Rosto(Random(3), h).apply { fixar(floatArrayOf(0.6f, 1f)) }
            repeat(130) { r.avancar(1 / 60f) }
            for (s in listOf(-1f, 1f)) {
                r.quadro.passeioX = s; r.quadro.passeioY = s
                bmp.eraseColor(Color.BLACK)
                pintor.desenhar(Canvas(bmp), largura.toFloat(), altura.toFloat(), r.quadro, encaixe = 1f, giro = PintorDoRosto.GIRO)
                for (x in 0 until largura) { assertTrue("$h sai por cima", Color.luminance(bmp.getPixel(x, 0)) < 0.05f); for (y in fala until altura) assertTrue("$h cobre a fala em $y", Color.luminance(bmp.getPixel(x, y)) < 0.05f) }
                for (y in 0 until altura) assertTrue("$h sai pelo lado", Color.luminance(bmp.getPixel(0, y)) < 0.05f)
            }
            if (h == Humor.ATENTO) {
                fun largura(de: Int, ate: Int) = (de until ate).count { x -> (0 until fala).any { y -> Color.luminance(bmp.getPixel(x, y)) > 0.4f } }
                val meio = (60 until 380).minBy { x -> (0 until largura * 170 / 360).count { y -> Color.luminance(bmp.getPixel(x, y)) > 0.4f } + if (x in 130..300) 0 else 999 }
                assertTrue("o olho mais perto da lista é o que se afasta", largura(0, meio) > largura(meio, largura) * 1.15f)
            }
        }
    }

    @Test fun `instalar nao muda a tela inicial, so o botao`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val inicial = TelaInicial(app)
        assertTrue(!inicial.disponivel && !inicial.escolhida)
        inicial.oferecer()
        assertTrue(inicial.disponivel)
        inicial.desfazer()
        assertTrue(!inicial.disponivel && !inicial.escolhida)
    }

    /** gradle :app:testReleaseUnitTest -Dprevia=/folder --tests '*filme*' writes raw BGRA frames for ffmpeg. */
    @Test fun `filme de previa`() {
        val pasta = System.getProperty("previa")
        assumeNotNull(pasta)
        val pintor = PintorDoRosto()
        val bmp = Bitmap.createBitmap(largura, altura, Bitmap.Config.ARGB_8888)
        val tela = Canvas(bmp)
        val bytes = ByteBuffer.allocate(largura * altura * 4)
        val r = Rosto(Random(21), Humor.DORMINDO)
        val roteiro = listOf(
            2.5f to Humor.ACORDANDO, 11f to Humor.OUVINDO, 15f to Humor.PENSANDO, 20f to Humor.FALANDO, 25f to Humor.FELIZ,
            29.5f to Humor.EM_DUVIDA, 34f to Humor.PREOCUPADO, 38.5f to Humor.SURPRESO, 43f to Humor.DORMINDO,
        )
        var proximo = 0
        File(pasta, "filme.bgra").outputStream().buffered(1 shl 20).use { saida ->
            for (i in 0 until 47 * 60) {
                if (proximo < roteiro.size && i / 60f >= roteiro[proximo].first) r.pedirHumor(roteiro[proximo++].second)
                r.avancar(1 / 60f)
                bmp.eraseColor(Color.BLACK)
                pintor.desenhar(tela, largura.toFloat(), altura.toFloat(), r.quadro)
                bytes.rewind(); bmp.copyPixelsToBuffer(bytes); saida.write(bytes.array())
            }
        }
    }
}

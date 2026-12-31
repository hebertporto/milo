package br.casa.robo.olhos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class RostoTest {
    private val dt = 1f / 60f

    private fun valores(q: Quadro) = listOf(
        q.esquerdo.palpebraCima, q.direito.palpebraCima, q.esquerdo.palpebraBaixo, q.direito.palpebraBaixo,
        q.esquerdo.inclinacao, q.direito.inclinacao, q.esquerdo.tamanho, q.direito.tamanho, q.curva, q.pupila, q.brilho,
        q.bocaCurva, q.bocaLargura, q.bocaInclinacao, q.r, q.g, q.b, q.altura, q.rostoX, q.rostoY, q.rotacao / 6f,
    )

    @Test fun `mola da o mesmo resultado a 30, 60 e 120 quadros`() {
        fun em(fps: Int) = Mola(0f, 4f, 0.6f).also { m -> m.alvo = 1f; repeat(fps / 2) { m.avancar(1f / fps) } }.valor
        assertEquals(em(60), em(30), 1e-3f)
        assertEquals(em(60), em(120), 1e-3f)
    }

    @Test fun `trocar de humor nunca pula, em todos os pares`() {
        // Compares each step with half the step: a jump does not shrink when the time does.
        for (de in Humor.entries) for (para in Humor.entries) {
            fun maiorPasso(fps: Int): Float {
                val r = Rosto(Random(7), de)
                repeat(fps) { r.avancar(1f / fps) }
                r.pedirHumor(para)
                var antes = valores(r.quadro)
                var maior = 0f
                repeat(fps * 2) {
                    r.avancar(1f / fps)
                    val depois = valores(r.quadro)
                    antes.zip(depois).forEach { (a, b) -> maior = maxOf(maior, abs(a - b)) }
                    antes = depois
                }
                return maior
            }
            val inteiro = maiorPasso(480); val metade = maiorPasso(960)
            assertTrue("$de para $para: passo $inteiro, com metade do tempo $metade", metade < 0.012f || metade < inteiro * 0.62f)
        }
    }

    @Test fun `piscada respeita os tempos e passa um pouco ao abrir`() {
        val r = Random(1)
        repeat(2000) {
            val p = Piscada.sortear(0.0, r)
            assertTrue(p.fecha in 0.070f..0.100f)
            assertEquals(0.030f, p.segura, 0f)
            assertTrue(p.abre in 0.160f..0.240f)
            assertTrue(abs(p.atrasoE - p.atrasoD) in 0.0099f..0.0201f)
            assertEquals(1f, p.fechamento(p.fecha + 0.01f), 0f)
            val menor = (0..400).minOf { i -> p.fechamento(i / 1000f) }
            assertTrue("excesso $menor", menor in -0.08f..-0.02f)
            assertEquals(0f, p.fechamento(p.fecha + p.segura + p.abre - 1e-5f), 1e-3f)
        }
    }

    @Test fun `intervalos entre piscadas ficam entre 2 e 7 segundos e variam`() {
        val r = Rosto(Random(3))
        val inicios = mutableListOf<Double>()
        var ultima: Piscada? = null
        repeat(60 * 60 * 30) {
            r.avancar(dt)
            r.piscada?.let { p -> if (p !== ultima) { inicios += p.inicio; ultima = p } }
        }
        val intervalos = inicios.zipWithNext { a, b -> b - a }
        val duplas = intervalos.count { it < 1.0 }
        val normais = mutableListOf<Double>()
        var base = inicios.first()
        inicios.drop(1).forEach { if (it - base >= 1.0) { normais += it - base; base = it } }
        assertTrue("min ${normais.min()} max ${normais.max()}", normais.min() >= 1.98 && normais.max() <= 7.05)
        assertTrue("duplas $duplas de ${inicios.size}", duplas.toFloat() / inicios.size in 0.07f..0.22f)
        assertTrue(normais.map { (it * 10).toInt() }.toSet().size > 20)
    }

    @Test fun `respiracao vai de 1 a 2 por cento em 4 a 6 segundos`() {
        for (h in Humor.entries) {
            assertTrue(h.respiracao in 0.01f..0.02f)
            assertTrue(h.periodoMin >= 4f && h.periodoMax <= 6f)
        }
        val r = Rosto(Random(5))
        var maior = 0f; var menor = 1f
        repeat(60 * 12) { r.avancar(dt); maior = maxOf(maior, r.quadro.respiracao); menor = minOf(menor, r.quadro.respiracao) }
        assertEquals(0.014f, maior - menor, 0.001f)
    }

    @Test fun `feliz e surpreso encolhem antes de crescer`() {
        for (h in listOf(Humor.FELIZ, Humor.SURPRESO)) {
            val r = Rosto(Random(2)); repeat(60) { r.avancar(dt) }
            r.pedirHumor(h)
            val t = List(60) { r.avancar(dt); r.quadro.esquerdo.tamanho }
            assertTrue("$h ${t.min()}", t.min() < 0.97f)
            assertTrue(t.max() > 1.05f && t.indexOf(t.min()) < t.indexOf(t.max()))
        }
    }

    @Test fun `acordar termina atento e dormindo fica de olhos fechados`() {
        val r = Rosto(Random(4), Humor.DORMINDO)
        repeat(300) { r.avancar(dt); assertTrue(r.quadro.esquerdo.fechamento > 0.99f) }
        r.pedirHumor(Humor.ACORDANDO)
        repeat(60 * 5) { r.avancar(dt) }
        assertEquals(Humor.ATENTO, r.humor)
    }

    @Test fun `olhar salta rapido e depois descansa`() {
        val r = Rosto(Random(9))
        var parado = 0; val total = 60 * 60
        var antes = 0f; var pico = 0f
        repeat(total) {
            r.avancar(dt)
            val v = abs(r.quadro.olharX - antes) / dt; antes = r.quadro.olharX
            if (v < 0.05f) parado++
            pico = maxOf(pico, v)
        }
        assertTrue("parado ${parado * 100 / total}%", parado > total * 0.6)
        assertTrue("pico $pico", pico > 5f)
    }

    @Test fun `contorno nunca se cruza em nenhum humor`() {
        val c = Contorno()
        for (h in Humor.entries) {
            val r = Rosto(Random(11), h)
            repeat(60 * 20) {
                r.avancar(dt)
                for ((o, fora) in listOf(r.quadro.esquerdo to -1f, r.quadro.direito to 1f)) {
                    c.preparar(o, r.quadro.curva, fora)
                    for (i in -20..20) assertTrue("$h", c.bordaDeBaixo(i / 20f) - c.bordaDeCima(i / 20f) >= -1e-4f)
                }
            }
        }
    }

    @Test fun `pausa longa nao quebra a animacao`() {
        val r = Rosto(Random(6)); r.pedirHumor(Humor.FELIZ); r.avancar(600f); repeat(120) { r.avancar(dt) }
        assertTrue(valores(r.quadro).all { it.isFinite() && abs(it) < 3f })
    }

    @Test fun `segue a pessoa sem trancos e continua vivo`() {
        val r = Rosto(Random(5), Humor.ATENTO)
        repeat(60) { r.avancar(1 / 60f) }
        var maior = 0f; var perto = 0; var antes = 0f; var piscadas = 0; var piscando = false
        val vistos = HashSet<Int>()
        for (i in 0 until 40 * 60) {
            // The camera reports about seven times a second; the person walks slowly back and forth.
            val x = 0.7f * kotlin.math.sin(i / 60f * 0.6f)
            if (i % 9 == 0) r.seguir(x, -0.2f)
            r.avancar(1 / 60f)
            if (i > 60) { maior = maxOf(maior, kotlin.math.abs(r.quadro.olharX - antes)); if (kotlin.math.abs(r.quadro.olharX - x) < 0.2f) perto++ }
            antes = r.quadro.olharX
            vistos += (r.quadro.olharY * 200).toInt()
            if (r.piscada != null && !piscando) piscadas++
            piscando = r.piscada != null
        }
        assertTrue("acompanha em ${perto * 100 / 2340}% do tempo", perto > 2340 * 0.85)
        assertTrue("maior passo em um quadro: $maior", maior < 0.2f)
        assertTrue("olhar parado demais", vistos.size > 10)
        assertTrue("piscou $piscadas vezes", piscadas in 5..25)
        r.pararDeSeguir()
        var longe = 0
        repeat(20 * 60) { r.avancar(1 / 60f); if (kotlin.math.abs(r.quadro.olharY + 0.2f) > 0.12f) longe++ }
        assertTrue("não voltou a passear", longe > 100)
    }

    @Test fun `dormindo nao segue ninguem`() {
        val r = Rosto(Random(5), Humor.DORMINDO)
        r.seguir(0.8f, 0f)
        repeat(300) { r.avancar(1 / 60f) }
        assertTrue(kotlin.math.abs(r.quadro.olharX) < 0.05f)
    }
}

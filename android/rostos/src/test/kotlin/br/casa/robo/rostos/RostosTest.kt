package br.casa.robo.rostos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class RostosTest {
    /** A vector with the requested similarity to the axis [eixo]. The rest goes to an axis of its own. */
    private fun v(eixo: Int, nota: Float = 1f, resto: Int = 30) =
        FloatArray(32).also { it[eixo] = nota; it[resto] = sqrt(1 - nota * nota) }

    private val ana = Pessoa("a", "Ana", Papel.ADULTO, listOf(v(0)))
    private val leo = Pessoa("l", "Léo", Papel.CRIANCA, listOf(v(1)))
    private val familia = listOf(ana, leo)
    private val aqui = Lugar(0.5f, 0.5f, 0.3f)

    private fun Sentinela.ver(agora: Long, vararg xs: Pair<Lugar, FloatArray>): QuemEstaAqui {
        acompanhar(xs.map { it.first }, agora).forEachIndexed { i, t -> if (precisaComparar(t, agora)) votar(t, Comparador.comparar(xs[i].second, familia), agora) }
        return concluir(agora)
    }

    @Test fun `compara com certeza, duvida e desconhecido`() {
        assertEquals(Certeza.CERTO, Comparador.comparar(v(0, 0.7f), familia).certeza)
        assertEquals(Certeza.DUVIDA, Comparador.comparar(v(0, 0.42f), familia).certeza)
        assertEquals(Certeza.DESCONHECIDO, Comparador.comparar(v(0, 0.2f), familia).certeza)
        assertEquals(Certeza.DESCONHECIDO, Comparador.comparar(v(0), emptyList()).certeza)
        val entreOsDois = Comparador.normalizar(FloatArray(32).also { it[0] = 1f; it[1] = 0.96f })
        assertEquals("irmãos parecidos ficam em dúvida", Certeza.DUVIDA, Comparador.comparar(entreOsDois, familia).certeza)
    }

    @Test fun `so afirma depois de tres imagens`() {
        val s = Sentinela()
        assertTrue(s.ver(0, aqui to v(0, 0.7f)).pessoas.isEmpty())
        assertTrue(s.ver(200, aqui to v(0, 0.7f)).pessoas.isEmpty())
        val q = s.ver(400, aqui to v(0, 0.7f))
        assertEquals("Ana", q.pessoas.single().pessoa.nome)
        assertEquals(400L, q.pessoas.single().chegouEm)
    }

    @Test fun `uma imagem ruim nao troca a pessoa, tres trocam`() {
        val s = Sentinela()
        for (i in 0..2) s.ver(i * 200L, aqui to v(0, 0.7f))
        var t = 400L
        var q = QuemEstaAqui()
        fun passar(x: FloatArray, vezes: Int) = repeat(vezes) { t += 200; q = s.ver(t, aqui to x) }
        passar(v(0, 0.7f), 16)
        passar(v(1, 0.8f), 1); assertEquals("Ana", q.pessoas.single().pessoa.nome)
        passar(v(0, 0.8f), 16); assertEquals("Ana", q.pessoas.single().pessoa.nome)
        passar(v(1, 0.8f), 22); assertEquals("Léo", q.pessoas.single().pessoa.nome)
    }

    @Test fun `segue quem passa andando e anota a distancia`() {
        val fim = mutableListOf<Trilha>()
        val s = Sentinela { fim += it }
        var q = QuemEstaAqui()
        // One meter per second, sideways, at three meters: the face takes 6% of the width.
        for (i in 0..5) q = s.ver(i * 220L, Lugar(0.1f + i * 0.09f, 0.5f, 0.06f + i * 0.002f) to v(0, 0.6f))
        assertEquals(1, q.rostos); assertEquals("Ana", q.pessoas.single().pessoa.nome)
        s.ver(5_000)
        val t = fim.single()
        assertEquals(440L, t.reconhecidoEm!! - t.surgiuEm); assertEquals(0.064f, t.larguraAoReconhecer!!, 0.001f)
    }

    @Test fun `quem entra no lugar do outro e conferido na hora`() {
        val s = Sentinela(); var q = QuemEstaAqui()
        for (i in 0..5) q = s.ver(i * 200L, aqui to v(0, 0.7f))
        assertEquals("Ana", q.pessoas.single().pessoa.nome)
        // Ana leaves and Léo appears nearby, a second later.
        for (i in 0..5) q = s.ver(2_000 + i * 200L, Lugar(0.8f, 0.5f, 0.3f) to v(1, 0.7f))
        assertEquals("Léo", q.pessoas.single().pessoa.nome)
    }

    @Test fun `parecido que entra no lugar nao fica com o nome`() {
        val s = Sentinela(); var q = QuemEstaAqui()
        for (i in 0..5) q = s.ver(i * 200L, aqui to v(0, 0.8f))
        for (i in 6..7) q = s.ver(i * 200L, aqui to v(0, 0.45f))
        assertEquals("duas dúvidas não derrubam", 1, q.pessoas.size)
        for (i in 8..40) q = s.ver(i * 200L, aqui to v(0, 0.45f))
        assertTrue(q.pessoas.isEmpty()); assertEquals(1, q.emDuvida)
    }

    @Test fun `estranho e duvida so depois de oito imagens`() {
        val s = Sentinela(); var q = QuemEstaAqui()
        for (i in 0..6) q = s.ver(i * 200L, aqui to v(5))
        assertEquals(0, q.desconhecidos); assertEquals(1, q.rostos)
        q = s.ver(1400, aqui to v(5)); assertEquals(1, q.desconhecidos)
        val d = Sentinela()
        for (i in 0..7) q = d.ver(i * 200L, aqui to v(0, 0.42f))
        assertEquals(1, q.emDuvida); assertTrue(q.pessoas.isEmpty())
    }

    @Test fun `duas pessoas ao mesmo tempo, cada uma na sua trilha`() {
        val s = Sentinela(); var q = QuemEstaAqui()
        val la = Lugar(0.15f, 0.5f, 0.2f); val ca = Lugar(0.8f, 0.5f, 0.2f)
        for (i in 0..3) q = if (i % 2 == 0) s.ver(i * 200L, la to v(0, .7f), ca to v(1, .7f)) else s.ver(i * 200L, ca to v(1, .7f), la to v(0, .7f))
        assertEquals(setOf("Ana", "Léo"), q.pessoas.map { it.pessoa.nome }.toSet()); assertEquals(2, q.rostos)
    }

    @Test fun `sair e voltar logo nao e nova chegada, voltar depois e`() {
        val s = Sentinela()
        fun chegar(t: Long): Long { var q = QuemEstaAqui(); for (i in 0..2) q = s.ver(t + i * 200, aqui to v(0, 0.7f)); return q.pessoas.single().chegouEm }
        val primeira = chegar(0)
        assertTrue(s.ver(5000).pessoas.isEmpty())
        assertEquals(primeira, chegar(30_000))
        assertEquals(400_400L, chegar(400_000))
    }

    /** An average 3D face, in centimeters, rotated and projected. Positive degrees: to the image's right and up. */
    private fun pontos(giro: Double, sobe: Double, tomba: Double = 0.0): FloatArray {
        val g = Math.toRadians(giro); val c = Math.toRadians(sobe); val r = Math.toRadians(tomba)
        val p = listOf(Triple(-3.15, 0.0, 0.0), Triple(3.15, 0.0, 0.0), Triple(0.0, 3.6, 3.5), Triple(-2.45, 6.7, 0.4), Triple(2.45, 6.7, 0.4))
        return p.flatMap { (x, y, z) ->
            val y1 = y * cos(c) - z * sin(c); val z1 = y * sin(c) + z * cos(c)
            val x2 = x * cos(g) + z1 * sin(g)
            listOf((x2 * cos(r) - y1 * sin(r)).toFloat() * 20 + 300, (x2 * sin(r) + y1 * cos(r)).toFloat() * 20 + 300)
        }.toFloatArray()
    }

    private fun rosto(giro: Double = 0.0, sobe: Double = 0.0, largura: Float = 0.4f, luz: Float = 120f, nitidez: Float = 500f, x: Float = 0.5f) =
        RostoNaCamera(x, 0.5f, largura, Pose.de(pontos(giro, sobe)), luz, nitidez)

    @Test fun `pose nao muda com a cabeca tombada`() {
        val a = Pose.de(pontos(20.0, 0.0)); val b = Pose.de(pontos(20.0, 0.0, tomba = 18.0))
        assertEquals(a.giro, b.giro, 0.01f); assertEquals(a.subida, b.subida, 0.01f)
    }

    private fun GuiaDoCadastro.manter(r: RostoNaCamera, de: Long, por: Long, a: FloatArray = v(0)): Long {
        var t = de
        while (t < de + por) { olhar(listOf(r), t) { a }; t += 60 }
        return t
    }

    @Test fun `o cadastro inteiro anda com os giros certos`() {
        val g = GuiaDoCadastro(); var t = 0L
        val roteiro = listOf(0.0 to 0.0, 25.0 to 0.0, -25.0 to 0.0, 0.0 to 15.0, 0.0 to -15.0, 0.0 to 0.0)
        for ((i, r) in roteiro.withIndex()) {
            assertEquals(Passo.entries[i], g.estado.passo)
            t = g.manter(rosto(r.first, r.second), t, 750)
            assertTrue("passo $i: ${g.estado}", g.estado.confirmado)
            t = g.manter(rosto(), t, 900)
        }
        assertTrue(g.estado.pronto); assertEquals(5, g.assinaturas.size)
    }

    @Test fun `virar para o lado errado nao confirma`() {
        val g = GuiaDoCadastro()
        var t = g.manter(rosto(), 0, 1800)
        assertEquals(Passo.DIREITA, g.estado.passo)
        t = g.manter(rosto(-25.0), t, 3000)
        assertFalse(g.estado.confirmado); assertEquals(Aviso.AO_ALVO, g.estado.aviso); assertTrue(g.estado.pontoX!! < -0.5f)
        t = g.manter(rosto(7.0), t, 3000); assertFalse(g.estado.confirmado)
        g.manter(rosto(25.0), t, 750); assertTrue(g.estado.confirmado)
    }

    @Test fun `explica o que falta`() {
        fun aviso(vararg r: RostoNaCamera) = GuiaDoCadastro().olhar(r.toList(), 0) { error("não devia comparar") }.aviso
        assertEquals(Aviso.PROCURANDO, aviso())
        assertEquals(Aviso.SO_UM, aviso(rosto(), rosto()))
        assertEquals(Aviso.MAIS_PERTO, aviso(rosto(largura = 0.1f)))
        assertEquals(Aviso.NO_MEIO, aviso(rosto(x = 0.8f)))
        assertEquals(Aviso.ESCURO, aviso(rosto(luz = 20f)))
        assertEquals(Aviso.DE_FRENTE, aviso(rosto(giro = 25.0)))
        assertEquals(Aviso.PARADO, aviso(rosto(nitidez = 5f)))
    }

    @Test fun `outra pessoa nao entra no meio do cadastro`() {
        val g = GuiaDoCadastro()
        val t = g.manter(rosto(), 0, 1800)
        g.manter(rosto(25.0), t, 2000, a = v(3))
        assertFalse(g.estado.confirmado); assertEquals(Aviso.OUTRA_PESSOA, g.estado.aviso)
    }

    @Test fun `pular so aparece depois da demora e nunca na frente`() {
        val g = GuiaDoCadastro()
        g.olhar(emptyList(), 0) { v(0) }
        assertFalse(g.olhar(emptyList(), 20_000) { v(0) }.podePular)
        g.pular(); assertEquals(Passo.FRENTE, g.estado.passo); assertNull(g.estado.pontoX)
        val t = g.manter(rosto(), 21_000, 1800)
        assertFalse(g.estado.podePular)
        g.manter(rosto(), t, 10_500); assertTrue(g.estado.podePular)
        g.pular(); assertEquals(Passo.ESQUERDA, g.estado.passo)
    }

    @Test fun `os olhos apontam para o lado certo da tela`() {
        val a = 4f / 3f
        assertTrue("esquerda da imagem crua é a direita da tela", Olhar.para(Lugar(0.1f, 0.6f, 0.05f), a).x > 0.5f)
        assertTrue(Olhar.para(Lugar(0.9f, 0.6f, 0.05f), a).x < -0.5f)
        assertTrue(Olhar.para(Lugar(0.5f, 0.2f, 0.05f), a).y < -0.3f)
        val longe = Olhar.para(Lugar(0.5f, a / 2, 0.03f), a); val perto = Olhar.para(Lugar(0.5f, a / 2, 0.4f), a)
        assertEquals(0f, longe.y, 0.05f); assertTrue("de perto, quem está na altura da câmera está acima dos olhos", perto.y < -0.15f)
    }

    @Test fun `olha para o mais perto e espia o outro de vez em quando`() {
        val s = Sentinela(); val at = Atencao(kotlin.random.Random(4))
        val ls = listOf(Lugar(0.2f, 0.6f, 0.1f), Lugar(0.8f, 0.6f, 0.2f))
        val escolhas = (0..600).map { i -> val t = i * 100L; at.escolher(s.acompanhar(ls, t).zip(ls), t)!!.x }
        assertEquals(0.8f, escolhas.first(), 0f)
        val noPerto = escolhas.count { it == 0.8f } / 601f
        assertTrue("$noPerto", noPerto in 0.65f..0.95f)
        assertNull(at.escolher(emptyList(), 70_000))
    }

    /** A fake camera: brightness follows the scene's light, with cameras' usual curve. */
    private fun brilho(a: Exposicao.Ajuste, cena: Double) = (255 * Math.pow((a.tempoNs * a.iso * cena).coerceAtMost(1.0), 1 / 2.2)).toFloat()

    @Test fun `troca foto longa por sensibilidade, com o brilho medido no S9`() {
        val a = Exposicao(50, 3200, 100_000, 100_000_000).comecar(33_300_000, 133)
        assertEquals(Exposicao.CURTA, a.tempoNs); assertEquals(531, a.iso)
    }

    @Test fun `acerta o brilho do sol a noite sem oscilar`() {
        for ((nome, cena) in mapOf("sol" to 1e-8, "dia" to 4e-10, "lampada" to 3e-11, "noite" to 1e-11)) {
            val e = Exposicao(50, 3200, 100_000, 100_000_000)
            var a = e.comecar(33_300_000, 133)
            repeat(12) { e.corrigir(brilho(a, cena))?.let { n -> a = n } }
            assertEquals(nome, 112f, brilho(a, cena), 24f)
            repeat(5) { assertNull("$nome oscila", e.corrigir(brilho(a, cena))) }
            if (nome == "dia") assertTrue("$a", a.tempoNs <= Exposicao.CURTA)
        }
    }

    @Test fun `no escuro para no limite`() {
        val e = Exposicao(50, 1600, 100_000, 100_000_000); var a = e.comecar(33_300_000, 1600)
        repeat(10) { e.corrigir(3f)?.let { a = it } }
        assertEquals(Exposicao.Ajuste(Exposicao.CURTA * 4, 1600), a); assertNull(e.corrigir(3f))
    }

    /** Asks every 10 s, as the app does, and returns at which second each attempt happened. */
    private fun Retomada.cegaPor(deS: Int, ateS: Int) = (deS..ateS step 10).mapNotNull { s -> cega(s * 1_000L).takeIf { it != Retomada.Acao.ESPERAR }?.let { s to it } }

    @Test fun `camera morta e refeita tres vezes, depois pede para reiniciar, cada vez mais devagar`() {
        val t = Retomada().cegaPor(100, 1_000)
        assertEquals(listOf(100, 120, 150, 210, 510, 810), t.map { it.first })
        assertEquals(List(3) { Retomada.Acao.REFAZER } + List(3) { Retomada.Acao.DESISTIR }, t.map { it.second })
    }

    @Test fun `camera que volta e cai logo nao recomeca a conta`() {
        val r = Retomada()
        assertEquals(Retomada.Acao.REFAZER, r.cega(100_000))
        r.vendo(110_000)
        assertEquals(1, r.tentativas); assertEquals(Retomada.Acao.ESPERAR, r.cega(110_000))
        assertEquals(Retomada.Acao.REFAZER, r.cega(120_000)); assertEquals(2, r.tentativas)
        r.vendo(180_000)
        assertEquals(0, r.tentativas); assertEquals(Retomada.Acao.REFAZER, r.cega(190_000)); assertEquals(1, r.tentativas)
    }

    @Test fun `depois da noite comeca de novo por refazer`() {
        val r = Retomada(); r.cegaPor(100, 600)
        assertEquals(Retomada.Acao.REFAZER, r.cega(30_000_000))
    }

    @Test fun `diz por que nao comparou`() {
        assertEquals(Descarte.LONGE, Filtro.peloLugar(30f, 0f))
        assertEquals(Descarte.DE_LADO, Filtro.peloLugar(500f, -0.6f)); assertNull(Filtro.peloLugar(500f, 0.4f))
        assertEquals(Descarte.ESCURO, Filtro.pelaFoto(20f, 5f)); assertEquals(Descarte.CLARO, Filtro.pelaFoto(250f, 5f))
        assertEquals(Descarte.BORRADO, Filtro.pelaFoto(120f, 24f)); assertNull(Filtro.pelaFoto(120f, 25f))
    }

    @Test fun `poupa a camera sem ninguem e volta na hora com um rosto`() {
        val e = Economia()
        assertEquals(false, e.poupar(false, 5_000)); assertEquals(false, e.poupar(false, 24_000))
        assertTrue(e.poupar(false, 25_000)); assertTrue(e.poupar(false, 90_000))
        assertEquals(false, e.poupar(true, 91_000)); assertEquals(false, e.poupar(false, 110_000)); assertTrue(e.poupar(false, 111_000))
    }

    @Test fun `escolhe entre os ritmos que a camera oferece`() {
        val f = listOf(8 to 15, 15 to 15, 10 to 24, 10 to 30, 24 to 24, 30 to 30, 60 to 60)
        assertEquals(30 to 30, Economia.cheio(f)); assertEquals(15 to 15, Economia.poupado(f))
        assertNull(Economia.poupado(listOf(7 to 30, 30 to 30, 5 to 5)))
    }
}

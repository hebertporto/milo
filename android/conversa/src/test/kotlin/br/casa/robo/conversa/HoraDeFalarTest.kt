package br.casa.robo.conversa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import kotlin.random.Random

class HoraDeFalarTest {
    private val leo = Visto("l", "Leo", adulto = false)
    private val ana = Visto("a", "Ana", adulto = true)
    private val min = 60_000L
    private val segunda = LocalDateTime.of(2026, 12, 28, 8, 0)
    private var pendente: Resposta? = null
    private var linhas = listOf("estragada", "l\t2026-12-27")
    private val guarda = object : Guarda { override fun ler() = linhas; override fun gravar(novas: List<String>) { linhas = novas } }
    private val comOi = mutableListOf<Boolean>()
    private fun abrir() = HoraDeFalar(sorte = Random(1), guarda = guarda) { _, _, estranho, oi -> pendente.takeIf { !estranho }.also { if (it != null) { pendente = null; comOi += oi } } }
    private val h = abrir()

    private fun HoraDeFalar.ver(t: Long, vararg quem: Visto, inicio: LocalDateTime = segunda, pode: Boolean = true, estranho: Boolean = false) =
        ver(quem.toList(), estranho, t, inicio.plusNanos(t * 1_000_000), pode)
    /** Someone in view for [ms], four times per second. Returns what he did. */
    private fun visita(t: Long, ms: Long, vararg quem: Visto, em: HoraDeFalar = h, inicio: LocalDateTime = segunda) =
        (t..t + ms step 250).mapNotNull { em.ver(it, *quem, inicio = inicio) }
    private fun List<Gesto>.motivos() = map { it.motivo.removePrefix("falou: ") }
    private fun frase(g: Gesto) = (g as Gesto.Falar).resposta.fala

    @Test fun `um oi com o nome por dia, e so sorrisos no resto dele`() {
        val dia = (0..47).flatMap { visita(it * 15 * min, 3_000, leo) }
        assertEquals(listOf("oi") + List(47) { "só olhou" }, dia.motivos())
        assertTrue("Leo" in frase(dia.first()))
        assertEquals("passou da meia-noite", listOf("só olhou"), visita(17 * 60 * min, 3_000, leo).motivos())
        assertEquals("outro dia", listOf("oi", "só olhou"), (visita(22 * 60 * min, 3_000, leo) + visita(23 * 60 * min, 3_000, leo)).motivos())
    }

    @Test fun `o oi e de cada pessoa`() {
        visita(0, 3_000, leo)
        assertEquals(listOf("oi"), visita(5 * min, 3_000, ana).motivos())
        assertEquals(listOf("só olhou"), visita(60 * min, 3_000, leo, ana).motivos())
    }

    @Test fun `com algo pendente o oi vai junto, e o lembrete seguinte nao cumprimenta`() {
        pendente = Resposta("a"); visita(0, 3_000, leo)
        pendente = Resposta("b"); visita(60 * min, 3_000, leo)
        assertEquals(listOf(true, false), comOi)
        assertEquals(listOf("só olhou"), visita(120 * min, 3_000, leo).motivos())
    }

    @Test fun `quem ele nao reconhece nao ouve nada`() {
        for (t in 0..60_000L step 250) assertNull(h.ver(t, estranho = true))
    }

    @Test fun `reabrir o app nao repete o oi`() {
        assertEquals(listOf("oi"), visita(0, 3_000, leo, em = abrir()).motivos())
        for (t in 1..10) assertEquals(listOf("só olhou"), visita(t * 60 * min, 3_000, leo, em = abrir()).motivos())
        assertEquals(listOf("oi"), visita(24 * 60 * min, 3_000, leo, em = abrir()).motivos())
    }

    @Test fun `um vulto de meio segundo nao rende nada`() = assertEquals(emptyList<Gesto>(), visita(0, 500, leo))

    @Test fun `o pendente vem antes de tudo, tambem para quem so passa, mas nao diante de um estranho`() {
        visita(0, 3_000, leo)
        pendente = Resposta("Hi, Leo! Don't forget: feed the dog.")
        assertNull(h.ver(5 * min, leo, estranho = true))
        assertEquals("só olhou", h.ver(5 * min + 1_000, leo, estranho = true)?.motivo)
        assertEquals("falou: algo pendente", h.ver(5 * min + 1_250, leo)?.motivo)
        assertEquals(emptyList<Gesto>(), visita(5 * min + 1_500, 3_000, leo))
    }

    @Test fun `depois da rotina ou de uma conversa nao vem um oi na mesma visita, e o do dia so gasta quem o ouviu`() {
        h.ver(0, leo); h.jaFalou(listOf("l"))
        assertEquals(emptyList<Gesto>(), visita(250, 5_000, leo))
        for (t in 6_000L..min step 250) assertNull(h.ver(t, leo, pode = false))
        assertEquals(listOf("oi"), visita(30 * min, 3_000, leo).motivos())
        assertTrue(h.cumprimentar("a", segunda)); assertEquals(false, h.cumprimentar("a", segunda.plusHours(3)))
        assertEquals("a rotina já cumprimentou", listOf("só olhou"), visita(40 * min, 3_000, ana).motivos())
    }

    @Test fun `quieto so sorri`() = assertEquals(listOf("só olhou"), visita(0, 30_000, leo, em = HoraDeFalar(Ritmo.QUIETO)).motivos())

    @Test fun `quem chega depois e cumprimentado sozinho, e juntos numa frase`() {
        visita(0, 3_000, leo)
        val f = frase(visita(3_250, 2_000, leo, ana).single())
        assertTrue(f, "Ana" in f && "Leo" !in f)
        assertTrue("Leo and Ana" in frase(visita(24 * 60 * min, 2_000, leo, ana).single()))
    }
}

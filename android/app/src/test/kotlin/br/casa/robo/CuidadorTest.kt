package br.casa.robo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CuidadorTest {
    private val meioDia = 12 * 60
    private fun ler(graus: Float = 33f, status: Int = 0, minuto: Int = meioDia, ms: Long = 0) = Leitura(graus, status, minuto, ms)

    @Test fun `de dia e frio fica acordado a 60 quadros`() {
        val c = Cuidador().avaliar(ler())
        assertFalse(c.dormir); assertEquals(1, c.passo); assertEquals(Calor.NORMAL, c.calor)
    }

    @Test fun `morno poupa sem dormir e so volta com folga`() {
        val k = Cuidador()
        assertEquals(Calor.NORMAL, k.avaliar(ler(38.9f)).calor)
        val c = k.avaliar(ler(39f))
        assertEquals(Calor.MORNO, c.calor); assertFalse(c.dormir); assertEquals(2, c.passo)
        assertEquals(Calor.MORNO, k.avaliar(ler(37.5f)).calor)
        assertEquals(Calor.NORMAL, k.avaliar(ler(36.9f)).calor)
    }

    @Test fun `quente dorme mesmo com toque e desce um degrau por vez`() {
        val k = Cuidador()
        k.tocou(0)
        assertTrue(k.avaliar(ler(43f)).dormir)
        assertTrue(k.avaliar(ler(41.5f)).dormir)
        assertEquals(Calor.MORNO, k.avaliar(ler(40.9f)).calor)
        assertEquals(Calor.NORMAL, k.avaliar(ler(30f)).calor)
    }

    @Test fun `aviso do Android vale mesmo sem temperatura`() {
        assertEquals(Calor.NORMAL, Cuidador().avaliar(ler(Float.NaN)).calor)
        assertEquals(Calor.NORMAL, Cuidador().avaliar(ler(36.1f, status = 1)).calor)
        assertEquals(Calor.MORNO, Cuidador().avaliar(ler(Float.NaN, status = 2)).calor)
        assertEquals(Calor.QUENTE, Cuidador().avaliar(ler(Float.NaN, status = 3)).calor)
    }

    private fun as_(h: Int, m: Int) = h * 60 + m

    @Test fun `dorme as 20h e acorda sozinho as 6h40`() {
        val k = Cuidador()
        assertFalse(k.avaliar(ler(minuto = as_(19, 59))).dormir)
        for (m in listOf(as_(20, 0), as_(23, 59), 0, as_(6, 39))) assertTrue("$m", k.avaliar(ler(minuto = m)).dormir)
        assertFalse(k.avaliar(ler(minuto = as_(6, 40))).dormir)
        // Restarted in the small hours or in the morning, the clock is enough.
        assertTrue(Cuidador().avaliar(ler(minuto = as_(6, 39))).dormir)
        assertFalse(Cuidador().avaliar(ler(minuto = as_(6, 40))).dormir)
    }

    @Test fun `toque a noite acorda por dois minutos depois da ultima interacao`() {
        val k = Cuidador()
        assertTrue(k.avaliar(ler(minuto = 60, ms = 1000)).dormir)
        k.tocou(2_000)
        val c = k.avaliar(ler(minuto = 60, ms = 3_000))
        assertFalse(c.dormir); assertTrue(c.noite); assertTrue(c.brilho < 0.2f)
        assertFalse(k.avaliar(ler(minuto = 61, ms = 2_000 + 119_000)).dormir)
        k.tocou(100_000)
        assertFalse(k.avaliar(ler(minuto = 63, ms = 100_000 + 119_000)).dormir)
        assertTrue(k.avaliar(ler(minuto = 63, ms = 100_000 + 120_000)).dormir)
    }

    @Test fun `interacao que cruza as 20h termina antes de dormir`() {
        val k = Cuidador()
        k.tocou(0)
        assertFalse(k.avaliar(ler(minuto = as_(19, 58), ms = 1_000)).dormir)
        // The conversation goes on: the screen reports every round.
        k.tocou(180_000)
        assertFalse(k.avaliar(ler(minuto = as_(20, 1), ms = 180_000)).dormir)
        assertFalse(k.avaliar(ler(minuto = as_(20, 2), ms = 299_000)).dormir)
        assertTrue(k.avaliar(ler(minuto = as_(20, 3), ms = 300_000)).dormir)
    }

    @Test fun `uma rotina cedo acorda antes da hora`() {
        assertFalse(Cuidador().avaliar(ler(minuto = as_(6, 0)), ocupado = true).dormir)
    }

    @Test fun `o teste vale na proxima manha`() {
        val p = br.casa.robo.rostos.Pessoa("x", "Ana", br.casa.robo.rostos.Papel.ADULTO, emptyList())
        val acorda = java.time.LocalTime.of(6, 40)
        assertEquals(java.time.LocalDate.of(2026, 12, 28), testeDaManha(p, java.time.LocalDateTime.of(2026, 12, 27, 21, 30), acorda).so)
        assertEquals(java.time.LocalDate.of(2026, 12, 28), testeDaManha(p, java.time.LocalDateTime.of(2026, 12, 28, 0, 30), acorda).so)
    }

    @Test fun `o registro diz por que dormiu ou acordou`() {
        val k = Cuidador()
        assertEquals("dormiu: fora do horário, sem interação", k.avaliar(ler(minuto = 60)).motivo())
        k.tocou(0); assertEquals("acordou: interação fora do horário", k.avaliar(ler(minuto = 60, ms = 1)).motivo())
        assertEquals("acordou: dentro do horário", k.avaliar(ler()).motivo())
        assertEquals("dormiu: calor", k.avaliar(ler(44f)).motivo())
    }
}

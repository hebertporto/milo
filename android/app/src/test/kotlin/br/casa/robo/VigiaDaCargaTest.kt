package br.casa.robo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VigiaDaCargaTest {
    private val v = VigiaDaCarga()
    private fun ver(vararg cargas: Int, naTomada: Boolean = true) = cargas.forEach { v.ver(it, naTomada) }

    @Test fun `de 95 a 13 na tomada avisa cedo e poucas vezes`() {
        val avisos = (95 downTo 13).filter { ver(it); v.avisar(it) != null }
        assertEquals(listOf(90, 75, 60, 45, 30, 15), avisos)
    }

    @Test fun `oscilar um ponto ou descer um pouco nao avisa`() {
        ver(100, 99, 100, 99, 98, 97, 96)
        assertFalse(v.caindo); assertNull(v.avisar(96))
    }

    @Test fun `fora da tomada cair e normal, e ligar o cabo comeca de novo`() {
        ver(90, 80, 70, naTomada = false)
        assertFalse(v.caindo)
        ver(70, 71, 72); assertFalse(v.caindo)
    }

    @Test fun `trocado o carregador, o aviso some, e uma nova queda avisa de novo`() {
        ver(60, 54); assertTrue(v.caindo); assertNotNull(v.avisar(54))
        ver(55); assertTrue(v.caindo)
        ver(56); assertFalse(v.caindo)
        ver(70, 65); assertNotNull(v.avisar(65))
    }

    @Test fun `sem leitura nao conclui nada`() { ver(50, -1, 50); assertFalse(v.caindo) }
}

package br.casa.robo.voz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Runs the real networks, on the computer, with synthetic voices that were not in the training. */
class DetectorTest {
    private fun rede(n: String) = File("src/main/assets/$n").readBytes()
    private val detector = Detector(rede("chamado-mel.onnx"), rede("chamado-som.onnx"), rede("chamado-milo.bin"), rede("chamado-nome.bin"))
    private fun som(n: String): List<ShortArray> {
        val b = ByteBuffer.wrap(javaClass.getResource("/$n.pcm")!!.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(b.remaining()).also(b::get).toList().chunked(Detector.PEDACO).map { it.toShortArray() }
    }
    private fun esperadas(n: String) = javaClass.getResource("/$n.txt")!!.readText().trim().lines().map { it.toFloat() }
    /** On the phone the microphone closes when he answers. Here the calls come back to back, so the rest is shorter than the pause between them. */
    private fun atendeu(n: String): Int { val g = Gatilho(descanso = 10); return som(n).count { g.chamou(detector.ouvir(it)) } }

    private fun atendeuPeloNome(n: String): Int { val g = Gatilho(Gatilho.LIMITE_DO_NOME, descanso = 10); return som(n).count { detector.ouvir(it); g.chamou(detector.doNome()) } }

    @Test fun `da as mesmas notas que o treino`() {
        for (n in listOf("chamadas", "nome", "conversa")) {
            detector.recomecar()
            val notas = mutableListOf<Float>(); val doNome = mutableListOf<Float>()
            for (p in som(n)) { detector.ouvir(p)?.let(notas::add); detector.doNome()?.let(doNome::add) }
            for ((certas, obtidas) in listOf(esperadas(n) to notas, esperadas("$n-nome") to doNome)) {
                assertEquals(certas.size, obtidas.size)
                for (i in obtidas.indices) assertEquals("$n $i", certas[i], obtidas[i], 0.02f)
            }
        }
    }

    @Test fun `atende Hey, Hi e Hello Milo e ignora a conversa`() {
        assertEquals(6, atendeu("chamadas"))
        detector.recomecar()
        assertEquals(0, atendeu("conversa"))
    }

    @Test fun `so Milo e trabalho da rede do nome`() {
        // One of the three voices also passes the other network. Measured on 150: 2 pass it, 121 pass the name one.
        assertEquals(1, atendeu("nome"))
        detector.recomecar()
        assertEquals(3, atendeuPeloNome("nome"))
        detector.recomecar()
        assertEquals(0, atendeuPeloNome("conversa"))
    }

    @Test fun `silencio nao chama`() {
        assertFalse(List(100) { ShortArray(Detector.PEDACO) }.any { (detector.ouvir(it) ?: 0f) > 0.5f })
    }

    @Test fun `um som curto de nota alta nao basta, e depois de atender descansa`() {
        val g = Gatilho()
        repeat(4) { assertFalse(g.chamou(0.99f)) }; repeat(3) { assertFalse(g.chamou(0.1f)) }
        repeat(2) { assertFalse(g.chamou(0.99f)) }; assertFalse(g.chamou(null)); repeat(2) { assertFalse(g.chamou(0.85f)) }; assertTrue(g.chamou(0.9f))
        assertFalse(List(25) { g.chamou(1f) }.any { it })
        repeat(4) { assertFalse(g.chamou(1f)) }; assertTrue(g.chamou(1f))
    }

    @Test fun `volume em decibeis`() {
        assertEquals(-99, decibeis(ShortArray(1280))); assertEquals(0, decibeis(ShortArray(1280) { Short.MIN_VALUE })); assertEquals(-20, decibeis(ShortArray(1280) { 3276 }))
    }
}

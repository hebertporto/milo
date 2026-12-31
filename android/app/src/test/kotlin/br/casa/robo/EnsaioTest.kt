package br.casa.robo

import android.os.Looper
import br.casa.robo.conversa.Conversa
import br.casa.robo.conversa.Guarda
import br.casa.robo.conversa.ListaDeTarefas
import br.casa.robo.conversa.Rede
import br.casa.robo.conversa.Sistema
import br.casa.robo.olhos.Humor
import br.casa.robo.olhos.Rosto
import br.casa.robo.voz.Escuta
import br.casa.robo.voz.Fala
import br.casa.robo.voz.Milo
import br.casa.robo.voz.Ouvido
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/**
 * The rehearsal before installing: the app's head, network and pairing talk to the computer's program and the real model.
 * Only the microphone and the voice are fake. The program must already be running:
 * CASA_ENDERECO=127.0.0.1:8765 CASA_CODIGO=12345678 CASA_ENSAIO=/tmp/ensaio.txt ./gradlew :app:testReleaseUnitTest --tests '*Ensaio*'
 * CASA_FRASES replaces the sentences, separated by "|". One starting with "+" continues the previous conversation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class EnsaioTest {
    @Test fun `conversa inteira com o computador de casa`() {
        val endereco = System.getenv("CASA_ENDERECO"); val codigo = System.getenv("CASA_CODIGO"); val saida = System.getenv("CASA_ENSAIO")
        assumeNotNull(endereco, codigo, saida)
        val frases = (System.getenv("CASA_FRASES") ?: "what's the weather today|tell me a dinosaur story").split('|')
        var par: Par? = null
        val casa = CasaNaRede({ par }, { par = it }, { null })
        assertEquals(Pareamento.CERTO, runBlocking { casa.parear(codigo, endereco) })

        val relato = File(saida).apply { writeText("") }
        var inicio = 0L
        fun anotar(quem: String, texto: String) = relato.appendText("%5.1fs  %-6s %s\n".format((System.nanoTime() - inicio) / 1e9, quem, texto))
        val ditas = mutableListOf<String>()
        var vez = CompletableDeferred<Escuta>()
        var ouvindo = false
        val ouvido = object : Ouvido {
            override suspend fun ouvir(aoAbrir: () -> Unit, aoOuvirParte: (String) -> Unit, aoTerminarDeFalar: () -> Unit): Escuta { ouvindo = true; aoAbrir(); try { return vez.await() } finally { ouvindo = false; vez = CompletableDeferred() } }
        }
        val fala = object : Fala {
            override fun semSom(alarme: Boolean) = false
            override suspend fun falar(texto: String, alarme: Boolean, aoSoar: (Float) -> Unit): Boolean { ditas += texto; anotar("Milo:", texto); delay(500); return true }
            override fun fechar() = Unit
        }
        val estado = Sistema(64, true, false, 31f, Rede.WIFI, true, -55, 38, 64, 100, "0.16", "Samsung Galaxy S9 Plus", "10")
        val guarda = object : Guarda { override fun ler() = emptyList<String>(); override fun gravar(linhas: List<String>) = Unit }
        val conversa = Conversa(ListaDeTarefas(guarda), temSabio = { par != null }, sistema = { estado })
        val milo = Milo(MainScope(), Rosto(), conversa, ouvido, fala, { Humor.ATENTO }, {}, sabio = casa, aoPesquisar = { anotar("", "[registro] pergunta ao computador: $it") })
        fun ate(segundos: Int, pronto: () -> Boolean) {
            val fim = System.nanoTime() + segundos * 1_000_000_000L
            while (!pronto() && System.nanoTime() < fim) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
            assertTrue("passou de $segundos s", pronto())
        }
        for ((i, frase) in frases.withIndex()) {
            val f = frase.removePrefix("+")
            if (f == frase) milo.atender()
            ate(5) { ouvindo }
            ditas.clear(); inicio = System.nanoTime(); anotar("Voz:", f)
            vez.complete(Escuta.Texto(f.split("/"))); ate(2) { !ouvindo }
            ate(120) { ouvindo || !milo.conversando }
            assertTrue(f, ditas.isNotEmpty())
            if (frases.getOrNull(i + 1)?.startsWith("+") != true) { milo.parar(); ate(5) { !ouvindo } }
            anotar("", "[lista no celular] ${conversa.resumo()}")
            relato.appendText("\n")
        }
    }
}

package br.casa.robo.voz

import android.os.Looper
import br.casa.robo.conversa.Achado
import br.casa.robo.conversa.Conversa
import br.casa.robo.conversa.Guarda
import br.casa.robo.conversa.ListaDeTarefas
import br.casa.robo.olhos.Humor
import br.casa.robo.olhos.Rosto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class MiloTest {
    private class OuvidoFalso : Ouvido {
        var vez = CompletableDeferred<Escuta>()
        var abertos = 0
        var abre = true
        override suspend fun ouvir(aoAbrir: () -> Unit, aoOuvirParte: (String) -> Unit, aoTerminarDeFalar: () -> Unit): Escuta {
            abertos++
            if (abre) aoAbrir()
            try { return vez.await() } finally { abertos--; vez = CompletableDeferred() }
        }
    }
    private class FalaFalsa : Fala {
        val ditas = mutableListOf<String>()
        var temVoz = true
        /** Time between the request and the sound. */
        var atraso = 0L
        var mudo = false
        val alarmes = mutableListOf<Boolean>()
        override fun semSom(alarme: Boolean) = mudo && !alarme
        override suspend fun falar(texto: String, alarme: Boolean, aoSoar: (Float) -> Unit): Boolean { ditas += texto; alarmes += alarme; if (temVoz) { delay(atraso); aoSoar(0.5f); delay(1_000); aoSoar(0.5f) }; return temVoz }
        override fun fechar() = Unit
    }

    private val rosto = Rosto()
    private val ouvido = OuvidoFalso()
    private val fala = FalaFalsa()
    private var agora = LocalDateTime.of(2026, 12, 28, 10, 0)
    private val guarda = object : Guarda { override fun ler() = emptyList<String>(); override fun gravar(linhas: List<String>) = Unit }
    private val milo = Milo(MainScope(), rosto, Conversa(ListaDeTarefas(guarda), { agora }, temSabio = { temSabio }), ouvido, fala, { Humor.DORMINDO }, {}, aoEncerrar = { registro += it }, sabio = { p, antes, mao -> perguntas += p to antes.size; duvidas += mao.talvezEngano; achado.await() }, alguemAVista = { vistos > 0 })
    private var vistos = 0
    private val duvidas = mutableListOf<Boolean>()
    private var temSabio = false
    private val perguntas = mutableListOf<Pair<String, Int>>()
    private var achado = CompletableDeferred<Achado?>()
    private val registro = mutableListOf<String>()

    private fun passar(ms: Long = 0) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); rosto.avancar(1 / 60f) }
    private fun ouvir(e: Escuta) { ouvido.vez.complete(e); passar(1) }

    @Test fun `toca, ouve, pensa, fala e volta a ouvir`() {
        milo.tocar(); passar()
        assertEquals(Fase.OUVINDO to Humor.OUVINDO, milo.legenda.value.fase to rosto.humor)
        ouvir(Escuta.Texto(listOf("what time is it")))
        assertEquals(Fase.PENSANDO to Humor.PENSANDO, milo.legenda.value.fase to rosto.humor)
        passar(400)
        assertEquals(Fase.FALANDO to Humor.FALANDO, milo.legenda.value.fase to rosto.humor)
        assertEquals("It's 10:00 AM.", milo.legenda.value.dito)
        assertEquals(0, ouvido.abertos)
        passar(1_500)
        assertEquals(Fase.OUVINDO, milo.legenda.value.fase)
        ouvir(Escuta.Silencio)
        assertEquals(Fase.PARADO to Humor.DORMINDO, milo.legenda.value.fase to rosto.humor)
        assertFalse(milo.conversando)
        assertTrue(rosto.volumeDaVoz.isNaN())
    }

    @Test fun `outra lingua faz cara de confuso enquanto fala`() {
        milo.tocar(); passar()
        ouvir(Escuta.Texto(listOf("key or are some")))
        passar(1_000)
        assertEquals(Fase.FALANDO to Humor.EM_DUVIDA, milo.legenda.value.fase to rosto.humor)
        assertTrue("understand" in fala.ditas.single())
    }

    @Test fun `toque durante a fala interrompe, e ouvindo nao atrapalha`() {
        milo.tocar(); passar(); ouvir(Escuta.Texto(listOf("hello"))); passar(500)
        assertEquals(Fase.FALANDO, milo.legenda.value.fase)
        milo.tocar(); passar(400)
        assertEquals(Fase.OUVINDO to 1, milo.legenda.value.fase to ouvido.abertos)
        repeat(3) { milo.tocar(); passar(200) }
        assertEquals("tocar de novo em seguida não desiste", Fase.OUVINDO to 1, milo.legenda.value.fase to ouvido.abertos)
        passar(5_000); milo.tocar(); passar()
        assertEquals("nem alguns segundos depois", Fase.OUVINDO to 1, milo.legenda.value.fase to ouvido.abertos)
        passar(8_000); milo.tocar(); passar()
        assertEquals(Fase.PARADO to 0, milo.legenda.value.fase to ouvido.abertos)
        assertFalse(milo.conversando)
    }

    @Test fun `a boca so se mexe enquanto ha som`() {
        fala.atraso = 700
        milo.tocar(); passar(); ouvir(Escuta.Texto(listOf("what time is it"))); passar(400)
        assertEquals("o som ainda não saiu", Humor.PENSANDO, rosto.humor); assertTrue(rosto.volumeDaVoz.isNaN())
        passar(720); assertEquals(Humor.FALANDO, rosto.humor); assertFalse(rosto.volumeDaVoz.isNaN())
        passar(1_010); assertEquals("o som acabou", Humor.ATENTO, rosto.humor)
    }

    @Test fun `frase escrita pelo cabo faz o mesmo que a falada, sem abrir o microfone`() {
        var resposta = ""
        milo.ouvirEscrito("set a timer for 1 minute") { resposta = it }; passar(10)
        assertEquals("Okay, 1 minute, starting now!", resposta); passar(5_000)
        assertEquals(0, ouvido.abertos); assertFalse(milo.conversando)
        agora = agora.plusMinutes(1); milo.conferirAvisos(); passar(10); assertTrue("Beep" in fala.ditas.last())
    }

    @Test fun `timer toca sozinho e nao abre o microfone`() {
        fala.mudo = true
        milo.tocar(); passar(); ouvir(Escuta.Texto(listOf("set a timer for 1 minute"))); passar(8_000)
        assertFalse(milo.conversando)
        agora = agora.plusMinutes(1)
        milo.conferirAvisos(); passar(10)
        assertEquals("Beep beep! Your 1 minute timer is done.", fala.ditas.last())
        assertEquals(listOf(false, true), fala.alarmes)
        assertFalse(milo.legenda.value.semSom)
        assertEquals(1, fala.ditas.count { "Beep" in it })
        passar(25_000)
        assertEquals("insiste quatro vezes e para", 4, fala.ditas.count { "Beep" in it })
        assertEquals(Fase.PARADO to 0, milo.legenda.value.fase to ouvido.abertos)
    }

    @Test fun `sem voz ou sem internet ele mostra na legenda e para`() {
        fala.temVoz = false
        milo.tocar(); passar(); ouvir(Escuta.SemInternet); passar(1_000)
        assertTrue("internet" in milo.legenda.value.dito)
        passar(10_000)
        assertEquals(Fase.PARADO, milo.legenda.value.fase)
    }

    @Test fun `com o volume em zero avisa, e o aviso some quando o som volta`() {
        fala.mudo = true
        milo.tocar(); passar(); ouvir(Escuta.Texto(listOf("what time is it"))); passar(400)
        assertEquals(Fase.FALANDO to true, milo.legenda.value.fase to milo.legenda.value.semSom)
        fala.mudo = false
        passar(1_000)
        assertFalse(milo.legenda.value.semSom)
        passar(500)
        assertEquals(Fase.OUVINDO, milo.legenda.value.fase)
    }

    @Test fun `falha passageira tenta de novo uma vez`() {
        milo.tocar(); passar(); ouvir(Escuta.Falha("8")); passar(400)
        assertEquals(1, ouvido.abertos)
        ouvir(Escuta.Falha("8")); passar(1_000)
        assertTrue("ears" in fala.ditas.single())
    }

    @Test fun `o contorno acompanha o volume`() {
        val c = Contorno(1_000, 1)
        assertTrue(c.em(0).isNaN())
        val som = ByteArray(66 * 2)
        for (i in 33 until 66) { som[i * 2] = 0; som[i * 2 + 1] = 0x40 }
        c.juntar(som.copyOfRange(0, 51)); c.juntar(som.copyOfRange(51, som.size))
        assertEquals(0f, c.em(10), 0.01f); assertEquals(1f, c.em(40), 0.01f); assertEquals(0f, c.em(500), 0.01f)
    }

    @Test fun `pergunta dele sem resposta encerra calada`() {
        val pergunta = br.casa.robo.conversa.Resposta("Is it done?", atenta = true)
        for (e in listOf(Escuta.Ruido, Escuta.Silencio, Escuta.Texto(listOf("key or are some")))) {
            milo.anunciar(pergunta); passar(2_000)
            assertEquals(Fase.OUVINDO, milo.legenda.value.fase)
            ouvir(e); passar(1_000)
            assertEquals("$e", Fase.PARADO, milo.legenda.value.fase)
        }
        assertEquals(List(3) { "Is it done?" }, fala.ditas)
    }

    @Test fun `chamado por engano, encerra calado, e chamado de verdade responde`() {
        milo.atender(); passar()
        assertEquals(Fase.OUVINDO, milo.legenda.value.fase)
        ouvir(Escuta.Ruido)
        assertFalse(milo.conversando); assertEquals(emptyList<String>(), fala.ditas)
        milo.atender(); passar()
        ouvir(Escuta.Texto(listOf("what time is it"))); passar(400)
        assertEquals(1, fala.ditas.size)
    }

    @Test fun `barulho depois do toque ganha outra escuta, e entao ele diz uma vez que nao ouviu`() {
        milo.tocar(); passar(); ouvir(Escuta.Ruido)
        assertEquals(Humor.EM_DUVIDA to "I didn't catch that.", rosto.humor to milo.legenda.value.dito)
        passar(1_300)
        assertEquals(Fase.OUVINDO to 1, milo.legenda.value.fase to ouvido.abertos)
        ouvir(Escuta.Ruido); passar(20_000)
        assertEquals(Fase.PARADO to 0, milo.legenda.value.fase to ouvido.abertos)
        assertTrue("closer" in fala.ditas.single())
    }

    @Test fun `barulho depois da resposta nao faz cara de duvida, e a segunda escuta ainda vale`() {
        milo.tocar(); passar(); ouvir(Escuta.Texto(listOf("what time is it"))); passar(2_000)
        ouvir(Escuta.Ruido); passar(50)
        assertEquals(Triple(Fase.OUVINDO, Humor.OUVINDO, "It's 10:00 AM."), Triple(milo.legenda.value.fase, rosto.humor, milo.legenda.value.dito))
        ouvir(Escuta.Texto(listOf("what time is it"))); passar(2_000); assertEquals(2, fala.ditas.size)
    }

    @Test fun `chamado com alguem na frente, um barulho nao encerra`() {
        vistos = 1; milo.atender(); passar(); ouvir(Escuta.Ruido); passar(50); assertEquals(Fase.OUVINDO, milo.legenda.value.fase)
        ouvir(Escuta.Ruido); passar(50); assertFalse(milo.conversando); assertEquals(emptyList<String>(), fala.ditas)
    }

    @Test fun `barulho depois de uma resposta tambem nao vira fala, chamado por toque ou por Hey Milo`() {
        for (chamar in listOf(milo::tocar, milo::atender)) {
            fala.ditas.clear()
            chamar(); passar(); ouvir(Escuta.Texto(listOf("what time is it"))); passar(2_000)
            ouvir(Escuta.Ruido); passar(1_300); ouvir(Escuta.Ruido); passar(20_000)
            assertFalse(milo.conversando); assertEquals(1, fala.ditas.size)
        }
    }

    @Test fun `palavras sem sentido, como as da televisao, param na segunda`() {
        milo.tocar(); passar()
        repeat(2) { assertEquals(Fase.OUVINDO, milo.legenda.value.fase); ouvir(Escuta.Texto(listOf("key or are some"))); passar(3_000) }
        passar(20_000)
        assertFalse(milo.conversando); assertEquals(2, fala.ditas.size)
    }

    @Test fun `o registro separa chamada real de engano, sem o que foi dito`() {
        milo.atender(); passar(); ouvir(Escuta.Silencio)
        milo.atender(); passar(); ouvir(Escuta.Ruido)
        milo.atender(); passar(); ouvir(Escuta.Texto(listOf("key or are some")))
        milo.atender(); passar(); ouvir(Escuta.Texto(listOf("what time is it"))); passar(2_000); ouvir(Escuta.Silencio)
        milo.atender(); passar(); milo.parar(); passar()
        assertEquals(
            listOf("silêncio, 0", "som sem palavras, 0", "palavras sem sentido, 0", "pedido entendido, 1", "interrompida, 0").map { "Hey Milo: $it entendidos, 0 sem resposta" }, registro,
        )
    }

    @Test fun `pergunta aberta avisa que foi procurar, pensa e conta`() {
        temSabio = true
        milo.tocar(); passar(); ouvir(Escuta.Texto(listOf("do fish sleep"))); passar(5_000)
        assertEquals("só uma palavra, porque demorou", 1, fala.ditas.size)
        assertEquals(Fase.PENSANDO to Humor.PENSANDO, milo.legenda.value.fase to rosto.humor)
        achado.complete(Achado("Most fish sleep.", true)); passar(10)
        assertEquals("do fish sleep", milo.legenda.value.ouvido)
        passar(3_000)
        assertEquals("Most fish sleep.", fala.ditas.last())
        assertEquals(Fase.OUVINDO, milo.legenda.value.fase)
        ouvir(Escuta.Texto(listOf("why do they sleep"))); passar(5_000)
        assertEquals(listOf("do fish sleep" to 0, "why do they sleep" to 1), perguntas)
    }

    @Test fun `toque enquanto procura desiste, e computador desligado vira aviso`() {
        temSabio = true
        milo.tocar(); passar(); ouvir(Escuta.Texto(listOf("do fish sleep"))); passar(5_000)
        milo.tocar(); passar()
        assertEquals(Fase.PARADO, milo.legenda.value.fase)
        achado = CompletableDeferred(null as Achado?)
        milo.tocar(); passar(); ouvir(Escuta.Texto(listOf("do fish sleep"))); passar(5_000)
        assertTrue("home computer" in fala.ditas.last())
    }

    @Test fun `depois de um chamado que pode ser engano ele pensa calado, e so fala se fez sentido`() {
        temSabio = true
        milo.atender(); passar(); ouvir(Escuta.Texto(listOf("key or are some"))); passar(5_000)
        assertEquals(1 to 0, perguntas.size to fala.ditas.size)
        achado.complete(Achado("Sorry.", false, Achado.NAO_ENTENDEU)); passar(3_000)
        assertFalse(milo.conversando); assertEquals(0, fala.ditas.size)
        achado = CompletableDeferred(Achado("I added eggs to the shopping list.", true))
        milo.atender(); passar(); ouvir(Escuta.Texto(listOf("there's no more eggs"))); passar(3_000)
        assertEquals(listOf("I added eggs to the shopping list."), fala.ditas)
        achado = CompletableDeferred(Achado("I'm not sure.", false))
        milo.parar(); passar(); milo.atender(); passar(); ouvir(Escuta.Texto(listOf("do fish sleep"))); passar(3_000); ouvir(Escuta.Silencio)
        assertEquals("Hey Milo: não soube responder, 0 entendidos, 1 sem resposta", registro.last())
    }

    @Test fun `demorando, ele avisa uma vez e depois conta`() {
        temSabio = true
        milo.tocar(); passar(); ouvir(Escuta.Texto(listOf("tell me a dinosaur story")))
        repeat(40) { passar(1_000) }
        assertEquals(2, fala.ditas.size); assertTrue("still" in fala.ditas.last())
        assertEquals(Fase.PENSANDO to Humor.PENSANDO, milo.legenda.value.fase to rosto.humor)
        achado.complete(Achado("Once upon a time.", true)); passar(3_000)
        assertEquals("Once upon a time.", fala.ditas.last())
    }

    @Test fun `a cara de escuta so aparece com o microfone aberto`() {
        ouvido.abre = false
        milo.tocar(); passar()
        assertEquals(Fase.ABRINDO to Humor.ATENTO, milo.legenda.value.fase to rosto.humor)
        repeat(3) { milo.tocar(); passar(200) }
        assertEquals("tocar de novo não desiste", 1, ouvido.abertos)
    }

    @Test fun `silencio no comeco ganha mais uma escuta, por toque ou com alguem na frente`() {
        milo.tocar(); passar(); ouvir(Escuta.Silencio); assertEquals(1, ouvido.abertos)
        ouvir(Escuta.Texto(listOf("what time is it"))); passar(2_000); ouvir(Escuta.Silencio)
        assertFalse(milo.conversando); assertEquals("toque: pedido entendido, 1 entendidos, 0 sem resposta", registro.last())
        milo.tocar(); passar(); ouvir(Escuta.Silencio); ouvir(Escuta.Silencio); passar(3_000); assertFalse(milo.conversando); assertTrue("closer" in fala.ditas.last())
        vistos = 1; milo.atender(); passar(); ouvir(Escuta.Silencio); assertEquals(1, ouvido.abertos); ouvir(Escuta.Silencio); assertFalse(milo.conversando)
        vistos = 0; milo.atender(); passar(); ouvir(Escuta.Silencio); assertFalse(milo.conversando)
        assertEquals(2, fala.ditas.size)
    }

    @Test fun `acordado no meio de uma conversa dos outros, volta calado`() {
        temSabio = true
        for (s in listOf("thank you", "bye", "okay thanks")) { milo.atender(); passar(); ouvir(Escuta.Texto(listOf(s))); passar(3_000); assertFalse(milo.conversando) }
        assertEquals(0 to 0, perguntas.size to fala.ditas.size); assertTrue("despedida" in registro.last())
        // It looks like a question, but the model understood it was not with him. Slow or not, nothing comes out.
        milo.atender(); passar(); ouvir(Escuta.Texto(listOf("do fish sleep"))); passar(15_000)
        assertEquals(1 to 0, perguntas.size to fala.ditas.size); assertEquals(listOf(true), duvidas)
        achado.complete(Achado("Sorry.", false, Achado.NAO_ENTENDEU)); passar(3_000)
        assertFalse(milo.conversando); assertEquals(0, fala.ditas.size)
        // Proved it is with him: from then on the conversation is normal.
        achado = CompletableDeferred(Achado("They do.", true)); milo.atender(); passar(); ouvir(Escuta.Texto(listOf("do fish sleep"))); passar(3_000)
        ouvir(Escuta.Texto(listOf("thank you"))); passar(500); assertEquals(2, fala.ditas.size); assertEquals(listOf(true, true), duvidas)
        milo.parar(); passar(); milo.tocar(); passar(); ouvir(Escuta.Texto(listOf("do fish sleep"))); passar(10); assertEquals(false, duvidas.last())
    }
}

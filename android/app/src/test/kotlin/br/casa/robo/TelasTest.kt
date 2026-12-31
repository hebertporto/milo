package br.casa.robo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import br.casa.robo.conversa.BotaoDaTarefa
import br.casa.robo.conversa.Folga
import br.casa.robo.conversa.PainelDoDia
import br.casa.robo.conversa.SinalDaPessoa
import br.casa.robo.conversa.PassoDaRotina
import br.casa.robo.conversa.QuadroDaRotina
import br.casa.robo.conversa.Ritmo
import br.casa.robo.conversa.Rotina
import br.casa.robo.olhos.Rosto
import br.casa.robo.rostos.Aviso
import br.casa.robo.rostos.EstadoDoGuia
import br.casa.robo.rostos.Papel
import br.casa.robo.rostos.Passo
import br.casa.robo.rostos.Pessoa
import br.casa.robo.voz.Fase
import br.casa.robo.voz.Legenda
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime

/** Opens each new screen. With -Dprevia=/folder, saves an image of each. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-port-xhdpi")
class TelasTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val ana = Pessoa("a", "Ana", Papel.RESPONSAVEL, listOf(floatArrayOf(0.6f, 0.8f), floatArrayOf(-1f, 0f)))
    private val leo = Pessoa("l", "Leo", Papel.CRIANCA, listOf(floatArrayOf(1f, 0f)))

    private fun fotografar(nome: String, tela: @Composable () -> Unit) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val c = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        c.get().setContent { tela() }
        repeat(90) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        val v = c.get().window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        var acesos = 0
        for (x in 0 until bmp.width step 8) for (y in 0 until bmp.height step 8) if (android.graphics.Color.luminance(bmp.getPixel(x, y)) > 0.1f) acesos++
        assertTrue("$nome ficou vazia", acesos > 20)
        System.getProperty("previa")?.let { File(it, "tela_$nome.png").outputStream().use { s -> bmp.compress(Bitmap.CompressFormat.PNG, 90, s) } }
        c.pause().stop().destroy()
    }

    @Test fun `todas as telas abrem`() {
        fotografar("pin") { TelaDoPin(Cofre(app), {}, {}) }
        fotografar("ajustes_vazio") { TelaDeAjustes(emptyList(), true, Ritmo.NATURAL, {}, true, {}, {}, {}, {}, {}, {}, {}) }
        fotografar("ajustes") { TelaDeAjustes(listOf(ana, leo), true, Ritmo.NATURAL, {}, true, {}, {}, {}, {}, {}, {}, {}) }
        fotografar("computador") {
            Folha("Settings", "Done", {}) {
                ComputadorDeCasa(null, { _, _ -> Pareamento.CERTO }, { true }, {})
                ComputadorDeCasa("192.168.0.10", { _, _ -> Pareamento.CERTO }, { true }, {})
            }
        }
        fotografar("nome") { QuemE("Leo", Papel.CRIANCA, false, false, false, {}, {}, {}, {}) }
        val camera: @Composable () -> Unit = { Box(Modifier.fillMaxSize().background(Color(0xFF55616A))) }
        fotografar("passo_direita") { Guia("Leo", EstadoDoGuia(Passo.DIREITA, Aviso.AO_ALVO, 0.25f, 0.1f, 0f, setOf(Passo.FRENTE), podePular = true), null, {}, {}, camera) }
        fotografar("passo_cima") { Guia("Leo", EstadoDoGuia(Passo.CIMA, null, 0.05f, -0.9f, 0.5f, setOf(Passo.FRENTE, Passo.DIREITA, Passo.ESQUERDA)), null, {}, {}, camera) }
        fotografar("passo_feito") { Guia("Leo", EstadoDoGuia(Passo.DIREITA, null, 1f, 0f, 1f, setOf(Passo.FRENTE, Passo.DIREITA), confirmado = true), null, {}, {}, camera) }
        val rotina = Rotina("l", "Leo", listOf(PassoDaRotina("Get dressed"), PassoDaRotina("Eat breakfast"), PassoDaRotina("Feed the fish", conferir = true)), chama = LocalTime.of(7, 10), id = "r")
        val hoje = LocalDate.of(2027, 1, 12)
        fotografar("rotinas_vazio") { TelaDeRotinas(emptyList(), null, hoje, LocalTime.of(6, 40), LocalTime.of(20, 0), listOf(ana, leo), {}, {}, {}, { _, _ -> }, {}) }
        fotografar("rotinas") { TelaDeRotinas(listOf(rotina), Folga(hoje, hoje.plusDays(3)), hoje, LocalTime.of(6, 40), LocalTime.of(20, 0), listOf(ana, leo), {}, {}, {}, { _, _ -> }, {}) }
        fotografar("rotina_nova") { TelaDaRotina(null, emptyList(), {}, {}, {}) }
        fotografar("rotina") { TelaDaRotina(rotina, listOf(ana, leo), {}, {}, {}) }
        val quadro = QuadroDaRotina("r", "Leo", listOf("Get dressed", "Eat breakfast", "Pack your lunch", "Brush your teeth").mapIndexed { i, t -> QuadroDaRotina.Item(t, i == 0) }, 18, comecou = true)
        val seguinte = quadro.copy(minutosParaSair = null)
        val outro = quadro.copy(id = "b", nome = "Bia", comecou = false)
        for ((nome, legenda, quadros) in listOf(
            Triple("rosto_rotina", Legenda(), listOf(quadro)),
            Triple("rosto_rotina_fala", Legenda(Fase.FALANDO, dito = "Hey Leo! Eat breakfast. Is it done?"), listOf(seguinte)),
            Triple("rosto_rotina_comecar", Legenda(), listOf(outro)),
        )) fotografar(nome) {
            val a = androidx.compose.ui.platform.LocalContext.current as ComponentActivity
            TelaDoRosto(Rosto(), MedidorDeQuadros(a.window), null, MutableStateFlow(legenda), { 1 }, {}, MutableStateFlow(null), {}, MutableStateFlow(Ligacao.LIGADO), MutableStateFlow(emptyList()), quadros, {}, {}, aoChamar = {})
        }
        fun botao(i: String, nome: String, cor: String, titulo: String, linha: String, feita: Boolean = false) = BotaoDaTarefa(i, titulo, nome, cor, linha, feita)
        val tres = listOf(botao("1", "Ana", "#8fb0ff", "Brush your teeth", "7:10"), botao("2", "Leo", "#8be0a4", "Library book in the backpack before you go", "7:05"), botao("3", "Rui", "#ffb27a", "Take the trash out", "7:00"))
        val fala = "Ana, it's time to brush your teeth. Still open: breakfast and medicine. Leo, today is library day. Put your book in your backpack."
        for ((nome, legenda, painel) in listOf(
            Triple("dia_chamada", Legenda(Fase.FALANDO, dito = fala), PainelDoDia(tres, 2)),
            Triple("dia_feita", Legenda(Fase.FALANDO, dito = "Nice, Ana!"), PainelDoDia(listOf(tres[0].copy(linha = "Done", feita = true), tres[2]))),
            Triple("dia_tarde", Legenda(), PainelDoDia(listOf(tres[0].copy(linha = "From 7:10"), botao("4", "Ana", "#8fb0ff", "Medicine", "Not checked")), titulo = "Ana, still open today")),
            Triple("dia_sinal", Legenda(), PainelDoDia(sinais = listOf(SinalDaPessoa("a", "Ana", "#8fb0ff", 2), SinalDaPessoa("r", "Rui", "#ffb27a", 1)))),
        )) fotografar(nome) {
            val a = androidx.compose.ui.platform.LocalContext.current as ComponentActivity
            TelaDoRosto(Rosto(), MedidorDeQuadros(a.window), null, MutableStateFlow(legenda), { 1 }, {}, MutableStateFlow(null), {}, MutableStateFlow(Ligacao.LIGADO), MutableStateFlow(emptyList()), emptyList(), {}, {}, painel, aoChamar = {})
        }
        fotografar("rosto_carga") {
            val a = androidx.compose.ui.platform.LocalContext.current as ComponentActivity
            val s = Situacao(Cuidador().avaliar(Leitura(30f, 0, 12 * 60, 0), ocupado = false), 30f, 72, naTomada = true, telaInicial = true, perdendoCarga = true)
            TelaDoRosto(Rosto(), MedidorDeQuadros(a.window), s, MutableStateFlow(Legenda()), { 1 }, {}, MutableStateFlow(null), {}, MutableStateFlow(Ligacao.DESLIGADO), MutableStateFlow(listOf(java.time.LocalDateTime.now().plusMinutes(5), java.time.LocalDateTime.now().plusHours(1).plusMinutes(2))), emptyList(), {}, {}, aoChamar = {})
        }
        val foto = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888).also { it.eraseColor(android.graphics.Color.GRAY) }
        fotografar("confirmacao") { Confirmacao("Leo", Passo.entries.associateWith { foto }, ana, {}, {}, {}) }
    }

    @Test fun `a familia volta igual depois de fechar o app`() {
        Familia(app).apply { guardar(ana); guardar(leo); guardar(Pessoa("a", "Ana Maria", Papel.ADULTO, ana.assinaturas)) }
        val lida = Familia(app).pessoas.value
        assertEquals(listOf("Ana Maria", "Leo"), lida.map { it.nome })
        assertArrayEquals(ana.assinaturas[0], lida[0].assinaturas[0], 0f); assertEquals(2, lida[0].assinaturas.size)
        Familia(app).apagar("a")
        assertEquals(listOf("l"), Familia(app).pessoas.value.map { it.id })
        assertFalse(File(app.filesDir, "familia.json").readText().contains("Ana"))
    }

    @Test fun `arquivo estragado nao derruba o app nem e perdido`() {
        File(app.filesDir, "familia.json").writeText("{quebrado")
        assertTrue(Familia(app).pessoas.value.isEmpty())
        assertTrue(File(app.filesDir, "familia.json.estragado").exists())
    }

    @Test fun `o pin abre, erra e faz esperar`() {
        var agora = 1_000_000L
        val c = Cofre(app) { agora }
        assertFalse(c.temPin); assertFalse(c.abrir("1234"))
        c.criar("1234")
        assertTrue(c.abrir("1234"))
        repeat(5) { assertFalse(c.abrir("0000")) }
        assertEquals(30_000L, c.espera)
        assertFalse("nem o certo entra durante a espera", c.abrir("1234"))
        agora += 30_001
        assertTrue(c.abrir("1234")); assertEquals(0L, c.espera)
        assertFalse(app.getSharedPreferences("cofre", 0).all.values.any { it.toString().contains("1234") })
    }
}

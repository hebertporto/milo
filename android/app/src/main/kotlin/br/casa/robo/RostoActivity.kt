package br.casa.robo

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import br.casa.robo.camera.Medida
import br.casa.robo.camera.Vigia
import br.casa.robo.conversa.CondutorDeRotinas
import br.casa.robo.conversa.Conversa
import br.casa.robo.conversa.DiaDaCasa
import br.casa.robo.conversa.PainelDoDia
import br.casa.robo.conversa.QuadroDaRotina
import br.casa.robo.conversa.Resposta
import br.casa.robo.conversa.Rotina
import br.casa.robo.conversa.Gesto
import br.casa.robo.conversa.HoraDeFalar
import br.casa.robo.conversa.Visto
import br.casa.robo.conversa.Ritmo
import br.casa.robo.conversa.GuardaEmArquivo
import br.casa.robo.conversa.ListaDeTarefas
import br.casa.robo.conversa.Tom
import br.casa.robo.olhos.Humor
import br.casa.robo.olhos.Rosto
import br.casa.robo.rostos.Papel
import br.casa.robo.rostos.Pessoa
import br.casa.robo.rostos.QuemEstaAqui
import br.casa.robo.voz.Chamado
import br.casa.robo.voz.FalaDoAndroid
import br.casa.robo.voz.Milo
import br.casa.robo.voz.OuvidoDoAndroid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.lang.ref.WeakReference
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** What the panel shows about the phone. */
data class Situacao(val cuidado: Cuidado, val temperatura: Float, val carga: Int, val naTomada: Boolean, val telaInicial: Boolean, /** Plugged in and losing charge. */ val perdendoCarga: Boolean = false)

enum class Tela { ROSTO, AJUSTES, CADASTRO, ROTINAS, ROTINA }

class RostoActivity : ComponentActivity() {
    private val rosto = Rosto(inicial = Humor.DORMINDO)
    private val cuidador = Cuidador()
    private lateinit var aparelho: Aparelho
    private lateinit var telaInicial: TelaInicial
    private lateinit var medidor: MedidorDeQuadros
    private var situacao by mutableStateOf<Situacao?>(null)
    private var dormindo = true
    private lateinit var fala: FalaDoAndroid
    private lateinit var milo: Milo
    private lateinit var conversa: Conversa
    private lateinit var chamado: Chamado
    private var heyMilo by mutableStateOf(true)
    private lateinit var rotinas: CondutorDeRotinas
    private lateinit var dia: DiaDaCasa
    private lateinit var correio: CorreioDoDia
    private var painelDoDia by mutableStateOf(PainelDoDia())
    private var quadros by mutableStateOf(emptyList<QuadroDaRotina>())
    /** The routine open in Settings. Null when it is new. */
    private var editando by mutableStateOf<Rotina?>(null)
    private val pedirMicrofone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { deixou ->
        if (deixou) milo.tocar() else milo.avisarSemMicrofone()
    }

    private lateinit var familia: Familia
    private lateinit var cofre: Cofre
    private lateinit var vigia: Vigia
    private var tela by mutableStateOf(Tela.ROSTO)
    /** Who is being enrolled again. Null when it is someone new. */
    private var refazendo by mutableStateOf<Pessoa?>(null)
    private val vendo = MutableStateFlow<String?>(null)
    private var ultimaInteracao = 0L
    private var depoisDaPermissao: ((Boolean) -> Unit)? = null
    private val permissao = registerForActivityResult(ActivityResultContracts.RequestPermission()) { sim -> depoisDaPermissao?.invoke(sim); depoisDaPermissao = null }

    /** Who the camera sees now. The voice and the tasks ask here. */
    val quem get() = vigia.quem

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // As the home screen, Android opens the app in another task. Only one face at a time.
        aberta?.get()?.takeIf { it !== this && !it.isFinishing }?.finishAndRemoveTask()
        aberta = WeakReference(this)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Only applies while the app is in front. Changes no phone setting.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The side buttons change his voice volume, not the ringer.
        volumeControlStream = AudioManager.STREAM_MUSIC
        aparelho = Aparelho(applicationContext)
        // He always opens asleep and wakes right after: without this line, opening twice looks like waking twice.
        aparelho.registrar("app aberto: versão ${packageManager.getPackageInfo(packageName, 0).versionName}, processo ${android.os.Process.myPid()}")
        telaInicial = TelaInicial(this)
        medidor = MedidorDeQuadros(window)
        fala = FalaDoAndroid(applicationContext, aoMedir = aparelho::registrar)
        rotinas = CondutorDeRotinas(GuardaEmArquivo(File(filesDir, "rotinas.txt")), registrar = aparelho::registrar, cumprimentar = { id, quando -> horaDeFalar.cumprimentar(id, quando) })
        dia = DiaDaCasa(GuardaEmArquivo(File(filesDir, "dia.txt")), registrar = aparelho::registrar)
        correio = CorreioDoDia(casa, dia, File(filesDir, "calendario.json"), aparelho::registrar)
        conversa = Conversa(ListaDeTarefas(GuardaEmArquivo(File(filesDir, "tarefas.txt"))), rotinas = rotinas, temSabio = { casa.par != null }, sistema = { aparelho.sistema(perdendoCarga = carga.caindo) }, comEstranho = { vigia.quem.value.desconhecidos > 0 }, dia = dia)
        milo = Milo(
            lifecycleScope, rosto, conversa, OuvidoDoAndroid(applicationContext, aoMedir = aparelho::registrar), fala,
            repouso = { if (dormindo) Humor.DORMINDO else Humor.ATENTO }, aoInteragir = ::tocou, aoOcupar = { chamado.parar(); lifecycleScope.launch { casa.acordar() } }, aoEncerrar = { aparelho.registrar("conversa por $it") },
            sabio = casa, aoPesquisar = { aparelho.registrar("computador de casa: $it") }, aoAvisar = aparelho::registrar, alguemAVista = { vigia.quem.value.rostos > 0 },
        )
        chamado = Chamado(applicationContext, alguemAVista = { vigia.quem.value.rostos > 0 }) { c ->
            if (podeEsperar()) {
                val q = vigia.quem.value
                aparelho.registrar("ouviu ${if (c.soONome) "só Milo" else "Hey Milo"}: nota %.2f, som %d dB, rostos à vista %d, conhecidos %d".format(java.util.Locale.ROOT, c.nota, c.volumeDb, q.rostos, q.pessoas.size))
                milo.atender()
            }
        }
        heyMilo = gosto.getBoolean("hey_milo", true)
        cuidador.acordaAs = gosto.getInt("acorda", cuidador.acordaAs)
        cuidador.dormeAs = gosto.getInt("dorme", cuidador.dormeAs)
        Ritmo.entries.find { it.name == gosto.getString("quanto_fala", null) }?.let(::mudarRitmo)
        familia = Familia(applicationContext)
        cofre = Cofre(applicationContext)
        vigia = Vigia(
            applicationContext, this,
            aoOlhar = { o -> if (o == null) rosto.pararDeSeguir() else rosto.seguir(o.x, o.y) }, aoDesistir = ::recomecar,
        )
        // The first task trial is created ready when there is only one person. With more people, choose in Settings > Routines.
        if (!gosto.getBoolean("teste_da_manha", false)) familia.pessoas.value.singleOrNull()?.let {
            rotinas.salvar(testeDaManha(it, LocalDateTime.now(), cuidador.acordaAs.horas()))
            gosto.edit().putBoolean("teste_da_manha", true).apply()
        }
        setContent {
            when (tela) {
                Tela.ROSTO -> TelaDoRosto(
                    rosto, medidor, situacao, milo.legenda, passo = { situacao?.cuidado?.passo ?: 1 },
                    aoTocar = { aparelho.registrar("toque na tela"); tocou() }, aoChamar = ::chamar, camera = vendo, aoAbrirAjustes = { irPara(Tela.AJUSTES) },
                    ligacao = casa.ligacao, timers = timers, quadros = quadros, aoFazer = { tocarNaRotina(it, rotinas::feito) }, aoComecar = { tocarNaRotina(it, rotinas::comecar) },
                    painelDoDia = painelDoDia, aoTocarTarefa = ::tocarNaTarefa, aoAbrirSinal = { tocou(); dia.mostrar(it, LocalDateTime.now()); painelDoDia = dia.painel(LocalDateTime.now()) },
                )
                else -> Ajustes()
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { receber(vigia.quem.value); chamado.esperar(podeEsperar()); delay(400) } }
        }
        lifecycleScope.launch { familia.pessoas.collect { acertarCamera() } }
        lifecycleScope.launch { casa.ligacao.collect { aparelho.registrar("ligação com o modelo: $it") } }
        lifecycleScope.launch {
            // When it drops, retries by itself. Paired over the cable in the middle of the wait, checks right away.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val l = casa.conferir()
                    if (l == Ligacao.LIGADO || l == Ligacao.SEM_MODELO) trocarCalendario()
                    withTimeoutOrNull(if (dormindo) CONFERIR_DORMINDO_MS else if (l == Ligacao.LIGADO) CONFERIR_MS else TENTAR_MS) { casa.ligacao.first { it == Ligacao.PROCURANDO } }
                }
            }
        }
        lifecycleScope.launch {
            // What is saved on the site arrives right away, also with him asleep. The loop above is the fallback.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    casa.ligacao.first { it == Ligacao.LIGADO || it == Ligacao.SEM_MODELO }
                    val chegou = when (correio.esperar()) { true -> trocarCalendario(); false -> true; null -> false }
                    if (!chegou) delay(TENTAR_MS)
                }
            }
        }
        lifecycleScope.launch {
            combine(vigia.quem, vigia.medida, vigia.falha, familia.pessoas, ::descreverCamera).collect { vendo.value = it }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var volta = 0
                while (true) {
                    cuidar(anotar = volta++ % VOLTAS_POR_ANOTACAO == 1)
                    delay(INTERVALO_MS)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { if (tela == Tela.ROSTO) milo.conferirAvisos(ouvirDepois = !dormindo); timers.value = conversa.timers(); delay(1_000) } }
        }
    }

    override fun onStart() { super.onStart(); marcarDespertar(); if (tela == Tela.ROSTO) medidor.ligar(); acertarCamera() }
    override fun onResume() { super.onResume(); window.decorView.post(::telaCheia) }
    override fun onStop() {
        medidor.desligar()
        milo.parar()
        chamado.parar()
        if (tela != Tela.CADASTRO) vigia.parar()
        super.onStop()
    }
    override fun onDestroy() { vigia.encerrar(); fala.fechar(); super.onDestroy() }
    override fun onUserInteraction() { super.onUserInteraction(); ultimaInteracao = SystemClock.elapsedRealtime() }

    @Composable
    private fun Ajustes() {
        val pessoas by familia.pessoas.collectAsState()
        // The PIN lasts while the settings are open. Going back to the face locks again.
        var aberto by remember { mutableStateOf(false) }
        BackHandler { irPara(when (tela) { Tela.CADASTRO, Tela.ROTINAS -> Tela.AJUSTES; Tela.ROTINA -> Tela.ROTINAS; else -> Tela.ROSTO }) }
        when {
            !aberto -> TelaDoPin(cofre, aoAbrir = { aberto = true }, aoSair = { irPara(Tela.ROSTO) })
            tela == Tela.CADASTRO -> TelaDeCadastro(
                refazendo, pessoas, vigia.captura, vigia.falha,
                pedirCamera = ::pedirCamera, aoComecar = vigia::prepararCadastro, aoLigar = vigia::cadastrar, aoPular = vigia::pularPasso,
                aoSalvar = { familia.guardar(it); irPara(Tela.AJUSTES) },
                aoSair = { irPara(Tela.AJUSTES) }, aoPararCamera = vigia::parar,
            )
            tela == Tela.ROTINAS -> {
                var volta by remember { mutableStateOf(0) }
                volta // Routines and days off live outside Compose: changing the round rereads both.
                TelaDeRotinas(
                    rotinas.rotinas, rotinas.folga, LocalDate.now(), cuidador.acordaAs.horas(), cuidador.dormeAs.horas(), pessoas, aoTestar = { rotinas.salvar(testeDaManha(it, LocalDateTime.now(), cuidador.acordaAs.horas())); volta++ },
                    aoEditar = { editando = it; irPara(Tela.ROTINA) }, aoMudarFolga = { rotinas.mudarFolga(it); volta++ },
                    aoMudarSono = { acorda, dorme -> mudarSono(acorda, dorme); volta++ }, aoSair = { irPara(Tela.AJUSTES) },
                )
            }
            tela == Tela.ROTINA -> TelaDaRotina(
                editando, pessoas, aoSalvar = { rotinas.salvar(it); irPara(Tela.ROTINAS) },
                aoApagar = { editando?.let { rotinas.apagar(it.id) }; irPara(Tela.ROTINAS) }, aoSair = { irPara(Tela.ROTINAS) },
            )
            else -> TelaDeAjustes(
                pessoas, abreAoLigar = situacao?.telaInicial == true, ritmo = ritmo, aoMudarRitmo = ::mudarRitmo, heyMilo = heyMilo, aoMudarHeyMilo = { heyMilo = it; gosto.edit().putBoolean("hey_milo", it).apply() }, aoAbrirRotinas = { irPara(Tela.ROTINAS) },
                aoCadastrar = { refazendo = it; irPara(Tela.CADASTRO) }, aoApagar = { familia.apagar(it.id) },
                aoTrocarPin = cofre::criar, aoTrocarTelaInicial = ::trocarTelaInicial, aoSair = { irPara(Tela.ROSTO) },
                computador = ligacaoDaCasa.endereco.collectAsState().value?.substringBeforeLast(':'), aoParear = { c, e -> casa.parear(c, e) }, aoTestarComputador = casa::alcanca, aoEsquecerComputador = casa::esquecer,
            )
        }
    }

    /** Enrollment was opened since the last time on the face. */
    private var cadastrou = false

    private fun irPara(t: Tela) {
        if (t == Tela.CADASTRO) cadastrou = true
        tela = t
        ultimaInteracao = SystemClock.elapsedRealtime()
        if (t != Tela.ROSTO) { milo.parar(); chamado.parar() }
        // The other screens only redraw when something changes: measuring there confuses the history.
        if (t == Tela.ROSTO) medidor.ligar() else medidor.desligar()
        if (t == Tela.ROSTO) {
            tocou()
            // Whoever just enrolled wants to see it work.
            if (cadastrou) { cadastrou = false; horaDeFalar.esquecer() }
        }
        acertarBrilho()
        acertarCamera()
    }

    private fun temCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun pedirCamera(resposta: (Boolean) -> Unit) {
        if (temCamera()) return resposta(true)
        depoisDaPermissao = resposta
        permissao.launch(Manifest.permission.CAMERA)
    }

    /** The camera only opens with someone enrolled, the face on screen and the robot awake. */
    private fun acertarCamera() {
        if (tela == Tela.CADASTRO) return
        val pessoas = familia.pessoas.value
        val pode = tela == Tela.ROSTO && !dormindo && pessoas.any { it.assinaturas.isNotEmpty() } && temCamera() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (pode) vigia.vigiar(pessoas, devagar = situacao?.cuidado?.calor != Calor.NORMAL) else vigia.parar()
    }

    /** Last resort for a camera that does not come back: reopens the app in a clean process. At most once an hour. */
    private fun recomecar() {
        val agora = System.currentTimeMillis()
        if (milo.conversando || tela != Tela.ROSTO || agora - gosto.getLong("recomecou", 0L) in 0 until 3_600_000L) return
        // commit, not apply: the process dies right after.
        gosto.edit().putLong("recomecou", agora).commit()
        Log.w("RoboRostos", "a câmera não voltou; reabrindo o app")
        startActivity(Intent.makeRestartActivityTask(ComponentName(this, RostoActivity::class.java)))
        Runtime.getRuntime().exit(0)
    }

    private val horaDeFalar by lazy { HoraDeFalar(guarda = GuardaEmArquivo(File(filesDir, "ois.txt"))) { p, outros, comEstranho, comOi ->
        val reservado = outros.isEmpty() || !p.adulto && outros.all { it.adulto }
        (if (comEstranho) null else dia.lembrar(p.nome, reservado, comOi, LocalDateTime.now())) ?: conversa.lembrar(p, outros, comEstranho, familia.pessoas.value.map { it.nome }.toSet(), comOi) } }
    private val gosto by lazy { getSharedPreferences("gosto", MODE_PRIVATE) }
    private val ligacaoDaCasa by lazy { LigacaoDaCasa.de(this) }
    private val casa get() = ligacaoDaCasa.casa
    private val timers = MutableStateFlow(emptyList<LocalDateTime>())

    /** What the cable asks to check, on the main thread. */
    internal fun listaPeloCabo() = conversa.resumo()
    /** The next morning: in the small hours that is still today. Neither speaks nor changes anything. */
    internal fun manhaPeloCabo(agora: LocalDateTime = LocalDateTime.now()): String {
        val acorda = cuidador.acordaAs.horas()
        val manha = if (agora.toLocalTime() < acorda) agora.toLocalDate() else agora.toLocalDate().plusDays(1)
        return "acorda às $acorda, dorme às ${cuidador.dormeAs.horas()} | " + rotinas.resumo(manha) + " | " + this.dia.resumo(agora)
    }
    /** Creates or changes a routine, or notes a reminder, without speaking or turning the screen on. */
    internal fun guardarPeloCabo(rotina: String?, apagar: String?, lembrete: String?): String = try {
        when {
            // Someone may have this same routine open in Settings, and saving it later would erase this.
            tela == Tela.ROTINAS || tela == Tela.ROTINA -> "SETTINGS_ABERTO"
            rotina != null -> lerRotinaDoCabo(rotina, rotinas.rotinas, familia.pessoas.value.map { it.id to it.nome }).let { rotinas.salvar(it); "SALVA ${it.id} | " + manhaPeloCabo() }
            apagar != null -> if (rotinas.rotinas.none { it.id == apagar }) "NADA_MUDOU: não há rotina com este id" else { rotinas.apagar(apagar); "APAGADA | " + manhaPeloCabo() }
            else -> conversa.anotarCalado(lembrete.orEmpty())?.let { "ANOTADO: $it" } ?: "NADA_MUDOU: diga o que é e quando"
        }
    } catch (e: IllegalArgumentException) { "NADA_MUDOU: ${e.message}" } catch (e: org.json.JSONException) { "NADA_MUDOU: ${e.message}" } catch (e: java.time.DateTimeException) { "NADA_MUDOU: ${e.message}" }
    internal fun ouvirPeloCabo(frase: String, aoResponder: (String) -> Unit) {
        if (tela != Tela.ROSTO) return aoResponder("SETTINGS_ABERTO")
        aparelho.registrar("frase pelo cabo")
        milo.ouvirEscrito(frase, aoResponder)
    }
    private var ritmo by mutableStateOf(Ritmo.NATURAL)

    private fun mudarRitmo(r: Ritmo) {
        ritmo = r; horaDeFalar.ritmo = r
        gosto.edit().putString("quanto_fala", r.name).apply()
    }


    private fun Int.horas(): LocalTime = LocalTime.of(this / 60, this % 60)

    private fun mudarSono(acorda: LocalTime, dorme: LocalTime) {
        cuidador.acordaAs = acorda.hour * 60 + acorda.minute
        cuidador.dormeAs = dorme.hour * 60 + dorme.minute
        gosto.edit().putInt("acorda", cuidador.acordaAs).putInt("dorme", cuidador.dormeAs).apply()
        marcarDespertar()
    }

    private var despertarEm: LocalDateTime? = null
    private fun marcarDespertar(agora: LocalDateTime = LocalDateTime.now()) {
        despertarEm = Despertar.quando(agora, cuidador.acordaAs, dia.proximaHora(agora))
        Despertar.marcar(this, cuidador.acordaAs, dia.proximaHora(agora))
    }

    private suspend fun trocarCalendario(): Boolean {
        if (!correio.trocar()) return false
        // Sleep hours also come from the site. Only when changed there: what is set on the phone holds until the next change.
        val l = dia.agenda!!.limites; val sono = "${l.dorme} ${l.acorda}"
        if (sono != gosto.getString("sono_do_site", null)) { gosto.edit().putString("sono_do_site", sono).apply(); mudarSono(l.acorda, l.dorme) }
        painelDoDia = dia.painel(LocalDateTime.now())
        return true
    }
    /** Tells the Mac mini right away what just happened. Without a network, it goes in the next round. */
    private fun contarLogo() { if (casa.par != null && casa.ligacao.value != Ligacao.DESLIGADO) lifecycleScope.launch { trocarCalendario() } }

    private fun tocarNaTarefa(id: String) {
        tocou()
        val r = dia.tocar(id, LocalDateTime.now())
        painelDoDia = dia.painel(LocalDateTime.now())
        if (r != null) milo.anunciar(r, interromper = true, porque = "botão") else milo.parar()
        contarLogo()
    }

    /** A task's time comes before everything: he calls even without seeing anyone. */
    private fun chamarNaHora(q: QuemEstaAqui, agora: LocalDateTime): Boolean {
        val impedimento = when {
            situacao?.cuidado?.calor == Calor.QUENTE -> "the phone was too hot"
            tela != Tela.ROSTO -> "the settings were open"
            dormindo -> "he was still asleep"
            milo.conversando -> "someone was talking with him"
            else -> null
        }
        val r = dia.andar(agora, impedimento)
        if (r != null) {
            // Someone called by name does not need another hello today.
            val nomes = dia.chamadosAgora().map { it.nome.lowercase() }
            familia.pessoas.value.filter { it.nome.lowercase() in nomes }.forEach { horaDeFalar.cumprimentar(it.id, agora) }
            horaDeFalar.jaFalou(q.pessoas.map { it.pessoa.id })
            milo.anunciar(r, porque = "tarefa na hora")
            contarLogo()
        }
        painelDoDia = dia.painel(agora)
        return r != null
    }

    /** The on-screen button answers at once, even in the middle of a line. */
    private fun tocarNaRotina(id: String, acao: (String, LocalDateTime) -> Resposta?) {
        tocou()
        acao(id, LocalDateTime.now())?.let { milo.anunciar(it, interromper = true) }
        quadros = rotinas.quadros(LocalDateTime.now())
    }

    /** Someone arrived: first the routine, then the ordinary hello. */
    private fun receber(q: QuemEstaAqui) {
        val agora = LocalDateTime.now()
        if (chamarNaHora(q, agora)) return
        // Woken by a tap in the small hours, he only answers.
        val pode = !dormindo && tela == Tela.ROSTO && !milo.conversando && situacao?.cuidado?.noite == false
        val ids = q.pessoas.map { it.pessoa.id }.toSet()
        val adultos = q.pessoas.filter { it.pessoa.papel != Papel.CRIANCA }.map { it.pessoa.id }.toSet()
        val r = rotinas.notar(ids, adultos, agora, pode)
        quadros = if (dormindo || situacao?.cuidado?.noite != false) emptyList() else rotinas.quadros(agora)
        val ocupados = ids.filter { rotinas.ocupa(it, agora) }
        cumprimentar(q, pode && r == null && ocupados.isEmpty())
        // Someone arrived: the Mac mini starts getting ready, so the first question does not wait. At most once every five minutes.
        if (pode && q.rostos > 0) lifecycleScope.launch { casa.acordar() }
        if (r != null || ocupados.isNotEmpty() || milo.conversando) horaDeFalar.jaFalou(ids)
        r?.let { milo.anunciar(it) }
        avisarCarga(pode && r == null && ocupados.isEmpty() && ids.isNotEmpty() && !milo.conversando)
    }

    private fun agir(g: Gesto) {
        aparelho.registrar(g.motivo)
        when (g) { is Gesto.Falar -> milo.anunciar(g.resposta, porque = "lembrete"); is Gesto.Olhar -> milo.sorrir() }
    }

    private fun cumprimentar(q: QuemEstaAqui, pode: Boolean) {
        val agora = SystemClock.elapsedRealtime()
        val vistos = q.pessoas.map { Visto(it.pessoa.id, it.pessoa.nome, it.pessoa.papel != Papel.CRIANCA) }
        horaDeFalar.ver(vistos, comEstranho = q.rostos > vistos.size, agora, LocalDateTime.now(), pode)?.let { g ->
            agir(g)
        }
    }


    private fun descreverCamera(q: QuemEstaAqui, m: Medida?, falha: String?, pessoas: List<Pessoa>): String? {
        if (falha != null) return falha
        if (m == null || pessoas.isEmpty()) return null
        val nomes = q.pessoas.map { it.pessoa.nome } + List(q.emDuvida) { "not sure" } + List(q.desconhecidos) { "stranger" }
        return "Camera: ${q.rostos} face(s) ${nomes.joinToString()} · score %s · %d + %s ms".format(m.melhorNota?.let { "%.2f".format(it) } ?: "-", m.msAchar, m.msComparar ?: "-")
    }

    override fun onWindowFocusChanged(temFoco: Boolean) {
        super.onWindowFocusChanged(temFoco)
        if (temFoco) telaCheia()
    }

    private fun temMicrofone() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Waits for "Hey Milo" only when awake, with the face on screen and no conversation: asleep, the microphone stays closed. */
    private fun podeEsperar() = heyMilo && !dormindo && tela == Tela.ROSTO && !milo.conversando && temMicrofone()

    private var ultimoChamado = 0L

    private fun chamar() {
        // Picking the phone up gives several taps in a row, and each would open or close the listening.
        val agora = SystemClock.elapsedRealtime()
        if (agora - ultimoChamado < 1_000) return
        ultimoChamado = agora
        aparelho.registrar("toque no rosto")
        if (temMicrofone()) milo.tocar()
        else pedirMicrofone.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun tocou() {
        cuidador.tocou(SystemClock.elapsedRealtime())
        // By day nothing changes, and each tap need not wait for a new reading.
        if (dormindo) lifecycleScope.launch { cuidar(anotar = false) }
    }

    private suspend fun cuidar(anotar: Boolean) {
        val b = aparelho.bateria()
        val l = aparelho.leitura(b)
        // A conversation counts as interaction from start to end: he never sleeps in the middle of one.
        if (milo.conversando) cuidador.tocou(l.agoraMs)
        val c = cuidador.avaliar(l, ocupado = LocalDateTime.now().let { rotinas.vale(it) || dia.vale(it) })
        LocalDateTime.now().let { if (Despertar.quando(it, cuidador.acordaAs, dia.proximaHora(it)) != despertarEm) marcarDespertar(it) }
        // Android may bring the bars back, for example after updating the app.
        if (tela == Tela.ROSTO) telaCheia()
        if (carga.caindo != carga.run { ver(b.carga, b.naTomada); caindo }) aparelho.registrar(if (carga.caindo) "carga caindo no cabo: ${b.carga}%, fonte ${b.fonte}" else "carga parou de cair: ${b.carga}%")
        situacao = Situacao(c, b.temperatura, b.carga, b.naTomada, telaInicial.disponivel && telaInicial.escolhida, carga.caindo)
        medidor.passo = c.passo
        acertarBrilho()
        // Only at the turn: in between, the mood belongs to whoever is talking to the robot.
        if (c.dormir != dormindo) {
            dormindo = c.dormir
            aparelho.registrar(c.motivo())
            if (dormindo) chamado.parar()
            if (!milo.conversando) rosto.pedirHumor(if (dormindo) Humor.DORMINDO else Humor.ACORDANDO)
        }
        // Settings left open and forgotten would stay unlocked, with a still image on screen.
        val limite = when (tela) { Tela.ROSTO -> Long.MAX_VALUE; Tela.AJUSTES -> 2 * 60_000L; Tela.CADASTRO, Tela.ROTINAS, Tela.ROTINA -> 4 * 60_000L }
        if (l.agoraMs - ultimaInteracao > limite) irPara(Tela.ROSTO)
        acertarCamera()
        if (anotar) withContext(Dispatchers.IO) { aparelho.anotar(l, b, c, medidor.resumo.takeIf { tela == Tela.ROSTO }) }
    }

    private val carga = VigiaDaCarga()

    /** Only by day, with someone known nearby and no task in progress: talking to an empty kitchen does not help. */
    private fun avisarCarga(podeFalar: Boolean) {
        val s = situacao ?: return
        if (podeFalar) carga.avisar(s.carga)?.let { aparelho.registrar("falou: carga caindo"); milo.comentar(it, Tom.PREOCUPADO) }
    }

    private fun acertarBrilho() {
        // During enrollment, the screen also lights the face.
        val brilho = when (tela) { Tela.ROSTO -> situacao?.cuidado?.brilho ?: return; Tela.AJUSTES, Tela.ROTINAS, Tela.ROTINA -> 0.6f; Tela.CADASTRO -> 0.95f }
        if (window.attributes.screenBrightness != brilho) window.attributes = window.attributes.apply { screenBrightness = brilho }
    }

    private fun trocarTelaInicial() {
        if (situacao?.telaInicial == true) telaInicial.desfazer() else telaInicial.oferecer()
        lifecycleScope.launch { cuidar(anotar = false) }
    }

    private fun telaCheia() = WindowInsetsControllerCompat(window, window.decorView).run {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }

    internal companion object {
        private const val INTERVALO_MS = 10_000L
        private const val VOLTAS_POR_ANOTACAO = 6
        private const val CONFERIR_MS = 30_000L
        private const val TENTAR_MS = 15_000L
        private const val CONFERIR_DORMINDO_MS = 5 * 60_000L
        internal var aberta: WeakReference<RostoActivity>? = null
    }
}

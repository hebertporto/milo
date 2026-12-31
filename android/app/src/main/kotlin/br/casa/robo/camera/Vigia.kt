package br.casa.robo.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import br.casa.robo.rostos.Atencao
import br.casa.robo.rostos.Comparador
import br.casa.robo.rostos.Descarte
import br.casa.robo.rostos.Economia
import br.casa.robo.rostos.EstadoDoGuia
import br.casa.robo.rostos.Exposicao
import br.casa.robo.rostos.Filtro
import br.casa.robo.rostos.GuiaDoCadastro
import br.casa.robo.rostos.Lugar
import br.casa.robo.rostos.Olhar
import br.casa.robo.rostos.Passo
import br.casa.robo.rostos.Pessoa
import br.casa.robo.rostos.Pose
import br.casa.robo.rostos.QuemEstaAqui
import br.casa.robo.rostos.Retomada
import br.casa.robo.rostos.RostoNaCamera
import br.casa.robo.rostos.Sentinela
import br.casa.robo.rostos.Trilha
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.hypot

/** What enrollment shows: the progress and a crop of each step, only in memory. */
data class Captura(val guia: EstadoDoGuia, val recortes: Map<Passo, Bitmap> = emptyMap(), val assinaturas: List<FloatArray> = emptyList())

/** Numbers to follow in the panel and in the log: adb logcat -s RoboRostos */
data class Medida(val msAchar: Long, val msComparar: Long?, val melhorNota: Float?)

/**
 * The front camera. Works on its own low-priority thread, and looks only a few times per second:
 * the animation has priority, and the phone heats up less.
 * [vigiar], [prepararCadastro], [cadastrar] and [parar] are called on the main thread.
 */
class Vigia(
    private val contexto: Context,
    private val dono: LifecycleOwner,
    /** Where the eyes should point, or null with nobody there. Called on the watcher's thread, a few times per second. */
    private val aoOlhar: (Olhar?) -> Unit = {},
    /** Rebuilding the camera was not enough. Called on the main thread, again every 5 minutes while there is no image. */
    private val aoDesistir: () -> Unit = {},
) {
    private sealed interface Modo
    private data object Parado : Modo
    private class Reconhecer(@Volatile var familia: List<Pessoa>, @Volatile var devagar: Boolean) : Modo
    private class Cadastrar(val guia: GuiaDoCadastro, val tela: PreviewView) : Modo { val recortes = mutableMapOf<Passo, Bitmap>(); @Volatile var pular = false }

    private val linha = Executors.newSingleThreadExecutor { r -> Thread(r, "vigia") }
    @Volatile private var modo: Modo = Parado
    private var provedor: ProcessCameraProvider? = null
    private var pedido = 0

    // To notice the camera died: it does not warn, it just stops sending images.
    private val retomada = Retomada()
    private var ligouEm = 0L
    private var naoAbriu = false
    @Volatile private var ultimaImagem = 0L

    // Lives between one use of the camera and the next, so opening the settings does not look like a new arrival.
    private val sentinela = Sentinela(::anotarPassagem)
    private var retina: Retina? = null
    private val atencao = Atencao()
    private var ultimaBuscaLonge = 0L
    private var menorVisto = 0f
    private var viuEm = 0L
    private var mexeuEm = 0L
    private var ultimoOlhar: Olhar? = null
    private var ultimoLog = 0L
    private var ultimoDescarte = 0L
    private var larguraDaImagem = 0
    @Volatile private var exposicaoMs = 0f
    @Volatile private var iso = 0
    @Volatile private var ajustador: Ajustador? = null
    @Volatile private var poupador: Poupador? = null

    private val _quem = MutableStateFlow(QuemEstaAqui())
    val quem: StateFlow<QuemEstaAqui> = _quem
    private val _captura = MutableStateFlow(Captura(EstadoDoGuia(Passo.FRENTE)))
    val captura: StateFlow<Captura> = _captura
    private val _medida = MutableStateFlow<Medida?>(null)
    val medida: StateFlow<Medida?> = _medida
    private val _falha = MutableStateFlow<String?>(null)
    val falha: StateFlow<String?> = _falha

    /** Called every few seconds while the camera should be on: this is where he notices he went blind. */
    fun vigiar(familia: List<Pessoa>, devagar: Boolean) {
        val agora = SystemClock.elapsedRealtime()
        val m = modo as? Reconhecer
        if (m != null) {
            m.devagar = devagar
            if (m.familia !== familia) { m.familia = familia; linha.execute { sentinela.esquecerRostos() } }
            if (ultimaImagem > ligouEm) retomada.vendo(agora)
            if (agora - maxOf(ligouEm, ultimaImagem) < SEM_IMAGEM_MS) return
        } else if (!naoAbriu) return ligar(Reconhecer(familia, devagar))

        val acao = retomada.cega(agora)
        if (acao == Retomada.Acao.ESPERAR) return
        val motivo = if (m == null) "não abriu" else "sem imagem há ${(agora - maxOf(ligouEm, ultimaImagem)) / 1_000} s"
        Log.w(TAG, "câmera $motivo; tentativa ${retomada.tentativas}: $acao")
        linha.execute { anotar("camera.csv", "hora;motivo;tentativa;acao", "${agoraEscrito()};$motivo;${retomada.tentativas};$acao") }
        if (acao == Retomada.Acao.DESISTIR) aoDesistir()
        ligar(Reconhecer(familia, devagar), refazer = true)
        _falha.value = "The camera stopped. Trying again"
    }

    fun prepararCadastro() { parar(); _captura.value = Captura(EstadoDoGuia(Passo.FRENTE)) }

    fun cadastrar(tela: PreviewView) {
        ligar(Cadastrar(GuiaDoCadastro(), tela), refazer = naoAbriu)
    }

    fun pularPasso() { (modo as? Cadastrar)?.pular = true }

    fun parar() {
        if (modo === Parado) return
        modo = Parado
        pedido++
        provedor?.unbindAll()
        _quem.value = QuemEstaAqui()
        _medida.value = null
        linha.execute { sentinela.esquecerRostos(); ultimoOlhar = null; aoOlhar(null) }
    }

    fun encerrar() { parar(); linha.shutdown() }

    /** With [refazer], throws the whole CameraX away: after the service crashes, it keeps an empty camera list. */
    private fun ligar(novo: Modo, refazer: Boolean = false) {
        modo = novo
        naoAbriu = false
        ligouEm = SystemClock.elapsedRealtime()
        if (refazer) descartarProvedor()
        // Without names: proves the saved faces loaded, for example after updating the app.
        if (novo is Reconhecer) Log.i(TAG, "família: ${novo.familia.size} pessoas, assinaturas=${novo.familia.map { it.assinaturas.size }}")
        ajustador = null
        poupador = null
        exposicaoMs = 0f
        _falha.value = null
        _quem.value = QuemEstaAqui()
        val meu = ++pedido
        val futuro = ProcessCameraProvider.getInstance(contexto)
        futuro.addListener({
            if (meu != pedido) return@addListener
            try {
                val p = futuro.get().also { provedor = it }
                p.unbindAll()
                prender(p, novo)
            } catch (e: Exception) {
                Log.e(TAG, "a câmera não abriu", e)
                _falha.value = "The camera did not open"
                naoAbriu = true
                // Tries again on the next round, instead of assuming it is on.
                modo = Parado
            }
        }, ContextCompat.getMainExecutor(contexto))
    }

    /** The library marks shutdown as test-only, but it is the only way to start over without killing the app. */
    @SuppressLint("VisibleForTests")
    private fun descartarProvedor() {
        try { provedor?.shutdownAsync() } catch (e: Exception) { Log.w(TAG, "o CameraX não desligou direito", e) }
        provedor = null
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun prender(p: ProcessCameraProvider, m: Modo) {
        val frontal = CameraSelector.DEFAULT_FRONT_CAMERA
        val construtor = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setResolutionSelector(
                ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    // At 2560 x 1920 it saw farther, but the S9+ went from 33 to 38 °C in 13 minutes with nobody in front.
                    .setResolutionStrategy(ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build(),
            )
        var faixas = emptyList<Pair<Int, Int>>()
        if (m is Reconhecer) {
            // People come in walking. At 30 per second, each photo lasts at most 1/30 s and blurs less;
            // with fewer images per second, the camera would lengthen the photo in the dark.
            faixas = Camera2CameraInfo.from(p.getCameraInfo(frontal)).getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.map { it.lower to it.upper }.orEmpty()
            Log.i(TAG, "imagens por segundo: oferece=$faixas cheio=${Economia.cheio(faixas)} poupado=${Economia.poupado(faixas)}")
            Economia.cheio(faixas)?.let { Range(it.first, it.second) }?.let {
                Camera2Interop.Extender(construtor).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
            }
            Camera2Interop.Extender(construtor).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, t: TotalCaptureResult) {
                    exposicaoMs = (t.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return) / 1e6f
                    iso = t.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
                }
            })
        }
        val analise = construtor.build().also { it.setAnalyzer(linha) { imagem -> olhar(imagem, m) } }
        if (m is Cadastrar) {
            val previa = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()).build()
            previa.surfaceProvider = m.tela.surfaceProvider
            p.bindToLifecycle(dono, frontal, previa, analise)
        } else {
            val c = p.bindToLifecycle(dono, frontal, analise)
            ajustador = ajustadorPara(c)
            // Both send options to the camera, and one's would erase the other's.
            if (ajustador == null) poupador = poupadorPara(c, faixas)
        }
    }

    /** Applies the [Economia] to the camera. */
    @OptIn(ExperimentalCamera2Interop::class)
    private inner class Poupador(private val controle: Camera2CameraControl, private val cheio: Pair<Int, Int>, private val poupado: Pair<Int, Int>) {
        private val economia = Economia()
        private var poupando = false

        fun conferir(temRosto: Boolean, agora: Long) {
            val quer = economia.poupar(temRosto, agora)
            if (quer == poupando) return
            poupando = quer
            val f = if (quer) poupado else cheio
            controle.setCaptureRequestOptions(CaptureRequestOptions.Builder().setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(f.first, f.second)).build())
            Log.i(TAG, "câmera a ${f.first}-${f.second} imagens por segundo")
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun poupadorPara(c: Camera, faixas: List<Pair<Int, Int>>): Poupador? {
        return Poupador(Camera2CameraControl.from(c.cameraControl), Economia.cheio(faixas) ?: return null, Economia.poupado(faixas) ?: return null)
    }

    /** Applies the [Exposicao] to the camera. Null on cameras that accept no manual setting: there, automatic stands. */
    @OptIn(ExperimentalCamera2Interop::class)
    private inner class Ajustador(private val controle: Camera2CameraControl, private val exposicao: Exposicao) {
        private var ligado = false
        private var mudouEm = SystemClock.elapsedRealtime()

        fun conferir(media: Float, agora: Long) {
            // Waits for the previous change to show in the image. At first, waits for the automatic mode to settle.
            if (agora - mudouEm < (if (ligado) 400 else 1_500) || exposicaoMs == 0f) return
            val a = (if (ligado) exposicao.corrigir(media) else exposicao.comecar((exposicaoMs * 1e6f).toLong(), iso)) ?: return
            ligado = true
            mudouEm = agora
            controle.setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, a.tempoNs)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, a.iso)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(a.tempoNs, 33_333_333L)).build(),
            )
            Log.i(TAG, "exposicao: brilho=${media.toInt()} vai para ${a.tempoNs / 1e6} ms iso ${a.iso}")
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun ajustadorPara(c: Camera): Ajustador? {
        val info = Camera2CameraInfo.from(c.cameraInfo)
        val manual = info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
        val isos = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val tempos = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        Log.i(TAG, "ajuste manual=$manual iso=$isos tempo=$tempos")
        if (!manual || isos == null || tempos == null) return null
        return Ajustador(Camera2CameraControl.from(c.cameraControl), Exposicao(isos.lower, isos.upper, tempos.lower, tempos.upper))
    }

    /** On the watcher's thread. While the image is not closed, the camera delivers no other: the pause at the end sets the pace. */
    private fun olhar(imagem: ImageProxy, m: Modo) {
        var pausa = 0L
        val comeco = SystemClock.elapsedRealtime()
        try {
            if (modo !== m) return
            ultimaImagem = comeco
            Process.setThreadPriority(if (m is Cadastrar) Process.THREAD_PRIORITY_DEFAULT else Process.THREAD_PRIORITY_BACKGROUND)
            val r = retina ?: abrirRetina().also { retina = it }
            val plano = imagem.planes[0]
            val rgba = Mat(imagem.height, imagem.width, CvType.CV_8UC4, plano.buffer, plano.rowStride.toLong())
            try {
                val i = Imagem(rgba, imagem.imageInfo.rotationDegrees)
                when (m) {
                    is Reconhecer -> pausa = reconhecer(r, i, m)
                    is Cadastrar -> cadastrar(r, i, m)
                    Parado -> Unit
                }
            } finally { rgba.release() }
            _falha.value = null
        } catch (e: Exception) {
            Log.e(TAG, "falha ao olhar", e)
            _falha.value = "Face recognition stopped"
            pausa = 2_000
        } finally {
            // Sleeps in short pieces, so enrollment opens without waiting.
            while (modo === m && SystemClock.elapsedRealtime() - comeco < pausa) SystemClock.sleep(40)
            imagem.close()
        }
    }

    private fun reconhecer(r: Retina, img: Imagem, m: Reconhecer): Long {
        val agora = SystemClock.elapsedRealtime()
        larguraDaImagem = img.largura
        val largura = img.largura.toFloat()
        // To follow someone already near, the small copy is enough. Every second it also looks for people far away.
        val perto = ultimoOlhar != null && menorVisto > PERTO_O_BASTANTE && agora - ultimaBuscaLonge < 1_000
        if (!perto) ultimaBuscaLonge = agora
        val achados = r.achar(img, if (perto) LADO_PERTO else LADO_LONGE)
        menorVisto = achados.minOfOrNull { it.largura / largura } ?: 0f
        poupador?.conferir(achados.isNotEmpty(), agora)
        ajustador?.conferir(r.brilho(img, achados.firstOrNull()), agora)
        val msAchar = SystemClock.elapsedRealtime() - agora
        val lugares = achados.map { Lugar((it.x + it.largura / 2) / largura, (it.y + it.altura / 2) / largura, it.largura / largura) }
        val trilhas = sentinela.acompanhar(lugares, agora)
        // Before comparing: the eyes do not wait for recognition.
        olharPara(atencao.escolher(trilhas.zip(lugares), agora)?.let { Olhar.para(it, img.altura / largura) }, agora, m)
        var msComparar: Long? = null
        var nota: Float? = null
        var faltam = false
        var foto = ""
        for ((a, t) in achados.zip(trilhas)) {
            if (t.conclusao == null) faltam = true
            t.visto(a.certeza)
            if (!sentinela.precisaComparar(t, agora)) continue
            Filtro.peloLugar(a.largura, a.pose.giro)?.let { descartar(t, it, a, null); continue }
            val c = r.recortar(img, a)
            val ruim = Filtro.pelaFoto(c.luz, c.nitidez)
            if (ruim != null) descartar(t, ruim, a, c) else {
                val antes = SystemClock.elapsedRealtime()
                val palpite = Comparador.comparar(r.assinar(c), m.familia)
                msComparar = (msComparar ?: 0) + SystemClock.elapsedRealtime() - antes
                if (palpite.nota > (nota ?: -2f)) foto = " giro=%.2f subida=%.2f luz=%.0f nitidez=%.0f".format(Locale.ROOT, a.pose.giro, a.pose.subida, c.luz, c.nitidez)
                nota = maxOf(nota ?: -1f, palpite.nota)
                sentinela.votar(t, palpite, agora)
            }
            c.imagem.release()
        }
        val quem = sentinela.concluir(agora)
        if (modo !== m) return 0
        _quem.value = quem
        _medida.value = Medida(msAchar, msComparar ?: _medida.value?.msComparar, nota ?: _medida.value?.melhorNota?.takeIf { achados.isNotEmpty() })
        if (nota != null || agora - ultimoLog > 30_000) {
            ultimoLog = agora
            Log.i(TAG, "rostos=${quem.rostos} reconhecidos=${quem.pessoas.size} estranhos=${quem.desconhecidos} duvida=${quem.emDuvida} nota=${nota ?: "-"}$foto largura=${achados.firstOrNull()?.largura?.toInt() ?: 0}px achar=${msAchar}ms comparar=${msComparar ?: "-"}ms imagem=${img.largura}x${img.altura} exposicao=${exposicaoMs}ms iso=$iso")
        }
        val ritmo = when { achados.isEmpty() -> 700L; faltam -> 130L; agora - mexeuEm < 3_000 -> 150L; else -> 350L }
        return if (m.devagar) ritmo * 2 else ritmo
    }

    /** Always counts, and writes to the log at most once a second. */
    private fun descartar(t: Trilha, motivo: Descarte, a: Achado, c: Recorte?) {
        t.descartar(motivo)
        val agora = SystemClock.elapsedRealtime()
        if (agora - ultimoDescarte < 1_000) return
        ultimoDescarte = agora
        Log.i(TAG, "não comparou: $motivo largura=${a.largura.toInt()}px giro=%.2f luz=${c?.luz?.toInt() ?: "-"} nitidez=${c?.nitidez?.toInt() ?: "-"} certeza=%.2f iso=$iso".format(Locale.ROOT, a.pose.giro, a.certeza))
    }

    private fun olharPara(o: Olhar?, agora: Long, m: Reconhecer) {
        if (modo !== m) return
        if (o == null) {
            // A frame without a face is common. Gives up only after a moment, looking at where the person was.
            if (ultimoOlhar != null && agora - viuEm > 1_500) { ultimoOlhar = null; aoOlhar(null) }
            return
        }
        viuEm = agora
        if (ultimoOlhar?.let { hypot(it.x - o.x, it.y - o.y) > 0.05f } != false) { mexeuEm = agora; ultimoOlhar = o }
        aoOlhar(o)
    }

    private fun cadastrar(r: Retina, img: Imagem, m: Cadastrar) {
        val agora = SystemClock.elapsedRealtime()
        if (m.pular) { m.pular = false; m.guia.pular() }
        if (m.guia.estado.pronto) return
        val achados = r.achar(img, LADO_PERTO)
        val recortes = achados.map { r.recortar(img, it) }
        val larg = img.largura.toFloat(); val alt = img.altura.toFloat()
        // The preview is mirrored, like a real mirror. Turn and position follow what the person sees.
        val vistos = achados.zip(recortes) { a, c ->
            RostoNaCamera(1f - (a.x + a.largura / 2) / larg, (a.y + a.altura / 2) / alt, a.largura / larg, Pose(-a.pose.giro, a.pose.subida), c.luz, c.nitidez)
        }
        val passo = m.guia.estado.passo
        // Finds come from largest to smallest, and the guide only accepts when the largest is alone.
        val e = m.guia.olhar(vistos, agora) { r.assinar(recortes[0]) }
        if (e.confirmado && passo !in m.recortes) {
            val rgba = Mat()
            Imgproc.cvtColor(recortes[0].imagem, rgba, Imgproc.COLOR_BGR2RGBA)
            Core.flip(rgba, rgba, 1)
            m.recortes[passo] = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(rgba, it) }
            rgba.release()
            Log.i(TAG, "passo $passo captado: ${vistos[0].pose} luz=${vistos[0].luz} nitidez=${vistos[0].nitidez} largura=${vistos[0].largura}")
        }
        recortes.forEach { it.imagem.release() }
        if (modo === m) _captura.value = Captura(e, m.recortes.toMap(), if (e.pronto) m.guia.assinaturas else emptyList())
    }

    /**
     * One line per face that passed, without a name, to measure from how far and how fast he recognizes:
     * adb shell cat /sdcard/Android/data/br.casa.robo/files/passagens.csv
     */
    private fun anotarPassagem(t: Trilha) {
        if (larguraDaImagem == 0) return
        fun px(l: Float?) = l?.let { (it * larguraDaImagem).toInt().toString() } ?: ""
        val linha = "%s;%d;%s;%s;%s;%s;%d;%.2f;%.1f;%d;%d;%s;%.2f".format(
            Locale.ROOT, agoraEscrito(), t.sumiuEm - t.surgiuEm, px(t.larguraInicial), px(t.larguraMaxima),
            t.reconhecidoEm?.let { it - t.surgiuEm } ?: "", px(t.larguraAoReconhecer), t.comparacoes, t.notaMaxima, exposicaoMs, iso, larguraDaImagem,
            t.descartes.entries.joinToString(" ") { "${it.key}=${it.value}" }, t.certezaDeRosto,
        )
        Log.i(TAG, "passagem $linha")
        anotar("passagens.csv", "hora;durou_ms;px_inicio;px_maximo;reconheceu_em_ms;px_ao_reconhecer;comparacoes;nota_maxima;exposicao_ms;iso;largura_imagem;nao_comparou;certeza_de_rosto", linha)
    }

    /** Always with seconds: toString omits them when they are zero. */
    private fun agoraEscrito(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT))

    private fun anotar(nome: String, cabecalho: String, linha: String) {
        try {
            val arquivo = File(contexto.getExternalFilesDir(null) ?: return, nome)
            // Starts another when it fills up or the columns change, and keeps the previous one.
            if (arquivo.length() > 1_000_000 || (arquivo.exists() && arquivo.useLines { it.firstOrNull() } != cabecalho)) arquivo.renameTo(File(arquivo.parentFile, "anterior-$nome"))
            if (!arquivo.exists()) arquivo.writeText(cabecalho + "\n")
            arquivo.appendText(linha + "\n")
        } catch (e: IOException) { Log.w(TAG, "não deu para anotar em $nome", e) }
    }

    private fun abrirRetina(): Retina {
        check(OpenCVLoader.initLocal()) { "OpenCV não abriu" }
        return Retina(copiar("yunet.onnx"), copiar("sface.onnx"))
    }

    /** OpenCV only opens models from a file. Copies once per app version. */
    private fun copiar(nome: String): String {
        val versao = contexto.packageManager.getPackageInfo(contexto.packageName, 0).lastUpdateTime
        val destino = File(contexto.codeCacheDir, "$versao-$nome")
        if (!destino.exists()) {
            contexto.codeCacheDir.listFiles()?.filter { it.name.endsWith("-$nome") }?.forEach { it.delete() }
            val parcial = File(contexto.codeCacheDir, "$nome.parcial")
            contexto.assets.open(nome).use { de -> parcial.outputStream().use { de.copyTo(it) } }
            check(parcial.renameTo(destino)) { "não deu para copiar $nome" }
        }
        return destino.path
    }

    private companion object {
        const val TAG = "RoboRostos"
        /** The pause between two images never exceeds 2 s. This is well above the time to open the camera. */
        const val SEM_IMAGEM_MS = 12_000L
        /** Longest side of the copy that is searched. From afar, the face needs more pixels. */
        const val LADO_LONGE = 480
        const val LADO_PERTO = 320
        /** Face width, as a fraction of the image, from which the small copy is enough. */
        const val PERTO_O_BASTANTE = 0.08f
    }
}

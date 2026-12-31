package br.casa.robo.voz

import android.os.SystemClock
import android.util.Log
import br.casa.robo.conversa.Conversa
import br.casa.robo.conversa.Resposta
import br.casa.robo.conversa.Sabio
import br.casa.robo.conversa.Tom
import br.casa.robo.olhos.Humor
import br.casa.robo.olhos.Rosto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class Fase { PARADO, /** Asked for the microphone, and it has not opened yet. */ ABRINDO, OUVINDO, PENSANDO, FALANDO }

/** What the screen shows below the face. */
data class Legenda(val fase: Fase = Fase.PARADO, val ouvido: String = "", val dito: String = "", val itens: List<String> = emptyList(), val semSom: Boolean = false)

/** Connects ear, head, voice and face. Everything runs on the main thread, in the screen's [escopo]. */
class Milo(
    private val escopo: CoroutineScope,
    private val rosto: Rosto,
    private val conversa: Conversa,
    private val ouvido: Ouvido,
    private val fala: Fala,
    /** The face when nobody is talking: attentive by day, asleep at night. */
    private val repouso: () -> Humor,
    /** Someone is interacting: time to wake the screen. */
    private val aoInteragir: () -> Unit,
    /** He is about to use the microphone or the speaker: whoever waits for "Hey Milo" closes the microphone before returning. */
    private val aoOcupar: () -> Unit = {},
    /** A listening session ended: what opened it, how the first sentence went and how many requests he understood. Without what was said. */
    private val aoEncerrar: (String) -> Unit = {},
    /** The home computer, which interprets what was said and asks for the phone's tools. */
    private val sabio: Sabio = Sabio { _, _, _ -> null },
    /** An open question ended: how it went and how long it took. Without the question. */
    private val aoPesquisar: (String) -> Unit = {},
    /** A timer or reminder rang. */
    private val aoAvisar: (String) -> Unit = {},
    /** The camera sees someone. */
    private val alguemAVista: () -> Boolean = { false },
) {
    private val _legenda = MutableStateFlow(Legenda())
    val legenda: StateFlow<Legenda> = _legenda.asStateFlow()
    var conversando = false
        private set
    private var trabalho: Job? = null
    /** When he started listening or thinking. */
    private var desde = 0L

    /** Tap: starts listening. During speech, interrupts and listens. Listening, keeps listening. Thinking for a while, gives up. */
    fun tocar() {
        when (_legenda.value.fase) {
            Fase.PARADO -> comecar { conversar(nova = true, porque = TOQUE) }
            // Waits for the speaker to go quiet, so as not to hear the end of his own sentence.
            Fase.FALANDO -> comecar { delay(ECO_MS); conversar(nova = false, porque = "$TOQUE durante a fala") }
            // Someone tapping again wants to be sure of being heard, not to give up: listening ends by itself with silence.
            // The limit is only for a recognizer that got stuck.
            Fase.ABRINDO, Fase.OUVINDO -> if (SystemClock.elapsedRealtime() - desde >= ESCUTA_TRAVADA_MS) parar()
            Fase.PENSANDO -> if (SystemClock.elapsedRealtime() - desde >= TOQUE_REPETIDO_MS) parar()
        }
    }

    /** Heard "Hey Milo". Sometimes it is a mistake: if nobody says anything that makes sense, he goes back to waiting quietly. */
    fun atender() { if (!conversando) comecar { conversar(nova = true, atenta = true, porque = HEY_MILO) } }

    /** Speaks on his own, if it is time for something and nobody is talking. */
    fun conferirAvisos(ouvirDepois: Boolean = true) {
        if (conversando) return
        val aviso = conversa.avisar() ?: return
        comecar {
            aoAvisar(if (aviso.insistir) "tocou: timer ou despertador" else "tocou: lembrete na hora")
            var falou = dizer(aviso, alarme = true)
            // A timer that speaks only once goes unnoticed. A tap on the face ends it.
            if (aviso.insistir) repeat(INSISTIR_VEZES) { delay(INSISTIR_MS); falou = dizer(aviso, alarme = true) }
            if (falou && ouvirDepois) conversar(nova = false, porque = "aviso") else delay(LER_MS)
        }
    }

    /** Says on his own something already decided, such as a routine step. Interrupts a conversation only if [interromper]. */
    fun anunciar(r: Resposta, interromper: Boolean = false, porque: String = "rotina") {
        if (interromper || !conversando) comecar { if (dizer(r)) conversar(nova = false, atenta = r.atenta, porque = porque) }
    }

    /** A line he starts, like the hello to someone arriving. Does not interrupt a conversation or open the microphone. */
    fun comentar(frase: String, tom: Tom) {
        if (!conversando) comecar { dizer(Resposta(frase, tom, continuar = false)) }
    }

    /**
     * A written sentence, as if he had heard it: takes the same path and changes the same list. This is the cable test.
     * Does not open the microphone afterwards. [aoResponder] receives the line before it goes out.
     */
    fun ouvirEscrito(frase: String, aoResponder: (String) -> Unit) = comecar {
        _legenda.update { it.copy(fase = Fase.PENSANDO, ouvido = frase, dito = "") }
        rosto.pedirHumor(Humor.PENSANDO)
        var r = conversa.responder(listOf(frase), teste = true)
        if (r.pesquisar != null) r = pesquisar(r, calado = false)
        aoResponder(r.fala)
        dizer(r)
    }

    /** Saw someone and has nothing to say. Does not count as interaction or close the microphone that waits for "Hey Milo". */
    fun sorrir() {
        if (conversando) return
        escopo.launch {
            rosto.pedirHumor(Humor.FELIZ)
            delay(OLHAR_MS)
            if (!conversando) rosto.pedirHumor(repouso())
        }
    }

    fun parar() {
        trabalho?.cancel()
        trabalho = null
        descansar()
    }

    /** Without a microphone, he explains with the voice and the caption. */
    fun avisarSemMicrofone() = comecar { dizer(Resposta(SEM_MICROFONE, Tom.PREOCUPADO, continuar = false)); delay(LER_MS) }

    private fun comecar(bloco: suspend () -> Unit) {
        trabalho?.cancel()
        conversando = true
        aoOcupar()
        aoInteragir()
        trabalho = escopo.launch {
            try {
                bloco()
                descansar()
            } catch (e: CancellationException) {
                // Whoever canceled has already decided the next face.
                rosto.volumeDaVoz = Float.NaN
                throw e
            }
        }
    }

    /**
     * [atenta]: he was the one who asked, perhaps to an empty kitchen. What makes no sense ends quietly.
     * Sound without words never becomes speech: the kitchen is noisy, and answering it would make Milo talk to himself.
     */
    private suspend fun conversar(nova: Boolean, atenta: Boolean = false, porque: String) {
        val b = Balanco()
        try { ouvirEResponder(nova, atenta, porque, b) } finally { aoEncerrar("$porque: ${b.primeira ?: "interrompida"}, ${b.entendidos} entendidos, ${b.semResposta} sem resposta") }
    }

    private class Balanco { var primeira: String? = null; var entendidos = 0; var semResposta = 0 }

    private suspend fun ouvirEResponder(nova: Boolean, atenta: Boolean, porque: String, b: Balanco) {
        var motivo = porque
        var calado = atenta
        if (nova) conversa.comecar()
        var falhas = 0
        var ruidos = 0
        var silencios = 0
        val porEngano = porque == HEY_MILO
        val porToque = porque.startsWith(TOQUE)
        fun respondeu() = b.entendidos + b.semResposta > 0
        /** After a "Hey Milo", the first sentence still has to prove it is with him. */
        var primeira = porEngano
        while (true) {
            aoInteragir()
            Log.i(TAG, "Abriu a escuta: $motivo")
            desde = SystemClock.elapsedRealtime()
            // The listening face only with the microphone open: whoever speaks before that is not heard.
            _legenda.update { it.copy(fase = Fase.ABRINDO, ouvido = "", semSom = false) }
            rosto.pedirHumor(Humor.ATENTO)
            val escuta = ouvido.ouvir(
                aoAbrir = { _legenda.update { it.copy(fase = Fase.OUVINDO) }; rosto.pedirHumor(Humor.OUVINDO) },
                aoOuvirParte = { p -> _legenda.update { it.copy(ouvido = p, dito = "", itens = emptyList()) } },
                aoTerminarDeFalar = { desde = SystemClock.elapsedRealtime(); _legenda.update { it.copy(fase = Fase.PENSANDO) }; rosto.pedirHumor(Humor.PENSANDO) },
            )
            // The speech service may still be releasing the microphone from last time.
            if (escuta is Escuta.Falha && falhas++ == 0) { motivo = "falha, tenta de novo"; delay(ECO_MS); continue }
            if (escuta is Escuta.Texto) falhas = 0 else if (b.primeira == null) b.primeira = when (escuta) { Escuta.Silencio -> "silêncio"; Escuta.Ruido -> "som sem palavras"; else -> "falha" }
            if (escuta == Escuta.Ruido) {
                ruidos++
                // With someone in front of him, a "Hey Milo" gets another chance, quietly: it may just have been a low voice.
                if (calado && !(primeira && ruidos == 1 && alguemAVista())) return
                if (ruidos > 1) { if (porToque && !respondeu()) dizer(Resposta(NAO_OUVI, continuar = false)); return }
                // After an answer, it is almost always the household talking: listens once more, without looking confused.
                if (!porToque || respondeu()) { motivo = "som sem palavras, ouve calado"; continue }
                // It may have been someone speaking softly: shows he did not catch it, without voice, and listens only once more.
                _legenda.update { it.copy(fase = Fase.PENSANDO, dito = NAO_PEGOU, itens = emptyList()) }
                rosto.pedirHumor(Humor.EM_DUVIDA)
                motivo = "som sem palavras, última vez"
                delay(DUVIDA_MS)
                continue
            }
            // The recognizer gives up after about 5 seconds, too short for a child who is still thinking. At the start of the conversation, listens once more.
            if (escuta == Escuta.Silencio && nova && !respondeu() && ruidos == 0 && silencios++ == 0 && (!porEngano || alguemAVista())) { motivo = "silêncio, ouve mais uma vez"; b.primeira = null; continue }
            // Woke by mistake in the middle of a conversation, and what came was a "bye" or a "thanks" to someone else.
            if (primeira && escuta is Escuta.Texto && conversa.soEncerra(escuta.versoes)) { b.primeira = "despedida"; return }
            var r = when (escuta) {
                is Escuta.Texto -> conversa.responder(escuta.versoes, talvez = primeira)
                // Whoever tapped expects something: he says he did not hear, just once, and stops.
                Escuta.Ruido, Escuta.Silencio -> { if (porToque && nova && !respondeu()) dizer(Resposta(NAO_OUVI, continuar = false)); return }
                Escuta.SemInternet -> Resposta("I can't hear you without the internet. Please check the Wi-Fi.", Tom.PREOCUPADO, continuar = false)
                Escuta.SemMicrofone -> Resposta(SEM_MICROFONE, Tom.PREOCUPADO, continuar = false)
                is Escuta.Falha -> Resposta("Something is wrong with my ears. Please tap me again.", Tom.PREOCUPADO, continuar = false)
            }
            if (r.pesquisar != null) {
                r.ouvido?.let { o -> _legenda.update { it.copy(ouvido = o) } }
                // Called perhaps by mistake, he thinks quietly: the words may come from the TV or from people talking in the room.
                r = pesquisar(r, calado = primeira || calado && r.tom == Tom.CONFUSO)
            }
            if (escuta is Escuta.Texto) {
                if (!r.soube) b.semResposta++ else if (r.tom != Tom.CONFUSO) b.entendidos++
                if (b.primeira == null) b.primeira = if (r.tom == Tom.CONFUSO) "palavras sem sentido" else if (!r.soube) "não soube responder" else "pedido entendido"
            }
            if (calado && (escuta !is Escuta.Texto || r.tom == Tom.CONFUSO)) return
            calado = r.atenta
            if (escuta is Escuta.Texto) primeira = false
            r.ouvido?.let { o -> _legenda.update { it.copy(ouvido = o) } }
            if (escuta is Escuta.Texto) {
                // A short pause: answering at the same instant feels automatic.
                _legenda.update { it.copy(fase = Fase.PENSANDO) }
                rosto.pedirHumor(Humor.PENSANDO)
                delay(PENSAR_MS)
            }
            if (!dizer(r)) { delay(LER_MS); return }
            motivo = "continua a conversa"
        }
    }

    /** Asks the home computer. If the answer takes long, he says a word and keeps a thinking face. */
    private suspend fun pesquisar(pedida: Resposta, calado: Boolean): Resposta = coroutineScope {
        val inicio = SystemClock.elapsedRealtime()
        val busca = async { sabio.perguntar(pedida.pesquisar.orEmpty(), conversa.antes, conversa.mao) }
        fun pensar() { _legenda.update { it.copy(fase = Fase.PENSANDO) }; rosto.pedirHumor(Humor.PENSANDO) }
        pensar()
        for ((espera, frase) in listOf(ESPERA_CURTA_MS to pedida.fala, DEMORA_MS to "Hold on, I'm still working on it.")) {
            if (withTimeoutOrNull(espera) { busca.join() } != null) break
            if (!calado) { dizer(Resposta(frase)); pensar() }
        }
        val a = busca.await()
        aoPesquisar("${if (a == null) "sem contato" else if (a.sabe) "respondeu" else "não soube"} em %.1f s".format(java.util.Locale.ROOT, (SystemClock.elapsedRealtime() - inicio) / 1000f))
        conversa.contar(pedida, a).also { r -> if (a != null && !r.reservada && a.turno.isNotEmpty() && r.fala != a.fala) escopo.launch { sabio.contou(a.turno, r.fala) } }
    }

    /** Shows and speaks. Returns whether the conversation continues. */
    private suspend fun dizer(r: Resposta, alarme: Boolean = false): Boolean {
        _legenda.update { it.copy(dito = r.fala, itens = r.itens, semSom = fala.semSom(alarme)) }
        // Confused and worried appear before the speech, to give time to read the face.
        when (r.tom) {
            Tom.CONFUSO -> { rosto.pedirHumor(Humor.EM_DUVIDA); delay(CARA_MS) }
            Tom.PREOCUPADO -> { rosto.pedirHumor(Humor.PREOCUPADO); delay(CARA_MS) }
            else -> Unit
        }
        _legenda.update { it.copy(fase = Fase.FALANDO) }
        // Until the sound comes out, he keeps his previous face: the mouth only opens along with the voice.
        var soando = false
        val falou = fala.falar(r.fala, alarme) { v ->
            if (!soando) { soando = true; if (r.tom != Tom.CONFUSO) rosto.pedirHumor(Humor.FALANDO) }
            rosto.volumeDaVoz = v
            // The warning disappears as soon as someone turns the volume up.
            _legenda.update { it.copy(semSom = fala.semSom(alarme)) }
        }
        // Changes the face before letting go of the volume: speaking without a measurement, the mouth would invent syllables after the sound.
        if (soando && r.tom != Tom.CONFUSO) rosto.pedirHumor(if (r.tom == Tom.FELIZ) Humor.FELIZ else Humor.ATENTO)
        rosto.volumeDaVoz = Float.NaN
        // Without voice or sound, the caption stays long enough to read.
        if (!falou || fala.semSom(alarme)) delay(LER_MS)
        if (r.tom == Tom.FELIZ) { rosto.pedirHumor(Humor.FELIZ); delay(SORRISO_MS) } else delay(ECO_MS)
        return r.continuar && falou
    }

    private fun descansar() {
        conversando = false
        rosto.volumeDaVoz = Float.NaN
        rosto.pedirHumor(repouso())
        _legenda.value = Legenda()
    }

    private companion object {
        const val TAG = "MiloVoz"
        const val TOQUE = "toque"
        const val NAO_OUVI = "Sorry, I couldn't make out any words. Please tap me and try again, a little closer."
        const val HEY_MILO = "Hey Milo"
        const val SEM_MICROFONE = "I need the microphone to hear you. Tap me and choose Allow."
        const val NAO_PEGOU = "I didn't catch that."
        const val ESPERA_CURTA_MS = 2_500L
        const val DEMORA_MS = 12_000L
        const val TOQUE_REPETIDO_MS = 3_000L
        const val ESCUTA_TRAVADA_MS = 12_000L
        const val DUVIDA_MS = 1_200L
        const val PENSAR_MS = 350L
        const val CARA_MS = 450L
        const val SORRISO_MS = 900L
        const val OLHAR_MS = 1_800L
        /** The microphone must not catch the end of his own speech. */
        const val ECO_MS = 300L
        const val LER_MS = 2_500L
        const val INSISTIR_MS = 3_000L
        const val INSISTIR_VEZES = 3
    }
}

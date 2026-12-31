package br.casa.robo.voz

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

interface Fala {
    /** The volume is zero: he would speak with nobody hearing. [alarme] picks the phone's alarm channel. */
    fun semSom(alarme: Boolean): Boolean
    /** Speaks and returns when done. False if there is no voice. [aoSoar] is only called while sound is coming out, with the volume from 0 to 1, or NaN without a measurement. */
    suspend fun falar(texto: String, alarme: Boolean, aoSoar: (Float) -> Unit): Boolean
    fun fechar()
}

/** Android's voice, in English. */
@OptIn(ExperimentalCoroutinesApi::class)
class FalaDoAndroid(context: Context, /** How long the sound took to come out after the request. */ private val aoMedir: (String) -> Unit = {}) : Fala {
    private class Dita {
        val fim = CompletableDeferred<Boolean>()
        val inicio = CompletableDeferred<Unit>()
        @Volatile var contorno: Contorno? = null
        /** When the first piece of sound was ready. */
        @Volatile var somEm = 0L
    }

    private val ditas = ConcurrentHashMap<String, Dita>()
    private val pronta = CompletableDeferred<Boolean>()
    private var numero = 0
    private val tts: TextToSpeech
    private val motor: String?
    private val audio = context.getSystemService(AudioManager::class.java)

    private fun canal(alarme: Boolean) = if (alarme) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
    override fun semSom(alarme: Boolean) = canal(alarme).let { audio.isStreamMute(it) || audio.getStreamVolume(it) == 0 }

    init {
        val temGoogle = context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).any { it.serviceInfo.packageName == GOOGLE }
        motor = if (temGoogle) GOOGLE else null
        tts = TextToSpeech(context, { pronta.complete(it == TextToSpeech.SUCCESS) }, motor)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) { ditas[id]?.inicio?.complete(Unit) }
            override fun onDone(id: String) { acabou(id, true) }
            override fun onStop(id: String, interrupted: Boolean) { acabou(id, true) }
            @Deprecated("Exigido pela classe") override fun onError(id: String) { acabou(id, false) }
            override fun onError(id: String, erro: Int) { Log.w(TAG, "Erro da voz: $erro"); acabou(id, false) }
            override fun onBeginSynthesis(id: String, taxa: Int, formato: Int, canais: Int) {
                if (formato == AudioFormat.ENCODING_PCM_16BIT) ditas[id]?.contorno = Contorno(taxa, canais)
            }
            override fun onAudioAvailable(id: String, som: ByteArray) { ditas[id]?.run { if (somEm == 0L) somEm = SystemClock.elapsedRealtime(); contorno?.juntar(som) } }
            private fun acabou(id: String, bem: Boolean) { ditas[id]?.run { inicio.complete(Unit); fim.complete(bem) } }
        })
    }

    init {
        // The first line after opening the app took almost 2 s: the voice is only loaded the first time. A silent word pays for that in advance.
        pronta.invokeOnCompletion {
            if (it == null) thread(name = "aquecer-voz") {
                try {
                    if (pronta.getCompleted() && preparar() && ditas.isEmpty())
                        tts.speak("Hello.", TextToSpeech.QUEUE_ADD, Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0f) }, "aquecer")
                } catch (e: Exception) { Log.w(TAG, "aquecer a voz", e) }
            }
        }
    }

    private var preparada: Boolean? = null
    @Synchronized private fun preparar(): Boolean = preparada ?: run {
        val apoio = tts.setLanguage(Locale.US)
        // A little higher than the default voice, to sound like a home robot.
        tts.setPitch(1.18f); tts.setSpeechRate(1.0f)
        Log.i(TAG, "Voz: ${motor ?: tts.defaultEngine}, inglês=$apoio, ${tts.voice?.name}")
        (apoio >= TextToSpeech.LANG_AVAILABLE).also { preparada = it }
    }

    override suspend fun falar(texto: String, alarme: Boolean, aoSoar: (Float) -> Unit): Boolean {
        if (withTimeoutOrNull(5_000) { pronta.await() } != true || !preparar()) return false
        val id = "milo${numero++}"
        val dita = Dita()
        ditas[id] = dita
        try {
            // Conversation uses the channel the side buttons control. A scheduled call plays even with media at zero.
            tts.setAudioAttributes(
                AudioAttributes.Builder().setUsage(if (alarme) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            Log.i(TAG, "Falando: canal=${if (alarme) "alarme" else "mídia"}, volume=${audio.getStreamVolume(canal(alarme))}/${audio.getStreamMaxVolume(canal(alarme))}, sem som=${semSom(alarme)}")
            val pedido = SystemClock.elapsedRealtime()
            if (tts.speak(texto, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) return false
            val limite = SystemClock.elapsedRealtime() + 8_000L + texto.length * 150L
            withTimeoutOrNull(8_000) { dita.inicio.await() } ?: return false
            // "Started" is not sound yet: the voice must be made and the speaker turned on. The mouth waits for the channel to really play.
            val comecou = SystemClock.elapsedRealtime()
            var como = "canal"
            while (!dita.fim.isCompleted && !tocando(alarme)) {
                val agora = SystemClock.elapsedRealtime()
                if (dita.somEm != 0L && agora - dita.somEm > SEM_CANAL_MS) { como = "som pronto"; break }
                if (agora > limite) break
                delay(10)
            }
            if (como == "canal") delay(SAIDA_MS)
            val inicio = SystemClock.elapsedRealtime()
            aoMedir("voz: som ${inicio - pedido} ms depois do pedido (começou ${comecou - pedido}, som pronto ${if (dita.somEm == 0L) "-" else (dita.somEm - pedido).toString()}, por $como)")
            while (!dita.fim.isCompleted && SystemClock.elapsedRealtime() < limite) {
                aoSoar(dita.contorno?.em(SystemClock.elapsedRealtime() - inicio) ?: Float.NaN)
                delay(33)
            }
            return !dita.fim.isCompleted || dita.fim.await()
        } finally {
            if (!dita.fim.isCompleted) tts.stop()
            ditas.remove(id)
        }
    }

    /** The voice is coming out of the channel. Android only lists here what has already started playing. */
    private fun tocando(alarme: Boolean): Boolean {
        val uso = if (alarme) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        return audio.activePlaybackConfigurations.any { it.audioAttributes.run { usage == uso && contentType == AudioAttributes.CONTENT_TYPE_SPEECH } }
    }

    override fun fechar() = tts.shutdown()

    private companion object {
        const val TAG = "MiloVoz"
        /** From the channel opening until sound leaves the speaker. */
        const val SAIDA_MS = 100L
        /** If the channel does not show in the list, the ready sound plus this counts. */
        const val SEM_CANAL_MS = 250L
        const val GOOGLE = "com.google.android.tts"
    }
}

/** The speech volume every 33 ms, for the mouth to follow. The sound arrives before it plays, so it can look ahead. */
internal class Contorno(taxa: Int, canais: Int) {
    private val porPasso = (taxa * canais * PASSO_MS / 1000).coerceAtLeast(1)
    private val volumes = ArrayList<Float>()
    private var maior = 0.05f
    private var soma = 0.0
    private var n = 0
    private var solto: Int? = null

    @Synchronized fun juntar(som: ByteArray) {
        for (b in som) {
            val baixo = solto
            if (baixo == null) { solto = b.toInt() and 0xFF; continue }
            solto = null
            val v = ((b.toInt() shl 8) or baixo) / 32768.0
            soma += v * v
            if (++n == porPasso) {
                val rms = kotlin.math.sqrt(soma / n).toFloat()
                volumes += rms; maior = maxOf(maior, rms); soma = 0.0; n = 0
            }
        }
    }

    @Synchronized fun em(ms: Long): Float = volumes.getOrNull((ms / PASSO_MS).toInt())?.let { kotlin.math.sqrt(it / maior) } ?: if (volumes.isEmpty()) Float.NaN else 0f

    private companion object { const val PASSO_MS = 33 }
}

package br.casa.robo.voz

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

sealed interface Escuta {
    /** The versions of what was said, from most likely to least. */
    data class Texto(val versoes: List<String>) : Escuta
    data object Silencio : Escuta
    /** There was sound, but it did not become words. */
    data object Ruido : Escuta
    data object SemInternet : Escuta
    data object SemMicrofone : Escuta
    data class Falha(val motivo: String) : Escuta
}

interface Ouvido {
    /** Hears one sentence. Canceling the coroutine closes the microphone. */
    suspend fun ouvir(/** The microphone is open: you can speak now. */ aoAbrir: () -> Unit, aoOuvirParte: (String) -> Unit, aoTerminarDeFalar: () -> Unit): Escuta
}

/** Android's speech recognizer, always in English. Call from the main thread. */
class OuvidoDoAndroid(private val context: Context, /** Times and volumes of each listening session, to explain a failure later. No sound or words. */ private val aoMedir: (String) -> Unit = {}) : Ouvido {
    /** Google's is preferred: the device may come with another one chosen. Null: there is none. */
    val servico: ComponentName? by lazy {
        val todos = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
        Log.i(TAG, "Reconhecedores: $todos")
        PREFERIDOS.firstNotNullOfOrNull { p -> todos.firstOrNull { it.packageName == p } } ?: todos.firstOrNull()
    }

    override suspend fun ouvir(aoAbrir: () -> Unit, aoOuvirParte: (String) -> Unit, aoTerminarDeFalar: () -> Unit): Escuta {
        val s = servico ?: return Escuta.Falha("no recognizer")
        return withTimeoutOrNull(LIMITE_MS) {
            suspendCancellableCoroutine { c ->
                val r = SpeechRecognizer.createSpeechRecognizer(context, s)
                var falou = false
                val inicio = SystemClock.elapsedRealtime()
                val m = Medida()
                /** The last text that appeared during the speech. */
                var parcial = ""
                fun ms() = SystemClock.elapsedRealtime() - inicio
                fun fim(e: Escuta) { if (c.isActive) { aoMedir("escuta: ${nome(e)}, ${m.contar(ms())}"); c.resume(e) }; r.destroy() }
                c.invokeOnCancellation { r.cancel(); r.destroy() }
                r.setRecognitionListener(object : RecognitionListener {
                    override fun onResults(b: Bundle?) = textos(b).let { m.certeza = b?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)?.firstOrNull()?.takeIf { x -> x >= 0 }; fim(if (it.isEmpty()) semPalavras() else Escuta.Texto(it)) }
                    override fun onPartialResults(b: Bundle?) { textos(b).firstOrNull()?.let { m.partes++; parcial = it; if (c.isActive) aoOuvirParte(it) } }
                    override fun onEndOfSpeech() { m.calou = ms(); if (c.isActive && falou) aoTerminarDeFalar() }
                    override fun onBeginningOfSpeech() { falou = true; if (m.voz < 0) m.voz = ms() }
                    override fun onError(erro: Int) {
                        m.erro = erro
                        fim(when (erro) {
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Escuta.Silencio
                            SpeechRecognizer.ERROR_NO_MATCH -> semPalavras()
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> Escuta.SemInternet
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, SpeechRecognizer.ERROR_AUDIO -> Escuta.SemMicrofone
                            else -> Escuta.Falha("error $erro")
                        })
                    }
                    override fun onReadyForSpeech(b: Bundle?) { if (m.aberto < 0) m.aberto = ms(); if (c.isActive) aoAbrir() }
                    override fun onRmsChanged(db: Float) { m.som(db) }
                    override fun onBufferReceived(b: ByteArray?) = Unit
                    override fun onEvent(tipo: Int, b: Bundle?) = Unit
                    /** Sometimes it hears the sentence, shows the words and in the end says it found nothing: what it showed counts. */
                    private fun semPalavras() = if (parcial.isNotBlank()) { m.resgatou = true; Escuta.Texto(listOf(parcial)) } else if (falou) Escuta.Ruido else Escuta.Silencio
                    private fun textos(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filter { it.isNotBlank() }
                })
                r.startListening(
                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName),
                )
            }
        } ?: Escuta.Silencio.also { aoMedir("escuta: o reconhecedor travou, $LIMITE_MS ms") }
    }

    /** Written out in full because the final build shortens class names. What was said does not go into the log. */
    private fun nome(e: Escuta) = when (e) {
        is Escuta.Texto -> "texto, ${e.versoes.size} versões"
        Escuta.Silencio -> "silêncio"
        Escuta.Ruido -> "som sem palavras"
        Escuta.SemInternet -> "sem internet"
        Escuta.SemMicrofone -> "sem microfone"
        is Escuta.Falha -> "falha, ${e.motivo}"
    }

    private class Medida {
        /** Milliseconds since the request. -1: did not happen. */
        var aberto = -1L; var voz = -1L; var calou = -1L
        var resgatou = false
        var partes = 0; var erro = 0; var certeza: Float? = null
        private var maior = -99f; private var soma = 0f; private var vezes = 0
        fun som(db: Float) { maior = maxOf(maior, db); soma += db; vezes++ }
        fun contar(fim: Long) = "microfone aberto em $aberto ms, voz notada em $voz ms, calou em $calou ms, fim em $fim ms, volume %.0f no máximo e %.0f em média, $partes partes".format(java.util.Locale.ROOT, maior, if (vezes == 0) -99f else soma / vezes) +
            (if (erro == 0) "" else ", erro $erro") + (if (resgatou) ", valeu o parcial" else "") + certeza?.let { ", certeza %.2f".format(java.util.Locale.ROOT, it) }.orEmpty()
    }

    private companion object {
        const val TAG = "MiloVoz"
        const val LIMITE_MS = 20_000L
        val PREFERIDOS = listOf("com.google.android.googlequicksearchbox", "com.google.android.tts")
    }
}

package io.github.hebertporto.milo.voice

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

sealed interface Listening {
    /** The versions of what was said, from most likely to least. */
    data class Text(val versions: List<String>) : Listening
    data object Silence : Listening
    /** There was sound, but it did not become words. */
    data object Noise : Listening
    data object NoInternet : Listening
    data object NoMicrophone : Listening
    data class Failure(val reason: String) : Listening
}

interface Ear {
    /** Hears one sentence. Canceling the coroutine closes the microphone. */
    suspend fun listen(/** The microphone is open: you can speak now. */ onOpen: () -> Unit, onPartial: (String) -> Unit, onSpeechEnd: () -> Unit): Listening
}

/** Android's speech recognizer, always in English. Call from the main thread. */
class AndroidEar(private val context: Context, /** Times and volumes of each listening session, to explain a failure later. No sound or words. */ private val onMeasure: (String) -> Unit = {}) : Ear {
    /** Google's is preferred: the device may come with another one chosen. Null: there is none. */
    val service: ComponentName? by lazy {
        val everyone = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
        Log.i(TAG, "Recognizers: $everyone")
        PREFERRED.firstNotNullOfOrNull { p -> everyone.firstOrNull { it.packageName == p } } ?: everyone.firstOrNull()
    }

    override suspend fun listen(onOpen: () -> Unit, onPartial: (String) -> Unit, onSpeechEnd: () -> Unit): Listening {
        val s = service ?: return Listening.Failure("no recognizer")
        return withTimeoutOrNull(LIMIT_MS) {
            suspendCancellableCoroutine { c ->
                val r = SpeechRecognizer.createSpeechRecognizer(context, s)
                var spoke = false
                val start = SystemClock.elapsedRealtime()
                val m = Measure()
                /** The last text that appeared during the speech. */
                var partial = ""
                fun ms() = SystemClock.elapsedRealtime() - start
                fun end(e: Listening) { if (c.isActive) { onMeasure("listening: ${name(e)}, ${m.count(ms())}"); c.resume(e) }; r.destroy() }
                c.invokeOnCancellation { r.cancel(); r.destroy() }
                r.setRecognitionListener(object : RecognitionListener {
                    override fun onResults(b: Bundle?) = texts(b).let { m.certainty = b?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)?.firstOrNull()?.takeIf { x -> x >= 0 }; end(if (it.isEmpty()) wordless() else Listening.Text(it)) }
                    override fun onPartialResults(b: Bundle?) { texts(b).firstOrNull()?.let { m.parts++; partial = it; if (c.isActive) onPartial(it) } }
                    override fun onEndOfSpeech() { m.hushed = ms(); if (c.isActive && spoke) onSpeechEnd() }
                    override fun onBeginningOfSpeech() { spoke = true; if (m.voice < 0) m.voice = ms() }
                    override fun onError(error: Int) {
                        m.error = error
                        end(when (error) {
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Listening.Silence
                            SpeechRecognizer.ERROR_NO_MATCH -> wordless()
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> Listening.NoInternet
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, SpeechRecognizer.ERROR_AUDIO -> Listening.NoMicrophone
                            else -> Listening.Failure("error $error")
                        })
                    }
                    override fun onReadyForSpeech(b: Bundle?) { if (m.openness < 0) m.openness = ms(); if (c.isActive) onOpen() }
                    override fun onRmsChanged(db: Float) { m.sound(db) }
                    override fun onBufferReceived(b: ByteArray?) = Unit
                    override fun onEvent(kind: Int, b: Bundle?) = Unit
                    /** Sometimes it hears the sentence, shows the words and in the end says it found nothing: what it showed counts. */
                    private fun wordless() = if (partial.isNotBlank()) { m.rescued = true; Listening.Text(listOf(partial)) } else if (spoke) Listening.Noise else Listening.Silence
                    private fun texts(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filter { it.isNotBlank() }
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
        } ?: Listening.Silence.also { onMeasure("listening: the recognizer hung, $LIMIT_MS ms") }
    }

    /** Written out in full because the final build shortens class names. What was said does not go into the log. */
    private fun name(e: Listening) = when (e) {
        is Listening.Text -> "text, ${e.versions.size} versions"
        Listening.Silence -> "silence"
        Listening.Noise -> "sound without words"
        Listening.NoInternet -> "no internet"
        Listening.NoMicrophone -> "no microphone"
        is Listening.Failure -> "failure, ${e.reason}"
    }

    private class Measure {
        /** Milliseconds since the request. -1: did not happen. */
        var openness = -1L; var voice = -1L; var hushed = -1L
        var rescued = false
        var parts = 0; var error = 0; var certainty: Float? = null
        private var largest = -99f; private var sum = 0f; private var times = 0
        fun sound(db: Float) { largest = maxOf(largest, db); sum += db; times++ }
        fun count(end: Long) = "microphone open in $openness ms, voice noticed in $voice ms, went quiet in $hushed ms, end in $end ms, volume %.0f at most and %.0f on average, $parts parts".format(java.util.Locale.ROOT, largest, if (times == 0) -99f else sum / times) +
            (if (error == 0) "" else ", error $error") + (if (rescued) ", the partial was used" else "") + certainty?.let { ", certainty %.2f".format(java.util.Locale.ROOT, it) }.orEmpty()
    }

    private companion object {
        const val TAG = "MiloVoice"
        const val LIMIT_MS = 20_000L
        val PREFERRED = listOf("com.google.android.googlequicksearchbox", "com.google.android.tts")
    }
}

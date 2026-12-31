package io.github.hebertporto.milo.voice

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

interface Speech {
    /** The volume is zero: he would speak with nobody hearing. [alarm] picks the phone's alarm channel. */
    fun soundless(alarm: Boolean): Boolean
    /** Speaks and returns when done. False if there is no voice. [onRing] is only called while sound is coming out, with the volume from 0 to 1, or NaN without a measurement. */
    suspend fun speak(text: String, alarm: Boolean, onRing: (Float) -> Unit): Boolean
    fun close()
}

/** Android's voice, in English. */
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidSpeech(context: Context, /** How long the sound took to come out after the request. */ private val onMeasure: (String) -> Unit = {}) : Speech {
    private class Spoken {
        val end = CompletableDeferred<Boolean>()
        val start = CompletableDeferred<Unit>()
        @Volatile var outline: Outline? = null
        /** When the first piece of sound was ready. */
        @Volatile var soundAt = 0L
    }

    private val spokenLines = ConcurrentHashMap<String, Spoken>()
    private val ready = CompletableDeferred<Boolean>()
    private var number = 0
    private val tts: TextToSpeech
    private val engine: String?
    private val audio = context.getSystemService(AudioManager::class.java)

    private fun channel(alarm: Boolean) = if (alarm) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
    override fun soundless(alarm: Boolean) = channel(alarm).let { audio.isStreamMute(it) || audio.getStreamVolume(it) == 0 }

    init {
        val hasGoogle = context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).any { it.serviceInfo.packageName == GOOGLE }
        engine = if (hasGoogle) GOOGLE else null
        tts = TextToSpeech(context, { ready.complete(it == TextToSpeech.SUCCESS) }, engine)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) { spokenLines[id]?.start?.complete(Unit) }
            override fun onDone(id: String) { ended(id, true) }
            override fun onStop(id: String, interrupted: Boolean) { ended(id, true) }
            @Deprecated("Required by the class") override fun onError(id: String) { ended(id, false) }
            override fun onError(id: String, error: Int) { Log.w(TAG, "Voice error: $error"); ended(id, false) }
            override fun onBeginSynthesis(id: String, rate: Int, format: Int, channels: Int) {
                if (format == AudioFormat.ENCODING_PCM_16BIT) spokenLines[id]?.outline = Outline(rate, channels)
            }
            override fun onAudioAvailable(id: String, sound: ByteArray) { spokenLines[id]?.run { if (soundAt == 0L) soundAt = SystemClock.elapsedRealtime(); outline?.join(sound) } }
            private fun ended(id: String, well: Boolean) { spokenLines[id]?.run { start.complete(Unit); end.complete(well) } }
        })
    }

    init {
        // The first line after opening the app took almost 2 s: the voice is only loaded the first time. A silent word pays for that in advance.
        ready.invokeOnCompletion {
            if (it == null) thread(name = "warm-voice") {
                try {
                    if (ready.getCompleted() && prepare() && spokenLines.isEmpty())
                        tts.speak("Hello.", TextToSpeech.QUEUE_ADD, Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0f) }, "warm-up")
                } catch (e: Exception) { Log.w(TAG, "warm up the voice", e) }
            }
        }
    }

    private var prepared: Boolean? = null
    @Synchronized private fun prepare(): Boolean = prepared ?: run {
        val support = tts.setLanguage(Locale.US)
        // A little higher than the default voice, to sound like a home robot.
        tts.setPitch(1.18f); tts.setSpeechRate(1.0f)
        Log.i(TAG, "Voice: ${engine ?: tts.defaultEngine}, english=$support, ${tts.voice?.name}")
        (support >= TextToSpeech.LANG_AVAILABLE).also { prepared = it }
    }

    override suspend fun speak(text: String, alarm: Boolean, onRing: (Float) -> Unit): Boolean {
        if (withTimeoutOrNull(5_000) { ready.await() } != true || !prepare()) return false
        val id = "milo${number++}"
        val utterance = Spoken()
        spokenLines[id] = utterance
        try {
            // Conversation uses the channel the side buttons control. A scheduled call plays even with media at zero.
            tts.setAudioAttributes(
                AudioAttributes.Builder().setUsage(if (alarm) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            Log.i(TAG, "Speaking: channel=${if (alarm) "alarm" else "media"}, volume=${audio.getStreamVolume(channel(alarm))}/${audio.getStreamMaxVolume(channel(alarm))}, muted=${soundless(alarm)}")
            val request = SystemClock.elapsedRealtime()
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) return false
            val limit = SystemClock.elapsedRealtime() + 8_000L + text.length * 150L
            withTimeoutOrNull(8_000) { utterance.start.await() } ?: return false
            // "Started" is not sound yet: the voice must be made and the speaker turned on. The mouth waits for the channel to really play.
            val started = SystemClock.elapsedRealtime()
            var how = "channel"
            while (!utterance.end.isCompleted && !playing(alarm)) {
                val now = SystemClock.elapsedRealtime()
                if (utterance.soundAt != 0L && now - utterance.soundAt > NO_CHANNEL_MS) { how = "sound ready"; break }
                if (now > limit) break
                delay(10)
            }
            if (how == "channel") delay(OUTPUT_MS)
            val start = SystemClock.elapsedRealtime()
            onMeasure("voice: sound ${start - request} ms after the request (started ${started - request}, sound ready ${if (utterance.soundAt == 0L) "-" else (utterance.soundAt - request).toString()}, by $how)")
            while (!utterance.end.isCompleted && SystemClock.elapsedRealtime() < limit) {
                onRing(utterance.outline?.at(SystemClock.elapsedRealtime() - start) ?: Float.NaN)
                delay(33)
            }
            return !utterance.end.isCompleted || utterance.end.await()
        } finally {
            if (!utterance.end.isCompleted) tts.stop()
            spokenLines.remove(id)
        }
    }

    /** The voice is coming out of the channel. Android only lists here what has already started playing. */
    private fun playing(alarm: Boolean): Boolean {
        val usage = if (alarm) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        return audio.activePlaybackConfigurations.any { it.audioAttributes.run { usage == usage && contentType == AudioAttributes.CONTENT_TYPE_SPEECH } }
    }

    override fun close() = tts.shutdown()

    private companion object {
        const val TAG = "MiloVoice"
        /** From the channel opening until sound leaves the speaker. */
        const val OUTPUT_MS = 100L
        /** If the channel does not show in the list, the ready sound plus this counts. */
        const val NO_CHANNEL_MS = 250L
        const val GOOGLE = "com.google.android.tts"
    }
}

/** The speech volume every 33 ms, for the mouth to follow. The sound arrives before it plays, so it can look ahead. */
internal class Outline(rate: Int, channels: Int) {
    private val byStep = (rate * channels * STEP_MS / 1000).coerceAtLeast(1)
    private val volumes = ArrayList<Float>()
    private var largest = 0.05f
    private var sum = 0.0
    private var n = 0
    private var loose: Int? = null

    @Synchronized fun join(sound: ByteArray) {
        for (b in sound) {
            val low = loose
            if (low == null) { loose = b.toInt() and 0xFF; continue }
            loose = null
            val v = ((b.toInt() shl 8) or low) / 32768.0
            sum += v * v
            if (++n == byStep) {
                val rms = kotlin.math.sqrt(sum / n).toFloat()
                volumes += rms; largest = maxOf(largest, rms); sum = 0.0; n = 0
            }
        }
    }

    @Synchronized fun at(ms: Long): Float = volumes.getOrNull((ms / STEP_MS).toInt())?.let { kotlin.math.sqrt(it / largest) } ?: if (volumes.isEmpty()) Float.NaN else 0f

    private companion object { const val STEP_MS = 33 }
}

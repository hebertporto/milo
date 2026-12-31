package io.github.hebertporto.milo.voice

import android.os.SystemClock
import android.util.Log
import io.github.hebertporto.milo.conversation.Conversation
import io.github.hebertporto.milo.conversation.Answer
import io.github.hebertporto.milo.conversation.Assistant
import io.github.hebertporto.milo.conversation.Tone
import io.github.hebertporto.milo.eyes.Mood
import io.github.hebertporto.milo.eyes.Face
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

enum class Phase { IDLE, /** Asked for the microphone, and it has not opened yet. */ OPENING, LISTENING, THINKING, TALKING }

/** What the screen shows below the face. */
data class Caption(val phase: Phase = Phase.IDLE, val ear: String = "", val spoken: String = "", val items: List<String> = emptyList(), val soundless: Boolean = false)

/** Connects ear, head, voice and face. Everything runs on the main thread, in the screen's [scope]. */
class Milo(
    private val scope: CoroutineScope,
    private val face: Face,
    private val conversation: Conversation,
    private val ear: Ear,
    private val speech: Speech,
    /** The face when nobody is talking: attentive by day, asleep at night. */
    private val restMood: () -> Mood,
    /** Someone is interacting: time to wake the screen. */
    private val onInteract: () -> Unit,
    /** He is about to use the microphone or the speaker: whoever waits for "Hey Milo" closes the microphone before returning. */
    private val onOccupy: () -> Unit = {},
    /** A listening session ended: what opened it, how the first sentence went and how many requests he understood. Without what was said. */
    private val onClose: (String) -> Unit = {},
    /** The home computer, which interprets what was said and asks for the phone's tools. */
    private val assistant: Assistant = Assistant { _, _, _ -> null },
    /** An open question ended: how it went and how long it took. Without the question. */
    private val onSearch: (String) -> Unit = {},
    /** A timer or reminder rang. */
    private val onNotify: (String) -> Unit = {},
    /** The camera sees someone. */
    private val someoneInView: () -> Boolean = { false },
) {
    private val _caption = MutableStateFlow(Caption())
    val caption: StateFlow<Caption> = _caption.asStateFlow()
    var talking = false
        private set
    private var job: Job? = null
    /** When he started listening or thinking. */
    private var since = 0L

    /** Tap: starts listening. During speech, interrupts and listens. Listening, keeps listening. Thinking for a while, gives up. */
    fun tap() {
        when (_caption.value.phase) {
            Phase.IDLE -> begin { converse(updated = true, why = TAP) }
            // Waits for the speaker to go quiet, so as not to hear the end of his own sentence.
            Phase.TALKING -> begin { delay(ECO_MS); converse(updated = false, why = "$TAP during speech") }
            // Someone tapping again wants to be sure of being heard, not to give up: listening ends by itself with silence.
            // The limit is only for a recognizer that got stuck.
            Phase.OPENING, Phase.LISTENING -> if (SystemClock.elapsedRealtime() - since >= STUCK_LISTENING_MS) stop()
            Phase.THINKING -> if (SystemClock.elapsedRealtime() - since >= REPEATED_TAP_MS) stop()
        }
    }

    /** Heard "Hey Milo". Sometimes it is a mistake: if nobody says anything that makes sense, he goes back to waiting quietly. */
    fun serve() { if (!talking) begin { converse(updated = true, attentive = true, why = HEY_MILO) } }

    /** Speaks on his own, if it is time for something and nobody is talking. */
    fun checkNotices(listenLater: Boolean = true) {
        if (talking) return
        val notice = conversation.notify() ?: return
        begin {
            onNotify(if (notice.insist) "rang: timer or alarm" else "rang: reminder on time")
            var spoke = say(notice, alarm = true)
            // A timer that speaks only once goes unnoticed. A tap on the face ends it.
            if (notice.insist) repeat(INSIST_TIMES) { delay(INSIST_MS); spoke = say(notice, alarm = true) }
            if (spoke && listenLater) converse(updated = false, why = "notice") else delay(READ_MS)
        }
    }

    /** Says on his own something already decided, such as a routine step. Interrupts a conversation only if [interrupt]. */
    fun announce(r: Answer, interrupt: Boolean = false, why: String = "routine") {
        if (interrupt || !talking) begin { if (say(r)) converse(updated = false, attentive = r.attentive, why = why) }
    }

    /** A line he starts, like the hello to someone arriving. Does not interrupt a conversation or open the microphone. */
    fun comment(sentence: String, tone: Tone) {
        if (!talking) begin { say(Answer(sentence, tone, resume = false)) }
    }

    /**
     * A written sentence, as if he had heard it: takes the same path and changes the same list. This is the cable test.
     * Does not open the microphone afterwards. [onAnswer] receives the line before it goes out.
     */
    fun hearWritten(sentence: String, onAnswer: (String) -> Unit) = begin {
        _caption.update { it.copy(phase = Phase.THINKING, ear = sentence, spoken = "") }
        face.requestMood(Mood.THINKING)
        var r = conversation.answer(listOf(sentence), test = true)
        if (r.lookup != null) r = lookup(r, silent = false)
        onAnswer(r.speech)
        say(r)
    }

    /** Saw someone and has nothing to say. Does not count as interaction or close the microphone that waits for "Hey Milo". */
    fun smile() {
        if (talking) return
        scope.launch {
            face.requestMood(Mood.HAPPY)
            delay(LOOK_MS)
            if (!talking) face.requestMood(restMood())
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        relax()
    }

    /** Without a microphone, he explains with the voice and the caption. */
    fun notifyNoMicrophone() = begin { say(Answer(NO_MICROPHONE, Tone.WORRIED, resume = false)); delay(READ_MS) }

    private fun begin(block: suspend () -> Unit) {
        job?.cancel()
        talking = true
        onOccupy()
        onInteract()
        job = scope.launch {
            try {
                block()
                relax()
            } catch (e: CancellationException) {
                // Whoever canceled has already decided the next face.
                face.voiceVolume = Float.NaN
                throw e
            }
        }
    }

    /**
     * [attentive]: he was the one who asked, perhaps to an empty kitchen. What makes no sense ends quietly.
     * Sound without words never becomes speech: the kitchen is noisy, and answering it would make Milo talk to himself.
     */
    private suspend fun converse(updated: Boolean, attentive: Boolean = false, why: String) {
        val b = Sway()
        try { listenAndAnswer(updated, attentive, why, b) } finally { onClose("$why: ${b.firstOne ?: "interrupted"}, ${b.understood} understood, ${b.noAnswer} unanswered") }
    }

    private class Sway { var firstOne: String? = null; var understood = 0; var noAnswer = 0 }

    private suspend fun listenAndAnswer(updated: Boolean, attentive: Boolean, why: String, b: Sway) {
        var reason = why
        var silent = attentive
        if (updated) conversation.begin()
        var failures = 0
        var noises = 0
        var silences = 0
        val byMistake = why == HEY_MILO
        val byTap = why.startsWith(TAP)
        fun answered() = b.understood + b.noAnswer > 0
        /** After a "Hey Milo", the first sentence still has to prove it is with him. */
        var firstOne = byMistake
        while (true) {
            onInteract()
            Log.i(TAG, "Opened listening: $reason")
            since = SystemClock.elapsedRealtime()
            // The listening face only with the microphone open: whoever speaks before that is not heard.
            _caption.update { it.copy(phase = Phase.OPENING, ear = "", soundless = false) }
            face.requestMood(Mood.ATTENTIVE)
            val listening = ear.listen(
                onOpen = { _caption.update { it.copy(phase = Phase.LISTENING) }; face.requestMood(Mood.LISTENING) },
                onPartial = { p -> _caption.update { it.copy(ear = p, spoken = "", items = emptyList()) } },
                onSpeechEnd = { since = SystemClock.elapsedRealtime(); _caption.update { it.copy(phase = Phase.THINKING) }; face.requestMood(Mood.THINKING) },
            )
            // The speech service may still be releasing the microphone from last time.
            if (listening is Listening.Failure && failures++ == 0) { reason = "failure, tries again"; delay(ECO_MS); continue }
            if (listening is Listening.Text) failures = 0 else if (b.firstOne == null) b.firstOne = when (listening) { Listening.Silence -> "silence"; Listening.Noise -> "sound without words"; else -> "failure" }
            if (listening == Listening.Noise) {
                noises++
                // With someone in front of him, a "Hey Milo" gets another chance, quietly: it may just have been a low voice.
                if (silent && !(firstOne && noises == 1 && someoneInView())) return
                if (noises > 1) { if (byTap && !answered()) say(Answer(NOT_HEARD, resume = false)); return }
                // After an answer, it is almost always the household talking: listens once more, without looking confused.
                if (!byTap || answered()) { reason = "sound without words, listens quietly"; continue }
                // It may have been someone speaking softly: shows he did not catch it, without voice, and listens only once more.
                _caption.update { it.copy(phase = Phase.THINKING, spoken = NOT_CAUGHT, items = emptyList()) }
                face.requestMood(Mood.IN_DOUBT)
                reason = "sound without words, last time"
                delay(DOUBT_MS)
                continue
            }
            // The recognizer gives up after about 5 seconds, too short for a child who is still thinking. At the start of the conversation, listens once more.
            if (listening == Listening.Silence && updated && !answered() && noises == 0 && silences++ == 0 && (!byMistake || someoneInView())) { reason = "silence, listens once more"; b.firstOne = null; continue }
            // Woke by mistake in the middle of a conversation, and what came was a "bye" or a "thanks" to someone else.
            if (firstOne && listening is Listening.Text && conversation.onlyCloses(listening.versions)) { b.firstOne = "goodbye"; return }
            var r = when (listening) {
                is Listening.Text -> conversation.answer(listening.versions, maybe = firstOne)
                // Whoever tapped expects something: he says he did not hear, just once, and stops.
                Listening.Noise, Listening.Silence -> { if (byTap && updated && !answered()) say(Answer(NOT_HEARD, resume = false)); return }
                Listening.NoInternet -> Answer("I can't hear you without the internet. Please check the Wi-Fi.", Tone.WORRIED, resume = false)
                Listening.NoMicrophone -> Answer(NO_MICROPHONE, Tone.WORRIED, resume = false)
                is Listening.Failure -> Answer("Something is wrong with my ears. Please tap me again.", Tone.WORRIED, resume = false)
            }
            if (r.lookup != null) {
                r.ear?.let { o -> _caption.update { it.copy(ear = o) } }
                // Called perhaps by mistake, he thinks quietly: the words may come from the TV or from people talking in the room.
                r = lookup(r, silent = firstOne || silent && r.tone == Tone.CONFUSED)
            }
            if (listening is Listening.Text) {
                if (!r.learned) b.noAnswer++ else if (r.tone != Tone.CONFUSED) b.understood++
                if (b.firstOne == null) b.firstOne = if (r.tone == Tone.CONFUSED) "words without meaning" else if (!r.learned) "could not answer" else "request understood"
            }
            if (silent && (listening !is Listening.Text || r.tone == Tone.CONFUSED)) return
            silent = r.attentive
            if (listening is Listening.Text) firstOne = false
            r.ear?.let { o -> _caption.update { it.copy(ear = o) } }
            if (listening is Listening.Text) {
                // A short pause: answering at the same instant feels automatic.
                _caption.update { it.copy(phase = Phase.THINKING) }
                face.requestMood(Mood.THINKING)
                delay(THINK_MS)
            }
            if (!say(r)) { delay(READ_MS); return }
            reason = "conversation goes on"
        }
    }

    /** Asks the home computer. If the answer takes long, he says a word and keeps a thinking face. */
    private suspend fun lookup(requested: Answer, silent: Boolean): Answer = coroutineScope {
        val start = SystemClock.elapsedRealtime()
        val search = async { assistant.ask(requested.lookup.orEmpty(), conversation.before, conversation.phoneTools) }
        fun think() { _caption.update { it.copy(phase = Phase.THINKING) }; face.requestMood(Mood.THINKING) }
        think()
        for ((waiting, sentence) in listOf(SHORT_WAIT_MS to requested.speech, DELAY_MS to "Hold on, I'm still working on it.")) {
            if (withTimeoutOrNull(waiting) { search.join() } != null) break
            if (!silent) { say(Answer(sentence)); think() }
        }
        val a = search.await()
        onSearch("${if (a == null) "no contact" else if (a.knows) "answered" else "did not know"} em %.1f s".format(java.util.Locale.ROOT, (SystemClock.elapsedRealtime() - start) / 1000f))
        conversation.tell(requested, a).also { r -> if (a != null && !r.personal && a.turn.isNotEmpty() && r.speech != a.speech) scope.launch { assistant.said(a.turn, r.speech) } }
    }

    /** Shows and speaks. Returns whether the conversation continues. */
    private suspend fun say(r: Answer, alarm: Boolean = false): Boolean {
        _caption.update { it.copy(spoken = r.speech, items = r.items, soundless = speech.soundless(alarm)) }
        // Confused and worried appear before the speech, to give time to read the face.
        when (r.tone) {
            Tone.CONFUSED -> { face.requestMood(Mood.IN_DOUBT); delay(EXPRESSION_MS) }
            Tone.WORRIED -> { face.requestMood(Mood.WORRIED); delay(EXPRESSION_MS) }
            else -> Unit
        }
        _caption.update { it.copy(phase = Phase.TALKING) }
        // Until the sound comes out, he keeps his previous face: the mouth only opens along with the voice.
        var ringing = false
        val spoke = speech.speak(r.speech, alarm) { v ->
            if (!ringing) { ringing = true; if (r.tone != Tone.CONFUSED) face.requestMood(Mood.TALKING) }
            face.voiceVolume = v
            // The warning disappears as soon as someone turns the volume up.
            _caption.update { it.copy(soundless = speech.soundless(alarm)) }
        }
        // Changes the face before letting go of the volume: speaking without a measurement, the mouth would invent syllables after the sound.
        if (ringing && r.tone != Tone.CONFUSED) face.requestMood(if (r.tone == Tone.HAPPY) Mood.HAPPY else Mood.ATTENTIVE)
        face.voiceVolume = Float.NaN
        // Without voice or sound, the caption stays long enough to read.
        if (!spoke || speech.soundless(alarm)) delay(READ_MS)
        if (r.tone == Tone.HAPPY) { face.requestMood(Mood.HAPPY); delay(SMILE_MS) } else delay(ECO_MS)
        return r.resume && spoke
    }

    private fun relax() {
        talking = false
        face.voiceVolume = Float.NaN
        face.requestMood(restMood())
        _caption.value = Caption()
    }

    private companion object {
        const val TAG = "MiloVoice"
        const val TAP = "tap"
        const val NOT_HEARD = "Sorry, I couldn't make out any words. Please tap me and try again, a little closer."
        const val HEY_MILO = "Hey Milo"
        const val NO_MICROPHONE = "I need the microphone to hear you. Tap me and choose Allow."
        const val NOT_CAUGHT = "I didn't catch that."
        const val SHORT_WAIT_MS = 2_500L
        const val DELAY_MS = 12_000L
        const val REPEATED_TAP_MS = 3_000L
        const val STUCK_LISTENING_MS = 12_000L
        const val DOUBT_MS = 1_200L
        const val THINK_MS = 350L
        const val EXPRESSION_MS = 450L
        const val SMILE_MS = 900L
        const val LOOK_MS = 1_800L
        /** The microphone must not catch the end of his own speech. */
        const val ECO_MS = 300L
        const val READ_MS = 2_500L
        const val INSIST_MS = 3_000L
        const val INSIST_TIMES = 3
    }
}

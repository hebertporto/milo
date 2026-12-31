package io.github.hebertporto.milo.voice

import android.os.Looper
import io.github.hebertporto.milo.conversation.Reply
import io.github.hebertporto.milo.conversation.Conversation
import io.github.hebertporto.milo.conversation.Store
import io.github.hebertporto.milo.conversation.TaskList
import io.github.hebertporto.milo.eyes.Mood
import io.github.hebertporto.milo.eyes.Face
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
    private class FakeEar : Ear {
        var turn = CompletableDeferred<Listening>()
        var open = 0
        var opens = true
        override suspend fun listen(onOpen: () -> Unit, onPartial: (String) -> Unit, onSpeechEnd: () -> Unit): Listening {
            open++
            if (opens) onOpen()
            try { return turn.await() } finally { open--; turn = CompletableDeferred() }
        }
    }
    private class FakeSpeech : Speech {
        val spokenLines = mutableListOf<String>()
        var hasVoice = true
        /** Time between the request and the sound. */
        var delay = 0L
        var mute = false
        val alarms = mutableListOf<Boolean>()
        override fun soundless(alarm: Boolean) = mute && !alarm
        override suspend fun speak(text: String, alarm: Boolean, onRing: (Float) -> Unit): Boolean { spokenLines += text; alarms += alarm; if (hasVoice) { delay(delay); onRing(0.5f); delay(1_000); onRing(0.5f) }; return hasVoice }
        override fun close() = Unit
    }

    private val face = Face()
    private val ear = FakeEar()
    private val speech = FakeSpeech()
    private var now = LocalDateTime.of(2026, 12, 28, 10, 0)
    private val storage = object : Store { override fun read() = emptyList<String>(); override fun persist(lines: List<String>) = Unit }
    private val milo = Milo(MainScope(), face, Conversation(TaskList(storage), { now }, hasAssistant = { hasAssistant }), ear, speech, { Mood.ASLEEP }, {}, onClose = { logbook += it }, assistant = { p, before, phoneTools -> questions += p to before.size; doubts += phoneTools.maybeMistake; found.await() }, someoneInView = { seenPeople > 0 })
    private var seenPeople = 0
    private val doubts = mutableListOf<Boolean>()
    private var hasAssistant = false
    private val questions = mutableListOf<Pair<String, Int>>()
    private var found = CompletableDeferred<Reply?>()
    private val logbook = mutableListOf<String>()

    private fun pass(ms: Long = 0) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); face.advance(1 / 60f) }
    private fun listen(e: Listening) { ear.turn.complete(e); pass(1) }

    @Test fun `tap, listen, think, speak and listen again`() {
        milo.tap(); pass()
        assertEquals(Phase.LISTENING to Mood.LISTENING, milo.caption.value.phase to face.mood)
        listen(Listening.Text(listOf("what time is it")))
        assertEquals(Phase.THINKING to Mood.THINKING, milo.caption.value.phase to face.mood)
        pass(400)
        assertEquals(Phase.TALKING to Mood.TALKING, milo.caption.value.phase to face.mood)
        assertEquals("It's 10:00 AM.", milo.caption.value.spoken)
        assertEquals(0, ear.open)
        pass(1_500)
        assertEquals(Phase.LISTENING, milo.caption.value.phase)
        listen(Listening.Silence)
        assertEquals(Phase.IDLE to Mood.ASLEEP, milo.caption.value.phase to face.mood)
        assertFalse(milo.talking)
        assertTrue(face.voiceVolume.isNaN())
    }

    @Test fun `another language makes a confused face while speaking`() {
        milo.tap(); pass()
        listen(Listening.Text(listOf("key or are some")))
        pass(1_000)
        assertEquals(Phase.TALKING to Mood.IN_DOUBT, milo.caption.value.phase to face.mood)
        assertTrue("understand" in speech.spokenLines.single())
    }

    @Test fun `a tap during speech interrupts, and while listening it does no harm`() {
        milo.tap(); pass(); listen(Listening.Text(listOf("hello"))); pass(500)
        assertEquals(Phase.TALKING, milo.caption.value.phase)
        milo.tap(); pass(400)
        assertEquals(Phase.LISTENING to 1, milo.caption.value.phase to ear.open)
        repeat(3) { milo.tap(); pass(200) }
        assertEquals("tapping again right after does not give up", Phase.LISTENING to 1, milo.caption.value.phase to ear.open)
        pass(5_000); milo.tap(); pass()
        assertEquals("nor a few seconds later", Phase.LISTENING to 1, milo.caption.value.phase to ear.open)
        pass(8_000); milo.tap(); pass()
        assertEquals(Phase.IDLE to 0, milo.caption.value.phase to ear.open)
        assertFalse(milo.talking)
    }

    @Test fun `the mouth only moves while there is sound`() {
        speech.delay = 700
        milo.tap(); pass(); listen(Listening.Text(listOf("what time is it"))); pass(400)
        assertEquals("the sound is not out yet", Mood.THINKING, face.mood); assertTrue(face.voiceVolume.isNaN())
        pass(720); assertEquals(Mood.TALKING, face.mood); assertFalse(face.voiceVolume.isNaN())
        pass(1_010); assertEquals("the sound is over", Mood.ATTENTIVE, face.mood)
    }

    @Test fun `a sentence typed over the cable does the same as a spoken one, without opening the microphone`() {
        var answer = ""
        milo.hearWritten("set a timer for 1 minute") { answer = it }; pass(10)
        assertEquals("Okay, 1 minute, starting now!", answer); pass(5_000)
        assertEquals(0, ear.open); assertFalse(milo.talking)
        now = now.plusMinutes(1); milo.checkNotices(); pass(10); assertTrue("Beep" in speech.spokenLines.last())
    }

    @Test fun `a timer rings by itself and does not open the microphone`() {
        speech.mute = true
        milo.tap(); pass(); listen(Listening.Text(listOf("set a timer for 1 minute"))); pass(8_000)
        assertFalse(milo.talking)
        now = now.plusMinutes(1)
        milo.checkNotices(); pass(10)
        assertEquals("Beep beep! Your 1 minute timer is done.", speech.spokenLines.last())
        assertEquals(listOf(false, true), speech.alarms)
        assertFalse(milo.caption.value.soundless)
        assertEquals(1, speech.spokenLines.count { "Beep" in it })
        pass(25_000)
        assertEquals("insists four times and stops", 4, speech.spokenLines.count { "Beep" in it })
        assertEquals(Phase.IDLE to 0, milo.caption.value.phase to ear.open)
    }

    @Test fun `without a voice or internet he shows the caption and stops`() {
        speech.hasVoice = false
        milo.tap(); pass(); listen(Listening.NoInternet); pass(1_000)
        assertTrue("internet" in milo.caption.value.spoken)
        pass(10_000)
        assertEquals(Phase.IDLE, milo.caption.value.phase)
    }

    @Test fun `with the volume at zero he warns, and the warning goes when sound returns`() {
        speech.mute = true
        milo.tap(); pass(); listen(Listening.Text(listOf("what time is it"))); pass(400)
        assertEquals(Phase.TALKING to true, milo.caption.value.phase to milo.caption.value.soundless)
        speech.mute = false
        pass(1_000)
        assertFalse(milo.caption.value.soundless)
        pass(500)
        assertEquals(Phase.LISTENING, milo.caption.value.phase)
    }

    @Test fun `a passing failure is retried once`() {
        milo.tap(); pass(); listen(Listening.Failure("8")); pass(400)
        assertEquals(1, ear.open)
        listen(Listening.Failure("8")); pass(1_000)
        assertTrue("ears" in speech.spokenLines.single())
    }

    @Test fun `the outline follows the volume`() {
        val c = Outline(1_000, 1)
        assertTrue(c.at(0).isNaN())
        val sound = ByteArray(66 * 2)
        for (i in 33 until 66) { sound[i * 2] = 0; sound[i * 2 + 1] = 0x40 }
        c.join(sound.copyOfRange(0, 51)); c.join(sound.copyOfRange(51, sound.size))
        assertEquals(0f, c.at(10), 0.01f); assertEquals(1f, c.at(40), 0.01f); assertEquals(0f, c.at(500), 0.01f)
    }

    @Test fun `his own unanswered question ends quietly`() {
        val question = io.github.hebertporto.milo.conversation.Answer("Is it done?", attentive = true)
        for (e in listOf(Listening.Noise, Listening.Silence, Listening.Text(listOf("key or are some")))) {
            milo.announce(question); pass(2_000)
            assertEquals(Phase.LISTENING, milo.caption.value.phase)
            listen(e); pass(1_000)
            assertEquals("$e", Phase.IDLE, milo.caption.value.phase)
        }
        assertEquals(List(3) { "Is it done?" }, speech.spokenLines)
    }

    @Test fun `called by mistake, ends quietly, and called for real, answers`() {
        milo.serve(); pass()
        assertEquals(Phase.LISTENING, milo.caption.value.phase)
        listen(Listening.Noise)
        assertFalse(milo.talking); assertEquals(emptyList<String>(), speech.spokenLines)
        milo.serve(); pass()
        listen(Listening.Text(listOf("what time is it"))); pass(400)
        assertEquals(1, speech.spokenLines.size)
    }

    @Test fun `noise after a tap gets another listen, and then he says once that he did not hear`() {
        milo.tap(); pass(); listen(Listening.Noise)
        assertEquals(Mood.IN_DOUBT to "I didn't catch that.", face.mood to milo.caption.value.spoken)
        pass(1_300)
        assertEquals(Phase.LISTENING to 1, milo.caption.value.phase to ear.open)
        listen(Listening.Noise); pass(20_000)
        assertEquals(Phase.IDLE to 0, milo.caption.value.phase to ear.open)
        assertTrue("closer" in speech.spokenLines.single())
    }

    @Test fun `noise after the answer makes no puzzled face, and the second listen still counts`() {
        milo.tap(); pass(); listen(Listening.Text(listOf("what time is it"))); pass(2_000)
        listen(Listening.Noise); pass(50)
        assertEquals(Triple(Phase.LISTENING, Mood.LISTENING, "It's 10:00 AM."), Triple(milo.caption.value.phase, face.mood, milo.caption.value.spoken))
        listen(Listening.Text(listOf("what time is it"))); pass(2_000); assertEquals(2, speech.spokenLines.size)
    }

    @Test fun `called with someone in front, one noise does not end it`() {
        seenPeople = 1; milo.serve(); pass(); listen(Listening.Noise); pass(50); assertEquals(Phase.LISTENING, milo.caption.value.phase)
        listen(Listening.Noise); pass(50); assertFalse(milo.talking); assertEquals(emptyList<String>(), speech.spokenLines)
    }

    @Test fun `noise after an answer does not become speech either, whether called by tap or by Hey Milo`() {
        for (call in listOf(milo::tap, milo::serve)) {
            speech.spokenLines.clear()
            call(); pass(); listen(Listening.Text(listOf("what time is it"))); pass(2_000)
            listen(Listening.Noise); pass(1_300); listen(Listening.Noise); pass(20_000)
            assertFalse(milo.talking); assertEquals(1, speech.spokenLines.size)
        }
    }

    @Test fun `words without meaning, like a television's, stop at the second`() {
        milo.tap(); pass()
        repeat(2) { assertEquals(Phase.LISTENING, milo.caption.value.phase); listen(Listening.Text(listOf("key or are some"))); pass(3_000) }
        pass(20_000)
        assertFalse(milo.talking); assertEquals(2, speech.spokenLines.size)
    }

    @Test fun `the log tells a real call from a mistake, without what was said`() {
        milo.serve(); pass(); listen(Listening.Silence)
        milo.serve(); pass(); listen(Listening.Noise)
        milo.serve(); pass(); listen(Listening.Text(listOf("key or are some")))
        milo.serve(); pass(); listen(Listening.Text(listOf("what time is it"))); pass(2_000); listen(Listening.Silence)
        milo.serve(); pass(); milo.stop(); pass()
        assertEquals(
            listOf("silence, 0", "sound without words, 0", "words without meaning, 0", "request understood, 1", "interrupted, 0").map { "Hey Milo: $it understood, 0 unanswered" }, logbook,
        )
    }

    @Test fun `an open question says he went to look, thinks and tells`() {
        hasAssistant = true
        milo.tap(); pass(); listen(Listening.Text(listOf("do fish sleep"))); pass(5_000)
        assertEquals("just one word, because it took long", 1, speech.spokenLines.size)
        assertEquals(Phase.THINKING to Mood.THINKING, milo.caption.value.phase to face.mood)
        found.complete(Reply("Most fish sleep.", true)); pass(10)
        assertEquals("do fish sleep", milo.caption.value.ear)
        pass(3_000)
        assertEquals("Most fish sleep.", speech.spokenLines.last())
        assertEquals(Phase.LISTENING, milo.caption.value.phase)
        listen(Listening.Text(listOf("why do they sleep"))); pass(5_000)
        assertEquals(listOf("do fish sleep" to 0, "why do they sleep" to 1), questions)
    }

    @Test fun `a tap while searching gives up, and a computer that is off becomes a notice`() {
        hasAssistant = true
        milo.tap(); pass(); listen(Listening.Text(listOf("do fish sleep"))); pass(5_000)
        milo.tap(); pass()
        assertEquals(Phase.IDLE, milo.caption.value.phase)
        found = CompletableDeferred(null as Reply?)
        milo.tap(); pass(); listen(Listening.Text(listOf("do fish sleep"))); pass(5_000)
        assertTrue("home computer" in speech.spokenLines.last())
    }

    @Test fun `after a call that may be a mistake he thinks quietly, and only speaks if it made sense`() {
        hasAssistant = true
        milo.serve(); pass(); listen(Listening.Text(listOf("key or are some"))); pass(5_000)
        assertEquals(1 to 0, questions.size to speech.spokenLines.size)
        found.complete(Reply("Sorry.", false, Reply.NOT_UNDERSTOOD)); pass(3_000)
        assertFalse(milo.talking); assertEquals(0, speech.spokenLines.size)
        found = CompletableDeferred(Reply("I added eggs to the shopping list.", true))
        milo.serve(); pass(); listen(Listening.Text(listOf("there's no more eggs"))); pass(3_000)
        assertEquals(listOf("I added eggs to the shopping list."), speech.spokenLines)
        found = CompletableDeferred(Reply("I'm not sure.", false))
        milo.stop(); pass(); milo.serve(); pass(); listen(Listening.Text(listOf("do fish sleep"))); pass(3_000); listen(Listening.Silence)
        assertEquals("Hey Milo: could not answer, 0 understood, 1 unanswered", logbook.last())
    }

    @Test fun `when it takes long, he says so once and then tells`() {
        hasAssistant = true
        milo.tap(); pass(); listen(Listening.Text(listOf("tell me a dinosaur story")))
        repeat(40) { pass(1_000) }
        assertEquals(2, speech.spokenLines.size); assertTrue("still" in speech.spokenLines.last())
        assertEquals(Phase.THINKING to Mood.THINKING, milo.caption.value.phase to face.mood)
        found.complete(Reply("Once upon a time.", true)); pass(3_000)
        assertEquals("Once upon a time.", speech.spokenLines.last())
    }

    @Test fun `the listening face only shows with the microphone open`() {
        ear.opens = false
        milo.tap(); pass()
        assertEquals(Phase.OPENING to Mood.ATTENTIVE, milo.caption.value.phase to face.mood)
        repeat(3) { milo.tap(); pass(200) }
        assertEquals("tapping again does not give up", 1, ear.open)
    }

    @Test fun `silence at the start gets one more listen, by tap or with someone in front`() {
        milo.tap(); pass(); listen(Listening.Silence); assertEquals(1, ear.open)
        listen(Listening.Text(listOf("what time is it"))); pass(2_000); listen(Listening.Silence)
        assertFalse(milo.talking); assertEquals("tap: request understood, 1 understood, 0 unanswered", logbook.last())
        milo.tap(); pass(); listen(Listening.Silence); listen(Listening.Silence); pass(3_000); assertFalse(milo.talking); assertTrue("closer" in speech.spokenLines.last())
        seenPeople = 1; milo.serve(); pass(); listen(Listening.Silence); assertEquals(1, ear.open); listen(Listening.Silence); assertFalse(milo.talking)
        seenPeople = 0; milo.serve(); pass(); listen(Listening.Silence); assertFalse(milo.talking)
        assertEquals(2, speech.spokenLines.size)
    }

    @Test fun `woken in the middle of other people's talk, goes back quietly`() {
        hasAssistant = true
        for (s in listOf("thank you", "bye", "okay thanks")) { milo.serve(); pass(); listen(Listening.Text(listOf(s))); pass(3_000); assertFalse(milo.talking) }
        assertEquals(0 to 0, questions.size to speech.spokenLines.size); assertTrue("goodbye" in logbook.last())
        // It looks like a question, but the model understood it was not with him. Slow or not, nothing comes out.
        milo.serve(); pass(); listen(Listening.Text(listOf("do fish sleep"))); pass(15_000)
        assertEquals(1 to 0, questions.size to speech.spokenLines.size); assertEquals(listOf(true), doubts)
        found.complete(Reply("Sorry.", false, Reply.NOT_UNDERSTOOD)); pass(3_000)
        assertFalse(milo.talking); assertEquals(0, speech.spokenLines.size)
        // Proved it is with him: from then on the conversation is normal.
        found = CompletableDeferred(Reply("They do.", true)); milo.serve(); pass(); listen(Listening.Text(listOf("do fish sleep"))); pass(3_000)
        listen(Listening.Text(listOf("thank you"))); pass(500); assertEquals(2, speech.spokenLines.size); assertEquals(listOf(true, true), doubts)
        milo.stop(); pass(); milo.tap(); pass(); listen(Listening.Text(listOf("do fish sleep"))); pass(10); assertEquals(false, doubts.last())
    }
}

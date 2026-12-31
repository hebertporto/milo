package io.github.hebertporto.milo

import android.os.Looper
import io.github.hebertporto.milo.conversation.Conversation
import io.github.hebertporto.milo.conversation.Store
import io.github.hebertporto.milo.conversation.TaskList
import io.github.hebertporto.milo.conversation.Network
import io.github.hebertporto.milo.conversation.SystemState
import io.github.hebertporto.milo.eyes.Mood
import io.github.hebertporto.milo.eyes.Face
import io.github.hebertporto.milo.voice.Listening
import io.github.hebertporto.milo.voice.Speech
import io.github.hebertporto.milo.voice.Milo
import io.github.hebertporto.milo.voice.Ear
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/**
 * The rehearsal before installing: the app's head, network and pairing talk to the computer's program and the real model.
 * Only the microphone and the voice are fake. The program must already be running:
 * MILO_ADDRESS=127.0.0.1:8765 MILO_CODE=12345678 MILO_REHEARSAL=/tmp/rehearsal.txt ./gradlew :app:testReleaseUnitTest --tests '*Rehearsal*'
 * MILO_SENTENCES replaces the sentences, separated by "|". One starting with "+" continues the previous conversation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class RehearsalTest {
    @Test fun `whole conversation with the home computer`() {
        val address = System.getenv("MILO_ADDRESS"); val code = System.getenv("MILO_CODE"); val output = System.getenv("MILO_REHEARSAL")
        assumeNotNull(address, code, output)
        val sentences = (System.getenv("MILO_SENTENCES") ?: "what's the weather today|tell me a dinosaur story").split('|')
        var pairing: PairedComputer? = null
        val home = HomeClient({ pairing }, { pairing = it }, { null })
        assertEquals(Pairing.SURE, runBlocking { home.pair(code, address) })

        val report = File(output).apply { writeText("") }
        var start = 0L
        fun record(who: String, text: String) = report.appendText("%5.1fs  %-6s %s\n".format((System.nanoTime() - start) / 1e9, who, text))
        val spokenLines = mutableListOf<String>()
        var turn = CompletableDeferred<Listening>()
        var listening = false
        val ear = object : Ear {
            override suspend fun listen(onOpen: () -> Unit, onPartial: (String) -> Unit, onSpeechEnd: () -> Unit): Listening { listening = true; onOpen(); try { return turn.await() } finally { listening = false; turn = CompletableDeferred() } }
        }
        val speech = object : Speech {
            override fun soundless(alarm: Boolean) = false
            override suspend fun speak(text: String, alarm: Boolean, onRing: (Float) -> Unit): Boolean { spokenLines += text; record("Milo:", text); delay(500); return true }
            override fun close() = Unit
        }
        val state = SystemState(64, true, false, 31f, Network.WIFI, true, -55, 38, 64, 100, "0.16", "Samsung Galaxy S9 Plus", "10")
        val storage = object : Store { override fun read() = emptyList<String>(); override fun persist(lines: List<String>) = Unit }
        val conversation = Conversation(TaskList(storage), hasAssistant = { pairing != null }, system = { state })
        val milo = Milo(MainScope(), Face(), conversation, ear, speech, { Mood.ATTENTIVE }, {}, assistant = home, onSearch = { record("", "[log] question to the computer: $it") })
        fun until(seconds: Int, ready: () -> Boolean) {
            val end = System.nanoTime() + seconds * 1_000_000_000L
            while (!ready() && System.nanoTime() < end) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
            assertTrue("took over $seconds s", ready())
        }
        for ((i, sentence) in sentences.withIndex()) {
            val f = sentence.removePrefix("+")
            if (f == sentence) milo.serve()
            until(5) { listening }
            spokenLines.clear(); start = System.nanoTime(); record("Voice:", f)
            turn.complete(Listening.Text(f.split("/"))); until(2) { !listening }
            until(120) { listening || !milo.talking }
            assertTrue(f, spokenLines.isNotEmpty())
            if (sentences.getOrNull(i + 1)?.startsWith("+") != true) { milo.stop(); until(5) { !listening } }
            record("", "[list on the phone] ${conversation.summary()}")
            report.appendText("\n")
        }
    }
}

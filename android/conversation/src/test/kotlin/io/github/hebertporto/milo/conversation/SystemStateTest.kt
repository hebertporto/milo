package io.github.hebertporto.milo.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class SystemStateTest {
    private val now = LocalDateTime.of(2026, 12, 28, 10, 0)
    private var s = SystemState(87, true, false, 31.4f, Network.WIFI, true, -55, 38, 64, 100, "0.10.3", "Samsung Galaxy S9 Plus", "10")
    private val storage = object : Store { override fun read() = emptyList<String>(); override fun persist(lines: List<String>) = Unit }
    private val milo = Conversation(TaskList(storage), { now }, system = { s })
    private fun topic(t: String) = (English.understand(t, now) as? Request.AboutItself)?.topic
    private fun say(t: String) = milo.answer(listOf(t)).speech

    @Test fun `understands questions about the phone itself`() {
        for ((a, sentences) in mapOf(
            Topic.BATTERY to listOf("how is your battery", "how's your battery", "what's your battery level", "how much battery do you have", "what is the battery percentage", "what's the battery of the phone", "are you charging", "are you plugged in", "is your battery low", "hey Milo how much charge do you have", "do you have enough battery", "tell me your battery", "battery", "how long will your battery last", "can you tell me the battery level"),
            Topic.NETWORK to listOf("are you online", "are you connected", "are you connected to the internet", "is the internet working", "do you have internet", "is the Wi-Fi working", "how is the internet", "are you on Wi-Fi", "how's your network"),
            Topic.NETWORK_NAME to listOf("what network are you connected to", "what network are you on", "which Wi-Fi are you using", "what WiFi are you connected to", "what's the name of the network", "what's your wifi"),
            Topic.TEMPERATURE to listOf("what's your temperature", "are you hot", "how hot are you", "are you overheating"),
            Topic.SPACE to listOf("how much storage do you have", "how much space do you have left", "how much memory do you have"),
            Topic.VOLUME to listOf("what's your volume", "how loud are you"),
            Topic.VERSION to listOf("what version are you", "what is your version", "which version are you running"),
            Topic.PHONE to listOf("what phone are you", "what kind of phone is this", "what are you running on", "what device are you using"),
            Topic.COMPUTER to listOf("are you connected to the home computer", "are you connected to the Mac mini"),
            Topic.EVERYTHING to listOf("how is your system", "system status", "tell me about your system", "tell me about this phone"),
        )) for (f in sentences) assertEquals(f, a, topic(f))
    }

    @Test fun `questions about the world or the list stay where they were`() {
        for (f in listOf("how do batteries work", "what is a battery", "who invented the battery", "what is Wi-Fi", "how does the internet work", "what's the wifi password", "how hot is the sun", "what's the temperature outside", "is it cold outside", "how much does a whale weigh"))
            assertEquals(f, Request.Question, English.understand(f, now))
        assertEquals(Request.Buy(listOf("batteries")), English.understand("we need batteries", now))
        for (f in listOf("remind me to charge the battery at 6", "remind me to call the internet company", "how are you", "who are you", "what are you", "I changed the battery")) assertNull(f, topic(f))
        assertEquals(Request.WhoIs, English.understand("what are you", now))
    }

    @Test fun `tells only what it read`() {
        assertEquals("My battery is at 87 percent, and I'm plugged in.", say("how is your battery"))
        assertEquals("I'm on Wi-Fi with a strong signal, and the internet is working. Android doesn't show me the network's name.", say("what network are you on"))
        assertEquals("My battery is at 87 percent, and I'm plugged in. I'm on Wi-Fi with a strong signal, and the internet is working. My battery is 31 degrees. I feel just fine.", say("how is your system"))
        assertEquals("I'm Milo version 0 point 10 point 3, on Android 10.", say("what version are you"))
        s = s.copy(charge = 15, on = false, temperature = 41f, internet = false, signal = null)
        assertEquals("My battery is at 15 percent, and I'm not plugged in. Can someone charge me, please?", say("how is your battery"))
        assertEquals("I'm on Wi-Fi, but the internet isn't working.", say("are you online"))
        assertEquals(Tone.WORRIED, milo.answer(listOf("are you hot")).tone)
        s = s.copy(charge = null, network = Network.NONE, temperature = null)
        assertEquals("I can't check that right now.", say("how is your battery"))
        assertEquals("I'm not connected to any network right now.", say("are you online"))
        s = s.copy(charge = 60, on = true, losingCharge = true, network = null)
        assertEquals("I can't check that right now.", say("are you online"))
        assertEquals(true, "losing charge" in say("are you charging"))
        assertFalse(milo.answer(listOf("are you online")).learned)
        s = s.copy(volume = null)
        assertEquals(
            "My battery is at 60 percent. I'm plugged in, but still losing charge. I may need a stronger charger. Unknown right now: temperature. Unknown right now: network. I have 38 gigabytes free, out of 64. " +
                "Unknown right now: volume. I'm Milo version 0 point 10 point 3, on Android 10. I live in a Samsung Galaxy S9 Plus, with Android 10.",
            milo.phoneTools.use("phone_status", emptyMap()).text,
        )
    }
}

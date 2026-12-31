package br.casa.robo.conversa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class SistemaTest {
    private val agora = LocalDateTime.of(2026, 12, 28, 10, 0)
    private var s = Sistema(87, true, false, 31.4f, Rede.WIFI, true, -55, 38, 64, 100, "0.10.3", "Samsung Galaxy S9 Plus", "10")
    private val guarda = object : Guarda { override fun ler() = emptyList<String>(); override fun gravar(linhas: List<String>) = Unit }
    private val milo = Conversa(ListaDeTarefas(guarda), { agora }, sistema = { s })
    private fun assunto(t: String) = (Ingles.entender(t, agora) as? Pedido.SobreSi)?.assunto
    private fun dizer(t: String) = milo.responder(listOf(t)).fala

    @Test fun `entende perguntas sobre o proprio celular`() {
        for ((a, frases) in mapOf(
            Assunto.BATERIA to listOf("how is your battery", "how's your battery", "what's your battery level", "how much battery do you have", "what is the battery percentage", "what's the battery of the phone", "are you charging", "are you plugged in", "is your battery low", "hey Milo how much charge do you have", "do you have enough battery", "tell me your battery", "battery", "how long will your battery last", "can you tell me the battery level"),
            Assunto.REDE to listOf("are you online", "are you connected", "are you connected to the internet", "is the internet working", "do you have internet", "is the Wi-Fi working", "how is the internet", "are you on Wi-Fi", "how's your network"),
            Assunto.NOME_DA_REDE to listOf("what network are you connected to", "what network are you on", "which Wi-Fi are you using", "what WiFi are you connected to", "what's the name of the network", "what's your wifi"),
            Assunto.TEMPERATURA to listOf("what's your temperature", "are you hot", "how hot are you", "are you overheating"),
            Assunto.ESPACO to listOf("how much storage do you have", "how much space do you have left", "how much memory do you have"),
            Assunto.VOLUME to listOf("what's your volume", "how loud are you"),
            Assunto.VERSAO to listOf("what version are you", "what is your version", "which version are you running"),
            Assunto.CELULAR to listOf("what phone are you", "what kind of phone is this", "what are you running on", "what device are you using"),
            Assunto.COMPUTADOR to listOf("are you connected to the home computer", "are you connected to the Mac mini"),
            Assunto.TUDO to listOf("how is your system", "system status", "tell me about your system", "tell me about this phone"),
        )) for (f in frases) assertEquals(f, a, assunto(f))
    }

    @Test fun `o que e do mundo ou da lista continua onde estava`() {
        for (f in listOf("how do batteries work", "what is a battery", "who invented the battery", "what is Wi-Fi", "how does the internet work", "what's the wifi password", "how hot is the sun", "what's the temperature outside", "is it cold outside", "how much does a whale weigh"))
            assertEquals(f, Pedido.Pergunta, Ingles.entender(f, agora))
        assertEquals(Pedido.Comprar(listOf("batteries")), Ingles.entender("we need batteries", agora))
        for (f in listOf("remind me to charge the battery at 6", "remind me to call the internet company", "how are you", "who are you", "what are you", "I changed the battery")) assertNull(f, assunto(f))
        assertEquals(Pedido.QuemE, Ingles.entender("what are you", agora))
    }

    @Test fun `conta so o que leu`() {
        assertEquals("My battery is at 87 percent, and I'm plugged in.", dizer("how is your battery"))
        assertEquals("I'm on Wi-Fi with a strong signal, and the internet is working. Android doesn't show me the network's name.", dizer("what network are you on"))
        assertEquals("My battery is at 87 percent, and I'm plugged in. I'm on Wi-Fi with a strong signal, and the internet is working. My battery is 31 degrees. I feel just fine.", dizer("how is your system"))
        assertEquals("I'm Milo version 0 point 10 point 3, on Android 10.", dizer("what version are you"))
        s = s.copy(carga = 15, ligado = false, temperatura = 41f, internet = false, sinal = null)
        assertEquals("My battery is at 15 percent, and I'm not plugged in. Can someone charge me, please?", dizer("how is your battery"))
        assertEquals("I'm on Wi-Fi, but the internet isn't working.", dizer("are you online"))
        assertEquals(Tom.PREOCUPADO, milo.responder(listOf("are you hot")).tom)
        s = s.copy(carga = null, rede = Rede.NENHUMA, temperatura = null)
        assertEquals("I can't check that right now.", dizer("how is your battery"))
        assertEquals("I'm not connected to any network right now.", dizer("are you online"))
        s = s.copy(carga = 60, ligado = true, perdendoCarga = true, rede = null)
        assertEquals("I can't check that right now.", dizer("are you online"))
        assertEquals(true, "losing charge" in dizer("are you charging"))
        assertFalse(milo.responder(listOf("are you online")).soube)
        s = s.copy(volume = null)
        assertEquals(
            "My battery is at 60 percent. I'm plugged in, but still losing charge. I may need a stronger charger. Unknown right now: temperature. Unknown right now: network. I have 38 gigabytes free, out of 64. " +
                "Unknown right now: volume. I'm Milo version 0 point 10 point 3, on Android 10. I live in a Samsung Galaxy S9 Plus, with Android 10.",
            milo.mao.usar("phone_status", emptyMap()).texto,
        )
    }
}

package br.casa.robo

import br.casa.robo.conversa.Depois
import br.casa.robo.conversa.DiaDaCasa
import br.casa.robo.conversa.GuardaEmArquivo
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class CorreioDoDiaTest {
    @get:Rule val pasta = TemporaryFolder()

    @Test fun `le o calendario do Mac Mini`() {
        val a = CorreioDoDia.lerAgenda(JSONObject("""{"today":"2027-01-12","people":[{"id":"a","name":"Ana","color":"#8fb0ff","role":"child"},{"id":"all","name":"Everyone","color":"#d9e3e6","role":"adult"}],
            "tasks":[{"id":"x","who":"a","title":"Medicine","say":"it's time.","time":"07:00","until":"07:20","days":[0,1],"date":"","late":"ask","tell":true,"skip":true,"wake":false,"changed":"2026-12-29T13:35:17.123456789Z"},
            {"id":"y","who":"a","title":"Buy","say":"buy.","time":"","until":"","days":[],"date":"2027-01-14","late":"yes"},{"id":"ruim","who":"a","title":"?","say":"?","time":"99:99"}],
            "off":[{"id":"f","from":"2027-02-15","back":"2027-02-16","name":"x"}],"rules":{"calls":3,"gap":5,"nudges":1,"sleepFrom":"21:00","sleepUntil":"06:00"}}"""))!!
        assertEquals(listOf("x", "y"), a.tarefas.map { it.id })
        a.tarefas[0].run { assertEquals(setOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY), dias); assertEquals(Depois.SO_DIZ, depois); assertEquals(LocalTime.of(7, 20), ate); assertNotNull(mudadaEm); assertTrue(contar && pulaFolga) }
        assertNull(a.tarefas[1].hora); assertEquals(LocalDate.of(2027, 1, 14), a.tarefas[1].data)
        assertEquals(3, a.limites.chamadas); assertEquals(LocalTime.of(21, 0), a.limites.dorme); assertEquals(false, a.moradores[0].adulto)
        assertNull(CorreioDoDia.lerAgenda(JSONObject("{}")))
    }

    /** The app and the real Mac program, on the same computer: CASA_PROGRAMA=/tmp/casa CASA_CAMINHO=/folder/with/biblioteca.db */
    @Test fun `do site ao celular e de volta`() {
        val programa = System.getenv("CASA_PROGRAMA"); val biblioteca = System.getenv("CASA_BIBLIOTECA")
        assumeNotNull(programa, biblioteca)
        val mac = pasta.newFolder("mac"); File(biblioteca).copyTo(File(mac, "biblioteca.db"))
        fun rodar(vararg c: String) = ProcessBuilder(programa, "-pasta", mac.path, *c).redirectErrorStream(true).start()
        rodar("pessoas", "Ana:child", "Rui").waitFor()
        val servico = rodar("-endereco", "127.0.0.1:18765", "-site", "127.0.0.1:18080", "servir")
        try {
            Thread.sleep(1500)
            val codigo = rodar("parear").inputStream.bufferedReader().readText().let { Regex("\\d{4} ?\\d{4}").find(it)!!.value }
            var biscoito = ""
            fun post(caminho: String, corpo: String): JSONObject = (URL("http://127.0.0.1:18080/api/$caminho").openConnection(Proxy.NO_PROXY) as HttpURLConnection).run {
                requestMethod = "POST"; doOutput = true
                setRequestProperty("Content-Type", "application/json"); setRequestProperty("Cookie", biscoito)
                outputStream.use { it.write(corpo.toByteArray()) }
                getHeaderField("Set-Cookie")?.let { biscoito = it.substringBefore(';') }
                assertEquals(200, responseCode)
                JSONObject(inputStream.readBytes().decodeToString())
            }
            val ana = post("pin", """{"pin":"4821"}""").getJSONArray("people").getJSONObject(0).getString("id")
            var par: Par? = null
            val casa = CasaNaRede({ par }, { par = it }, { null })
            val dia = DiaDaCasa(GuardaEmArquivo(File(pasta.root, "dia.txt")))
            val correio = CorreioDoDia(casa, dia, File(pasta.root, "calendario.json"))
            runBlocking {
                assertEquals(Pareamento.CERTO, casa.parear(codigo, "127.0.0.1:18765"))
                val hoje = LocalDate.now()
                // The days are simulated: the calendar is created "before" the task's time, which is in the future.
                assertTrue(correio.trocar { hoje.atStartOfDay() })
                val id = post("task", """{"who":"$ana","title":"Brush your teeth","say":"it's time to brush your teeth.","time":"23:50","until":"23:58","days":[0,1,2,3,4,5,6],"late":"yes","wake":true}""").getJSONArray("tasks").getJSONObject(0).getString("id")
                assertTrue(correio.trocar { hoje.atTime(23, 40) })
                assertEquals("Hey Ana, are you there? It's time to brush your teeth.", dia.andar(hoje.atTime(23, 50))!!.fala)
                dia.tocar(id, hoje.atTime(23, 51))
                assertEquals(2, dia.paraEnviar().size)
                assertTrue(correio.trocar { hoje.atTime(23, 51) })
                assertEquals(0, dia.paraEnviar().size)
                fun vez() = post("rules", """{"calls":2,"gap":3,"nudges":2,"sleepFrom":"20:00","sleepUntil":"06:40"}""").getJSONArray("turns").getJSONObject(0)
                assertEquals("done", vez().getString("state")); assertEquals("screen", vez().getString("by")); assertEquals("23:50", vez().getJSONArray("calls").getString(0))
                // Saving on the site reaches the waiting phone, without waiting for the next round.
                assertTrue(correio.trocar { hoje.atTime(23, 51) })
                val espera = async { correio.esperar() }
                delay(500); assertTrue(espera.isActive)
                assertFalse(post("rules", """{"calls":1,"gap":3,"nudges":2,"sleepFrom":"20:00","sleepUntil":"06:40"}""").getBoolean("miloHas"))
                assertEquals(true, withTimeout(2_000) { espera.await() })
                assertTrue(correio.trocar { hoje.atTime(23, 51) })
                val botao = async { correio.esperar() }
                delay(500); assertTrue(post("push", "{}").getBoolean("miloHas"))
                assertEquals(true, withTimeout(2_000) { botao.await() })
                // Unchecked on the site, it opens again on the phone.
                post("mark", """{"task":"$id","date":"$hoje","done":false}""")
            }
            // The saved copy opens without a network.
            val sozinho = DiaDaCasa(GuardaEmArquivo(File(pasta.root, "dia.txt")))
            CorreioDoDia(casa, sozinho, File(pasta.root, "calendario.json"))
            assertEquals(1, sozinho.agenda!!.tarefas.size)
            assertEquals(null, sozinho.andar(LocalDate.now().atTime(23, 52)))
        } finally { servico.destroy() }
    }
}

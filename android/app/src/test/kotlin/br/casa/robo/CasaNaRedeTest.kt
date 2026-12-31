package br.casa.robo

import br.casa.robo.conversa.Feito
import br.casa.robo.conversa.Mao
import br.casa.robo.conversa.Troca
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.security.MessageDigest
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class CasaNaRedeTest {
    private fun ip(s: String) = InetAddress.getByName(s)
    private val usadas = mutableListOf<Pair<String, Map<String, Any?>>>()
    private val mao = object : Mao {
        override val ferramentas = """[{"name":"get_list"}]"""
        override fun usar(nome: String, args: Map<String, Any?>): Feito { usadas += nome to args; return Feito("Shopping list: milk.", pronto = false) }
    }

    @Test fun `so aceita endereco de casa, tambem quando e um nome`() = runBlocking {
        val nomes = mapOf("mac.local" to arrayOf(ip("192.168.0.10")), "fora.com" to arrayOf(ip("8.8.8.8")), "misto.com" to arrayOf(ip("192.168.0.10"), ip("8.8.8.8")))
        val c = CasaNaRede({ null }, {}, { null }, { nomes[it] ?: InetAddress.getAllByName(it) })
        for (e in listOf("192.168.0.10:8765", "10.0.0.2:1", "172.16.4.4:1", "127.0.0.1:1")) assertEquals(e, c.localizar(e))
        assertEquals("192.168.0.10:8765", c.localizar("mac.local:8765"))
        for (e in listOf("8.8.8.8:8765", "172.32.0.1:1", "fora.com:1", "misto.com:1", "192.168.0.10:0", "192.168.0.10:80@fora.com:1", "192.168.0.10/x:1")) assertNull(e, c.localizar(e))
        for (e in listOf("8.8.8.8", "fora.com", "misto.com:8765")) assertEquals(e, Pareamento.ENDERECO_DE_FORA, c.parear("12345678", e))
    }

    /** A fake computer with TLS. It keeps what arrived and answers in order; the last [resposta] repeats. */
    private class Falso(private vararg val respostas: String) : AutoCloseable {
        val pedidos = java.util.Collections.synchronizedList(mutableListOf<String>())
        val digital: String
        private val servidor: ServerSocket
        val porta get() = servidor.localPort
        init {
            val arquivo = File.createTempFile("chave", ".p12").also { it.delete() }
            ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "a", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=x", "-storetype", "PKCS12", "-storepass", "senha123", "-keystore", arquivo.path)
                .redirectErrorStream(true).start().run { inputStream.readAllBytes(); check(waitFor() == 0) }
            val ks = KeyStore.getInstance("PKCS12").apply { arquivo.inputStream().use { load(it, "senha123".toCharArray()) } }
            arquivo.delete()
            digital = MessageDigest.getInstance("SHA-256").digest(ks.getCertificate("a").encoded).joinToString("") { "%02x".format(it) }
            val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "senha123".toCharArray()) }
            val tls = SSLContext.getInstance("TLS").apply { init(km.keyManagers, null, null) }.socketFactory
            servidor = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
            thread(isDaemon = true) {
                while (!servidor.isClosed) runCatching<Unit> {
                    servidor.accept().let { (tls.createSocket(it, "127.0.0.1", it.port, true) as SSLSocket).apply { useClientMode = false } }.use { t ->
                        val e = DataInputStream(t.getInputStream())
                        val cabecalho = generateSequence { @Suppress("DEPRECATION") e.readLine() }.takeWhile(String::isNotEmpty).toList()
                        val n = cabecalho.firstOrNull { it.startsWith("Content-Length", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                        pedidos += cabecalho.joinToString("\n") + "\n\n" + String(ByteArray(n).also(e::readFully))
                        t.getOutputStream().write(respostas[minOf(pedidos.size, respostas.size) - 1].toByteArray()); t.getOutputStream().flush()
                    }
                }.onFailure { if (!servidor.isClosed) it.printStackTrace() }
            }
        }
        override fun close() = servidor.close()
    }
    private fun ok(corpo: String) = "HTTP/1.1 200 OK\r\nContent-Length: ${corpo.length}\r\nConnection: close\r\n\r\n$corpo"

    @Test fun `nao segue redirecionamento, nem ao parear`() = runBlocking {
        Falso(ok("""{"say":"no","known":true}""")).use { destino ->
            for (codigo in listOf(301, 302, 307, 308)) Falso("HTTP/1.1 $codigo X\r\nLocation: https://127.0.0.1:${destino.porta}/talk\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").use { f ->
                var par: Par? = Par("127.0.0.1:${f.porta}", f.digital, "chave")
                val c = CasaNaRede({ par }, { par = it }, { null })
                assertNull(c.perguntar("do fish sleep", emptyList(), mao)); assertFalse(c.alcanca())
                par = null
                assertEquals(Pareamento.NAO_ACHOU, c.parear("12345678", "127.0.0.1:${f.porta}")); assertNull(par)
                assertEquals(3, f.pedidos.size)
            }
            assertEquals(emptyList<String>(), destino.pedidos)
        }
    }

    @Test fun `o pedido leva so a pergunta e as trocas anteriores`() = runBlocking {
        Falso(ok("""{"say":"Most fish sleep.","known":true}""")).use { f ->
            val c = CasaNaRede({ Par("127.0.0.1:${f.porta}", f.digital, "chave") }, {}, { null })
            assertTrue(c.perguntar("why do they sleep", listOf(Troca("do fish sleep", "Yes.")), mao)!!.sabe)
            val (cabecalho, corpo) = f.pedidos.single().split("\n\n", limit = 2)
            assertEquals("""{"text":"why do they sleep","history":[{"question":"do fish sleep","say":"Yes."}],"tools":[{"name":"get_list"}],"stranger":false,"test":false,"unsure":false}""", corpo)
            val campos = cabecalho.lines().drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            assertEquals("Milo", campos["user-agent"]); assertEquals("Bearer chave", campos["authorization"])
            assertEquals(emptySet<String>(), campos.keys - setOf("user-agent", "authorization", "content-type", "content-length", "host", "connection", "accept", "accept-encoding"))
        }
    }

    @Test fun `o que ha no celular so vai quando o modelo pede a ferramenta`() = runBlocking {
        Falso(ok("""{"say":"","known":false,"id":"abc","call":[{"name":"get_list","arguments":{"list":"shopping","items":["a"]}}]}"""), ok("""{"say":"You need milk.","known":true}""")).use { f ->
            val c = CasaNaRede({ Par("127.0.0.1:${f.porta}", f.digital, "chave") }, {}, { null })
            assertEquals("You need milk.", c.perguntar("what do we need", emptyList(), mao)!!.fala)
            assertEquals(listOf("get_list" to mapOf("list" to "shopping", "items" to listOf("a"))), usadas)
            assertEquals("""{"text":"what do we need","history":[],"tools":[{"name":"get_list"}],"stranger":false,"test":false,"unsure":false}""", f.pedidos[0].substringAfter("\n\n"))
            assertEquals("""{"id":"abc","results":[{"text":"Shopping list: milk.","final":false,"known":true}]}""", f.pedidos[1].substringAfter("\n\n"))
        }
    }

    @Test fun `as outras versoes do que foi ouvido vao junto`() = runBlocking {
        Falso(ok("""{"say":"One task left.","known":true}""")).use { f ->
            val c = CasaNaRede({ Par("127.0.0.1:${f.porta}", f.digital, "chave") }, {}, { null })
            val comOutras = object : Mao by mao { override val outrasVersoes = listOf("what tasks are left") }
            c.perguntar("what tests are left", emptyList(), comOutras)
            assertEquals("""["what tasks are left"]""", org.json.JSONObject(f.pedidos.single().substringAfter("\n\n")).getJSONArray("also").toString())
        }
    }

    @Test fun `com o computador desligado, so a primeira frase espera a busca`() = runBlocking {
        var hora = 0L; var buscas = 0
        val c = CasaNaRede({ Par("127.0.0.1:1", "x", "chave") }, {}, { buscas++; null }, relogio = { hora })
        repeat(3) { assertNull(c.perguntar("do fish sleep", emptyList(), mao)) }
        assertEquals(1, buscas)
        hora += 60_001; assertNull(c.perguntar("do fish sleep", emptyList(), mao)); assertEquals(2, buscas)
    }

    @Test fun `a ligacao mostra o estado de verdade e volta sozinha`() = runBlocking {
        Falso(ok("""{"ready":true}"""), ok("""{"ready":false}"""), "HTTP/1.1 503 X\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}", ok("""{"ready":true}""")).use { f ->
            var par: Par? = Par("127.0.0.1:${f.porta}", f.digital, "chave")
            val c = CasaNaRede({ par }, { par = it }, { null }, relogio = { 0L })
            assertEquals(Ligacao.PROCURANDO, c.ligacao.value)
            assertEquals(Ligacao.LIGADO, c.conferir()); assertEquals(Ligacao.SEM_MODELO, c.conferir())
            assertNull(c.perguntar("do fish sleep", emptyList(), mao)); assertEquals(Ligacao.SEM_MODELO, c.ligacao.value)
            assertEquals(Ligacao.LIGADO, c.conferir())
            val certo = par
            par = certo!!.copy(endereco = "127.0.0.1:1")
            assertNull(c.perguntar("do fish sleep", emptyList(), mao)); assertEquals(Ligacao.DESLIGADO, c.ligacao.value); assertEquals(Ligacao.DESLIGADO, c.conferir())
            par = certo
            assertEquals(Ligacao.LIGADO, c.conferir()); assertEquals(Ligacao.LIGADO, c.ligacao.value)
            c.perguntar("do fish sleep", emptyList(), mao)
            assertTrue("depois que volta, a frase não espera a pausa", f.pedidos.last().startsWith("POST /talk"))
            assertTrue("a conferência não põe o modelo na memória", f.pedidos.none { "wake" in it })
            c.esquecer(); assertEquals(Ligacao.SEM_PAR, c.conferir())
        }
    }

    @Test fun `o cabo responde ao adb, e so a ele`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val nome = android.content.ComponentName(app, ParearPeloCabo::class.java)
        assertEquals("android.permission.DUMP", app.packageManager.getReceiverInfo(nome, 0).permission)
        org.robolectric.Shadows.shadowOf(app).grantPermissions("android.permission.DUMP")
        // Robolectric only registers receivers with a filter by itself.
        app.registerReceiver(ParearPeloCabo(), android.content.IntentFilter("cabo"))
        val visto = java.util.concurrent.atomic.AtomicReference<String?>()
        app.sendOrderedBroadcast(android.content.Intent("cabo"), null, object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) { visto.set("$resultCode $resultData") }
        }, null, 0, null, null)
        repeat(100) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); if (visto.get() == null) Thread.sleep(30) }
        assertEquals("1 SEM_PAR", visto.get())
    }

    @Test fun `nome que passa a apontar para fora depois de pareado nao recebe nada`() = runBlocking {
        Falso(ok("""{"say":"Yes.","known":true}""")).use { f ->
            var onde = "127.0.0.1"
            val c = CasaNaRede({ Par("mac.local:${f.porta}", f.digital, "chave") }, {}, { null }, { arrayOf(ip(onde)) })
            assertNotNull(c.perguntar("do fish sleep", emptyList(), mao))
            onde = "8.8.8.8"
            assertNull(c.perguntar("do fish sleep", emptyList(), mao)); assertEquals(1, f.pedidos.size)
        }
    }

    @Test fun `sem computador pareado nao abre conexao`() = runBlocking {
        val c = CasaNaRede({ null }, {}, { error("não devia procurar") })
        assertNull(c.perguntar("do fish sleep", emptyList(), mao)); assertFalse(c.alcanca())
    }

    /**
     * With the computer's real program and a fake model:
     * CASA_PROGRAMA=/path/to/casa CASA_PASTA=/folder/with/biblioteca.db ./gradlew :app:testReleaseUnitTest --tests '*CasaNaRede*'
     */
    @Test fun `pareia, pergunta e recusa outro computador`() {
        val programa = System.getenv("CASA_PROGRAMA"); val biblioteca = System.getenv("CASA_PASTA")
        assumeNotNull(programa, biblioteca)
        var lento = 0L
        val modelo = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!modelo.isClosed) runCatching { modelo.accept() }.getOrNull()?.let { t ->
                thread(isDaemon = true) {
                    t.use {
                        val e = DataInputStream(it.getInputStream())
                        val cabecalho = generateSequence { @Suppress("DEPRECATION") e.readLine() }.takeWhile(String::isNotEmpty).toList()
                        val tamanho = cabecalho.first { l -> l.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()
                        val pedido = String(ByteArray(tamanho).also(e::readFully))
                        Thread.sleep(lento)
                        val r = if ("Notes:" in pedido) JSONObject().put("content", """{"answer":"Spiders have eight legs.","found":true}""")
                        else JSONObject("""{"content":"","tool_calls":[{"function":{"name":"look_up","arguments":{"question":"how many legs does a spider have","titles":["Spider"],"clues":["legs"]}}}]}""")
                        val b = JSONObject().put("message", r).toString().toByteArray()
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                    }
                }
            }
        }
        fun pasta() = File.createTempFile("casa", "").run { delete(); mkdirs(); File(this, "biblioteca.db").also { java.nio.file.Files.createSymbolicLink(it.toPath(), File(biblioteca, "biblioteca.db").toPath().toRealPath()) }; this }
        fun comando(p: File, vararg a: String) = ProcessBuilder(programa, "-pasta", p.path, "-ollama", "http://127.0.0.1:${modelo.localPort}", *a).redirectErrorStream(true)
        fun livre() = ServerSocket(0).use { it.localPort }
        fun servir(p: File, porta: Int) = comando(p, "-endereco", "127.0.0.1:$porta", "servir").redirectOutput(File(p, "log")).start()
        fun codigo(p: File) = Regex("digite: (\\d{4}) (\\d{4})").find(String(comando(p, "parear").start().inputStream.readAllBytes()))!!.run { groupValues[1] + groupValues[2] }
        val a = pasta(); val b = pasta(); val pa = livre(); val pb = livre()
        val processos = listOf(servir(a, pa), servir(b, pb))
        try {
            runBlocking {
                repeat(50) { if (runCatching { java.net.Socket("127.0.0.1", pa).close(); java.net.Socket("127.0.0.1", pb).close() }.isFailure) delay(100) }
                var par: Par? = null
                var achado: String? = "127.0.0.1:$pa"
                var hora = 0L
                val c = CasaNaRede({ par }, { par = it }, { achado }, relogio = { hora })
                assertEquals(Pareamento.SEM_CODIGO, c.parear("12345678"))
                val k = codigo(a)
                assertEquals(Pareamento.CODIGO_ERRADO, c.parear(if (k == "00000000") "00000001" else "00000000")); assertNull(par)
                assertEquals(Pareamento.ENDERECO_DE_FORA, c.parear(k, "8.8.8.8"))
                fun cabo(vararg e: Pair<String, String>) = android.content.Intent().apply { e.forEach { putExtra(it.first, it.second) } }
                assertEquals("SEM_PAR", ParearPeloCabo.responder(c, cabo()))
                assertEquals("ENDERECO_DE_FORA", ParearPeloCabo.responder(c, cabo("codigo" to k, "endereco" to "8.8.8.8")))
                assertTrue(ParearPeloCabo.responder(c, cabo("codigo" to k, "endereco" to "127.0.0.1:$pa")).startsWith("CERTO ")); assertNotNull(par)
                assertEquals("o código vale uma vez", Pareamento.SEM_CODIGO, c.parear(k))
                assertTrue(c.alcanca())
                val r = c.perguntar("how many legs does a spider have", listOf(Troca("tell me about spiders", "Spiders make webs.")), mao)!!
                assertEquals("Spiders have eight legs." to true, r.fala to r.sabe)
                // Another computer at the same address does not get the question.
                val certo = par!!
                par = certo.copy(endereco = "127.0.0.1:$pb"); achado = null
                assertNull(c.perguntar("do fish sleep", emptyList(), mao))
                // The router changed the address: it finds it again and saves it.
                par = certo.copy(endereco = "127.0.0.1:${livre()}"); achado = "127.0.0.1:$pa"; hora += 60_001
                assertNotNull(c.perguntar("how many legs does a spider have", emptyList(), mao)); assertEquals(certo, par)
                // Giving up midway does not wait for the answer.
                lento = 5_000
                val inicio = System.nanoTime()
                val busca = launch { c.perguntar("how many legs does a spider have", emptyList(), mao) }
                delay(300); busca.cancel(); busca.join()
                assertTrue((System.nanoTime() - inicio) / 1e9 < 2)
                assertFalse("o registro não guarda a pergunta", "spider" in File(a, "log").readText())
            }
        } finally { processos.forEach { it.destroy() }; modelo.close(); a.deleteRecursively(); b.deleteRecursively() }
    }
}

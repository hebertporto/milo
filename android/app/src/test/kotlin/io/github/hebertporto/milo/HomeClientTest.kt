package io.github.hebertporto.milo

import io.github.hebertporto.milo.conversation.Done
import io.github.hebertporto.milo.conversation.PhoneTools
import io.github.hebertporto.milo.conversation.Exchange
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
class HomeClientTest {
    private fun ip(s: String) = InetAddress.getByName(s)
    private val used = mutableListOf<Pair<String, Map<String, Any?>>>()
    private val phoneTools = object : PhoneTools {
        override val tools = """[{"name":"get_list"}]"""
        override fun use(name: String, args: Map<String, Any?>): Done { used += name to args; return Done("Shopping list: milk.", ready = false) }
    }

    @Test fun `only accepts home addresses, also when given as a name`() = runBlocking {
        val names = mapOf("mac.local" to arrayOf(ip("192.168.0.10")), "outside.com" to arrayOf(ip("8.8.8.8")), "mixed.com" to arrayOf(ip("192.168.0.10"), ip("8.8.8.8")))
        val c = HomeClient({ null }, {}, { null }, { names[it] ?: InetAddress.getAllByName(it) })
        for (e in listOf("192.168.0.10:8765", "10.0.0.2:1", "172.16.4.4:1", "127.0.0.1:1")) assertEquals(e, c.pinpoint(e))
        assertEquals("192.168.0.10:8765", c.pinpoint("mac.local:8765"))
        for (e in listOf("8.8.8.8:8765", "172.32.0.1:1", "outside.com:1", "mixed.com:1", "192.168.0.10:0", "192.168.0.10:80@outside.com:1", "192.168.0.10/x:1")) assertNull(e, c.pinpoint(e))
        for (e in listOf("8.8.8.8", "outside.com", "mixed.com:8765")) assertEquals(e, Pairing.OUTSIDE_ADDRESS, c.pair("12345678", e))
    }

    /** A fake computer with TLS. It keeps what arrived and answers in order; the last [answer] repeats. */
    private class Fake(private vararg val answers: String) : AutoCloseable {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val fingerprint: String
        private val server: ServerSocket
        val port get() = server.localPort
        init {
            val file = File.createTempFile("key", ".p12").also { it.delete() }
            ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "a", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=x", "-storetype", "PKCS12", "-storepass", "password123", "-keystore", file.path)
                .redirectErrorStream(true).start().run { inputStream.readAllBytes(); check(waitFor() == 0) }
            val ks = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, "password123".toCharArray()) } }
            file.delete()
            fingerprint = MessageDigest.getInstance("SHA-256").digest(ks.getCertificate("a").encoded).joinToString("") { "%02x".format(it) }
            val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "password123".toCharArray()) }
            val tls = SSLContext.getInstance("TLS").apply { init(km.keyManagers, null, null) }.socketFactory
            server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
            thread(isDaemon = true) {
                while (!server.isClosed) runCatching<Unit> {
                    server.accept().let { (tls.createSocket(it, "127.0.0.1", it.port, true) as SSLSocket).apply { useClientMode = false } }.use { t ->
                        val e = DataInputStream(t.getInputStream())
                        val header = generateSequence { @Suppress("DEPRECATION") e.readLine() }.takeWhile(String::isNotEmpty).toList()
                        val n = header.firstOrNull { it.startsWith("Content-Length", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                        requests += header.joinToString("\n") + "\n\n" + String(ByteArray(n).also(e::readFully))
                        t.getOutputStream().write(answers[minOf(requests.size, answers.size) - 1].toByteArray()); t.getOutputStream().flush()
                    }
                }.onFailure { if (!server.isClosed) it.printStackTrace() }
            }
        }
        override fun close() = server.close()
    }
    private fun ok(body: String) = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"

    @Test fun `does not follow redirects, not even when pairing`() = runBlocking {
        Fake(ok("""{"say":"no","known":true}""")).use { destination ->
            for (code in listOf(301, 302, 307, 308)) Fake("HTTP/1.1 $code X\r\nLocation: https://127.0.0.1:${destination.port}/talk\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").use { f ->
                var pairing: PairedComputer? = PairedComputer("127.0.0.1:${f.port}", f.fingerprint, "key")
                val c = HomeClient({ pairing }, { pairing = it }, { null })
                assertNull(c.ask("do fish sleep", emptyList(), phoneTools)); assertFalse(c.reaches())
                pairing = null
                assertEquals(Pairing.NOT_FOUND, c.pair("12345678", "127.0.0.1:${f.port}")); assertNull(pairing)
                assertEquals(3, f.requests.size)
            }
            assertEquals(emptyList<String>(), destination.requests)
        }
    }

    @Test fun `the request carries only the question and earlier exchanges`() = runBlocking {
        Fake(ok("""{"say":"Most fish sleep.","known":true}""")).use { f ->
            val c = HomeClient({ PairedComputer("127.0.0.1:${f.port}", f.fingerprint, "key") }, {}, { null })
            assertTrue(c.ask("why do they sleep", listOf(Exchange("do fish sleep", "Yes.")), phoneTools)!!.knows)
            val (header, body) = f.requests.single().split("\n\n", limit = 2)
            assertEquals("""{"text":"why do they sleep","history":[{"question":"do fish sleep","say":"Yes."}],"tools":[{"name":"get_list"}],"stranger":false,"test":false,"unsure":false}""", body)
            val fields = header.lines().drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            assertEquals("Milo", fields["user-agent"]); assertEquals("Bearer key", fields["authorization"])
            assertEquals(emptySet<String>(), fields.keys - setOf("user-agent", "authorization", "content-type", "content-length", "host", "connection", "accept", "accept-encoding"))
        }
    }

    @Test fun `what the phone holds only goes when the model asks for the tool`() = runBlocking {
        Fake(ok("""{"say":"","known":false,"id":"abc","call":[{"name":"get_list","arguments":{"list":"shopping","items":["a"]}}]}"""), ok("""{"say":"You need milk.","known":true}""")).use { f ->
            val c = HomeClient({ PairedComputer("127.0.0.1:${f.port}", f.fingerprint, "key") }, {}, { null })
            assertEquals("You need milk.", c.ask("what do we need", emptyList(), phoneTools)!!.speech)
            assertEquals(listOf("get_list" to mapOf("list" to "shopping", "items" to listOf("a"))), used)
            assertEquals("""{"text":"what do we need","history":[],"tools":[{"name":"get_list"}],"stranger":false,"test":false,"unsure":false}""", f.requests[0].substringAfter("\n\n"))
            assertEquals("""{"id":"abc","results":[{"text":"Shopping list: milk.","final":false,"known":true}]}""", f.requests[1].substringAfter("\n\n"))
        }
    }

    @Test fun `the other versions of what was heard go along`() = runBlocking {
        Fake(ok("""{"say":"One task left.","known":true}""")).use { f ->
            val c = HomeClient({ PairedComputer("127.0.0.1:${f.port}", f.fingerprint, "key") }, {}, { null })
            val withOthers = object : PhoneTools by phoneTools { override val otherVersions = listOf("what tasks are left") }
            c.ask("what tests are left", emptyList(), withOthers)
            assertEquals("""["what tasks are left"]""", org.json.JSONObject(f.requests.single().substringAfter("\n\n")).getJSONArray("also").toString())
        }
    }

    @Test fun `with the computer off, only the first sentence waits for the search`() = runBlocking {
        var clockTime = 0L; var searches = 0
        val c = HomeClient({ PairedComputer("127.0.0.1:1", "x", "key") }, {}, { searches++; null }, clock = { clockTime })
        repeat(3) { assertNull(c.ask("do fish sleep", emptyList(), phoneTools)) }
        assertEquals(1, searches)
        clockTime += 60_001; assertNull(c.ask("do fish sleep", emptyList(), phoneTools)); assertEquals(2, searches)
    }

    @Test fun `the link shows the real state and comes back by itself`() = runBlocking {
        Fake(ok("""{"ready":true}"""), ok("""{"ready":false}"""), "HTTP/1.1 503 X\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}", ok("""{"ready":true}""")).use { f ->
            var pairing: PairedComputer? = PairedComputer("127.0.0.1:${f.port}", f.fingerprint, "key")
            val c = HomeClient({ pairing }, { pairing = it }, { null }, clock = { 0L })
            assertEquals(Connection.SEARCHING, c.connection.value)
            assertEquals(Connection.ON, c.check()); assertEquals(Connection.NO_MODEL, c.check())
            assertNull(c.ask("do fish sleep", emptyList(), phoneTools)); assertEquals(Connection.NO_MODEL, c.connection.value)
            assertEquals(Connection.ON, c.check())
            val right = pairing
            pairing = right!!.copy(address = "127.0.0.1:1")
            assertNull(c.ask("do fish sleep", emptyList(), phoneTools)); assertEquals(Connection.OFF, c.connection.value); assertEquals(Connection.OFF, c.check())
            pairing = right
            assertEquals(Connection.ON, c.check()); assertEquals(Connection.ON, c.connection.value)
            c.ask("do fish sleep", emptyList(), phoneTools)
            assertTrue("once it is back, the sentence does not wait for the pause", f.requests.last().startsWith("POST /talk"))
            assertTrue("the check does not load the model into memory", f.requests.none { "wake" in it })
            c.forget(); assertEquals(Connection.NO_PAIR, c.check())
        }
    }

    @Test fun `the cable answers adb, and only adb`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val name = android.content.ComponentName(app, PairByCable::class.java)
        assertEquals("android.permission.DUMP", app.packageManager.getReceiverInfo(name, 0).permission)
        org.robolectric.Shadows.shadowOf(app).grantPermissions("android.permission.DUMP")
        // Robolectric only registers receivers with a filter by itself.
        app.registerReceiver(PairByCable(), android.content.IntentFilter("cable"))
        val seen = java.util.concurrent.atomic.AtomicReference<String?>()
        app.sendOrderedBroadcast(android.content.Intent("cable"), null, object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) { seen.set("$resultCode $resultData") }
        }, null, 0, null, null)
        repeat(100) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); if (seen.get() == null) Thread.sleep(30) }
        assertEquals("1 NO_PAIR", seen.get())
    }

    @Test fun `a name that starts pointing outside after pairing receives nothing`() = runBlocking {
        Fake(ok("""{"say":"Yes.","known":true}""")).use { f ->
            var where = "127.0.0.1"
            val c = HomeClient({ PairedComputer("mac.local:${f.port}", f.fingerprint, "key") }, {}, { null }, { arrayOf(ip(where)) })
            assertNotNull(c.ask("do fish sleep", emptyList(), phoneTools))
            where = "8.8.8.8"
            assertNull(c.ask("do fish sleep", emptyList(), phoneTools)); assertEquals(1, f.requests.size)
        }
    }

    @Test fun `without a paired computer no connection is opened`() = runBlocking {
        val c = HomeClient({ null }, {}, { error("should not search") })
        assertNull(c.ask("do fish sleep", emptyList(), phoneTools)); assertFalse(c.reaches())
    }

    /**
     * With the computer's real program and a fake model:
     * MILO_PROGRAM=/path/to/home MILO_DATA=/folder/with/library.db ./gradlew :app:testReleaseUnitTest --tests '*HomeClient*'
     */
    @Test fun `pairs, asks and refuses another computer`() {
        val program = System.getenv("MILO_PROGRAM"); val library = System.getenv("MILO_DATA")
        assumeNotNull(program, library)
        var slow = 0L
        val model = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!model.isClosed) runCatching { model.accept() }.getOrNull()?.let { t ->
                thread(isDaemon = true) {
                    t.use {
                        val e = DataInputStream(it.getInputStream())
                        val header = generateSequence { @Suppress("DEPRECATION") e.readLine() }.takeWhile(String::isNotEmpty).toList()
                        val size = header.first { l -> l.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()
                        val request = String(ByteArray(size).also(e::readFully))
                        Thread.sleep(slow)
                        val r = if ("Notes:" in request) JSONObject().put("content", """{"answer":"Spiders have eight legs.","found":true}""")
                        else JSONObject("""{"content":"","tool_calls":[{"function":{"name":"look_up","arguments":{"question":"how many legs does a spider have","titles":["Spider"],"clues":["legs"]}}}]}""")
                        val b = JSONObject().put("message", r).toString().toByteArray()
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                    }
                }
            }
        }
        fun folder() = File.createTempFile("home", "").run { delete(); mkdirs(); File(this, "library.db").also { java.nio.file.Files.createSymbolicLink(it.toPath(), File(library, "library.db").toPath().toRealPath()) }; this }
        fun command(p: File, vararg a: String) = ProcessBuilder(program, "-data", p.path, "-ollama", "http://127.0.0.1:${model.localPort}", *a).redirectErrorStream(true)
        fun free() = ServerSocket(0).use { it.localPort }
        fun serve(p: File, port: Int) = command(p, "-listen", "127.0.0.1:$port", "serve").redirectOutput(File(p, "log")).start()
        fun code(p: File) = Regex("type: (\\d{4}) (\\d{4})").find(String(command(p, "pair").start().inputStream.readAllBytes()))!!.run { groupValues[1] + groupValues[2] }
        val a = folder(); val b = folder(); val portA = free(); val portB = free()
        val processes = listOf(serve(a, portA), serve(b, portB))
        try {
            runBlocking {
                repeat(50) { if (runCatching { java.net.Socket("127.0.0.1", portA).close(); java.net.Socket("127.0.0.1", portB).close() }.isFailure) delay(100) }
                var pairing: PairedComputer? = null
                var found: String? = "127.0.0.1:$portA"
                var clockTime = 0L
                val c = HomeClient({ pairing }, { pairing = it }, { found }, clock = { clockTime })
                assertEquals(Pairing.NO_CODE, c.pair("12345678"))
                val k = code(a)
                assertEquals(Pairing.WRONG_CODE, c.pair(if (k == "00000000") "00000001" else "00000000")); assertNull(pairing)
                assertEquals(Pairing.OUTSIDE_ADDRESS, c.pair(k, "8.8.8.8"))
                fun cable(vararg e: Pair<String, String>) = android.content.Intent().apply { e.forEach { putExtra(it.first, it.second) } }
                assertEquals("NO_PAIR", PairByCable.answer(c, cable()))
                assertEquals("OUTSIDE_ADDRESS", PairByCable.answer(c, cable("code" to k, "address" to "8.8.8.8")))
                assertTrue(PairByCable.answer(c, cable("code" to k, "address" to "127.0.0.1:$portA")).startsWith("PAIRED ")); assertNotNull(pairing)
                assertEquals("the code works once", Pairing.NO_CODE, c.pair(k))
                assertTrue(c.reaches())
                val r = c.ask("how many legs does a spider have", listOf(Exchange("tell me about spiders", "Spiders make webs.")), phoneTools)!!
                assertEquals("Spiders have eight legs." to true, r.speech to r.knows)
                // Another computer at the same address does not get the question.
                val right = pairing!!
                pairing = right.copy(address = "127.0.0.1:$portB"); found = null
                assertNull(c.ask("do fish sleep", emptyList(), phoneTools))
                // The router changed the address: it finds it again and saves it.
                pairing = right.copy(address = "127.0.0.1:${free()}"); found = "127.0.0.1:$portA"; clockTime += 60_001
                assertNotNull(c.ask("how many legs does a spider have", emptyList(), phoneTools)); assertEquals(right, pairing)
                // Giving up midway does not wait for the answer.
                slow = 5_000
                val start = System.nanoTime()
                val search = launch { c.ask("how many legs does a spider have", emptyList(), phoneTools) }
                delay(300); search.cancel(); search.join()
                assertTrue((System.nanoTime() - start) / 1e9 < 2)
                assertFalse("the log does not keep the question", "spider" in File(a, "log").readText())
            }
        } finally { processes.forEach { it.destroy() }; model.close(); a.deleteRecursively(); b.deleteRecursively() }
    }
}

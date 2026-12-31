package io.github.hebertporto.milo

import android.os.SystemClock
import io.github.hebertporto.milo.conversation.Reply
import io.github.hebertporto.milo.conversation.PhoneTools
import io.github.hebertporto.milo.conversation.Assistant
import io.github.hebertporto.milo.conversation.Exchange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/** What is stored after pairing. The key only works for this computer. */
data class PairedComputer(val address: String, val fingerprint: String, val key: String)

enum class Pairing(val text: String) {
    SURE("Connected! Ask Milo: how many legs does a spider have?"),
    NOT_FOUND("Milo could not find the home computer. Check that it is on, on this Wi-Fi, and running."),
    WRONG_CODE("That code did not match. Check the numbers and try again."),
    NO_CODE("The code has expired. Make a new one on the computer."),
    OUTSIDE_ADDRESS("That address is not in your home network."),
}

/** How the path to the model is, really checked, and not just "already paired". */
enum class Connection(val text: String) {
    NO_PAIR("Not connected"), SEARCHING("Connecting…"), ON("Connected"), NO_MODEL("Model not ready"), OFF("Offline, trying again"),
}

/**
 * The home computer. It is the only place the app talks to over the network: on every request it checks that the address is local, does not follow
 * redirects and, once paired, only accepts the certificate seen at pairing. The eight-digit code proves both sides and never travels.
 */
class HomeClient(
    private val read: () -> PairedComputer?,
    private val persist: (PairedComputer?) -> Unit,
    /** Looks for the computer on the network. Returns "address:port", or nothing. */
    private val locate: suspend () -> String?,
    private val resolve: (String) -> Array<InetAddress> = InetAddress::getAllByName,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : Assistant {
    val pairing get() = read()

    private val _connection = MutableStateFlow(if (read() == null) Connection.NO_PAIR else Connection.SEARCHING)
    val connection = _connection.asStateFlow()

    /** [address] empty: searches by itself. */
    suspend fun pair(code: String, address: String = "", name: String = "Milo"): Pairing {
        val where = address.trim().ifEmpty { locate() ?: return Pairing.NOT_FOUND }.let { if (it.substringAfterLast(':', "").toIntOrNull() == null) "$it:$PORT" else it }
        if (pinpoint(where) == null) return Pairing.OUTSIDE_ADDRESS
        val seen = PinnedCertificate(null)
        val (state, r) = send(where, "/pair", seen, null, PAIR_WAIT_MS) {
            JSONObject().put("name", name).put("proof", proof(code, "milo", seen.view!!))
        } ?: return Pairing.NOT_FOUND
        return when {
            state == 403 -> Pairing.WRONG_CODE
            state == 410 -> Pairing.NO_CODE
            state != 200 -> Pairing.NOT_FOUND
            // Whoever does not know the code cannot produce this proof: it is not the home computer.
            !MessageDigest.isEqual(r.optString("proof").toByteArray(), proof(code, "home", seen.view!!).toByteArray()) -> Pairing.WRONG_CODE
            else -> { persist(PairedComputer(where, seen.view!!, r.getString("token"))); awayUntil = 0L; awakeSince = Long.MIN_VALUE / 2; _connection.value = Connection.SEARCHING; Pairing.SURE }
        }
    }

    fun forget() { persist(null); _connection.value = Connection.NO_PAIR }

    private var awakeSince = Long.MIN_VALUE / 2

    /** Someone started talking to him: the computer starts loading the model into memory. Sends nothing but the empty request. */
    suspend fun wakeUp() {
        if (read() == null || clock() < awayUntil || clock() - awakeSince < AWAKE_MS) return
        awakeSince = clock()
        check(wakeUp = true)
    }

    /** The computer answers, still knows this phone and has the model ready. */
    suspend fun reaches(): Boolean = check() == Connection.ON

    /** Asks the computer whether it and the model are ready. Only with [wakeUp] does the model go into memory. */
    suspend fun check(wakeUp: Boolean = false): Connection {
        val r = withPair { p -> send(p.address, if (wakeUp) "/health?wake=1" else "/health", PinnedCertificate(p.fingerprint), p.key, PAIR_WAIT_MS, body = null) }
        val l = when {
            read() == null -> Connection.NO_PAIR
            r?.first != 200 -> Connection.OFF
            r.second.optBoolean("ready", true) -> Connection.ON
            else -> Connection.NO_MODEL
        }
        // It is back: the next sentence need not wait for the pause to end.
        if (l == Connection.ON) awayUntil = 0L
        _connection.value = l
        return l
    }

    /** Until when not even to try: with the computer off, every sentence would wait for the whole network search. */
    private var awayUntil = 0L

    /**
     * Sends the sentence, the last exchanges and the description of the phone's tools. What is in the lists or on the device only goes
     * when the model asks for the tool, and only what the tool returns.
     */
    override suspend fun ask(question: String, before: List<Exchange>, phoneTools: PhoneTools): Reply? {
        if (clock() < awayUntil) return null
        var body = JSONObject().put("text", question.take(LARGEST_QUESTION))
            .put("history", JSONArray(before.map { JSONObject().put("question", it.question.take(LARGEST_QUESTION)).put("say", it.speech) }))
            .put("tools", JSONArray(phoneTools.tools)).put("stranger", phoneTools.withStranger).put("test", phoneTools.testing).put("unsure", phoneTools.maybeMistake)
        if (phoneTools.otherVersions.isNotEmpty()) body.put("also", JSONArray(phoneTools.otherVersions.map { it.take(LARGEST_QUESTION) }))
        repeat(LAPS) {
            val (state, r) = withPair { p -> send(p.address, "/talk", PinnedCertificate(p.fingerprint), p.key, ANSWER_WAIT_MS) { body } } ?: run {
                awayUntil = clock() + PAUSE_MS
                if (read() != null) _connection.value = Connection.OFF
                return null
            }
            if (state != 200) { _connection.value = if (state == 503) Connection.NO_MODEL else Connection.OFF; return null }
            _connection.value = Connection.ON
            val requested = r.optJSONArray("call")
            if (requested == null) return r.optString("say").takeIf { it.isNotBlank() }?.let { Reply(it, r.optBoolean("known"), r.optString("reason"), r.optString("turn")) }
            val doneItems = (0 until requested.length()).map { i -> requested.getJSONObject(i).let { phoneTools.use(it.optString("name"), it.optJSONObject("arguments").inMap()) } }
            body = JSONObject().put("id", r.optString("id")).put("results", JSONArray(doneItems.map { JSONObject().put("text", it.text).put("final", it.ready).put("known", it.knows) }))
        }
        return null
    }

    override suspend fun said(turn: String, speech: String) {
        withPair { p -> send(p.address, "/said", PinnedCertificate(p.fingerprint), p.key, PAIR_WAIT_MS) { JSONObject().put("turn", turn).put("say", speech) } }
    }

    /** The family calendar. Null: no contact, or a Mac program older than the calendar. */
    suspend fun calendar(): JSONObject? = withPair { p -> send(p.address, "/calendar", PinnedCertificate(p.fingerprint), p.key, PAIR_WAIT_MS, LARGEST_CALENDAR, null) }?.takeIf { it.first == 200 }?.second

    /** Waits for the calendar to change on the Mac mini. False: nothing changed in this time. Null: no contact, or a Mac program that cannot notify. */
    suspend fun waitForNews(version: String): Boolean? {
        val p = read() ?: return null
        return send(p.address, "/wait?v=$version", PinnedCertificate(p.fingerprint), p.key, NEWS_WAIT_MS, body = null)?.takeIf { it.first == 200 && it.second.has("news") }?.second?.optBoolean("news")
    }

    /** Reports what happened with the tasks. Returns the Mac mini's answer, or 0 without contact. */
    suspend fun count(facts: JSONObject): Int = withPair { p -> send(p.address, "/events", PinnedCertificate(p.fingerprint), p.key, PAIR_WAIT_MS) { facts } }?.first ?: 0

    private fun JSONObject?.inMap(): Map<String, Any?> = this?.keys()?.asSequence()?.associateWith { k -> opt(k).let { v -> if (v is JSONArray) (0 until v.length()).map(v::opt) else v } }.orEmpty()

    /** The router may change the computer's address: if it does not answer at the old one, search again. The certificate stays the same. */
    private suspend fun withPair(request: suspend (PairedComputer) -> Pair<Int, JSONObject>?): Pair<Int, JSONObject>? {
        val p = read() ?: return null
        request(p)?.let { return it }
        val newOne = locate()?.takeIf { it != p.address } ?: return null
        return request(p.copy(address = newOne))?.also { if (read() == p) persist(p.copy(address = newOne)) }
    }

    /** Checks the certificate's fingerprint. Without an [expected], only notes the one it saw. */
    private class PinnedCertificate(val expected: String?) : X509TrustManager {
        var view: String? = null
        override fun checkClientTrusted(c: Array<X509Certificate>, a: String) = throw CertificateException()
        override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {
            view = MessageDigest.getInstance("SHA-256").digest(c[0].encoded).hex()
            if (expected != null && view != expected) throw CertificateException("not the paired computer")
        }
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    /** Null when it could not talk to the computer. The [body] is only built after seeing the certificate. */
    private suspend fun send(where: String, filePath: String, fingerprint: PinnedCertificate, key: String?, waiting: Int, largest: Int = LARGEST_ANSWER, body: (() -> JSONObject)?): Pair<Int, JSONObject>? {
        // The connection goes to the checked number, not to the name: it cannot point elsewhere between the check and the use.
        val number = pinpoint(where) ?: return null
        return turnOn(number, filePath, fingerprint, key, waiting, body, largest)
    }

    private suspend fun turnOn(number: String, filePath: String, fingerprint: PinnedCertificate, key: String?, waiting: Int, body: (() -> JSONObject)?, largest: Int): Pair<Int, JSONObject>? = suspendCancellableCoroutine { c ->
        val con = URL("https://$number$filePath").openConnection(Proxy.NO_PROXY) as HttpsURLConnection
        // A tap on the face cancels the question at once: closing the connection frees the waiting thread.
        c.invokeOnCancellation { thread { con.disconnect() } }
        thread(name = "home") {
            val r = try {
                con.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(fingerprint), null) }.socketFactory
                // The name does not matter: the fingerprint proves it is the right computer.
                con.setHostnameVerifier { _, _ -> true }
                con.connectTimeout = TURN_ON_MS
                con.readTimeout = waiting
                con.instanceFollowRedirects = false
                // Android's default reveals the phone model and system version.
                con.setRequestProperty("User-Agent", "Milo")
                key?.let { con.setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) { con.requestMethod = "POST"; con.doOutput = true; con.setRequestProperty("Content-Type", "application/json") }
                con.connect()
                if (body != null) con.outputStream.use { it.write(body().toString().toByteArray()) }
                val state = con.responseCode
                val text = (if (state < 400) con.inputStream else con.errorStream)?.use { it.readNBytesAte(largest) }.orEmpty()
                state to (try { JSONObject(text) } catch (_: JSONException) { JSONObject() })
            } catch (_: IOException) { null } finally { con.disconnect() }
            if (c.isActive) c.resume(r)
        }
    }

    /** "number:port" on the local network, or null. If the name points to several places, all must be at home. */
    internal suspend fun pinpoint(where: String): String? = runInterruptible(Dispatchers.IO) {
        val port = where.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65_535 }
        try {
            val everyone = resolve(where.substringBeforeLast(':'))
            val home = everyone.isNotEmpty() && everyone.all { it.isSiteLocalAddress || it.isLinkLocalAddress || it.isLoopbackAddress }
            if (home && port != null) everyone.firstOrNull { it is Inet4Address }?.let { "${it.hostAddress}:$port" } else null
        } catch (_: IOException) { null }
    }

    companion object {
        const val PORT = 8765
        private const val TURN_ON_MS = 3_000
        private const val PAIR_WAIT_MS = 10_000
        private const val NEWS_WAIT_MS = 65_000 // the Mac mini answers within 50 s
        private const val ANSWER_WAIT_MS = 75_000
        private const val LARGEST_QUESTION = 300
        private const val LAPS = 5
        private const val AWAKE_MS = 5 * 60_000L
        private const val PAUSE_MS = 60_000L
        private const val LARGEST_ANSWER = 64 * 1024
        private const val LARGEST_CALENDAR = 1024 * 1024

        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
        private fun proof(code: String, role: String, fingerprint: String) =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(code.filter(Char::isDigit).toByteArray(), "HmacSHA256")) }.doFinal("$role|$fingerprint".toByteArray()).hex()

        private fun java.io.InputStream.readNBytesAte(n: Int): String {
            val b = ByteArray(n); var i = 0
            while (i < n) { val l = read(b, i, n - i); if (l < 0) break; i += l }
            return String(b, 0, i)
        }
    }
}

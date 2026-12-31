package br.casa.robo

import android.os.SystemClock
import br.casa.robo.conversa.Achado
import br.casa.robo.conversa.Mao
import br.casa.robo.conversa.Sabio
import br.casa.robo.conversa.Troca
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
data class Par(val endereco: String, val digital: String, val chave: String)

enum class Pareamento(val texto: String) {
    CERTO("Connected! Ask Milo: how many legs does a spider have?"),
    NAO_ACHOU("Milo could not find the home computer. Check that it is on, on this Wi-Fi, and running."),
    CODIGO_ERRADO("That code did not match. Check the numbers and try again."),
    SEM_CODIGO("The code has expired. Make a new one on the computer."),
    ENDERECO_DE_FORA("That address is not in your home network."),
}

/** How the path to the model is, really checked, and not just "already paired". */
enum class Ligacao(val texto: String) {
    SEM_PAR("Not connected"), PROCURANDO("Connecting…"), LIGADO("Connected"), SEM_MODELO("Model not ready"), DESLIGADO("Offline, trying again"),
}

/**
 * The home computer. It is the only place the app talks to over the network: on every request it checks that the address is local, does not follow
 * redirects and, once paired, only accepts the certificate seen at pairing. The eight-digit code proves both sides and never travels.
 */
class CasaNaRede(
    private val ler: () -> Par?,
    private val gravar: (Par?) -> Unit,
    /** Looks for the computer on the network. Returns "address:port", or nothing. */
    private val procurar: suspend () -> String?,
    private val resolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
    private val relogio: () -> Long = SystemClock::elapsedRealtime,
) : Sabio {
    val par get() = ler()

    private val _ligacao = MutableStateFlow(if (ler() == null) Ligacao.SEM_PAR else Ligacao.PROCURANDO)
    val ligacao = _ligacao.asStateFlow()

    /** [endereco] empty: searches by itself. */
    suspend fun parear(codigo: String, endereco: String = "", nome: String = "Milo"): Pareamento {
        val onde = endereco.trim().ifEmpty { procurar() ?: return Pareamento.NAO_ACHOU }.let { if (it.substringAfterLast(':', "").toIntOrNull() == null) "$it:$PORTA" else it }
        if (localizar(onde) == null) return Pareamento.ENDERECO_DE_FORA
        val visto = Digital(null)
        val (estado, r) = pedir(onde, "/pair", visto, null, ESPERA_PAREAR_MS) {
            JSONObject().put("name", nome).put("proof", prova(codigo, "milo", visto.vista!!))
        } ?: return Pareamento.NAO_ACHOU
        return when {
            estado == 403 -> Pareamento.CODIGO_ERRADO
            estado == 410 -> Pareamento.SEM_CODIGO
            estado != 200 -> Pareamento.NAO_ACHOU
            // Whoever does not know the code cannot produce this proof: it is not the home computer.
            !MessageDigest.isEqual(r.optString("proof").toByteArray(), prova(codigo, "casa", visto.vista!!).toByteArray()) -> Pareamento.CODIGO_ERRADO
            else -> { gravar(Par(onde, visto.vista!!, r.getString("token"))); foraAte = 0L; acordadoEm = Long.MIN_VALUE / 2; _ligacao.value = Ligacao.PROCURANDO; Pareamento.CERTO }
        }
    }

    fun esquecer() { gravar(null); _ligacao.value = Ligacao.SEM_PAR }

    private var acordadoEm = Long.MIN_VALUE / 2

    /** Someone started talking to him: the computer starts loading the model into memory. Sends nothing but the empty request. */
    suspend fun acordar() {
        if (ler() == null || relogio() < foraAte || relogio() - acordadoEm < ACORDADO_MS) return
        acordadoEm = relogio()
        conferir(acordar = true)
    }

    /** The computer answers, still knows this phone and has the model ready. */
    suspend fun alcanca(): Boolean = conferir() == Ligacao.LIGADO

    /** Asks the computer whether it and the model are ready. Only with [acordar] does the model go into memory. */
    suspend fun conferir(acordar: Boolean = false): Ligacao {
        val r = comPar { p -> pedir(p.endereco, if (acordar) "/health?wake=1" else "/health", Digital(p.digital), p.chave, ESPERA_PAREAR_MS, corpo = null) }
        val l = when {
            ler() == null -> Ligacao.SEM_PAR
            r?.first != 200 -> Ligacao.DESLIGADO
            r.second.optBoolean("ready", true) -> Ligacao.LIGADO
            else -> Ligacao.SEM_MODELO
        }
        // It is back: the next sentence need not wait for the pause to end.
        if (l == Ligacao.LIGADO) foraAte = 0L
        _ligacao.value = l
        return l
    }

    /** Until when not even to try: with the computer off, every sentence would wait for the whole network search. */
    private var foraAte = 0L

    /**
     * Sends the sentence, the last exchanges and the description of the phone's tools. What is in the lists or on the device only goes
     * when the model asks for the tool, and only what the tool returns.
     */
    override suspend fun perguntar(pergunta: String, antes: List<Troca>, mao: Mao): Achado? {
        if (relogio() < foraAte) return null
        var corpo = JSONObject().put("text", pergunta.take(MAIOR_PERGUNTA))
            .put("history", JSONArray(antes.map { JSONObject().put("question", it.pergunta.take(MAIOR_PERGUNTA)).put("say", it.fala) }))
            .put("tools", JSONArray(mao.ferramentas)).put("stranger", mao.comEstranho).put("test", mao.emTeste).put("unsure", mao.talvezEngano)
        if (mao.outrasVersoes.isNotEmpty()) corpo.put("also", JSONArray(mao.outrasVersoes.map { it.take(MAIOR_PERGUNTA) }))
        repeat(VOLTAS) {
            val (estado, r) = comPar { p -> pedir(p.endereco, "/talk", Digital(p.digital), p.chave, ESPERA_RESPOSTA_MS) { corpo } } ?: run {
                foraAte = relogio() + PAUSA_MS
                if (ler() != null) _ligacao.value = Ligacao.DESLIGADO
                return null
            }
            if (estado != 200) { _ligacao.value = if (estado == 503) Ligacao.SEM_MODELO else Ligacao.DESLIGADO; return null }
            _ligacao.value = Ligacao.LIGADO
            val pedidas = r.optJSONArray("call")
            if (pedidas == null) return r.optString("say").takeIf { it.isNotBlank() }?.let { Achado(it, r.optBoolean("known"), r.optString("reason"), r.optString("turn")) }
            val feitos = (0 until pedidas.length()).map { i -> pedidas.getJSONObject(i).let { mao.usar(it.optString("name"), it.optJSONObject("arguments").emMapa()) } }
            corpo = JSONObject().put("id", r.optString("id")).put("results", JSONArray(feitos.map { JSONObject().put("text", it.texto).put("final", it.pronto).put("known", it.sabe) }))
        }
        return null
    }

    override suspend fun contou(turno: String, fala: String) {
        comPar { p -> pedir(p.endereco, "/said", Digital(p.digital), p.chave, ESPERA_PAREAR_MS) { JSONObject().put("turn", turno).put("say", fala) } }
    }

    /** The family calendar. Null: no contact, or a Mac program older than the calendar. */
    suspend fun agenda(): JSONObject? = comPar { p -> pedir(p.endereco, "/agenda", Digital(p.digital), p.chave, ESPERA_PAREAR_MS, MAIOR_AGENDA, null) }?.takeIf { it.first == 200 }?.second

    /** Waits for the calendar to change on the Mac mini. False: nothing changed in this time. Null: no contact, or a Mac program that cannot notify. */
    suspend fun esperarNovidade(versao: String): Boolean? {
        val p = ler() ?: return null
        return pedir(p.endereco, "/wait?v=$versao", Digital(p.digital), p.chave, ESPERA_NOVIDADE_MS, corpo = null)?.takeIf { it.first == 200 && it.second.has("news") }?.second?.optBoolean("news")
    }

    /** Reports what happened with the tasks. Returns the Mac mini's answer, or 0 without contact. */
    suspend fun contar(fatos: JSONObject): Int = comPar { p -> pedir(p.endereco, "/events", Digital(p.digital), p.chave, ESPERA_PAREAR_MS) { fatos } }?.first ?: 0

    private fun JSONObject?.emMapa(): Map<String, Any?> = this?.keys()?.asSequence()?.associateWith { k -> opt(k).let { v -> if (v is JSONArray) (0 until v.length()).map(v::opt) else v } }.orEmpty()

    /** The router may change the computer's address: if it does not answer at the old one, search again. The certificate stays the same. */
    private suspend fun comPar(pedido: suspend (Par) -> Pair<Int, JSONObject>?): Pair<Int, JSONObject>? {
        val p = ler() ?: return null
        pedido(p)?.let { return it }
        val novo = procurar()?.takeIf { it != p.endereco } ?: return null
        return pedido(p.copy(endereco = novo))?.also { if (ler() == p) gravar(p.copy(endereco = novo)) }
    }

    /** Checks the certificate's fingerprint. Without an [esperada], only notes the one it saw. */
    private class Digital(val esperada: String?) : X509TrustManager {
        var vista: String? = null
        override fun checkClientTrusted(c: Array<X509Certificate>, a: String) = throw CertificateException()
        override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {
            vista = MessageDigest.getInstance("SHA-256").digest(c[0].encoded).hex()
            if (esperada != null && vista != esperada) throw CertificateException("não é o computador pareado")
        }
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    /** Null when it could not talk to the computer. The [corpo] is only built after seeing the certificate. */
    private suspend fun pedir(onde: String, caminho: String, digital: Digital, chave: String?, espera: Int, maior: Int = MAIOR_RESPOSTA, corpo: (() -> JSONObject)?): Pair<Int, JSONObject>? {
        // The connection goes to the checked number, not to the name: it cannot point elsewhere between the check and the use.
        val numero = localizar(onde) ?: return null
        return ligar(numero, caminho, digital, chave, espera, corpo, maior)
    }

    private suspend fun ligar(numero: String, caminho: String, digital: Digital, chave: String?, espera: Int, corpo: (() -> JSONObject)?, maior: Int): Pair<Int, JSONObject>? = suspendCancellableCoroutine { c ->
        val con = URL("https://$numero$caminho").openConnection(Proxy.NO_PROXY) as HttpsURLConnection
        // A tap on the face cancels the question at once: closing the connection frees the waiting thread.
        c.invokeOnCancellation { thread { con.disconnect() } }
        thread(name = "casa") {
            val r = try {
                con.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(digital), null) }.socketFactory
                // The name does not matter: the fingerprint proves it is the right computer.
                con.setHostnameVerifier { _, _ -> true }
                con.connectTimeout = LIGAR_MS
                con.readTimeout = espera
                con.instanceFollowRedirects = false
                // Android's default reveals the phone model and system version.
                con.setRequestProperty("User-Agent", "Milo")
                chave?.let { con.setRequestProperty("Authorization", "Bearer $it") }
                if (corpo != null) { con.requestMethod = "POST"; con.doOutput = true; con.setRequestProperty("Content-Type", "application/json") }
                con.connect()
                if (corpo != null) con.outputStream.use { it.write(corpo().toString().toByteArray()) }
                val estado = con.responseCode
                val texto = (if (estado < 400) con.inputStream else con.errorStream)?.use { it.readNBytesAte(maior) }.orEmpty()
                estado to (try { JSONObject(texto) } catch (_: JSONException) { JSONObject() })
            } catch (_: IOException) { null } finally { con.disconnect() }
            if (c.isActive) c.resume(r)
        }
    }

    /** "number:port" on the local network, or null. If the name points to several places, all must be at home. */
    internal suspend fun localizar(onde: String): String? = runInterruptible(Dispatchers.IO) {
        val porta = onde.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65_535 }
        try {
            val todos = resolver(onde.substringBeforeLast(':'))
            val casa = todos.isNotEmpty() && todos.all { it.isSiteLocalAddress || it.isLinkLocalAddress || it.isLoopbackAddress }
            if (casa && porta != null) todos.firstOrNull { it is Inet4Address }?.let { "${it.hostAddress}:$porta" } else null
        } catch (_: IOException) { null }
    }

    companion object {
        const val PORTA = 8765
        private const val LIGAR_MS = 3_000
        private const val ESPERA_PAREAR_MS = 10_000
        private const val ESPERA_NOVIDADE_MS = 65_000 // the Mac mini answers within 50 s
        private const val ESPERA_RESPOSTA_MS = 75_000
        private const val MAIOR_PERGUNTA = 300
        private const val VOLTAS = 5
        private const val ACORDADO_MS = 5 * 60_000L
        private const val PAUSA_MS = 60_000L
        private const val MAIOR_RESPOSTA = 64 * 1024
        private const val MAIOR_AGENDA = 1024 * 1024

        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
        private fun prova(codigo: String, papel: String, digital: String) =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(codigo.filter(Char::isDigit).toByteArray(), "HmacSHA256")) }.doFinal("$papel|$digital".toByteArray()).hex()

        private fun java.io.InputStream.readNBytesAte(n: Int): String {
            val b = ByteArray(n); var i = 0
            while (i < n) { val l = read(b, i, n - i); if (l < 0) break; i += l }
            return String(b, 0, i)
        }
    }
}

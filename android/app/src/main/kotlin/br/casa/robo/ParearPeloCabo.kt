package br.casa.robo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The link to the home computer, a single one for the whole app: the screen and the cable use the same. The pairing survives updates. */
class LigacaoDaCasa private constructor(c: Context) {
    private val g = c.getSharedPreferences("casa", Context.MODE_PRIVATE)
    private val _endereco = MutableStateFlow(g.getString("endereco", null))
    /** Where the paired computer is, for Settings. */
    val endereco = _endereco.asStateFlow()
    val casa = CasaNaRede(
        ler = { g.getString("chave", null)?.let { Par(g.getString("endereco", "")!!, g.getString("digital", "")!!, it) } },
        gravar = { p ->
            g.edit().clear().apply { if (p != null) putString("endereco", p.endereco).putString("digital", p.digital).putString("chave", p.chave) }.apply()
            _endereco.value = p?.endereco
        },
        procurar = { procurarCasa(c) },
    )

    companion object {
        private var unica: LigacaoDaCasa? = null
        fun de(c: Context) = synchronized(this) { unica ?: LigacaoDaCasa(c.applicationContext).also { unica = it } }
    }
}

/**
 * What can be done over the cable, with nobody typing on the phone. The manifest requires the DUMP permission, which Android gives to adb and never
 * to an ordinary app. The pairing checks are the same as in Settings: local network, single-use code and certificate fingerprint.
 *
 * adb shell am broadcast -n br.casa.robo/.ParearPeloCabo --es endereco 192.168.0.10 --es codigo 12345678
 * adb shell "am broadcast -n br.casa.robo/.ParearPeloCabo --es pergunta 'set a timer for five minutes'"
 * adb shell am broadcast -n br.casa.robo/.ParearPeloCabo --ez lista true
 * adb shell am broadcast -n br.casa.robo/.ParearPeloCabo --ez manha true
 * adb shell am broadcast -n br.casa.robo/.ParearPeloCabo --es rotina BASE64      (the JSON is described in RotinaPeloCabo.kt)
 * adb shell am broadcast -n br.casa.robo/.ParearPeloCabo --es apagar_rotina ID
 * adb shell "am broadcast -n br.casa.robo/.ParearPeloCabo --es lembrete 'take out the trash tomorrow at 7 am'"
 *
 * The question takes the same path as a heard sentence: Milo answers aloud, and timers and tasks are real.
 * Without extras, it only reports how the link is.
 */
class ParearPeloCabo : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val casa = LigacaoDaCasa.de(c).casa
        val espera: PendingResult? = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            val r = try { withTimeoutOrNull(LIMITE_MS) { responder(casa, i) } ?: "DEMOROU" } catch (e: Exception) { Log.w("MiloCasa", "cabo", e); "ERRO ${e.javaClass.simpleName}" }
            if (i.hasExtra("codigo")) Aparelho(c).registrar("pareamento pelo cabo: ${r.substringBefore(' ')}")
            // This is what adb shows in "data=".
            espera?.run { resultCode = 1; resultData = r; finish() }
        }
    }

    companion object {
        // Android ends anything that runs past 60 s.
        private const val LIMITE_MS = 50_000L

        internal suspend fun responder(casa: CasaNaRede, i: Intent): String {
            i.getStringExtra("codigo")?.let { codigo ->
                val p = casa.parear(codigo, i.getStringExtra("endereco").orEmpty())
                return if (p == Pareamento.CERTO) "CERTO " + casa.conferir().name else p.name
            }
            val pergunta = i.getStringExtra("pergunta")
            val manha = i.getBooleanExtra("manha", false)
            val guardar = listOf("rotina", "apagar_rotina", "lembrete").map(i::getStringExtra)
            if (pergunta == null && !manha && guardar.all { it == null } && !i.getBooleanExtra("lista", false)) return casa.conferir().name
            val r = CompletableDeferred<String>()
            withContext(Dispatchers.Main) {
                val tela = RostoActivity.aberta?.get()?.takeIf { !it.isFinishing }
                if (tela == null) r.complete("APP_FECHADO")
                else if (guardar.any { it != null }) r.complete(tela.guardarPeloCabo(guardar[0], guardar[1], guardar[2]))
                else if (manha) r.complete(tela.manhaPeloCabo())
                else if (pergunta == null) r.complete(tela.listaPeloCabo())
                else tela.ouvirPeloCabo(pergunta) { r.complete(it) }
            }
            return r.await()
        }
    }
}

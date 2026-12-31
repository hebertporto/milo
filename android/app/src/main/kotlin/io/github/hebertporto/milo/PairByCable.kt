package io.github.hebertporto.milo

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
class HomeConnection private constructor(c: Context) {
    private val g = c.getSharedPreferences("home", Context.MODE_PRIVATE)
    private val _address = MutableStateFlow(g.getString("address", null))
    /** Where the paired computer is, for Settings. */
    val address = _address.asStateFlow()
    val home = HomeClient(
        read = { g.getString("key", null)?.let { PairedComputer(g.getString("address", "")!!, g.getString("fingerprint", "")!!, it) } },
        persist = { p ->
            g.edit().clear().apply { if (p != null) putString("address", p.address).putString("fingerprint", p.fingerprint).putString("key", p.key) }.apply()
            _address.value = p?.address
        },
        locate = { findHome(c) },
    )

    companion object {
        private var only: HomeConnection? = null
        fun from(c: Context) = synchronized(this) { only ?: HomeConnection(c.applicationContext).also { only = it } }
    }
}

/**
 * What can be done over the cable, with nobody typing on the phone. The manifest requires the DUMP permission, which Android gives to adb and never
 * to an ordinary app. The pairing checks are the same as in Settings: local network, single-use code and certificate fingerprint.
 *
 * adb shell am broadcast -n io.github.hebertporto.milo/.PairByCable --es address 192.168.0.10 --es code 12345678
 * adb shell "am broadcast -n io.github.hebertporto.milo/.PairByCable --es question 'set a timer for five minutes'"
 * adb shell am broadcast -n io.github.hebertporto.milo/.PairByCable --ez list true
 * adb shell am broadcast -n io.github.hebertporto.milo/.PairByCable --ez morning true
 * adb shell am broadcast -n io.github.hebertporto.milo/.PairByCable --es routine BASE64      (the JSON is described in RoutineByCable.kt)
 * adb shell am broadcast -n io.github.hebertporto.milo/.PairByCable --es delete_routine ID
 * adb shell "am broadcast -n io.github.hebertporto.milo/.PairByCable --es reminder 'take out the trash tomorrow at 7 am'"
 *
 * The question takes the same path as a heard sentence: Milo answers aloud, and timers and tasks are real.
 * Without extras, it only reports how the link is.
 */
class PairByCable : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val home = HomeConnection.from(c).home
        val waiting: PendingResult? = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            val r = try { withTimeoutOrNull(LIMIT_MS) { answer(home, i) } ?: "TIMED_OUT" } catch (e: Exception) { Log.w("MiloHome", "cable", e); "ERRORR ${e.javaClass.simpleName}" }
            if (i.hasExtra("code")) Device(c).log("pairing by cable: ${r.substringBefore(' ')}")
            // This is what adb shows in "data=".
            waiting?.run { resultCode = 1; resultData = r; finish() }
        }
    }

    companion object {
        // Android ends anything that runs past 60 s.
        private const val LIMIT_MS = 50_000L

        internal suspend fun answer(home: HomeClient, i: Intent): String {
            i.getStringExtra("code")?.let { code ->
                val p = home.pair(code, i.getStringExtra("address").orEmpty())
                return if (p == Pairing.SURE) "PAIRED " + home.check().name else p.name
            }
            val question = i.getStringExtra("question")
            val morning = i.getBooleanExtra("morning", false)
            val store = listOf("routine", "delete_routine", "reminder").map(i::getStringExtra)
            if (question == null && !morning && store.all { it == null } && !i.getBooleanExtra("list", false)) return home.check().name
            val r = CompletableDeferred<String>()
            withContext(Dispatchers.Main) {
                val screen = FaceActivity.opened?.get()?.takeIf { !it.isFinishing }
                if (screen == null) r.complete("APP_CLOSED")
                else if (store.any { it != null }) r.complete(screen.storeByCable(store[0], store[1], store[2]))
                else if (morning) r.complete(screen.morningByCable())
                else if (question == null) r.complete(screen.listByCable())
                else screen.hearByCable(question) { r.complete(it) }
            }
            return r.await()
        }
    }
}

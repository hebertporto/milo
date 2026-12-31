package br.casa.robo.voz

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log

/**
 * Waits for "Hey Milo", "Hi Milo" or "Hello Milo" with the microphone open. "Milo" alone counts only when someone is in front of him: the name comes up in any conversation.
 * The sound is analyzed on the device and discarded: nothing is recorded or sent.
 * Call from the main thread. The speech recognizer may only open the microphone after [parar].
 */
class Chamado(private val context: Context, /** There is a face in view now. Called from another thread. */ private val alguemAVista: () -> Boolean = { false }, private val aoChamarem: (Chamada) -> Unit) {
    /** Numbers to tell a real call from a mistake later. No sound is kept. */
    data class Chamada(val nota: Float, /** The loudest of the last 2 seconds. 0 is the microphone's maximum. */ val volumeDb: Int, /** Foi só o nome, sem "Hey". */ val soONome: Boolean = false)

    private class Escuta(val linha: Thread) { @Volatile var ligada = true }

    private val principal = Handler(Looper.getMainLooper())
    private var atual: Escuta? = null
    /** Without a free microphone, waits before trying again. */
    private var proximaTentativa = 0L

    /** Turns on or off. Repeating the same request does nothing. */
    fun esperar(sim: Boolean) { if (!sim) parar() else if (atual == null && SystemClock.elapsedRealtime() >= proximaTentativa) comecar() }

    /** Returns only with the microphone closed, or after a short limit. */
    fun parar() {
        val e = atual ?: return
        atual = null
        e.ligada = false
        e.linha.join(FECHAR_MS)
        if (e.linha.isAlive) Log.w(TAG, "Hey Milo: o microfone demorou a fechar")
    }

    private fun comecar() {
        lateinit var e: Escuta
        e = Escuta(Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val chamaram = try { ouvir(e) } catch (x: Exception) { Log.w(TAG, "Hey Milo parou: ${x.javaClass.simpleName} ${x.message}"); null }
            principal.post {
                // If it was already stopped or restarted, this result is old.
                if (atual !== e) return@post
                atual = null
                if (chamaram != null) aoChamarem(chamaram) else proximaTentativa = SystemClock.elapsedRealtime() + TENTAR_MS
            }
        }, "hey-milo"))
        atual = e
        e.linha.start()
    }

    /** Null: asked to stop. The microphone is already closed on return. */
    private fun ouvir(e: Escuta): Chamada? = detector(context).let { d -> synchronized(d) { ouvir(e, d) } }

    @SuppressLint("MissingPermission") // The caller checks the permission; without it the microphone just does not open.
    private fun ouvir(e: Escuta, d: Detector): Chamada? {
        if (!e.ligada) return null
        d.recomecar()
        val gatilho = Gatilho()
        val doNome = Gatilho(Gatilho.LIMITE_DO_NOME)
        val minimo = AudioRecord.getMinBufferSize(TAXA, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, TAXA, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimo, TAXA))
        try {
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "microfone não abriu" }
            mic.startRecording()
            val som = ShortArray(Detector.PEDACO)
            val volumes = IntArray(25) { -99 }
            var pedaco = 0
            var gasto = 0L; var voltas = 0; var maior = 0f
            while (e.ligada) {
                var n = 0
                while (n < som.size && e.ligada) {
                    val lidos = mic.read(som, n, som.size - n)
                    check(lidos > 0) { "leitura $lidos" }
                    n += lidos
                }
                if (!e.ligada) return null
                volumes[pedaco++ % volumes.size] = decibeis(som)
                val t = System.nanoTime()
                val nota = d.ouvir(som)
                // With nobody in view, the second network does not even run.
                val nome = if (alguemAVista()) d.doNome() else null
                gasto += System.nanoTime() - t
                maior = maxOf(maior, nota ?: 0f)
                if (gatilho.chamou(nota)) { Log.i(TAG, "Hey Milo: chamaram, nota ${"%.2f".format(nota)}"); return Chamada(nota ?: 0f, volumes.max()) }
                if (doNome.chamou(nome)) { Log.i(TAG, "Milo: chamaram pelo nome, nota ${"%.2f".format(nome)}"); return Chamada(nome ?: 0f, volumes.max(), soONome = true) }
                if (++voltas == POR_MINUTO) {
                    Log.i(TAG, "Hey Milo: %.1f ms a cada 80 ms, maior nota %.2f".format(gasto / 1e6 / voltas, maior))
                    gasto = 0; voltas = 0; maior = 0f
                }
            }
            return null
        } finally {
            runCatching { mic.stop() }
            mic.release()
        }
    }

    private companion object {
        const val TAG = "MiloVoz"
        const val TAXA = 16_000
        const val FECHAR_MS = 400L
        const val TENTAR_MS = 5_000L
        const val POR_MINUTO = 750

        /** Stays in memory: opening the networks for every conversation would delay the listening. */
        private var pronto: Detector? = null

        @Synchronized fun detector(c: Context): Detector = pronto ?: run {
            fun ler(n: String) = c.applicationContext.assets.open(n).use { it.readBytes() }
            Detector(ler("chamado-mel.onnx"), ler("chamado-som.onnx"), ler("chamado-milo.bin"), ler("chamado-nome.bin")).also { pronto = it }
        }
    }
}

internal fun decibeis(som: ShortArray): Int {
    val media = som.sumOf { it.toDouble() * it } / som.size
    return if (media < 1) -99 else (10 * kotlin.math.log10(media / (32768.0 * 32768.0))).toInt()
}

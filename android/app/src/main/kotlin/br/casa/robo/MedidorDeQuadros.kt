package br.casa.robo

import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

@Suppress("DEPRECATION") // defaultDisplay: the alternative only exists from Android 11 on.
/**
 * Measures the real frames and summarizes every 5 seconds.
 * "Lost" counts the times the screen refreshed without a new frame, by the interval between frames.
 * Latency, from the start of the work to delivery, passes 16 ms without any frame being lost.
 * The summary appears in the panel and in the log: adb logcat -s RoboQuadros
 */
class MedidorDeQuadros(private val window: Window) {
    data class Resumo(val porSegundo: Float, val perdidos: Int, val total: Int, val latenciaMediaMs: Float, val latenciaP95Ms: Float)

    var resumo by mutableStateOf<Resumo?>(null)
        private set

    /** How many screen refreshes each frame takes: 1 at 60 frames per second, 2 at 30. */
    @Volatile var passo = 1
        set(v) { if (field != v) { field = v; recomecar = true } }
    @Volatile private var recomecar = false

    private var linha: HandlerThread? = null
    private val duracoes = LongArray(1200)
    private var n = 0
    private var inicio = 0L
    private var anterior = 0L
    private var perdidos = 0
    private val vsync = 1e9f / (window.windowManager.defaultDisplay.refreshRate.takeIf { it > 1f } ?: 60f)

    private val ouvinte = Window.OnFrameMetricsAvailableListener { _, m, _ ->
        val agora = m.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
        // After a pause, starts counting again.
        if (recomecar || n == 0 || agora - inicio > 10_000_000_000L) { inicio = agora; anterior = agora; n = 0; perdidos = 0; recomecar = false }
        perdidos += (((agora - anterior) / vsync).roundToInt() - passo).coerceAtLeast(0)
        anterior = agora
        if (n < duracoes.size) duracoes[n++] = m.getMetric(FrameMetrics.TOTAL_DURATION)
        val passou = agora - inicio
        if (passou >= 5_000_000_000L && n > 1) {
            duracoes.sort(0, n)
            val r = Resumo(
                porSegundo = (n - 1) * 1e9f / passou,
                perdidos = perdidos,
                total = n,
                latenciaMediaMs = duracoes.take(n).average().toFloat() / 1e6f,
                latenciaP95Ms = duracoes[(n * 95 / 100).coerceAtMost(n - 1)] / 1e6f,
            )
            n = 0; perdidos = 0
            resumo = r
            Log.i("RoboQuadros", "fps=%.1f perdidos=%d/%d latencia_media=%.1fms latencia_p95=%.1fms".format(r.porSegundo, r.perdidos, r.total, r.latenciaMediaMs, r.latenciaP95Ms))
        }
    }

    fun ligar() {
        if (linha != null) return
        n = 0
        val t = HandlerThread("medidor").also { it.start() }
        linha = t
        window.addOnFrameMetricsAvailableListener(ouvinte, Handler(t.looper))
    }

    fun desligar() {
        val t = linha ?: return
        window.removeOnFrameMetricsAvailableListener(ouvinte)
        t.quitSafely()
        linha = null
    }
}

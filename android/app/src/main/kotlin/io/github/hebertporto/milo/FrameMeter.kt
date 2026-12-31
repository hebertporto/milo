package io.github.hebertporto.milo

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
 * The summary appears in the panel and in the log: adb logcat -s MiloFrames
 */
class FrameMeter(private val window: Window) {
    data class Summary(val perSecond: Float, val lost: Int, val total: Int, val averageLatencyMs: Float, val latencyP95Ms: Float)

    var summary by mutableStateOf<Summary?>(null)
        private set

    /** How many screen refreshes each frame takes: 1 at 60 frames per second, 2 at 30. */
    @Volatile var step = 1
        set(v) { if (field != v) { field = v; restart = true } }
    @Volatile private var restart = false

    private var line: HandlerThread? = null
    private val durations = LongArray(1200)
    private var n = 0
    private var start = 0L
    private var previous = 0L
    private var lost = 0
    private val vsync = 1e9f / (window.windowManager.defaultDisplay.refreshRate.takeIf { it > 1f } ?: 60f)

    private val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
        val now = m.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
        // After a pause, starts counting again.
        if (restart || n == 0 || now - start > 10_000_000_000L) { start = now; previous = now; n = 0; lost = 0; restart = false }
        lost += (((now - previous) / vsync).roundToInt() - step).coerceAtLeast(0)
        previous = now
        if (n < durations.size) durations[n++] = m.getMetric(FrameMetrics.TOTAL_DURATION)
        val passed = now - start
        if (passed >= 5_000_000_000L && n > 1) {
            durations.sort(0, n)
            val r = Summary(
                perSecond = (n - 1) * 1e9f / passed,
                lost = lost,
                total = n,
                averageLatencyMs = durations.take(n).average().toFloat() / 1e6f,
                latencyP95Ms = durations[(n * 95 / 100).coerceAtMost(n - 1)] / 1e6f,
            )
            n = 0; lost = 0
            summary = r
            Log.i("MiloFrames", "fps=%.1f dropped=%d/%d latency_mean=%.1fms latency_p95=%.1fms".format(r.perSecond, r.lost, r.total, r.averageLatencyMs, r.latencyP95Ms))
        }
    }

    fun turnOn() {
        if (line != null) return
        n = 0
        val t = HandlerThread("meter").also { it.start() }
        line = t
        window.addOnFrameMetricsAvailableListener(listener, Handler(t.looper))
    }

    fun turnOff() {
        val t = line ?: return
        window.removeOnFrameMetricsAvailableListener(listener)
        t.quitSafely()
        line = null
    }
}

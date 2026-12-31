package io.github.hebertporto.milo.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import io.github.hebertporto.milo.faces.Attention
import io.github.hebertporto.milo.faces.Comparer
import io.github.hebertporto.milo.faces.Discard
import io.github.hebertporto.milo.faces.Economy
import io.github.hebertporto.milo.faces.GuideState
import io.github.hebertporto.milo.faces.Exposure
import io.github.hebertporto.milo.faces.Filter
import io.github.hebertporto.milo.faces.EnrollmentGuide
import io.github.hebertporto.milo.faces.Place
import io.github.hebertporto.milo.faces.Look
import io.github.hebertporto.milo.faces.Step
import io.github.hebertporto.milo.faces.Person
import io.github.hebertporto.milo.faces.Pose
import io.github.hebertporto.milo.faces.WhoIsHere
import io.github.hebertporto.milo.faces.Recovery
import io.github.hebertporto.milo.faces.CameraFace
import io.github.hebertporto.milo.faces.Sentinel
import io.github.hebertporto.milo.faces.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.hypot

/** What enrollment shows: the progress and a crop of each step, only in memory. */
data class Capture(val guide: GuideState, val crops: Map<Step, Bitmap> = emptyMap(), val signatures: List<FloatArray> = emptyList())

/** Numbers to follow in the panel and in the log: adb logcat -s MiloFaces */
data class Measure(val msFind: Long, val msCompare: Long?, val bestScore: Float?)

/**
 * The front camera. Works on its own low-priority thread, and looks only a few times per second:
 * the animation has priority, and the phone heats up less.
 * [watch], [prepareEnrollment], [enroll] and [stop] are called on the main thread.
 */
class Watcher(
    private val context: Context,
    private val owner: LifecycleOwner,
    /** Where the eyes should point, or null with nobody there. Called on the watcher's thread, a few times per second. */
    private val onLook: (Look?) -> Unit = {},
    /** Rebuilding the camera was not enough. Called on the main thread, again every 5 minutes while there is no image. */
    private val onGiveUp: () -> Unit = {},
) {
    private sealed interface Mode
    private data object Idle : Mode
    private class Recognize(@Volatile var family: List<Person>, @Volatile var slowly: Boolean) : Mode
    private class Enroll(val guide: EnrollmentGuide, val screen: PreviewView) : Mode { val crops = mutableMapOf<Step, Bitmap>(); @Volatile var skip = false }

    private val line = Executors.newSingleThreadExecutor { r -> Thread(r, "watcher") }
    @Volatile private var mode: Mode = Idle
    private var provider: ProcessCameraProvider? = null
    private var request = 0

    // To notice the camera died: it does not warn, it just stops sending images.
    private val recovery = Recovery()
    private var turnedOnAt = 0L
    private var didNotOpen = false
    @Volatile private var lastImage = 0L

    // Lives between one use of the camera and the next, so opening the settings does not look like a new arrival.
    private val sentinel = Sentinel(::notePassage)
    private var retina: Retina? = null
    private val attention = Attention()
    private var lastFarSearch = 0L
    private var smallestSeen = 0f
    private var sawAt = 0L
    private var touchedAt = 0L
    private var lastLook: Look? = null
    private var lastLog = 0L
    private var lastDiscard = 0L
    private var imageWidth = 0
    @Volatile private var exposureMs = 0f
    @Volatile private var iso = 0
    @Volatile private var tuner: Tuner? = null
    @Volatile private var saver: Saver? = null

    private val _who = MutableStateFlow(WhoIsHere())
    val who: StateFlow<WhoIsHere> = _who
    private val _capture = MutableStateFlow(Capture(GuideState(Step.FRONT)))
    val capture: StateFlow<Capture> = _capture
    private val _measure = MutableStateFlow<Measure?>(null)
    val measure: StateFlow<Measure?> = _measure
    private val _failure = MutableStateFlow<String?>(null)
    val failure: StateFlow<String?> = _failure

    /** Called every few seconds while the camera should be on: this is where he notices he went blind. */
    fun watch(family: List<Person>, slowly: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val m = mode as? Recognize
        if (m != null) {
            m.slowly = slowly
            if (m.family !== family) { m.family = family; line.execute { sentinel.forgetFaces() } }
            if (lastImage > turnedOnAt) recovery.seeing(now)
            if (now - maxOf(turnedOnAt, lastImage) < NO_IMAGE_MS) return
        } else if (!didNotOpen) return turnOn(Recognize(family, slowly))

        val action = recovery.blind(now)
        if (action == Recovery.Action.WAIT) return
        val reason = if (m == null) "did not open" else "no image for ${(now - maxOf(turnedOnAt, lastImage)) / 1_000} s"
        Log.w(TAG, "camera $reason; attempt ${recovery.attempts}: $action")
        line.execute { record("camera.csv", "time;reason;attempt;action", "${nowText()};$reason;${recovery.attempts};$action") }
        if (action == Recovery.Action.GIVE_UP) onGiveUp()
        turnOn(Recognize(family, slowly), redo = true)
        _failure.value = "The camera stopped. Trying again"
    }

    fun prepareEnrollment() { stop(); _capture.value = Capture(GuideState(Step.FRONT)) }

    fun enroll(screen: PreviewView) {
        turnOn(Enroll(EnrollmentGuide(), screen), redo = didNotOpen)
    }

    fun skipStep() { (mode as? Enroll)?.skip = true }

    fun stop() {
        if (mode === Idle) return
        mode = Idle
        request++
        provider?.unbindAll()
        _who.value = WhoIsHere()
        _measure.value = null
        line.execute { sentinel.forgetFaces(); lastLook = null; onLook(null) }
    }

    fun shutdown() { stop(); line.shutdown() }

    /** With [redo], throws the whole CameraX away: after the service crashes, it keeps an empty camera list. */
    private fun turnOn(newOne: Mode, redo: Boolean = false) {
        mode = newOne
        didNotOpen = false
        turnedOnAt = SystemClock.elapsedRealtime()
        if (redo) discardProvider()
        // Without names: proves the saved faces loaded, for example after updating the app.
        if (newOne is Recognize) Log.i(TAG, "family: ${newOne.family.size} people, signatures=${newOne.family.map { it.signatures.size }}")
        tuner = null
        saver = null
        exposureMs = 0f
        _failure.value = null
        _who.value = WhoIsHere()
        val my = ++request
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (my != request) return@addListener
            try {
                val p = future.get().also { provider = it }
                p.unbindAll()
                clamp(p, newOne)
            } catch (e: Exception) {
                Log.e(TAG, "the camera did not open", e)
                _failure.value = "The camera did not open"
                didNotOpen = true
                // Tries again on the next round, instead of assuming it is on.
                mode = Idle
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** The library marks shutdown as test-only, but it is the only way to start over without killing the app. */
    @SuppressLint("VisibleForTests")
    private fun discardProvider() {
        try { provider?.shutdownAsync() } catch (e: Exception) { Log.w(TAG, "CameraX did not shut down properly", e) }
        provider = null
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun clamp(p: ProcessCameraProvider, m: Mode) {
        val frontal = CameraSelector.DEFAULT_FRONT_CAMERA
        val builder = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setResolutionSelector(
                ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    // At 2560 x 1920 it saw farther, but the S9+ went from 33 to 38 °C in 13 minutes with nobody in front.
                    .setResolutionStrategy(ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build(),
            )
        var bands = emptyList<Pair<Int, Int>>()
        if (m is Recognize) {
            // People come in walking. At 30 per second, each photo lasts at most 1/30 s and blurs less;
            // with fewer images per second, the camera would lengthen the photo in the dark.
            bands = Camera2CameraInfo.from(p.getCameraInfo(frontal)).getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.map { it.lower to it.upper }.orEmpty()
            Log.i(TAG, "images per second: offers=$bands full=${Economy.full(bands)} saving=${Economy.saved(bands)}")
            Economy.full(bands)?.let { Range(it.first, it.second) }?.let {
                Camera2Interop.Extender(builder).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
            }
            Camera2Interop.Extender(builder).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, t: TotalCaptureResult) {
                    exposureMs = (t.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return) / 1e6f
                    iso = t.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
                }
            })
        }
        val parsing = builder.build().also { it.setAnalyzer(line) { image -> look(image, m) } }
        if (m is Enroll) {
            val preview = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()).build()
            preview.surfaceProvider = m.screen.surfaceProvider
            p.bindToLifecycle(owner, frontal, preview, parsing)
        } else {
            val c = p.bindToLifecycle(owner, frontal, parsing)
            tuner = tunerFor(c)
            // Both send options to the camera, and one's would erase the other's.
            if (tuner == null) saver = saverFor(c, bands)
        }
    }

    /** Applies the [Economy] to the camera. */
    @OptIn(ExperimentalCamera2Interop::class)
    private inner class Saver(private val control: Camera2CameraControl, private val full: Pair<Int, Int>, private val saved: Pair<Int, Int>) {
        private val economy = Economy()
        private var isSaving = false

        fun check(hasFace: Boolean, now: Long) {
            val wants = economy.save(hasFace, now)
            if (wants == isSaving) return
            isSaving = wants
            val f = if (wants) saved else full
            control.setCaptureRequestOptions(CaptureRequestOptions.Builder().setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(f.first, f.second)).build())
            Log.i(TAG, "camera at ${f.first}-${f.second} images per second")
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun saverFor(c: Camera, bands: List<Pair<Int, Int>>): Saver? {
        return Saver(Camera2CameraControl.from(c.cameraControl), Economy.full(bands) ?: return null, Economy.saved(bands) ?: return null)
    }

    /** Applies the [Exposure] to the camera. Null on cameras that accept no manual setting: there, automatic stands. */
    @OptIn(ExperimentalCamera2Interop::class)
    private inner class Tuner(private val control: Camera2CameraControl, private val exposure: Exposure) {
        private var on = false
        private var changedAt = SystemClock.elapsedRealtime()

        fun check(average: Float, now: Long) {
            // Waits for the previous change to show in the image. At first, waits for the automatic mode to settle.
            if (now - changedAt < (if (on) 400 else 1_500) || exposureMs == 0f) return
            val a = (if (on) exposure.correct(average) else exposure.begin((exposureMs * 1e6f).toLong(), iso)) ?: return
            on = true
            changedAt = now
            control.setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, a.timeNs)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, a.iso)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(a.timeNs, 33_333_333L)).build(),
            )
            Log.i(TAG, "exposure: brightness=${average.toInt()} goes to ${a.timeNs / 1e6} ms iso ${a.iso}")
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun tunerFor(c: Camera): Tuner? {
        val info = Camera2CameraInfo.from(c.cameraInfo)
        val manual = info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
        val isos = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val durations = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        Log.i(TAG, "manual setting=$manual iso=$isos time=$durations")
        if (!manual || isos == null || durations == null) return null
        return Tuner(Camera2CameraControl.from(c.cameraControl), Exposure(isos.lower, isos.upper, durations.lower, durations.upper))
    }

    /** On the watcher's thread. While the image is not closed, the camera delivers no other: the pause at the end sets the pace. */
    private fun look(image: ImageProxy, m: Mode) {
        var pause = 0L
        val startedMs = SystemClock.elapsedRealtime()
        try {
            if (mode !== m) return
            lastImage = startedMs
            Process.setThreadPriority(if (m is Enroll) Process.THREAD_PRIORITY_DEFAULT else Process.THREAD_PRIORITY_BACKGROUND)
            val r = retina ?: openRetina().also { retina = it }
            val plan = image.planes[0]
            val rgba = Mat(image.height, image.width, CvType.CV_8UC4, plan.buffer, plan.rowStride.toLong())
            try {
                val i = Image(rgba, image.imageInfo.rotationDegrees)
                when (m) {
                    is Recognize -> pause = recognize(r, i, m)
                    is Enroll -> enroll(r, i, m)
                    Idle -> Unit
                }
            } finally { rgba.release() }
            _failure.value = null
        } catch (e: Exception) {
            Log.e(TAG, "failed to look", e)
            _failure.value = "Face recognition stopped"
            pause = 2_000
        } finally {
            // Sleeps in short pieces, so enrollment opens without waiting.
            while (mode === m && SystemClock.elapsedRealtime() - startedMs < pause) SystemClock.sleep(40)
            image.close()
        }
    }

    private fun recognize(r: Retina, img: Image, m: Recognize): Long {
        val now = SystemClock.elapsedRealtime()
        imageWidth = img.width
        val width = img.width.toFloat()
        // To follow someone already near, the small copy is enough. Every second it also looks for people far away.
        val near = lastLook != null && smallestSeen > CLOSE_ENOUGH && now - lastFarSearch < 1_000
        if (!near) lastFarSearch = now
        val found = r.find(img, if (near) NEAR_SIDE else FAR_SIDE)
        smallestSeen = found.minOfOrNull { it.width / width } ?: 0f
        saver?.check(found.isNotEmpty(), now)
        tuner?.check(r.brightness(img, found.firstOrNull()), now)
        val msFind = SystemClock.elapsedRealtime() - now
        val places = found.map { Place((it.x + it.width / 2) / width, (it.y + it.height / 2) / width, it.width / width) }
        val tracks = sentinel.track(places, now)
        // Before comparing: the eyes do not wait for recognition.
        lookAt(attention.choose(tracks.zip(places), now)?.let { Look.toward(it, img.height / width) }, now, m)
        var msCompare: Long? = null
        var score: Float? = null
        var missing = false
        var photo = ""
        for ((a, t) in found.zip(tracks)) {
            if (t.completion == null) missing = true
            t.seen(a.certainty)
            if (!sentinel.needsComparison(t, now)) continue
            Filter.byPlace(a.width, a.pose.rotation)?.let { discard(t, it, a, null); continue }
            val c = r.crop(img, a)
            val bad = Filter.byPhoto(c.light, c.sharpness)
            if (bad != null) discard(t, bad, a, c) else {
                val before = SystemClock.elapsedRealtime()
                val guess = Comparer.compare(r.sign(c), m.family)
                msCompare = (msCompare ?: 0) + SystemClock.elapsedRealtime() - before
                if (guess.score > (score ?: -2f)) photo = " turn=%.2f climb=%.2f light=%.0f sharpness=%.0f".format(Locale.ROOT, a.pose.rotation, a.pose.climb, c.light, c.sharpness)
                score = maxOf(score ?: -1f, guess.score)
                sentinel.vote(t, guess, now)
            }
            c.image.release()
        }
        val who = sentinel.complete(now)
        if (mode !== m) return 0
        _who.value = who
        _measure.value = Measure(msFind, msCompare ?: _measure.value?.msCompare, score ?: _measure.value?.bestScore?.takeIf { found.isNotEmpty() })
        if (score != null || now - lastLog > 30_000) {
            lastLog = now
            Log.i(TAG, "faces=${who.faces} recognized=${who.people.size} strangers=${who.unknown} doubt=${who.inDoubt} score=${score ?: "-"}$photo width=${found.firstOrNull()?.width?.toInt() ?: 0}px find=${msFind}ms compare=${msCompare ?: "-"}ms image=${img.width}x${img.height} exposure=${exposureMs}ms iso=$iso")
        }
        val rhythm = when { found.isEmpty() -> 700L; missing -> 130L; now - touchedAt < 3_000 -> 150L; else -> 350L }
        return if (m.slowly) rhythm * 2 else rhythm
    }

    /** Always counts, and writes to the log at most once a second. */
    private fun discard(t: Track, reason: Discard, a: Found, c: Crop?) {
        t.discard(reason)
        val now = SystemClock.elapsedRealtime()
        if (now - lastDiscard < 1_000) return
        lastDiscard = now
        Log.i(TAG, "did not compare: $reason width=${a.width.toInt()}px turn=%.2f light=${c?.light?.toInt() ?: "-"} sharpness=${c?.sharpness?.toInt() ?: "-"} certainty=%.2f iso=$iso".format(Locale.ROOT, a.pose.rotation, a.certainty))
    }

    private fun lookAt(o: Look?, now: Long, m: Recognize) {
        if (mode !== m) return
        if (o == null) {
            // A frame without a face is common. Gives up only after a moment, looking at where the person was.
            if (lastLook != null && now - sawAt > 1_500) { lastLook = null; onLook(null) }
            return
        }
        sawAt = now
        if (lastLook?.let { hypot(it.x - o.x, it.y - o.y) > 0.05f } != false) { touchedAt = now; lastLook = o }
        onLook(o)
    }

    private fun enroll(r: Retina, img: Image, m: Enroll) {
        val now = SystemClock.elapsedRealtime()
        if (m.skip) { m.skip = false; m.guide.skip() }
        if (m.guide.state.ready) return
        val found = r.find(img, NEAR_SIDE)
        val crops = found.map { r.crop(img, it) }
        val widthF = img.width.toFloat(); val heightF = img.height.toFloat()
        // The preview is mirrored, like a real mirror. Turn and position follow what the person sees.
        val seenPeople = found.zip(crops) { a, c ->
            CameraFace(1f - (a.x + a.width / 2) / widthF, (a.y + a.height / 2) / heightF, a.width / widthF, Pose(-a.pose.rotation, a.pose.climb), c.light, c.sharpness)
        }
        val step = m.guide.state.step
        // Finds come from largest to smallest, and the guide only accepts when the largest is alone.
        val e = m.guide.look(seenPeople, now) { r.sign(crops[0]) }
        if (e.confirmed && step !in m.crops) {
            val rgba = Mat()
            Imgproc.cvtColor(crops[0].image, rgba, Imgproc.COLOR_BGR2RGBA)
            Core.flip(rgba, rgba, 1)
            m.crops[step] = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(rgba, it) }
            rgba.release()
            Log.i(TAG, "step $step captured: ${seenPeople[0].pose} light=${seenPeople[0].light} sharpness=${seenPeople[0].sharpness} width=${seenPeople[0].width}")
        }
        crops.forEach { it.image.release() }
        if (mode === m) _capture.value = Capture(e, m.crops.toMap(), if (e.ready) m.guide.signatures else emptyList())
    }

    /**
     * One line per face that passed, without a name, to measure from how far and how fast he recognizes:
     * adb shell cat /sdcard/Android/data/io.github.hebertporto.milo/files/passes.csv
     */
    private fun notePassage(t: Track) {
        if (imageWidth == 0) return
        fun px(l: Float?) = l?.let { (it * imageWidth).toInt().toString() } ?: ""
        val line = "%s;%d;%s;%s;%s;%s;%d;%.2f;%.1f;%d;%d;%s;%.2f".format(
            Locale.ROOT, nowText(), t.vanishedAt - t.appearedAt, px(t.initialWidth), px(t.maxWidth),
            t.recognizedAt?.let { it - t.appearedAt } ?: "", px(t.widthWhenRecognized), t.comparisons, t.maxScore, exposureMs, iso, imageWidth,
            t.discards.entries.joinToString(" ") { "${it.key}=${it.value}" }, t.faceCertainty,
        )
        Log.i(TAG, "pass $line")
        record("passes.csv", "time;lasted_ms;px_start;px_max;recognized_in_ms;px_when_recognized;comparisons;max_score;exposure_ms;iso;image_width;not_compared;face_certainty", line)
    }

    /** Always with seconds: toString omits them when they are zero. */
    private fun nowText(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT))

    private fun record(name: String, header: String, line: String) {
        try {
            val file = File(context.getExternalFilesDir(null) ?: return, name)
            // Starts another when it fills up or the columns change, and keeps the previous one.
            if (file.length() > 1_000_000 || (file.exists() && file.useLines { it.firstOrNull() } != header)) file.renameTo(File(file.parentFile, "previous-$name"))
            if (!file.exists()) file.writeText(header + "\n")
            file.appendText(line + "\n")
        } catch (e: IOException) { Log.w(TAG, "could not write to $name", e) }
    }

    private fun openRetina(): Retina {
        check(OpenCVLoader.initLocal()) { "OpenCV did not open" }
        return Retina(copy("yunet.onnx"), copy("sface.onnx"))
    }

    /** OpenCV only opens models from a file. Copies once per app version. */
    private fun copy(name: String): String {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val destination = File(context.codeCacheDir, "$version-$name")
        if (!destination.exists()) {
            context.codeCacheDir.listFiles()?.filter { it.name.endsWith("-$name") }?.forEach { it.delete() }
            val partial = File(context.codeCacheDir, "$name.partial")
            context.assets.open(name).use { from -> partial.outputStream().use { from.copyTo(it) } }
            check(partial.renameTo(destination)) { "could not copy $name" }
        }
        return destination.path
    }

    private companion object {
        const val TAG = "MiloFaces"
        /** The pause between two images never exceeds 2 s. This is well above the time to open the camera. */
        const val NO_IMAGE_MS = 12_000L
        /** Longest side of the copy that is searched. From afar, the face needs more pixels. */
        const val FAR_SIDE = 480
        const val NEAR_SIDE = 320
        /** Face width, as a fraction of the image, from which the small copy is enough. */
        const val CLOSE_ENOUGH = 0.08f
    }
}

package io.github.hebertporto.milo

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.hebertporto.milo.camera.Measure
import io.github.hebertporto.milo.camera.Watcher
import io.github.hebertporto.milo.conversation.RoutineConductor
import io.github.hebertporto.milo.conversation.Conversation
import io.github.hebertporto.milo.conversation.HomeDay
import io.github.hebertporto.milo.conversation.DayPanel
import io.github.hebertporto.milo.conversation.RoutineBoard
import io.github.hebertporto.milo.conversation.Answer
import io.github.hebertporto.milo.conversation.Routine
import io.github.hebertporto.milo.conversation.Gesture
import io.github.hebertporto.milo.conversation.TimeToSpeak
import io.github.hebertporto.milo.conversation.Seen
import io.github.hebertporto.milo.conversation.Rhythm
import io.github.hebertporto.milo.conversation.FileStore
import io.github.hebertporto.milo.conversation.TaskList
import io.github.hebertporto.milo.conversation.Tone
import io.github.hebertporto.milo.eyes.Mood
import io.github.hebertporto.milo.eyes.Face
import io.github.hebertporto.milo.faces.Role
import io.github.hebertporto.milo.faces.Person
import io.github.hebertporto.milo.faces.WhoIsHere
import io.github.hebertporto.milo.voice.Wake
import io.github.hebertporto.milo.voice.AndroidSpeech
import io.github.hebertporto.milo.voice.Milo
import io.github.hebertporto.milo.voice.AndroidEar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.lang.ref.WeakReference
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** What the panel shows about the phone. */
data class Situation(val care: Care, val temperature: Float, val charge: Int, val pluggedIn: Boolean, val homeScreen: Boolean, /** Plugged in and losing charge. */ val losingCharge: Boolean = false)

enum class Screen { FACE, SETTINGS, ENROLLMENT, ROUTINES, ROUTINE }

class FaceActivity : ComponentActivity() {
    private val face = Face(initial = Mood.ASLEEP)
    private val caretaker = Caretaker()
    private lateinit var device: Device
    private lateinit var homeScreen: HomeScreen
    private lateinit var meter: FrameMeter
    private var situation by mutableStateOf<Situation?>(null)
    private var asleep = true
    private lateinit var speech: AndroidSpeech
    private lateinit var milo: Milo
    private lateinit var conversation: Conversation
    private lateinit var touched: Wake
    private var heyMilo by mutableStateOf(true)
    private lateinit var routines: RoutineConductor
    private lateinit var day: HomeDay
    private lateinit var mail: DayMail
    private var dayPanel by mutableStateOf(DayPanel())
    private var frames by mutableStateOf(emptyList<RoutineBoard>())
    /** The routine open in Settings. Null when it is new. */
    private var editing by mutableStateOf<Routine?>(null)
    private val requestMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { left ->
        if (left) milo.tap() else milo.notifyNoMicrophone()
    }

    private lateinit var family: Family
    private lateinit var vault: Vault
    private lateinit var watcher: Watcher
    private var screen by mutableStateOf(Screen.FACE)
    /** Who is being enrolled again. Null when it is someone new. */
    private var redoing by mutableStateOf<Person?>(null)
    private val seeing = MutableStateFlow<String?>(null)
    private var lastInteraction = 0L
    private var afterPermission: ((Boolean) -> Unit)? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { yes -> afterPermission?.invoke(yes); afterPermission = null }

    /** Who the camera sees now. The voice and the tasks ask here. */
    val who get() = watcher.who

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // As the home screen, Android opens the app in another task. Only one face at a time.
        opened?.get()?.takeIf { it !== this && !it.isFinishing }?.finishAndRemoveTask()
        opened = WeakReference(this)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Only applies while the app is in front. Changes no phone setting.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The side buttons change his voice volume, not the ringer.
        volumeControlStream = AudioManager.STREAM_MUSIC
        device = Device(applicationContext)
        // He always opens asleep and wakes right after: without this line, opening twice looks like waking twice.
        device.log("app opened: version ${packageManager.getPackageInfo(packageName, 0).versionName}, process ${android.os.Process.myPid()}")
        homeScreen = HomeScreen(this)
        meter = FrameMeter(window)
        speech = AndroidSpeech(applicationContext, onMeasure = device::log)
        routines = RoutineConductor(FileStore(File(filesDir, "routines.txt")), log = device::log, greet = { id, moment -> timeToSpeak.greet(id, moment) })
        day = HomeDay(FileStore(File(filesDir, "day.txt")), log = device::log)
        mail = DayMail(home, day, File(filesDir, "calendar.json"), device::log)
        conversation = Conversation(TaskList(FileStore(File(filesDir, "tasks.txt"))), routines = routines, hasAssistant = { home.pairing != null }, system = { device.system(losingCharge = charge.falling) }, withStranger = { watcher.who.value.unknown > 0 }, day = day)
        milo = Milo(
            lifecycleScope, face, conversation, AndroidEar(applicationContext, onMeasure = device::log), speech,
            restMood = { if (asleep) Mood.ASLEEP else Mood.ATTENTIVE }, onInteract = ::tapped, onOccupy = { touched.stop(); lifecycleScope.launch { home.wakeUp() } }, onClose = { device.log("conversation by $it") },
            assistant = home, onSearch = { device.log("home computer: $it") }, onNotify = device::log, someoneInView = { watcher.who.value.faces > 0 },
        )
        touched = Wake(applicationContext, someoneInView = { watcher.who.value.faces > 0 }) { c ->
            if (canWait()) {
                val q = watcher.who.value
                device.log("heard ${if (c.nameOnly) "only Milo" else "Hey Milo"}: score %.2f, sound %d dB, faces in view %d, known %d".format(java.util.Locale.ROOT, c.score, c.volumeDb, q.faces, q.people.size))
                milo.serve()
            }
        }
        heyMilo = liking.getBoolean("hey_milo", true)
        caretaker.wakesAt = liking.getInt("wakes_at", caretaker.wakesAt)
        caretaker.sleepsAt = liking.getInt("sleeps_at", caretaker.sleepsAt)
        Rhythm.entries.find { it.name == liking.getString("how_talkative", null) }?.let(::changeRhythm)
        family = Family(applicationContext)
        vault = Vault(applicationContext)
        watcher = Watcher(
            applicationContext, this,
            onLook = { o -> if (o == null) face.stopFollowing() else face.follow(o.x, o.y) }, onGiveUp = ::restart,
        )
        // The first task trial is created ready when there is only one person. With more people, choose in Settings > Routines.
        if (!liking.getBoolean("morning_test", false)) family.people.value.singleOrNull()?.let {
            routines.save(morningTest(it, LocalDateTime.now(), caretaker.wakesAt.toLocalTime()))
            liking.edit().putBoolean("morning_test", true).apply()
        }
        setContent {
            when (screen) {
                Screen.FACE -> FaceScreen(
                    face, meter, situation, milo.caption, step = { situation?.care?.step ?: 1 },
                    onTap = { device.log("tap on the screen"); tapped() }, onCall = ::call, camera = seeing, onOpenSettings = { goTo(Screen.SETTINGS) },
                    connection = home.connection, timers = timers, frames = frames, onDo = { tapRoutine(it, routines::doneText) }, onStart = { tapRoutine(it, routines::begin) },
                    dayPanel = dayPanel, onTapTask = ::tapTask, onOpenSignal = { tapped(); day.show(it, LocalDateTime.now()); dayPanel = day.panel(LocalDateTime.now()) },
                )
                else -> Settings()
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { receive(watcher.who.value); touched.waitFor(canWait()); delay(400) } }
        }
        lifecycleScope.launch { family.people.collect { adjustCamera() } }
        lifecycleScope.launch { home.connection.collect { device.log("link to the model: $it") } }
        lifecycleScope.launch {
            // When it drops, retries by itself. Paired over the cable in the middle of the wait, checks right away.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val l = home.check()
                    if (l == Connection.ON || l == Connection.NO_MODEL) replaceCalendar()
                    withTimeoutOrNull(if (asleep) CHECK_ASLEEP_MS else if (l == Connection.ON) CHECK_MS else TRY_MS) { home.connection.first { it == Connection.SEARCHING } }
                }
            }
        }
        lifecycleScope.launch {
            // What is saved on the site arrives right away, also with him asleep. The loop above is the fallback.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    home.connection.first { it == Connection.ON || it == Connection.NO_MODEL }
                    val arrived = when (mail.waitFor()) { true -> replaceCalendar(); false -> true; null -> false }
                    if (!arrived) delay(TRY_MS)
                }
            }
        }
        lifecycleScope.launch {
            combine(watcher.who, watcher.measure, watcher.failure, family.people, ::describeCamera).collect { seeing.value = it }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var back = 0
                while (true) {
                    tend(record = back++ % LAPS_PER_NOTE == 1)
                    delay(INTERVAL_MS)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { if (screen == Screen.FACE) milo.checkNotices(listenLater = !asleep); timers.value = conversation.timers(); delay(1_000) } }
        }
    }

    override fun onStart() { super.onStart(); scheduleWakeUp(); if (screen == Screen.FACE) meter.turnOn(); adjustCamera() }
    override fun onResume() { super.onResume(); window.decorView.post(::fullScreen) }
    override fun onStop() {
        meter.turnOff()
        milo.stop()
        touched.stop()
        if (screen != Screen.ENROLLMENT) watcher.stop()
        super.onStop()
    }
    override fun onDestroy() { watcher.shutdown(); speech.close(); super.onDestroy() }
    override fun onUserInteraction() { super.onUserInteraction(); lastInteraction = SystemClock.elapsedRealtime() }

    @Composable
    private fun Settings() {
        val people by family.people.collectAsState()
        // The PIN lasts while the settings are open. Going back to the face locks again.
        var openness by remember { mutableStateOf(false) }
        BackHandler { goTo(when (screen) { Screen.ENROLLMENT, Screen.ROUTINES -> Screen.SETTINGS; Screen.ROUTINE -> Screen.ROUTINES; else -> Screen.FACE }) }
        when {
            !openness -> PinScreen(vault, onOpen = { openness = true }, onLeave = { goTo(Screen.FACE) })
            screen == Screen.ENROLLMENT -> EnrollmentScreen(
                redoing, people, watcher.capture, watcher.failure,
                requestCamera = ::requestCamera, onStart = watcher::prepareEnrollment, onTurnOn = watcher::enroll, onSkip = watcher::skipStep,
                onSave = { family.store(it); goTo(Screen.SETTINGS) },
                onLeave = { goTo(Screen.SETTINGS) }, onStopCamera = watcher::stop,
            )
            screen == Screen.ROUTINES -> {
                var back by remember { mutableStateOf(0) }
                back // Routines and days off live outside Compose: changing the round rereads both.
                RoutinesScreen(
                    routines.routines, routines.dayOff, LocalDate.now(), caretaker.wakesAt.toLocalTime(), caretaker.sleepsAt.toLocalTime(), people, onTest = { routines.save(morningTest(it, LocalDateTime.now(), caretaker.wakesAt.toLocalTime())); back++ },
                    onEdit = { editing = it; goTo(Screen.ROUTINE) }, onChangeDayOff = { routines.changeDayOff(it); back++ },
                    onChangeSleep = { wakes, sleeps -> changeSleep(wakes, sleeps); back++ }, onLeave = { goTo(Screen.SETTINGS) },
                )
            }
            screen == Screen.ROUTINE -> RoutineScreen(
                editing, people, onSave = { routines.save(it); goTo(Screen.ROUTINES) },
                onErase = { editing?.let { routines.erase(it.id) }; goTo(Screen.ROUTINES) }, onLeave = { goTo(Screen.ROUTINES) },
            )
            else -> SettingsScreen(
                people, opensAtBoot = situation?.homeScreen == true, rhythm = rhythm, onChangeRhythm = ::changeRhythm, heyMilo = heyMilo, onChangeHeyMilo = { heyMilo = it; liking.edit().putBoolean("hey_milo", it).apply() }, onOpenRoutines = { goTo(Screen.ROUTINES) },
                onEnroll = { redoing = it; goTo(Screen.ENROLLMENT) }, onErase = { family.erase(it.id) },
                onChangePin = vault::create, onChangeHomeScreen = ::changeHomeScreen, onLeave = { goTo(Screen.FACE) },
                computer = homeConnection.address.collectAsState().value?.substringBeforeLast(':'), onPair = { c, e -> home.pair(c, e) }, onTestComputer = home::reaches, onForgetComputer = home::forget,
            )
        }
    }

    /** Enrollment was opened since the last time on the face. */
    private var enrolled = false

    private fun goTo(t: Screen) {
        if (t == Screen.ENROLLMENT) enrolled = true
        screen = t
        lastInteraction = SystemClock.elapsedRealtime()
        if (t != Screen.FACE) { milo.stop(); touched.stop() }
        // The other screens only redraw when something changes: measuring there confuses the history.
        if (t == Screen.FACE) meter.turnOn() else meter.turnOff()
        if (t == Screen.FACE) {
            tapped()
            // Whoever just enrolled wants to see it work.
            if (enrolled) { enrolled = false; timeToSpeak.forget() }
        }
        adjustBrightness()
        adjustCamera()
    }

    private fun hasCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestCamera(answer: (Boolean) -> Unit) {
        if (hasCamera()) return answer(true)
        afterPermission = answer
        permission.launch(Manifest.permission.CAMERA)
    }

    /** The camera only opens with someone enrolled, the face on screen and the robot awake. */
    private fun adjustCamera() {
        if (screen == Screen.ENROLLMENT) return
        val people = family.people.value
        val can = screen == Screen.FACE && !asleep && people.any { it.signatures.isNotEmpty() } && hasCamera() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (can) watcher.watch(people, slowly = situation?.care?.heat != Heat.NORMAL) else watcher.stop()
    }

    /** Last resort for a camera that does not come back: reopens the app in a clean process. At most once an hour. */
    private fun restart() {
        val now = System.currentTimeMillis()
        if (milo.talking || screen != Screen.FACE || now - liking.getLong("restarted_at", 0L) in 0 until 3_600_000L) return
        // commit, not apply: the process dies right after.
        liking.edit().putLong("restarted_at", now).commit()
        Log.w("MiloFaces", "the camera did not come back; reopening the app")
        startActivity(Intent.makeRestartActivityTask(ComponentName(this, FaceActivity::class.java)))
        Runtime.getRuntime().exit(0)
    }

    private val timeToSpeak by lazy { TimeToSpeak(storage = FileStore(File(filesDir, "hellos.txt"))) { p, others, withStranger, withHello ->
        val isPersonal = others.isEmpty() || !p.adult && others.all { it.adult }
        (if (withStranger) null else day.remember(p.name, isPersonal, withHello, LocalDateTime.now())) ?: conversation.remember(p, others, withStranger, family.people.value.map { it.name }.toSet(), withHello) } }
    private val liking by lazy { getSharedPreferences("preferences", MODE_PRIVATE) }
    private val homeConnection by lazy { HomeConnection.from(this) }
    private val home get() = homeConnection.home
    private val timers = MutableStateFlow(emptyList<LocalDateTime>())

    /** What the cable asks to check, on the main thread. */
    internal fun listByCable() = conversation.summary()
    /** The next morning: in the small hours that is still today. Neither speaks nor changes anything. */
    internal fun morningByCable(now: LocalDateTime = LocalDateTime.now()): String {
        val wakes = caretaker.wakesAt.toLocalTime()
        val morning = if (now.toLocalTime() < wakes) now.toLocalDate() else now.toLocalDate().plusDays(1)
        return "wakes at $wakes, sleeps at ${caretaker.sleepsAt.toLocalTime()} | " + routines.summary(morning) + " | " + this.day.summary(now)
    }
    /** Creates or changes a routine, or notes a reminder, without speaking or turning the screen on. */
    internal fun storeByCable(routine: String?, erase: String?, reminder: String?): String = try {
        when {
            // Someone may have this same routine open in Settings, and saving it later would erase this.
            screen == Screen.ROUTINES || screen == Screen.ROUTINE -> "SETTINGS_OPEN"
            routine != null -> readCableRoutine(routine, routines.routines, family.people.value.map { it.id to it.name }).let { routines.save(it); "SAVED ${it.id} | " + morningByCable() }
            erase != null -> if (routines.routines.none { it.id == erase }) "NOTHING_CHANGED: there is no routine with this id" else { routines.erase(erase); "DELETED | " + morningByCable() }
            else -> conversation.noteSilent(reminder.orEmpty())?.let { "NOTED: $it" } ?: "NOTHING_CHANGED: say what it is and when"
        }
    } catch (e: IllegalArgumentException) { "NOTHING_CHANGED: ${e.message}" } catch (e: org.json.JSONException) { "NOTHING_CHANGED: ${e.message}" } catch (e: java.time.DateTimeException) { "NOTHING_CHANGED: ${e.message}" }
    internal fun hearByCable(sentence: String, onAnswer: (String) -> Unit) {
        if (screen != Screen.FACE) return onAnswer("SETTINGS_OPEN")
        device.log("sentence by cable")
        milo.hearWritten(sentence, onAnswer)
    }
    private var rhythm by mutableStateOf(Rhythm.NATURAL)

    private fun changeRhythm(r: Rhythm) {
        rhythm = r; timeToSpeak.rhythm = r
        liking.edit().putString("how_talkative", r.name).apply()
    }


    private fun Int.toLocalTime(): LocalTime = LocalTime.of(this / 60, this % 60)

    private fun changeSleep(wakes: LocalTime, sleeps: LocalTime) {
        caretaker.wakesAt = wakes.hour * 60 + wakes.minute
        caretaker.sleepsAt = sleeps.hour * 60 + sleeps.minute
        liking.edit().putInt("wakes_at", caretaker.wakesAt).putInt("sleeps_at", caretaker.sleepsAt).apply()
        scheduleWakeUp()
    }

    private var wakeAt: LocalDateTime? = null
    private fun scheduleWakeUp(now: LocalDateTime = LocalDateTime.now()) {
        wakeAt = WakeUp.moment(now, caretaker.wakesAt, day.nextTime(now))
        WakeUp.mark(this, caretaker.wakesAt, day.nextTime(now))
    }

    private suspend fun replaceCalendar(): Boolean {
        if (!mail.exchange()) return false
        // Sleep hours also come from the site. Only when changed there: what is set on the phone holds until the next change.
        val l = day.calendar!!.limits; val sleepHours = "${l.sleeps} ${l.wakes}"
        if (sleepHours != liking.getString("sleep_from_site", null)) { liking.edit().putString("sleep_from_site", sleepHours).apply(); changeSleep(l.wakes, l.sleeps) }
        dayPanel = day.panel(LocalDateTime.now())
        return true
    }
    /** Tells the Mac mini right away what just happened. Without a network, it goes in the next round. */
    private fun countSoon() { if (home.pairing != null && home.connection.value != Connection.OFF) lifecycleScope.launch { replaceCalendar() } }

    private fun tapTask(id: String) {
        tapped()
        val r = day.tap(id, LocalDateTime.now())
        dayPanel = day.panel(LocalDateTime.now())
        if (r != null) milo.announce(r, interrupt = true, why = "button") else milo.stop()
        countSoon()
    }

    /** A task's time comes before everything: he calls even without seeing anyone. */
    private fun callOnTime(q: WhoIsHere, now: LocalDateTime): Boolean {
        val blocker = when {
            situation?.care?.heat == Heat.HOT -> "the phone was too hot"
            screen != Screen.FACE -> "the settings were open"
            asleep -> "he was still asleep"
            milo.talking -> "someone was talking with him"
            else -> null
        }
        val r = day.walk(now, blocker)
        if (r != null) {
            // Someone called by name does not need another hello today.
            val names = day.currentCalls().map { it.name.lowercase() }
            family.people.value.filter { it.name.lowercase() in names }.forEach { timeToSpeak.greet(it.id, now) }
            timeToSpeak.hasSpoken(q.people.map { it.person.id })
            milo.announce(r, why = "task on time")
            countSoon()
        }
        dayPanel = day.panel(now)
        return r != null
    }

    /** The on-screen button answers at once, even in the middle of a line. */
    private fun tapRoutine(id: String, action: (String, LocalDateTime) -> Answer?) {
        tapped()
        action(id, LocalDateTime.now())?.let { milo.announce(it, interrupt = true) }
        frames = routines.frames(LocalDateTime.now())
    }

    /** Someone arrived: first the routine, then the ordinary hello. */
    private fun receive(q: WhoIsHere) {
        val now = LocalDateTime.now()
        if (callOnTime(q, now)) return
        // Woken by a tap in the small hours, he only answers.
        val can = !asleep && screen == Screen.FACE && !milo.talking && situation?.care?.night == false
        val ids = q.people.map { it.person.id }.toSet()
        val adults = q.people.filter { it.person.role != Role.CHILD }.map { it.person.id }.toSet()
        val r = routines.observe(ids, adults, now, can)
        frames = if (asleep || situation?.care?.night != false) emptyList() else routines.frames(now)
        val busyIds = ids.filter { routines.occupies(it, now) }
        greet(q, can && r == null && busyIds.isEmpty())
        // Someone arrived: the Mac mini starts getting ready, so the first question does not wait. At most once every five minutes.
        if (can && q.faces > 0) lifecycleScope.launch { home.wakeUp() }
        if (r != null || busyIds.isNotEmpty() || milo.talking) timeToSpeak.hasSpoken(ids)
        r?.let { milo.announce(it) }
        notifyCharge(can && r == null && busyIds.isEmpty() && ids.isNotEmpty() && !milo.talking)
    }

    private fun act(g: Gesture) {
        device.log(g.reason)
        when (g) { is Gesture.Speak -> milo.announce(g.answer, why = "reminder"); is Gesture.Look -> milo.smile() }
    }

    private fun greet(q: WhoIsHere, can: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val seenPeople = q.people.map { Seen(it.person.id, it.person.name, it.person.role != Role.CHILD) }
        timeToSpeak.see(seenPeople, withStranger = q.faces > seenPeople.size, now, LocalDateTime.now(), can)?.let { g ->
            act(g)
        }
    }


    private fun describeCamera(q: WhoIsHere, m: Measure?, failure: String?, people: List<Person>): String? {
        if (failure != null) return failure
        if (m == null || people.isEmpty()) return null
        val names = q.people.map { it.person.name } + List(q.inDoubt) { "not sure" } + List(q.unknown) { "stranger" }
        return "Camera: ${q.faces} face(s) ${names.joinToString()} · score %s · %d + %s ms".format(m.bestScore?.let { "%.2f".format(it) } ?: "-", m.msFind, m.msCompare ?: "-")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) fullScreen()
    }

    private fun hasMicrophone() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Waits for "Hey Milo" only when awake, with the face on screen and no conversation: asleep, the microphone stays closed. */
    private fun canWait() = heyMilo && !asleep && screen == Screen.FACE && !milo.talking && hasMicrophone()

    private var lastWake = 0L

    private fun call() {
        // Picking the phone up gives several taps in a row, and each would open or close the listening.
        val now = SystemClock.elapsedRealtime()
        if (now - lastWake < 1_000) return
        lastWake = now
        device.log("tap on the face")
        if (hasMicrophone()) milo.tap()
        else requestMicrophone.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun tapped() {
        caretaker.tapped(SystemClock.elapsedRealtime())
        // By day nothing changes, and each tap need not wait for a new reading.
        if (asleep) lifecycleScope.launch { tend(record = false) }
    }

    private suspend fun tend(record: Boolean) {
        val b = device.battery()
        val l = device.reading(b)
        // A conversation counts as interaction from start to end: he never sleeps in the middle of one.
        if (milo.talking) caretaker.tapped(l.nowMs)
        val c = caretaker.evaluate(l, busy = LocalDateTime.now().let { routines.counts(it) || day.counts(it) })
        LocalDateTime.now().let { if (WakeUp.moment(it, caretaker.wakesAt, day.nextTime(it)) != wakeAt) scheduleWakeUp(it) }
        // Android may bring the bars back, for example after updating the app.
        if (screen == Screen.FACE) fullScreen()
        if (charge.falling != charge.run { see(b.charge, b.pluggedIn); falling }) device.log(if (charge.falling) "charge falling on the cable: ${b.charge}%, source ${b.source}" else "charge stopped falling: ${b.charge}%")
        situation = Situation(c, b.temperature, b.charge, b.pluggedIn, homeScreen.available && homeScreen.chosen, charge.falling)
        meter.step = c.step
        adjustBrightness()
        // Only at the turn: in between, the mood belongs to whoever is talking to the robot.
        if (c.goToSleep != asleep) {
            asleep = c.goToSleep
            device.log(c.reason())
            if (asleep) touched.stop()
            if (!milo.talking) face.requestMood(if (asleep) Mood.ASLEEP else Mood.WAKING)
        }
        // Settings left open and forgotten would stay unlocked, with a still image on screen.
        val limit = when (screen) { Screen.FACE -> Long.MAX_VALUE; Screen.SETTINGS -> 2 * 60_000L; Screen.ENROLLMENT, Screen.ROUTINES, Screen.ROUTINE -> 4 * 60_000L }
        if (l.nowMs - lastInteraction > limit) goTo(Screen.FACE)
        adjustCamera()
        if (record) withContext(Dispatchers.IO) { device.record(l, b, c, meter.summary.takeIf { screen == Screen.FACE }) }
    }

    private val charge = ChargeWatcher()

    /** Only by day, with someone known nearby and no task in progress: talking to an empty kitchen does not help. */
    private fun notifyCharge(canSpeak: Boolean) {
        val s = situation ?: return
        if (canSpeak) charge.notify(s.charge)?.let { device.log("spoke: charge falling"); milo.comment(it, Tone.WORRIED) }
    }

    private fun adjustBrightness() {
        // During enrollment, the screen also lights the face.
        val brightness = when (screen) { Screen.FACE -> situation?.care?.brightness ?: return; Screen.SETTINGS, Screen.ROUTINES, Screen.ROUTINE -> 0.6f; Screen.ENROLLMENT -> 0.95f }
        if (window.attributes.screenBrightness != brightness) window.attributes = window.attributes.apply { screenBrightness = brightness }
    }

    private fun changeHomeScreen() {
        if (situation?.homeScreen == true) homeScreen.undo() else homeScreen.offer()
        lifecycleScope.launch { tend(record = false) }
    }

    private fun fullScreen() = WindowInsetsControllerCompat(window, window.decorView).run {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }

    internal companion object {
        private const val INTERVAL_MS = 10_000L
        private const val LAPS_PER_NOTE = 6
        private const val CHECK_MS = 30_000L
        private const val TRY_MS = 15_000L
        private const val CHECK_ASLEEP_MS = 5 * 60_000L
        internal var opened: WeakReference<FaceActivity>? = null
    }
}

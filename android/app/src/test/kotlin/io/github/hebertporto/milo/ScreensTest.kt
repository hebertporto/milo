package io.github.hebertporto.milo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.github.hebertporto.milo.conversation.TaskButton
import io.github.hebertporto.milo.conversation.DayOff
import io.github.hebertporto.milo.conversation.DayPanel
import io.github.hebertporto.milo.conversation.PersonSign
import io.github.hebertporto.milo.conversation.RoutineStep
import io.github.hebertporto.milo.conversation.RoutineBoard
import io.github.hebertporto.milo.conversation.Rhythm
import io.github.hebertporto.milo.conversation.Routine
import io.github.hebertporto.milo.eyes.Face
import io.github.hebertporto.milo.faces.Notice
import io.github.hebertporto.milo.faces.GuideState
import io.github.hebertporto.milo.faces.Role
import io.github.hebertporto.milo.faces.Step
import io.github.hebertporto.milo.faces.Person
import io.github.hebertporto.milo.voice.Phase
import io.github.hebertporto.milo.voice.Caption
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime

/** Opens each new screen. With -Dpreview=/folder, saves an image of each. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-port-xhdpi")
class ScreensTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val mia = Person("a", "Mia", Role.GUARDIAN, listOf(floatArrayOf(0.6f, 0.8f), floatArrayOf(-1f, 0f)))
    private val leo = Person("l", "Leo", Role.CHILD, listOf(floatArrayOf(1f, 0f)))

    private fun photograph(name: String, screen: @Composable () -> Unit) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val c = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        c.get().setContent { screen() }
        repeat(90) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        val v = c.get().window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        var lit = 0
        for (x in 0 until bmp.width step 8) for (y in 0 until bmp.height step 8) if (android.graphics.Color.luminance(bmp.getPixel(x, y)) > 0.1f) lit++
        assertTrue("$name came out empty", lit > 20)
        System.getProperty("preview")?.let { File(it, "screen_$name.png").outputStream().use { s -> bmp.compress(Bitmap.CompressFormat.PNG, 90, s) } }
        c.pause().stop().destroy()
    }

    @Test fun `every screen opens`() {
        photograph("pin") { PinScreen(Vault(app), {}, {}) }
        photograph("settings_empty") { SettingsScreen(emptyList(), true, Rhythm.NATURAL, {}, true, {}, {}, {}, {}, {}, {}, {}) }
        photograph("settings") { SettingsScreen(listOf(mia, leo), true, Rhythm.NATURAL, {}, true, {}, {}, {}, {}, {}, {}, {}) }
        photograph("computer") {
            Sheet("Settings", "Done", {}) {
                HomeComputer(null, { _, _ -> Pairing.SURE }, { true }, {})
                HomeComputer("192.168.0.10", { _, _ -> Pairing.SURE }, { true }, {})
            }
        }
        photograph("name") { WhoIs("Leo", Role.CHILD, false, false, false, {}, {}, {}, {}) }
        val camera: @Composable () -> Unit = { Box(Modifier.fillMaxSize().background(Color(0xFF55616A))) }
        photograph("step_right") { Guide("Leo", GuideState(Step.RIGHT, Notice.TO_TARGET, 0.25f, 0.1f, 0f, setOf(Step.FRONT), canSkip = true), null, {}, {}, camera) }
        photograph("step_up") { Guide("Leo", GuideState(Step.TOP, null, 0.05f, -0.9f, 0.5f, setOf(Step.FRONT, Step.RIGHT, Step.LEFT)), null, {}, {}, camera) }
        photograph("step_done") { Guide("Leo", GuideState(Step.RIGHT, null, 1f, 0f, 1f, setOf(Step.FRONT, Step.RIGHT), confirmed = true), null, {}, {}, camera) }
        val routine = Routine("l", "Leo", listOf(RoutineStep("Get dressed"), RoutineStep("Eat breakfast"), RoutineStep("Feed the fish", check = true)), calls = LocalTime.of(7, 10), id = "r")
        val today = LocalDate.of(2027, 1, 12)
        photograph("routines_empty") { RoutinesScreen(emptyList(), null, today, LocalTime.of(6, 40), LocalTime.of(20, 0), listOf(mia, leo), {}, {}, {}, { _, _ -> }, {}) }
        photograph("routines") { RoutinesScreen(listOf(routine), DayOff(today, today.plusDays(3)), today, LocalTime.of(6, 40), LocalTime.of(20, 0), listOf(mia, leo), {}, {}, {}, { _, _ -> }, {}) }
        photograph("routine_new") { RoutineScreen(null, emptyList(), {}, {}, {}) }
        photograph("routine") { RoutineScreen(routine, listOf(mia, leo), {}, {}, {}) }
        val frame = RoutineBoard("r", "Leo", listOf("Get dressed", "Eat breakfast", "Pack your lunch", "Brush your teeth").mapIndexed { i, t -> RoutineBoard.Item(t, i == 0) }, 18, started = true)
        val following = frame.copy(minutesToLeave = null)
        val other = frame.copy(id = "b", name = "Zoe", started = false)
        for ((name, caption, frames) in listOf(
            Triple("face_routine", Caption(), listOf(frame)),
            Triple("face_routine_speech", Caption(Phase.TALKING, spoken = "Hey Leo! Eat breakfast. Is it done?"), listOf(following)),
            Triple("face_routine_start", Caption(), listOf(other)),
        )) photograph(name) {
            val a = androidx.compose.ui.platform.LocalContext.current as ComponentActivity
            FaceScreen(Face(), FrameMeter(a.window), null, MutableStateFlow(caption), { 1 }, {}, MutableStateFlow(null), {}, MutableStateFlow(Connection.ON), MutableStateFlow(emptyList()), frames, {}, {}, onCall = {})
        }
        fun button(i: String, name: String, color: String, title: String, line: String, done: Boolean = false) = TaskButton(i, title, name, color, line, done)
        val three = listOf(button("1", "Mia", "#8fb0ff", "Brush your teeth", "7:10"), button("2", "Leo", "#8be0a4", "Library book in the backpack before you go", "7:05"), button("3", "Sam", "#ffb27a", "Take the trash out", "7:00"))
        val speech = "Mia, it's time to brush your teeth. Still open: breakfast and medicine. Leo, today is library day. Put your book in your backpack."
        for ((name, caption, panel) in listOf(
            Triple("day_call", Caption(Phase.TALKING, spoken = speech), DayPanel(three, 2)),
            Triple("day_done", Caption(Phase.TALKING, spoken = "Nice, Mia!"), DayPanel(listOf(three[0].copy(line = "Done", done = true), three[2]))),
            Triple("day_late", Caption(), DayPanel(listOf(three[0].copy(line = "From 7:10"), button("4", "Mia", "#8fb0ff", "Medicine", "Not checked")), title = "Mia, still open today")),
            Triple("day_signal", Caption(), DayPanel(signals = listOf(PersonSign("a", "Mia", "#8fb0ff", 2), PersonSign("r", "Sam", "#ffb27a", 1)))),
        )) photograph(name) {
            val a = androidx.compose.ui.platform.LocalContext.current as ComponentActivity
            FaceScreen(Face(), FrameMeter(a.window), null, MutableStateFlow(caption), { 1 }, {}, MutableStateFlow(null), {}, MutableStateFlow(Connection.ON), MutableStateFlow(emptyList()), emptyList(), {}, {}, panel, onCall = {})
        }
        photograph("face_charge") {
            val a = androidx.compose.ui.platform.LocalContext.current as ComponentActivity
            val s = Situation(Caretaker().evaluate(Reading(30f, 0, 12 * 60, 0), busy = false), 30f, 72, pluggedIn = true, homeScreen = true, losingCharge = true)
            FaceScreen(Face(), FrameMeter(a.window), s, MutableStateFlow(Caption()), { 1 }, {}, MutableStateFlow(null), {}, MutableStateFlow(Connection.OFF), MutableStateFlow(listOf(java.time.LocalDateTime.now().plusMinutes(5), java.time.LocalDateTime.now().plusHours(1).plusMinutes(2))), emptyList(), {}, {}, onCall = {})
        }
        val photo = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888).also { it.eraseColor(android.graphics.Color.GRAY) }
        photograph("confirmation") { Confirmation("Leo", Step.entries.associateWith { photo }, mia, {}, {}, {}) }
    }

    @Test fun `the family comes back the same after closing the app`() {
        Family(app).apply { store(mia); store(leo); store(Person("a", "Mia Rose", Role.ADULT, mia.signatures)) }
        val loaded = Family(app).people.value
        assertEquals(listOf("Mia Rose", "Leo"), loaded.map { it.name })
        assertArrayEquals(mia.signatures[0], loaded[0].signatures[0], 0f); assertEquals(2, loaded[0].signatures.size)
        Family(app).erase("a")
        assertEquals(listOf("l"), Family(app).people.value.map { it.id })
        assertFalse(File(app.filesDir, "family.json").readText().contains("Mia"))
    }

    @Test fun `a broken file neither crashes the app nor gets lost`() {
        File(app.filesDir, "family.json").writeText("{broken")
        assertTrue(Family(app).people.value.isEmpty())
        assertTrue(File(app.filesDir, "family.json.broken").exists())
    }

    @Test fun `the pin opens, fails and makes you wait`() {
        var now = 1_000_000L
        val c = Vault(app) { now }
        assertFalse(c.hasPin); assertFalse(c.open("1234"))
        c.create("1234")
        assertTrue(c.open("1234"))
        repeat(5) { assertFalse(c.open("0000")) }
        assertEquals(30_000L, c.waiting)
        assertFalse("not even the right one gets in during the wait", c.open("1234"))
        now += 30_001
        assertTrue(c.open("1234")); assertEquals(0L, c.waiting)
        assertFalse(app.getSharedPreferences("vault", 0).all.values.any { it.toString().contains("1234") })
    }
}

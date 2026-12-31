package io.github.hebertporto.milo

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hebertporto.milo.conversation.RoutineBoard
import io.github.hebertporto.milo.conversation.DayPanel
import io.github.hebertporto.milo.eyes.Mood
import io.github.hebertporto.milo.eyes.Spring
import io.github.hebertporto.milo.eyes.Face
import io.github.hebertporto.milo.voice.Phase
import io.github.hebertporto.milo.voice.Caption
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.time.Duration
import java.time.LocalDateTime

@Composable
fun FaceScreen(
    face: Face,
    meter: FrameMeter,
    situation: Situation?,
    captions: StateFlow<Caption>,
    step: () -> Int,
    onTap: () -> Unit,
    camera: StateFlow<String?>,
    onOpenSettings: () -> Unit,
    connection: StateFlow<Connection>,
    /** When each timer rings. */
    timers: StateFlow<List<LocalDateTime>>,
    frames: List<RoutineBoard>,
    onDo: (String) -> Unit,
    onStart: (String) -> Unit,
    dayPanel: DayPanel = DayPanel(),
    onTapTask: (String) -> Unit = {},
    onOpenSignal: (String) -> Unit = {},
    /** Tap on the face: call the robot to talk. */
    onCall: () -> Unit,
) {
    var panel by remember { mutableStateOf(false) }
    var taps by remember { mutableIntStateOf(0) }
    var mood by remember { mutableStateOf(face.mood) }
    val caption by captions.collectAsState()
    var captionHeight by remember { mutableIntStateOf(0) }
    var panelHeight by remember { mutableIntStateOf(0) }
    // How much of the panel counts: the face moves up and down with it, without jumping.
    val busy = animateFloatAsState(if (panel) panelHeight.toFloat() else captionHeight.toFloat(), spring(dampingRatio = 0.8f, stiffness = 120f), label = "panel space")

    val withTasks = dayPanel.buttons.isNotEmpty()
    // While there is a task, he looks at the list.
    LaunchedEffect(withTasks) { face.pin(if (withTasks) floatArrayOf(0.6f, 1f) else null) }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black)
            .combinedClickable(
                remember { MutableInteractionSource() }, indication = null,
                onClickLabel = "Talk to Milo", onLongClickLabel = "Open the panel",
                onLongClick = { panel = true; taps++; onTap() },
                onClick = { if (panel) panel = false else onCall() },
            ),
    ) {
        AnimatedFace(face, step, withTasks, busy = { busy.value }) { if (mood != face.mood) mood = face.mood }
        ConnectionSign(connection, off = situation?.care?.goToSleep == true, Modifier.align(if (withTasks) Alignment.TopEnd else Alignment.TopCenter).padding(end = if (withTasks) 22.dp else 0.dp))
        // The measurements of the approved design, on a 360 by 740 screen.
        val k = maxWidth / 360.dp
        if (withTasks) {
            val ends by timers.collectAsState()
            DayClock(ends, Modifier.align(Alignment.TopEnd).padding(top = 104.dp * k, end = 18.dp))
            SpeechBand(caption, if (situation?.losingCharge == true && dayPanel.title == null) "Battery ${situation.charge}% and going down. Check the charger." else dayPanel.title, 104.dp * k, Modifier.align(Alignment.TopCenter).padding(top = 270.dp * k))
            if (!panel) DayButtons(dayPanel, onTapTask, Modifier.align(Alignment.BottomCenter))
        } else if (!panel && caption.phase == Phase.IDLE && frames.isEmpty() && situation?.care?.goToSleep != true && dayPanel.signals.isNotEmpty()) DaySignals(dayPanel.signals, onOpenSignal, Modifier.align(Alignment.BottomEnd))
        AnimatedVisibility(!panel && !withTasks, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            // The height follows what is showing: caption, routine, both or nothing.
            Column(Modifier.onSizeChanged { captionHeight = it.height }) {
                Countdowns(timers)
                AnimatedVisibility(caption.phase != Phase.IDLE, enter = fadeIn(), exit = fadeOut()) { ConversationCaption(caption, tight = frames.isNotEmpty()) }
                if (situation?.losingCharge == true && !situation.care.goToSleep) Text(
                    "Battery ${situation.charge}% and going down. Check the charger.", color = Color(0xFFFFC46B), fontSize = 18.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 14.dp),
                )
                if (frames.isNotEmpty()) RoutineOverlay(frames, onDo, onStart)
            }
        }
        AnimatedVisibility(panel, Modifier.align(Alignment.BottomCenter), enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
            Panel(
                Modifier.onSizeChanged { panelHeight = it.height },
                mood, meter, situation,
                onMood = { taps++; onTap(); face.requestMood(it) },
                onBlink = { taps++; onTap(); face.requestBlink() },
                camera, onSettings = onOpenSettings,
            )
        }
    }

    // The panel disappears by itself so it does not sit still on the AMOLED screen.
    if (panel) LaunchedEffect(taps) { delay(12_000); panel = false }
}

/** The running timers: whoever asked sees it counting. */
@Composable
private fun Countdowns(timers: StateFlow<List<LocalDateTime>>) {
    val ends by timers.collectAsState()
    if (ends.isEmpty()) return
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { now = LocalDateTime.now(); delay(250) } }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)) {
        ends.sorted().take(3).forEach { Text(countdown(now, it), color = Color(0xFF6BE8FF), fontSize = 34.sp, fontWeight = FontWeight.Medium) }
    }
}

internal fun countdown(now: LocalDateTime, end: LocalDateTime): String {
    val s = ((Duration.between(now, end).toMillis() + 999) / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** A dot and a word above the face: you can tell, without opening anything, whether Milo reaches the model. */
@Composable
private fun ConnectionSign(connections: StateFlow<Connection>, off: Boolean, modifier: Modifier) {
    val l by connections.collectAsState()
    // Always on screen: moves a little so it does not burn into the AMOLED.
    var back by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); back++ } }
    val color = when (l) { Connection.ON -> Color(0xFF5BD68A); Connection.SEARCHING -> Color(0xFF8FA3AD); else -> Color(0xFFFFC46B) }
    Row(
        modifier.padding(top = 22.dp).offset(((back % 7 - 3) * 5).dp, (back % 5 * 3).dp).alpha(if (off) 0.35f else if (l == Connection.ON) 0.75f else 1f),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Filled when connected, hollow when not: color is not the only difference.
        Box(Modifier.size(11.dp).clip(CircleShape).then(if (l == Connection.ON) Modifier.background(color) else Modifier.border(2.dp, color, CircleShape)))
        Text(l.text, color = color, fontSize = 15.sp)
    }
}

@Composable
private fun AnimatedFace(face: Face, step: () -> Int, turned: Boolean, busy: () -> Float, afterFrame: () -> Unit) {
    val painter = remember { FacePainter() }
    val docking = remember { Spring(if (turned) 1f else 0f, 0.62f, 0.8f) }
    val rotation = remember { Spring(if (turned) FacePainter.TURN else 0f, 0.9f, 0.75f) }
    SideEffect { docking.target = if (turned) 1f else 0f }
    // Read only in the draw phase: Compose redraws every frame without recomposing anything.
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(face) {
        var previous = 0L
        var skipped = 0
        while (true) withFrameNanos { now ->
            // To save heat, lets screen refreshes pass without computing or drawing.
            if (++skipped < step()) return@withFrameNanos
            skipped = 0
            if (previous != 0L) {
                val dt = ((now - previous) / 1e9f).coerceIn(0f, 0.1f)
                face.advance(dt)
                docking.advance(dt)
                rotation.target = docking.target * FacePainter.TURN; rotation.advance(dt)
            }
            previous = now
            frame = now
            afterFrame()
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        frame
        drawIntoCanvas { painter.draw(it.nativeCanvas, size.width, size.height, face.frame, free = size.height - busy(), docking = docking.value, rotation = rotation.value) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Panel(
    modifier: Modifier,
    mood: Mood,
    meter: FrameMeter,
    situation: Situation?,
    onMood: (Mood) -> Unit,
    onBlink: () -> Unit,
    camera: StateFlow<String?>,
    onSettings: () -> Unit,
) {
    val seeing by camera.collectAsState()
    Column(
        modifier.fillMaxWidth().background(Color(0xD9000000)).padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Mood.entries.forEach { h -> Button(h.name, h == mood) { onMood(h) } }
            Button("Blink", false, onBlink)
            Button("Settings", false, onSettings)
        }
        val r = meter.summary
        Text(
            if (r == null) "Measuring frames…"
            else "%.0f frames per second · %d dropped in 5 s".format(r.perSecond, r.lost),
            color = Color(0xFF8FA3AD), fontSize = 13.sp,
        )
        if (situation != null) Text(describe(situation), color = Color(0xFF8FA3AD), fontSize = 13.sp, textAlign = TextAlign.Center)
        seeing?.let { Text(it, color = Color(0xFF8FA3AD), fontSize = 13.sp, textAlign = TextAlign.Center) }
    }
}

private fun describe(s: Situation): String {
    val degrees = if (s.temperature.isNaN()) "no temperature reading" else "%.0f °C".format(s.temperature)
    val state = when {
        s.care.heat == Heat.HOT -> "hot, sleeping until it cools"
        s.care.heat == Heat.WARM -> "warm, saving power"
        s.care.night -> "night"
        else -> "normal"
    }
    return "Battery $degrees, ${s.charge}% ${if (s.pluggedIn) "plugged in" else "unplugged"} · $state"
}

@Composable
internal fun Button(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(22.dp)).background(if (active) Color(0xFF6BE8FF) else Color(0xFF1B2529))
            .clickable(role = Role.Button, onClick = onClick).heightIn(min = 44.dp).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (active) Color.Black else Color(0xFFDCE8EC), fontSize = 15.sp) }
}

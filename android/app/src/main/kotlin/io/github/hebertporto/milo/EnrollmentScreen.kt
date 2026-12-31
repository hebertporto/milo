package io.github.hebertporto.milo

import android.graphics.Bitmap
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.hebertporto.milo.camera.Capture
import io.github.hebertporto.milo.faces.Comparer
import io.github.hebertporto.milo.faces.GuideState
import io.github.hebertporto.milo.faces.Role
import io.github.hebertporto.milo.faces.Step
import io.github.hebertporto.milo.faces.Person
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** Name, guided steps with the camera open and, at the end, a confirmation. Nothing is saved before tapping Save. */
@Composable
fun EnrollmentScreen(
    redoing: Person?,
    people: List<Person>,
    capture: StateFlow<Capture>,
    failure: StateFlow<String?>,
    requestCamera: ((Boolean) -> Unit) -> Unit,
    /** Clears what was left from the previous enrollment, before showing any step. */
    onStart: () -> Unit,
    onTurnOn: (PreviewView) -> Unit,
    onSkip: () -> Unit,
    onSave: (Person) -> Unit,
    onLeave: () -> Unit,
    onStopCamera: () -> Unit,
) {
    var name by remember { mutableStateOf(redoing?.name ?: "") }
    var role by remember { mutableStateOf(redoing?.role ?: if (people.isEmpty()) Role.GUARDIAN else Role.CHILD) }
    var saving by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose(onStopCamera) }

    if (!saving) {
        WhoIs(name, role, redoing != null, refused, people.any { it.id != redoing?.id && it.name.equals(name.trim(), ignoreCase = true) }, { name = it }, { role = it }, onLeave) {
            requestCamera { yes -> refused = !yes; if (yes) { onStart(); saving = true } }
        }
        return
    }
    val c by capture.collectAsState()
    val problem by failure.collectAsState()
    if (c.guide.ready) {
        val similar = remember(c) { people.filter { p -> p.id != redoing?.id && c.signatures.any { Comparer.score(it, p) >= Comparer.SURE } }.firstOrNull() }
        Confirmation(
            name.trim(), c.crops, similar,
            onSave = { onSave(Person(redoing?.id ?: UUID.randomUUID().toString(), name.trim(), role, c.signatures)) },
            onRedo = { saving = false }, onLeave = onLeave,
        )
        // The camera is no longer needed: it turns off while the person decides.
        LaunchedEffect(Unit) { onStopCamera() }
    } else Guide(name.trim(), c.guide, problem, onSkip, onLeave) {
        AndroidView(
            factory = { ctx ->
                // TextureView, so the round crop works.
                PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; scaleType = PreviewView.ScaleType.FILL_CENTER; onTurnOn(this) }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
internal fun WhoIs(
    name: String, role: Role, redoing: Boolean, refused: Boolean, repeated: Boolean,
    onChangeName: (String) -> Unit, onChangeRole: (Role) -> Unit, onLeave: () -> Unit, onStart: () -> Unit,
) {
    val focus = LocalFocusManager.current
    Sheet(if (redoing) "Scan again" else "Who is this?", "Cancel", onLeave) {
        Text("Name", color = Off, fontSize = 15.sp)
        BasicTextField(
            name, { onChangeName(it.take(24)) }, singleLine = true,
            textStyle = TextStyle(color = Light, fontSize = 24.sp), cursorBrush = SolidColor(Cyan),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Name" },
            decorationBox = { field -> Box(Modifier.clip(RoundedCornerShape(16.dp)).background(Card).border(1.dp, Color(0xFF34454C), RoundedCornerShape(16.dp)).padding(18.dp)) { field() } },
        )
        if (repeated) Text("Someone already has this name. Use another one, so Milo does not mix you up.", color = Amber, fontSize = 15.sp)
        Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Role.entries.forEach { p -> Button(p.text, p == role) { onChangeRole(p) } }
        }
        Text("Next, Milo looks at your face from a few angles. It takes about 20 seconds. Stand in good light, about an arm away from the phone.", color = Light, fontSize = 17.sp)
        Text("Milo keeps numbers that describe the face, only on this phone. No photos are saved.", color = Off, fontSize = 14.sp)
        if (refused) Text("Milo needs the camera for this. If Android does not ask again, turn it on in Settings > Apps > Milo > Permissions.", color = Amber, fontSize = 15.sp)
        Spacer(Modifier.height(4.dp))
        FilledButton("Start", on = name.isNotBlank() && !repeated) { focus.clearFocus(); onStart() }
    }
}

@Composable
internal fun Guide(name: String, e: GuideState, problem: String?, onSkip: () -> Unit, onLeave: () -> Unit, camera: @Composable () -> Unit) {
    val tap = LocalHapticFeedback.current
    LaunchedEffect(e.step, e.confirmed) { if (e.confirmed) tap.performHapticFeedback(HapticFeedbackType.LongPress) }
    Column(Modifier.fillMaxSize().background(Color.Black).padding(top = 36.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Step ${e.step.ordinal + 1} of ${Step.entries.size}", color = Off, fontSize = 15.sp)
        Row(Modifier.padding(top = 12.dp, bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in Step.entries) Box(Modifier.size(width = 36.dp, height = 6.dp).background(if (p in e.doneItems) Green else if (p == e.step) Cyan else Color(0xFF26343A), CircleShape))
        }
        Aim(e, camera)
        Spacer(Modifier.height(22.dp))
        Text(
            if (e.confirmed) "Got it!" else e.step.text, color = if (e.confirmed) Green else Light,
            fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp),
        )
        Text(
            problem ?: when {
                e.confirmed -> " "
                e.notice != null -> e.notice!!.text
                else -> "Perfect, stay like that"
            },
            color = if (e.notice == null && problem == null) Green else Amber, fontSize = 19.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp).heightIn(min = 52.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Action("Cancel", onClick = onLeave)
            if (e.canSkip) Action("Skip this step", onClick = onSkip)
        }
    }
}

/** The camera in a circle. The bright dot shows where the face points; the dashed ring is where it must get to. */
@Composable
private fun Aim(e: GuideState, camera: @Composable () -> Unit) {
    val spring = spring<Float>(dampingRatio = 0.85f, stiffness = 180f)
    val x by animateFloatAsState((e.pointX ?: 0f).coerceIn(-1.6f, 1.6f), spring, label = "x")
    val y by animateFloatAsState((e.pointY ?: 0f).coerceIn(-1.6f, 1.6f), spring, label = "y")
    val progress by animateFloatAsState(e.progress, spring(stiffness = 120f), label = "progress")
    val badge by animateFloatAsState(if (e.confirmed) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 380f), label = "badge")
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(0f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse")
    Box(Modifier.size(320.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(268.dp).clip(CircleShape).background(Card)) { camera() }
        Canvas(Modifier.fillMaxSize()) {
            val radius = 268.dp.toPx() / 2
            val ring = radius + 11.dp.toPx()
            val corner = Offset(center.x - ring, center.y - ring)
            val side = androidx.compose.ui.geometry.Size(ring * 2, ring * 2)
            drawCircle(Color(0xFF26343A), ring, style = Stroke(7.dp.toPx()))
            drawArc(if (e.confirmed) Green else Cyan, -90f, 360f * progress, false, corner, side, style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
            // The target sits halfway between the center and the edge: near the edge, a hand or hair would cover it.
            val reach = radius * 0.72f
            if (!e.confirmed) {
                val target = Offset(center.x + e.step.targetX * reach, center.y + e.step.targetY * reach)
                val r = 24.dp.toPx() + pulse * 4.dp.toPx()
                drawCircle(Color.Black.copy(alpha = 0.35f), r, target)
                drawCircle(Cyan, r, target, style = Stroke(4.dp.toPx()))
                if (e.step.targetX != 0f || e.step.targetY != 0f) arrow(e.step.targetX, e.step.targetY, reach, pulse)
                if (e.pointX != null) {
                    val point = Offset(center.x + x * reach, center.y + y * reach)
                    drawCircle(Color.Black.copy(alpha = 0.5f), 13.dp.toPx(), point)
                    drawCircle(if (e.notice == null) Green else Color.White, 10.dp.toPx(), point)
                }
            }
            if (badge > 0.01f) {
                val s = 46.dp.toPx() * badge
                drawCircle(Green, s, center)
                val t = Stroke(8.dp.toPx() * badge, cap = StrokeCap.Round)
                drawLine(Color.Black, center + Offset(-s * .42f, s * .02f), center + Offset(-s * .1f, s * .34f), t.width, StrokeCap.Round)
                drawLine(Color.Black, center + Offset(-s * .1f, s * .34f), center + Offset(s * .44f, -s * .3f), t.width, StrokeCap.Round)
            }
        }
    }
}

private fun DrawScope.arrow(dx: Float, dy: Float, reach: Float, pulse: Float) {
    val tip = Offset(center.x + dx * reach * (0.50f + 0.08f * pulse), center.y + dy * reach * (0.50f + 0.08f * pulse))
    val a = 14.dp.toPx()
    for (side in listOf(-1f, 1f)) drawLine(Cyan, tip, Offset(tip.x - dx * a + dy * a * side, tip.y - dy * a + dx * a * side), 5.dp.toPx(), StrokeCap.Round)
}

@Composable
internal fun Confirmation(name: String, crops: Map<Step, Bitmap>, similar: Person?, onSave: () -> Unit, onRedo: () -> Unit, onLeave: () -> Unit) {
    Sheet("I know you now, $name!", "Cancel", onLeave) {
        Text("Milo checked with a fresh look and recognized you. Is this you in every picture?", color = Light, fontSize = 17.sp)
        for (queue in Step.entries.mapNotNull { crops[it] }.chunked(3)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (b in queue) Image(b.asImageBitmap(), null, Modifier.size(98.dp).clip(RoundedCornerShape(16.dp)))
        }
        if (similar != null) Text("This face looks a lot like ${similar.name}. If it is the same person, cancel and use Scan again. If not, Milo may be unsure between you two.", color = Amber, fontSize = 16.sp)
        Text("These pictures are not saved.", color = Off, fontSize = 14.sp)
        FilledButton("Save $name", onClick = onSave)
        Action("Do it again", onClick = onRedo)
    }
}

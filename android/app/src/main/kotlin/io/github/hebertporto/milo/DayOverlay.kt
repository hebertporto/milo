package io.github.hebertporto.milo

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hebertporto.milo.conversation.TaskButton
import io.github.hebertporto.milo.conversation.DayPanel
import io.github.hebertporto.milo.conversation.PersonSign
import io.github.hebertporto.milo.voice.Phase
import io.github.hebertporto.milo.voice.Caption
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale

private val PAINT = Color(0xFF06161B)
private val CALM = Color(0xFF9FB6BF)
private val LIGHT = Color(0xFFE6F3F6)
internal fun color(s: String) = try { Color(android.graphics.Color.parseColor(s)) } catch (_: IllegalArgumentException) { Color(0xFFD9E3E6) }

/** The tasks of the moment, below the turned face: each button with the person's color and name. */
@Composable
fun DayButtons(p: DayPanel, onTap: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        p.buttons.forEach { b ->
            key(b.id) {
                val entered = remember { MutableTransitionState(false).apply { targetState = true } }
                AnimatedVisibility(entered, enter = fadeIn() + slideInVertically(spring(dampingRatio = 0.7f, stiffness = 220f)) { it / 2 }) { Button(b) { onTap(b.id) } }
            }
        }
        if (p.more > 0) Text("+${p.more} more after these", color = CALM, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Button(b: TaskButton, onTap: () -> Unit) {
    val c = color(b.color)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 92.dp).clip(RoundedCornerShape(24.dp)).background(if (b.done) Color(0xFF10272D) else c)
            .clickable(role = Role.Button, onClick = onTap)
            .clearAndSetSemantics { role = Role.Button; contentDescription = "${b.title}, ${b.name}, ${if (b.done) "undo" else "mark as done"}"; onClick { onTap(); true } }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val paint = if (b.done) LIGHT else PAINT
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(b.name, color = if (b.done) PAINT else c, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).clip(RoundedCornerShape(12.dp)).background(if (b.done) c else PAINT).padding(horizontal = 10.dp, vertical = 3.dp))
                Text(b.line, color = paint, fontSize = 15.sp, maxLines = 1)
            }
            Text(b.title, color = paint.copy(alpha = if (b.done) 0.75f else 1f), fontSize = 22.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, textDecoration = if (b.done) TextDecoration.LineThrough else null)
        }
        val form = RoundedCornerShape(20.dp)
        Row(
            Modifier.size(104.dp, 62.dp).then(if (b.done) Modifier.border(2.dp, Color(0xFF6F8B94), form) else Modifier.background(PAINT, form)),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            if (!b.done) Canvas(Modifier.size(22.dp)) {
                val w = size.width; val middle = Offset(w * 0.38f, w * 0.75f); val stroke = w * 0.14f
                drawLine(c, Offset(w * 0.14f, w * 0.52f), middle, stroke, StrokeCap.Round); drawLine(c, middle, Offset(w * 0.86f, w * 0.26f), stroke, StrokeCap.Round)
            }
            Text(if (b.done) "Undo" else "Done", color = if (b.done) LIGHT else Color.White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** The time beside the face, while there is a task on screen. */
@Composable
fun DayClock(timers: List<LocalDateTime>, modifier: Modifier = Modifier) {
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { now = LocalDateTime.now(); delay(500) } }
    Column(modifier, horizontalAlignment = Alignment.End) {
        Text("%d:%02d".format(Locale.ROOT, (now.hour + 11) % 12 + 1, now.minute), color = LIGHT, fontSize = 34.sp, fontWeight = FontWeight.Medium)
        Text(now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH), color = CALM, fontSize = 15.sp)
        timers.sorted().take(2).forEach { Text(countdown(now, it), color = Color(0xFF6BE8FF), fontSize = 22.sp, fontWeight = FontWeight.Medium) }
    }
}

/** What he says or hears, in the band between the smaller face and the buttons. */
@Composable
fun SpeechBand(l: Caption, title: String?, height: Dp, modifier: Modifier = Modifier) {
    val text = when (l.phase) {
        Phase.IDLE -> title.orEmpty()
        Phase.OPENING, Phase.LISTENING -> l.ear.ifEmpty { if (l.phase == Phase.LISTENING) "I'm listening…" else "" }
        Phase.THINKING, Phase.TALKING -> (if (l.soundless && l.phase == Phase.TALKING) "My sound is off. Press volume up. " else "") + l.spoken.ifEmpty { l.ear }
    }
    Box(modifier.fillMaxWidth().height(height).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
        if (text.isNotEmpty()) Text(text, color = Color(0xFFD6EEF4), fontSize = if (text.length > 110) 16.sp else 18.sp, lineHeight = if (text.length > 110) 20.sp else 23.sp, textAlign = TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis)
    }
}

/** What is left from the day, without voice: one circle per person, in the corner. Tapping shows the list. */
@Composable
fun DaySignals(signals: List<PersonSign>, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.padding(end = 10.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        signals.forEach { s ->
            Row(
                Modifier.clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button) { onOpen(s.id) }.heightIn(min = 56.dp).widthIn(min = 56.dp).padding(horizontal = 6.dp)
                    .clearAndSetSemantics { role = Role.Button; contentDescription = "${s.name}, ${s.howMany} not done today"; onClick { onOpen(s.id); true } },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(Modifier.size(28.dp).alpha(0.85f).background(color(s.color), CircleShape), contentAlignment = Alignment.Center) { Text(s.name.take(1).uppercase(), color = PAINT, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
                Text("${s.howMany}", color = CALM, fontSize = 17.sp)
            }
        }
    }
}

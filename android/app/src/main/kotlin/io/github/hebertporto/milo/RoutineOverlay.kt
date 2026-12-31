package io.github.hebertporto.milo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hebertporto.milo.conversation.RoutineBoard

/** The routine below the face: the current step in large type, how much is left and a button. Readable from afar, at a glance. */
@Composable
fun RoutineOverlay(frames: List<RoutineBoard>, onDo: (String) -> Unit, onStart: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val current = frames.firstOrNull { it.started }
        if (current != null) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Card).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(current.name, color = Off, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                val m = current.minutesToLeave
                if (m != null) Text("$m min to go", color = if (m <= 5) Amber else Cyan, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                else Text("${current.steps.count { it.doneText } + 1} of ${current.steps.size}", color = Cyan, fontSize = 20.sp, fontWeight = FontWeight.Medium)
            }
            Text(current.current?.text.orEmpty(), color = Light, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val doneItems = current.steps.count { it.doneText }
            Row(Modifier.fillMaxWidth().semantics { contentDescription = "$doneItems of ${current.steps.size} done" }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                current.steps.forEach { p -> Box(Modifier.weight(1f).height(8.dp).background(if (p.doneText) Green else if (p == current.current) Cyan else Color(0xFF26343A), RoundedCornerShape(4.dp))) }
            }
            val later = current.steps.filter { !it.doneText && it != current.current }
            if (later.isNotEmpty()) Text("Then: " + later.joinToString(" · ") { it.text }, color = Off, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            FilledButton("Done") { onDo(current.id) }
        }
        frames.filter { it != current }.forEach { q -> Action(if (q.started) "Go to ${q.name}'s morning" else "Start ${q.name}'s morning") { onStart(q.id) } }
    }
}

package io.github.hebertporto.milo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hebertporto.milo.voice.Phase
import io.github.hebertporto.milo.voice.Caption

/** What Milo heard and what he answered, below the face. Disappears when the conversation ends. */
@Composable
fun ConversationCaption(l: Caption, modifier: Modifier = Modifier, /** Shares the screen with the routine: takes only what it needs. */ tight: Boolean = false) {
    // On the way out, keeps the last text until it is fully gone, so it does not blink empty.
    val lastSeen = remember { arrayOf(l) }
    if (l.phase != Phase.IDLE) lastSeen[0] = l
    val v = lastSeen[0]
    Column(
        modifier.fillMaxWidth().heightIn(min = if (tight) 0.dp else 170.dp).padding(horizontal = 28.dp, vertical = if (tight) 12.dp else 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        if (v.phase == Phase.LISTENING && v.ear.isEmpty()) Text("Listening…", color = CALM, fontSize = 22.sp)
        if (v.ear.isNotEmpty()) Text("“${v.ear}”", color = CALM, fontSize = 18.sp, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val spoken = if (v.phase == Phase.TALKING || v.phase == Phase.THINKING) v.spoken else ""
        if (spoken.isNotEmpty()) Text(spoken, color = LIGHT, fontSize = 24.sp, lineHeight = 31.sp, textAlign = TextAlign.Center)
        if (v.soundless && v.phase == Phase.TALKING) Text("My sound is off. Press volume up.", color = NOTICE, fontSize = 20.sp, textAlign = TextAlign.Center)
        if (v.items.isNotEmpty()) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            v.items.forEach { Text(it, color = LIGHT, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private val CALM = Color(0xFF8FA3AD)
private val NOTICE = Color(0xFFFFC46B)
private val LIGHT = Color(0xFFDCE8EC)

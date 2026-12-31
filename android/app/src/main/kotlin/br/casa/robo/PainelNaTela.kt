package br.casa.robo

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
import br.casa.robo.conversa.BotaoDaTarefa
import br.casa.robo.conversa.PainelDoDia
import br.casa.robo.conversa.SinalDaPessoa
import br.casa.robo.voz.Fase
import br.casa.robo.voz.Legenda
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale

private val TINTA = Color(0xFF06161B)
private val CALMO = Color(0xFF9FB6BF)
private val CLARO = Color(0xFFE6F3F6)
internal fun cor(s: String) = try { Color(android.graphics.Color.parseColor(s)) } catch (_: IllegalArgumentException) { Color(0xFFD9E3E6) }

/** The tasks of the moment, below the turned face: each button with the person's color and name. */
@Composable
fun BotoesDoDia(p: PainelDoDia, aoTocar: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        p.botoes.forEach { b ->
            key(b.id) {
                val entrou = remember { MutableTransitionState(false).apply { targetState = true } }
                AnimatedVisibility(entrou, enter = fadeIn() + slideInVertically(spring(dampingRatio = 0.7f, stiffness = 220f)) { it / 2 }) { Botao(b) { aoTocar(b.id) } }
            }
        }
        if (p.mais > 0) Text("+${p.mais} more after these", color = CALMO, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Botao(b: BotaoDaTarefa, aoTocar: () -> Unit) {
    val c = cor(b.cor)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 92.dp).clip(RoundedCornerShape(24.dp)).background(if (b.feita) Color(0xFF10272D) else c)
            .clickable(role = Role.Button, onClick = aoTocar)
            .clearAndSetSemantics { role = Role.Button; contentDescription = "${b.titulo}, ${b.nome}, ${if (b.feita) "undo" else "mark as done"}"; onClick { aoTocar(); true } }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val tinta = if (b.feita) CLARO else TINTA
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(b.nome, color = if (b.feita) TINTA else c, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).clip(RoundedCornerShape(12.dp)).background(if (b.feita) c else TINTA).padding(horizontal = 10.dp, vertical = 3.dp))
                Text(b.linha, color = tinta, fontSize = 15.sp, maxLines = 1)
            }
            Text(b.titulo, color = tinta.copy(alpha = if (b.feita) 0.75f else 1f), fontSize = 22.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, textDecoration = if (b.feita) TextDecoration.LineThrough else null)
        }
        val forma = RoundedCornerShape(20.dp)
        Row(
            Modifier.size(104.dp, 62.dp).then(if (b.feita) Modifier.border(2.dp, Color(0xFF6F8B94), forma) else Modifier.background(TINTA, forma)),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            if (!b.feita) Canvas(Modifier.size(22.dp)) {
                val w = size.width; val meio = Offset(w * 0.38f, w * 0.75f); val traco = w * 0.14f
                drawLine(c, Offset(w * 0.14f, w * 0.52f), meio, traco, StrokeCap.Round); drawLine(c, meio, Offset(w * 0.86f, w * 0.26f), traco, StrokeCap.Round)
            }
            Text(if (b.feita) "Undo" else "Done", color = if (b.feita) CLARO else Color.White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** The time beside the face, while there is a task on screen. */
@Composable
fun RelogioDoDia(timers: List<LocalDateTime>, modifier: Modifier = Modifier) {
    var agora by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { agora = LocalDateTime.now(); delay(500) } }
    Column(modifier, horizontalAlignment = Alignment.End) {
        Text("%d:%02d".format(Locale.ROOT, (agora.hour + 11) % 12 + 1, agora.minute), color = CLARO, fontSize = 34.sp, fontWeight = FontWeight.Medium)
        Text(agora.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH), color = CALMO, fontSize = 15.sp)
        timers.sorted().take(2).forEach { Text(contagem(agora, it), color = Color(0xFF6BE8FF), fontSize = 22.sp, fontWeight = FontWeight.Medium) }
    }
}

/** What he says or hears, in the band between the smaller face and the buttons. */
@Composable
fun FaixaDaFala(l: Legenda, titulo: String?, altura: Dp, modifier: Modifier = Modifier) {
    val texto = when (l.fase) {
        Fase.PARADO -> titulo.orEmpty()
        Fase.ABRINDO, Fase.OUVINDO -> l.ouvido.ifEmpty { if (l.fase == Fase.OUVINDO) "I'm listening…" else "" }
        Fase.PENSANDO, Fase.FALANDO -> (if (l.semSom && l.fase == Fase.FALANDO) "My sound is off. Press volume up. " else "") + l.dito.ifEmpty { l.ouvido }
    }
    Box(modifier.fillMaxWidth().height(altura).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
        if (texto.isNotEmpty()) Text(texto, color = Color(0xFFD6EEF4), fontSize = if (texto.length > 110) 16.sp else 18.sp, lineHeight = if (texto.length > 110) 20.sp else 23.sp, textAlign = TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis)
    }
}

/** What is left from the day, without voice: one circle per person, in the corner. Tapping shows the list. */
@Composable
fun SinaisDoDia(sinais: List<SinalDaPessoa>, aoAbrir: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.padding(end = 10.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        sinais.forEach { s ->
            Row(
                Modifier.clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button) { aoAbrir(s.id) }.heightIn(min = 56.dp).widthIn(min = 56.dp).padding(horizontal = 6.dp)
                    .clearAndSetSemantics { role = Role.Button; contentDescription = "${s.nome}, ${s.quantas} not done today"; onClick { aoAbrir(s.id); true } },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(Modifier.size(28.dp).alpha(0.85f).background(cor(s.cor), CircleShape), contentAlignment = Alignment.Center) { Text(s.nome.take(1).uppercase(), color = TINTA, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
                Text("${s.quantas}", color = CALMO, fontSize = 17.sp)
            }
        }
    }
}

package br.casa.robo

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
import br.casa.robo.voz.Fase
import br.casa.robo.voz.Legenda

/** What Milo heard and what he answered, below the face. Disappears when the conversation ends. */
@Composable
fun LegendaDaConversa(l: Legenda, modifier: Modifier = Modifier, /** Shares the screen with the routine: takes only what it needs. */ apertada: Boolean = false) {
    // On the way out, keeps the last text until it is fully gone, so it does not blink empty.
    val ultima = remember { arrayOf(l) }
    if (l.fase != Fase.PARADO) ultima[0] = l
    val v = ultima[0]
    Column(
        modifier.fillMaxWidth().heightIn(min = if (apertada) 0.dp else 170.dp).padding(horizontal = 28.dp, vertical = if (apertada) 12.dp else 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        if (v.fase == Fase.OUVINDO && v.ouvido.isEmpty()) Text("Listening…", color = CALMA, fontSize = 22.sp)
        if (v.ouvido.isNotEmpty()) Text("“${v.ouvido}”", color = CALMA, fontSize = 18.sp, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val dito = if (v.fase == Fase.FALANDO || v.fase == Fase.PENSANDO) v.dito else ""
        if (dito.isNotEmpty()) Text(dito, color = CLARA, fontSize = 24.sp, lineHeight = 31.sp, textAlign = TextAlign.Center)
        if (v.semSom && v.fase == Fase.FALANDO) Text("My sound is off. Press volume up.", color = AVISO, fontSize = 20.sp, textAlign = TextAlign.Center)
        if (v.itens.isNotEmpty()) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            v.itens.forEach { Text(it, color = CLARA, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private val CALMA = Color(0xFF8FA3AD)
private val AVISO = Color(0xFFFFC46B)
private val CLARA = Color(0xFFDCE8EC)

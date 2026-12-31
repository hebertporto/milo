package br.casa.robo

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
import br.casa.robo.conversa.QuadroDaRotina

/** The routine below the face: the current step in large type, how much is left and a button. Readable from afar, at a glance. */
@Composable
fun QuadroNaTela(quadros: List<QuadroDaRotina>, aoFazer: (String) -> Unit, aoComecar: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val atual = quadros.firstOrNull { it.comecou }
        if (atual != null) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Cartao).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(atual.nome, color = Apagado, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                val m = atual.minutosParaSair
                if (m != null) Text("$m min to go", color = if (m <= 5) Ambar else Ciano, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                else Text("${atual.passos.count { it.feito } + 1} of ${atual.passos.size}", color = Ciano, fontSize = 20.sp, fontWeight = FontWeight.Medium)
            }
            Text(atual.atual?.texto.orEmpty(), color = Claro, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val feitos = atual.passos.count { it.feito }
            Row(Modifier.fillMaxWidth().semantics { contentDescription = "$feitos of ${atual.passos.size} done" }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                atual.passos.forEach { p -> Box(Modifier.weight(1f).height(8.dp).background(if (p.feito) Verde else if (p == atual.atual) Ciano else Color(0xFF26343A), RoundedCornerShape(4.dp))) }
            }
            val depois = atual.passos.filter { !it.feito && it != atual.atual }
            if (depois.isNotEmpty()) Text("Then: " + depois.joinToString(" · ") { it.texto }, color = Apagado, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            BotaoCheio("Done") { aoFazer(atual.id) }
        }
        quadros.filter { it != atual }.forEach { q -> Acao(if (q.comecou) "Go to ${q.nome}'s morning" else "Start ${q.nome}'s morning") { aoComecar(q.id) } }
    }
}

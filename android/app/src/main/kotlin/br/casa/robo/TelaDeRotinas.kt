package br.casa.robo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.casa.robo.conversa.Folga
import br.casa.robo.conversa.PassoDaRotina
import br.casa.robo.conversa.Rotina
import br.casa.robo.rostos.Pessoa
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as EstiloDeData
import java.util.Locale

private val HORA = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
private val DIA = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

@OptIn(ExperimentalLayoutApi::class)
/** The home's routines, the days without school and the time Milo wakes up. */
@Composable
fun TelaDeRotinas(
    rotinas: List<Rotina>,
    folga: Folga?,
    hoje: LocalDate,
    acorda: LocalTime,
    dorme: LocalTime,
    pessoas: List<Pessoa>,
    aoTestar: (Pessoa) -> Unit,
    aoEditar: (Rotina?) -> Unit,
    aoMudarFolga: (Folga?) -> Unit,
    aoMudarSono: (LocalTime, LocalTime) -> Unit,
    aoSair: () -> Unit,
) = Folha("Routines", "Back", aoSair) {
    if (rotinas.isEmpty()) Text("A routine is a short list of steps before leaving home. Milo says one step at a time and cheers when it is done.", color = Apagado, fontSize = 15.sp)
    for (r in rotinas) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Cartao).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(r.nome, color = Claro, fontSize = 19.sp)
        Text("${r.so?.format(DIA) ?: dias(r.dias)} · ${r.comeca.format(HORA)}${r.sai?.let { " to ${it.format(HORA)}" } ?: " on"}", color = Apagado, fontSize = 15.sp)
        Text(r.passos.joinToString(" · ") { it.texto }, color = Apagado, fontSize = 15.sp)
        Acao("Edit") { aoEditar(r) }
    }
    BotaoCheio("Add a routine") { aoEditar(null) }

    if (pessoas.isNotEmpty()) {
        Secao("Quick test")
        Text("Three small tasks for one person, the next morning Milo sees them. Who is it for?", color = Apagado, fontSize = 15.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { pessoas.forEach { p -> Acao(p.nome) { aoTestar(p) } } }
    }

    Secao("Days off")
    val ativa = folga?.takeIf { it.volta > hoje }
    if (ativa == null) {
        Text("On a day off, Milo skips the routines.", color = Apagado, fontSize = 15.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Acao("Today") { aoMudarFolga(Folga(hoje, hoje.plusDays(1))) }
            Acao("Tomorrow") { aoMudarFolga(Folga(hoje.plusDays(1), hoje.plusDays(2))) }
        }
    } else {
        Text("Off from ${ativa.de.format(DIA)}. Routines are back on:", color = Claro, fontSize = 16.sp)
        Ajuste(ativa.volta.format(DIA), "one day", menos = { if (ativa.volta > ativa.de.plusDays(1)) aoMudarFolga(ativa.copy(volta = ativa.volta.minusDays(1))) }, mais = { aoMudarFolga(ativa.copy(volta = ativa.volta.plusDays(1))) })
        Acao("Cancel the days off") { aoMudarFolga(null) }
    }

    Secao("Milo's sleep")
    Text("Asleep, he does not start conversations. A tap still wakes him, and a routine wakes him earlier.", color = Apagado, fontSize = 15.sp)
    Horario("Wakes up", acorda, passo = 10) { aoMudarSono(it, dorme) }
    Horario("Goes to sleep", dorme, passo = 10) { aoMudarSono(acorda, it) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TelaDaRotina(original: Rotina?, pessoas: List<Pessoa>, aoSalvar: (Rotina) -> Unit, aoApagar: () -> Unit, aoSair: () -> Unit) {
    var r by remember { mutableStateOf(original ?: Rotina(null, "", emptyList())) }
    var novo by remember { mutableStateOf("") }
    var apagando by remember { mutableStateOf(false) }
    fun acrescentar(t: String) {
        // Two steps with the same text would be the same step.
        if (t.isNotBlank() && r.passos.none { it.texto.equals(t.trim(), ignoreCase = true) }) r = r.copy(passos = r.passos + PassoDaRotina(t.trim()))
    }
    Folha(if (original == null) "New routine" else "Edit routine", "Cancel", aoSair) {
        Secao("Who")
        if (pessoas.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pessoas.forEach { p -> Botao(p.nome, p.id == r.pessoa) { r = r.copy(pessoa = p.id, nome = p.nome) } }
        } else Campo(r.nome, "Name", limite = 24) { r = r.copy(nome = it) }
        Text(
            if (r.pessoa != null) "Milo starts when he sees this face." else "Without a registered face, it starts by voice, by touch, or at the time you pick below.",
            color = Apagado, fontSize = 15.sp,
        )

        Secao("Days")
        if (r.so != null) Text("Only on ${r.so!!.format(DIA)}", color = Claro, fontSize = 17.sp)
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DayOfWeek.entries.forEach { d -> Botao(d.getDisplayName(EstiloDeData.SHORT, Locale.US), d in r.dias) { r = r.copy(dias = if (d in r.dias) r.dias - d else r.dias + d) } }
        }

        Secao("Time")
        Horario("Milo pays attention from", r.comeca) { r = r.copy(comeca = it) }
        if (r.sai == null) { Text("No set time to leave: it lasts all day.", color = Apagado, fontSize = 15.sp); Acao("Set a time to leave") { r = r.copy(sai = r.comeca.plusHours(1)) } }
        else { Horario("Leaves home at", r.sai!!) { r = r.copy(sai = it) }; Acao("No set time") { r = r.copy(sai = null) } }
        if (r.chama == null) Acao("Call out if it has not started") { r = r.copy(chama = r.comeca.plusMinutes(10)) }
        else {
            Horario("Not started yet? Calls out at", r.chama!!) { r = r.copy(chama = it) }
            Acao("Do not call out") { r = r.copy(chama = null) }
        }

        Secao("Steps")
        Text("Short works best: “Eat breakfast”. Milo says them in this order.", color = Apagado, fontSize = 15.sp)
        r.passos.forEachIndexed { i, p ->
            fun mudar(novos: List<PassoDaRotina>) { r = r.copy(passos = novos) }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Cartao).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${i + 1}. ${p.texto}", color = Claro, fontSize = 18.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Botao("Tell a parent", p.conferir) { mudar(r.passos.map { if (it == p) p.copy(conferir = !p.conferir) else it }) }
                    if (i > 0) Botao("Move up", false) { mudar(r.passos.toMutableList().apply { removeAt(i); add(i - 1, p) }) }
                    Botao("Remove", false) { mudar(r.passos - p) }
                }
                if (p.conferir) Text("Milo only asks if it is already done. If the answer is unsure, he says to ask a grown-up. Then he tells the first parent or adult he sees.", color = Apagado, fontSize = 14.sp)
            }
        }
        Campo(novo, "New step", limite = 60, aoConcluir = { acrescentar(novo); novo = "" }) { novo = it }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (novo.isNotBlank()) Botao("Add “${novo.trim()}”", true) { acrescentar(novo); novo = "" }
            else SUGESTOES.filter { s -> r.passos.none { it.texto == s } }.forEach { s -> Botao("+ $s", false) { acrescentar(s) } }
        }

        // What is typed and has not become a step yet counts too.
        val pronta = r.copy(nome = r.nome.trim(), passos = if (novo.isBlank()) r.passos else r.passos + PassoDaRotina(novo.trim()))
        val falta = when {
            pronta.nome.isEmpty() -> "Choose who this is for."
            pronta.so == null && pronta.dias.isEmpty() -> "Choose at least one day."
            pronta.passos.isEmpty() -> "Add at least one step."
            pronta.sai?.let { it <= pronta.comeca } == true -> "Leaving has to be after the start."
            pronta.chama?.let { it < pronta.comeca || (pronta.sai != null && it >= pronta.sai!!) } == true -> "The call has to be between the start and leaving."
            else -> null
        }
        if (falta != null) Text(falta, color = Ambar, fontSize = 15.sp)
        BotaoCheio("Save", ligado = falta == null) { aoSalvar(pronta) }
        if (original != null) {
            if (!apagando) Acao("Delete this routine") { apagando = true }
            else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Acao("Delete", Vermelho, aoApagar); Acao("Keep") { apagando = false } }
        }
    }
}

/** Three short tasks to try out, on the next morning Milo wakes up. */
fun testeDaManha(p: Pessoa, agora: LocalDateTime, acorda: LocalTime) = Rotina(
    p.id, p.nome, listOf("Drink a glass of water", "Open the kitchen blinds", "Check if we have milk").map { PassoDaRotina(it) },
    comeca = acorda, sai = null, so = if (agora.toLocalTime() < acorda) agora.toLocalDate() else agora.toLocalDate().plusDays(1), id = "teste",
)

private val SUGESTOES = listOf("Get dressed", "Eat breakfast", "Brush your teeth", "Pack your backpack", "Pack your lunch", "Put on your shoes")

private fun dias(d: Set<DayOfWeek>): String {
    val uteis = DayOfWeek.entries.take(5).toSet()
    return when (d) {
        uteis -> "Monday to Friday"
        DayOfWeek.entries.toSet() -> "Every day"
        else -> d.sorted().joinToString(", ") { it.getDisplayName(EstiloDeData.SHORT, Locale.US) }
    }
}

@Composable
private fun Secao(texto: String) = Text(texto, color = Claro, fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 14.dp))

@Composable
private fun Horario(texto: String, hora: LocalTime, passo: Long = 5, aoMudar: (LocalTime) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(texto, color = Apagado, fontSize = 15.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Acao("−1 h") { aoMudar(hora.minusHours(1)) }
        Ajuste(hora.format(HORA), "$passo minutes", { aoMudar(hora.minusMinutes(passo)) }, { aoMudar(hora.plusMinutes(passo)) }, Modifier.weight(1f))
        Acao("+1 h") { aoMudar(hora.plusHours(1)) }
    }
}

@Composable
private fun Ajuste(valor: String, quanto: String, menos: () -> Unit, mais: () -> Unit, modifier: Modifier = Modifier) =
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.semantics { contentDescription = "Less $quanto" }) { Acao("−", aoClicar = menos) }
        Text(valor, color = Claro, fontSize = 18.sp, maxLines = 1)
        Box(Modifier.semantics { contentDescription = "More $quanto" }) { Acao("+", aoClicar = mais) }
    }

@Composable
private fun Campo(valor: String, nome: String, limite: Int, aoConcluir: () -> Unit = {}, aoMudar: (String) -> Unit) = BasicTextField(
    valor, { aoMudar(it.take(limite)) }, singleLine = true,
    textStyle = TextStyle(color = Claro, fontSize = 20.sp), cursorBrush = SolidColor(Ciano),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions(onDone = { aoConcluir() }),
    modifier = Modifier.fillMaxWidth().semantics { contentDescription = nome },
    decorationBox = { campo ->
        Box(Modifier.clip(RoundedCornerShape(16.dp)).background(Cartao).border(1.dp, Color(0xFF34454C), RoundedCornerShape(16.dp)).padding(16.dp)) {
            if (valor.isEmpty()) Text(nome, color = Apagado, fontSize = 20.sp)
            campo()
        }
    },
)

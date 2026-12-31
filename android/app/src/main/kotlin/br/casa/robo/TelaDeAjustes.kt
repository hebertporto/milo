package br.casa.robo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.casa.robo.conversa.Ritmo
import br.casa.robo.rostos.Pessoa
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val Ciano = Color(0xFF6BE8FF)
internal val Verde = Color(0xFF7CF2A4)
internal val Ambar = Color(0xFFFFD27A)
internal val Vermelho = Color(0xFFFF8A80)
internal val Claro = Color(0xFFDCE8EC)
internal val Apagado = Color(0xFF8FA3AD)
internal val Cartao = Color(0xFF12191C)

@Composable
fun TelaDeAjustes(
    pessoas: List<Pessoa>,
    abreAoLigar: Boolean,
    ritmo: Ritmo,
    aoMudarRitmo: (Ritmo) -> Unit,
    heyMilo: Boolean,
    aoMudarHeyMilo: (Boolean) -> Unit,
    aoAbrirRotinas: () -> Unit,
    aoCadastrar: (Pessoa?) -> Unit,
    aoApagar: (Pessoa) -> Unit,
    aoTrocarPin: (String) -> Unit,
    aoTrocarTelaInicial: () -> Unit,
    aoSair: () -> Unit,
    /** "192.168.0.10", or null without a paired computer. */
    computador: String? = null,
    aoParear: suspend (codigo: String, endereco: String) -> Pareamento = { _, _ -> Pareamento.NAO_ACHOU },
    aoTestarComputador: suspend () -> Boolean = { false },
    aoEsquecerComputador: () -> Unit = {},
) {
    var apagando by remember { mutableStateOf<String?>(null) }
    var trocandoPin by remember { mutableStateOf(false) }
    if (trocandoPin) {
        NovoPin("Choose a new PIN", aoCriar = { aoTrocarPin(it); trocandoPin = false }, aoSair = { trocandoPin = false })
        return
    }
    Folha("Settings", "Done", aoSair) {
        Titulo("Family")
        Text(
            if (pessoas.isEmpty()) "Milo does not know anyone yet. Add the first person so he can say hi by name."
            else "Milo looks for these faces while he is awake.",
            color = Apagado, fontSize = 15.sp,
        )
        for (p in pessoas) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Cartao).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(46.dp).background(Color(0xFF1F3B43), CircleShape), contentAlignment = Alignment.Center) {
                    Text(p.nome.take(1).uppercase(), color = Ciano, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                }
                Column(Modifier.weight(1f)) {
                    Text(p.nome, color = Claro, fontSize = 19.sp)
                    Text(if (p.assinaturas.isEmpty()) "Needs a new face scan" else p.papel.texto, color = if (p.assinaturas.isEmpty()) Ambar else Apagado, fontSize = 14.sp)
                }
            }
            if (apagando == p.id) {
                Text("Delete ${p.nome}? Milo forgets this face for good.", color = Claro, fontSize = 15.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Acao("Delete", Vermelho) { apagando = null; aoApagar(p) }
                    Acao("Keep") { apagando = null }
                }
            } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Acao("Scan again") { aoCadastrar(p) }
                Acao("Delete") { apagando = p.id }
            }
        }
        BotaoCheio("Add a person") { aoCadastrar(null) }
        Spacer(Modifier.height(10.dp))
        Titulo("Routines")
        Text("Steps before leaving home, days off, and when Milo sleeps.", color = Apagado, fontSize = 15.sp)
        Acao("Open routines", aoClicar = aoAbrirRotinas)
        Spacer(Modifier.height(10.dp))
        Titulo("Saying hi")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Ritmo.entries.forEach { r -> Botao(r.texto, r == ritmo) { aoMudarRitmo(r) } } }
        Text(ritmo.explicacao, color = Apagado, fontSize = 15.sp)
        Spacer(Modifier.height(10.dp))
        Titulo("Hey Milo")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Botao("On", heyMilo) { aoMudarHeyMilo(true) }; Botao("Off", !heyMilo) { aoMudarHeyMilo(false) } }
        Text(if (heyMilo) "Say \"Hey Milo\", \"Hi Milo\" or \"Hello Milo\". When you are in front of him, \"Milo\" is enough. Wait for his face to change, then talk. While he waits, the sound stays on this phone and is not saved." else "Tap Milo's face to talk to him.", color = Apagado, fontSize = 15.sp)
        Spacer(Modifier.height(10.dp))
        Titulo("Home computer")
        ComputadorDeCasa(computador, aoParear, aoTestarComputador, aoEsquecerComputador)
        Spacer(Modifier.height(10.dp))
        Titulo("Phone")
        Acao(if (abreAoLigar) "Stop opening when the phone starts" else "Open when the phone starts", aoClicar = aoTrocarTelaInicial)
        Acao("Change PIN") { trocandoPin = true }
        Text("Faces stay on this phone, as numbers. No photos are saved.", color = Apagado, fontSize = 13.sp)
    }
}

@Composable
internal fun ComputadorDeCasa(computador: String?, aoParear: suspend (String, String) -> Pareamento, aoTestar: suspend () -> Boolean, aoEsquecer: () -> Unit) {
    var codigo by remember { mutableStateOf("") }
    var endereco by remember { mutableStateOf("") }
    var nota by remember { mutableStateOf("") }
    var ocupado by remember { mutableStateOf(false) }
    val escopo = rememberCoroutineScope()
    Text(
        if (computador == null) "It is Milo's brain: it works out what people mean and answers. Run \"milo pair\" on the computer and type the 8 numbers here. This app sends your words only to that computer. Android's speech recognizer may use the internet."
        else "Connected to $computador. Milo sends it the words he hears after you call him and the last three answers. When you ask about reminders, shopping or this phone, he sends that too. Never faces or sound.",
        color = Apagado, fontSize = 15.sp,
    )
    if (computador == null) {
        Campo("8-digit code", codigo, KeyboardType.Number) { codigo = it.filter(Char::isDigit).take(8) }
        Campo("Address (only if Milo can't find it)", endereco, KeyboardType.Uri) { endereco = it.trim().take(60) }
        BotaoCheio(if (ocupado) "Connecting…" else "Connect", ligado = codigo.length == 8 && !ocupado) {
            ocupado = true; nota = ""
            escopo.launch { try { nota = aoParear(codigo, endereco).texto; codigo = "" } finally { ocupado = false } }
        }
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Acao(if (ocupado) "Testing…" else "Test") {
            if (!ocupado) { ocupado = true; escopo.launch { try { nota = if (aoTestar()) "It is working." else "No answer from the home computer." } finally { ocupado = false } } }
        }
        Acao("Disconnect") { nota = ""; aoEsquecer() }
    }
    if (nota.isNotEmpty()) Text(nota, color = Claro, fontSize = 15.sp)
}

@Composable
private fun Campo(rotulo: String, valor: String, teclado: KeyboardType, aoMudar: (String) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(rotulo, color = Apagado, fontSize = 14.sp)
    BasicTextField(
        valor, aoMudar, singleLine = true, textStyle = TextStyle(color = Claro, fontSize = 20.sp), cursorBrush = SolidColor(Ciano),
        keyboardOptions = KeyboardOptions(keyboardType = teclado, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Cartao).padding(horizontal = 16.dp, vertical = 14.dp).semantics { contentDescription = rotulo },
    )
}

/** Asks for the PIN, or creates one the first time. */
@Composable
fun TelaDoPin(cofre: Cofre, aoAbrir: () -> Unit, aoSair: () -> Unit) {
    if (!cofre.temPin) {
        NovoPin("Create a PIN", aoCriar = { cofre.criar(it); aoAbrir() }, aoSair = aoSair)
        return
    }
    var erro by remember { mutableStateOf("") }
    var espera by remember { mutableLongStateOf(cofre.espera) }
    val escopo = rememberCoroutineScope()
    LaunchedEffect(espera > 0) { while (espera > 0) { delay(500); espera = cofre.espera }; erro = "" }
    Teclado(
        "Enter your PIN", if (espera > 0) "Too many tries. Wait ${(espera + 999) / 1000} s" else erro, travado = espera > 0, aoSair = aoSair,
    ) { pin ->
        escopo.launch {
            if (withContext(Dispatchers.Default) { cofre.abrir(pin) }) aoAbrir()
            else { erro = "That is not the PIN"; espera = cofre.espera }
        }
    }
}

@Composable
private fun NovoPin(titulo: String, aoCriar: (String) -> Unit, aoSair: () -> Unit) {
    var primeiro by remember { mutableStateOf<String?>(null) }
    var erro by remember { mutableStateOf("It protects the family list and these settings") }
    Teclado(if (primeiro == null) titulo else "Enter it again", erro, travado = false, aoSair = aoSair) { pin ->
        when (primeiro) {
            null -> { primeiro = pin; erro = "To make sure it is right" }
            pin -> aoCriar(pin)
            else -> { primeiro = null; erro = "They did not match. Start over" }
        }
    }
}

@Composable
private fun Teclado(titulo: String, nota: String, travado: Boolean, aoSair: () -> Unit, aoCompletar: (String) -> Unit) {
    var digitos by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(Color.Black).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(titulo, color = Claro, fontSize = 26.sp)
        Text(nota, color = Apagado, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp).heightIn(min = 24.dp))
        Row(Modifier.padding(vertical = 28.dp).semantics { contentDescription = "${digitos.length} of 4 digits" }, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(4) { Box(Modifier.size(16.dp).background(if (it < digitos.length) Ciano else Color(0xFF26343A), CircleShape)) }
        }
        for (linha in listOf("123", "456", "789", "←0")) Row(Modifier.padding(vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            for (t in linha) Box(
                Modifier.size(72.dp).clip(CircleShape).background(Cartao).clickable(enabled = !travado, role = Role.Button, onClickLabel = if (t == '←') "Erase" else null) {
                    if (t == '←') digitos = digitos.dropLast(1)
                    else if (digitos.length < 4) {
                        digitos += t
                        if (digitos.length == 4) { val pin = digitos; digitos = ""; aoCompletar(pin) }
                    }
                },
                contentAlignment = Alignment.Center,
            ) { Text(t.toString(), color = if (travado) Apagado else Claro, fontSize = 26.sp) }
            if (linha.length == 2) Box(Modifier.size(72.dp).clip(CircleShape).clickable(role = Role.Button, onClick = aoSair), contentAlignment = Alignment.Center) { Text("Cancel", color = Apagado, fontSize = 15.sp) }
        }
    }
}

@Composable
internal fun Folha(titulo: String, sair: String, aoSair: () -> Unit, conteudo: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Color.Black).imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 36.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(titulo, color = Claro, fontSize = 30.sp, modifier = Modifier.weight(1f))
            Box(Modifier.clip(RoundedCornerShape(22.dp)).clickable(role = Role.Button, onClick = aoSair).heightIn(min = 48.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) { Text(sair, color = Ciano, fontSize = 17.sp) }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = conteudo)
    }
}

@Composable
private fun Titulo(texto: String) = Text(texto, color = Claro, fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))

@Composable
internal fun BotaoCheio(texto: String, ligado: Boolean = true, aoClicar: () -> Unit) = Box(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(if (ligado) Ciano else Color(0xFF26343A))
        .clickable(enabled = ligado, role = Role.Button, onClick = aoClicar).heightIn(min = 56.dp).padding(horizontal = 20.dp),
    contentAlignment = Alignment.Center,
) { Text(texto, color = if (ligado) Color.Black else Apagado, fontSize = 18.sp, fontWeight = FontWeight.Medium) }

@Composable
internal fun Acao(texto: String, cor: Color = Claro, aoClicar: () -> Unit) = Box(
    Modifier.clip(RoundedCornerShape(24.dp)).border(1.dp, Color(0xFF34454C), RoundedCornerShape(24.dp))
        .clickable(role = Role.Button, onClick = aoClicar).heightIn(min = 48.dp).padding(horizontal = 18.dp),
    contentAlignment = Alignment.Center,
) { Text(texto, color = cor, fontSize = 16.sp) }

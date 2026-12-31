package br.casa.robo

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
import br.casa.robo.camera.Captura
import br.casa.robo.rostos.Comparador
import br.casa.robo.rostos.EstadoDoGuia
import br.casa.robo.rostos.Papel
import br.casa.robo.rostos.Passo
import br.casa.robo.rostos.Pessoa
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** Name, guided steps with the camera open and, at the end, a confirmation. Nothing is saved before tapping Save. */
@Composable
fun TelaDeCadastro(
    refazendo: Pessoa?,
    pessoas: List<Pessoa>,
    captura: StateFlow<Captura>,
    falha: StateFlow<String?>,
    pedirCamera: ((Boolean) -> Unit) -> Unit,
    /** Clears what was left from the previous enrollment, before showing any step. */
    aoComecar: () -> Unit,
    aoLigar: (PreviewView) -> Unit,
    aoPular: () -> Unit,
    aoSalvar: (Pessoa) -> Unit,
    aoSair: () -> Unit,
    aoPararCamera: () -> Unit,
) {
    var nome by remember { mutableStateOf(refazendo?.nome ?: "") }
    var papel by remember { mutableStateOf(refazendo?.papel ?: if (pessoas.isEmpty()) Papel.RESPONSAVEL else Papel.CRIANCA) }
    var gravando by remember { mutableStateOf(false) }
    var recusou by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose(aoPararCamera) }

    if (!gravando) {
        QuemE(nome, papel, refazendo != null, recusou, pessoas.any { it.id != refazendo?.id && it.nome.equals(nome.trim(), ignoreCase = true) }, { nome = it }, { papel = it }, aoSair) {
            pedirCamera { sim -> recusou = !sim; if (sim) { aoComecar(); gravando = true } }
        }
        return
    }
    val c by captura.collectAsState()
    val problema by falha.collectAsState()
    if (c.guia.pronto) {
        val parecido = remember(c) { pessoas.filter { p -> p.id != refazendo?.id && c.assinaturas.any { Comparador.nota(it, p) >= Comparador.CERTO } }.firstOrNull() }
        Confirmacao(
            nome.trim(), c.recortes, parecido,
            aoSalvar = { aoSalvar(Pessoa(refazendo?.id ?: UUID.randomUUID().toString(), nome.trim(), papel, c.assinaturas)) },
            aoRefazer = { gravando = false }, aoSair = aoSair,
        )
        // The camera is no longer needed: it turns off while the person decides.
        LaunchedEffect(Unit) { aoPararCamera() }
    } else Guia(nome.trim(), c.guia, problema, aoPular, aoSair) {
        AndroidView(
            factory = { ctx ->
                // TextureView, so the round crop works.
                PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; scaleType = PreviewView.ScaleType.FILL_CENTER; aoLigar(this) }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
internal fun QuemE(
    nome: String, papel: Papel, refazendo: Boolean, recusou: Boolean, repetido: Boolean,
    aoMudarNome: (String) -> Unit, aoMudarPapel: (Papel) -> Unit, aoSair: () -> Unit, aoComecar: () -> Unit,
) {
    val foco = LocalFocusManager.current
    Folha(if (refazendo) "Scan again" else "Who is this?", "Cancel", aoSair) {
        Text("Name", color = Apagado, fontSize = 15.sp)
        BasicTextField(
            nome, { aoMudarNome(it.take(24)) }, singleLine = true,
            textStyle = TextStyle(color = Claro, fontSize = 24.sp), cursorBrush = SolidColor(Ciano),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { foco.clearFocus() }),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Name" },
            decorationBox = { campo -> Box(Modifier.clip(RoundedCornerShape(16.dp)).background(Cartao).border(1.dp, Color(0xFF34454C), RoundedCornerShape(16.dp)).padding(18.dp)) { campo() } },
        )
        if (repetido) Text("Someone already has this name. Use another one, so Milo does not mix you up.", color = Ambar, fontSize = 15.sp)
        Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Papel.entries.forEach { p -> Botao(p.texto, p == papel) { aoMudarPapel(p) } }
        }
        Text("Next, Milo looks at your face from a few angles. It takes about 20 seconds. Stand in good light, about an arm away from the phone.", color = Claro, fontSize = 17.sp)
        Text("Milo keeps numbers that describe the face, only on this phone. No photos are saved.", color = Apagado, fontSize = 14.sp)
        if (recusou) Text("Milo needs the camera for this. If Android does not ask again, turn it on in Settings > Apps > Milo > Permissions.", color = Ambar, fontSize = 15.sp)
        Spacer(Modifier.height(4.dp))
        BotaoCheio("Start", ligado = nome.isNotBlank() && !repetido) { foco.clearFocus(); aoComecar() }
    }
}

@Composable
internal fun Guia(nome: String, e: EstadoDoGuia, problema: String?, aoPular: () -> Unit, aoSair: () -> Unit, camera: @Composable () -> Unit) {
    val toque = LocalHapticFeedback.current
    LaunchedEffect(e.passo, e.confirmado) { if (e.confirmado) toque.performHapticFeedback(HapticFeedbackType.LongPress) }
    Column(Modifier.fillMaxSize().background(Color.Black).padding(top = 36.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Step ${e.passo.ordinal + 1} of ${Passo.entries.size}", color = Apagado, fontSize = 15.sp)
        Row(Modifier.padding(top = 12.dp, bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in Passo.entries) Box(Modifier.size(width = 36.dp, height = 6.dp).background(if (p in e.feitos) Verde else if (p == e.passo) Ciano else Color(0xFF26343A), CircleShape))
        }
        Mira(e, camera)
        Spacer(Modifier.height(22.dp))
        Text(
            if (e.confirmado) "Got it!" else e.passo.texto, color = if (e.confirmado) Verde else Claro,
            fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp),
        )
        Text(
            problema ?: when {
                e.confirmado -> " "
                e.aviso != null -> e.aviso!!.texto
                else -> "Perfect, stay like that"
            },
            color = if (e.aviso == null && problema == null) Verde else Ambar, fontSize = 19.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp).heightIn(min = 52.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Acao("Cancel", aoClicar = aoSair)
            if (e.podePular) Acao("Skip this step", aoClicar = aoPular)
        }
    }
}

/** The camera in a circle. The bright dot shows where the face points; the dashed ring is where it must get to. */
@Composable
private fun Mira(e: EstadoDoGuia, camera: @Composable () -> Unit) {
    val mola = spring<Float>(dampingRatio = 0.85f, stiffness = 180f)
    val x by animateFloatAsState((e.pontoX ?: 0f).coerceIn(-1.6f, 1.6f), mola, label = "x")
    val y by animateFloatAsState((e.pontoY ?: 0f).coerceIn(-1.6f, 1.6f), mola, label = "y")
    val progresso by animateFloatAsState(e.progresso, spring(stiffness = 120f), label = "progresso")
    val selo by animateFloatAsState(if (e.confirmado) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 380f), label = "selo")
    val pulso by rememberInfiniteTransition(label = "pulso").animateFloat(0f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulso")
    Box(Modifier.size(320.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(268.dp).clip(CircleShape).background(Cartao)) { camera() }
        Canvas(Modifier.fillMaxSize()) {
            val raio = 268.dp.toPx() / 2
            val anel = raio + 11.dp.toPx()
            val canto = Offset(center.x - anel, center.y - anel)
            val lado = androidx.compose.ui.geometry.Size(anel * 2, anel * 2)
            drawCircle(Color(0xFF26343A), anel, style = Stroke(7.dp.toPx()))
            drawArc(if (e.confirmado) Verde else Ciano, -90f, 360f * progresso, false, canto, lado, style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
            // The target sits halfway between the center and the edge: near the edge, a hand or hair would cover it.
            val alcance = raio * 0.72f
            if (!e.confirmado) {
                val alvo = Offset(center.x + e.passo.alvoX * alcance, center.y + e.passo.alvoY * alcance)
                val r = 24.dp.toPx() + pulso * 4.dp.toPx()
                drawCircle(Color.Black.copy(alpha = 0.35f), r, alvo)
                drawCircle(Ciano, r, alvo, style = Stroke(4.dp.toPx()))
                if (e.passo.alvoX != 0f || e.passo.alvoY != 0f) seta(e.passo.alvoX, e.passo.alvoY, alcance, pulso)
                if (e.pontoX != null) {
                    val ponto = Offset(center.x + x * alcance, center.y + y * alcance)
                    drawCircle(Color.Black.copy(alpha = 0.5f), 13.dp.toPx(), ponto)
                    drawCircle(if (e.aviso == null) Verde else Color.White, 10.dp.toPx(), ponto)
                }
            }
            if (selo > 0.01f) {
                val s = 46.dp.toPx() * selo
                drawCircle(Verde, s, center)
                val t = Stroke(8.dp.toPx() * selo, cap = StrokeCap.Round)
                drawLine(Color.Black, center + Offset(-s * .42f, s * .02f), center + Offset(-s * .1f, s * .34f), t.width, StrokeCap.Round)
                drawLine(Color.Black, center + Offset(-s * .1f, s * .34f), center + Offset(s * .44f, -s * .3f), t.width, StrokeCap.Round)
            }
        }
    }
}

private fun DrawScope.seta(dx: Float, dy: Float, alcance: Float, pulso: Float) {
    val ponta = Offset(center.x + dx * alcance * (0.50f + 0.08f * pulso), center.y + dy * alcance * (0.50f + 0.08f * pulso))
    val a = 14.dp.toPx()
    for (lado in listOf(-1f, 1f)) drawLine(Ciano, ponta, Offset(ponta.x - dx * a + dy * a * lado, ponta.y - dy * a + dx * a * lado), 5.dp.toPx(), StrokeCap.Round)
}

@Composable
internal fun Confirmacao(nome: String, recortes: Map<Passo, Bitmap>, parecido: Pessoa?, aoSalvar: () -> Unit, aoRefazer: () -> Unit, aoSair: () -> Unit) {
    Folha("I know you now, $nome!", "Cancel", aoSair) {
        Text("Milo checked with a fresh look and recognized you. Is this you in every picture?", color = Claro, fontSize = 17.sp)
        for (fila in Passo.entries.mapNotNull { recortes[it] }.chunked(3)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (b in fila) Image(b.asImageBitmap(), null, Modifier.size(98.dp).clip(RoundedCornerShape(16.dp)))
        }
        if (parecido != null) Text("This face looks a lot like ${parecido.nome}. If it is the same person, cancel and use Scan again. If not, Milo may be unsure between you two.", color = Ambar, fontSize = 16.sp)
        Text("These pictures are not saved.", color = Apagado, fontSize = 14.sp)
        BotaoCheio("Save $nome", aoClicar = aoSalvar)
        Acao("Do it again", aoClicar = aoRefazer)
    }
}

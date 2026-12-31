package br.casa.robo

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.casa.robo.conversa.QuadroDaRotina
import br.casa.robo.conversa.PainelDoDia
import br.casa.robo.olhos.Humor
import br.casa.robo.olhos.Mola
import br.casa.robo.olhos.Rosto
import br.casa.robo.voz.Fase
import br.casa.robo.voz.Legenda
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.time.Duration
import java.time.LocalDateTime

@Composable
fun TelaDoRosto(
    rosto: Rosto,
    medidor: MedidorDeQuadros,
    situacao: Situacao?,
    legendas: StateFlow<Legenda>,
    passo: () -> Int,
    aoTocar: () -> Unit,
    camera: StateFlow<String?>,
    aoAbrirAjustes: () -> Unit,
    ligacao: StateFlow<Ligacao>,
    /** When each timer rings. */
    timers: StateFlow<List<LocalDateTime>>,
    quadros: List<QuadroDaRotina>,
    aoFazer: (String) -> Unit,
    aoComecar: (String) -> Unit,
    painelDoDia: PainelDoDia = PainelDoDia(),
    aoTocarTarefa: (String) -> Unit = {},
    aoAbrirSinal: (String) -> Unit = {},
    /** Tap on the face: call the robot to talk. */
    aoChamar: () -> Unit,
) {
    var painel by remember { mutableStateOf(false) }
    var toques by remember { mutableIntStateOf(0) }
    var humor by remember { mutableStateOf(rosto.humor) }
    val legenda by legendas.collectAsState()
    var alturaDaLegenda by remember { mutableIntStateOf(0) }
    var alturaDoPainel by remember { mutableIntStateOf(0) }
    // How much of the panel counts: the face moves up and down with it, without jumping.
    val ocupado = animateFloatAsState(if (painel) alturaDoPainel.toFloat() else alturaDaLegenda.toFloat(), spring(dampingRatio = 0.8f, stiffness = 120f), label = "espaço do painel")

    val comTarefas = painelDoDia.botoes.isNotEmpty()
    // While there is a task, he looks at the list.
    LaunchedEffect(comTarefas) { rosto.fixar(if (comTarefas) floatArrayOf(0.6f, 1f) else null) }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black)
            .combinedClickable(
                remember { MutableInteractionSource() }, indication = null,
                onClickLabel = "Talk to Milo", onLongClickLabel = "Open the panel",
                onLongClick = { painel = true; toques++; aoTocar() },
                onClick = { if (painel) painel = false else aoChamar() },
            ),
    ) {
        RostoAnimado(rosto, passo, comTarefas, ocupado = { ocupado.value }) { if (humor != rosto.humor) humor = rosto.humor }
        SinalDaLigacao(ligacao, apagado = situacao?.cuidado?.dormir == true, Modifier.align(if (comTarefas) Alignment.TopEnd else Alignment.TopCenter).padding(end = if (comTarefas) 22.dp else 0.dp))
        // The measurements of the approved design, on a 360 by 740 screen.
        val k = maxWidth / 360.dp
        if (comTarefas) {
            val fins by timers.collectAsState()
            RelogioDoDia(fins, Modifier.align(Alignment.TopEnd).padding(top = 104.dp * k, end = 18.dp))
            FaixaDaFala(legenda, if (situacao?.perdendoCarga == true && painelDoDia.titulo == null) "Battery ${situacao.carga}% and going down. Check the charger." else painelDoDia.titulo, 104.dp * k, Modifier.align(Alignment.TopCenter).padding(top = 270.dp * k))
            if (!painel) BotoesDoDia(painelDoDia, aoTocarTarefa, Modifier.align(Alignment.BottomCenter))
        } else if (!painel && legenda.fase == Fase.PARADO && quadros.isEmpty() && situacao?.cuidado?.dormir != true && painelDoDia.sinais.isNotEmpty()) SinaisDoDia(painelDoDia.sinais, aoAbrirSinal, Modifier.align(Alignment.BottomEnd))
        AnimatedVisibility(!painel && !comTarefas, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            // The height follows what is showing: caption, routine, both or nothing.
            Column(Modifier.onSizeChanged { alturaDaLegenda = it.height }) {
                Contagens(timers)
                AnimatedVisibility(legenda.fase != Fase.PARADO, enter = fadeIn(), exit = fadeOut()) { LegendaDaConversa(legenda, apertada = quadros.isNotEmpty()) }
                if (situacao?.perdendoCarga == true && !situacao.cuidado.dormir) Text(
                    "Battery ${situacao.carga}% and going down. Check the charger.", color = Color(0xFFFFC46B), fontSize = 18.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 14.dp),
                )
                if (quadros.isNotEmpty()) QuadroNaTela(quadros, aoFazer, aoComecar)
            }
        }
        AnimatedVisibility(painel, Modifier.align(Alignment.BottomCenter), enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
            Painel(
                Modifier.onSizeChanged { alturaDoPainel = it.height },
                humor, medidor, situacao,
                onHumor = { toques++; aoTocar(); rosto.pedirHumor(it) },
                onPiscar = { toques++; aoTocar(); rosto.pedirPiscada() },
                camera, onAjustes = aoAbrirAjustes,
            )
        }
    }

    // The panel disappears by itself so it does not sit still on the AMOLED screen.
    if (painel) LaunchedEffect(toques) { delay(12_000); painel = false }
}

/** The running timers: whoever asked sees it counting. */
@Composable
private fun Contagens(timers: StateFlow<List<LocalDateTime>>) {
    val fins by timers.collectAsState()
    if (fins.isEmpty()) return
    var agora by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { agora = LocalDateTime.now(); delay(250) } }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)) {
        fins.sorted().take(3).forEach { Text(contagem(agora, it), color = Color(0xFF6BE8FF), fontSize = 34.sp, fontWeight = FontWeight.Medium) }
    }
}

internal fun contagem(agora: LocalDateTime, fim: LocalDateTime): String {
    val s = ((Duration.between(agora, fim).toMillis() + 999) / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** A dot and a word above the face: you can tell, without opening anything, whether Milo reaches the model. */
@Composable
private fun SinalDaLigacao(ligacoes: StateFlow<Ligacao>, apagado: Boolean, modifier: Modifier) {
    val l by ligacoes.collectAsState()
    // Always on screen: moves a little so it does not burn into the AMOLED.
    var volta by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); volta++ } }
    val cor = when (l) { Ligacao.LIGADO -> Color(0xFF5BD68A); Ligacao.PROCURANDO -> Color(0xFF8FA3AD); else -> Color(0xFFFFC46B) }
    Row(
        modifier.padding(top = 22.dp).offset(((volta % 7 - 3) * 5).dp, (volta % 5 * 3).dp).alpha(if (apagado) 0.35f else if (l == Ligacao.LIGADO) 0.75f else 1f),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Filled when connected, hollow when not: color is not the only difference.
        Box(Modifier.size(11.dp).clip(CircleShape).then(if (l == Ligacao.LIGADO) Modifier.background(cor) else Modifier.border(2.dp, cor, CircleShape)))
        Text(l.texto, color = cor, fontSize = 15.sp)
    }
}

@Composable
private fun RostoAnimado(rosto: Rosto, passo: () -> Int, virado: Boolean, ocupado: () -> Float, aposQuadro: () -> Unit) {
    val pintor = remember { PintorDoRosto() }
    val encaixe = remember { Mola(if (virado) 1f else 0f, 0.62f, 0.8f) }
    val giro = remember { Mola(if (virado) PintorDoRosto.GIRO else 0f, 0.9f, 0.75f) }
    SideEffect { encaixe.alvo = if (virado) 1f else 0f }
    // Read only in the draw phase: Compose redraws every frame without recomposing anything.
    var quadro by remember { mutableLongStateOf(0L) }
    LaunchedEffect(rosto) {
        var anterior = 0L
        var pulados = 0
        while (true) withFrameNanos { agora ->
            // To save heat, lets screen refreshes pass without computing or drawing.
            if (++pulados < passo()) return@withFrameNanos
            pulados = 0
            if (anterior != 0L) {
                val dt = ((agora - anterior) / 1e9f).coerceIn(0f, 0.1f)
                rosto.avancar(dt)
                encaixe.avancar(dt)
                giro.alvo = encaixe.alvo * PintorDoRosto.GIRO; giro.avancar(dt)
            }
            anterior = agora
            quadro = agora
            aposQuadro()
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        quadro
        drawIntoCanvas { pintor.desenhar(it.nativeCanvas, size.width, size.height, rosto.quadro, livre = size.height - ocupado(), encaixe = encaixe.valor, giro = giro.valor) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Painel(
    modifier: Modifier,
    humor: Humor,
    medidor: MedidorDeQuadros,
    situacao: Situacao?,
    onHumor: (Humor) -> Unit,
    onPiscar: () -> Unit,
    camera: StateFlow<String?>,
    onAjustes: () -> Unit,
) {
    val vendo by camera.collectAsState()
    Column(
        modifier.fillMaxWidth().background(Color(0xD9000000)).padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Humor.entries.forEach { h -> Botao(h.nome, h == humor) { onHumor(h) } }
            Botao("Blink", false, onPiscar)
            Botao("Settings", false, onAjustes)
        }
        val r = medidor.resumo
        Text(
            if (r == null) "Measuring frames…"
            else "%.0f frames per second · %d dropped in 5 s".format(r.porSegundo, r.perdidos),
            color = Color(0xFF8FA3AD), fontSize = 13.sp,
        )
        if (situacao != null) Text(descrever(situacao), color = Color(0xFF8FA3AD), fontSize = 13.sp, textAlign = TextAlign.Center)
        vendo?.let { Text(it, color = Color(0xFF8FA3AD), fontSize = 13.sp, textAlign = TextAlign.Center) }
    }
}

private fun descrever(s: Situacao): String {
    val graus = if (s.temperatura.isNaN()) "no temperature reading" else "%.0f °C".format(s.temperatura)
    val estado = when {
        s.cuidado.calor == Calor.QUENTE -> "hot, sleeping until it cools"
        s.cuidado.calor == Calor.MORNO -> "warm, saving power"
        s.cuidado.noite -> "night"
        else -> "normal"
    }
    return "Battery $graus, ${s.carga}% ${if (s.naTomada) "plugged in" else "unplugged"} · $estado"
}

@Composable
internal fun Botao(texto: String, ativo: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(22.dp)).background(if (ativo) Color(0xFF6BE8FF) else Color(0xFF1B2529))
            .clickable(role = Role.Button, onClick = onClick).heightIn(min = 44.dp).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(texto, color = if (ativo) Color.Black else Color(0xFFDCE8EC), fontSize = 15.sp) }
}

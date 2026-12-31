package br.casa.robo.rostos

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Where the face points, in proportions of the face itself. Independent of distance and of a tilted head.
 * [giro] grows to the image's right; [subida] grows downward.
 */
data class Pose(val giro: Float, val subida: Float) {
    companion object {
        /** Ten numbers: eye, eye, nose, mouth corner, mouth corner, from the image's left to right. */
        fun de(p: FloatArray): Pose {
            val ex = p[2] - p[0]; val ey = p[3] - p[1]
            val d = hypot(ex, ey).coerceAtLeast(1e-3f)
            val ux = ex / d; val uy = ey / d
            val olhoX = (p[0] + p[2]) / 2; val olhoY = (p[1] + p[3]) / 2
            val bocaX = (p[6] + p[8]) / 2 - olhoX; val bocaY = (p[7] + p[9]) / 2 - olhoY
            val narizX = p[4] - olhoX; val narizY = p[5] - olhoY
            // Height of the nose between eyes and mouth, and how far it leaves the line joining the two.
            val altura = -bocaX * uy + bocaY * ux
            val t = (-narizX * uy + narizY * ux) / (if (abs(altura) < 1e-3f) 1e-3f else altura)
            return Pose((ux * (narizX - bocaX * t) + uy * (narizY - bocaY * t)) / d, t)
        }
    }
}

/** Target in screen units: x to the right, y down. */
enum class Passo(val texto: String, val alvoX: Float, val alvoY: Float) {
    FRENTE("Look at the camera", 0f, 0f),
    DIREITA("Slowly turn your face to the right", 1f, 0f),
    ESQUERDA("Now to the left", -1f, 0f),
    CIMA("Lift your chin a little", 0f, -1f),
    BAIXO("Lower your chin a little", 0f, 1f),
    CONFERIR("Look at the camera again", 0f, 0f),
}

/** What is still needed for the image to be usable. */
enum class Aviso(val texto: String) {
    PROCURANDO("Looking for your face"),
    SO_UM("One person at a time, please"),
    MAIS_PERTO("Come a little closer"),
    MAIS_LONGE("Move back a little"),
    NO_MEIO("Put your face in the middle of the circle"),
    ESCURO("It is too dark. Find more light"),
    CLARO_DEMAIS("Too much light on your face"),
    DE_FRENTE("Turn your face to the camera"),
    AO_ALVO("Move the dot to the target"),
    PARADO("Hold still for a moment"),
    OUTRA_PESSOA("That looks like someone else. Only one person can sign up"),
    NAO_RECONHECI("I do not recognize you yet. Hold still, with light on your face"),
}

/** A face as the front camera sees it, already mirrored: what is on the person's right is on the screen's right. */
class RostoNaCamera(val centroX: Float, val centroY: Float, val largura: Float, val pose: Pose, val luz: Float, val nitidez: Float)

data class EstadoDoGuia(
    val passo: Passo,
    /** Null when everything is right. */
    val aviso: Aviso? = null,
    /** Where the face points now, in the target's same unit. Null without a face. */
    val pontoX: Float? = null,
    val pontoY: Float? = null,
    /** How much of this step has been captured, from 0 to 1. */
    val progresso: Float = 0f,
    val feitos: Set<Passo> = emptySet(),
    /** The step was just confirmed. Stays this way for a moment, for the person to see. */
    val confirmado: Boolean = false,
    val podePular: Boolean = false,
    val pronto: Boolean = false,
)

/**
 * Leads enrollment, one step at a time. Only accepts an image with a single face, in place, lit, sharp and turned to the target.
 * In the last step, recognizes the person with what it just learned. It is the proof that enrollment works.
 */
class GuiaDoCadastro {
    var estado = EstadoDoGuia(Passo.FRENTE, Aviso.PROCURANDO)
        private set
    val assinaturas: List<FloatArray> get() = porPasso.toSortedMap().values.toList()

    private val porPasso = HashMap<Passo, FloatArray>()
    private val doPasso = mutableListOf<FloatArray>()
    private var frente: Pose? = null
    private val poses = mutableListOf<Pose>()
    private var ultima = Long.MIN_VALUE / 2
    private var comecouEm: Long? = null
    private var confirmadoEm: Long? = null

    /** @param assinar only called when the image is usable, because it is expensive. */
    fun olhar(vistos: List<RostoNaCamera>, agoraMs: Long, assinar: () -> FloatArray): EstadoDoGuia {
        // Someone passing in the background does not get in the way.
        val rostos = vistos.filter { it.largura > 0.5f * vistos.maxOf { v -> v.largura } }
        if (estado.pronto) return estado
        confirmadoEm?.let { if (agoraMs - it < PAUSA_MS) return estado; avancar() }
        val inicio = comecouEm ?: agoraMs.also { comecouEm = it }
        val passo = estado.passo
        val r = rostos.singleOrNull()
        val base = frente
        // Before knowing what this person's front looks like, uses an average face.
        val x = r?.let { (it.pose.giro - (base?.giro ?: 0f)) / GIRO }
        val y = r?.let { (it.pose.subida - (base?.subida ?: SUBIDA_MEDIA)) / SUBIDA }
        var aviso = avisoPara(rostos, passo, x, y)
        if (aviso == null && agoraMs - ultima >= INTERVALO_MS) {
            val a = assinar()
            if (!mesmaPessoa(a, passo)) {
                aviso = if (passo == Passo.CONFERIR) Aviso.NAO_RECONHECI else Aviso.OUTRA_PESSOA
                if (passo == Passo.CONFERIR) doPasso.clear()
            } else {
                ultima = agoraMs
                doPasso += a
                if (passo == Passo.FRENTE) poses += r!!.pose
                if (doPasso.size >= IMAGENS) {
                    if (passo == Passo.FRENTE) frente = Pose(poses.map { it.giro }.average().toFloat(), poses.map { it.subida }.average().toFloat())
                    if (passo != Passo.CONFERIR) porPasso[passo] = Comparador.media(doPasso)
                    confirmadoEm = agoraMs
                }
            }
        }
        val confirmado = confirmadoEm != null
        estado = estado.copy(
            aviso = aviso, pontoX = x, pontoY = y,
            progresso = (doPasso.size.toFloat() / IMAGENS).coerceAtMost(1f),
            feitos = if (confirmado) estado.feitos + passo else estado.feitos,
            confirmado = confirmado,
            podePular = !confirmado && passo !in OBRIGATORIOS && agoraMs - inicio > DEMORA_MS,
        )
        return estado
    }

    /** For someone who cannot manage a position. The front and the final check cannot be skipped. */
    fun pular() { if (estado.passo !in OBRIGATORIOS && confirmadoEm == null) avancar() }

    private fun avancar() {
        doPasso.clear(); confirmadoEm = null; comecouEm = null
        val proximo = Passo.entries.getOrNull(estado.passo.ordinal + 1)
        estado = if (proximo == null) estado.copy(pronto = true, confirmado = true)
        else EstadoDoGuia(proximo, pontoX = estado.pontoX, pontoY = estado.pontoY, feitos = estado.feitos)
    }

    private fun mesmaPessoa(a: FloatArray, passo: Passo): Boolean {
        val limite = when (passo) {
            Passo.FRENTE -> return doPasso.isEmpty() || Comparador.semelhanca(a, doPasso.first()) >= Comparador.CERTO
            Passo.CONFERIR -> return porPasso.values.maxOf { Comparador.semelhanca(a, it) } >= Comparador.CERTO
            else -> Comparador.PARECE // From the side, the same person scores lower.
        }
        return porPasso.values.maxOf { Comparador.semelhanca(a, it) } >= limite
    }

    private fun avisoPara(rostos: List<RostoNaCamera>, passo: Passo, x: Float?, y: Float?): Aviso? {
        if (rostos.size > 1) return Aviso.SO_UM
        if (rostos.isEmpty() || x == null || y == null) return Aviso.PROCURANDO
        val r = rostos[0]
        return when {
            r.largura < 0.26f -> Aviso.MAIS_PERTO
            r.largura > 0.68f -> Aviso.MAIS_LONGE
            abs(r.centroX - 0.5f) > 0.16f || abs(r.centroY - 0.5f) > 0.16f -> Aviso.NO_MEIO
            r.luz < 50f -> Aviso.ESCURO
            r.luz > 230f -> Aviso.CLARO_DEMAIS
            !noAlvo(passo, x, y) -> if (passo == Passo.FRENTE || passo == Passo.CONFERIR) Aviso.DE_FRENTE else Aviso.AO_ALVO
            r.nitidez < NITIDEZ_MIN -> Aviso.PARADO
            else -> null
        }
    }

    private fun noAlvo(p: Passo, x: Float, y: Float) = when {
        p.alvoX != 0f -> x * p.alvoX in 0.58f..1.8f && abs(y) < 1.1f
        p.alvoY != 0f -> y * p.alvoY in 0.58f..2.1f && abs(x) < 0.6f
        else -> abs(x) < 0.45f && abs(y) < if (p == Passo.FRENTE) 1.3f else 0.9f
    }

    companion object {
        const val IMAGENS = 4
        const val INTERVALO_MS = 180L
        const val PAUSA_MS = 900L
        const val DEMORA_MS = 10_000L
        const val NITIDEZ_MIN = 40f
        /** A turn of about 25 degrees and a rise of about 15, in the units of [Pose]. */
        const val GIRO = 0.26f
        const val SUBIDA = 0.13f
        const val SUBIDA_MEDIA = 0.56f
        private val OBRIGATORIOS = setOf(Passo.FRENTE, Passo.CONFERIR)
    }
}

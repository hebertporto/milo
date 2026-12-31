package br.casa.robo

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import br.casa.robo.olhos.Contorno
import br.casa.robo.olhos.Quadro
import br.casa.robo.olhos.QuadroDoOlho
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Draws a [Quadro]. Everything is created once and reused: nothing is allocated during the animation,
 * so the garbage collector does not steal frames. Uses only operations Android 10's GPU does well,
 * without blur and without clipping.
 */
class PintorDoRosto {
    private val contorno = Contorno()
    private val caminho = Path()
    private val boca = FloatArray(PONTOS_DA_BOCA * 4)

    /** The hairline stroke changes the path the GPU takes and keeps small shapes from vanishing. */
    private val tintaDaBoca = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE; strokeWidth = 0.5f; strokeJoin = Paint.Join.ROUND
    }
    private val olhoAceso = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val pupila = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(3, 8, 16) }
    private val reflexo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val halo = Paint(Paint.DITHER_FLAG)
    private var corDosDegrades = 0

    /** @param livre how far down the free space goes. The face moves up to fit above it. */
    /** @param encaixe 0: centered. 1: smaller, at the top and to the left, to make room for the tasks.
     * @param giro how many degrees the head turned toward the list. */
    fun desenhar(c: Canvas, largura: Float, altura: Float, q: Quadro, livre: Float = altura, encaixe: Float = 0f, giro: Float = 0f) {
        virar(giro)
        // The face fits any screen: the size comes from the real space, never from the phone model.
        // In portrait, the width is the limit.
        val u = min(largura, altura / 1.5f) * (1f - (1f - TAMANHO_ENCAIXADO) * encaixe)
        fun entre(a: Float, b: Float) = a + (b - a) * encaixe
        // Slow drift to spare the AMOLED screen. In portrait, there is more room to move vertically.
        val cx = entre(largura / 2f, largura * 14f / 360f + u * 0.44f) + q.passeioX * u * 0.010f + q.rostoX * u * 0.030f
        val centro = altura * CENTRO_Y + (q.passeioY * 0.045f + q.deriva * 0.075f) * u
        val cy = entre(min(centro, livre - u * ABAIXO_DO_CENTRO), largura * 38f / 360f + u * (0.42f + q.passeioY * 0.012f)) + q.rostoY * u * entre(0.075f, 0.03f) + (q.altura - q.respiracao * 0.35f) * u

        c.save()
        c.translate(cx, cy)
        c.rotate(q.rotacao + giro * 0.22f)
        val respira = 1f + q.respiracao
        c.scale(respira, respira)

        val cor = misturar(q)
        prepararDegrades(cor)
        olho(c, u, -1f, q.esquerdo, q, cor)
        olho(c, u, 1f, q.direito, q, cor)
        boca(c, u, q, cor, encaixe)
        c.restore()
    }

    private fun olho(c: Canvas, u: Float, lado: Float, o: QuadroDoOlho, q: Quadro, cor: Int) {
        // The eye on the side being looked at grows a little, as on a turning head.
        val perto = 1f + 0.05f * q.rostoX * lado
        val fecho = max(0f, o.fechamento)
        val i = if (lado < 0f) 0 else 1
        val rx = u * RAIO_X * o.tamanho * perto * larguraDoOlho[i] * (1f + 0.13f * fecho)
        val ry = u * RAIO_Y * o.tamanho * perto * alturaDoOlho[i]

        c.save()
        c.translate(u * lugarDoOlho[i] + q.olharX * u * 0.012f, u * OLHOS_Y + q.olharY * u * 0.026f)

        // The halo follows the lit part: it flattens when the eye closes and rises with the smile's arc.
        val meio = (o.palpebraBaixo - o.palpebraCima) / 2f
        val aberto = ((o.palpebraBaixo + o.palpebraCima) / 2f).coerceIn(0f, 1.1f)
        val luz = (q.brilho * (1f - 0.45f * fecho) * 92f).toInt().coerceIn(0, 255)
        halo.alpha = luz
        c.save()
        c.translate(0f, ry * (meio + (0.3f - meio) * fecho))
        c.scale(rx * 2.0f, ry * (0.85f + 0.9f * aberto * (1f - fecho)))
        c.drawCircle(0f, 0f, 1f, halo)
        c.restore()

        c.scale(rx, ry)
        contorno.preparar(o, q.curva, lado)
        contorno.olho()
        tracar(contorno.pontos); c.drawPath(caminho, olhoAceso)

        if (q.pupila > 0.02f) {
            val razao = rx / ry
            val pr = 0.56f * q.pupila
            val px = q.olharX * 0.40f
            val py = q.olharY * 0.34f + 0.02f
            val pry = pr * razao * 1.22f
            val folga = Contorno.ESPESSURA * 1.3f
            val inteira = contorno.cabe(px, py, pr, pry, folga)
            if (inteira || contorno.elipse(px, py, pr, pry, folga)) {
                // A ready-made ellipse is lighter than a path; the path only comes in when the eyelid cuts the pupil.
                if (inteira) c.drawOval(px - pr, py - pry, px + pr, py + pry, pupila)
                else { tracar(contorno.pontos); c.drawPath(caminho, pupila) }
                // The reflections move less than the pupil: that is what gives the impression of glass.
                val brilho = (q.brilho * 235f).toInt().coerceIn(0, 245)
                ponto(c, px * 0.72f - pr * 0.34f, py * 0.72f - pr * razao * 0.52f, pr * 0.30f, razao, brilho)
                ponto(c, px * 0.72f + pr * 0.36f, py * 0.72f + pr * razao * 0.50f, pr * 0.14f, razao, brilho * 6 / 10)
            }
        }
        c.restore()
    }

    private val lugarDoOlho = floatArrayOf(-AFASTAMENTO, AFASTAMENTO)
    private val larguraDoOlho = floatArrayOf(1f, 1f)
    private val alturaDoOlho = floatArrayOf(1f, 1f)
    private var viradaDaBoca = 1f
    private var desvioDaBoca = 0f

    /** Each eye sits on a sphere, and the viewer is close: when turning, the one moving away shrinks and narrows. */
    private fun virar(giro: Float) {
        val t = Math.toRadians(giro.toDouble())
        val a = asin(AFASTAMENTO.toDouble() / ESFERA)
        fun perto(q: Double) = 1.0 / (DISTANCIA - ESFERA * cos(q))
        val meio = ESFERA * (sin(a + t) + sin(t - a)) / 2
        for (i in 0..1) {
            val q = (if (i == 0) -a else a) + t
            val p = perto(q) / perto(a)
            lugarDoOlho[i] = (ESFERA * sin(q) - meio).toFloat()
            larguraDoOlho[i] = ((1 + (cos(q) / cos(a) - 1) * 0.65) * p).toFloat()
            alturaDoOlho[i] = p.toFloat()
        }
        viradaDaBoca = cos(t).toFloat(); desvioDaBoca = (0.05 * sin(t)).toFloat()
    }

    private fun ponto(c: Canvas, x: Float, y: Float, r: Float, razao: Float, alfa: Int) {
        // Drawn as an ellipse, never as a path: on the S9+ a small path, new every frame, sometimes disappears.
        val folga = Contorno.ESPESSURA * 1.8f
        val a = max(y - r * razao, contorno.topoLivre(x, r, folga))
        val b = min(y + r * razao, contorno.fundoLivre(x, r, folga))
        if (b - a < 0.012f) return
        reflexo.alpha = alfa
        c.drawOval(x - r, a, x + r, b, reflexo)
    }

    private fun boca(c: Canvas, u: Float, q: Quadro, cor: Int, encaixe: Float) {
        val meia = u * 0.125f * q.bocaLargura * viradaDaBoca
        val esp = u * 0.0125f
        val abre = u * 0.105f * q.bocaAbertura
        val curva = u * 0.062f * q.bocaCurva
        val sorriso = q.bocaCurva.coerceIn(0f, 1f)
        c.save()
        c.translate(q.olharX * u * 0.012f + u * desvioDaBoca, u * (BOCA_Y - 0.02f * encaixe) + q.olharY * u * 0.008f)
        for (i in 0 until PONTOS_DA_BOCA) {
            val x = XS_DA_BOCA[i]
            val meio = curva * (1f - x * x) - curva * 0.5f + q.bocaInclinacao * u * 0.05f * x
            // Smiling, it opens only downward. Serious, it opens in an "O".
            val vao = abre * ((1f - x * x) * sorriso + sqrt((1f - x * x).coerceAtLeast(0f)) * (1f - sorriso))
            val px = x * meia
            // Rounded ends, with a radius equal to the thickness.
            val ponta = ((abs(px) - (meia - esp)) / esp).coerceIn(0f, 1f)
            val e = esp * sqrt(1f - ponta * ponta)
            boca[i * 2] = px; boca[i * 2 + 1] = meio - vao * 0.75f * (1f - sorriso) - e
            val j = (2 * PONTOS_DA_BOCA - 1 - i) * 2
            boca[j] = px; boca[j + 1] = meio + vao + e
        }
        tintaDaBoca.color = cor
        tintaDaBoca.alpha = (150f + 90f * (q.brilho - 0.3f)).toInt().coerceIn(120, 235)
        tracar(boca); c.drawPath(caminho, tintaDaBoca)
        c.restore()
    }

    private fun tracar(p: FloatArray) {
        caminho.rewind()
        // Curves through the midpoints: the edge stays smooth up close, without straight stretches.
        val n = p.size
        caminho.moveTo((p[n - 2] + p[0]) / 2f, (p[n - 1] + p[1]) / 2f)
        var i = 0
        while (i < n) {
            val j = if (i + 2 < n) i + 2 else 0
            caminho.quadTo(p[i], p[i + 1], (p[i] + p[j]) / 2f, (p[i + 1] + p[j + 1]) / 2f)
            i += 2
        }
        caminho.close()
    }

    private fun misturar(q: Quadro): Int {
        val k = (0.42f + 0.58f * q.brilho).coerceIn(0f, 1f)
        val branco = ((q.brilho - 1f) * 0.5f).coerceIn(0f, 0.15f)
        fun canal(v: Float) = ((v + (1f - v) * branco) * k * 255f).toInt().coerceIn(0, 255)
        return Color.rgb(canal(q.r), canal(q.g), canal(q.b))
    }

    /** The gradients are only rebuilt when the color really changes, in steps the eye does not see. */
    private fun prepararDegrades(cor: Int) {
        val c = cor and 0xFFFCFCFC.toInt()
        if (c == corDosDegrades) return
        corDosDegrades = c
        fun a(alfa: Int) = Color.argb(alfa, Color.red(c), Color.green(c), Color.blue(c))
        halo.shader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(a(255), a(150), a(58), a(14), a(0)), floatArrayOf(0f, 0.38f, 0.64f, 0.86f, 1f), Shader.TileMode.CLAMP,
        )
        // Light from above and shadow below give the eye volume.
        olhoAceso.shader = LinearGradient(
            0f, -1f, 0f, 1f,
            intArrayOf(mesclar(c, Color.WHITE, 0.41f), c, c, mesclar(c, Color.rgb(0, 10, 40), 0.37f)),
            floatArrayOf(0f, 0.42f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
    }

    private fun mesclar(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    companion object {
        /** The size of the face and the turn of the head with tasks on screen. */
        const val TAMANHO_ENCAIXADO = 0.74f
        const val GIRO = 35f
        private const val ESFERA = 0.55
        private const val DISTANCIA = 1.45
        private const val RAIO_X = 0.183f
        private const val RAIO_Y = 0.285f
        private const val AFASTAMENTO = 0.232f
        private const val OLHOS_Y = -0.10f
        private const val BOCA_Y = 0.39f
        /** A little above the middle, where you expect to find someone's eyes. */
        private const val CENTRO_Y = 0.445f
        /** From the center to below the mouth, with room for it to open and for the face to look down. */
        private const val ABAIXO_DO_CENTRO = 0.60f
        private const val PONTOS_DA_BOCA = 33
        private val XS_DA_BOCA = FloatArray(PONTOS_DA_BOCA) { -cos(Math.PI * it / (PONTOS_DA_BOCA - 1)).toFloat() }
    }
}

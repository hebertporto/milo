package br.casa.robo.olhos

import br.casa.robo.olhos.Parametro.*
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** An eye ready to draw, in the eye's own units. */
class QuadroDoOlho {
    var palpebraCima = 1f
    var palpebraBaixo = 1f
    var inclinacao = 0f
    /** 0 open, 1 closed, slightly negative in the blink's overshoot. */
    var fechamento = 0f
    var tamanho = 1f
}

/** The face ready to draw. A single object, reused, so no garbage is made every frame. */
class Quadro {
    val esquerdo = QuadroDoOlho()
    val direito = QuadroDoOlho()
    var curva = 0f
    var olharX = 0f
    var olharY = 0f
    var rostoX = 0f
    var rostoY = 0f
    var pupila = 1f
    var brilho = 1f
    var rotacao = 0f
    var altura = 0f
    var respiracao = 0f
    var bocaCurva = 0f
    var bocaAbertura = 0f
    var bocaLargura = 1f
    var bocaInclinacao = 0f
    var r = 0f
    var g = 0f
    var b = 0f
    /** Slow drift of the whole face, from -1 to 1, so it does not burn into the AMOLED screen. */
    var passeioX = 0f
    var passeioY = 0f
    /** Background shift, over about an hour. Moves the center of the drift, not just its edge. */
    var deriva = 0f
}

/**
 * The animation engine. [avancar] is called once per frame, always on the same thread.
 * Camera, voice and AI run on others and only leave messages with [pedirHumor] and [volumeDaVoz].
 */
class Rosto(private val r: Random = Random.Default, inicial: Humor = Humor.ATENTO) {
    val quadro = Quadro()
    @Volatile var humor = inicial
        private set

    /** Voice volume, from 0 to 1. Without a value (NaN), the mouth improvises syllables. */
    @Volatile var volumeDaVoz = Float.NaN

    /** Someone to follow with the eyes: x and y from -1 to 1, as in the gaze. Null when nobody is there. */
    private val pessoa = AtomicReference<FloatArray?>(null)
    private val foco = AtomicReference<FloatArray?>(null)
    private var seguindo = false
    private var pessoaX = 0f
    private var pessoaY = 0f
    private var desvioX = 0f
    private var desvioY = 0f
    private var espiando = false
    private var proximaEspiada = 0.0

    private val recado = AtomicReference<Humor?>(null)
    @Volatile private var pedidoDePiscada = false

    private val molas = Array(Parametro.entries.size) {
        val p = Parametro.entries[it]
        Mola(inicial.alvo(p), p.frequencia, p.amortecimento)
    }
    private val olharX = Mola(0f, 9.5f, 0.84f)
    private val olharY = Mola(0f, 9.5f, 0.84f)
    private val rostoX = Mola(0f, 2.1f, 0.70f)
    private val rostoY = Mola(0f, 2.1f, 0.70f)

    private var agora = 0.0
    private var inicioDoHumor = 0.0
    private var fimDaAntecipacao = 0.0

    var piscada: Piscada? = null
        private set
    private var ultimaPiscada = 0.0
    private var proximaPiscada = r.entre(2f, 7f).toDouble()
    private var segundaPiscada = Double.POSITIVE_INFINITY

    private var proximoOlhar = 0.5
    private var lado = 1f

    private var faseDaRespiracao = 0f
    private var periodoDaRespiracao = r.entre(inicial.periodoMin, inicial.periodoMax)
    private val respiracao = Mola(inicial.respiracao, 0.4f, 1f)

    private var proximaSilaba = 0.0
    private var silabasNaFrase = 0
    private var silaba = 0f
    private val semente = r.nextFloat() * 100f

    init { calcularQuadro() }

    /** Can be called from any thread. */
    fun pedirHumor(h: Humor) = recado.set(h)
    /** Can be called from any thread, a few times per second. The path between one and the next is smooth. */
    fun seguir(x: Float, y: Float) = pessoa.set(floatArrayOf(x, y))
    fun pararDeSeguir() = pessoa.set(null)
    /** Looks at a fixed point, such as the on-screen list, even with someone in view. Null goes back to looking at people. */
    fun fixar(ponto: FloatArray?) = foco.set(ponto)
    fun pedirPiscada() { pedidoDePiscada = true }

    fun avancar(dtBruto: Float) {
        // After a long pause, continues where it left off instead of chasing the lost time.
        val dt = dtBruto.coerceIn(0f, 0.1f)
        agora += dt
        recado.getAndSet(null)?.let(::entrarEm)
        if (humor == Humor.SURPRESO && agora - inicioDoHumor > 2.6) entrarEm(Humor.ATENTO)
        if (humor == Humor.ACORDANDO && agora - inicioDoHumor > DURACAO_DO_DESPERTAR) entrarEm(Humor.ATENTO)

        definirAlvos()
        if (!acompanhar(dt)) moverOlhar()
        cuidarDaPiscada()

        val ritmo = if (agora < fimDaAntecipacao) 1.6f else humor.ritmo
        for (i in molas.indices) molas[i].avancar(dt, if (i == BOCA_ABERTURA.ordinal) 1f else ritmo)
        val ritmoDoOlhar = if (humor.ritmo < 1f) (0.4f + 0.6f * humor.ritmo) else 1f
        olharX.avancar(dt, ritmoDoOlhar); olharY.avancar(dt, ritmoDoOlhar)
        rostoX.alvo = olharX.alvo; rostoY.alvo = olharY.alvo
        rostoX.avancar(dt); rostoY.avancar(dt)
        respirar(dt)
        calcularQuadro()
    }

    private fun entrarEm(h: Humor) {
        if (h == humor) return
        humor = h
        inicioDoHumor = agora
        fimDaAntecipacao = if (h.antecipa) agora + ANTECIPACAO else 0.0
        // The gaze goes to the new focus soon, but not at the same instant as the rest of the face.
        proximoOlhar = agora + r.entre(0.05f, 0.18f)
        proximaSilaba = agora + 0.15
        silabasNaFrase = r.nextInt(4, 10)
        silaba = 0f
        if (h.olhar.trocaDeLado > 0f) lado = if (r.nextBoolean()) 1f else -1f
        if (!h.antecipa && r.nextFloat() < 0.5f) adiantarPiscada()
    }

    private fun definirAlvos() {
        for (p in PARAMETROS) molas[p.ordinal].alvo = humor.alvo(p)
        if (agora < fimDaAntecipacao) {
            // Before growing, it crouches: smaller, lower and with squeezed eyes.
            alvo(TAMANHO_E, 0.88f); alvo(TAMANHO_D, 0.88f)
            alvo(PALPEBRA_CIMA_E, 0.70f); alvo(PALPEBRA_CIMA_D, 0.70f)
            alvo(PALPEBRA_BAIXO_E, 0.74f); alvo(PALPEBRA_BAIXO_D, 0.74f)
            alvo(ALTURA, 0.028f)
            alvo(BOCA_LARGURA, 0.7f); alvo(BOCA_ABERTURA, 0f)
            alvo(PUPILA, 0.9f)
        }
        when (humor) {
            Humor.ACORDANDO -> despertar((agora - inicioDoHumor).toFloat())
            Humor.FALANDO -> falar()
            // Speaks with another face, such as doubt: only the mouth moves.
            else -> volumeDaVoz.let { if (!it.isNaN()) alvo(BOCA_ABERTURA, maxOf(humor.alvo(BOCA_ABERTURA), it.coerceIn(0f, 1f) * 0.5f)) }
        }
    }

    /** Opens a little, gives up, tries again with one eye ahead, stretches and wakes. */
    private fun despertar(t: Float) {
        val e: Float; val d: Float; val brilho: Float
        when {
            t < 0.9f -> { e = 0.72f; d = 0.80f; brilho = 0.45f }
            t < 1.5f -> { e = 0.97f; d = 1f; brilho = 0.45f }
            t < 2.4f -> { e = 0.40f; d = 0.58f; brilho = 0.7f }
            t < 2.75f -> { e = 1f; d = 1f; brilho = 0.75f }
            else -> { e = 0f; d = 0f; brilho = 1.05f }
        }
        alvo(FECHO_E, e); alvo(FECHO_D, d); alvo(BRILHO, brilho)
        if (t > 2.75f) { alvo(TAMANHO_E, 1.08f); alvo(TAMANHO_D, 1.08f); alvo(ALTURA, -0.02f) }
        else { alvo(ALTURA, 0.03f); alvo(BOCA_LARGURA, 0.6f); alvo(BOCA_CURVA, 0.1f) }
        if (t in 1.6f..2.5f) { alvo(BOCA_ABERTURA, 0.55f); alvo(BOCA_LARGURA, 0.5f) } // yawn
    }

    private fun falar() {
        val volume = volumeDaVoz
        if (!volume.isNaN()) {
            silaba = volume.coerceIn(0f, 1f) * 0.7f
        } else if (agora >= proximaSilaba) {
            if (silabasNaFrase-- > 0) {
                silaba = if (silaba > 0.3f) r.entre(0.06f, 0.24f) else r.entre(0.34f, 0.66f)
                proximaSilaba = agora + r.entre(0.075f, 0.16f)
            } else {
                silaba = 0f
                silabasNaFrase = r.nextInt(5, 13)
                proximaSilaba = agora + r.entre(0.28f, 0.7f)
            }
        }
        alvo(BOCA_ABERTURA, silaba)
        alvo(BOCA_LARGURA, 0.98f - silaba * 0.5f)
        // The face follows the speech: emphasis lifts the eyes a little.
        alvo(PALPEBRA_CIMA_E, 1f + silaba * 0.06f); alvo(PALPEBRA_CIMA_D, 1f + silaba * 0.06f)
        alvo(ALTURA, -silaba * 0.014f)
    }

    /**
     * Looks at the person. A big change is a jump, like a real eye's; a small change glides.
     * Stays alive: trembles a little around the point and, now and then, peeks elsewhere and comes back.
     */
    private fun acompanhar(dt: Float): Boolean {
        val p = foco.get() ?: pessoa.get()
        // Asleep he does not see, waking he has not focused yet, and thinking he looks up, as people do.
        if (p == null || humor.olhar.parado || humor == Humor.ACORDANDO || humor == Humor.PENSANDO) {
            if (seguindo) { seguindo = false; proximoOlhar = agora + r.entre(0.2f, 0.6f) }
            return false
        }
        val longe = hypot(p[0] - pessoaX, p[1] - pessoaY)
        if (!seguindo || longe > SALTO) {
            if (longe > 0.5f && r.nextFloat() < 0.6f) adiantarPiscada()
            if (!seguindo) proximaEspiada = agora + r.entre(5f, 11f)
            pessoaX = p[0]; pessoaY = p[1]
            seguindo = true; espiando = false; desvioX = 0f; desvioY = 0f
            proximoOlhar = agora + r.entre(0.5f, 1.4f)
        } else {
            val k = 1f - exp(-dt * 7f)
            pessoaX += (p[0] - pessoaX) * k; pessoaY += (p[1] - pessoaY) * k
        }
        if (agora >= proximoOlhar) {
            if (!espiando && agora >= proximaEspiada) {
                espiando = true
                desvioX = r.entre(0.25f, 0.5f) * if (pessoaX > 0f) -1f else 1f
                desvioY = r.entre(-0.2f, 0.15f)
                proximoOlhar = agora + r.entre(0.35f, 0.8f)
            } else {
                if (espiando) { espiando = false; proximaEspiada = agora + r.entre(6f, 13f) }
                desvioX = r.entre(-0.045f, 0.045f); desvioY = r.entre(-0.03f, 0.03f)
                proximoOlhar = agora + r.entre(0.6f, 2.2f)
            }
        }
        olharX.alvo = (pessoaX + desvioX).coerceIn(-1f, 1f)
        olharY.alvo = (pessoaY + desvioY).coerceIn(-1f, 1f)
        return true
    }

    private fun moverOlhar() {
        if (agora < proximoOlhar) return
        val o = humor.olhar
        if (o.parado) {
            olharX.alvo = o.centroX; olharY.alvo = o.centroY
            proximoOlhar = agora + 0.5
            return
        }
        if (o.trocaDeLado > 0f && r.nextFloat() < o.trocaDeLado) lado = -lado
        val x: Float; val y: Float
        if (r.nextFloat() < 0.45f) {
            // Microsaccade: the eye never stays completely still, even when it fixates.
            x = olharX.alvo + r.entre(-0.06f, 0.06f)
            y = olharY.alvo + r.entre(-0.04f, 0.04f)
        } else {
            // The average of two draws favors the center and keeps the extremes rare.
            x = o.centroX * lado + (r.entre(-1f, 1f) + r.entre(-1f, 1f)) / 2f * o.alcanceX * 1.3f
            y = o.centroY + (r.entre(-1f, 1f) + r.entre(-1f, 1f)) / 2f * o.alcanceY * 1.3f
        }
        val nx = x.coerceIn(o.centroX * lado - o.alcanceX, o.centroX * lado + o.alcanceX).coerceIn(-1f, 1f)
        val ny = y.coerceIn(o.centroY - o.alcanceY, o.centroY + o.alcanceY).coerceIn(-1f, 1f)
        // People usually blink along with a big jump of the gaze.
        if (hypot(nx - olharX.alvo, ny - olharY.alvo) > 0.5f && r.nextFloat() < 0.6f) adiantarPiscada()
        olharX.alvo = nx; olharY.alvo = ny
        proximoOlhar = agora + r.entre(o.pausaMin, o.pausaMax)
    }

    /** Brings the next blink to now, without breaking the minimum interval. */
    private fun adiantarPiscada() {
        if (agora - ultimaPiscada >= INTERVALO_MIN) proximaPiscada = agora
    }

    private fun cuidarDaPiscada() {
        val atual = piscada
        if (atual != null) {
            if (agora - atual.inicio < atual.duracao) return
            piscada = null
        }
        val pedida = pedidoDePiscada
        pedidoDePiscada = false
        val segunda = agora >= segundaPiscada
        if (!pedida && !segunda && agora < proximaPiscada) return
        // With eyes closed, or in the crouch before a fright, there is nothing to blink.
        if (humor == Humor.DORMINDO || humor == Humor.ACORDANDO || agora < fimDaAntecipacao + 0.25) {
            segundaPiscada = Double.POSITIVE_INFINITY
            if (agora >= proximaPiscada) proximaPiscada = agora + 0.4
            return
        }
        val nova = Piscada.sortear(agora, r)
        piscada = nova
        if (segunda) {
            segundaPiscada = Double.POSITIVE_INFINITY
        } else {
            ultimaPiscada = agora
            proximaPiscada = agora + r.entre(INTERVALO_MIN, INTERVALO_MAX)
            if (r.nextFloat() < CHANCE_DE_DUPLA) segundaPiscada = agora + nova.duracao + r.entre(0.05f, 0.12f)
        }
    }

    private fun respirar(dt: Float) {
        respiracao.alvo = humor.respiracao
        respiracao.avancar(dt)
        faseDaRespiracao += dt / periodoDaRespiracao
        if (faseDaRespiracao >= 1f) {
            faseDaRespiracao -= 1f
            periodoDaRespiracao = r.entre(humor.periodoMin, humor.periodoMax)
        }
        // Inhales in 42% of the cycle and lets go slowly in the rest.
        val f = faseDaRespiracao
        val onda = if (f < INSPIRA) suave(f / INSPIRA) else 1f - suave((f - INSPIRA) / (1f - INSPIRA))
        quadro.respiracao = onda * respiracao.valor
    }

    private fun calcularQuadro() {
        val q = quadro
        val p = piscada
        val t = agora.toFloat() + semente
        // A slow, nearly invisible tremor in the eyelids, with periods that do not coincide.
        val viva = 1f - v(FECHO_E).coerceIn(0f, 1f)
        val ondaE = (sin(t * 0.83f) + sin(t * 1.37f + 1f)) * 0.008f * viva
        val ondaD = (sin(t * 0.79f + 2f) + sin(t * 1.49f)) * 0.008f * viva
        // Looking down, the upper eyelid comes down too; looking up, it rises.
        val acompanha = -olharY.valor * if (olharY.valor > 0f) 0.24f else 0.10f

        q.esquerdo.palpebraCima = v(PALPEBRA_CIMA_E) + acompanha + ondaE
        q.direito.palpebraCima = v(PALPEBRA_CIMA_D) + acompanha + ondaD
        q.esquerdo.palpebraBaixo = v(PALPEBRA_BAIXO_E)
        q.direito.palpebraBaixo = v(PALPEBRA_BAIXO_D)
        q.esquerdo.inclinacao = v(INCLINACAO_E)
        q.direito.inclinacao = v(INCLINACAO_D)
        q.esquerdo.tamanho = v(TAMANHO_E)
        q.direito.tamanho = v(TAMANHO_D)
        q.esquerdo.fechamento = juntar(v(FECHO_E), p?.fechamentoE(agora) ?: 0f)
        q.direito.fechamento = juntar(v(FECHO_D), p?.fechamentoD(agora) ?: 0f)
        q.curva = v(CURVA)
        q.olharX = olharX.valor; q.olharY = olharY.valor
        q.rostoX = rostoX.valor; q.rostoY = rostoY.valor
        q.pupila = v(PUPILA).coerceAtLeast(0f)
        q.brilho = v(BRILHO).coerceAtLeast(0f)
        q.rotacao = v(ROTACAO) + sin(t * 0.41f) * 0.35f
        q.altura = v(ALTURA)
        q.bocaCurva = v(BOCA_CURVA)
        q.bocaAbertura = v(BOCA_ABERTURA).coerceAtLeast(0f)
        q.bocaLargura = v(BOCA_LARGURA).coerceAtLeast(0.1f)
        q.bocaInclinacao = v(BOCA_INCLINACAO)
        q.r = v(COR_R).coerceIn(0f, 1f); q.g = v(COR_G).coerceIn(0f, 1f); q.b = v(COR_B).coerceIn(0f, 1f)
        q.passeioX = sin(agora * 2 * PI / 421).toFloat()
        q.passeioY = sin(agora * 2 * PI / 673).toFloat()
        q.deriva = sin(agora * 2 * PI / 3907).toFloat()
    }

    private fun juntar(fecho: Float, piscada: Float): Float {
        val f = fecho.coerceIn(-0.05f, 1f)
        return if (piscada <= 0f) f + piscada * (1f - f) else 1f - (1f - f) * (1f - piscada)
    }

    private fun v(p: Parametro) = molas[p.ordinal].valor
    private fun alvo(p: Parametro, valor: Float) { molas[p.ordinal].alvo = valor }
    private fun suave(x: Float) = (0.5 - 0.5 * kotlin.math.cos(PI * x)).toFloat()

    companion object {
        /** Above this the eye jumps instead of gliding. */
        const val SALTO = 0.22f
        const val INTERVALO_MIN = 2f
        const val INTERVALO_MAX = 7f
        const val CHANCE_DE_DUPLA = 0.16f
        const val ANTECIPACAO = 0.13
        const val DURACAO_DO_DESPERTAR = 3.6
        private const val INSPIRA = 0.42f
        private val PARAMETROS = Parametro.entries.toTypedArray()
    }
}

package br.casa.robo.olhos

/** Everything that moves on the face. Each item has its own spring. E and D are the left and right sides of the screen. */
enum class Parametro(val neutro: Float, val frequencia: Float, val amortecimento: Float) {
    PALPEBRA_CIMA_E(1f, 5.0f, 0.72f),
    PALPEBRA_CIMA_D(1f, 4.8f, 0.72f),
    /** Negative raises the lower eyelid past the middle: the eye becomes a smiling arc. */
    PALPEBRA_BAIXO_E(1f, 4.5f, 0.75f),
    PALPEBRA_BAIXO_D(1f, 4.3f, 0.75f),
    /** Positive drops the outer corner: a worried expression. */
    INCLINACAO_E(0f, 4.0f, 0.70f),
    INCLINACAO_D(0f, 4.0f, 0.70f),
    /** 0 open, 1 closed. Separate from the blink, for sleep. */
    FECHO_E(0f, 3.4f, 0.90f),
    FECHO_D(0f, 3.2f, 0.90f),
    TAMANHO_E(1f, 3.6f, 0.52f),
    TAMANHO_D(1f, 3.5f, 0.52f),
    CURVA(0f, 4.0f, 0.65f),
    PUPILA(1f, 2.8f, 0.72f),
    BRILHO(1f, 1.6f, 1.0f),
    ROTACAO(0f, 1.8f, 0.60f),
    ALTURA(0f, 2.2f, 0.60f),
    BOCA_CURVA(0.28f, 3.8f, 0.60f),
    BOCA_ABERTURA(0f, 9.0f, 0.80f),
    BOCA_LARGURA(1f, 4.2f, 0.65f),
    BOCA_INCLINACAO(0f, 3.0f, 0.65f),
    COR_R(0.42f, 1.4f, 1.0f),
    COR_G(0.91f, 1.4f, 1.0f),
    COR_B(1.00f, 1.4f, 1.0f),
}

/** How the gaze wanders in each mood. X: -1 left to 1 right. Y: -1 up to 1 down. */
class EstiloDoOlhar(
    val centroX: Float = 0f,
    val centroY: Float = 0f,
    val alcanceX: Float = 0.6f,
    val alcanceY: Float = 0.3f,
    val pausaMin: Float = 0.6f,
    val pausaMax: Float = 2.4f,
    /** Chance of switching the side of the center, like someone searching for an answer. */
    val trocaDeLado: Float = 0f,
    val parado: Boolean = false,
)

enum class Humor(
    val nome: String,
    val olhar: EstiloDoOlhar = EstiloDoOlhar(),
    /** Multiplies the speed of every spring: sleep is slow, a fright is fast. */
    val ritmo: Float = 1f,
    /** Shrinks before opening, like a jump that starts with a crouch. */
    val antecipa: Boolean = false,
    val respiracao: Float = 0.014f,
    val periodoMin: Float = 4.2f,
    val periodoMax: Float = 5.4f,
    vararg alvos: Pair<Parametro, Float>,
) {
    DORMINDO(
        "Sleeping", EstiloDoOlhar(centroY = 0.25f, parado = true), ritmo = 0.38f,
        respiracao = 0.02f, periodoMin = 5.4f, periodoMax = 6f,
        alvos = arrayOf(
            Parametro.FECHO_E to 1f, Parametro.FECHO_D to 1f, Parametro.BRILHO to 0.30f,
            Parametro.ALTURA to 0.045f, Parametro.ROTACAO to 2.5f, Parametro.TAMANHO_E to 0.95f, Parametro.TAMANHO_D to 0.95f,
            Parametro.BOCA_CURVA to 0.14f, Parametro.BOCA_LARGURA to 0.55f,
            Parametro.COR_R to 0.40f, Parametro.COR_G to 0.62f, Parametro.COR_B to 1f,
        ),
    ),
    ACORDANDO("Waking up", EstiloDoOlhar(centroY = 0.15f, alcanceX = 0.35f, alcanceY = 0.1f, pausaMin = 0.7f, pausaMax = 1.3f), ritmo = 0.6f),
    ATENTO("Awake"),
    OUVINDO(
        "Listening", EstiloDoOlhar(alcanceX = 0.10f, alcanceY = 0.07f, pausaMin = 0.9f, pausaMax = 2.6f),
        alvos = arrayOf(
            Parametro.TAMANHO_E to 1.07f, Parametro.TAMANHO_D to 1.05f, Parametro.PUPILA to 1.16f, Parametro.ROTACAO to 5f,
            Parametro.BRILHO to 1.12f, Parametro.BOCA_LARGURA to 0.62f, Parametro.BOCA_CURVA to 0.20f,
            Parametro.COR_R to 0.42f, Parametro.COR_G to 1f, Parametro.COR_B to 0.86f,
        ),
    ),
    PENSANDO(
        "Thinking", EstiloDoOlhar(centroX = 0.62f, centroY = -0.62f, alcanceX = 0.22f, alcanceY = 0.16f, pausaMin = 0.7f, pausaMax = 1.9f, trocaDeLado = 0.28f),
        alvos = arrayOf(
            Parametro.PALPEBRA_CIMA_E to 0.84f, Parametro.PALPEBRA_CIMA_D to 0.94f,
            Parametro.PALPEBRA_BAIXO_E to 0.66f, Parametro.PALPEBRA_BAIXO_D to 0.76f,
            Parametro.ROTACAO to -3.5f, Parametro.BOCA_CURVA to -0.05f, Parametro.BOCA_LARGURA to 0.48f, Parametro.BOCA_INCLINACAO to 0.12f,
            Parametro.COR_R to 0.66f, Parametro.COR_G to 0.78f, Parametro.COR_B to 1f,
        ),
    ),
    FALANDO(
        "Talking", EstiloDoOlhar(alcanceX = 0.32f, alcanceY = 0.14f, pausaMin = 0.7f, pausaMax = 2.2f),
        alvos = arrayOf(Parametro.BRILHO to 1.08f, Parametro.BOCA_CURVA to 0.22f, Parametro.BOCA_LARGURA to 0.9f),
    ),
    FELIZ(
        "Happy", EstiloDoOlhar(alcanceX = 0.3f, alcanceY = 0.1f, pausaMin = 0.8f, pausaMax = 2f), ritmo = 1.15f, antecipa = true,
        alvos = arrayOf(
            Parametro.PALPEBRA_CIMA_E to 0.60f, Parametro.PALPEBRA_CIMA_D to 0.60f,
            Parametro.PALPEBRA_BAIXO_E to -0.24f, Parametro.PALPEBRA_BAIXO_D to -0.24f, Parametro.CURVA to 0.30f,
            Parametro.TAMANHO_E to 1.06f, Parametro.TAMANHO_D to 1.06f, Parametro.PUPILA to 0f, Parametro.BRILHO to 1.2f,
            Parametro.ALTURA to -0.012f, Parametro.BOCA_CURVA to 0.85f, Parametro.BOCA_LARGURA to 1.25f, Parametro.BOCA_ABERTURA to 0.22f,
            Parametro.COR_R to 1f, Parametro.COR_G to 0.84f, Parametro.COR_B to 0.46f,
        ),
    ),
    PREOCUPADO(
        "Worried", EstiloDoOlhar(centroY = 0.18f, alcanceX = 0.45f, alcanceY = 0.14f, pausaMin = 0.35f, pausaMax = 1.2f), ritmo = 0.85f,
        alvos = arrayOf(
            Parametro.INCLINACAO_E to 0.62f, Parametro.INCLINACAO_D to 0.62f,
            Parametro.PALPEBRA_BAIXO_E to 0.86f, Parametro.PALPEBRA_BAIXO_D to 0.86f, Parametro.PUPILA to 1.08f,
            Parametro.BRILHO to 0.86f, Parametro.BOCA_CURVA to -0.50f, Parametro.BOCA_LARGURA to 0.72f,
            Parametro.COR_R to 0.60f, Parametro.COR_G to 0.74f, Parametro.COR_B to 1f,
        ),
    ),
    EM_DUVIDA(
        "Confused", EstiloDoOlhar(centroX = 0.28f, alcanceX = 0.2f, alcanceY = 0.12f, pausaMin = 0.7f, pausaMax = 1.8f, trocaDeLado = 0.2f),
        alvos = arrayOf(
            Parametro.PALPEBRA_CIMA_E to 0.42f, Parametro.PALPEBRA_BAIXO_E to 0.76f, Parametro.TAMANHO_E to 0.96f,
            Parametro.PALPEBRA_CIMA_D to 1.08f, Parametro.TAMANHO_D to 1.09f, Parametro.ROTACAO to 6f,
            Parametro.BOCA_CURVA to -0.10f, Parametro.BOCA_LARGURA to 0.6f, Parametro.BOCA_INCLINACAO to -0.24f,
        ),
    ),
    SURPRESO(
        "Surprised", EstiloDoOlhar(alcanceX = 0.05f, alcanceY = 0.04f, pausaMin = 0.5f, pausaMax = 1f), ritmo = 1.45f, antecipa = true,
        alvos = arrayOf(
            Parametro.PALPEBRA_CIMA_E to 1.08f, Parametro.PALPEBRA_CIMA_D to 1.08f, Parametro.TAMANHO_E to 1.10f, Parametro.TAMANHO_D to 1.10f,
            Parametro.PUPILA to 0.66f, Parametro.BRILHO to 1.25f, Parametro.ALTURA to -0.03f,
            Parametro.BOCA_ABERTURA to 0.62f, Parametro.BOCA_LARGURA to 0.38f, Parametro.BOCA_CURVA to 0f,
        ),
    );

    private val alvos = FloatArray(Parametro.entries.size) { Parametro.entries[it].neutro }
        .also { a -> alvos.forEach { (p, v) -> a[p.ordinal] = v } }

    fun alvo(p: Parametro) = alvos[p.ordinal]
}

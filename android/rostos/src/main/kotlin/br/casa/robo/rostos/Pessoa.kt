package br.casa.robo.rostos

import kotlin.math.sqrt

// Milo speaks only English with the family, so what appears on screen is English too.
enum class Papel(val texto: String) { RESPONSAVEL("Parent"), ADULTO("Adult"), CRIANCA("Child") }

/**
 * Someone in the family. The [id] does not change, not even when the face is redone.
 * The [assinaturas] are numbers describing the face, one per enrollment position. They never leave the phone.
 */
class Pessoa(val id: String, val nome: String, val papel: Papel, val assinaturas: List<FloatArray>)

enum class Certeza { CERTO, DUVIDA, DESCONHECIDO }

/** What a single image says. Alone it decides nothing: the [Sentinela] decides. */
data class Palpite(val certeza: Certeza, val pessoa: Pessoa?, val nota: Float)

object Comparador {
    /**
     * Measured with photos of adults: the same person always stayed above 0.47 and different people below 0.45.
     * OpenCV suggests 0.363 to accept. This is stricter, because siblings look alike.
     */
    const val CERTO = 0.50f
    const val PARECE = 0.36f
    /** Minimum distance to the second most similar person. */
    const val FOLGA = 0.06f

    fun normalizar(v: FloatArray): FloatArray {
        var soma = 0f
        for (x in v) soma += x * x
        val n = sqrt(soma)
        return if (n < 1e-6f) v else FloatArray(v.size) { v[it] / n }
    }

    /** From -1 to 1. Expects signatures already normalized. */
    fun semelhanca(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    fun media(vs: List<FloatArray>): FloatArray = normalizar(FloatArray(vs[0].size) { i -> vs.sumOf { it[i].toDouble() }.toFloat() })

    fun nota(assinatura: FloatArray, p: Pessoa) = p.assinaturas.maxOfOrNull { semelhanca(assinatura, it) } ?: -1f

    fun comparar(assinatura: FloatArray, familia: List<Pessoa>): Palpite {
        var melhor: Pessoa? = null
        var nota = -1f
        var segunda = -1f
        for (p in familia) {
            val n = nota(assinatura, p)
            if (n > nota) { segunda = nota; nota = n; melhor = p } else if (n > segunda) segunda = n
        }
        val certeza = when {
            melhor == null || nota < PARECE -> Certeza.DESCONHECIDO
            nota >= CERTO && nota - segunda >= FOLGA -> Certeza.CERTO
            else -> Certeza.DUVIDA
        }
        return Palpite(certeza, melhor, nota)
    }
}

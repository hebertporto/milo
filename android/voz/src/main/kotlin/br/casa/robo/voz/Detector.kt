package br.casa.robo.voz

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.exp

/**
 * Says, every 80 ms of sound, how much the last two seconds resemble a call. Everything runs on the device.
 *
 * Sound → spectrum (mel) → a vector of 96 numbers per chunk → two small networks: one for "Hey", "Hi" and "Hello Milo", another that also accepts "Milo" alone.
 * The first two networks come from openWakeWord. Not to be used by two threads at once.
 */
internal class Detector(mel: ByteArray, som: ByteArray, frase: ByteArray, nome: ByteArray) : AutoCloseable {
    private val ambiente = OrtEnvironment.getEnvironment()
    private val opcoes = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1); setInterOpNumThreads(1) }
    private val redeMel = ambiente.createSession(mel, opcoes)
    private val redeSom = ambiente.createSession(som, opcoes)
    private val cabeca = Cabeca(frase)
    private val cabecaDoNome = Cabeca(nome)

    /** The new chunk and the end of the previous one, which the spectrum needs to join them. */
    private val audio = FloatArray(PEDACO + EMENDA)
    private val espectro = FloatArray(LINHAS * FAIXAS)
    private val vetores = FloatArray(JANELA * VETOR)
    private var pedacos = 0

    /** Forgets what it heard. */
    fun recomecar() { pedacos = 0; audio.fill(0f) }

    /** [som]: [PEDACO] samples at 16 kHz. Returns 0 to 1, or null while it has not heard enough. */
    fun ouvir(som: ShortArray): Float? {
        require(som.size == PEDACO)
        audio.copyInto(audio, 0, PEDACO)
        for (i in som.indices) audio[EMENDA + i] = som[i].toFloat()
        pedacos++
        // The first chunk has nothing to join to.
        if (pedacos == 1) return null
        val linhas = rodar(redeMel, audio, longArrayOf(1, audio.size.toLong()))
        check(linhas.size == NOVAS * FAIXAS) { "mel ${linhas.size}" }
        empurrar(espectro, FloatArray(linhas.size) { linhas[it] / 10 + 2 })
        if ((pedacos - 1) * NOVAS < LINHAS) return null
        empurrar(vetores, rodar(redeSom, espectro, longArrayOf(1, LINHAS.toLong(), FAIXAS.toLong(), 1)))
        return if (pedacos >= AQUECER) cabeca.nota(vetores) else null
    }

    /** The score of "Milo" alone for the same chunk [ouvir] just received. */
    fun doNome(): Float? = if (pedacos >= AQUECER) cabecaDoNome.nota(vetores) else null

    private fun rodar(rede: OrtSession, dados: FloatArray, forma: LongArray): FloatArray =
        OnnxTensor.createTensor(ambiente, FloatBuffer.wrap(dados), forma).use { t ->
            rede.run(mapOf(rede.inputNames.first() to t)).use { r -> (r[0] as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also(b::get) } }
        }

    private fun empurrar(fila: FloatArray, novos: FloatArray) {
        fila.copyInto(fila, 0, novos.size)
        novos.copyInto(fila, fila.size - novos.size)
    }

    override fun close() { redeMel.close(); redeSom.close(); opcoes.close() }

    companion object {
        const val PEDACO = 1280
        private const val EMENDA = 480
        private const val FAIXAS = 32
        /** Spectrum rows each chunk adds. */
        private const val NOVAS = 8
        private const val LINHAS = 76
        private const val VETOR = 96
        private const val JANELA = 16
        /** Chunks until the spectrum (10) and the vector window are full, plus the first. */
        const val AQUECER = 1 + 10 + JANELA - 1
    }
}

/** The network trained for the phrase: mean and deviation of each number, then simple layers. */
private class Cabeca(bytes: ByteArray) {
    private class Camada(val entra: Int, val sai: Int, val pesos: FloatArray, val base: FloatArray)
    private val media: FloatArray
    private val desvio: FloatArray
    private val camadas: List<Camada>

    init {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun numeros(n: Int) = FloatArray(n) { b.float }
        val quantas = b.int
        media = numeros(96); desvio = numeros(96)
        camadas = List(quantas) { val entra = b.int; val sai = b.int; Camada(entra, sai, numeros(entra * sai), numeros(sai)) }
    }

    fun nota(vetores: FloatArray): Float {
        var x = FloatArray(vetores.size) { (vetores[it] - media[it % 96]) / desvio[it % 96] }
        camadas.forEachIndexed { i, c ->
            x = FloatArray(c.sai) { j ->
                var s = c.base[j]
                for (k in 0 until c.entra) s += x[k] * c.pesos[j * c.entra + k]
                if (i < camadas.lastIndex) maxOf(s, 0f) else s
            }
        }
        return 1 / (1 + exp(-x[0]))
    }
}

/**
 * A household sound may score high for an instant; "Hey Milo" holds the score for almost half a second.
 * Five of seven 80 ms chunks count. After answering, it rests.
 */
internal class Gatilho(private val limite: Float = LIMITE, private val descanso: Int = 25) {
    private val ultimas = ArrayDeque<Boolean>()
    private var pausa = 0

    fun chamou(nota: Float?): Boolean {
        if (pausa > 0) { pausa--; return false }
        ultimas.addLast(nota != null && nota >= limite)
        if (ultimas.size > JANELA) ultimas.removeFirst()
        if (ultimas.count { it } < PRECISA) return false
        ultimas.clear(); pausa = descanso
        return true
    }

    companion object { const val LIMITE = 0.7f; /** "Milo" alone is short and comes up in conversation: only with near certainty. */ const val LIMITE_DO_NOME = 0.98f; const val PRECISA = 5; const val JANELA = 7 }
}

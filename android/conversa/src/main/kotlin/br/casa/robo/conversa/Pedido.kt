package br.casa.robo.conversa

enum class Periodo { ATRASADAS, HOJE, AMANHA, SEMANA, TUDO }

/** What the person meant. */
sealed interface Pedido {
    data class Criar(val texto: String, val para: String?, val quando: Quando, val tipo: Tipo = Tipo.TAREFA) : Pedido
    data class Listar(val periodo: Periodo) : Pedido
    data class Feitas(val periodo: Periodo) : Pedido
    /** Without a target: "done". */
    data class Concluir(val alvo: String?) : Pedido
    data class Cancelar(val alvo: String?) : Pedido
    /** Just a day or a time, as an answer to "when?". */
    data class Data(val quando: Quando) : Pedido
    data class Comprar(val itens: List<String>) : Pedido
    data object ListaDeCompras : Pedido
    /** Empty: bought everything. */
    data class Comprou(val itens: String) : Pedido
    data object Desfazer : Pedido
    data object QueHoras : Pedido
    data object QueDia : Pedido
    data object Ola : Pedido
    data object TudoBem : Pedido
    data object QuemE : Pedido
    data object Ajuda : Pedido
    /** A question about the phone itself. */
    data class SobreSi(val assunto: Assunto) : Pedido
    data object Piada : Pedido
    data object Carinho : Pedido
    data object Obrigado : Pedido
    data object Tchau : Pedido
    data object Nao : Pedido
    /** "Do you speak Portuguese?" */
    data object OutroIdioma : Pedido
    /** English, but outside what he knows today. */
    data object Pergunta : Pedido
    /** Another language, noise or a stray sentence. */
    data object NaoEntendi : Pedido
}

internal fun re(padrao: String) = Regex(padrao, setOf(RegexOption.IGNORE_CASE))

/** Compares words without accents or case. */
internal fun String.simples() = java.text.Normalizer.normalize(lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

/** Text from which what was already understood is removed bit by bit. */
internal class Sobra(var texto: String) {
    fun tirar(r: Regex): MatchResult? {
        val m = r.find(texto) ?: return null
        texto = texto.removeRange(m.range.first, m.range.last + 1).let { it.take(m.range.first) + " " + it.drop(m.range.first) }.replace(Regex("\\s+"), " ").trim()
        return m
    }
}

/** Joins a loose day and time into a single date. */
internal class MontaQuando(private val agora: java.time.LocalDateTime) {
    enum class Parte { MANHA, TARDE, NOITE }
    var data: java.time.LocalDate? = null
    var repeticao: Repeticao? = null
    var parte: Parte? = null
    private var hora: Int? = null
    private var minuto = 0
    private var exata = false

    /** [exata]: the person said am or pm, or used 24 hours. */
    fun marcar(h: Int, m: Int, exata: Boolean): Boolean {
        if (h !in 0..23 || m !in 0..59) return false
        hora = h; minuto = m; this.exata = exata || h > 12 || h == 0
        return true
    }

    fun daquiA(minutos: Long): Quando {
        val alvo = agora.plusMinutes(minutos)
        return Quando(alvo.toLocalDate(), alvo.toLocalTime().withNano(0))
    }

    fun fechar(): Quando {
        var h = hora
        val hoje = agora.toLocalDate()
        if (h != null && !exata) {
            h = when {
                parte == Parte.MANHA -> if (h == 12) 0 else h
                parte != null -> if (h < 12) h + 12 else h
                // Nobody books the dentist at 3 in the morning.
                h in 1..6 -> h + 12
                h in 7..11 && (data == null || data == hoje) && repeticao == null && java.time.LocalTime.of(h, minuto) <= agora.toLocalTime() -> h + 12
                else -> h
            }
        }
        val quando = h?.let { java.time.LocalTime.of(it, minuto) } ?: when (parte) {
            Parte.MANHA -> java.time.LocalTime.of(9, 0)
            Parte.TARDE -> java.time.LocalTime.of(15, 0)
            Parte.NOITE -> java.time.LocalTime.of(19, 0)
            null -> null
        }
        val passou = quando != null && quando <= agora.toLocalTime()
        val r = repeticao
        val dia = data ?: when {
            r != null -> hoje.minusDays(1).let(r::proxima).let { if (it == hoje && passou) r.proxima(hoje) else it }
            quando != null -> if (passou) hoje.plusDays(1) else hoje
            else -> null
        }
        return Quando(dia, quando, r)
    }
}

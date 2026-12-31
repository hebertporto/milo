package br.casa.robo.conversa

import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID

/** Where the list is stored. Today it is a file on the phone; another store can plug in here. */
interface Guarda {
    fun ler(): List<String>
    fun gravar(linhas: List<String>)
}

class GuardaEmArquivo(private val arquivo: File) : Guarda {
    override fun ler(): List<String> = if (arquivo.exists()) arquivo.readLines().filter { it.isNotBlank() } else emptyList()

    /** Writes alongside and swaps in one go: if the power fails midway, the previous list stays whole. */
    override fun gravar(linhas: List<String>) {
        arquivo.absoluteFile.parentFile?.mkdirs()
        val novo = File(arquivo.path + ".novo")
        novo.outputStream().use { s -> s.write(linhas.joinToString("\n", postfix = "\n").toByteArray()); s.fd.sync() }
        Files.move(novo.toPath(), arquivo.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

/** The home's list. Nothing is erased: completing and canceling only mark the time. */
class ListaDeTarefas(private val guarda: Guarda) {
    /** Lines this version does not understand go back into the file as they were. */
    private val desconhecidas = mutableListOf<String>()
    private var tarefas: List<Tarefa> = guarda.ler().mapNotNull { l -> ler(l) ?: null.also { desconhecidas += l } }
    private var gravadas = tarefas
    private val anteriores = ArrayDeque<List<Tarefa>>()

    val abertas get() = tarefas.filter { it.aberta }.sortedWith(ORDEM)
    fun concluidasDesde(inicio: LocalDateTime) =
        tarefas.filter { it.tipo == Tipo.TAREFA && it.concluidaEm != null && it.canceladaEm == null && it.concluidaEm >= inicio }.sortedBy { it.concluidaEm }

    fun criar(texto: String, para: String?, quando: Quando, tipo: Tipo, agora: LocalDateTime): Tarefa {
        val t = Tarefa(UUID.randomUUID().toString(), texto, agora, para, quando, tipo)
        mudar(tarefas + t)
        return t
    }

    fun remarcar(id: String, quando: Quando) = mudar(tarefas.map { if (it.id == id) it.copy(quando = quando, avisada = false) else it })

    fun comprar(itens: List<String>, agora: LocalDateTime) = mudar(tarefas + itens.map { Tarefa(UUID.randomUUID().toString(), it, agora, tipo = Tipo.COMPRA) })

    fun concluir(ids: Collection<String>, agora: LocalDateTime) = mudar(ids.fold(tarefas) { l, id -> aposConcluir(l, id, agora) })

    fun concluir(id: String, agora: LocalDateTime) = mudar(aposConcluir(tarefas, id, agora))

    fun cancelar(id: String, agora: LocalDateTime) = mudar(tarefas.map { if (it.id == id) it.copy(canceladaEm = agora) else it })

    fun desfazer(): Boolean {
        tarefas = anteriores.removeLastOrNull() ?: return false
        gravar()
        return true
    }

    /** The ones whose time has come and were not announced yet. They leave already marked, so the notice does not repeat. */
    fun tirarAvisos(agora: LocalDateTime): List<Tarefa> {
        val alcancadas = tarefas.map { alcancar(it, agora) }
        val naHora = alcancadas.filter { it.aberta && !it.avisada && it.quando.hora != null && it.atrasada(agora.plusNanos(1)) }
        if (naHora.isEmpty()) {
            if (alcancadas != tarefas) { tarefas = alcancadas; gravar() }
            return emptyList()
        }
        var novas = alcancadas.map { t -> if (naHora.any { it.id == t.id }) t.copy(avisada = true) else t }
        naHora.filter { it.tipo != Tipo.TAREFA }.forEach { novas = aposConcluir(novas, it.id, agora) }
        // Not part of undo: announcing is not a change anyone asked for.
        tarefas = novas
        gravar()
        return naHora.filter { it.quando.data!!.atTime(it.quando.hora) > agora.minusMinutes(AVISO_VALE_MINUTOS) }
    }

    /** A repeating task that fell behind jumps to its most recent turn, instead of piling up. */
    private fun alcancar(t: Tarefa, agora: LocalDateTime): Tarefa {
        val r = t.quando.repeticao
        var data = t.quando.data
        if (!t.aberta || r == null || data == null) return t
        val hora = t.quando.hora ?: LocalTime.MIN
        while (true) { val p = r.proxima(data!!); if (p.atTime(hora) <= agora) data = p else break }
        return if (data == t.quando.data) t else t.copy(quando = t.quando.copy(data = data), avisada = false)
    }

    private fun aposConcluir(lista: List<Tarefa>, id: String, agora: LocalDateTime) = lista.flatMap { t ->
        val r = t.quando.repeticao
        when {
            t.id != id -> listOf(t)
            r == null -> listOf(t.copy(concluidaEm = agora))
            // The record of what was done stays, and the task moves on to the next time.
            else -> {
                var data = r.proxima(t.quando.data ?: agora.toLocalDate())
                while (data.atTime(t.quando.hora ?: LocalTime.MAX) <= agora) data = r.proxima(data)
                listOf(t.copy(id = UUID.randomUUID().toString(), concluidaEm = agora), t.copy(quando = t.quando.copy(data = data), avisada = false))
            }
        }
    }

    private fun mudar(novas: List<Tarefa>) {
        val antes = tarefas
        tarefas = novas
        // Without saving, nothing changed: whoever asked needs to know.
        try { gravar() } catch (e: java.io.IOException) { tarefas = antes; gravadas = antes; throw e }
        anteriores.addLast(antes)
        if (anteriores.size > 20) anteriores.removeFirst()
    }

    private fun gravar() {
        val velhas = gravadas.associateBy { it.id }
        val instante = Instant.now()
        tarefas = tarefas.map { if (velhas[it.id] == it) it else it.copy(mudadaEm = instante) }
        gravadas = tarefas
        guarda.gravar(desconhecidas + tarefas.map(::escrever))
    }

    companion object {
        const val AVISO_VALE_MINUTOS = 60L
        private const val VERSAO = "2"
        private val ORDEM = compareBy<Tarefa>({ it.quando.data ?: LocalDate.MAX }, { it.quando.hora ?: LocalTime.MAX }, { it.criadaEm })

        internal fun escrever(t: Tarefa) = listOf(
            VERSAO, t.id, t.texto, t.para, t.criadaEm, t.quando.data, t.quando.hora,
            when (val r = t.quando.repeticao) {
                null -> null
                Repeticao.Diaria -> "D"
                is Repeticao.Semanal -> "S${r.dia.value}"
                is Repeticao.Mensal -> "M${r.dia}"
            },
            t.tipo, t.concluidaEm, t.canceladaEm, t.avisada, t.mudadaEm,
        ).joinToString("\t") { URLEncoder.encode(it?.toString().orEmpty(), "UTF-8") }

        internal fun ler(linha: String): Tarefa? = runCatching {
            val c = linha.split("\t").map { URLDecoder.decode(it, "UTF-8").ifEmpty { null } }
            // Version 1, from 0.5 and 0.6, did not have the time of the change.
            require((c.size == 12 && c[0] == "1") || (c.size == 13 && c[0] == VERSAO))
            Tarefa(
                id = c[1]!!, texto = c[2]!!, para = c[3], criadaEm = LocalDateTime.parse(c[4]),
                quando = Quando(c[5]?.let(LocalDate::parse), c[6]?.let(LocalTime::parse), c[7]?.let(::lerRepeticao)),
                tipo = Tipo.valueOf(c[8]!!), concluidaEm = c[9]?.let(LocalDateTime::parse), canceladaEm = c[10]?.let(LocalDateTime::parse),
                avisada = c[11].toBoolean(), mudadaEm = c.getOrNull(12)?.let(Instant::parse),
            )
        }.getOrNull()

        private fun lerRepeticao(s: String): Repeticao = when (s[0]) {
            'D' -> Repeticao.Diaria
            'S' -> Repeticao.Semanal(DayOfWeek.of(s.drop(1).toInt()))
            'M' -> Repeticao.Mensal(s.drop(1).toInt())
            else -> error("Repetição desconhecida: $s")
        }
    }
}

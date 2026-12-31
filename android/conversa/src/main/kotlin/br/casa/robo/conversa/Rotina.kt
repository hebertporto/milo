package br.casa.robo.conversa

import java.net.URLDecoder
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID
import kotlin.random.Random

/**
 * @param conferir an adult needs to know. He only asks whether it was already done, never tells anyone to do it again,
 * sends them to ask an adult when in doubt and tells the first adult he recognizes.
 */
data class PassoDaRotina(val texto: String, val conferir: Boolean = false)

/** What someone does before leaving, one step at a time. The parents write the steps, in Settings. */
data class Rotina(
    /** The id in :rostos: the camera starts the routine when it sees this person. Null: starts only by voice, tap or time. */
    val pessoa: String?,
    val nome: String,
    val passos: List<PassoDaRotina>,
    val dias: Set<DayOfWeek> = DayOfWeek.entries.toSet() - setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
    /** Before this time he does not bring up the routine. */
    val comeca: LocalTime = LocalTime.of(7, 0),
    /** Time to leave home. After it, silence. Null: valid all day, without counting minutes, and it comes up again when the person reappears. */
    val sai: LocalTime? = LocalTime.of(8, 0),
    /** If nobody has started by now, he calls once aloud. Null: just waits. */
    val chama: LocalTime? = null,
    /** Only valid on this date, instead of [dias]. */
    val so: LocalDate? = null,
    val id: String = UUID.randomUUID().toString(),
    /** For syncing later: the newest change wins. */
    val mudadaEm: Instant? = null,
)

/** Days without school: from [de] to the eve of [volta]. */
data class Folga(val de: LocalDate, val volta: LocalDate) {
    operator fun contains(d: LocalDate) = d >= de && d < volta
}

/** What the screen shows during the routine. */
data class QuadroDaRotina(
    val id: String,
    val nome: String,
    val passos: List<Item>,
    /** Null: no time to finish. */
    val minutosParaSair: Int?,
    /** False: nobody has started yet, and the screen only offers the start. */
    val comecou: Boolean,
) {
    data class Item(val texto: String, val feito: Boolean)
    val atual get() = passos.firstOrNull { !it.feito }
}

/**
 * Leads the routine: says a step, waits, asks calmly and celebrates.
 * Says little on purpose: one question per late step, the five-minute warning and the time to leave.
 */
class CondutorDeRotinas(
    private val guarda: Guarda,
    private val sorte: Random = Random.Default,
    /** Receives what happened, to check later. Steps go by number, without name or text. */
    private val registrar: (String) -> Unit = {},
    /** Uses up a person's hello of the day and says whether they had not heard it yet: a second routine does not greet again. */
    private val cumprimentar: (String, LocalDateTime) -> Boolean = { _, _ -> true },
) {
    private class Andamento(val dia: LocalDate) {
        var comecou = false
        /** The time the person said they did it. */
        val feitos = LinkedHashMap<String, LocalTime>()
        /** Steps to check that got no certain answer. The routine goes on, and an adult finds out. */
        val duvidas = mutableSetOf<String>()
        /** What was already told to an adult. */
        val contados = mutableSetOf<String>()
        var falouEm: LocalDateTime? = null
        var lembrou = false
        var chamou = false
        var avisouCinco = false
        var avisouSaida = false
        fun passou(p: PassoDaRotina) = p.texto in feitos || p.texto in duvidas
    }
    private class Presenca(var desde: LocalDateTime, var visto: LocalDateTime, var voltou: Boolean = true, var voltouDeLonge: Boolean = false)
    private enum class Pergunta { FEZ, ESTA_AQUI }

    private val desconhecidas = mutableListOf<String>()
    private val andamentos = HashMap<String, Andamento>()
    private val presencas = HashMap<String, Presenca>()
    /** The last routine he talked about: it is the one a "done" with nothing else refers to. */
    private var emFoco: String? = null
    private var pergunta: Pergunta? = null
    private var ultimoFeito: Pair<String, String>? = null
    /** The question open at the last sentence: it stands again if the model does not answer. */
    private var perguntaDaFrase: Pergunta? = null

    var rotinas: List<Rotina> = emptyList()
        private set
    var folga: Folga? = null
        private set

    init {
        for (l in guarda.ler()) {
            val c = l.split("\t").map { URLDecoder.decode(it, "UTF-8") }
            runCatching {
                when (c[0]) {
                    "rotina1" -> rotinas = rotinas + Rotina(
                        c[2].ifEmpty { null }, c[3], c[8].linhas().map { PassoDaRotina(it.drop(1), it[0] == '!') },
                        c[4].map { DayOfWeek.of(it.digitToInt()) }.toSet(), LocalTime.parse(c[5]), c[6].ifEmpty { null }?.let(LocalTime::parse), c[7].ifEmpty { null }?.let(LocalTime::parse), c[10].ifEmpty { null }?.let(LocalDate::parse), c[1], c[9].ifEmpty { null }?.let(Instant::parse),
                    )
                    "folga1" -> folga = Folga(LocalDate.parse(c[1]), LocalDate.parse(c[2]))
                    "dia1" -> andamentos[c[1]] = Andamento(LocalDate.parse(c[2])).apply {
                        comecou = true
                        c[3].linhas().forEach { feitos[it.substringAfter(' ')] = LocalTime.parse(it.substringBefore(' ')) }
                        duvidas += c[4].linhas(); contados += c[5].linhas()
                    }
                    else -> error("linha desconhecida")
                }
            }.onFailure { desconhecidas += l }
        }
    }

    fun salvar(nova: Rotina) {
        val r = nova.copy(mudadaEm = Instant.now())
        rotinas = if (rotinas.any { it.id == r.id }) rotinas.map { if (it.id == r.id) r else it } else rotinas + r
        gravar()
    }

    fun apagar(id: String) { rotinas = rotinas.filter { it.id != id }; andamentos.remove(id); gravar() }

    fun mudarFolga(f: Folga?) { folga = f; gravar() }

    private fun ehDia(r: Rotina, d: LocalDate) = r.passos.isNotEmpty() && if (r.so != null) d == r.so else d.dayOfWeek in r.dias && folga?.contains(d) != true

    /** The ones that apply now: right day, with school, between the start and leaving times. */
    private fun valendo(agora: LocalDateTime) = rotinas.filter { ehDia(it, agora.toLocalDate()) && agora.toLocalTime() >= it.comeca && (it.sai == null || agora.toLocalTime() < it.sai) }

    private fun andamento(r: Rotina, agora: LocalDateTime): Andamento =
        andamentos[r.id]?.takeIf { it.dia == agora.toLocalDate() } ?: Andamento(agora.toLocalDate()).also { andamentos[r.id] = it }

    private fun faltam(r: Rotina, agora: LocalDateTime) = andamento(r, agora).let { a -> r.passos.filterNot(a::passou) }
    private fun pendentes(agora: LocalDateTime) = valendo(agora).filter { faltam(it, agora).isNotEmpty() }

    /** There is a routine at this time: he stays awake, even if it is early. */
    fun vale(agora: LocalDateTime) = valendo(agora).any { it.sai != null }

    /** Whoever is in the middle of the routine does not get the ordinary hello. */
    fun ocupa(pessoa: String, agora: LocalDateTime) = pendentes(agora).any { it.pessoa == pessoa }

    /** For the screen: the routine in focus first, then the others still left. */
    fun quadros(agora: LocalDateTime): List<QuadroDaRotina> = pendentes(agora).sortedByDescending { it.id == emFoco }.map { r ->
        val a = andamento(r, agora)
        QuadroDaRotina(r.id, r.nome, r.passos.map { QuadroDaRotina.Item(it.texto, a.passou(it)) }, minutos(r, agora), a.comecou)
    }

    /**
     * Call several times per second with who the camera recognizes, even during a conversation. The answer counts as said.
     * @param adultos which of the [presentes] may receive the message about a step to check.
     */
    fun notar(presentes: Set<String>, adultos: Set<String>, agora: LocalDateTime, podeFalar: Boolean): Resposta? {
        for (id in presentes) {
            val p = presencas.getOrPut(id) { if (rotinas.any { it.pessoa == id }) registrar("visto pela primeira vez"); Presenca(agora, agora) }
            val fora = Duration.between(p.visto, agora)
            // Negative: the clock went back, as at the end of daylight saving time.
            if (fora >= SUMIU || fora.isNegative) p.desde = agora
            if (fora >= SAIU) p.voltou = true
            if (fora >= SAIU_DE_LONGE) p.voltouDeLonge = true
            if (fora >= SAIU && rotinas.any { it.pessoa == id }) registrar("reapareceu depois de ${fora.toMinutes()} min")
            p.visto = agora
        }
        if (!podeFalar) return null
        for (r in valendo(agora)) conduzir(r, presentes, agora)?.let { return it }
        if (adultos.any { parou(it, agora) }) return contar(agora)
        return null
    }

    private fun parou(id: String, agora: LocalDateTime) = presencas[id]?.let { it.visto == agora && Duration.between(it.desde, agora) >= PAROU } == true

    private fun conduzir(r: Rotina, presentes: Set<String>, agora: LocalDateTime): Resposta? {
        val a = andamento(r, agora)
        val faltam = faltam(r, agora)
        val aqui = r.pessoa != null && r.pessoa in presentes && parou(r.pessoa, agora)
        if (!a.comecou) {
            if (aqui) return comecar(r, agora)
            if (r.chama == null || a.chamou || agora.toLocalTime() < r.chama) return null
            a.chamou = true
            return dizer(r, agora, Resposta("${r.nome}! Are you here? Let's start your morning.", atenta = true)).also { pergunta = Pergunta.ESTA_AQUI }
        }
        // The two time warnings go out even with nobody in the camera: the person may be near, putting shoes on.
        val restam = minutos(r, agora) ?: SEM_HORA
        if (restam <= 1 && !a.avisouSaida) {
            a.avisouSaida = true; a.avisouCinco = true
            return dizer(r, agora, Resposta("${r.nome}, it's time to go! ${resto(faltam)}Have a great day!", Tom.FELIZ, continuar = false))
        }
        if (faltam.isEmpty()) return null
        if (restam <= 5 && !a.avisouCinco) {
            a.avisouCinco = true
            return dizer(r, agora, Resposta("${r.nome}, $restam minutes until you leave. ${resto(faltam)}".trim(), continuar = false))
        }
        if (!aqui || restam <= 5) return null
        val p = presencas.getValue(r.pessoa)
        // Already reminded: with no time to finish, only brings it up again when the person leaves and reappears.
        if (a.lembrou && !(r.sai == null && p.voltouDeLonge)) return null
        val calado = Duration.between(a.falouEm ?: agora.minus(ESPERA_MAXIMA), agora)
        // Each step has its share of the time left. Someone who just came back probably finished earlier.
        val parte = if (r.sai == null) ESPERA_MINIMA else Duration.ofMinutes(restam.toLong()).dividedBy(faltam.size.toLong()).coerceIn(ESPERA_MINIMA, ESPERA_MAXIMA)
        if (calado < (if (p.voltou) ESPERA_VOLTA else parte)) return null
        p.voltou = false
        p.voltouDeLonge = false
        a.lembrou = true
        registrar("lembrou o passo ${numero(r, faltam[0])}")
        pergunta = Pergunta.FEZ
        val f = faltam[0]
        return dizer(r, agora, Resposta(if (f.conferir) "${r.nome}, a quick check. ${frase(f)}: did you already do that?" else um("Hey ${r.nome}! ${frase(f)}. Is it done?", "How is it going, ${r.nome}? ${frase(f)}: done?"), atenta = true))
    }

    /** Tells an adult what they need to check, once. Without an answer, waits for the leaving time. */
    private fun contar(agora: LocalDateTime): Resposta? {
        for (r in rotinas) {
            val a = andamentos[r.id]?.takeIf { it.dia == agora.toLocalDate() } ?: Andamento(agora.toLocalDate())
            if (!ehDia(r, a.dia)) continue
            val acabou = r.sai != null && agora.toLocalTime() >= r.sai
            val novos = r.passos.filter { it.conferir && it.texto !in a.contados && (a.passou(it) || acabou) }
            if (novos.isEmpty()) continue
            andamentos[r.id] = a
            a.comecou = true
            a.contados += novos.map { it.texto }
            gravar()
            val (feitos, incertos) = novos.partition { it.texto in a.feitos }
            return Resposta(
                "A quick note about ${r.nome}. " +
                    feitos.joinToString("") { "${frase(it)}: ${r.nome} said it was done at ${Falas.hora(a.feitos.getValue(it.texto))}. " } +
                    incertos.joinToString("") { "${frase(it)}: I did not get a clear answer. Please check. " }.trimEnd(),
                if (incertos.isEmpty()) Tom.NORMAL else Tom.PREOCUPADO, continuar = false,
            )
        }
        return null
    }

    /** The stored routines and whether they apply on [dia], to check over the cable. Read only. */
    fun resumo(dia: LocalDate): String = rotinas.joinToString(" | ") { r ->
        val quando = if (ehDia(r, dia)) "VALE" else "não vale"
        val dias = r.so?.let { "só em $it" } ?: r.dias.sorted().joinToString(",") { it.name.take(3) }
        "[${r.id}] $quando em $dia: ${r.nome}, $dias, das ${r.comeca} até ${r.sai ?: "o fim do dia"}, chama ${r.chama ?: "não"}, ${r.passos.size} passos: " + r.passos.joinToString("; ") { it.texto + if (it.conferir) " (conferir)" else "" }
    }.ifEmpty { "nenhuma rotina guardada" } + (folga?.let { " | folga de ${it.de} até a volta em ${it.volta}" } ?: "")

    /** The on-screen buttons. */
    fun comecar(id: String, agora: LocalDateTime): Resposta? = pendentes(agora).find { it.id == id }?.let { comecar(it, agora) }
    fun feito(id: String, agora: LocalDateTime): Resposta? = pendentes(agora).find { it.id == id }?.let { registrar("botão Done"); concluir(it, faltam(it, agora)[0], agora) }

    /**
     * Is what was said about the routine? Null: the ordinary conversation answers.
     * @param modelo there is a model to interpret. Then only short answers to what he asked, commands said
     * in full and the steps to check, which never leave the phone, stay here. The rest is the model's.
     * @param denovo the model did not answer this same sentence.
     */
    internal fun ouvir(dito: String, pedido: Pedido, agora: LocalDateTime, modelo: Boolean = false, denovo: Boolean = false, comTimer: Boolean = false): Resposta? {
        if (!denovo) perguntaDaFrase = pergunta
        val perguntado = perguntaDaFrase
        pergunta = null
        val t = dito.trim()
        fun tem(p: String) = re(p).containsMatchIn(t)
        /** With the model, the whole sentence counts; without it, the beginning is enough. */
        fun disse(inteira: String, solta: String) = if (modelo) Ingles.so(t, inteira) else tem(solta)
        fun curta(n: Int = 4) = !modelo || Ingles.curta(t, n)

        if (tem("^(?:(?:milo|hey|so|and) )*(?:did|have) (?:i|we)\\b")) jaFez(t, agora, soConferir = modelo)?.let { return it }
        ultimoFeito?.let { (id, texto) ->
            if (pedido == Pedido.Desfazer && (!modelo || Ingles.so(t, DESFAZER)) || Ingles.so(t, "(?:no )?i (?:didn't|did not|haven't)(?: (?:do|done|finish|finished))?(?: (?:it|that|this))?(?: yet)?") || tem("^(?:no )?i (?:didn't|did not|haven't)\\b") && Palavras.falaDe(t, texto)) {
                ultimoFeito = null
                val r = rotinas.find { it.id == id }?.takeIf { it in valendo(agora) } ?: return@let
                andamento(r, agora).run { feitos.remove(texto); contados.remove(texto) }
                gravar()
                return passo(r, "Okay, I took that back. Now", agora)
            }
        }
        val pendentes = pendentes(agora)
        if (pendentes.isEmpty()) return null
        if (disse("(?:(?:let's|can you|can we|could you|please|i want to|time to) )*(?:start|begin)(?: [a-z']+){0,3} (?:morning|routine|day|steps)", "\\b(?:start|begin)\\b.*\\b(?:morning|routine|day|steps)\\b")) {
            val alvo = pendentes.filter { it.nome.simples() in t.simples() }
                .ifEmpty { pendentes.filter { r -> presencas[r.pessoa]?.let { Duration.between(it.visto, agora) < SUMIU } == true } }.ifEmpty { pendentes }
            return alvo.singleOrNull()?.let { comecar(it, agora) } ?: Resposta("Whose morning? Say: start ${alvo[0].nome}'s morning.")
        }
        val r = pendentes.find { it.id == emFoco } ?: pendentes.singleOrNull() ?: return null
        if (perguntado == Pergunta.ESTA_AQUI && curta() && (pedido == Pedido.Ola || tem("$SIM|\\b(?:here|coming|let's go|okay|ok)\\b"))) return comecar(r, agora)
        if (!andamento(r, agora).comecou) return null
        val atual = faltam(r, agora)[0]
        val fez = perguntado == Pergunta.FEZ
        return when {
            atual.conferir && curta(8) && tem("\\b(?:don't know|do not know|don't remember|do not remember|not sure|maybe|i think|i forgot)\\b") || atual.conferir && disse(PULAR, "^skip\\b") -> duvidar(r, atual, agora)
            pedido == Pedido.Concluir(null) || (fez && curta() && tem(SIM)) -> concluir(r, atual, agora)
            fez && curta(6) && tem("^(?:no|nope|not yet|almost|wait|not really|in a (?:minute|second)|one (?:minute|second)|hold on|i'm (?:doing|working))\\b") ->
                dizer(r, agora, Resposta(um("No problem. Keep going, you've got this!", "Okay! I'm cheering for you!"), Tom.FELIZ, continuar = false))
            disse("(?:what's|what is|whats) (?:next|left|the next (?:one|step|thing))(?: for me)?|what (?:now|else)|what (?:do|should) i do(?: next)?", "\\b(?:what's|what is|whats) (?:next|left|the next)\\b|\\bwhat (?:now|do i do|should i do|else)\\b") -> passo(r, "Now", agora)
            !(modelo && (comTimer || r.sai == null)) && disse("how (?:much time|many minutes|long)(?: more)?(?: (?:do (?:i|we) have|is|are|until|till|before|left|(?:i|we) (?:leave|go)|school|to go))*", "\\bhow (?:much time|many minutes|long)\\b") -> dizer(r, agora, Resposta((minutos(r, agora)?.let { "You have ${tempo(it)}. " } ?: "No rush. ") + resto(faltam(r, agora)).trim(), continuar = false))
            disse(PULAR, "^skip\\b") -> concluir(r, atual, agora, pulou = true)
            pedido is Pedido.Concluir -> faltam(r, agora).filter { if (modelo) Palavras.falaDe(t, it.texto) else Palavras.emComum(pedido.alvo.orEmpty(), it.texto) > 0 }.let { l -> l.find { it == atual } ?: l.singleOrNull() }?.let { concluir(r, it, agora) }
            else -> null
        }
    }

    /** What the model may know of today's routine. A step to check does not leave here: [jaFez] answers for it. */
    internal fun contarPassos(agora: LocalDateTime): String? = rotinas.filter { ehDia(it, agora.toLocalDate()) }.mapNotNull { r ->
        val a = andamento(r, agora)
        r.passos.filterNot { it.conferir }.ifEmpty { null }?.joinToString("; ", "Morning steps${if (rotinas.size > 1) " of ${r.nome}" else ""} today: ", ".") { p -> minuscula(p) + (a.feitos[p.texto]?.let { ", done at ${Falas.hora(it)}" } ?: ", not done") }
    }.joinToString(" ").ifEmpty { null }

    /** The model understood someone did something, and that is a step missing now. */
    internal fun fizeram(oQue: String, agora: LocalDateTime): Resposta? = pendentes(agora).filter { andamento(it, agora).comecou }.sortedByDescending { it.id == emFoco }
        .firstNotNullOfOrNull { r -> faltam(r, agora).singleOrNull { Palavras.falaDe(oQue, it.texto) }?.let { concluir(r, it, agora) } }

    /** "Did I ...?": answers with the noted time. Without a record, does not guess. */
    private fun jaFez(t: String, agora: LocalDateTime, soConferir: Boolean): Resposta? {
        // "Did I take it?" does not say the name, and the most serious doubt is about the step to check.
        val semNome = Ingles.so(t, "(?:did|have) (?:i|we) (?:already |just )?(?:take|taken|do|done|have|had) (?:it|that|them|mine)(?: (?:already|yet|today|this morning))?")
        fun fala(p: PassoDaRotina) = if (semNome) p.conferir else (p.conferir || !soConferir) && Palavras.falaDe(t, p.texto)
        val r = (rotinas.filter { it.id == emFoco } + rotinas).filter { ehDia(it, agora.toLocalDate()) }.firstOrNull { it.passos.any(::fala) } ?: return null
        val p = r.passos.filter(::fala).maxBy { Palavras.emComum(t, it.texto) }
        val hora = andamento(r, agora).feitos[p.texto]
        return when {
            hora != null -> Resposta("${frase(p)}: you told me it was done at ${Falas.hora(hora)}.", continuar = false)
            p.conferir -> Resposta("${frase(p)}: I don't have that as done today. Please ask a grown-up before you do anything.", Tom.PREOCUPADO, continuar = false)
            else -> Resposta("${frase(p)}: not yet, I think.", continuar = false)
        }
    }

    private fun comecar(r: Rotina, agora: LocalDateTime): Resposta {
        val a = andamento(r, agora)
        val primeira = !a.comecou
        a.comecou = true
        r.pessoa?.let { presencas[it]?.run { voltou = false; voltouDeLonge = false } }
        gravar()
        if (!primeira) return passo(r, "Now", agora)
        registrar("começou")
        val oi = r.pessoa == null || cumprimentar(r.pessoa, agora)
        val m = minutos(r, agora)
        if (m == null) {
            val n = r.passos.size
            return passo(r, (if (oi) um("Good morning", "Hi", "Hey").let { if (agora.hour < 12) it else "Hi" } + ", ${r.nome}! " else "${r.nome}, ") + if (n == 1) "I have one thing for you" else "I have $n things for you. First", agora)
        }
        // Arrived just in time: the start already tells the time, and the five-minute warning would be repetition.
        if (m <= 6) a.avisouCinco = true
        return passo(r, (if (oi) "Hi, ${r.nome}! You" else "${r.nome}, you") + " have ${tempo(m)}. First", agora)
    }

    private fun passo(r: Rotina, antes: String, agora: LocalDateTime): Resposta {
        andamento(r, agora).lembrou = false
        val p = faltam(r, agora)[0]
        // Does not tell anyone to do it: whoever cannot remember must not hear an order to repeat it.
        val fala = if (p.conferir) "$antes, a check: ${minuscula(p)}. If you already did it, tell me. If you are not sure, ask a grown-up." else "$antes: ${minuscula(p)}."
        registrar("disse o passo ${numero(r, p)}")
        // Whoever does it right away answers "done". If nobody answers, the microphone closes quietly.
        return dizer(r, agora, Resposta(fala, Tom.FELIZ, atenta = true))
    }

    private fun numero(r: Rotina, p: PassoDaRotina) = r.passos.indexOf(p) + 1

    private fun duvidar(r: Rotina, p: PassoDaRotina, agora: LocalDateTime): Resposta {
        andamento(r, agora).duvidas += p.texto
        gravar()
        val aviso = "Okay. Please ask a grown-up about that one first."
        return if (faltam(r, agora).isEmpty()) dizer(r, agora, Resposta(aviso, Tom.PREOCUPADO, continuar = false)) else passo(r, "$aviso After that", agora).copy(tom = Tom.PREOCUPADO)
    }

    private fun concluir(r: Rotina, p: PassoDaRotina, agora: LocalDateTime, pulou: Boolean = false): Resposta {
        val a = andamento(r, agora)
        a.comecou = true
        a.feitos[p.texto] = agora.toLocalTime().withNano(0)
        ultimoFeito = r.id to p.texto
        gravar()
        registrar((if (pulou) "pulou" else "confirmou") + " o passo ${numero(r, p)}")
        val faltam = faltam(r, agora)
        if (faltam.isEmpty()) {
            val m = minutos(r, agora)
            registrar("terminou")
            if (m == null) return dizer(r, agora, Resposta(um("You did it, ${r.nome}! All ${r.passos.size} done. High five!", "That's everything, ${r.nome}! You're a star. Have a great day!"), Tom.FELIZ, continuar = false))
            val fim = if (m >= SOBRA_PARA_AVISO) "You still have ${tempo(m)}." else "You're ready to go. Have a great day!"
            if (m < SOBRA_PARA_AVISO) a.avisouSaida = true
            return dizer(r, agora, Resposta("You did it, ${r.nome}! $fim", Tom.FELIZ, continuar = false))
        }
        val viva = if (pulou) "Okay, skipping that." else um("Nice work!", "Awesome!", "Way to go!", "Great job, ${r.nome}!", "Yes! High five!")
        return passo(r, "$viva " + if (faltam.size == 1) "Last one" else "Next", agora)
    }

    private fun dizer(r: Rotina, agora: LocalDateTime, resposta: Resposta): Resposta {
        emFoco = r.id
        andamento(r, agora).falouEm = agora
        return resposta
    }

    private fun resto(faltam: List<PassoDaRotina>) = when (faltam.size) {
        0 -> ""
        1 -> "One thing left: ${minuscula(faltam[0])}. "
        2, 3 -> "Left: ${Falas.lista(faltam.map(::minuscula))}. "
        else -> "Left: ${faltam.take(2).joinToString(", ") { minuscula(it) }} and ${faltam.size - 2} more. "
    }

    private fun minutos(r: Rotina, agora: LocalDateTime) = r.sai?.let { ((Duration.between(agora.toLocalTime(), it).seconds + 59) / 60).toInt() }
    private fun tempo(m: Int) = if (m == 1) "1 minute" else "$m minutes"
    private fun frase(p: PassoDaRotina) = p.texto.trim().trimEnd('.', '!').replaceFirstChar(Char::uppercase)
    private fun minuscula(p: PassoDaRotina) = p.texto.trim().trimEnd('.', '!').let { if (it.startsWith("I ") || it.startsWith("I'") || it.take(2).all(Char::isUpperCase)) it else it.replaceFirstChar(Char::lowercase) }
    private fun um(vararg s: String) = s[sorte.nextInt(s.size)]

    private fun gravar() = guarda.gravar(
        desconhecidas +
            rotinas.map { r ->
                linha("rotina1", r.id, r.pessoa, r.nome, r.dias.map { it.value }.sorted().joinToString(""), r.comeca, r.sai, r.chama, r.passos.joinToString("\n") { (if (it.conferir) "!" else "-") + it.texto }, r.mudadaEm, r.so)
            } +
            listOfNotNull(folga?.let { linha("folga1", it.de, it.volta) }) +
            andamentos.filterValues { it.comecou }.map { (id, a) ->
                linha("dia1", id, a.dia, a.feitos.entries.joinToString("\n") { "${it.value} ${it.key}" }, a.duvidas.joinToString("\n"), a.contados.joinToString("\n"))
            },
    )

    private fun linha(vararg c: Any?) = c.joinToString("\t") { URLEncoder.encode(it?.toString().orEmpty(), "UTF-8") }
    private fun String.linhas() = split("\n").filter { it.isNotBlank() }

    companion object {
        private const val SIM = "^(?:yes|yeah|yep|yup|sure|uh huh|i did|of course|all done|ready|finished|done)\\b"
        internal const val DESFAZER = "undo(?: (?:it|that|this))?|(?:put|take) (?:it|that) back"
        private const val PULAR = "skip(?: (?:it|that|this|this one|that one|this step|that step))?"
        /** Waits a moment before speaking: someone just passing is not called, and a mix-up of people corrects itself. */
        val PAROU: Duration = Duration.ofSeconds(2)
        val SUMIU: Duration = Duration.ofMillis(2_500)
        /** Time away that looks like having gone to do the step. */
        val SAIU: Duration = Duration.ofSeconds(45)
        val ESPERA_VOLTA: Duration = Duration.ofSeconds(90)
        val ESPERA_MINIMA: Duration = Duration.ofMinutes(2)
        val ESPERA_MAXIMA: Duration = Duration.ofMinutes(6)
        const val SOBRA_PARA_AVISO = 4
        private const val SEM_HORA = Int.MAX_VALUE
        val SAIU_DE_LONGE: Duration = Duration.ofMinutes(5)
    }
}

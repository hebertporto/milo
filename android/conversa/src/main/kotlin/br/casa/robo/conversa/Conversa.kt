package br.casa.robo.conversa

import java.time.Duration
import java.time.LocalDateTime
import kotlin.random.Random

enum class Tom { NORMAL, FELIZ, CONFUSO, PREOCUPADO }

/** What the robot says, with which face, and whether it keeps listening afterwards. */
data class Resposta(
    val fala: String,
    val tom: Tom = Tom.NORMAL,
    val continuar: Boolean = true,
    /** Items to show on screen, when the answer is a list. */
    val itens: List<String> = emptyList(),
    /** Which of the heard versions made sense. */
    val ouvido: String? = null,
    /** He started the question: if nobody answers, or only noise comes, ends quietly instead of saying he did not understand. */
    val atenta: Boolean = false,
    /** A sentence for the home computer to interpret. The line is the one that fills the wait. With [Tom.CONFUSO], not even the phone knows whether it was with him. */
    val pesquisar: String? = null,
    /** False when he understood the question but could not answer it. */
    val soube: Boolean = true,
    /** An alarm: repeats until someone taps him or he gives up. */
    val insistir: Boolean = false,
    /** Only the phone knows what was said: the routine's next step may be one that never leaves it. */
    val reservada: Boolean = false,
)

/**
 * The head of the conversation: receives what was heard and decides the answer. Knows neither microphone nor screen.
 * Milo only speaks English. An English recognizer turns another language into loose words, which form no request:
 * they fall into [Pedido.NaoEntendi], and he looks confused.
 */
class Conversa(
    private val lista: ListaDeTarefas,
    private val agora: () -> LocalDateTime = LocalDateTime::now,
    private val sorte: Random = Random.Default,
    private val rotinas: CondutorDeRotinas? = null,
    /** The home computer is paired. */
    private val temSabio: () -> Boolean = { false },
    /** How the phone is now. */
    private val sistema: () -> Sistema? = { null },
    /** There is someone unknown in view. */
    private val comEstranho: () -> Boolean = { false },
    /** The family calendar, which comes from the Mac mini. */
    private val dia: DiaDaCasa? = null,
) {
    private sealed interface Espera {
        data class Dia(val id: String) : Espera
        data class Texto(val pedido: Pedido.Criar) : Espera
        /** He mentioned these tasks and asked whether they were done. */
        data class Fez(val ids: List<String>) : Espera
        data class Qual(val ids: List<String>, val cancelar: Boolean) : Espera
    }

    private var espera: Espera? = null
    /** The last task mentioned, for "done" and "cancel it". */
    private var citada: String? = null
    private var piada = sorte.nextInt(Falas.piadas.size)
    private var seguidasSemEntender = 0

    /** A new conversation does not inherit the previous one's question. */
    fun comecar() { espera = null; citada = null; seguidasSemEntender = 0; trocas.clear() }

    private val trocas = ArrayDeque<Troca>()
    /** What the known sentences understood from the sentence that went to the computer: a fallback if it does not answer. */
    private var reserva: Pedido = Pedido.NaoEntendi
    /** The sentence that went to the computer. */
    private var frase = ""
    /** What the last tool did because of that sentence. */
    private var feita: Resposta? = null
    /** Some tool touched the list. */
    private var mudou = false
    /** The last exchanges of this conversation. */
    val antes: List<Troca> get() = trocas.toList()

    /** Turns what came from the home computer into his line. */
    fun contar(pedida: Resposta, a: Achado?): Resposta {
        val dito = pedida.pesquisar ?: return pedida
        val f = feita
        feita = null
        // The model did not answer: the routine's simple rules apply again.
        val daRotina = if (a == null && f == null) rotinas?.ouvir(frase, reserva, agora(), denovo = true) else null
        val conhecida = reserva != Pedido.Pergunta && reserva != Pedido.NaoEntendi
        val r = when {
            // The tool already changed the list and the network dropped afterwards: tells what was done, without doing it again.
            a == null && f != null -> f
            daRotina != null -> daRotina
            // The computer only learned that the step was marked. The phone is the one that says the next.
            f?.reservada == true -> f
            a == null && reserva == Pedido.Pergunta -> Resposta("I can't reach the home computer right now, and I need it for that one. Is it turned on?", Tom.PREOCUPADO, soube = false)
            a == null -> atender(reserva, agora())
            a.motivo == Achado.NAO_ENTENDEU -> naoEntendi()
            // "I took my medicine" is a known and safe request: the model gives no opinion, and the list records it.
            a.motivo == Achado.DELICADO && conhecida -> atender(reserva, agora())
            // A reminder asked for explicitly must not get lost because the model only answered kindly or looked at something else.
            !mudou && mudaALista(reserva) -> atender(reserva, agora())
            else -> Resposta(a.fala, f?.tom ?: if (a.sabe) Tom.FELIZ else Tom.NORMAL, f?.continuar ?: true, f?.itens.orEmpty(), soube = a.sabe, atenta = f?.atenta == true)
        }
        seguidasSemEntender = if (r.tom == Tom.CONFUSO) seguidasSemEntender + 1 else 0
        if (r.soube && r.tom != Tom.CONFUSO) { trocas.addLast(Troca(dito, r.fala)); if (trocas.size > 3) trocas.removeFirst() }
        return r.copy(ouvido = pedida.ouvido)
    }

    /** [ouvidos]: the recognizer's versions, from most likely to least. */
    fun responder(ouvidos: List<String>, /** A question from the cable: does not enter the family's memory. */ teste: Boolean = false, /** Talvez ninguém tenha chamado: o modelo confere se é com ele. */ talvez: Boolean = false): Resposta {
        emTeste = teste
        talvezEngano = talvez
        val quando = agora()
        val esperando = espera
        espera = null
        val lidos = ouvidos.map { it to Ingles.entender(it, quando) }
        val (dito, pedido) = lidos.firstOrNull { it.second != Pedido.NaoEntendi && it.second != Pedido.Pergunta }
            ?: lidos.firstOrNull { it.second != Pedido.NaoEntendi }
            ?: (ouvidos.firstOrNull().orEmpty() to Pedido.NaoEntendi)
        val r = esperando?.let { continuar(it, ouvidos, dito, pedido, quando) } ?: dia?.ouvir(dito, pedido.semOQueEstaNaLista(), quando, comEstranho()) ?: rotinas?.ouvir(dito, pedido, quando, modelo = temSabio(), comTimer = timersAbertos.isNotEmpty()) ?: pesquisar(ouvidos, pedido) ?: atender(pedido, quando)
        if (r.pesquisar != null) return r.copy(ouvido = r.pesquisar)
        seguidasSemEntender = if (r.tom == Tom.CONFUSO) seguidasSemEntender + 1 else 0
        return r.copy(ouvido = dito)
    }

    /** What is on the phone's list under that name belongs to it, not to the calendar. */
    private fun Pedido.semOQueEstaNaLista() = if (this is Pedido.Concluir && alvo != null && lista.abertas.any { Palavras.falaDe(alvo, it.escrito) }) Pedido.NaoEntendi else this

    /** Only a goodbye, a thank-you or a no. */
    fun soEncerra(ouvidos: List<String>) = Ingles.soEncerra(ouvidos.firstOrNull().orEmpty())

    /** What he says on his own, or nothing. Call from time to time. */
    fun avisar(): Resposta? {
        val quando = agora()
        val t = lista.tirarAvisos(quando)
        if (t.isEmpty()) return null
        t.forEach { acabouDeOuvir(it.id, quando) }
        val falas = t.map {
            when (it.tipo) {
                Tipo.TIMER -> "Beep beep! Your ${it.texto} is done."
                Tipo.DESPERTADOR -> "Wake up! It's ${Falas.hora(quando.toLocalTime())}."
                Tipo.TAREFA, Tipo.COMPRA -> "${it.para?.replaceFirstChar(Char::uppercase)?.plus(", it's") ?: "It's"} time: ${Falas.paraVoce(it.texto)}."
            }
        }
        val tarefa = t.singleOrNull { it.tipo == Tipo.TAREFA }
        espera = null
        citada = tarefa?.id
        // Only opens the microphone if someone can answer "done".
        return Resposta(falas.joinToString(" "), Tom.FELIZ, insistir = t.any { it.tipo == Tipo.TIMER || it.tipo == Tipo.DESPERTADOR }, continuar = tarefa != null, itens = t.filter { it.tipo == Tipo.TAREFA }.map { Falas.linha(it.copy(quando = it.quando.copy(data = null, hora = null)), quando) })
    }

    /** When each task can be reminded again, and how many times it was today. */
    private class Lembrete(var depoisDe: LocalDateTime) { var dia: java.time.LocalDate? = null; var vezes = 0 }
    private val lembretes = HashMap<String, Lembrete>()

    /** Whoever asked or heard just now does not need the reminder next. Someone who comes in ten minutes later does. */
    private fun acabouDeOuvir(id: String, agora: LocalDateTime) { lembretes[id] = Lembrete(agora.plusMinutes(10)) }

    /**
     * What to remind someone who just appeared, or nothing. The answer counts as said.
     * What belongs to one person comes out only in front of them, or of a child with the home's adults. What belongs to the home goes to an adult.
     * @param comOi is the first line of the day with this person.
     * @param nomes everyone enrolled: a task for "mom" is none of theirs and counts as the home's.
     */
    fun lembrar(quem: Visto, outros: List<Visto>, comEstranho: Boolean, nomes: Set<String>, comOi: Boolean = true): Resposta? {
        if (comEstranho) return null
        val quando = agora()
        val hoje = quando.toLocalDate()
        val familia = nomes.map { it.simples() }
        val reservado = outros.isEmpty() || (!quem.adulto && outros.all { it.adulto })
        val devidas = lista.abertas.filter { t ->
            val data = t.quando.data
            val para = t.para?.simples()
            val dela = if (para != null && para in familia) para == quem.nome.simples() && reservado else quem.adulto
            t.tipo == Tipo.TAREFA && dela && data != null && data <= hoje && data >= hoje.minusDays(LEMBRA_DIAS) &&
                (data < hoje || t.quando.hora == null || t.quando.hora <= quando.toLocalTime() || Duration.between(quando.toLocalTime(), t.quando.hora) <= ANTES) &&
                lembretes[t.id]?.let { quando < it.depoisDe || (it.dia == hoje && it.vezes >= POR_DIA) } != true
        }.take(2)
        if (devidas.isEmpty()) return null
        for (t in devidas) lembretes.getOrPut(t.id) { Lembrete(quando) }.run {
            vezes = if (dia == hoje) vezes + 1 else 1
            dia = hoje; depoisDe = quando.plus(ENTRE)
        }
        citada = devidas.singleOrNull()?.id
        val passou = devidas.all { it.quando.hora == null || it.atrasada(quando) }
        espera = if (passou) Espera.Fez(devidas.map { it.id }) else null
        fun falar(t: Tarefa) = (t.para?.takeIf { it.simples() != quem.nome.simples() }?.let { "${it.replaceFirstChar(Char::uppercase)}: " }.orEmpty()) + Falas.paraVoce(t.texto) +
            if (t.quando.hora != null && !t.atrasada(quando)) " at ${Falas.hora(t.quando.hora)}" else ""
        return Resposta(
            (if (comOi) "Hi, ${quem.nome}! Don't" else "${quem.nome}, don't") + " forget: ${Falas.lista(devidas.map(::falar))}." + if (!passou) "" else if (devidas.size == 1) " Is it done?" else " Are they done?",
            Tom.FELIZ, continuar = passou, itens = devidas.map { Falas.linha(it, quando) }, atenta = true,
        )
    }

    /** With the model, only a short answer to his question stays here. */
    private fun curta(s: String, palavras: Int = 4) = !temSabio() || Ingles.curta(s, palavras)
    private fun nega(s: String, p: Pedido) = if (temSabio()) Ingles.soNega(s) else p == Pedido.Nao

    private fun continuar(e: Espera, ouvidos: List<String>, dito: String, p: Pedido, agora: LocalDateTime): Resposta? = when (e) {
        is Espera.Dia -> when (p) {
            is Pedido.Data -> {
                lista.remarcar(e.id, p.quando)
                acabouDeOuvir(e.id, agora)
                Resposta("Got it, ${Falas.quando(p.quando, agora.toLocalDate())}.", Tom.FELIZ)
            }
            else -> if (nega(dito, p)) Resposta("Okay, no date. It's on the list.") else null
        }
        is Espera.Fez -> when {
            // "I fed the dog" says which one: follows the usual path.
            p is Pedido.Concluir && p.alvo != null -> null
            p == Pedido.Concluir(null) || curta(dito) && re("^(?:yes|yeah|yep|yup|sure|i did|of course|all done|finished|done)\\b").containsMatchIn(dito.trim()) -> {
                val feitas = lista.abertas.filter { it.id in e.ids }
                if (feitas.size == 1) encerrar(feitas[0], cancelar = false, agora) else {
                    lista.concluir(feitas.map { it.id }, agora)
                    Resposta("Great job! All done.", Tom.FELIZ)
                }.copy(continuar = false)
            }
            nega(dito, p) || curta(dito) && re("^(?:no|nope|not yet|almost|later|in a (?:minute|second)|one (?:minute|second))\\b").containsMatchIn(dito.trim()) -> Resposta("Okay! I'll remind you later.", continuar = false)
            else -> null
        }
        is Espera.Texto -> if (p == Pedido.NaoEntendi || p == Pedido.Pergunta && !temSabio()) criar(e.pedido.copy(texto = dito), agora) else null
        is Espera.Qual -> {
            val opcoes = lista.abertas.filter { it.id in e.ids }
            val porOrdem = when {
                !curta(dito, 6) -> null
                re("\\bfirst\\b|\\bnumber one\\b").containsMatchIn(dito) -> opcoes.firstOrNull()
                re("\\bsecond\\b|\\bnumber two\\b").containsMatchIn(dito) -> opcoes.getOrNull(1)
                re("\\blast\\b").containsMatchIn(dito) -> opcoes.lastOrNull()
                else -> null
            }
            val achadas = porOrdem?.let(::listOf) ?: ouvidos.firstNotNullOfOrNull { o -> procurar(o, opcoes).takeIf { it.size == 1 } }.orEmpty()
            when {
                achadas.size == 1 -> encerrar(achadas[0], e.cancelar, agora)
                re("\\b(?:both|all|all of them|everything)\\b").containsMatchIn(dito) -> {
                    opcoes.forEach { encerrar(it, e.cancelar, agora) }
                    Resposta(if (e.cancelar) "Okay, I took them off the list." else "Great job! All done.", Tom.FELIZ)
                }
                nega(dito, p) -> Resposta("Okay, I left the list as it was.")
                else -> null
            }
        }
    }

    private fun mudaALista(p: Pedido) = when (p) {
        // "Remember that my favorite color is blue" tells something, it does not ask for a reminder.
        // "Remember when we went to the beach" does not either.
        is Pedido.Criar -> p.texto.isNotBlank() && !re("^(?:when|how|what|who|where|if|why|me|us|you)\\b").containsMatchIn(p.texto) && !(p.quando.vazio && CONTOU_ALGO.containsMatchIn(p.texto))
        // "We need a bigger house" looks like shopping. If the model found something else, only talk of buying counts.
        is Pedido.Comprar -> re("\\b(?:list|buy|get|pick up|out of|low on)\\b").containsMatchIn(frase)
        is Pedido.Concluir -> p.alvo != null && lista.abertas.any { Palavras.falaDe(p.alvo, it.texto) }
        is Pedido.Cancelar -> p.alvo != null && lista.abertas.any { Palavras.falaDe(p.alvo, it.texto) }
        else -> false
    }

    /** Almost everything goes to the model. A goodbye does not: ending must be immediate. */
    private fun pesquisar(ouvidos: List<String>, p: Pedido): Resposta? {
        val dito = ouvidos.firstOrNull().orEmpty()
        if (!temSabio() || Ingles.soEncerra(dito) || p == Pedido.Desfazer && Ingles.so(dito, CondutorDeRotinas.DESFAZER)) return null
        reserva = p
        frase = ouvidos.firstOrNull().orEmpty()
        outras = ouvidos.drop(1).take(4)
        feita = null
        mudou = false
        return Resposta(um("Let me think.", "Hmm, let me see."), if (p == Pedido.NaoEntendi) Tom.CONFUSO else Tom.NORMAL, pesquisar = ouvidos.firstOrNull().orEmpty())
    }

    private var emTeste = false
    private var talvezEngano = false
    private var outras = emptyList<String>()

    /** This phone's tools, with its own rules. */
    val mao: Mao = object : Mao {
        override val ferramentas by lazy { Conversa::class.java.getResource("/milo/ferramentas.json")!!.readText() }

        override val comEstranho get() = this@Conversa.comEstranho()
        override val emTeste get() = this@Conversa.emTeste
        override val talvezEngano get() = this@Conversa.talvezEngano
        override val outrasVersoes get() = outras

        /** Only says it did after the list saved. If saving fails, the list goes back to what it was and he tells the truth. */
        override fun usar(nome: String, args: Map<String, Any?>): Feito = try { executar(nome, args) } catch (e: java.io.IOException) {
            Feito("Something went wrong and I couldn't save that. Please ask me again.", pronto = true, sabe = false)
        }

        private fun executar(nome: String, args: Map<String, Any?>): Feito {
            val agora = agora()
            fun texto(n: String) = (args[n] as? String).orEmpty().trim().take(MAIOR_TEXTO)
            if (nome == "phone_status") return sistema()?.let { Feito(FalaDoSistema.tudo(it), pronto = false) } ?: Feito("I can't check that right now.", pronto = true, sabe = false)
            if (nome != "set_timer" && comEstranho()) return Feito(SO_COM_A_FAMILIA, pronto = true, sabe = false)
            val oQue = texto("what")
            val r = when (nome) {
                "get_list" -> { 
                    val l = contarLista(texto("list"), texto("period"), agora)
                    feita = Resposta(l.fala, itens = l.itens)
                    // Whoever asks for the whole list hears the list, said by the phone: retelling it, the model has hidden what was left before.
                    val passos = if (texto("list") in setOf("done", "reminders")) rotinas?.contarPassos(agora) else null
                    val geral = (passos == null || texto("list") != "done") && frase.isNotBlank() && re("[a-z0-9]+").findAll(frase.simples()).all { it.value in GERAL }
                    val calendario = if (texto("list") in setOf("shopping", "timers")) null else dia?.contar(agora, if (texto("period") == "tomorrow") agora.toLocalDate().plusDays(1) else agora.toLocalDate())
                    if (geral) return Feito(listOfNotNull(l.fala.takeUnless { calendario != null && lista.abertas.none { it.tipo == Tipo.TAREFA } }, dia?.faltaHoje(agora)).joinToString(" "), pronto = true)
                    return Feito(listOfNotNull(l.texto, passos, calendario).joinToString(" "), pronto = false)
                }
                // "Can you create a task?" does not say which yet: the model sometimes invents a task called "create a task".
                "add_reminder" -> if (oQue.isEmpty() || SEM_ASSUNTO.matches(oQue)) return Feito("Nothing was saved yet: they did not say what the task is. Ask them what it is and when.", pronto = false, sabe = false) else {
                    // The same rule as always understands dates, not the model: "in 20 minutes", "every Tuesday at 7 pm".
                    // If the person did not say when, he asks: the model sometimes makes up a time.
                    val quando = if ((reserva as? Pedido.Criar)?.run { texto.isNotBlank() && quando.vazio } == true) Quando() else (Ingles.entender("remind me to do it ${texto("when")}", agora) as? Pedido.Criar)?.quando?.takeUnless { it.agora(agora) } ?: Quando()
                    criar(Pedido.Criar(oQue, texto("who").ifEmpty { null }, quando), agora)
                }
                "add_shopping" -> (args["items"] as? List<*>).orEmpty().mapNotNull { (it as? String)?.trim()?.take(MAIOR_TEXTO)?.ifEmpty { null } }.take(20).ifEmpty { null }?.let { comprar(it, agora) }
                "mark_done" -> if (oQue.isEmpty()) null else dia?.takeIf { lista.abertas.none { Palavras.falaDe(oQue, it.texto) } }?.fizeram("$oQue $frase", agora)?.let {
                    feita = it; mudou = true
                    return Feito(it.fala, pronto = true)
                } ?: rotinas?.takeIf { lista.abertas.none { Palavras.falaDe(oQue, it.texto) } }?.fizeram("$oQue $frase", agora)?.let {
                    feita = it.copy(reservada = true); mudou = true
                    return Feito("Great! That morning step is done.", pronto = true)
                } ?: if (procurar(oQue, lista.abertas).isEmpty()) return Feito("They did it, but it was not on any list, so nothing was marked.", pronto = false, sabe = false) else if (ehDasCompras(oQue)) comprou(oQue, agora) else encerrar(oQue, cancelar = false, agora)
                "remove" -> when {
                    oQue.isEmpty() -> null
                    TIMER.containsMatchIn(oQue) || TIMER.containsMatchIn(frase) && procurar(oQue, timersAbertos).isNotEmpty() ->
                        pararTimers(oQue, agora) ?: return Feito("No timer is running.", pronto = true, sabe = false)
                    ehDasCompras(oQue) -> mexerNasCompras(oQue, cancelar = true, agora)
                    else -> encerrar(oQue, cancelar = true, agora)
                }
                "set_timer" -> (numero(args["minutes"])?.times(60))?.toLong()?.takeIf { it in 1..86_400 }?.let {
                    val fim = agora.plusSeconds(it)
                    criar(Pedido.Criar(Ingles.limparNome(texto("name")) ?: Ingles.nomeDoTimer(frase) ?: "timer", null, Quando(fim.toLocalDate(), fim.toLocalTime().withNano(0)), Tipo.TIMER), agora)
                }
                else -> null
            } ?: return Feito(if (nome == "set_timer") "No timer was started: they did not say for how long. Ask them how many minutes." else "Nothing was changed: they did not say what. Ask them.", pronto = false, sabe = false)
            mudou = true
            // Two tools in the same sentence: the screen shows the items of both.
            feita = feita?.let { f -> r.copy(fala = "${f.fala} ${r.fala}", itens = f.itens + r.itens, continuar = f.continuar || r.continuar) } ?: r
            // "I couldn't find it" is not having done it: the computer's memory keeps the difference.
            return Feito(r.fala, pronto = true, sabe = r.tom != Tom.PREOCUPADO)
        }
    }

    private val timersAbertos get() = lista.abertas.filter { it.tipo == Tipo.TIMER }.sortedBy { it.criadaEm }

    /** With several timers, the name or duration the person said counts. With nothing to tell which, he asks: stopping the wrong one burns dinner. */
    private fun pararTimers(oQue: String, agora: LocalDateTime): Resposta? {
        val t = timersAbertos.ifEmpty { return null }
        val dito = Ingles.comAlgarismos("$oQue $frase")
        if (re("\\b(?:timers|all|both)\\b").containsMatchIn(dito)) {
            t.forEach { lista.cancelar(it.id, agora) }
            return Resposta(if (t.size == 1) "Okay, I stopped the ${t[0].texto}." else "Okay, I stopped all ${t.size} timers.", continuar = false)
        }
        // What was said besides "timer": a name, or a duration. A name the model invented is not in the sentence and does not count.
        fun sem(s: String) = Ingles.comAlgarismos(s).replace(TIMER, " ")
        fun achar(s: String) = t.filter { Palavras.emComum(sem(s), sem(it.texto)) > 0 }.let { l -> l.maxOfOrNull { Palavras.emComum(sem(s), sem(it.texto)) }?.let { m -> l.filter { Palavras.emComum(sem(s), sem(it.texto)) == m } }.orEmpty() }
        val nome = Ingles.limparNome(oQue) ?: Ingles.nomeDoTimer(frase)
        val achados = achar(oQue).ifEmpty { achar(frase) }
        if (achados.isEmpty() && nome != null && Palavras.emComum(frase, nome.replace(TIMER, " ")) > 0)
            return Resposta("I don't have a $nome. Running now: ${Falas.lista(t.map { "the ${it.texto}" })}.", Tom.PREOCUPADO)
        val quais = achados.ifEmpty { if (re("\\b(?:last|latest|newest)\\b").containsMatchIn(dito)) t.takeLast(1) else t }
        if (quais.map { it.texto }.distinct().size > 1) {
            espera = Espera.Qual(quais.map { it.id }, cancelar = true)
            return Resposta("Which one: ${quais.map { "the ${it.texto}" }.let { it.dropLast(1).joinToString(", ") + ", or " + it.last() }}?")
        }
        return encerrar(quais.last(), cancelar = true, agora)
    }

    /** The model made up "now" for someone who did not say when: a reminder for this minute reminds of nothing. */
    private fun Quando.agora(agora: LocalDateTime) = repeticao == null && data == agora.toLocalDate() && hora != null && Duration.between(data.atTime(hora), agora).abs() < Duration.ofMinutes(1)

    /** The model sometimes sends "5" or "5 minutes" instead of 5. */
    private fun numero(v: Any?): Double? = (v as? Number)?.toDouble() ?: re("\\d+(?:\\.\\d+)?").find(v?.toString().orEmpty())?.value?.toDoubleOrNull()

    /** When each timer rings, for the on-screen countdown. */
    fun timers(): List<LocalDateTime> = lista.abertas.filter { it.tipo == Tipo.TIMER }.mapNotNull { t -> t.quando.data?.atTime(t.quando.hora ?: return@mapNotNull null) }

    /** Saves a written reminder, such as "take out the trash tomorrow at 7 am", without speaking or touching the conversation. Null: the what or the when is missing. */
    fun anotarCalado(texto: String): String? {
        val agora = agora()
        val p = (Ingles.entender("remind me to ${texto.trim().replace(re("^(?:remind me )?(?:to )?"), "")}", agora) as? Pedido.Criar)?.takeIf { it.tipo == Tipo.TAREFA && it.texto.isNotBlank() && !it.quando.vazio } ?: return null
        val t = lista.criar(p.texto, p.para, p.quando, p.tipo, agora)
        return "${t.texto}, ${Falas.quando(t.quando, agora.toLocalDate())}"
    }

    /** The list as stored, to check over the cable whether a request became something. */
    fun resumo(): String {
        val agora = agora()
        val feitas = lista.concluidasDesde(agora.toLocalDate().atStartOfDay())
        return (lista.abertas.map { t -> "${t.tipo}: ${t.texto}${t.para?.let { " ($it)" }.orEmpty()}, ${listOfNotNull(t.quando.data, t.quando.hora).joinToString(" ").ifEmpty { "sem data" }}" } + feitas.map { "FEITA HOJE: ${it.texto}" })
            .joinToString(" | ").ifEmpty { "lista vazia" }
    }

    private fun semLista(s: String) = s.replace(re("\\b(?:(?:from|on|off|in|to) )?(?:(?:the|my|our|your) )?(?:shopping|grocery|groceries) list\\b"), " ").trim()

    /** It is about shopping if someone says "shopping list", or names an item better than any task. */
    private fun ehDasCompras(s: String): Boolean {
        if (LISTA_DE_COMPRAS.containsMatchIn("$s $frase")) return true
        // The full name is worth more than loose words: "milk" is the milk, not "milk the cow".
        fun nota(l: List<Tarefa>) = l.maxOfOrNull { t -> t.escrito.let { e -> Palavras.emComum(s, e).let { n -> if (n == 0) 0 else 2 * n + if (Palavras.faltam(s, e) == 0) 1 else 0 } } } ?: 0
        val feitas = lista.concluidasDesde(agora().toLocalDate().minusDays(6).atStartOfDay())
        return nota(compras) > nota(lista.abertas.filter { it.tipo != Tipo.COMPRA } + feitas)
    }

    /** The shopping items that were said, perhaps several, and the ones in doubt: two items found by the same words. */
    private fun escolherCompras(s: String): Pair<List<Tarefa>, List<Tarefa>> {
        val dito = semLista(s)
        val inteiros = compras.filter { Palavras.emComum(dito, it.texto) > 0 && Palavras.faltam(dito, it.texto) == 0 }
            // "Oat milk" also contains "milk".
            .let { l -> l.filter { x -> l.none { y -> Palavras.faltam(y.texto, x.texto) == 0 && Palavras.faltam(x.texto, y.texto) > 0 } } }
        val resto = Palavras.resto(dito, inteiros.map { it.texto })
        val porPalavras = (compras - inteiros.toSet()).map { it to Palavras.ditas(resto, it.texto) }.filter { it.second.isNotEmpty() }
        // "Test sponges" does not take "test soap" along: the one matching more words counts.
        val grupos = porPalavras.filter { (_, p) -> porPalavras.none { (_, q) -> q.size > p.size && q.containsAll(p) } }.groupBy({ it.second }, { it.first }).values
            .map { g -> if (g.distinctBy { it.texto.simples() }.size > 1) procurar(semLista(frase), g).let { if (it.size == 1) it else g } else g }
        val (certos, duvida) = grupos.partition { g -> g.distinctBy { it.texto.simples() }.size == 1 }
        return (inteiros + certos.flatten()) to duvida.firstOrNull().orEmpty()
    }

    private fun mexerNasCompras(s: String, cancelar: Boolean, agora: LocalDateTime): Resposta {
        val (certos, duvida) = escolherCompras(s)
        if (cancelar) certos.forEach { lista.cancelar(it.id, agora) } else if (certos.isNotEmpty()) lista.concluir(certos.map { it.id }, agora)
        val nomes = certos.map { it.texto }.distinct()
        val feito = if (nomes.isEmpty()) null else if (cancelar) "Okay, I took ${Falas.lista(nomes)} off the shopping list." else "Got it, ${Falas.lista(nomes)} ${if (nomes.size == 1) "is" else "are"} off the shopping list."
        if (duvida.isEmpty()) return feito?.let { Resposta(it, if (cancelar) Tom.NORMAL else Tom.FELIZ) } ?: Resposta("I couldn't find ${Falas.paraVoce(semLista(s))} on the shopping list.", Tom.PREOCUPADO)
        espera = Espera.Qual(duvida.map { it.id }, cancelar)
        return Resposta(listOfNotNull(feito, "Which one: ${duvida.take(4).map(Falas::nome).let { it.dropLast(1).joinToString(", ") + ", or " + it.last() }}?").joinToString(" "))
    }

    /** [texto] is for the model to read; [fala], for the phone to say; [itens], for the screen. */
    private class Contada(val texto: String, val fala: String, val itens: List<String>)

    /** The list in full, for the model to answer what was asked, and the lines for the screen. */
    private fun contarLista(qual: String, periodo: String, agora: LocalDateTime): Contada {
        val hoje = agora.toLocalDate()
        fun juntar(nome: String, l: List<String>) = if (l.isEmpty()) null else "$nome: ${l.take(MAIOR_LISTA).joinToString("; ")}${if (l.size > MAIOR_LISTA) "; and ${l.size - MAIOR_LISTA} more" else ""}."
        return when (qual) {
            "timers" -> timersAbertos.mapNotNull { t -> t.quando.data?.atTime(t.quando.hora ?: return@mapNotNull null)?.let { "the ${t.texto} rings in ${Falas.tempo(Duration.between(agora.withNano(0), it).seconds.coerceAtLeast(1))}" } }.let { l -> Contada(juntar("Timers running", l) ?: "No timer is running.", l.joinToString(" ") { "${it.replaceFirstChar(Char::uppercase)}." }.ifEmpty { "No timer is running." }, emptyList()) }
            "shopping" -> lerCompras().let { Contada(juntar("Shopping list", compras.map { i -> i.texto }) ?: it.fala, it.fala, it.itens) }
            "done" -> lista.concluidasDesde(hoje.minusDays(if (periodo == "week" || periodo == "all") 6 else 0).atStartOfDay()).map(Falas::nome).let {
                (juntar(if (periodo == "week" || periodo == "all") "Done this week" else "Done today", it) ?: "Nothing is marked as done yet.").let { t -> Contada(t, t, it.takeLast(8).map { i -> "✓ " + i.replaceFirstChar(Char::uppercase) }) }
            }
            else -> {
                val abertas = lista.abertas.filter { it.tipo == Tipo.TAREFA }
                val (atrasadas, outras) = abertas.partition { it.atrasada(agora) }
                // "What is still left to do?" mentions no day: the model sometimes picks today, and the rest vanished.
                val p = if (frase.isBlank() || DIA.containsMatchIn(frase)) periodo else "all"
                val doPeriodo = when (p) {
                    "overdue" -> emptyList()
                    "today" -> outras.filter { it.quando.data == hoje }
                    "tomorrow" -> outras.filter { it.quando.data == hoje.plusDays(1) }
                    "week" -> outras.filter { it.quando.data?.let { d -> d < hoje.plusDays(7) } ?: false }
                    else -> outras
                }
                val antes = if (p == "tomorrow") emptyList() else atrasadas
                fun linha(t: Tarefa) = Falas.nome(t) + if (t.quando.vazio) ", no date" else ", ${Falas.quando(t.quando, hoje)}"
                citada = (antes + doPeriodo).singleOrNull()?.id
                val resto = outras - doPeriodo.toSet()
                val nome = mapOf("today" to "for today", "tomorrow" to "for tomorrow", "week" to "for this week")[p]
                fun dizer(l: List<Tarefa>) = l.take(MAIOR_LISTA).map(::linha).let { if (it.size == 1) it[0] else it.dropLast(1).joinToString("; ") + "; and " + it.last() } + if (l.size > MAIOR_LISTA) ". And ${l.size - MAIOR_LISTA} more" else ""
                val fala = listOfNotNull(
                    antes.takeIf { it.isNotEmpty() }?.let { "Overdue: ${dizer(it)}." },
                    doPeriodo.takeIf { it.isNotEmpty() }?.let { "You have ${if (it.size == 1) "one thing" else "${it.size} things"} to do${nome?.let { n -> " $n" }.orEmpty()}: ${dizer(it)}." },
                    if (doPeriodo.isEmpty() && nome != null) "There's nothing else $nome.".let { if (antes.isEmpty()) it.replace(" else", "") else it } else null,
                    resto.takeIf { it.isNotEmpty() && doPeriodo.isEmpty() && p != "overdue" }?.let { "Still on the list: ${dizer(it)}." },
                    if (p == "overdue" && antes.isEmpty()) "Nothing is overdue." else null,
                ).joinToString(" ").ifEmpty { "Your list is empty. There's nothing left to do." }
                Contada(listOfNotNull(juntar("Overdue", antes.map(::linha)), juntar(if (periodo == "all" || frase.isBlank() || DIA.containsMatchIn(frase)) "To do" else "To do, on any day", doPeriodo.map(::linha)), juntar("Not for that time, but also on the list", resto.map(::linha))).joinToString(" ").ifEmpty { "Nothing on the list for that time." }, fala,
                    (antes + doPeriodo.ifEmpty { resto }).take(8).map { Falas.linha(it, agora) })
            }
        }
    }

    private fun atender(p: Pedido, agora: LocalDateTime): Resposta = try { decidir(p, agora) } catch (e: java.io.IOException) {
        Resposta("Something went wrong and I couldn't save that. Please ask me again.", Tom.PREOCUPADO, soube = false)
    }

    private fun decidir(p: Pedido, agora: LocalDateTime): Resposta = when (p) {
        is Pedido.Criar, is Pedido.Listar, is Pedido.Feitas, is Pedido.Concluir, is Pedido.Cancelar, is Pedido.Comprar, Pedido.ListaDeCompras, is Pedido.Comprou, Pedido.Desfazer ->
            // A timer neither shows nor changes anything of the family's.
            if (comEstranho() && (p as? Pedido.Criar)?.tipo != Tipo.TIMER) Resposta(SO_COM_A_FAMILIA, soube = false) else atenderLista(p, agora)
        else -> atenderResto(p, agora)
    }

    private fun atenderLista(p: Pedido, agora: LocalDateTime): Resposta = when (p) {
        is Pedido.Criar -> criar(p, agora)
        is Pedido.Listar -> listar(p.periodo, agora)
        is Pedido.Feitas -> feitas(p.periodo, agora)
        is Pedido.Concluir -> encerrar(p.alvo, cancelar = false, agora)
        is Pedido.Cancelar -> encerrar(p.alvo, cancelar = true, agora)
        is Pedido.Comprar -> comprar(p.itens, agora)
        Pedido.ListaDeCompras -> lerCompras()
        is Pedido.Comprou -> comprou(p.itens, agora)
        Pedido.Desfazer -> if (lista.desfazer()) Resposta("Okay, I put it back the way it was.") else Resposta("There's nothing to undo.")
        else -> naoEntendi()
    }

    private fun atenderResto(p: Pedido, agora: LocalDateTime): Resposta = when (p) {
        Pedido.QueHoras -> Resposta("It's ${Falas.hora(agora.toLocalTime())}.")
        Pedido.QueDia -> Resposta("It's ${Falas.semana(agora.toLocalDate())}, ${Falas.mes(agora.toLocalDate())} ${agora.dayOfMonth}.")
        Pedido.Ola -> Resposta(saudar(agora), Tom.FELIZ)
        Pedido.TudoBem -> Resposta(um("I'm great! My batteries are full.", "I'm feeling good! Thanks for asking.", "Super! I like it when you talk to me."), Tom.FELIZ)
        Pedido.QuemE -> Resposta("I'm Milo, your home robot. Nice to meet you!", Tom.FELIZ)
        Pedido.Ajuda -> Resposta(
            "I can remember things, keep the shopping list, set timers, tell the weather, answer questions and tell stories. Try: we need milk.",
            itens = listOf("“Remind me to feed the dog at 6”", "“We need milk and eggs”", "“What's on the shopping list?”", "“Set a timer for 10 minutes”", "“What do I have to do today?”", "“I fed the dog”", "“How is your battery?”", "“Tell me a joke”"),
        )
        is Pedido.SobreSi -> sistema()?.let { FalaDoSistema.responder(p.assunto, it, temSabio()) } ?: Resposta("I can't check that right now.", Tom.PREOCUPADO, soube = false)
        Pedido.Piada -> { piada = (piada + 1) % Falas.piadas.size; Resposta(Falas.piadas[piada], Tom.FELIZ) }
        Pedido.Carinho -> Resposta(um("Aww, thank you! You're awesome too.", "That makes my lights glow!", "You just made my day!"), Tom.FELIZ)
        Pedido.Obrigado -> Resposta(um("You're welcome!", "Anytime!", "Happy to help!"), Tom.FELIZ, continuar = false)
        Pedido.Tchau -> Resposta(um("Bye! See you soon.", "Okay, talk to you later!"), Tom.FELIZ, continuar = false)
        Pedido.OutroIdioma -> Resposta("I only speak English. Will you practice with me?", Tom.FELIZ)
        Pedido.Nao -> Resposta("Okay!", continuar = false)
        Pedido.Pergunta -> Resposta("I need the home computer to answer that, and I'm not connected to it yet. You can connect me in Settings, under Home computer.", Tom.PREOCUPADO, soube = false)
        // A loose day or time, without an open question.
        else -> naoEntendi()
    }

    private fun naoEntendi() = when (seguidasSemEntender) {
        0 -> Resposta(um("Sorry, I didn't understand that.", "Hmm? I didn't understand."), Tom.CONFUSO)
        // The second time he stops: it may be the TV or a conversation that is not with him.
        else -> if (!temSabio()) Resposta("I still didn't understand. I understand much more when I'm connected to the home computer. You can do that in Settings.", Tom.CONFUSO, continuar = false)
        else Resposta("I still didn't understand. I only speak English. Tap me to try again, and ask: what can you do?", Tom.CONFUSO, continuar = false)
    }

    private fun saudar(agora: LocalDateTime): String {
        val atrasadas = lista.abertas.count { it.atrasada(agora) }
        val oi = when (agora.hour) { in 5..11 -> "Good morning!"; in 12..17 -> "Hello!"; else -> "Good evening!" }
        return oi + when (atrasadas) { 0 -> " What can I do for you?"; 1 -> " One thing is overdue. Want to hear your list?"; else -> " $atrasadas things are overdue. Want to hear your list?" }
    }

    private fun criar(p: Pedido.Criar, agora: LocalDateTime): Resposta {
        if (p.texto.isBlank()) {
            espera = Espera.Texto(p)
            return Resposta("Sure! What should I remember?")
        }
        val segundos = if (p.tipo == Tipo.TIMER) Duration.between(agora.withNano(0), p.quando.data!!.atTime(p.quando.hora)).seconds else 0
        // Without a name, it is called by its duration: that way one of several can be mentioned, and the question "which one" makes sense.
        val texto = if (p.tipo == Tipo.TIMER && p.texto == "timer") Falas.tempo(segundos).replace(" and ", " ").replace(re("s\\b"), "") + " timer" else p.texto
        val t = lista.criar(texto, p.para, p.quando, p.tipo, agora)
        citada = t.id
        acabouDeOuvir(t.id, agora)
        val hoje = agora.toLocalDate()
        val q = Falas.quando(p.quando, hoje)
        return when {
            p.tipo == Tipo.TIMER -> Resposta("Okay, ${if (p.texto == "timer") "" else "${p.texto}, "}${Falas.tempo(segundos)}, starting now!", Tom.FELIZ, continuar = false)
            p.tipo == Tipo.DESPERTADOR -> Resposta("Okay, I'll wake you up $q.", Tom.FELIZ, continuar = false)
            p.quando.vazio -> {
                espera = Espera.Dia(t.id)
                Resposta("Got it: ${Falas.nome(t)}. When?", itens = listOf(Falas.linha(t, agora)))
            }
            else -> Resposta("Got it: ${Falas.nome(t)}, $q.", Tom.FELIZ, itens = listOf(Falas.linha(t, agora)))
        }
    }

    private val compras get() = lista.abertas.filter { it.tipo == Tipo.COMPRA }

    private fun comprar(itens: List<String>, agora: LocalDateTime): Resposta {
        val ja = compras.map { it.texto.simples() }
        val (repetidos, novos) = itens.distinctBy { it.simples() }.partition { it.simples() in ja }
        if (novos.isNotEmpty()) lista.comprar(novos, agora)
        val fala = when {
            novos.isEmpty() -> "${Falas.lista(repetidos)}: already on the shopping list.".replaceFirstChar(Char::uppercase)
            else -> "I added ${Falas.lista(novos)} to the shopping list."
        }
        return Resposta(fala, Tom.FELIZ, itens = compras.takeLast(8).map { "• " + it.texto })
    }

    private fun lerCompras(): Resposta {
        val c = compras
        if (c.isEmpty()) return Resposta("The shopping list is empty.")
        // A shopping list is heard whole up to a reasonable size; the rest stays on screen.
        val fala = "You need ${Falas.lista(c.take(8).map { it.texto })}." + if (c.size > 8) " And ${c.size - 8} more." else ""
        return Resposta(fala, itens = c.take(12).map { "• " + it.texto })
    }

    private fun comprou(itens: String, agora: LocalDateTime): Resposta {
        val c = compras
        if (c.isEmpty()) return Resposta("The shopping list is already empty.")
        if (itens.isNotEmpty()) return mexerNasCompras(itens, cancelar = false, agora)
        lista.concluir(c.map { it.id }, agora)
        return Resposta("Great! The shopping list is empty now.", Tom.FELIZ)
    }

    private fun listar(periodo: Periodo, agora: LocalDateTime): Resposta {
        val hoje = agora.toLocalDate()
        val abertas = lista.abertas.filter { it.tipo == Tipo.TAREFA }
        val atrasadas = abertas.filter { it.atrasada(agora) }
        val outras = abertas - atrasadas.toSet()
        val doPeriodo = when (periodo) {
            Periodo.ATRASADAS -> emptyList()
            Periodo.HOJE -> outras.filter { it.quando.data == hoje }
            Periodo.AMANHA -> outras.filter { it.quando.data == hoje.plusDays(1) }
            Periodo.SEMANA -> outras.filter { it.quando.data?.let { d -> d < hoje.plusDays(7) } ?: false }
            Periodo.TUDO -> outras
        }
        // Overdue comes along with today, but not when they ask only about tomorrow.
        val antes = if (periodo == Periodo.AMANHA) emptyList() else atrasadas
        val todas = antes + doPeriodo
        val nome = when (periodo) { Periodo.ATRASADAS -> "overdue"; Periodo.HOJE -> "for today"; Periodo.AMANHA -> "for tomorrow"; Periodo.SEMANA -> "for this week"; Periodo.TUDO -> "on the list" }
        if (todas.isEmpty()) {
            val resto = if (periodo != Periodo.TUDO && abertas.isNotEmpty() && periodo != Periodo.AMANHA) " There's more on the list for later." else ""
            return Resposta("Nothing $nome.$resto", Tom.FELIZ)
        }
        citada = todas.singleOrNull()?.id
        fun falar(t: Tarefa) = Falas.nome(t) + when {
            t.atrasada(agora) || t.quando.data == null -> ""
            periodo == Periodo.HOJE || periodo == Periodo.AMANHA -> t.quando.hora?.let { " at ${Falas.hora(it)}" }.orEmpty()
            else -> " ${Falas.dia(t.quando.data, hoje)}" + t.quando.hora?.let { " at ${Falas.hora(it)}" }.orEmpty()
        }
        // Saying more than three is tiring; the rest stays on screen.
        val faladas = todas.take(3)
        val a = faladas.filter { it in antes }; val b = faladas.filter { it !in antes }
        val fala = buildString {
            if (a.isNotEmpty()) append("Overdue: ${Falas.lista(a.map(::falar))}. ")
            if (b.isNotEmpty()) append("${nome.replaceFirstChar(Char::uppercase)}: ${Falas.lista(b.map(::falar))}.")
            if (todas.size > 3) append(" And ${todas.size - 3} more.")
        }.trim()
        return Resposta(fala, if (a.isEmpty()) Tom.NORMAL else Tom.PREOCUPADO, itens = todas.take(8).map { Falas.linha(it, agora) })
    }

    private fun feitas(periodo: Periodo, agora: LocalDateTime): Resposta {
        val semana = periodo == Periodo.SEMANA || periodo == Periodo.TUDO
        val inicio = agora.toLocalDate().minusDays(if (semana) 6 else 0).atStartOfDay()
        val f = lista.concluidasDesde(inicio)
        val nome = if (semana) "this week" else "today"
        if (f.isEmpty()) return Resposta("Nothing is marked as done $nome yet.")
        val nomes = f.map(Falas::nome)
        return Resposta(
            "Done $nome: ${Falas.lista(nomes.takeLast(3))}." + (if (f.size > 3) " And ${f.size - 3} more." else "") + " Great job!", Tom.FELIZ,
            itens = nomes.takeLast(8).map { "✓ " + it.replaceFirstChar(Char::uppercase) },
        )
    }

    private fun encerrar(alvo: String?, cancelar: Boolean, agora: LocalDateTime): Resposta {
        // "I bought milk" applies to the shopping list before the tasks.
        if (!cancelar && alvo != null && compras.any { Palavras.emComum(alvo, it.texto) > 0 } && re("\\b(?:bought|got|buy)\\b").containsMatchIn(alvo)) return comprou(alvo, agora)
        // Without the home computer, the request arrives here directly.
        if (cancelar && alvo != null && !TIMER.containsMatchIn(alvo) && ehDasCompras(alvo)) return mexerNasCompras(alvo, cancelar = true, agora)
        val abertas = lista.abertas.filter { it.tipo != Tipo.COMPRA && (cancelar || it.tipo == Tipo.TAREFA) }
        val achadas = if (alvo != null) procurar(alvo, abertas)
        else abertas.filter { it.id == citada }.ifEmpty { abertas.filter { it.quando.data != null && it.quando.data <= agora.toLocalDate() } }.ifEmpty { abertas }
        // "Remove" also applies to what is already done, if that is what the person means: a mistake does not stay in "done".
        if (cancelar && alvo != null) {
            val feitas = lista.concluidasDesde(agora.toLocalDate().minusDays(6).atStartOfDay())
            fun nota(l: List<Tarefa>) = l.maxOfOrNull { Palavras.emComum(alvo, "${it.texto} ${it.para.orEmpty()}") } ?: 0
            if (nota(feitas) > nota(abertas)) procurar(alvo, feitas).last().let {
                lista.cancelar(it.id, agora)
                return Resposta("Okay, I took ${Falas.nome(it)} off the done list.")
            }
        }
        return when {
            abertas.isEmpty() -> Resposta("There's nothing on the list.", Tom.PREOCUPADO)
            achadas.isEmpty() -> Resposta("I couldn't find ${Falas.paraVoce(alvo.orEmpty())} on the list.", Tom.PREOCUPADO)
            achadas.size == 1 -> encerrar(achadas[0], cancelar, agora)
            else -> {
                espera = Espera.Qual(achadas.map { it.id }, cancelar)
                Resposta("Which one: ${achadas.take(3).map(Falas::nome).let { it.dropLast(1).joinToString(", ") + ", or " + it.last() }}?", itens = achadas.take(8).map { Falas.linha(it, agora) })
            }
        }
    }

    private fun encerrar(t: Tarefa, cancelar: Boolean, agora: LocalDateTime): Resposta {
        citada = null
        if (cancelar) lista.cancelar(t.id, agora) else lista.concluir(t.id, agora)
        val nome = Falas.nome(t)
        return if (cancelar && t.tipo == Tipo.TIMER) Resposta("Okay, I stopped the ${t.texto}." + timersAbertos.size.let { if (it > 0) " $it still running." else "" }, continuar = false)
        else if (cancelar) Resposta("Okay, I took $nome off the list.")
        else Resposta(um("Great job! $nome is done.", "Nice! I marked $nome as done.", "Awesome! $nome is off the list."), Tom.FELIZ, itens = listOf("✓ " + nome.replaceFirstChar(Char::uppercase)))
    }

    /** The tasks with the most words in common with what was said. */
    private fun procurar(dito: String, em: List<Tarefa>): List<Tarefa> {
        val notas = em.map { t -> t to Palavras.emComum(dito, "${t.texto} ${t.para.orEmpty()}") }
        val maior = notas.maxOfOrNull { it.second } ?: 0
        if (maior == 0) return emptyList()
        val melhores = notas.filter { it.second == maior }.map { it.first }
        // "Test box" is "test box", not "check the test box": the name said in full wins.
        return melhores.filter { Palavras.faltam(dito, it.texto) == 0 }.ifEmpty { melhores }
    }

    private fun um(vararg s: String) = s[sorte.nextInt(s.size)]

    private companion object {
        const val SO_COM_A_FAMILIA = "I only share the family's lists with the family."
        val LISTA_DE_COMPRAS = re("\\b(?:shopping|grocery|groceries) list\\b")
        /** Only words that ask for the whole list. An outside word, such as "pasta", wants an answer about it, and that is for the model. */
        val GERAL = ("a about all already also am an and any anything are at be buy by can check chore chores come coming could day do did does done due else every everything finish finished for from get going got groceries " +
            "grocery had has have hello help hey hi how i in is it item items know late later left like list lists ll long look many may me milo missed missing more much my need needs next now of off ok okay on one ones open our out " +
            "overdue pending plan plans please read remain remaining remains remind reminder reminders right running s say schedule set should show so some still store tell that the their them there these they thing things this " +
            "time timer timers to do today todo tonight tomorrow up us was we week weekend were what when which will with would yet you your task tasks shopping shop re ve").split(" ").toSet()
        val TIMER = re("\\b(?:timers?|countdowns?)\\b")
        val DIA = re("\\b(?:today|tonight|tomorrow|week|weekend|day|morning|afternoon|evening|now|overdue|late|missed|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b")
        val SEM_ASSUNTO = re("^(?:to )?(?:(?:create|add|make|set|save|do|new) )*(?:up )?(?:(?:a|an|the|new|another|this|some) )*(?:tasks?|reminders?|chores?|things?|something|to-?do)(?: for (?:me|us|them|him|her))?[.!?]?$")
        val CONTOU_ALGO = re("^(?:that )?(?:my|his|her|our|their|i|we|he|she|they|the|this|it)\\b.*\\b(?:is|are|am|was|likes?|loves?|hates?|has|have)\\b")
        const val MAIOR_TEXTO = 120
        const val MAIOR_LISTA = 10
        val ANTES: Duration = Duration.ofHours(1)
        val ENTRE: Duration = Duration.ofHours(3)
        const val POR_DIA = 3
        /** Older than this, the task stays on the list, but he stops insisting. */
        const val LEMBRA_DIAS = 3L
    }
}

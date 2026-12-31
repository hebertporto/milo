package br.casa.robo.conversa

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/** Understands spoken English, as the speech recognizer writes it: without reliable punctuation and with numbers in digits or words. */
internal object Ingles {
    private const val NUM = "\\d+|an?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty(?:[- ]five)?|sixty|ninety"
    private const val DIAS = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
    private const val MESES = "january|february|march|april|may|june|july|august|september|october|november|december"
    private const val HORA = "\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve"
    private const val AMPM = "([ap])\\.?\\s?m\\b\\.?"
    private const val UNIDADE = "(second|minute|min|hour|day|week)s?"
    /** Words that can open any request. */
    private const val ABERTURA = "^(?:(?:hey|hi|hello|ok|okay|yo|so|um|uh|and|please|milo|can you|could you|will you|would you|i want you to|i need you to)\\b[ ,]*)*"

    private val numeros = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
        "ten" to 10, "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty-five" to 45, "forty five" to 45,
        "sixty" to 60, "ninety" to 90,
    )
    private fun numero(s: String) = s.toIntOrNull() ?: numeros.getValue(s.lowercase())
    /** "five minutes" becomes "5 minutes": the recognizer writes both ways. */
    fun comAlgarismos(s: String) = s.replace(re("\\b(?:$NUM)(?=[ -](?:second|minute|min|hour)s?\\b)")) { numero(it.value).toString() }

    private val DURACAO = re("\\b(?:for |in )?(?:half an hour|an hour and a half|(?:$NUM)(?:\\.\\d+)?[ -](?:second|minute|min|hour)s?(?:(?: and)? (?:$NUM)[ -](?:second|minute|min)s?| and a half)?)\\b")

    /** "the pasta" becomes "pasta timer". Null if no name is left: "timer", "5 minutes". */
    fun limparNome(s: String): String? = s.replace(re("[?!.,;]"), " ").replace(DURACAO, " ").replace(re("\\b(?:timers?|countdowns?|the|my|our|a|an|for|of|please|now|new|called|named|last|latest|newest|other|that|this|it|one|current|running|kitchen|all|both|\\d+)\\b"), " ")
        .replace(re("\\s+"), " ").trim().take(30).trim().lowercase().ifEmpty { null }?.let { "$it timer" }

    /** The name the person gave the timer: "set a timer for 10 minutes for the pasta", "cancel the pasta timer". With two requests together, takes no risk. */
    fun nomeDoTimer(frase: String): String? {
        if (DURACAO.findAll(frase).count() > 1) return null
        val t = frase.replace(re("[?!.,;]"), " ").replace(DURACAO, " ").replace(re("\\s+"), " ").trim()
        val m = re("\\b(?:timer|countdown)\\b.*?\\b(?:for|called|named) ((?:(?:the|my|our|some) )?[a-z']+(?: [a-z']+)?)(?: please| now)?$").find(t)
            ?: re("\\b(?:a|an|the|my|our) ((?!(?:timer|countdown)\\b)[a-z']+(?: (?!(?:timer|countdown)\\b)[a-z']+)?) (?:timer|countdown)\\b").find(t)
        return m?.let { limparNome(it.groupValues[1]) }
    }

    private val PERGUNTA = re("^(?:what|what's|whats|why|how|who|who's|whose|where|where's|when|which|is|are|do|does|did|can|could|will|would|was|were|has|have|should|tell|explain)\\b|\\?\\s*$")

    private fun semAbertura2(dito: String) = dito.replace('’', '\'').replace(re("[?!.,;]"), " ").replace(re("\\s+"), " ").trim().replace(re("^(?:(?:hey|hi|ok|okay|alright|all right|oh|so|um|uh|well|milo)\\b ?)+"), "").replace(re("(?: (?:milo|please|thanks|thank you|okay|ok|buddy|for now))+$"), "").trim()

    /**
     * A short answer to the question he just asked: "yes", "not yet", "the second one". A longer sentence, or another question,
     * may start the same and want something else: "no, I said milk", "yes but what about tomorrow".
     */
    fun curta(dito: String, palavras: Int = 4): Boolean = dito.trim().split(re("\\s+")).size <= palavras && !PERGUNTA.containsMatchIn(dito.trim())

    /** The whole sentence is just this. */
    fun so(dito: String, padrao: String): Boolean = re("^(?:$padrao)(?: (?:now|then))?$").matches(semAbertura2(dito))

    private const val ENCERRAR = "bye(?: bye)?|good ?bye|good ?night|see you(?: (?:later|soon|tomorrow))?|see ya|talk to you later|stop(?: (?:it|talking|listening))?|cancel|quiet|be quiet|shut up|go to sleep|that's (?:all|it)|that is (?:all|it)|nothing(?: else)?|never ?mind"
    private const val AGRADECER = "(?:(?:no|yes) )?(?:thanks?|thank you)(?: (?:so much|very much|a lot|again|you|bye|that's (?:all|it|great|perfect)))?"
    private const val NEGAR = "no|nope|nah|no no|no date|any ?time|whenever|it doesn't matter|doesn't matter|not now|not today|no thanks?|no thank you|no (?:it's|that's) (?:okay|ok|fine|all|it)"

    /** Only a goodbye, a thank-you or a no. "Thanks, what's the weather" is not. */
    fun soEncerra(dito: String) = so(dito, "$ENCERRAR|$AGRADECER|$NEGAR")
    fun soNega(dito: String) = so(dito, "$NEGAR|never ?mind|nothing|neither|none(?: of them)?")

    private fun dia(s: String) = DayOfWeek.valueOf(s.uppercase())

    fun entender(dito: String, agora: LocalDateTime): Pedido {
        val limpo = dito.replace('’', '\'').replace(Regex("[?!,;]"), " ").replace(Regex("\\.(?=\\s|$)(?<![ap]\\.?m\\.)"), " ").replace(Regex("\\s+"), " ").trim()
        val t = limpo.replace(re(ABERTURA), "").replace(re("[ ,]+(?:please|milo|thanks|thank you)$"), "").trim()
        // "Hi Milo" ends up empty after removing the opening.
        if (t.isEmpty()) return if (limpo.contains(re("\\b(hey|hi|hello|yo|milo)\\b"))) Pedido.Ola else Pedido.NaoEntendi
        fun tem(p: String) = re(p).containsMatchIn(t)

        compras(t, dito)?.let { return it }
        criar(t, agora)?.let { return it }
        return when {
            tem("^(?:undo|go back|that's (?:wrong|not right|not what i said)|that is wrong|put it back|no undo)\\b") -> Pedido.Desfazer
            tem("\\bwhat (?:did|have|has) .*\\b(?:do|done|did|finish|finished|complete|completed)\\b|\\bwhat(?:'s| is| was| has been| got) (?:already )?(?:done|finished|completed)\\b") -> Pedido.Feitas(periodo(t, Periodo.HOJE))
            tem("\\bwhat\\b.*\\b(?:have to|need to|got to|gotta|supposed to|should) (?:i |we )?do\\b|\\bwhat (?:should|must) (?:i|we) do\\b") -> Pedido.Listar(periodo(t, Periodo.HOJE))
            tem("\\b(?:my|our|the) (?:tasks?|chores?|list|to-?do(?: list)?|to do list|reminders?|schedule|agenda)\\b|\\b(?:overdue|due|late)\\b.*|\\bwhat(?:'s| is) (?:next|happening|on|up|there|planned|for) ?(?:today|tomorrow|this week|tonight)?$|\\bdo (?:i|we) have (?:anything|something|any (?:tasks?|chores?|reminders?))\\b|\\bwhat do (?:i|we) have\\b") &&
                !tem("^(?:mark|cross|remove|delete|cancel|clear|take|i |we )") -> Pedido.Listar(periodo(t, Periodo.TUDO))
            else -> concluir(t) ?: cancelar(t) ?: FalaDoSistema.entender(t)?.let { Pedido.SobreSi(it) } ?: conversar(t) ?: data(t, agora) ?: when {
                tem("^(?:what|what's|whats|why|how|who|who's|where|where's|when|which|is|are|do|does|did|can|could|will|would|was|were|has|have|should|tell (?:me|us)|explain|i wonder|i want to know|play|sing|show me|let's)\\b") -> Pedido.Pergunta
                else -> Pedido.NaoEntendi
            }
        }
    }

    private const val COMPRAS = "(?:my |our |the )?(?:shopping|grocery|groceries|store) ?list"

    /** [dito] still has the commas, which separate the items. */
    private fun compras(t: String, dito: String): Pedido? {
        fun tem(p: String) = re(p).containsMatchIn(t)
        if (tem("^(?:clear|empty)\\b.*$COMPRAS|^(?:i|we) (?:already |just )?(?:bought|got) (?:everything|all of it|it all|all the groceries)\\b|^(?:the )?(?:shopping|groceries) (?:is|are) done\\b")) return Pedido.Comprou("")
        if (tem("^(?:what|read|show|tell|do we)\\b.*(?:$COMPRAS|\\b(?:need|have|supposed) to (?:buy|get)\\b)|\\bwhat(?:'s| is| are)? (?:we )?(?:missing|need|needed)\\b.*\\b(?:store|shopping|groceries)\\b|^$COMPRAS$")) return Pedido.ListaDeCompras
        re("^(?:remove|delete|take|cross|check) (?:off )?(.+?) (?:from|off|on) $COMPRAS\\b").find(t)?.let { return Pedido.Comprou(it.groupValues[1]) }
        val m = re("^(?:add|put|write|include)\\b(?: down)? (.+?) (?:to|on|in|onto) $COMPRAS\\b").find(semAbertura(dito))
            // With a day or time, "we need to buy milk tomorrow" is a task.
            ?: re("^(?:we|i)(?:'re| are)? (?:need|have|gotta|got|should|running|ran|out)(?: to)? (?:buy|get|out of|pick up|low on|of)(?: some| more)? (.+)$").find(semAbertura(dito))?.takeIf { quando(Sobra(it.groupValues[1]), LocalDateTime.of(2020, 1, 1, 0, 1)).vazio }
            ?: re("^we need (?!(?:to|you|help|a (?:minute|second|moment|hand|break)|time|more time)\\b)(?:some |more )?(.+)$").find(semAbertura(dito))
            ?: re("^$COMPRAS[:,]? (.+)$").find(semAbertura(dito))
            ?: return null
        val itens = m.groupValues[1].split(re("\\s*,\\s*(?:and\\s+)?|\\s+and\\s+")).map { it.trim().trimEnd('.', '!', '?').replace(re("^(?:some|more|a|an|the)\\s+|\\s+(?:please|milo|today|too|from the store|at the store)$"), "").trim() }.filter { it.isNotEmpty() }
        return if (itens.isEmpty()) null else Pedido.Comprar(itens)
    }

    private fun semAbertura(dito: String) = dito.replace('’', '\'').trim().replace(re(ABERTURA), "").replace(re("[ ,]+(?:please|milo|thanks|thank you)[.!?]?$"), "").trim()

    private fun periodo(t: String, padrao: Periodo) = when {
        re("\\b(?:overdue|late|missed|forgot|forget)\\b").containsMatchIn(t) -> Periodo.ATRASADAS
        re("\\btomorrow\\b").containsMatchIn(t) -> Periodo.AMANHA
        re("\\bweek\\b").containsMatchIn(t) -> Periodo.SEMANA
        re("\\b(?:today|tonight|now)\\b").containsMatchIn(t) -> Periodo.HOJE
        else -> padrao
    }

    private fun criar(t: String, agora: LocalDateTime): Pedido? {
        val s = Sobra(t)
        if (re("^(?:(?:set|start|make|give me)\\b.*\\b(?:timer|countdown)\\b|(?:timer|countdown)\\b|.*\\b(?:minute|second|hour)s? timer$)").containsMatchIn(t) && !re("\\b(?:cancel|stop|delete)\\b").containsMatchIn(t)) {
            s.tirar(re("\\bfor (?=(?:$NUM|half)\\b)"))
            val q = duracao(s, agora) ?: return null
            return Pedido.Criar(nomeDoTimer(t) ?: "timer", null, q, Tipo.TIMER)
        }
        if (re("^(?:set|make|put)\\b.*\\balarm\\b|^alarm\\b|^wake (?:me|us) up\\b").containsMatchIn(t)) {
            // "for 7" in an alarm is a time, not a duration.
            s.texto = s.texto.replace(re("\\bfor (?=(?:$HORA)\\b)"), "at ")
            val q = quando(s, agora)
            return if (q.hora == null) null else Pedido.Criar("wake up", null, q, Tipo.DESPERTADOR)
        }

        val m = re("^(?:to )?remind (me|us|everyone|everybody|(?:my |the )?[\\p{L}'-]+)\\b(?: (.*))?$").find(t)
        if (m != null) {
            val quem = m.groupValues[1]
            return montar(m.groupValues[2], quem.takeUnless { it.lowercase() in setOf("me", "us", "everyone", "everybody") }, agora)
        }
        val solto = re("^(?:don't forget|do not forget|don't let (?:me|us) forget|remember|new task|new reminder|new chore|(?:create|add|make|set) (?:a |an |new )*(?:task|reminder|chore)(?: for me)?)\\b(?: (.*))?$").find(t)
            ?: re("^(?:add|put|write down|note)\\b (.*?)(?: (?:to|on|in) (?:my|our|the) (?:tasks?|chores?|list|to-?do(?: list)?|to do list|reminders?|agenda))(?: .*)?$").find(t)
        if (solto != null) {
            // The day may come after "to my list".
            val resto = if (t.startsWith("add ", true) || t.startsWith("put ", true) || t.startsWith("write", true) || t.startsWith("note", true))
                t.replace(re("^(?:add|put|write down|note) "), "").replace(re(" (?:to|on|in) (?:my|our|the) (?:tasks?|chores?|list|to-?do(?: list)?|to do list|reminders?|agenda)\\b"), "")
                    .replace(re("^(?:a |an |new )*(?:task|reminder|chore)\\b"), "")
            else solto.groupValues[1]
            return montar(resto, null, agora)
        }
        return null
    }

    private fun montar(resto: String, para: String?, agora: LocalDateTime): Pedido {
        val s = Sobra(resto)
        val q = duracao(s, agora) ?: quando(s, agora)
        val texto = s.texto.replace(re("^(?:(?:to|about|that|of|for|and|on|at)\\b\\s*)+"), "").replace(re("(?:\\s+\\b(?:to|on|at|by|in|for|and|the|this|before)\\b)+$"), "").trim()
        return Pedido.Criar(texto, para, q)
    }

    private fun data(t: String, agora: LocalDateTime): Pedido? {
        if (re("^(?:no|nope|nah|never ?mind|no date|any ?time|whenever|it doesn't matter|doesn't matter|not now|no thanks?)\\b").containsMatchIn(t)) return Pedido.Nao
        val s = Sobra(t)
        val q = duracao(s, agora) ?: quando(s, agora)
        // Only counts as an answer if nothing else is left in the sentence.
        val sobrou = s.texto.replace(re("\\b(?:on|at|by|in|for|the|this|to|it's|its|maybe|make it|do it|yes|yeah|how about|let's say)\\b"), "").isNotBlank()
        return if (q.vazio || sobrou) null else Pedido.Data(q)
    }

    private fun concluir(t: String): Pedido? {
        if (re("^(?:(?:i'm |i am |we're |we are |it's |it is |all |already )*(?:done|finished)|(?:i|we) (?:already |just )?(?:did|finished) (?:it|that|this|them)|(?:i|we) did|mark (?:it|that) (?:as )?done|check)(?: already| now| today)?$").matches(t)) return Pedido.Concluir(null)
        val alvo = re("^(?:mark|check|cross|tick) (?:off )?(.+?)(?: (?:as )?(?:done|finished|complete|completed)| off(?: (?:my|the|our) list)?)?$").find(t)
            ?: re("^(?:i'm |i am |we're |we are )(?:all |already )?(?:done|finished) (?:with )?(.+)$").find(t)
            ?: re("^(?:the |my |our )?(.+?) (?:is|are|was|has been|have been) (?:already |all )?(?:done|finished|completed|paid)$").find(t)
            ?: re("^(?:i|we|mom|dad|[\\p{L}]+)(?:'ve| have| has)? (?:already|just) ((?:$FEITO)\\b.*)$").find(t)
            ?: re("^(?:i|we)(?:'ve| have)? ((?:$FEITO)\\b.+)$").find(t)
            ?: return null
        return Pedido.Concluir(semTempo(alvo.groupValues[1]))
    }

    private fun cancelar(t: String): Pedido? {
        if (re("^(?:cancel|delete|remove) (?:it|that|this|that one)$").matches(t)) return Pedido.Cancelar(null)
        val m = re("^(?:cancel|delete|remove|clear|turn off|stop|take off|forget about|take) (?:the |my |our )?(.+?)(?: (?:task|reminder|chore))?(?: (?:from|off) (?:my |the |our )?(?:list|tasks?|chores?|reminders?))?$").find(t) ?: return null
        return Pedido.Cancelar(m.groupValues[1])
    }

    private fun semTempo(s: String) = s.replace(re("\\b(?:today|yesterday|already|just now|this morning|tonight|now)\\b"), "").replace(Regex("\\s+"), " ").trim()

    private fun conversar(t: String): Pedido? {
        fun tem(p: String) = re(p).containsMatchIn(t)
        return when {
            tem("\\bwhat(?:'s| is)? (?:the )?time\\b|\\bwhat time is it\\b|\\bdo you have the time\\b") -> Pedido.QueHoras
            tem("\\bwhat(?:'s| is)? (?:the |today's |todays )?(?:day|date)\\b|\\bwhat day\\b|^what(?:'s| is) today$") -> Pedido.QueDia
            tem("\\b(?:speak|talk|understand|know)\\b.*\\b(?:portuguese|spanish|french|english|language)\\b") -> Pedido.OutroIdioma
            tem("\\bwho are you\\b|\\byour name\\b|\\bwhat are you\\b|\\bwho is milo\\b|\\bare you a robot\\b|\\bintroduce yourself\\b") -> Pedido.QuemE
            tem("\\bwhat can you do\\b|\\bwhat do you do\\b|^help(?: me)?$|\\bwhat can i (?:say|ask)\\b|\\bhow do you work\\b") -> Pedido.Ajuda
            tem("\\bjokes?\\b|\\bsomething funny\\b|\\bmake me laugh\\b|^another one$|^tell me another(?: one)?$") -> Pedido.Piada
            tem("\\bi (?:really )?(?:love|like) you\\b|\\byou(?:'re| are) (?:so |very |really )?(?:cute|cool|awesome|funny|the best|nice|amazing|smart|beautiful|adorable)\\b|^good (?:job|boy|robot)$") -> Pedido.Carinho
            tem("\\bhow(?:'s it going| are you| are you doing| do you feel)\\b|^what's up$|^whats up$|\\bhow was your day\\b") -> Pedido.TudoBem
            tem("^(?:thanks?|thank you)\\b") -> Pedido.Obrigado
            tem("^(?:bye|goodbye|good night|goodnight|see you|see ya|stop|cancel|quiet|be quiet|shut up|go to sleep|that's all|that is all|nothing)\\b") -> Pedido.Tchau
            tem("^(?:good (?:morning|afternoon|evening)|hiya|howdy|nice to meet you)\\b") -> Pedido.Ola
            else -> null
        }
    }

    /** "in 10 minutes", "10 minutes", "in half an hour", "1 hour and 30 minutes". */
    private fun duracao(s: Sobra, agora: LocalDateTime): Quando? {
        if (s.tirar(re("\\b(?:in )?half an hour\\b(?: from now)?")) != null) return MontaQuando(agora).daquiA(30)
        if (s.tirar(re("\\b(?:in )?an hour and a half\\b")) != null) return MontaQuando(agora).daquiA(90)
        val sozinho = re("^(?:(?:set|start|make|give me|a|an|the|timer|countdown|of|new)\\b\\s*)*($NUM)[ -]$UNIDADE\\b").containsMatchIn(s.texto)
        val m = s.tirar(re((if (sozinho) "\\b(?:in )?" else "\\bin ") + "($NUM)[ -]$UNIDADE\\b(?:(?: and)? ($NUM)[ -](second|minute|min)s?\\b)?(?: from now)?")) ?: return null
        val n = numero(m.groupValues[1])
        return when (val u = m.groupValues[2].lowercase()) {
            "day", "week" -> {
                val resto = quando(s, agora)
                Quando(agora.toLocalDate().plusDays(if (u == "week") n * 7L else n.toLong()), resto.hora)
            }
            else -> {
                fun segundos(v: Int, un: String) = v * when (un) { "second" -> 1L; "hour" -> 3600L; else -> 60L }
                val total = segundos(n, u) + if (m.groupValues[3].isEmpty()) 0 else segundos(numero(m.groupValues[3]), m.groupValues[4].lowercase())
                val alvo = agora.plusSeconds(total)
                Quando(alvo.toLocalDate(), alvo.toLocalTime().withNano(0))
            }
        }
    }

    private fun quando(s: Sobra, agora: LocalDateTime): Quando {
        val q = MontaQuando(agora)
        val hoje = agora.toLocalDate()

        s.tirar(re("\\b(?:on )?the (\\d{1,2})(?:st|nd|rd|th)? of every month\\b|\\bevery month on the (\\d{1,2})(?:st|nd|rd|th)?\\b|\\bevery (\\d{1,2})(?:st|nd|rd|th)\\b"))?.let { m ->
            q.repeticao = Repeticao.Mensal(m.groupValues.drop(1).first { it.isNotEmpty() }.toInt())
        }
        s.tirar(re("\\b(?:every|each) ($DIAS)s?(?: (morning|afternoon|evening|night))?\\b|\\bon ($DIAS)s\\b"))?.let { m ->
            q.repeticao = Repeticao.Semanal(dia(m.groupValues[1].ifEmpty { m.groupValues[3] })); q.parte = parte(m.groupValues[2]) ?: q.parte
        }
        s.tirar(re("\\b(?:every|each) (day|morning|afternoon|evening|night)\\b|\\bdaily\\b"))?.let { m -> q.repeticao = Repeticao.Diaria; q.parte = parte(m.groupValues[1]) ?: q.parte }
        if (s.tirar(re("\\b(?:every|each) week\\b|\\bweekly\\b")) != null && q.repeticao == null) q.repeticao = Repeticao.Semanal(agora.dayOfWeek)

        s.tirar(re("\\b(?:the )?day after tomorrow\\b"))?.let { q.data = hoje.plusDays(2) }
        s.tirar(re("\\btomorrow(?: (morning|afternoon|evening|night))?\\b"))?.let { m -> q.data = hoje.plusDays(1); q.parte = parte(m.groupValues[1]) ?: q.parte }
        s.tirar(re("\\b(?:today|tonight|this (morning|afternoon|evening))\\b"))?.let { m ->
            q.data = hoje
            q.parte = parte(m.groupValues[1]) ?: if (m.value.equals("tonight", true)) MontaQuando.Parte.NOITE else q.parte
        }
        s.tirar(re("\\bnext week\\b"))?.let { q.data = hoje.plusWeeks(1) }
        s.tirar(re("\\b(?:(?:on|by|this|next|for) )*($DIAS)(?: (morning|afternoon|evening|night))?\\b"))?.let { m ->
            q.data = hoje.proximo(dia(m.groupValues[1])); q.parte = parte(m.groupValues[2]) ?: q.parte
        }
        // "may" alone is a verb; with a number it is a month.
        val mes = s.tirar(re("\\b(?:(?:on|by|for) )?($MESES) (?:the )?(\\d{1,2})(?:st|nd|rd|th)?\\b"))?.let { it.groupValues[1] to it.groupValues[2] }
            ?: s.tirar(re("\\b(?:(?:on|by|for) )?(?:the )?(\\d{1,2})(?:st|nd|rd|th)? (?:of )?($MESES)\\b"))?.let { it.groupValues[2] to it.groupValues[1] }
        if (mes != null) {
            val n = MESES.split("|").indexOf(mes.first.lowercase()) + 1
            val d = LocalDate.of(hoje.year, n, 1).noDia(mes.second.toInt())
            q.data = if (d < hoje) LocalDate.of(hoje.year + 1, n, 1).noDia(mes.second.toInt()) else d
        } else s.tirar(re("\\b(?:on|by) the (\\d{1,2})(?:st|nd|rd|th)?\\b"))?.let { m ->
            val n = m.groupValues[1].toInt()
            q.data = if (n >= hoje.dayOfMonth) hoje.noDia(n) else hoje.withDayOfMonth(1).plusMonths(1).noDia(n)
        }

        hora(s, q)
        s.tirar(re("\\bin the (morning|afternoon|evening)\\b|\\bat (night)\\b"))?.let { m -> q.parte = parte(m.groupValues.drop(1).first { it.isNotEmpty() }) }
        return q.fechar()
    }

    private fun hora(s: Sobra, q: MontaQuando) {
        if (s.tirar(re("\\b(?:at |by )?(?:noon|midday)\\b")) != null) { q.marcar(12, 0, true); return }
        if (s.tirar(re("\\b(?:at |by )?midnight\\b")) != null) { q.marcar(23, 59, true); return }
        s.tirar(re("\\b(?:at |by )?(half|quarter) (past|to) ($HORA)\\b(?:\\s?$AMPM)?"))?.let { m ->
            val h = numero(m.groupValues[3]); val meia = m.groupValues[1].equals("half", true); val antes = m.groupValues[2].equals("to", true)
            val total = h * 60 + (if (meia) 30 else 15) * (if (antes) -1 else 1)
            comAmPm(q, total / 60, total % 60, m.groupValues[4]); return
        }
        s.tirar(re("\\b(?:(?:at|by|around|for) )?($HORA)(?:[: ](\\d{2}))?\\s?$AMPM"))?.let { m ->
            comAmPm(q, numero(m.groupValues[1]), m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[3]); return
        }
        s.tirar(re("\\b(?:(?:at|by|around) )?(\\d{1,2}):(\\d{2})\\b|\\b(?:at|by|around) ($HORA)(?:[: ](\\d{2}|thirty|fifteen))?\\b(?: o'?clock)?|\\b($HORA) o'?clock\\b"))?.let { m ->
            val g = m.groupValues
            q.marcar(numero(g[1].ifEmpty { g[3].ifEmpty { g[5] } }), g[2].ifEmpty { g[4] }.let { if (it.isEmpty()) 0 else numero(it) }, false)
        }
    }

    private fun comAmPm(q: MontaQuando, h: Int, m: Int, letra: String) = when {
        letra.isEmpty() || h !in 1..12 -> q.marcar(h, m, false)
        letra.equals("p", true) -> q.marcar(if (h == 12) 12 else h + 12, m, true)
        else -> q.marcar(if (h == 12) 0 else h, m, true)
    }

    private fun parte(s: String): MontaQuando.Parte? = when (s.lowercase()) {
        "morning" -> MontaQuando.Parte.MANHA
        "afternoon" -> MontaQuando.Parte.TARDE
        "evening", "night" -> MontaQuando.Parte.NOITE
        else -> null
    }

    /** Past-tense verbs that report a finished task. The regular ones end in "ed". */
    private const val FEITO = "did|done|paid|bought|got|fed|took|taken|made|sent|wrote|read|swept|put|gave|cut|ate|drank|went|brought|finished|(?!(?:need|feed)\\b)[a-z]{2,}ed"
}

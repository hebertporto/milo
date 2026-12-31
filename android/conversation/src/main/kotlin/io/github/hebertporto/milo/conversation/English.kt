package io.github.hebertporto.milo.conversation

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/** Understands spoken English, as the speech recognizer writes it: without reliable punctuation and with numbers in digits or words. */
internal object English {
    private const val NUM = "\\d+|an?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty(?:[- ]five)?|sixty|ninety"
    private const val DAYS = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
    private const val MONTHS = "january|february|march|april|may|june|july|august|september|october|november|december"
    private const val TIME = "\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve"
    private const val AMPM = "([ap])\\.?\\s?m\\b\\.?"
    private const val UNIT = "(second|minute|min|hour|day|week)s?"
    /** Words that can open any request. */
    private const val OPENING = "^(?:(?:hey|hi|hello|ok|okay|yo|so|um|uh|and|please|milo|can you|could you|will you|would you|i want you to|i need you to)\\b[ ,]*)*"

    private val numbers = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
        "ten" to 10, "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty-five" to 45, "forty five" to 45,
        "sixty" to 60, "ninety" to 90,
    )
    private fun number(s: String) = s.toIntOrNull() ?: numbers.getValue(s.lowercase())
    /** "five minutes" becomes "5 minutes": the recognizer writes both ways. */
    fun withDigits(s: String) = s.replace(re("\\b(?:$NUM)(?=[ -](?:second|minute|min|hour)s?\\b)")) { number(it.value).toString() }

    private val DURATION = re("\\b(?:for |in )?(?:half an hour|an hour and a half|(?:$NUM)(?:\\.\\d+)?[ -](?:second|minute|min|hour)s?(?:(?: and)? (?:$NUM)[ -](?:second|minute|min)s?| and a half)?)\\b")

    /** "the pasta" becomes "pasta timer". Null if no name is left: "timer", "5 minutes". */
    fun clearName(s: String): String? = s.replace(re("[?!.,;]"), " ").replace(DURATION, " ").replace(re("\\b(?:timers?|countdowns?|the|my|our|a|an|for|of|please|now|new|called|named|last|latest|newest|other|that|this|it|one|current|running|kitchen|all|both|\\d+)\\b"), " ")
        .replace(re("\\s+"), " ").trim().take(30).trim().lowercase().ifEmpty { null }?.let { "$it timer" }

    /** The name the person gave the timer: "set a timer for 10 minutes for the pasta", "cancel the pasta timer". With two requests together, takes no risk. */
    fun timerName(sentence: String): String? {
        if (DURATION.findAll(sentence).count() > 1) return null
        val t = sentence.replace(re("[?!.,;]"), " ").replace(DURATION, " ").replace(re("\\s+"), " ").trim()
        val m = re("\\b(?:timer|countdown)\\b.*?\\b(?:for|called|named) ((?:(?:the|my|our|some) )?[a-z']+(?: [a-z']+)?)(?: please| now)?$").find(t)
            ?: re("\\b(?:a|an|the|my|our) ((?!(?:timer|countdown)\\b)[a-z']+(?: (?!(?:timer|countdown)\\b)[a-z']+)?) (?:timer|countdown)\\b").find(t)
        return m?.let { clearName(it.groupValues[1]) }
    }

    private val QUESTION = re("^(?:what|what's|whats|why|how|who|who's|whose|where|where's|when|which|is|are|do|does|did|can|could|will|would|was|were|has|have|should|tell|explain)\\b|\\?\\s*$")

    private fun stripGreeting(spoken: String) = spoken.replace('’', '\'').replace(re("[?!.,;]"), " ").replace(re("\\s+"), " ").trim().replace(re("^(?:(?:hey|hi|ok|okay|alright|all right|oh|so|um|uh|well|milo)\\b ?)+"), "").replace(re("(?: (?:milo|please|thanks|thank you|okay|ok|buddy|for now))+$"), "").trim()

    /**
     * A short answer to the question he just asked: "yes", "not yet", "the second one". A longer sentence, or another question,
     * may start the same and want something else: "no, I said milk", "yes but what about tomorrow".
     */
    fun short(spoken: String, words: Int = 4): Boolean = spoken.trim().split(re("\\s+")).size <= words && !QUESTION.containsMatchIn(spoken.trim())

    /** The whole sentence is just this. */
    fun exactly(spoken: String, pattern: String): Boolean = re("^(?:$pattern)(?: (?:now|then))?$").matches(stripGreeting(spoken))

    private const val CLOSE = "bye(?: bye)?|good ?bye|good ?night|see you(?: (?:later|soon|tomorrow))?|see ya|talk to you later|stop(?: (?:it|talking|listening))?|cancel|quiet|be quiet|shut up|go to sleep|that's (?:all|it)|that is (?:all|it)|nothing(?: else)?|never ?mind"
    private const val THANK = "(?:(?:no|yes) )?(?:thanks?|thank you)(?: (?:so much|very much|a lot|again|you|bye|that's (?:all|it|great|perfect)))?"
    private const val DENY = "no|nope|nah|no no|no date|any ?time|whenever|it doesn't matter|doesn't matter|not now|not today|no thanks?|no thank you|no (?:it's|that's) (?:okay|ok|fine|all|it)"

    /** Only a goodbye, a thank-you or a no. "Thanks, what's the weather" is not. */
    fun onlyCloses(spoken: String) = exactly(spoken, "$CLOSE|$THANK|$DENY")
    fun onlyDenies(spoken: String) = exactly(spoken, "$DENY|never ?mind|nothing|neither|none(?: of them)?")

    private fun day(s: String) = DayOfWeek.valueOf(s.uppercase())

    fun understand(spoken: String, now: LocalDateTime): Request {
        val clean = spoken.replace('’', '\'').replace(Regex("[?!,;]"), " ").replace(Regex("\\.(?=\\s|$)(?<![ap]\\.?m\\.)"), " ").replace(Regex("\\s+"), " ").trim()
        val t = clean.replace(re(OPENING), "").replace(re("[ ,]+(?:please|milo|thanks|thank you)$"), "").trim()
        // "Hi Milo" ends up empty after removing the opening.
        if (t.isEmpty()) return if (clean.contains(re("\\b(hey|hi|hello|yo|milo)\\b"))) Request.Hello else Request.NotUnderstood
        fun has(p: String) = re(p).containsMatchIn(t)

        shopping(t, spoken)?.let { return it }
        create(t, now)?.let { return it }
        return when {
            has("^(?:undo|go back|that's (?:wrong|not right|not what i said)|that is wrong|put it back|no undo)\\b") -> Request.Undo
            has("\\bwhat (?:did|have|has) .*\\b(?:do|done|did|finish|finished|complete|completed)\\b|\\bwhat(?:'s| is| was| has been| got) (?:already )?(?:done|finished|completed)\\b") -> Request.DoneTasks(period(t, Period.TODAY))
            has("\\bwhat\\b.*\\b(?:have to|need to|got to|gotta|supposed to|should) (?:i |we )?do\\b|\\bwhat (?:should|must) (?:i|we) do\\b") -> Request.ShowList(period(t, Period.TODAY))
            has("\\b(?:my|our|the) (?:tasks?|chores?|list|to-?do(?: list)?|to do list|reminders?|schedule|agenda)\\b|\\b(?:overdue|due|late)\\b.*|\\bwhat(?:'s| is) (?:next|happening|on|up|there|planned|for) ?(?:today|tomorrow|this week|tonight)?$|\\bdo (?:i|we) have (?:anything|something|any (?:tasks?|chores?|reminders?))\\b|\\bwhat do (?:i|we) have\\b") &&
                !has("^(?:mark|cross|remove|delete|cancel|clear|take|i |we )") -> Request.ShowList(period(t, Period.EVERYTHING))
            else -> complete(t) ?: cancel(t) ?: SystemSpeech.understand(t)?.let { Request.AboutItself(it) } ?: converse(t) ?: date(t, now) ?: when {
                has("^(?:what|what's|whats|why|how|who|who's|where|where's|when|which|is|are|do|does|did|can|could|will|would|was|were|has|have|should|tell (?:me|us)|explain|i wonder|i want to know|play|sing|show me|let's)\\b") -> Request.Question
                else -> Request.NotUnderstood
            }
        }
    }

    private const val SHOPPING = "(?:my |our |the )?(?:shopping|grocery|groceries|store) ?list"

    /** [spoken] still has the commas, which separate the items. */
    private fun shopping(t: String, spoken: String): Request? {
        fun has(p: String) = re(p).containsMatchIn(t)
        if (has("^(?:clear|empty)\\b.*$SHOPPING|^(?:i|we) (?:already |just )?(?:bought|got) (?:everything|all of it|it all|all the groceries)\\b|^(?:the )?(?:shopping|groceries) (?:is|are) done\\b")) return Request.Bought("")
        if (has("^(?:what|read|show|tell|do we)\\b.*(?:$SHOPPING|\\b(?:need|have|supposed) to (?:buy|get)\\b)|\\bwhat(?:'s| is| are)? (?:we )?(?:missing|need|needed)\\b.*\\b(?:store|shopping|groceries)\\b|^$SHOPPING$")) return Request.ShoppingList
        re("^(?:remove|delete|take|cross|check) (?:off )?(.+?) (?:from|off|on) $SHOPPING\\b").find(t)?.let { return Request.Bought(it.groupValues[1]) }
        val m = re("^(?:add|put|write|include)\\b(?: down)? (.+?) (?:to|on|in|onto) $SHOPPING\\b").find(stripOpening(spoken))
            // With a day or time, "we need to buy milk tomorrow" is a task.
            ?: re("^(?:we|i)(?:'re| are)? (?:need|have|gotta|got|should|running|ran|out)(?: to)? (?:buy|get|out of|pick up|low on|of)(?: some| more)? (.+)$").find(stripOpening(spoken))?.takeIf { moment(Leftover(it.groupValues[1]), LocalDateTime.of(2020, 1, 1, 0, 1)).empty }
            ?: re("^we need (?!(?:to|you|help|a (?:minute|second|moment|hand|break)|time|more time)\\b)(?:some |more )?(.+)$").find(stripOpening(spoken))
            ?: re("^$SHOPPING[:,]? (.+)$").find(stripOpening(spoken))
            ?: return null
        val items = m.groupValues[1].split(re("\\s*,\\s*(?:and\\s+)?|\\s+and\\s+")).map { it.trim().trimEnd('.', '!', '?').replace(re("^(?:some|more|a|an|the)\\s+|\\s+(?:please|milo|today|too|from the store|at the store)$"), "").trim() }.filter { it.isNotEmpty() }
        return if (items.isEmpty()) null else Request.Buy(items)
    }

    private fun stripOpening(spoken: String) = spoken.replace('’', '\'').trim().replace(re(OPENING), "").replace(re("[ ,]+(?:please|milo|thanks|thank you)[.!?]?$"), "").trim()

    private fun period(t: String, otherwise: Period) = when {
        re("\\b(?:overdue|late|missed|forgot|forget)\\b").containsMatchIn(t) -> Period.OVERDUE
        re("\\btomorrow\\b").containsMatchIn(t) -> Period.TOMORROW
        re("\\bweek\\b").containsMatchIn(t) -> Period.WEEK
        re("\\b(?:today|tonight|now)\\b").containsMatchIn(t) -> Period.TODAY
        else -> otherwise
    }

    private fun create(t: String, now: LocalDateTime): Request? {
        val s = Leftover(t)
        if (re("^(?:(?:set|start|make|give me)\\b.*\\b(?:timer|countdown)\\b|(?:timer|countdown)\\b|.*\\b(?:minute|second|hour)s? timer$)").containsMatchIn(t) && !re("\\b(?:cancel|stop|delete)\\b").containsMatchIn(t)) {
            s.remove(re("\\bfor (?=(?:$NUM|half)\\b)"))
            val q = duration(s, now) ?: return null
            return Request.Create(timerName(t) ?: "timer", null, q, Kind.TIMER)
        }
        if (re("^(?:set|make|put)\\b.*\\balarm\\b|^alarm\\b|^wake (?:me|us) up\\b").containsMatchIn(t)) {
            // "for 7" in an alarm is a time, not a duration.
            s.text = s.text.replace(re("\\bfor (?=(?:$TIME)\\b)"), "at ")
            val q = moment(s, now)
            return if (q.clockTime == null) null else Request.Create("wake up", null, q, Kind.ALARM_CLOCK)
        }

        val m = re("^(?:to )?remind (me|us|everyone|everybody|(?:my |the )?[\\p{L}'-]+)\\b(?: (.*))?$").find(t)
        if (m != null) {
            val who = m.groupValues[1]
            return build(m.groupValues[2], who.takeUnless { it.lowercase() in setOf("me", "us", "everyone", "everybody") }, now)
        }
        val loose = re("^(?:don't forget|do not forget|don't let (?:me|us) forget|remember|new task|new reminder|new chore|(?:create|add|make|set) (?:a |an |new )*(?:task|reminder|chore)(?: for me)?)\\b(?: (.*))?$").find(t)
            ?: re("^(?:add|put|write down|note)\\b (.*?)(?: (?:to|on|in) (?:my|our|the) (?:tasks?|chores?|list|to-?do(?: list)?|to do list|reminders?|agenda))(?: .*)?$").find(t)
        if (loose != null) {
            // The day may come after "to my list".
            val rest = if (t.startsWith("add ", true) || t.startsWith("put ", true) || t.startsWith("write", true) || t.startsWith("note", true))
                t.replace(re("^(?:add|put|write down|note) "), "").replace(re(" (?:to|on|in) (?:my|our|the) (?:tasks?|chores?|list|to-?do(?: list)?|to do list|reminders?|agenda)\\b"), "")
                    .replace(re("^(?:a |an |new )*(?:task|reminder|chore)\\b"), "")
            else loose.groupValues[1]
            return build(rest, null, now)
        }
        return null
    }

    private fun build(rest: String, toward: String?, now: LocalDateTime): Request {
        val s = Leftover(rest)
        val q = duration(s, now) ?: moment(s, now)
        val text = s.text.replace(re("^(?:(?:to|about|that|of|for|and|on|at)\\b\\s*)+"), "").replace(re("(?:\\s+\\b(?:to|on|at|by|in|for|and|the|this|before)\\b)+$"), "").trim()
        return Request.Create(text, toward, q)
    }

    private fun date(t: String, now: LocalDateTime): Request? {
        if (re("^(?:no|nope|nah|never ?mind|no date|any ?time|whenever|it doesn't matter|doesn't matter|not now|no thanks?)\\b").containsMatchIn(t)) return Request.Not
        val s = Leftover(t)
        val q = duration(s, now) ?: moment(s, now)
        // Only counts as an answer if nothing else is left in the sentence.
        val leftOver = s.text.replace(re("\\b(?:on|at|by|in|for|the|this|to|it's|its|maybe|make it|do it|yes|yeah|how about|let's say)\\b"), "").isNotBlank()
        return if (q.empty || leftOver) null else Request.Date(q)
    }

    private fun complete(t: String): Request? {
        if (re("^(?:(?:i'm |i am |we're |we are |it's |it is |all |already )*(?:done|finished)|(?:i|we) (?:already |just )?(?:did|finished) (?:it|that|this|them)|(?:i|we) did|mark (?:it|that) (?:as )?done|check)(?: already| now| today)?$").matches(t)) return Request.Complete(null)
        val target = re("^(?:mark|check|cross|tick) (?:off )?(.+?)(?: (?:as )?(?:done|finished|complete|completed)| off(?: (?:my|the|our) list)?)?$").find(t)
            ?: re("^(?:i'm |i am |we're |we are )(?:all |already )?(?:done|finished) (?:with )?(.+)$").find(t)
            ?: re("^(?:the |my |our )?(.+?) (?:is|are|was|has been|have been) (?:already |all )?(?:done|finished|completed|paid)$").find(t)
            ?: re("^(?:i|we|mom|dad|[\\p{L}]+)(?:'ve| have| has)? (?:already|just) ((?:$DONE)\\b.*)$").find(t)
            ?: re("^(?:i|we)(?:'ve| have)? ((?:$DONE)\\b.+)$").find(t)
            ?: return null
        return Request.Complete(noWeather(target.groupValues[1]))
    }

    private fun cancel(t: String): Request? {
        if (re("^(?:cancel|delete|remove) (?:it|that|this|that one)$").matches(t)) return Request.Cancel(null)
        val m = re("^(?:cancel|delete|remove|clear|turn off|stop|take off|forget about|take) (?:the |my |our )?(.+?)(?: (?:task|reminder|chore))?(?: (?:from|off) (?:my |the |our )?(?:list|tasks?|chores?|reminders?))?$").find(t) ?: return null
        return Request.Cancel(m.groupValues[1])
    }

    private fun noWeather(s: String) = s.replace(re("\\b(?:today|yesterday|already|just now|this morning|tonight|now)\\b"), "").replace(Regex("\\s+"), " ").trim()

    private fun converse(t: String): Request? {
        fun has(p: String) = re(p).containsMatchIn(t)
        return when {
            has("\\bwhat(?:'s| is)? (?:the )?time\\b|\\bwhat time is it\\b|\\bdo you have the time\\b") -> Request.WhatTime
            has("\\bwhat(?:'s| is)? (?:the |today's |todays )?(?:day|date)\\b|\\bwhat day\\b|^what(?:'s| is) today$") -> Request.WhatDay
            has("\\b(?:speak|talk|understand|know)\\b.*\\b(?:portuguese|spanish|french|english|language)\\b") -> Request.OtherLanguage
            has("\\bwho are you\\b|\\byour name\\b|\\bwhat are you\\b|\\bwho is milo\\b|\\bare you a robot\\b|\\bintroduce yourself\\b") -> Request.WhoIs
            has("\\bwhat can you do\\b|\\bwhat do you do\\b|^help(?: me)?$|\\bwhat can i (?:say|ask)\\b|\\bhow do you work\\b") -> Request.Help
            has("\\bjokes?\\b|\\bsomething funny\\b|\\bmake me laugh\\b|^another one$|^tell me another(?: one)?$") -> Request.Joke
            has("\\bi (?:really )?(?:love|like) you\\b|\\byou(?:'re| are) (?:so |very |really )?(?:cute|cool|awesome|funny|the best|nice|amazing|smart|beautiful|adorable)\\b|^good (?:job|boy|robot)$") -> Request.Affection
            has("\\bhow(?:'s it going| are you| are you doing| do you feel)\\b|^what's up$|^whats up$|\\bhow was your day\\b") -> Request.AllGood
            has("^(?:thanks?|thank you)\\b") -> Request.Thanks
            has("^(?:bye|goodbye|good night|goodnight|see you|see ya|stop|cancel|quiet|be quiet|shut up|go to sleep|that's all|that is all|nothing)\\b") -> Request.Goodbye
            has("^(?:good (?:morning|afternoon|evening)|hiya|howdy|nice to meet you)\\b") -> Request.Hello
            else -> null
        }
    }

    /** "in 10 minutes", "10 minutes", "in half an hour", "1 hour and 30 minutes". */
    private fun duration(s: Leftover, now: LocalDateTime): When? {
        if (s.remove(re("\\b(?:in )?half an hour\\b(?: from now)?")) != null) return BuildsWhen(now).fromNow(30)
        if (s.remove(re("\\b(?:in )?an hour and a half\\b")) != null) return BuildsWhen(now).fromNow(90)
        val alone = re("^(?:(?:set|start|make|give me|a|an|the|timer|countdown|of|new)\\b\\s*)*($NUM)[ -]$UNIT\\b").containsMatchIn(s.text)
        val m = s.remove(re((if (alone) "\\b(?:in )?" else "\\bin ") + "($NUM)[ -]$UNIT\\b(?:(?: and)? ($NUM)[ -](second|minute|min)s?\\b)?(?: from now)?")) ?: return null
        val n = number(m.groupValues[1])
        return when (val u = m.groupValues[2].lowercase()) {
            "day", "week" -> {
                val rest = moment(s, now)
                When(now.toLocalDate().plusDays(if (u == "week") n * 7L else n.toLong()), rest.clockTime)
            }
            else -> {
                fun seconds(v: Int, un: String) = v * when (un) { "second" -> 1L; "hour" -> 3600L; else -> 60L }
                val total = seconds(n, u) + if (m.groupValues[3].isEmpty()) 0 else seconds(number(m.groupValues[3]), m.groupValues[4].lowercase())
                val target = now.plusSeconds(total)
                When(target.toLocalDate(), target.toLocalTime().withNano(0))
            }
        }
    }

    private fun moment(s: Leftover, now: LocalDateTime): When {
        val q = BuildsWhen(now)
        val today = now.toLocalDate()

        s.remove(re("\\b(?:on )?the (\\d{1,2})(?:st|nd|rd|th)? of every month\\b|\\bevery month on the (\\d{1,2})(?:st|nd|rd|th)?\\b|\\bevery (\\d{1,2})(?:st|nd|rd|th)\\b"))?.let { m ->
            q.recurrence = Recurrence.Monthly(m.groupValues.drop(1).first { it.isNotEmpty() }.toInt())
        }
        s.remove(re("\\b(?:every|each) ($DAYS)s?(?: (morning|afternoon|evening|night))?\\b|\\bon ($DAYS)s\\b"))?.let { m ->
            q.recurrence = Recurrence.Weekly(day(m.groupValues[1].ifEmpty { m.groupValues[3] })); q.part = part(m.groupValues[2]) ?: q.part
        }
        s.remove(re("\\b(?:every|each) (day|morning|afternoon|evening|night)\\b|\\bdaily\\b"))?.let { m -> q.recurrence = Recurrence.Daily; q.part = part(m.groupValues[1]) ?: q.part }
        if (s.remove(re("\\b(?:every|each) week\\b|\\bweekly\\b")) != null && q.recurrence == null) q.recurrence = Recurrence.Weekly(now.dayOfWeek)

        s.remove(re("\\b(?:the )?day after tomorrow\\b"))?.let { q.date = today.plusDays(2) }
        s.remove(re("\\btomorrow(?: (morning|afternoon|evening|night))?\\b"))?.let { m -> q.date = today.plusDays(1); q.part = part(m.groupValues[1]) ?: q.part }
        s.remove(re("\\b(?:today|tonight|this (morning|afternoon|evening))\\b"))?.let { m ->
            q.date = today
            q.part = part(m.groupValues[1]) ?: if (m.value.equals("tonight", true)) BuildsWhen.Part.NIGHT else q.part
        }
        s.remove(re("\\bnext week\\b"))?.let { q.date = today.plusWeeks(1) }
        s.remove(re("\\b(?:(?:on|by|this|next|for) )*($DAYS)(?: (morning|afternoon|evening|night))?\\b"))?.let { m ->
            q.date = today.next(day(m.groupValues[1])); q.part = part(m.groupValues[2]) ?: q.part
        }
        // "may" alone is a verb; with a number it is a month.
        val month = s.remove(re("\\b(?:(?:on|by|for) )?($MONTHS) (?:the )?(\\d{1,2})(?:st|nd|rd|th)?\\b"))?.let { it.groupValues[1] to it.groupValues[2] }
            ?: s.remove(re("\\b(?:(?:on|by|for) )?(?:the )?(\\d{1,2})(?:st|nd|rd|th)? (?:of )?($MONTHS)\\b"))?.let { it.groupValues[2] to it.groupValues[1] }
        if (month != null) {
            val n = MONTHS.split("|").indexOf(month.first.lowercase()) + 1
            val d = LocalDate.of(today.year, n, 1).onDay(month.second.toInt())
            q.date = if (d < today) LocalDate.of(today.year + 1, n, 1).onDay(month.second.toInt()) else d
        } else s.remove(re("\\b(?:on|by) the (\\d{1,2})(?:st|nd|rd|th)?\\b"))?.let { m ->
            val n = m.groupValues[1].toInt()
            q.date = if (n >= today.dayOfMonth) today.onDay(n) else today.withDayOfMonth(1).plusMonths(1).onDay(n)
        }

        clockTime(s, q)
        s.remove(re("\\bin the (morning|afternoon|evening)\\b|\\bat (night)\\b"))?.let { m -> q.part = part(m.groupValues.drop(1).first { it.isNotEmpty() }) }
        return q.close()
    }

    private fun clockTime(s: Leftover, q: BuildsWhen) {
        if (s.remove(re("\\b(?:at |by )?(?:noon|midday)\\b")) != null) { q.mark(12, 0, true); return }
        if (s.remove(re("\\b(?:at |by )?midnight\\b")) != null) { q.mark(23, 59, true); return }
        s.remove(re("\\b(?:at |by )?(half|quarter) (past|to) ($TIME)\\b(?:\\s?$AMPM)?"))?.let { m ->
            val h = number(m.groupValues[3]); val half = m.groupValues[1].equals("half", true); val before = m.groupValues[2].equals("to", true)
            val total = h * 60 + (if (half) 30 else 15) * (if (before) -1 else 1)
            withAmPm(q, total / 60, total % 60, m.groupValues[4]); return
        }
        s.remove(re("\\b(?:(?:at|by|around|for) )?($TIME)(?:[: ](\\d{2}))?\\s?$AMPM"))?.let { m ->
            withAmPm(q, number(m.groupValues[1]), m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[3]); return
        }
        s.remove(re("\\b(?:(?:at|by|around) )?(\\d{1,2}):(\\d{2})\\b|\\b(?:at|by|around) ($TIME)(?:[: ](\\d{2}|thirty|fifteen))?\\b(?: o'?clock)?|\\b($TIME) o'?clock\\b"))?.let { m ->
            val g = m.groupValues
            q.mark(number(g[1].ifEmpty { g[3].ifEmpty { g[5] } }), g[2].ifEmpty { g[4] }.let { if (it.isEmpty()) 0 else number(it) }, false)
        }
    }

    private fun withAmPm(q: BuildsWhen, h: Int, m: Int, letter: String) = when {
        letter.isEmpty() || h !in 1..12 -> q.mark(h, m, false)
        letter.equals("p", true) -> q.mark(if (h == 12) 12 else h + 12, m, true)
        else -> q.mark(if (h == 12) 0 else h, m, true)
    }

    private fun part(s: String): BuildsWhen.Part? = when (s.lowercase()) {
        "morning" -> BuildsWhen.Part.MORNING
        "afternoon" -> BuildsWhen.Part.AFTERNOON
        "evening", "night" -> BuildsWhen.Part.NIGHT
        else -> null
    }

    /** Past-tense verbs that report a finished task. The regular ones end in "ed". */
    private const val DONE = "did|done|paid|bought|got|fed|took|taken|made|sent|wrote|read|swept|put|gave|cut|ate|drank|went|brought|finished|(?!(?:need|feed)\\b)[a-z]{2,}ed"
}

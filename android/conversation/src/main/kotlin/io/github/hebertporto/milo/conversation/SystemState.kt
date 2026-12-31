package io.github.hebertporto.milo.conversation

/** What can be asked about the phone itself. */
enum class Topic { EVERYTHING, BATTERY, TEMPERATURE, NETWORK, NETWORK_NAME, COMPUTER, SPACE, VOLUME, VERSION, PHONE }

enum class Network { WIFI, PHONE, OTHER, NONE }

/** How the phone is now. Null is what Android did not report. */
data class SystemState(
    val charge: Int?, val on: Boolean, /** Plugged in, and still losing charge. */ val losingCharge: Boolean = false,
    val temperature: Float?,
    val network: Network?, val internet: Boolean, /** In dBm. */ val signal: Int? = null,
    val freeGb: Int?, val totalGb: Int?,
    val volume: Int?,
    val version: String, val phone: String, val android: String,
)

/** Turns the phone's state into speech. Only says what was read. */
internal object SystemSpeech {
    fun understand(t: String): Topic? {
        fun has(p: String) = re(p).containsMatchIn(t)
        return when {
            // "How do batteries work" and "what is Wi-Fi" are questions about the world.
            has("^(?:how (?:do|does|did|are) (?:a |an |the )?(?:batter|wi-?fi|internet|phone|android)|what (?:is|are|does) (?:a |an )?(?:batter(?:y|ies)|wi-?fi|(?:the )?internet|android|network|phones?)(?: mean)?$|who |why |when )|\\b(?:invent\\w*|made|password)\\b") -> null
            has("\\b(?:system|phone|device|your) (?:status|report|health|info|information)\\b|\\bhow(?:'s| is) (?:your|the|this) (?:system|phone|device)\\b|\\babout (?:your|the|this) (?:system|phone|device)\\b|^(?:status|system)$") -> Topic.EVERYTHING
            has("\\bbattery\\b|\\bare you (?:charging|charged|fully charged|plugged(?: in)?|low on power)\\b|\\b(?:how much|enough) (?:charge|power|energy) (?:do you|have you|is)\\b") -> Topic.BATTERY
            has("\\b(?:home|other) computer\\b|\\bmac mini\\b") -> Topic.COMPUTER
            has("\\b(?:what|which|name)\\b.*\\b(?:wi-?fi|network)\\b") -> Topic.NETWORK_NAME
            has("\\bwi-?fi\\b|\\bnetwork\\b|\\bare you (?:online|offline|connected)\\b|\\b(?:is|do|does|are|have|how(?:'s| is)|check)\\b.*\\binternet\\b|\\bwhat internet\\b") -> Topic.NETWORK
            has("\\byour temperature\\b|\\bare you (?:too |very |feeling |getting )?(?:hot|warm|cold|overheating)\\b|\\bhow (?:hot|warm|cold) (?:are you|is your|is the phone|is this phone)\\b") -> Topic.TEMPERATURE
            has("\\b(?:how much|enough|free|any) (?:free )?(?:space|storage|memory)\\b.*\\b(?:you|phone|left|device)\\b|\\byour (?:storage|memory|space)\\b") -> Topic.SPACE
            has("\\b(?:your|the|what|sound) volume\\b|\\bhow loud are you\\b") -> Topic.VOLUME
            has("\\b(?:what|which|your) (?:software |app )?version\\b|\\bare you up to date\\b") -> Topic.VERSION
            has("\\bwhat (?:kind of |type of |model of )?(?:phone|device|cell ?phone|android)\\b.*\\b(?:you|this|it)\\b|\\bwhat are you running on\\b|\\bwhere do you (?:run|live)\\b|\\byour (?:phone|device|hardware)\\b") -> Topic.PHONE
            else -> null
        }
    }

    fun answer(a: Topic, s: SystemState, paired: Boolean): Answer = when (a) {
        Topic.EVERYTHING -> join(battery(s), network(s), temperature(s))
        Topic.BATTERY -> battery(s)
        Topic.TEMPERATURE -> temperature(s)
        Topic.NETWORK -> network(s)
        Topic.NETWORK_NAME -> network(s).let { if (s.network == Network.WIFI) it.copy(speech = it.speech + " Android doesn't show me the network's name.") else it }
        Topic.COMPUTER -> Answer(if (paired) "Yes, I'm paired with the home computer. I ask it the big questions." else "I'm not paired with a home computer yet. A grown-up can do that in Settings.")
        Topic.SPACE -> if (s.freeGb == null || s.totalGb == null) dontKnow() else Answer("I have ${s.freeGb} gigabytes free, out of ${s.totalGb}.")
        Topic.VOLUME -> if (s.volume == null) dontKnow() else Answer("My volume is at ${s.volume} percent.")
        Topic.VERSION -> Answer("I'm Milo version ${s.version.replace(".", " point ")}, on Android ${s.android}.")
        Topic.PHONE -> Answer("I live in a ${s.phone}, with Android ${s.android}.")
    }

    /** Everything at once, for the model to answer what was asked. */
    fun everything(s: SystemState): String = listOf(Topic.BATTERY, Topic.TEMPERATURE, Topic.NETWORK_NAME, Topic.SPACE, Topic.VOLUME, Topic.VERSION, Topic.PHONE)
        .map { it to answer(it, s, paired = true).speech }.joinToString(" ") { (a, speech) -> if (speech == DONT_KNOW) "Unknown right now: ${a.inEnglish}." else speech }

    private val Topic.inEnglish get() = when (this) { Topic.BATTERY -> "battery level"; Topic.TEMPERATURE -> "temperature"; Topic.NETWORK_NAME -> "network"; Topic.SPACE -> "free space"; else -> "volume" }

    private const val DONT_KNOW = "I can't check that right now."

    private fun dontKnow() = Answer(DONT_KNOW, Tone.WORRIED, learned = false)

    private fun join(vararg r: Answer) = Answer(r.joinToString(" ") { it.speech }, if (r.any { it.tone == Tone.WORRIED }) Tone.WORRIED else Tone.HAPPY)

    private fun battery(s: SystemState): Answer {
        val c = s.charge ?: return dontKnow()
        return when {
            s.losingCharge -> Answer("My battery is at $c percent. I'm plugged in, but still losing charge. I may need a stronger charger.", Tone.WORRIED)
            c >= 100 && s.on -> Answer("My battery is full, and I'm plugged in.", Tone.HAPPY)
            s.on -> Answer("My battery is at $c percent, and I'm plugged in.", Tone.HAPPY)
            c <= 20 -> Answer("My battery is at $c percent, and I'm not plugged in. Can someone charge me, please?", Tone.WORRIED)
            else -> Answer("My battery is at $c percent, and I'm not plugged in.")
        }
    }

    private fun temperature(s: SystemState): Answer {
        val t = s.temperature ?: return dontKnow()
        val g = Math.round(t)
        // The same limits as the heat care: 39 and 43 degrees.
        return if (t >= 39f) Answer("My battery is $g degrees. That's a little hot. I could use some fresh air.", Tone.WORRIED) else Answer("My battery is $g degrees. I feel just fine.", Tone.HAPPY)
    }

    private fun network(s: SystemState): Answer {
        val strength = when { s.signal == null -> ""; s.signal >= -60 -> " with a strong signal"; s.signal >= -72 -> " with a good signal"; else -> " with a weak signal" }
        val where = when (s.network) {
            null -> return dontKnow()
            Network.NONE -> return Answer("I'm not connected to any network right now.", Tone.WORRIED)
            Network.WIFI -> "I'm on Wi-Fi$strength"
            Network.PHONE -> "I'm on mobile data, not Wi-Fi"
            Network.OTHER -> "I'm connected to a network"
        }
        return if (s.internet) Answer("$where, and the internet is working.", Tone.HAPPY) else Answer("$where, but the internet isn't working.", Tone.WORRIED)
    }
}

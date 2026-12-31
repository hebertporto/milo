package br.casa.robo.conversa

/** What can be asked about the phone itself. */
enum class Assunto { TUDO, BATERIA, TEMPERATURA, REDE, NOME_DA_REDE, COMPUTADOR, ESPACO, VOLUME, VERSAO, CELULAR }

enum class Rede { WIFI, CELULAR, OUTRA, NENHUMA }

/** How the phone is now. Null is what Android did not report. */
data class Sistema(
    val carga: Int?, val ligado: Boolean, /** Plugged in, and still losing charge. */ val perdendoCarga: Boolean = false,
    val temperatura: Float?,
    val rede: Rede?, val internet: Boolean, /** In dBm. */ val sinal: Int? = null,
    val livreGb: Int?, val totalGb: Int?,
    val volume: Int?,
    val versao: String, val celular: String, val android: String,
)

/** Turns the phone's state into speech. Only says what was read. */
internal object FalaDoSistema {
    fun entender(t: String): Assunto? {
        fun tem(p: String) = re(p).containsMatchIn(t)
        return when {
            // "How do batteries work" and "what is Wi-Fi" are questions about the world.
            tem("^(?:how (?:do|does|did|are) (?:a |an |the )?(?:batter|wi-?fi|internet|phone|android)|what (?:is|are|does) (?:a |an )?(?:batter(?:y|ies)|wi-?fi|(?:the )?internet|android|network|phones?)(?: mean)?$|who |why |when )|\\b(?:invent\\w*|made|password)\\b") -> null
            tem("\\b(?:system|phone|device|your) (?:status|report|health|info|information)\\b|\\bhow(?:'s| is) (?:your|the|this) (?:system|phone|device)\\b|\\babout (?:your|the|this) (?:system|phone|device)\\b|^(?:status|system)$") -> Assunto.TUDO
            tem("\\bbattery\\b|\\bare you (?:charging|charged|fully charged|plugged(?: in)?|low on power)\\b|\\b(?:how much|enough) (?:charge|power|energy) (?:do you|have you|is)\\b") -> Assunto.BATERIA
            tem("\\b(?:home|other) computer\\b|\\bmac mini\\b") -> Assunto.COMPUTADOR
            tem("\\b(?:what|which|name)\\b.*\\b(?:wi-?fi|network)\\b") -> Assunto.NOME_DA_REDE
            tem("\\bwi-?fi\\b|\\bnetwork\\b|\\bare you (?:online|offline|connected)\\b|\\b(?:is|do|does|are|have|how(?:'s| is)|check)\\b.*\\binternet\\b|\\bwhat internet\\b") -> Assunto.REDE
            tem("\\byour temperature\\b|\\bare you (?:too |very |feeling |getting )?(?:hot|warm|cold|overheating)\\b|\\bhow (?:hot|warm|cold) (?:are you|is your|is the phone|is this phone)\\b") -> Assunto.TEMPERATURA
            tem("\\b(?:how much|enough|free|any) (?:free )?(?:space|storage|memory)\\b.*\\b(?:you|phone|left|device)\\b|\\byour (?:storage|memory|space)\\b") -> Assunto.ESPACO
            tem("\\b(?:your|the|what|sound) volume\\b|\\bhow loud are you\\b") -> Assunto.VOLUME
            tem("\\b(?:what|which|your) (?:software |app )?version\\b|\\bare you up to date\\b") -> Assunto.VERSAO
            tem("\\bwhat (?:kind of |type of |model of )?(?:phone|device|cell ?phone|android)\\b.*\\b(?:you|this|it)\\b|\\bwhat are you running on\\b|\\bwhere do you (?:run|live)\\b|\\byour (?:phone|device|hardware)\\b") -> Assunto.CELULAR
            else -> null
        }
    }

    fun responder(a: Assunto, s: Sistema, pareado: Boolean): Resposta = when (a) {
        Assunto.TUDO -> juntar(bateria(s), rede(s), temperatura(s))
        Assunto.BATERIA -> bateria(s)
        Assunto.TEMPERATURA -> temperatura(s)
        Assunto.REDE -> rede(s)
        Assunto.NOME_DA_REDE -> rede(s).let { if (s.rede == Rede.WIFI) it.copy(fala = it.fala + " Android doesn't show me the network's name.") else it }
        Assunto.COMPUTADOR -> Resposta(if (pareado) "Yes, I'm paired with the home computer. I ask it the big questions." else "I'm not paired with a home computer yet. A grown-up can do that in Settings.")
        Assunto.ESPACO -> if (s.livreGb == null || s.totalGb == null) naoSei() else Resposta("I have ${s.livreGb} gigabytes free, out of ${s.totalGb}.")
        Assunto.VOLUME -> if (s.volume == null) naoSei() else Resposta("My volume is at ${s.volume} percent.")
        Assunto.VERSAO -> Resposta("I'm Milo version ${s.versao.replace(".", " point ")}, on Android ${s.android}.")
        Assunto.CELULAR -> Resposta("I live in a ${s.celular}, with Android ${s.android}.")
    }

    /** Everything at once, for the model to answer what was asked. */
    fun tudo(s: Sistema): String = listOf(Assunto.BATERIA, Assunto.TEMPERATURA, Assunto.NOME_DA_REDE, Assunto.ESPACO, Assunto.VOLUME, Assunto.VERSAO, Assunto.CELULAR)
        .map { it to responder(it, s, pareado = true).fala }.joinToString(" ") { (a, fala) -> if (fala == NAO_SEI) "Unknown right now: ${a.emIngles}." else fala }

    private val Assunto.emIngles get() = when (this) { Assunto.BATERIA -> "battery level"; Assunto.TEMPERATURA -> "temperature"; Assunto.NOME_DA_REDE -> "network"; Assunto.ESPACO -> "free space"; else -> "volume" }

    private const val NAO_SEI = "I can't check that right now."

    private fun naoSei() = Resposta(NAO_SEI, Tom.PREOCUPADO, soube = false)

    private fun juntar(vararg r: Resposta) = Resposta(r.joinToString(" ") { it.fala }, if (r.any { it.tom == Tom.PREOCUPADO }) Tom.PREOCUPADO else Tom.FELIZ)

    private fun bateria(s: Sistema): Resposta {
        val c = s.carga ?: return naoSei()
        return when {
            s.perdendoCarga -> Resposta("My battery is at $c percent. I'm plugged in, but still losing charge. I may need a stronger charger.", Tom.PREOCUPADO)
            c >= 100 && s.ligado -> Resposta("My battery is full, and I'm plugged in.", Tom.FELIZ)
            s.ligado -> Resposta("My battery is at $c percent, and I'm plugged in.", Tom.FELIZ)
            c <= 20 -> Resposta("My battery is at $c percent, and I'm not plugged in. Can someone charge me, please?", Tom.PREOCUPADO)
            else -> Resposta("My battery is at $c percent, and I'm not plugged in.")
        }
    }

    private fun temperatura(s: Sistema): Resposta {
        val t = s.temperatura ?: return naoSei()
        val g = Math.round(t)
        // The same limits as the heat care: 39 and 43 degrees.
        return if (t >= 39f) Resposta("My battery is $g degrees. That's a little hot. I could use some fresh air.", Tom.PREOCUPADO) else Resposta("My battery is $g degrees. I feel just fine.", Tom.FELIZ)
    }

    private fun rede(s: Sistema): Resposta {
        val forca = when { s.sinal == null -> ""; s.sinal >= -60 -> " with a strong signal"; s.sinal >= -72 -> " with a good signal"; else -> " with a weak signal" }
        val onde = when (s.rede) {
            null -> return naoSei()
            Rede.NENHUMA -> return Resposta("I'm not connected to any network right now.", Tom.PREOCUPADO)
            Rede.WIFI -> "I'm on Wi-Fi$forca"
            Rede.CELULAR -> "I'm on mobile data, not Wi-Fi"
            Rede.OUTRA -> "I'm connected to a network"
        }
        return if (s.internet) Resposta("$onde, and the internet is working.", Tom.FELIZ) else Resposta("$onde, but the internet isn't working.", Tom.PREOCUPADO)
    }
}

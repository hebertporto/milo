package br.casa.robo.conversa

/** Compares what was said with what is written. "I paid the electric bill" finds "pay the electric bill". */
internal object Palavras {
    /** How many words of [escrito] appear in [dito]. */
    fun emComum(dito: String, escrito: String): Int {
        val p = palavras(dito)
        return palavras(escrito).count { a -> p.any { b -> parecidas(a, b) } }
    }

    /** How many words of [escrito] nobody said. Zero: the full name was said. */
    fun faltam(dito: String, escrito: String): Int = palavras(escrito).size - emComum(dito, escrito)

    /** The words that say what it is about: "take the trash out" is about "trash". "Have", "we" and "check" are in any conversation. */
    private fun assunto(s: String) = palavras(s).filterNot { it in COMUNS || (IRREGULARES[it] ?: it) in COMUNS }

    /** Really is about [escrito]: the whole subject, or at least two words of it. */
    fun falaDe(dito: String, escrito: String): Boolean {
        val a = assunto(escrito); val p = palavras(dito)
        val ditas = a.count { x -> p.any { parecidas(x, it) } }
        return ditas > 0 && (ditas == a.size || ditas >= 2)
    }

    /** What was said and is not in [escritos]. */
    fun resto(dito: String, escritos: List<String>): String = palavras(dito).filter { a -> escritos.none { e -> palavras(e).any { parecidas(a, it) } } }.joinToString(" ")

    /** The words of [dito] that are in [escrito]. */
    fun ditas(dito: String, escrito: String): Set<String> = palavras(escrito).let { e -> palavras(dito).filter { a -> e.any { parecidas(a, it) } }.toSet() }

    private fun palavras(s: String) = s.simples().split(Regex("[^\\p{L}\\d]+")).filter { it.isNotEmpty() && it !in VAZIAS }.toSet()

    /** Singular and plural, and regular verbs: "wash" and "washed". */
    private fun parecidas(a: String, b: String): Boolean {
        val curta = minOf(a, b, compareBy { it.length }); val longa = if (curta === a) b else a
        return a == b || (curta.length >= 3 && longa.length - curta.length <= 3 && longa.startsWith(curta)) || (IRREGULARES[a] ?: a) == (IRREGULARES[b] ?: b)
    }

    private val VAZIAS = "the a an my our your i me to for of on at in it and with some that this one is did done task reminder from up out".split(" ").toSet()
    private val COMUNS = ("we you he she they us them him her his its am are was were be been do does have has had having can could will would should must may might let lets if not no yes so but or as by about there here " +
        "what when where which who why how take make get go put come give keep need want use check see look find know think say tell ask talk remember start stop finish time day today tomorrow now then again already yet all any more thing things ready sure").split(" ").toSet()
    private val IRREGULARES = mapOf(
        "paid" to "pay", "bought" to "buy", "fed" to "feed", "took" to "take", "taken" to "take", "made" to "make", "sent" to "send", "wrote" to "write",
        "swept" to "sweep", "gave" to "give", "ate" to "eat", "drank" to "drink", "went" to "go", "brought" to "bring", "cleaned" to "clean", "got" to "get",
    )
}

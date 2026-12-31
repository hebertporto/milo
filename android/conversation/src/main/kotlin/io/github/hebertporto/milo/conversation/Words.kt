package io.github.hebertporto.milo.conversation

/** Compares what was said with what is written. "I paid the electric bill" finds "pay the electric bill". */
internal object Words {
    /** How many words of [written] appear in [spoken]. */
    fun inCommon(spoken: String, written: String): Int {
        val p = words(spoken)
        return words(written).count { a -> p.any { b -> similar(a, b) } }
    }

    /** How many words of [written] nobody said. Zero: the full name was said. */
    fun missing(spoken: String, written: String): Int = words(written).size - inCommon(spoken, written)

    /** The words that say what it is about: "take the trash out" is about "trash". "Have", "we" and "check" are in any conversation. */
    private fun topic(s: String) = words(s).filterNot { it in COMMON || (IRREGULAR[it] ?: it) in COMMON }

    /** Really is about [written]: the whole subject, or at least two words of it. */
    fun lineOf(spoken: String, written: String): Boolean {
        val a = topic(written); val p = words(spoken)
        val spokenLines = a.count { x -> p.any { similar(x, it) } }
        return spokenLines > 0 && (spokenLines == a.size || spokenLines >= 2)
    }

    /** What was said and is not in [writtenOnes]. */
    fun rest(spoken: String, writtenOnes: List<String>): String = words(spoken).filter { a -> writtenOnes.none { e -> words(e).any { similar(a, it) } } }.joinToString(" ")

    /** The words of [spoken] that are in [written]. */
    fun spokenLines(spoken: String, written: String): Set<String> = words(written).let { e -> words(spoken).filter { a -> e.any { similar(a, it) } }.toSet() }

    private fun words(s: String) = s.simple().split(Regex("[^\\p{L}\\d]+")).filter { it.isNotEmpty() && it !in EMPTY }.toSet()

    /** Singular and plural, and regular verbs: "wash" and "washed". */
    private fun similar(a: String, b: String): Boolean {
        val short = minOf(a, b, compareBy { it.length }); val long = if (short === a) b else a
        return a == b || (short.length >= 3 && long.length - short.length <= 3 && long.startsWith(short)) || (IRREGULAR[a] ?: a) == (IRREGULAR[b] ?: b)
    }

    private val EMPTY = "the a an my our your i me to for of on at in it and with some that this one is did done task reminder from up out".split(" ").toSet()
    private val COMMON = ("we you he she they us them him her his its am are was were be been do does have has had having can could will would should must may might let lets if not no yes so but or as by about there here " +
        "what when where which who why how take make get go put come give keep need want use check see look find know think say tell ask talk remember start stop finish time day today tomorrow now then again already yet all any more thing things ready sure").split(" ").toSet()
    private val IRREGULAR = mapOf(
        "paid" to "pay", "bought" to "buy", "fed" to "feed", "took" to "take", "taken" to "take", "made" to "make", "sent" to "send", "wrote" to "write",
        "swept" to "sweep", "gave" to "give", "ate" to "eat", "drank" to "drink", "went" to "go", "brought" to "bring", "cleaned" to "clean", "got" to "get",
    )
}

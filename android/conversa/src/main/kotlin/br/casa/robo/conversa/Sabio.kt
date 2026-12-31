package br.casa.robo.conversa

/** What the home computer answered. [sabe] is false when it did not find, did not understand or must not answer. */
data class Achado(val fala: String, val sabe: Boolean, val motivo: String = "", /** This exchange's number in the computer's memory. */ val turno: String = "") {
    companion object {
        /** The subject needs an adult: medicine, danger. */
        const val DELICADO = "delicado"
        const val NAO_ENTENDEU = "não entendeu"
    }
}

/** An earlier exchange in the same conversation, to understand "and how big was it?". */
data class Troca(val pergunta: String, val fala: String)

/** What a tool did. [pronto]: the text is already the line, and the model must not retell it. */
data class Feito(val texto: String, val pronto: Boolean, val sabe: Boolean = true)

/** The tools only the phone can use. The model asks; the phone checks and runs them. */
interface Mao {
    /** Each one's description, in JSON, in MCP's shape. */
    val ferramentas: String
    fun usar(nome: String, args: Map<String, Any?>): Feito
    /** There is someone unknown in view: the computer does not tell earlier conversations. */
    val comEstranho: Boolean get() = false
    /** The sentence came over the cable: the computer logs it, but does not mix it with the family's memory. */
    val emTeste: Boolean get() = false
    /** He woke to something like "Hey Milo", and the words may come from other people's conversation. */
    val talvezEngano: Boolean get() = false
    /** What else the recognizer thought the sentence could be. */
    val outrasVersoes: List<String> get() = emptyList()
}

/** Whoever interprets and answers. Null: could not talk to it. */
fun interface Sabio {
    suspend fun perguntar(pergunta: String, antes: List<Troca>, mao: Mao): Achado?
    /** Milo said something else, by one of the phone's rules: the memory must keep what he really said. */
    suspend fun contou(turno: String, fala: String) = Unit
}

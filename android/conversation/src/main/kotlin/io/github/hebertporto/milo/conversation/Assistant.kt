package io.github.hebertporto.milo.conversation

/** What the home computer answered. [knows] is false when it did not find, did not understand or must not answer. */
data class Reply(val speech: String, val knows: Boolean, val reason: String = "", /** This exchange's number in the computer's memory. */ val turn: String = "") {
    companion object {
        /** The subject needs an adult: medicine, danger. */
        const val SENSITIVE = "sensitive"
        const val NOT_UNDERSTOOD = "not understood"
    }
}

/** An earlier exchange in the same conversation, to understand "and how big was it?". */
data class Exchange(val question: String, val speech: String)

/** What a tool did. [ready]: the text is already the line, and the model must not retell it. */
data class Done(val text: String, val ready: Boolean, val knows: Boolean = true)

/** The tools only the phone can use. The model asks; the phone checks and runs them. */
interface PhoneTools {
    /** Each one's description, in JSON, in MCP's shape. */
    val tools: String
    fun use(name: String, args: Map<String, Any?>): Done
    /** There is someone unknown in view: the computer does not tell earlier conversations. */
    val withStranger: Boolean get() = false
    /** The sentence came over the cable: the computer logs it, but does not mix it with the family's memory. */
    val testing: Boolean get() = false
    /** He woke to something like "Hey Milo", and the words may come from other people's conversation. */
    val maybeMistake: Boolean get() = false
    /** What else the recognizer thought the sentence could be. */
    val otherVersions: List<String> get() = emptyList()
}

/** Whoever interprets and answers. Null: could not talk to it. */
fun interface Assistant {
    suspend fun ask(question: String, before: List<Exchange>, phoneTools: PhoneTools): Reply?
    /** Milo said something else, by one of the phone's rules: the memory must keep what he really said. */
    suspend fun said(turn: String, speech: String) = Unit
}

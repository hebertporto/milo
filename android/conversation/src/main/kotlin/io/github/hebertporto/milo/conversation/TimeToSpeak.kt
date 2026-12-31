package io.github.hebertporto.milo.conversation

import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.random.Random

/** How much he starts conversations. Routine, timers and what someone asked to be reminded of do not depend on this. */
enum class Rhythm(val text: String, val explanation: String) {
    NATURAL("Natural", "Hi, by name, when someone he knows comes by. Once a day for each person."),
    QUIET("Quiet", "Only a smile, and the things you asked him to remember."),
}

/** Who the camera recognizes now. */
data class Seen(val id: String, val name: String, val adult: Boolean)

/** What he does on seeing someone. The [reason] goes into the log, without a name. */
sealed interface Gesture {
    val reason: String
    data class Speak(val answer: Answer, override val reason: String) : Gesture
    /** Smiles and follows with his eyes, without voice. */
    data class Look(override val reason: String) : Gesture
}

/**
 * Decides between speaking, only looking and staying quiet on seeing someone: first something pending for the person, and along with it the hello by name, which
 * each one hears once a day. With nothing pending, after the hello he stays quiet. Whoever he does not recognize hears nothing. The routine, timers and sleep are decided before, outside here.
 */
class TimeToSpeak(
    var rhythm: Rhythm = Rhythm.NATURAL,
    private val luck: Random = Random.Default,
    /** When each person got the day's hello, so an update or an app restart does not repeat it. Only the person's number and the time. */
    private val storage: Store? = null,
    /** What to remind this person, in front of the others, or nothing. The answer counts as said, with the hello included if it is the day's first. */
    private val remember: (Seen, others: List<Seen>, withStranger: Boolean, withHello: Boolean) -> Answer? = { _, _, _, _ -> null },
) {
    private class Profile(var since: Long, var seenAt: Long) {
        /** On this visit he already spoke, or already decided only to smile. */
        var spoke = false; var smiled = false
    }
    private val profiles = HashMap<String, Profile>()
    private val hellos = HashMap<String, LocalDateTime>().apply {
        storage?.read()?.forEach { l -> runCatching { put(l.substringBefore('\t'), LocalDateTime.parse(l.substringAfter('\t'))) } }
    }

    /**
     * Call always, even with nobody and even during a conversation, so he knows who is still there.
     * @param withStranger there is a face he does not know: nothing personal aloud.
     * @param canSpeak if true, the answer counts as said.
     */
    fun see(present: List<Seen>, withStranger: Boolean, nowMs: Long, moment: LocalDateTime, canSpeak: Boolean = true): Gesture? {
        for (p in present) {
            val f = profiles.getOrPut(p.id) { Profile(nowMs, nowMs) }
            val outside = nowMs - f.seenAt
            if (outside >= VISIT_MS) { f.spoke = false; f.smiled = false }
            if (outside >= VANISHED_MS) f.since = nowMs
            f.seenAt = nowMs
        }
        if (!canSpeak) return null
        val here = present.filter { p -> profile(p).run { seenAt - since } >= ARRIVED_MS }
        if (here.isEmpty()) return null

        for (p in here) remember(p, present - p, withStranger, !heardHello(p.id, moment))?.let { r ->
            hasSpoken(listOf(p.id)); greet(p.id, moment)
            return Gesture.Speak(r, "spoke: something pending")
        }
        // The hello is for those arriving: whoever already talked to him on this visit does not get one in the middle of it.
        val arrived = here.filter { !profile(it).spoke && !profile(it).smiled }.ifEmpty { return null }
        val newItems = if (rhythm == Rhythm.QUIET) emptyList() else arrived.filterNot { heardHello(it.id, moment) }
        if (newItems.isEmpty()) {
            arrived.forEach { profile(it).smiled = true }
            return Gesture.Look("only looked")
        }
        hasSpoken(newItems.map { it.id })
        newItems.forEach { greet(it.id, moment) }
        return Gesture.Speak(Answer(hello(newItems, moment.toLocalTime()), Tone.HAPPY, resume = false), "spoke: hello")
    }

    /** He already spoke in front of these people for another reason, such as the routine or a conversation: no hello on this visit. Does not use up the day's hello. */
    fun hasSpoken(ids: Collection<String>) = ids.forEach { profiles[it]?.spoke = true }

    /** Uses up this person's hello of the day. True if they had not heard it yet. */
    fun greet(id: String, moment: LocalDateTime): Boolean {
        if (heardHello(id, moment)) return false
        hellos[id] = moment
        storage?.persist(hellos.filterValues { it > moment.minusDays(1) }.map { (i, d) -> "$i\t$d" })
        return true
    }

    private fun heardHello(id: String, moment: LocalDateTime) = hellos[id]?.let { day(it) == day(moment) } == true
    /** Someone passing through the kitchen at half past midnight is still in the previous day. */
    private fun day(d: LocalDateTime) = d.minusHours(DAY_STARTS).toLocalDate()

    /** Everyone counts as just arriving. The day's hello stays used up. */
    fun forget() = profiles.clear()

    private fun profile(p: Seen) = profiles.getValue(p.id)

    private fun hello(who: List<Seen>, h: LocalTime): String {
        val name = Phrases.list(who.map { it.name })
        return listOf("${Phrases.greeting(h)}, $name!", "Hi, $name!", "Hey, $name!", "Hello, $name!").random(luck)
    }

    companion object {
        /** Recognized for a moment: can already hear something that matters. People entering a room usually take it well. */
        const val ARRIVED_MS = 1_000L
        /** Gaps shorter than this are just the camera losing the face for an instant. */
        const val VANISHED_MS = 2_500L
        /** Away for less than this, it is the same visit. */
        const val VISIT_MS = 2 * 60_000L
        /** The time the day's hello comes back. */
        const val DAY_STARTS = 4L
    }
}

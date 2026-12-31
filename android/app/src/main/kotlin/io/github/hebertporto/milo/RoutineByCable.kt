package io.github.hebertporto.milo

import android.util.Base64
import io.github.hebertporto.milo.conversation.RoutineStep
import io.github.hebertporto.milo.conversation.Routine
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/**
 * Reads a routine written in JSON, plain or in base64, which avoids fighting adb's quotes. With the "id" of an existing one, changes only the given fields.
 *
 * {"person": "Leo", "steps": ["Eat breakfast", "!Feed the fish"], "start": "06:40", "leave": "07:20", "call_at": null, "days": "12345", "only_on": "2027-01-12"}
 *
 * "!" marks a step to check. "leave", "call_at" and "only_on" accept null. An error changes nothing and says what was missing.
 */
internal fun readCableRoutine(text: String, existing: List<Routine>, people: List<Pair<String, String>>): Routine {
    val j = JSONObject(text.trim().let { if (it.startsWith("{")) it else String(Base64.decode(it, Base64.DEFAULT)) })
    val leftover = j.keys().asSequence().toSet() - FIELDS
    require(leftover.isEmpty()) { "unknown field: ${leftover.joinToString()}" }
    val id = j.optString("id")
    val base = if (id.isEmpty()) null else requireNotNull(existing.find { it.id == id }) { "there is no routine with this id" }
    fun <T> field(n: String, before: T, read: (String) -> T): T = if (j.has(n) && !j.isNull(n)) read(j.getString(n)) else before
    fun <T : Any> optional(n: String, before: T?, read: (String) -> T): T? = if (j.has(n) && j.isNull(n)) null else field(n, before, read)

    val owner = field("person", base?.person to base?.name) { n -> requireNotNull(people.find { it.second.equals(n.trim(), true) }) { "nobody enrolled with this name" } }
    val updated = Routine(
        person = owner.first, name = requireNotNull(owner.second) { "the person is missing" },
        steps = (j.opt("steps") as? JSONArray)?.let { l -> (0 until l.length()).map { l.getString(it).trim() }.map { RoutineStep(it.removePrefix("!").trim(), it.startsWith("!")) } } ?: base?.steps.orEmpty(),
        days = field("days", base?.days ?: (1..5).map(DayOfWeek::of).toSet()) { d -> d.map { DayOfWeek.of(it.digitToInt()) }.toSet() },
        starts = field("start", base?.starts ?: LocalTime.of(6, 40), LocalTime::parse),
        exits = optional("leave", base?.exits, LocalTime::parse), calls = optional("call_at", base?.calls, LocalTime::parse), onlyOn = optional("only_on", base?.onlyOn, LocalDate::parse),
    ).let { if (base == null) it else it.copy(id = base.id) }
    require(updated.steps.isNotEmpty() && updated.steps.all { it.text.length in 1..80 && '\n' !in it.text }) { "each routine needs steps, from 1 to 80 letters" }
    // Each step's answer is stored under its text.
    require(updated.steps.distinctBy { it.text }.size == updated.steps.size) { "there are repeated steps" }
    require(updated.days.isNotEmpty() || updated.onlyOn != null) { "the day is missing" }
    require(updated.exits == null || updated.exits!! > updated.starts) { "the time to leave comes after the start" }
    require(updated.calls == null || updated.calls!! >= updated.starts && (updated.exits == null || updated.calls!! < updated.exits!!)) { "the time to call is between the start and leaving" }
    return updated
}

private val FIELDS = setOf("id", "person", "steps", "start", "leave", "call_at", "days", "only_on")

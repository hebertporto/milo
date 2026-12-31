package io.github.hebertporto.milo

import android.util.AtomicFile
import io.github.hebertporto.milo.conversation.Calendar
import io.github.hebertporto.milo.conversation.Arranged
import io.github.hebertporto.milo.conversation.Later
import io.github.hebertporto.milo.conversation.HomeDay
import io.github.hebertporto.milo.conversation.Fact
import io.github.hebertporto.milo.conversation.DayOff
import io.github.hebertporto.milo.conversation.Limits
import io.github.hebertporto.milo.conversation.Resident
import io.github.hebertporto.milo.conversation.Known
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId

/** Takes what happened to the Mac mini and brings the calendar back. Keeps a copy, and without a network the day goes on with it. */
class DayMail(private val home: HomeClient, private val day: HomeDay, file: File, private val log: (String) -> Unit = {}) {
    private val copy = AtomicFile(file)
    private val turn = Mutex()
    private var stored = ""
    private var version = ""

    init {
        try { stored = copy.readFully().decodeToString(); readCalendar(JSONObject(stored))?.let(day::open) } catch (_: IOException) { } catch (_: JSONException) { log("the calendar copy did not open") }
    }

    /** True if the calendar arrived. */
    suspend fun exchange(now: () -> LocalDateTime = LocalDateTime::now): Boolean = turn.withLock {
        while (true) {
            val f = day.toSend().ifEmpty { null } ?: break
            when (home.count(f.inJson())) {
                200 -> day.sent(f.map { it.id })
                // A fact the Mac mini refuses cannot hold up the others forever.
                400 -> for (one in f) when (home.count(listOf(one).inJson())) { 200 -> Unit; 400 -> log("fact refused by the Mac mini: ${one.what}"); else -> return false }.also { day.sent(listOf(one.id)) }
                else -> return false
            }
        }
        val r = home.calendar() ?: return false
        val a = readCalendar(r) ?: return false.also { log("calendar I did not understand") }
        val today = try { LocalDate.parse(r.optString("today")) } catch (_: DateTimeException) { return false }
        day.receive(a, today, readKnown(r), now())
        version = r.optString("version").filter(Char::isLetterOrDigit)
        val updated = JSONObject().apply { for (k in listOf("people", "tasks", "off", "rules")) put(k, r.opt(k)) }.toString()
        if (updated != stored) {
            stored = updated
            log("new calendar: ${a.tasks.size} tasks")
            withContext(Dispatchers.IO) { try { copy.startWrite().let { s -> s.write(updated.toByteArray()); copy.finishWrite(s) } } catch (e: IOException) { log("calendar not saved: ${e.javaClass.simpleName}") } }
        }
        true
    }

    /** Waits for a change on the site. True: there is something to fetch. Null: cannot wait right now. */
    suspend fun waitFor(): Boolean? = if (version.isEmpty()) null else home.waitForNews(version)

    private fun List<Fact>.inJson() = JSONObject().put("events", JSONArray(map {
        JSONObject().put("id", it.id).put("at", it.moment).put("date", it.day.toString()).put("task", it.task).put("who", it.who).put("what", it.what).put("by", it.by).put("note", it.note)
    }))

    companion object {
        private fun JSONArray?.objects() = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)
        private fun clockTime(s: String) = s.ifEmpty { null }?.let(LocalTime::parse)

        /** An odd task is left out, without taking the others with it. Null: not a calendar. */
        fun readCalendar(r: JSONObject): Calendar? {
            if (r.optJSONArray("tasks") == null || r.optJSONArray("people") == null) return null
            return Calendar(
                r.optJSONArray("people").objects().map { Resident(it.optString("id"), it.optString("name"), it.optString("color"), it.optString("role") != "child") },
                r.optJSONArray("tasks").objects().mapNotNull { runCatching { readTask(it) }.getOrNull() },
                r.optJSONArray("off").objects().mapNotNull { runCatching { DayOff(LocalDate.parse(it.getString("from")), LocalDate.parse(it.getString("back"))) }.getOrNull() },
                r.optJSONObject("rules")?.let { l -> runCatching { Limits(l.getInt("calls"), l.getLong("gap"), l.getInt("nudges"), LocalTime.parse(l.getString("sleepFrom")), LocalTime.parse(l.getString("sleepUntil"))) }.getOrNull() } ?: Limits(),
            )
        }

        private fun readTask(t: JSONObject): Arranged {
            val days = t.optJSONArray("days")
            return Arranged(
                t.getString("id"), t.getString("who"), t.getString("title"), t.getString("say"), clockTime(t.optString("time")), clockTime(t.optString("until")),
                (0 until (days?.length() ?: 0)).map { DayOfWeek.of(days!!.getInt(it).let { d -> if (d == 0) 7 else d }) }.toSet(), t.optString("date").ifEmpty { null }?.let(LocalDate::parse),
                when (t.optString("late")) { "ask" -> Later.JUST_SAYS; "no" -> Later.FORGETS; else -> Later.REMEMBERS },
                t.optBoolean("tell"), t.optBoolean("skip"), t.optBoolean("wake"), t.optString("changed").ifEmpty { null }?.let(Instant::parse),
            )
        }

        private fun readKnown(r: JSONObject): Map<String, Known> = r.optJSONArray("turns").objects().mapNotNull { v ->
            runCatching {
                val c = v.optJSONArray("calls")
                v.getString("task") to Known((0 until (c?.length() ?: 0)).map { LocalTime.parse(c!!.getString(it)) }, v.optString("doneAt").ifEmpty { null }?.let { OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime() })
            }.getOrNull()
        }.toMap()
    }
}

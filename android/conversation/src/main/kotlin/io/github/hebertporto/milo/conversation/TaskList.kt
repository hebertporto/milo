package io.github.hebertporto.milo.conversation

import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID

/** Where the list is stored. Today it is a file on the phone; another store can plug in here. */
interface Store {
    fun read(): List<String>
    fun persist(lines: List<String>)
}

class FileStore(private val file: File) : Store {
    override fun read(): List<String> = if (file.exists()) file.readLines().filter { it.isNotBlank() } else emptyList()

    /** Writes alongside and swaps in one go: if the power fails midway, the previous list stays whole. */
    override fun persist(lines: List<String>) {
        file.absoluteFile.parentFile?.mkdirs()
        val newOne = File(file.path + ".new")
        newOne.outputStream().use { s -> s.write(lines.joinToString("\n", postfix = "\n").toByteArray()); s.fd.sync() }
        Files.move(newOne.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

/** The home's list. Nothing is erased: completing and canceling only mark the time. */
class TaskList(private val storage: Store) {
    /** Lines this version does not understand go back into the file as they were. */
    private val unknown = mutableListOf<String>()
    private var tasks: List<Task> = storage.read().mapNotNull { l -> read(l) ?: null.also { unknown += l } }
    private var saved = tasks
    private val earlier = ArrayDeque<List<Task>>()

    val openTasks get() = tasks.filter { it.opened }.sortedWith(ORDER)
    fun completedSince(start: LocalDateTime) =
        tasks.filter { it.kind == Kind.TASK && it.completedAt != null && it.canceledAt == null && it.completedAt >= start }.sortedBy { it.completedAt }

    fun create(text: String, toward: String?, moment: When, kind: Kind, now: LocalDateTime): Task {
        val t = Task(UUID.randomUUID().toString(), text, now, toward, moment, kind)
        change(tasks + t)
        return t
    }

    fun reschedule(id: String, moment: When) = change(tasks.map { if (it.id == id) it.copy(moment = moment, notified = false) else it })

    fun buy(items: List<String>, now: LocalDateTime) = change(tasks + items.map { Task(UUID.randomUUID().toString(), it, now, kind = Kind.PURCHASE) })

    fun complete(ids: Collection<String>, now: LocalDateTime) = change(ids.fold(tasks) { l, id -> afterComplete(l, id, now) })

    fun complete(id: String, now: LocalDateTime) = change(afterComplete(tasks, id, now))

    fun cancel(id: String, now: LocalDateTime) = change(tasks.map { if (it.id == id) it.copy(canceledAt = now) else it })

    fun undo(): Boolean {
        tasks = earlier.removeLastOrNull() ?: return false
        persist()
        return true
    }

    /** The ones whose time has come and were not announced yet. They leave already marked, so the notice does not repeat. */
    fun removeNotices(now: LocalDateTime): List<Task> {
        val reached = tasks.map { reach(it, now) }
        val onTime = reached.filter { it.opened && !it.notified && it.moment.clockTime != null && it.overdue(now.plusNanos(1)) }
        if (onTime.isEmpty()) {
            if (reached != tasks) { tasks = reached; persist() }
            return emptyList()
        }
        var additions = reached.map { t -> if (onTime.any { it.id == t.id }) t.copy(notified = true) else t }
        onTime.filter { it.kind != Kind.TASK }.forEach { additions = afterComplete(additions, it.id, now) }
        // Not part of undo: announcing is not a change anyone asked for.
        tasks = additions
        persist()
        return onTime.filter { it.moment.date!!.atTime(it.moment.clockTime) > now.minusMinutes(NOTICE_VALID_MINUTES) }
    }

    /** A repeating task that fell behind jumps to its most recent turn, instead of piling up. */
    private fun reach(t: Task, now: LocalDateTime): Task {
        val r = t.moment.recurrence
        var date = t.moment.date
        if (!t.opened || r == null || date == null) return t
        val clockTime = t.moment.clockTime ?: LocalTime.MIN
        while (true) { val p = r.nextDate(date!!); if (p.atTime(clockTime) <= now) date = p else break }
        return if (date == t.moment.date) t else t.copy(moment = t.moment.copy(date = date), notified = false)
    }

    private fun afterComplete(list: List<Task>, id: String, now: LocalDateTime) = list.flatMap { t ->
        val r = t.moment.recurrence
        when {
            t.id != id -> listOf(t)
            r == null -> listOf(t.copy(completedAt = now))
            // The record of what was done stays, and the task moves on to the next time.
            else -> {
                var date = r.nextDate(t.moment.date ?: now.toLocalDate())
                while (date.atTime(t.moment.clockTime ?: LocalTime.MAX) <= now) date = r.nextDate(date)
                listOf(t.copy(id = UUID.randomUUID().toString(), completedAt = now), t.copy(moment = t.moment.copy(date = date), notified = false))
            }
        }
    }

    private fun change(additions: List<Task>) {
        val before = tasks
        tasks = additions
        // Without saving, nothing changed: whoever asked needs to know.
        try { persist() } catch (e: java.io.IOException) { tasks = before; saved = before; throw e }
        earlier.addLast(before)
        if (earlier.size > 20) earlier.removeFirst()
    }

    private fun persist() {
        val old = saved.associateBy { it.id }
        val instant = Instant.now()
        tasks = tasks.map { if (old[it.id] == it) it else it.copy(changedAt = instant) }
        saved = tasks
        storage.persist(unknown + tasks.map(::write))
    }

    companion object {
        const val NOTICE_VALID_MINUTES = 60L
        private const val VERSION = "2"
        private val ORDER = compareBy<Task>({ it.moment.date ?: LocalDate.MAX }, { it.moment.clockTime ?: LocalTime.MAX }, { it.createdAt })

        internal fun write(t: Task) = listOf(
            VERSION, t.id, t.text, t.toward, t.createdAt, t.moment.date, t.moment.clockTime,
            when (val r = t.moment.recurrence) {
                null -> null
                Recurrence.Daily -> "D"
                is Recurrence.Weekly -> "S${r.day.value}"
                is Recurrence.Monthly -> "M${r.day}"
            },
            t.kind, t.completedAt, t.canceledAt, t.notified, t.changedAt,
        ).joinToString("\t") { URLEncoder.encode(it?.toString().orEmpty(), "UTF-8") }

        internal fun read(line: String): Task? = runCatching {
            val c = line.split("\t").map { URLDecoder.decode(it, "UTF-8").ifEmpty { null } }
            // Version 1, from 0.5 and 0.6, did not have the time of the change.
            require((c.size == 12 && c[0] == "1") || (c.size == 13 && c[0] == VERSION))
            Task(
                id = c[1]!!, text = c[2]!!, toward = c[3], createdAt = LocalDateTime.parse(c[4]),
                moment = When(c[5]?.let(LocalDate::parse), c[6]?.let(LocalTime::parse), c[7]?.let(::readRecurrence)),
                kind = Kind.valueOf(c[8]!!), completedAt = c[9]?.let(LocalDateTime::parse), canceledAt = c[10]?.let(LocalDateTime::parse),
                notified = c[11].toBoolean(), changedAt = c.getOrNull(12)?.let(Instant::parse),
            )
        }.getOrNull()

        private fun readRecurrence(s: String): Recurrence = when (s[0]) {
            'D' -> Recurrence.Daily
            'S' -> Recurrence.Weekly(DayOfWeek.of(s.drop(1).toInt()))
            'M' -> Recurrence.Monthly(s.drop(1).toInt())
            else -> error("Unknown recurrence: $s")
        }
    }
}

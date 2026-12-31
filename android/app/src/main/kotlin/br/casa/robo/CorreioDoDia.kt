package br.casa.robo

import android.util.AtomicFile
import br.casa.robo.conversa.Agenda
import br.casa.robo.conversa.Combinado
import br.casa.robo.conversa.Depois
import br.casa.robo.conversa.DiaDaCasa
import br.casa.robo.conversa.Fato
import br.casa.robo.conversa.Folga
import br.casa.robo.conversa.Limites
import br.casa.robo.conversa.Morador
import br.casa.robo.conversa.Sabido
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
class CorreioDoDia(private val casa: CasaNaRede, private val dia: DiaDaCasa, arquivo: File, private val registrar: (String) -> Unit = {}) {
    private val copia = AtomicFile(arquivo)
    private val vez = Mutex()
    private var guardada = ""
    private var versao = ""

    init {
        try { guardada = copia.readFully().decodeToString(); lerAgenda(JSONObject(guardada))?.let(dia::abrir) } catch (_: IOException) { } catch (_: JSONException) { registrar("a cópia do calendário não abriu") }
    }

    /** True if the calendar arrived. */
    suspend fun trocar(agora: () -> LocalDateTime = LocalDateTime::now): Boolean = vez.withLock {
        while (true) {
            val f = dia.paraEnviar().ifEmpty { null } ?: break
            when (casa.contar(f.emJson())) {
                200 -> dia.enviados(f.map { it.id })
                // A fact the Mac mini refuses cannot hold up the others forever.
                400 -> for (um in f) when (casa.contar(listOf(um).emJson())) { 200 -> Unit; 400 -> registrar("fato recusado pelo Mac Mini: ${um.oQue}"); else -> return false }.also { dia.enviados(listOf(um.id)) }
                else -> return false
            }
        }
        val r = casa.agenda() ?: return false
        val a = lerAgenda(r) ?: return false.also { registrar("calendário que não entendi") }
        val hoje = try { LocalDate.parse(r.optString("today")) } catch (_: DateTimeException) { return false }
        dia.receber(a, hoje, lerSabidos(r), agora())
        versao = r.optString("version").filter(Char::isLetterOrDigit)
        val nova = JSONObject().apply { for (k in listOf("people", "tasks", "off", "rules")) put(k, r.opt(k)) }.toString()
        if (nova != guardada) {
            guardada = nova
            registrar("calendário novo: ${a.tarefas.size} tarefas")
            withContext(Dispatchers.IO) { try { copia.startWrite().let { s -> s.write(nova.toByteArray()); copia.finishWrite(s) } } catch (e: IOException) { registrar("calendário não gravado: ${e.javaClass.simpleName}") } }
        }
        true
    }

    /** Waits for a change on the site. True: there is something to fetch. Null: cannot wait right now. */
    suspend fun esperar(): Boolean? = if (versao.isEmpty()) null else casa.esperarNovidade(versao)

    private fun List<Fato>.emJson() = JSONObject().put("events", JSONArray(map {
        JSONObject().put("id", it.id).put("at", it.quando).put("date", it.dia.toString()).put("task", it.tarefa).put("who", it.quem).put("what", it.oQue).put("by", it.por).put("note", it.nota)
    }))

    companion object {
        private fun JSONArray?.objetos() = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)
        private fun hora(s: String) = s.ifEmpty { null }?.let(LocalTime::parse)

        /** An odd task is left out, without taking the others with it. Null: not a calendar. */
        fun lerAgenda(r: JSONObject): Agenda? {
            if (r.optJSONArray("tasks") == null || r.optJSONArray("people") == null) return null
            return Agenda(
                r.optJSONArray("people").objetos().map { Morador(it.optString("id"), it.optString("name"), it.optString("color"), it.optString("role") != "child") },
                r.optJSONArray("tasks").objetos().mapNotNull { runCatching { lerTarefa(it) }.getOrNull() },
                r.optJSONArray("off").objetos().mapNotNull { runCatching { Folga(LocalDate.parse(it.getString("from")), LocalDate.parse(it.getString("back"))) }.getOrNull() },
                r.optJSONObject("rules")?.let { l -> runCatching { Limites(l.getInt("calls"), l.getLong("gap"), l.getInt("nudges"), LocalTime.parse(l.getString("sleepFrom")), LocalTime.parse(l.getString("sleepUntil"))) }.getOrNull() } ?: Limites(),
            )
        }

        private fun lerTarefa(t: JSONObject): Combinado {
            val dias = t.optJSONArray("days")
            return Combinado(
                t.getString("id"), t.getString("who"), t.getString("title"), t.getString("say"), hora(t.optString("time")), hora(t.optString("until")),
                (0 until (dias?.length() ?: 0)).map { DayOfWeek.of(dias!!.getInt(it).let { d -> if (d == 0) 7 else d }) }.toSet(), t.optString("date").ifEmpty { null }?.let(LocalDate::parse),
                when (t.optString("late")) { "ask" -> Depois.SO_DIZ; "no" -> Depois.ESQUECE; else -> Depois.LEMBRA },
                t.optBoolean("tell"), t.optBoolean("skip"), t.optBoolean("wake"), t.optString("changed").ifEmpty { null }?.let(Instant::parse),
            )
        }

        private fun lerSabidos(r: JSONObject): Map<String, Sabido> = r.optJSONArray("turns").objetos().mapNotNull { v ->
            runCatching {
                val c = v.optJSONArray("calls")
                v.getString("task") to Sabido((0 until (c?.length() ?: 0)).map { LocalTime.parse(c!!.getString(it)) }, v.optString("doneAt").ifEmpty { null }?.let { OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime() })
            }.getOrNull()
        }.toMap()
    }
}

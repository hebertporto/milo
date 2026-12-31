package br.casa.robo

import android.util.Base64
import br.casa.robo.conversa.PassoDaRotina
import br.casa.robo.conversa.Rotina
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/**
 * Reads a routine written in JSON, plain or in base64, which avoids fighting adb's quotes. With the "id" of an existing one, changes only the given fields.
 *
 * {"pessoa": "Leo", "passos": ["Eat breakfast", "!Feed the fish"], "comeca": "06:40", "sai": "07:20", "chama": null, "dias": "12345", "so": "2027-01-12"}
 *
 * "!" marks a step to check. "sai", "chama" and "so" accept null. An error changes nothing and says what was missing.
 */
internal fun lerRotinaDoCabo(texto: String, existentes: List<Rotina>, pessoas: List<Pair<String, String>>): Rotina {
    val j = JSONObject(texto.trim().let { if (it.startsWith("{")) it else String(Base64.decode(it, Base64.DEFAULT)) })
    val sobra = j.keys().asSequence().toSet() - CAMPOS
    require(sobra.isEmpty()) { "campo desconhecido: ${sobra.joinToString()}" }
    val id = j.optString("id")
    val base = if (id.isEmpty()) null else requireNotNull(existentes.find { it.id == id }) { "não há rotina com este id" }
    fun <T> campo(n: String, antes: T, ler: (String) -> T): T = if (j.has(n) && !j.isNull(n)) ler(j.getString(n)) else antes
    fun <T : Any> opcional(n: String, antes: T?, ler: (String) -> T): T? = if (j.has(n) && j.isNull(n)) null else campo(n, antes, ler)

    val dono = campo("pessoa", base?.pessoa to base?.nome) { n -> requireNotNull(pessoas.find { it.second.equals(n.trim(), true) }) { "ninguém cadastrado com este nome" } }
    val nova = Rotina(
        pessoa = dono.first, nome = requireNotNull(dono.second) { "falta a pessoa" },
        passos = (j.opt("passos") as? JSONArray)?.let { l -> (0 until l.length()).map { l.getString(it).trim() }.map { PassoDaRotina(it.removePrefix("!").trim(), it.startsWith("!")) } } ?: base?.passos.orEmpty(),
        dias = campo("dias", base?.dias ?: (1..5).map(DayOfWeek::of).toSet()) { d -> d.map { DayOfWeek.of(it.digitToInt()) }.toSet() },
        comeca = campo("comeca", base?.comeca ?: LocalTime.of(6, 40), LocalTime::parse),
        sai = opcional("sai", base?.sai, LocalTime::parse), chama = opcional("chama", base?.chama, LocalTime::parse), so = opcional("so", base?.so, LocalDate::parse),
    ).let { if (base == null) it else it.copy(id = base.id) }
    require(nova.passos.isNotEmpty() && nova.passos.all { it.texto.length in 1..80 && '\n' !in it.texto }) { "cada rotina precisa de passos, de 1 a 80 letras" }
    // Each step's answer is stored under its text.
    require(nova.passos.distinctBy { it.texto }.size == nova.passos.size) { "há passos repetidos" }
    require(nova.dias.isNotEmpty() || nova.so != null) { "falta o dia" }
    require(nova.sai == null || nova.sai!! > nova.comeca) { "a hora de sair vem depois da de começar" }
    require(nova.chama == null || nova.chama!! >= nova.comeca && (nova.sai == null || nova.chama!! < nova.sai!!)) { "a hora de chamar fica entre começar e sair" }
    return nova
}

private val CAMPOS = setOf("id", "pessoa", "passos", "comeca", "sai", "chama", "dias", "so")

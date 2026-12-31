package br.casa.robo

import android.util.Base64
import br.casa.robo.conversa.Conversa
import br.casa.robo.conversa.Guarda
import br.casa.robo.conversa.ListaDeTarefas
import br.casa.robo.conversa.PassoDaRotina
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class RotinaPeloCaboTest {
    private val gente = listOf("p1" to "Leo", "p2" to "Bia")
    private val json = """{"pessoa":"leo","passos":["Eat breakfast","!Feed Leo's fish"],"sai":"07:20","chama":"06:50"}"""

    @Test fun `cria pelo nome, em texto ou base64, e muda so o que foi citado`() {
        val r = lerRotinaDoCabo(json, emptyList(), gente)
        assertEquals(listOf("p1", "Leo", listOf(PassoDaRotina("Eat breakfast"), PassoDaRotina("Feed Leo's fish", true)), LocalTime.of(6, 40), LocalTime.of(7, 20), 5), listOf(r.pessoa, r.nome, r.passos, r.comeca, r.sai, r.dias.size))
        assertEquals(r.copy(id = "x"), lerRotinaDoCabo(Base64.encodeToString(json.toByteArray(), Base64.DEFAULT), emptyList(), gente).copy(id = "x"))
        val m = lerRotinaDoCabo("""{"id":"${r.id}","sai":null,"so":"2027-01-12"}""", listOf(r), gente)
        assertEquals(r.copy(sai = null, so = LocalDate.of(2027, 1, 12)), m)
    }

    @Test fun `um erro nao cria nada e diz o que faltou`() {
        for (s in listOf("{}", """{"pessoa":"Zed","passos":["A"]}""", """{"pessoa":"Leo","passos":[]}""", """{"pessoa":"Leo","passos":["A","A"]}""", """{"pessoa":"Leo","passos":["A"],"sai":"06:00"}""",
            """{"pessoa":"Leo","passos":["A"],"chama":"05:00"}""", """{"pessoa":"Leo","passos":["A"],"hora":"07:00"}""", """{"id":"nada","passos":["A"]}""", """{"pessoa":"Leo","passos":["A"],"sai":"7h"}""", "%%%"))
            assertTrue(s, runCatching { lerRotinaDoCabo(s, emptyList(), gente) }.exceptionOrNull().let { it is IllegalArgumentException || it is org.json.JSONException || it is java.time.DateTimeException })
    }

    @Test fun `lembrete calado entra na lista com dia e hora, e sem data nao entra`() {
        val lista = ListaDeTarefas(object : Guarda { override fun ler() = emptyList<String>(); override fun gravar(linhas: List<String>) = Unit })
        val c = Conversa(lista, { LocalDateTime.of(2027, 1, 11, 21, 0) })
        assertEquals("take out the trash, tomorrow at 7:00 AM", c.anotarCalado("take out the trash tomorrow at 7 am"))
        assertEquals(LocalDate.of(2027, 1, 12) to LocalTime.of(7, 0), lista.abertas.single().quando.run { data to hora })
        assertNull(c.anotarCalado("take out the trash")); assertNull(c.anotarCalado(""))
        assertEquals(1, lista.abertas.size)
    }
}

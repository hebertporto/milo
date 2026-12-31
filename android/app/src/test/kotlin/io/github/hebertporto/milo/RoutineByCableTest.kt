package io.github.hebertporto.milo

import android.util.Base64
import io.github.hebertporto.milo.conversation.Conversation
import io.github.hebertporto.milo.conversation.Store
import io.github.hebertporto.milo.conversation.TaskList
import io.github.hebertporto.milo.conversation.RoutineStep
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
class RoutineByCableTest {
    private val people = listOf("p1" to "Leo", "p2" to "Zoe")
    private val json = """{"person":"leo","steps":["Eat breakfast","!Feed Leo's fish"],"leave":"07:20","call_at":"06:50"}"""

    @Test fun `creates by name, in text or base64, and changes only what was given`() {
        val r = readCableRoutine(json, emptyList(), people)
        assertEquals(listOf("p1", "Leo", listOf(RoutineStep("Eat breakfast"), RoutineStep("Feed Leo's fish", true)), LocalTime.of(6, 40), LocalTime.of(7, 20), 5), listOf(r.person, r.name, r.steps, r.starts, r.exits, r.days.size))
        assertEquals(r.copy(id = "x"), readCableRoutine(Base64.encodeToString(json.toByteArray(), Base64.DEFAULT), emptyList(), people).copy(id = "x"))
        val m = readCableRoutine("""{"id":"${r.id}","leave":null,"only_on":"2027-01-12"}""", listOf(r), people)
        assertEquals(r.copy(exits = null, onlyOn = LocalDate.of(2027, 1, 12)), m)
    }

    @Test fun `an error creates nothing and says what was missing`() {
        for (s in listOf("{}", """{"person":"Zed","steps":["A"]}""", """{"person":"Leo","steps":[]}""", """{"person":"Leo","steps":["A","A"]}""", """{"person":"Leo","steps":["A"],"leave":"06:00"}""",
            """{"person":"Leo","steps":["A"],"call_at":"05:00"}""", """{"person":"Leo","steps":["A"],"when":"07:00"}""", """{"id":"nothing","steps":["A"]}""", """{"person":"Leo","steps":["A"],"leave":"7h"}""", "%%%"))
            assertTrue(s, runCatching { readCableRoutine(s, emptyList(), people) }.exceptionOrNull().let { it is IllegalArgumentException || it is org.json.JSONException || it is java.time.DateTimeException })
    }

    @Test fun `a silent reminder joins the list with day and time, and without a date it does not`() {
        val list = TaskList(object : Store { override fun read() = emptyList<String>(); override fun persist(lines: List<String>) = Unit })
        val c = Conversation(list, { LocalDateTime.of(2027, 1, 11, 21, 0) })
        assertEquals("take out the trash, tomorrow at 7:00 AM", c.noteSilent("take out the trash tomorrow at 7 am"))
        assertEquals(LocalDate.of(2027, 1, 12) to LocalTime.of(7, 0), list.openTasks.single().moment.run { date to clockTime })
        assertNull(c.noteSilent("take out the trash")); assertNull(c.noteSilent(""))
        assertEquals(1, list.openTasks.size)
    }
}

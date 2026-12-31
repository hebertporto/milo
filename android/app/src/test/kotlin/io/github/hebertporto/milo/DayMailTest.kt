package io.github.hebertporto.milo

import io.github.hebertporto.milo.conversation.Later
import io.github.hebertporto.milo.conversation.HomeDay
import io.github.hebertporto.milo.conversation.FileStore
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DayMailTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `reads the Mac mini's calendar`() {
        val a = DayMail.readCalendar(JSONObject("""{"today":"2027-01-12","people":[{"id":"a","name":"Mia","color":"#8fb0ff","role":"child"},{"id":"all","name":"Everyone","color":"#d9e3e6","role":"adult"}],
            "tasks":[{"id":"x","who":"a","title":"Medicine","say":"it's time.","time":"07:00","until":"07:20","days":[0,1],"date":"","late":"ask","tell":true,"skip":true,"wake":false,"changed":"2026-12-29T13:35:17.123456789Z"},
            {"id":"y","who":"a","title":"Buy","say":"buy.","time":"","until":"","days":[],"date":"2027-01-14","late":"yes"},{"id":"bad","who":"a","title":"?","say":"?","time":"99:99"}],
            "off":[{"id":"f","from":"2027-02-15","back":"2027-02-16","name":"x"}],"rules":{"calls":3,"gap":5,"nudges":1,"sleepFrom":"21:00","sleepUntil":"06:00"}}"""))!!
        assertEquals(listOf("x", "y"), a.tasks.map { it.id })
        a.tasks[0].run { assertEquals(setOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY), days); assertEquals(Later.JUST_SAYS, later); assertEquals(LocalTime.of(7, 20), until); assertNotNull(changedAt); assertTrue(count && skipsDaysOff) }
        assertNull(a.tasks[1].clockTime); assertEquals(LocalDate.of(2027, 1, 14), a.tasks[1].date)
        assertEquals(3, a.limits.calls); assertEquals(LocalTime.of(21, 0), a.limits.sleeps); assertEquals(false, a.residents[0].adult)
        assertNull(DayMail.readCalendar(JSONObject("{}")))
    }

    /** The app and the real Mac program, on the same computer: MILO_PROGRAM=/tmp/home MILO_LIBRARY=/folder/with/library.db */
    @Test fun `from the site to the phone and back`() {
        val program = System.getenv("MILO_PROGRAM"); val library = System.getenv("MILO_LIBRARY")
        assumeNotNull(program, library)
        val mac = folder.newFolder("mac"); File(library).copyTo(File(mac, "library.db"))
        fun run(vararg c: String) = ProcessBuilder(program, "-data", mac.path, *c).redirectErrorStream(true).start()
        run("people", "Mia:child", "Sam").waitFor()
        val service = run("-listen", "127.0.0.1:18765", "-site", "127.0.0.1:18080", "serve")
        try {
            Thread.sleep(1500)
            val code = run("pair").inputStream.bufferedReader().readText().let { Regex("\\d{4} ?\\d{4}").find(it)!!.value }
            var cookie = ""
            fun post(filePath: String, body: String): JSONObject = (URL("http://127.0.0.1:18080/api/$filePath").openConnection(Proxy.NO_PROXY) as HttpURLConnection).run {
                requestMethod = "POST"; doOutput = true
                setRequestProperty("Content-Type", "application/json"); setRequestProperty("Cookie", cookie)
                outputStream.use { it.write(body.toByteArray()) }
                getHeaderField("Set-Cookie")?.let { cookie = it.substringBefore(';') }
                assertEquals(200, responseCode)
                JSONObject(inputStream.readBytes().decodeToString())
            }
            val mia = post("pin", """{"pin":"4821"}""").getJSONArray("people").getJSONObject(0).getString("id")
            var pairing: PairedComputer? = null
            val home = HomeClient({ pairing }, { pairing = it }, { null })
            val day = HomeDay(FileStore(File(folder.root, "day.txt")))
            val mail = DayMail(home, day, File(folder.root, "calendar.json"))
            runBlocking {
                assertEquals(Pairing.SURE, home.pair(code, "127.0.0.1:18765"))
                val today = LocalDate.now()
                // The days are simulated: the calendar is created "before" the task's time, which is in the future.
                assertTrue(mail.exchange { today.atStartOfDay() })
                val id = post("task", """{"who":"$mia","title":"Brush your teeth","say":"it's time to brush your teeth.","time":"23:50","until":"23:58","days":[0,1,2,3,4,5,6],"late":"yes","wake":true}""").getJSONArray("tasks").getJSONObject(0).getString("id")
                assertTrue(mail.exchange { today.atTime(23, 40) })
                assertEquals("Hey Mia, are you there? It's time to brush your teeth.", day.walk(today.atTime(23, 50))!!.speech)
                day.tap(id, today.atTime(23, 51))
                assertEquals(2, day.toSend().size)
                assertTrue(mail.exchange { today.atTime(23, 51) })
                assertEquals(0, day.toSend().size)
                fun turn() = post("rules", """{"calls":2,"gap":3,"nudges":2,"sleepFrom":"20:00","sleepUntil":"06:40"}""").getJSONArray("turns").getJSONObject(0)
                assertEquals("done", turn().getString("state")); assertEquals("screen", turn().getString("by")); assertEquals("23:50", turn().getJSONArray("calls").getString(0))
                // Economy on the site reaches the waiting phone, without waiting for the next round.
                assertTrue(mail.exchange { today.atTime(23, 51) })
                val waiting = async { mail.waitFor() }
                delay(500); assertTrue(waiting.isActive)
                assertFalse(post("rules", """{"calls":1,"gap":3,"nudges":2,"sleepFrom":"20:00","sleepUntil":"06:40"}""").getBoolean("miloHas"))
                assertEquals(true, withTimeout(2_000) { waiting.await() })
                assertTrue(mail.exchange { today.atTime(23, 51) })
                val button = async { mail.waitFor() }
                delay(500); assertTrue(post("push", "{}").getBoolean("miloHas"))
                assertEquals(true, withTimeout(2_000) { button.await() })
                // Unchecked on the site, it opens again on the phone.
                post("mark", """{"task":"$id","date":"$today","done":false}""")
            }
            // The saved copy opens without a network.
            val alone = HomeDay(FileStore(File(folder.root, "day.txt")))
            DayMail(home, alone, File(folder.root, "calendar.json"))
            assertEquals(1, alone.calendar!!.tasks.size)
            assertEquals(null, alone.walk(LocalDate.now().atTime(23, 52)))
        } finally { service.destroy() }
    }
}

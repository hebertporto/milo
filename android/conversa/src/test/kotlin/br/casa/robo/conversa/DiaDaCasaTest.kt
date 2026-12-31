package br.casa.robo.conversa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

/** A school-day Tuesday, watch in hand. */
class DiaDaCasaTest {
    private class NaMemoria : Guarda { var linhas = emptyList<String>(); override fun ler() = linhas; override fun gravar(linhas: List<String>) { this.linhas = linhas } }
    private val terca = LocalDate.of(2027, 1, 12)
    private val semana = DayOfWeek.entries.toSet() - setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
    private val guarda = NaMemoria()
    private fun h(s: String, d: LocalDate = terca) = d.atTime(LocalTime.parse(s))
    private fun t(id: String, quem: String, titulo: String, hora: String?, ate: String? = null, fala: String = "it's time: ${titulo.lowercase()}.", depois: Depois = Depois.LEMBRA, contar: Boolean = false, acorda: Boolean = false, data: LocalDate? = null) =
        Combinado(id, quem, titulo, fala, hora?.let(LocalTime::parse), ate?.let(LocalTime::parse), semana, data, depois, contar, pulaFolga = true, acorda = acorda)
    private val gente = listOf(Morador("a", "Ana", "#8fb0ff", false), Morador("b", "Bia", "#8be0a4", false), Morador("r", "Rui", "#ffb27a", true), Morador("all", "Everyone", "#d9e3e6", true))
    private val manha = arrayOf(
        t("cafe", "a", "Breakfast", "06:50", "07:20"), t("rem", "a", "Medicine", "07:00", "07:20", depois = Depois.SO_DIZ, contar = true),
        t("lan", "b", "Lunch box in the backpack", "07:00", "07:20", depois = Depois.ESQUECE), t("den", "a", "Brush your teeth", "07:10", "07:20"),
        t("ir", "a", "Leave for school", "07:20", "07:25", depois = Depois.ESQUECE),
    )
    private fun dia(vararg l: Combinado, limites: Limites = Limites()) = DiaDaCasa(guarda, zona = { ZoneOffset.ofHours(-5) }).apply { receber(Agenda(gente, l.toList(), limites = limites), terca, emptyMap(), h("05:00")) }
    /** Moves in 20-second steps and returns what he said, with the time. */
    private fun DiaDaCasa.ate(de: String, a: String, impedimento: String? = null, d: LocalDate = terca): List<Pair<String, String>> {
        val falas = mutableListOf<Pair<String, String>>(); var q = h(de, d)
        while (q <= h(a, d)) { andar(q, impedimento)?.let { falas += q.toLocalTime().toString() to it.fala }; q = q.plusSeconds(20) }
        return falas
    }
    private fun DiaDaCasa.oQue() = paraEnviar(1000).map { "${it.tarefa} ${it.oQue}" }

    @Test fun `chama na hora, repete uma vez e cala`() {
        val d = dia(t("x", "a", "Feed the fish", "07:30", "08:00", "it's time to feed the fish."))
        assertEquals(listOf("07:30" to "Hey Ana, are you there? It's time to feed the fish.", "07:33" to "Ana, me again. It's time to feed the fish."), d.ate("07:00", "09:00"))
        assertEquals(listOf("x called", "x called"), d.oQue())
    }

    @Test fun `a manha inteira sem resposta tem poucas falas, e cita o que ficou`() {
        val falas = dia(*manha).ate("06:40", "09:00")
        assertEquals(falas.toString(), 5, falas.count { "Ana" in it.second })
        assertEquals(falas.toString(), 6, falas.size)
        assertEquals("Ana, it's time: medicine. Still open: breakfast. Bia, it's time: lunch box in the backpack.", falas.first { it.first == "07:00" }.second)
        assertTrue(falas.none { it.first > "07:25" })
    }

    @Test fun `o botao fica cinco minutos depois do prazo, e vira um sinal no canto`() {
        val d = dia(t("x", "a", "Feed the fish", "07:30", "08:00"))
        d.ate("07:00", "08:04")
        assertEquals(listOf("Feed the fish"), d.painel(h("08:04")).botoes.map { it.titulo })
        d.ate("08:04", "08:06")
        val p = d.painel(h("08:06"))
        assertEquals(0, p.botoes.size); assertEquals(listOf(SinalDaPessoa("a", "Ana", "#8fb0ff", 1)), p.sinais)
        d.mostrar("a", h("08:10"))
        assertEquals("From 7:30", d.painel(h("08:10")).botoes.single().linha)
        assertEquals(0, d.painel(h("08:11")).botoes.size)
        assertEquals("That's everything. Great job!", d.run { mostrar("a", h("08:12")); tocar("x", h("08:12")) }!!.fala)
        assertEquals(0, d.painel(h("08:13")).sinais.size)
    }

    @Test fun `tocar completa e tocar de novo desfaz`() {
        val d = dia(t("x", "a", "Feed the fish", "07:30", "08:00"), t("y", "b", "Read", "07:30", "08:00"))
        d.ate("07:29", "07:30")
        assertEquals("Nice, Ana!", d.tocar("x", h("07:31"))!!.fala)
        assertEquals(listOf(true, false), d.painel(h("07:31")).botoes.map { it.feita })
        assertNull(d.tocar("x", h("07:31")))
        assertEquals(listOf(false, false), d.painel(h("07:31")).botoes.map { it.feita })
        d.tocar("x", h("07:32"))
        assertEquals(listOf("Read"), d.painel(h("07:33")).botoes.map { it.titulo })
        assertTrue(d.ate("07:32", "07:59").all { "Bia" in it.second && "Ana" !in it.second })
    }

    @Test fun `ate tres botoes, um de cada pessoa primeiro`() {
        val d = dia(*manha, t("lixo", "r", "Trash", "07:00", "07:30"))
        d.ate("06:40", "07:10")
        val p = d.painel(h("07:10"))
        assertEquals(listOf("Brush your teeth", "Lunch box in the backpack", "Trash"), p.botoes.map { it.titulo })
        assertEquals(2, p.mais)
    }

    @Test fun `lembra mais tarde uma vez de manha e outra a tarde, e o remedio nunca manda tomar`() {
        val d = dia(*manha)
        d.ate("06:40", "07:40")
        assertNull("quem está saindo não ouve", d.lembrar("Ana", true, false, h("07:45")))
        assertNull("nem na frente de quem não deve", d.lembrar("Ana", false, false, h("08:00")))
        assertEquals("Good morning, Ana! Don't forget, still open today: breakfast and brush your teeth. Medicine was not checked today.", d.lembrar("Ana", true, true, h("08:00"))!!.fala)
        assertNull(d.lembrar("Ana", true, false, h("08:10")))
        assertNull(d.lembrar("Ana", true, false, h("11:30")))
        assertNotNull(d.lembrar("ana", true, false, h("15:30")))
        assertNull(d.lembrar("Ana", true, false, h("19:00")))
        assertNull("Bia só tinha o que perdeu o sentido", d.lembrar("Bia", true, false, h("16:00")))
        assertEquals("Rui, Ana: medicine was not checked today.", d.lembrar("Rui", true, false, h("16:00"))!!.fala)
        assertNull("conta ao adulto uma vez só", d.lembrar("Rui", true, false, h("18:00")))
    }

    @Test fun `no dia seguinte recomeca, sem falar do que ficou`() {
        val d = dia(*manha)
        d.ate("06:40", "09:00")
        val quarta = terca.plusDays(1)
        d.andar(h("00:01", quarta))
        assertEquals(PainelDoDia(), d.painel(h("00:01", quarta)))
        assertNull(d.lembrar("Ana", true, false, h("06:45", quarta)))
        assertEquals("06:50", d.ate("06:40", "06:51", d = quarta).single().first)
    }

    @Test fun `sem hora, fala quando ve a pessoa`() {
        val d = dia(t("x", "r", "Buy poster board", null, data = terca))
        assertEquals(emptyList<Any>(), d.ate("06:00", "09:00"))
        assertEquals("Good morning, Rui! Don't forget, still open today: buy poster board.", d.lembrar("Rui", true, true, h("09:00"))!!.fala)
        assertEquals("Any time today", d.painel(h("09:00")).botoes.single().linha)
    }

    @Test fun `dormindo so chama se marcado, e o resto fica registrado`() {
        val d = dia(t("x", "a", "Swim practice", "05:30", "05:50", acorda = true), t("y", "a", "Water", "05:30", "05:50"))
        assertEquals("05:30", d.ate("05:20", "05:31").single().first)
        assertTrue(d.vale(h("05:31")))
        assertFalse(d.vale(h("05:56")))
        assertEquals("he sleeps at that time", d.paraEnviar().single { it.tarefa == "y" }.nota)
        assertEquals(h("05:30", terca.plusDays(1)), d.proximaHora(h("05:31")))
    }

    @Test fun `ocupado, chama assim que puder, ou conta por que nao chamou`() {
        val x = t("x", "a", "Feed the fish", "07:30", "07:40")
        var d = dia(x)
        assertEquals(emptyList<Any>(), d.ate("07:29", "07:34", "someone was talking with him"))
        assertEquals(listOf("07:34", "07:37"), d.ate("07:34", "07:50").map { it.first })
        guarda.linhas = emptyList(); d = dia(x)
        d.ate("07:29", "07:50", "settings were open")
        assertEquals(listOf("x mute"), d.oQue()); assertEquals("settings were open", d.paraEnviar().single().nota)
    }

    @Test fun `app fechado na hora conta depois, e reabrir nao repete a chamada`() {
        val a = Agenda(gente, listOf(t("x", "a", "Feed the fish", "07:30", "08:00")))
        val d = dia(*a.tarefas.toTypedArray())
        d.ate("07:29", "07:33")
        val e = DiaDaCasa(guarda, zona = { ZoneOffset.ofHours(-5) }).apply { abrir(a) }
        assertEquals(emptyList<Any>(), e.ate("07:33", "07:50"))
        assertEquals(2, e.paraEnviar().size)
        val quarta = terca.plusDays(1)
        e.andar(h("09:00", quarta))
        assertEquals("the app was not running", e.paraEnviar().last().nota)
    }

    @Test fun `cadastrada depois da hora comeca no proximo dia`() {
        val d = DiaDaCasa(guarda, zona = { ZoneOffset.ofHours(-5) })
        d.receber(Agenda(gente, listOf(*manha)), terca, emptyMap(), h("12:00"))
        assertEquals(emptyList<Any>(), d.ate("12:00", "13:00"))
        assertEquals(PainelDoDia(), d.painel(h("13:00"))); assertEquals(0, d.paraEnviar().size)
    }

    @Test fun `o que o site marcou vale aqui, menos o que o celular ainda nao contou`() {
        val x = t("x", "a", "Feed the fish", "07:30", "08:00"); val a = Agenda(gente, listOf(x))
        val d = dia(x)
        d.receber(a, terca, mapOf("x" to Sabido(emptyList(), h("07:00"))), h("07:01"))
        assertEquals(emptyList<Any>(), d.ate("07:29", "08:30"))
        d.receber(a, terca, mapOf("x" to Sabido(emptyList(), null)), h("07:29"))
        assertEquals(1, d.ate("07:30", "07:31").size)
        d.tocar("x", h("07:31"))
        d.receber(a, terca, mapOf("x" to Sabido(emptyList(), null)), h("07:31"))
        assertTrue("a resposta velha não desmarca", d.painel(h("07:31")).botoes.single().feita)
        d.enviados(d.paraEnviar().map { it.id })
        assertEquals(0, d.paraEnviar().size)
        d.receber(a, terca, mapOf("x" to Sabido(listOf(LocalTime.of(7, 30)), null)), h("07:32"))
        assertFalse(d.painel(h("07:32")).botoes.single().feita)
    }

    private fun conversa(d: DiaDaCasa, lista: ListaDeTarefas, agora: () -> LocalDateTime) = Conversa(lista, agora = agora, dia = d)

    @Test fun `done por voz completa a tarefa da chamada`() {
        var agora = h("07:30")
        val d = dia(t("x", "a", "Brush your teeth", "07:30", "08:00"), t("y", "b", "Make the bed", "07:45", "08:00"))
        val c = conversa(d, ListaDeTarefas(NaMemoria())) { agora }
        d.andar(agora)
        assertEquals("That's everything. Great job!", c.responder(listOf("I'm done")).fala)
        assertEquals("Okay, I put it back.", c.responder(listOf("undo")).fala)
        assertEquals(1, d.painel(agora).botoes.count { !it.feita })
        agora = h("07:46"); d.andar(agora)
        assertEquals("Okay!", c.responder(listOf("not yet")).fala)
        assertEquals("Nice, Ana!", c.responder(listOf("I brushed my teeth")).fala)
        assertEquals(listOf("Make the bed"), d.painel(h("07:47")).botoes.map { it.titulo })
    }

    @Test fun `o que esta na lista do celular continua sendo dela`() {
        val l = ListaDeTarefas(NaMemoria())
        val d = dia(t("x", "a", "Brush your teeth", "07:30", "08:00"))
        l.criar("feed the dog", null, Quando(terca), Tipo.TAREFA, h("07:00"))
        val c = conversa(d, l) { h("07:31") }
        c.responder(listOf("I fed the dog"))
        assertEquals(0, l.abertas.size); assertEquals(listOf<String>(), d.oQue())
    }

    /** Installed in the evening with tasks for the next day: nothing is open, done or missed yet. */
    @Test fun `instalado a noite nao conta o dia que passou e chama na manha seguinte`() {
        val a = Agenda(gente, listOf(t("cafe", "a", "Breakfast", "06:50", "07:20"), t("den", "b", "Brush your teeth", "07:10", "07:20")))
        val d = DiaDaCasa(guarda) { ZoneOffset.UTC }
        d.receber(a, terca, emptyMap(), h("21:24"))
        assertNull(d.andar(h("21:25")))
        d.resumo(h("21:25")).let { assertTrue(it, "2 tarefas, 2 hoje, aberta 0, feita 0, perdida 0, 0 fatos" in it && "próxima 2027-01-13T06:50" in it) }
        val quarta = terca.plusDays(1)
        // The whole night, with the app reopened in the middle and the Mac mini sending the calendar again.
        var ele = d; val falas = mutableListOf<String>(); var m = h("21:26")
        while (m < h("07:30", quarta)) {
            if (m == h("03:00", quarta)) { ele = DiaDaCasa(guarda) { ZoneOffset.UTC }; ele.abrir(a) }
            if (m.minute % 5 == 0) ele.receber(a, m.toLocalDate(), emptyMap(), m)
            ele.andar(m)?.let { falas += "${m.toLocalTime()} ${it.fala}" }
            m = m.plusMinutes(1)
        }
        assertEquals(listOf("06:50", "06:53", "07:10", "07:13"), falas.map { it.take(5) })
        assertTrue(falas[0], "Ana" in falas[0] && "breakfast" in falas[0])
        assertTrue("perdida 2" in ele.resumo(m))
    }
}

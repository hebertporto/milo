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
import kotlin.random.Random

class ConversaTest {
    // Monday, December 28, 2026, 10 am.
    private var agora = LocalDateTime.of(2026, 12, 28, 10, 0)
    private val hoje: LocalDate get() = agora.toLocalDate()
    private val memoria = object : Guarda {
        var linhas = emptyList<String>()
        override fun ler() = linhas
        override fun gravar(linhas: List<String>) { this.linhas = linhas }
    }
    private val lista = ListaDeTarefas(memoria)
    private val milo = Conversa(lista, { agora }, Random(1))
    private fun dizer(vararg s: String) = milo.responder(s.toList())
    private fun entender(s: String) = Ingles.entender(s, agora)
    private fun criar(s: String) = entender(s) as Pedido.Criar

    @Test fun `entende tarefas com dia e hora`() {
        fun confere(dito: String, texto: String, data: LocalDate?, hora: String?, para: String? = null, rep: Repeticao? = null) {
            val p = criar(dito)
            assertEquals(dito, listOf(texto, data, hora?.let(LocalTime::parse), para, rep), listOf(p.texto, p.quando.data, p.quando.hora, p.para, p.quando.repeticao))
        }
        confere("remind me to feed the dog at 6", "feed the dog", hoje, "18:00")
        confere("Hey Milo, can you remind me to call grandma tomorrow at 3:30 p.m.?", "call grandma", hoje.plusDays(1), "15:30")
        confere("remind me tomorrow morning to pack my lunch", "pack my lunch", hoje.plusDays(1), "09:00")
        confere("remind me in 10 minutes to check the oven", "check the oven", hoje, "10:10")
        confere("remind me to check the oven in half an hour", "check the oven", hoje, "10:30")
        confere("remind me to buy milk", "buy milk", null, null)
        confere("remind mom to buy milk on Friday", "buy milk", LocalDate.of(2027, 1, 1), null, para = "mom")
        confere("add bread to my list", "bread", null, null)
        confere("add clean my room to the list tomorrow", "clean my room", hoje.plusDays(1), null)
        confere("don't forget to water the plants every day at 8 a.m.", "water the plants", hoje.plusDays(1), "08:00", rep = Repeticao.Diaria)
        confere("remind me to take out the trash every Tuesday night", "take out the trash", hoje.plusDays(1), "19:00", rep = Repeticao.Semanal(DayOfWeek.TUESDAY))
        confere("remind me to pay the rent on the 5th of every month", "pay the rent", LocalDate.of(2027, 1, 5), null, rep = Repeticao.Mensal(5))
        confere("remind me about the dentist on January 10th at 2", "the dentist", LocalDate.of(2027, 1, 10), "14:00")
        confere("remind me to do my Portuguese homework tonight", "do my Portuguese homework", hoje, "19:00")
        confere("remind me to call dad at 9", "call dad", hoje, "21:00")
        confere("remind me to read in 2 days", "read", hoje.plusDays(2), null)
        confere("remind me to call dad at half past 7", "call dad", hoje, "19:30")
        confere("remind me to buy two apples", "buy two apples", null, null)
    }

    @Test fun `entende timer e despertador`() {
        for ((d, h) in listOf(
            "set a timer for 10 minutes" to "10:10", "set a 5 minute timer" to "10:05", "timer for one hour and 30 minutes" to "11:30",
            "start a timer for 30 seconds" to "10:00:30", "set a timer for half an hour" to "10:30", "timer 3 minutes" to "10:03",
        )) assertEquals(d, Tipo.TIMER to LocalTime.parse(h), criar(d).let { it.tipo to it.quando.hora })
        assertEquals(Quando(hoje.plusDays(1), LocalTime.of(7, 0)), criar("wake me up at 7 a.m.").quando)
        assertEquals(Quando(hoje.plusDays(1), LocalTime.of(6, 30)), criar("set an alarm for 6:30 tomorrow morning").quando)
    }

    @Test fun `entende o resto`() {
        val casos = mapOf(
            "what time is it" to Pedido.QueHoras, "What's the date today?" to Pedido.QueDia, "hi Milo" to Pedido.Ola, "Milo" to Pedido.Ola, "good morning Milo" to Pedido.Ola,
            "what do I have to do today" to Pedido.Listar(Periodo.HOJE), "what are my chores" to Pedido.Listar(Periodo.TUDO), "what's on my list for tomorrow" to Pedido.Listar(Periodo.AMANHA),
            "is anything overdue" to Pedido.Listar(Periodo.ATRASADAS), "what do I need to do this week" to Pedido.Listar(Periodo.SEMANA), "what's on the list" to Pedido.Listar(Periodo.TUDO),
            "what did we do this week" to Pedido.Feitas(Periodo.SEMANA), "what's done" to Pedido.Feitas(Periodo.HOJE),
            "I'm done" to Pedido.Concluir(null), "done" to Pedido.Concluir(null), "I did it" to Pedido.Concluir(null), "I fed the dog" to Pedido.Concluir("fed the dog"),
            "I already paid the electric bill" to Pedido.Concluir("paid the electric bill"), "I'm done with my homework" to Pedido.Concluir("my homework"),
            "I finished my homework" to Pedido.Concluir("finished my homework"), "mark homework as done" to Pedido.Concluir("homework"), "the laundry is done" to Pedido.Concluir("laundry"),
            "cancel the timer" to Pedido.Cancelar("timer"), "remove bread from my list" to Pedido.Cancelar("bread"), "cancel that" to Pedido.Cancelar(null),
            "undo" to Pedido.Desfazer, "thank you" to Pedido.Obrigado, "bye Milo" to Pedido.Tchau, "stop" to Pedido.Tchau, "never mind" to Pedido.Nao,
            "tell me a joke" to Pedido.Piada, "how are you" to Pedido.TudoBem, "what's your name" to Pedido.QuemE, "what can you do" to Pedido.Ajuda, "I love you" to Pedido.Carinho,
            "do you speak Portuguese" to Pedido.OutroIdioma, "why is the sky blue" to Pedido.Pergunta, "how big is the moon" to Pedido.Pergunta,
            "tomorrow at 5" to Pedido.Data(Quando(hoje.plusDays(1), LocalTime.of(17, 0))),
        )
        for ((dito, esperado) in casos) assertEquals(dito, esperado, entender(dito))
    }

    @Test fun `outra lingua deixa o Milo confuso`() {
        // Portuguese heard by an English recognizer, and Portuguese written as is.
        for (d in listOf("key or are some", "me lembra de comprar pão", "more lingua is so", "book yeah too do bang", "que horas são", "oi tudo bem", "kill a sour", "a Milo faz o dever", ""))
            assertEquals(d, Pedido.NaoEntendi, entender(d))
        val r1 = dizer("key or are some"); val r2 = dizer("more lingua is so")
        assertEquals(listOf(Tom.CONFUSO, Tom.CONFUSO), listOf(r1.tom, r2.tom))
        assertTrue(r1.fala, "understand" in r1.fala)
        assertTrue(r1.continuar && !r2.continuar)
    }

    @Test fun `usa a versao ouvida que faz sentido`() {
        val r = dizer("what I'm is it", "what time is it")
        assertEquals("It's 10:00 AM.", r.fala)
        assertEquals("what time is it", r.ouvido)
    }

    @Test fun `cria, pergunta o dia, lista e conclui`() {
        assertEquals("Got it: feed your dog. When?", dizer("remind me to feed my dog").fala)
        assertEquals("Got it, today at 6:00 PM.", dizer("today at 6").fala)
        assertEquals("For today: feed your dog at 6:00 PM.", dizer("what do I have to do today").fala)
        assertEquals(Tom.FELIZ, dizer("I fed the dog").tom)
        assertTrue(lista.abertas.isEmpty())
        assertTrue("feed your dog" in dizer("what did I do today").fala)
        dizer("undo")
        assertEquals(1, lista.abertas.size)
    }

    @Test fun `pergunta qual quando ha duas`() {
        dizer("remind me to wash the car tomorrow"); dizer("remind me to wash the dishes tomorrow")
        val r = dizer("I washed")
        assertTrue(r.fala, r.fala.startsWith("I couldn't") || r.tom == Tom.CONFUSO || r.fala.startsWith("Which"))
        assertEquals("Which one: wash the car, or wash the dishes?", dizer("I'm done with the wash").fala)
        dizer("the dishes")
        assertEquals(listOf("wash the car"), lista.abertas.map { it.texto })
    }

    @Test fun `atrasadas primeiro e outra frase no lugar do dia`() {
        dizer("remind me to pay the bill tomorrow")
        agora = agora.plusDays(2)
        assertEquals("Got it: buy milk. When?", dizer("remind me to buy milk").fala)
        val r = dizer("what's on my list")
        assertEquals("Overdue: pay the bill. On the list: buy milk.", r.fala)
        assertEquals(listOf("Pay the bill · overdue", "Buy milk"), r.itens)
        assertEquals(Tom.PREOCUPADO, r.tom)
    }

    @Test fun `avisa na hora uma vez so`() {
        dizer("set a timer for 10 minutes"); dizer("remind mom to call the school at 11 a.m.")
        assertNull(milo.avisar())
        agora = agora.plusMinutes(10)
        assertEquals("Beep beep! Your 10 minute timer is done.", milo.avisar()!!.fala)
        assertNull(milo.avisar())
        agora = agora.plusMinutes(50)
        assertEquals("Mom, it's time: call the school.", milo.avisar()!!.fala)
        dizer("done")
        assertTrue(lista.abertas.isEmpty())
    }

    @Test fun `aviso velho nao toca, mas a tarefa fica atrasada`() {
        dizer("remind me to call dad at 11 a.m.")
        agora = agora.plusHours(5)
        assertNull(milo.avisar())
        assertTrue(lista.abertas.single().atrasada(agora))
    }

    @Test fun `repetida volta no dia seguinte, feita ou nao`() {
        dizer("remind me to feed the cat every day at 6 p.m.")
        agora = LocalDateTime.of(2026, 12, 28, 18, 0)
        assertNotNull(milo.avisar())
        agora = agora.plusDays(1)
        assertNotNull(milo.avisar())
        dizer("I fed the cat")
        assertEquals(LocalDate.of(2026, 12, 30), lista.abertas.single().quando.data)
        assertEquals(1, lista.concluidasDesde(hoje.atStartOfDay()).size)
    }

    @Test fun `a lista sobrevive ao fechar o app`() {
        val pasta = kotlin.io.path.createTempDirectory().toFile()
        val arquivo = java.io.File(pasta, "a/tarefas.txt")
        val l = ListaDeTarefas(GuardaEmArquivo(arquivo))
        l.criar("comprar pão\te\nleite", "Ana", Quando(hoje, LocalTime.NOON, Repeticao.Mensal(31)), Tipo.TAREFA, agora)
        l.concluir(l.criar("x", null, Quando(), Tipo.TAREFA, agora).id, agora)
        arquivo.appendText("9\tlinha de uma versão futura\n")
        val lida = ListaDeTarefas(GuardaEmArquivo(arquivo))
        assertEquals(l.abertas, lida.abertas)
        assertEquals(1, lida.concluidasDesde(hoje.atStartOfDay()).size)
        lida.criar("y", null, Quando(), Tipo.TAREFA, agora)
        assertTrue("versão futura" in arquivo.readText())
        assertFalse(java.io.File(arquivo.path + ".novo").exists())
        pasta.deleteRecursively()
    }

    @Test fun `lista de compras por voz`() {
        assertEquals("The shopping list is empty.", dizer("what's on the shopping list").fala)
        assertEquals("I added milk to the shopping list.", dizer("Hey Milo, we need to buy milk").fala)
        assertEquals("I added eggs, bread and peanut butter to the shopping list.", dizer("add eggs, bread and peanut butter to the shopping list").fala)
        assertEquals("Milk: already on the shopping list.", dizer("we need milk").fala)
        assertEquals("You need milk, eggs, bread and peanut butter.", dizer("what do we need to buy").fala)
        assertEquals("Got it, milk and eggs are off the shopping list.", dizer("I bought milk and eggs").fala)
        assertEquals("Got it, bread is off the shopping list.", dizer("take bread off the shopping list").fala)
        assertEquals("You need peanut butter.", dizer("what's on the grocery list").fala)
        dizer("we got everything")
        assertEquals("The shopping list is empty.", dizer("read the shopping list").fala)
        assertTrue(lista.abertas.isEmpty())
        // Shopping does not mix with tasks, and with a set day it is still a task.
        dizer("add rice to the shopping list")
        assertFalse("rice" in dizer("what's on my list").fala)
        assertEquals("buy milk" to hoje.plusDays(1), criar("remind me to buy milk tomorrow").let { it.texto to it.quando.data })
        assertEquals(Pedido.NaoEntendi, entender("we need to go"))
    }

    @Test fun `le a lista gravada pela versao anterior`() {
        val velha = "1\ta\tfeed+the+dog\t\t2026-12-28T09%3A00\t2026-12-28\t18%3A00\t\tTAREFA\t\t\tfalse"
        memoria.linhas = listOf(velha)
        val l = ListaDeTarefas(memoria)
        assertEquals("feed the dog", l.abertas.single().texto)
        l.concluir("a", agora)
        assertNotNull(ListaDeTarefas(memoria).concluidasDesde(agora.minusDays(1)).single().mudadaEm)
    }

    private val ana = Visto("a", "Ana", adulto = true)
    private val leo = Visto("l", "Leo", adulto = false)
    private fun lembrar(quem: Visto, vararg outros: Visto, estranho: Boolean = false) = milo.lembrar(quem, outros.toList(), estranho, setOf("Ana", "Leo"))?.fala

    @Test fun `lembra a pessoa certa quando ela aparece, e yes encerra`() {
        dizer("remind Leo to feed the dog today")
        assertNull("acabou de pedir", lembrar(leo))
        agora = agora.plusMinutes(10)
        assertNull("não é da Ana", lembrar(ana))
        assertNull(lembrar(leo, estranho = true))
        assertNull("outra criança ouviria", lembrar(leo, Visto("b", "Bia", adulto = false)))
        assertEquals("Hi, Leo! Don't forget: feed the dog. Is it done?", lembrar(leo, ana))
        assertTrue("later" in dizer("not yet").fala)
        assertNull("acabou de ouvir", lembrar(leo))
        agora = agora.plusHours(3)
        assertEquals("Leo, don't forget: feed the dog. Is it done?", milo.lembrar(leo, emptyList(), false, setOf("Ana", "Leo"), comOi = false)?.fala)
        val r = dizer("yes I did")
        assertTrue(r.fala, "feed the dog" in r.fala && !r.continuar)
        assertEquals(0, lista.abertas.size)
    }

    @Test fun `o que e da casa vai para um adulto, uma hora antes, no maximo tres vezes por dia`() {
        dizer("remind me to take out the trash at 7 pm")
        assertNull(lembrar(ana))
        agora = agora.withHour(18).withMinute(15)
        assertNull(lembrar(leo))
        assertEquals("Hi, Ana! Don't forget: take out the trash at 7:00 PM.", lembrar(ana))
        agora = agora.withHour(8).withMinute(0).plusDays(1)
        assertEquals(3, (0..5).count { i -> agora = agora.withHour(7 + i * 3 % 17); lembrar(ana) != null })
        agora = agora.plusDays(5)
        assertNull("velha demais para insistir", lembrar(ana))
    }

    @Test fun `quem ouviu o aviso na hora nao ouve de novo em seguida, e quem chega depois ouve`() {
        dizer("remind mom to call grandma at 11 am")
        agora = agora.withHour(11)
        assertNotNull(milo.avisar())
        assertNull(lembrar(ana))
        agora = agora.plusMinutes(12)
        assertEquals("Hi, Ana! Don't forget: Mom: call grandma. Is it done?", lembrar(ana))
        assertTrue("grandma" in dizer("done").fala)
    }

    @Test fun `tarefa sem dia nunca e lembrada sozinha`() { dizer("remind me to buy a lamp"); assertNull(lembrar(ana)) }

    @Test fun `com o computador de casa, quem interpreta e o modelo, e as frases conhecidas sao a reserva`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        for (s in listOf("remind me to feed the dog at 6", "what do I have to do today", "what time is it", "hello", "tell me a joke", "do fish sleep", "key or are some"))
            assertEquals(s, c.responder(listOf(s)).pesquisar)
        for (s in listOf("goodbye", "thank you", "no")) assertNull(s, c.responder(listOf(s)).pesquisar)
        assertTrue(c.antes.isEmpty()); assertEquals("só pensar não muda a lista", 0, lista.abertas.size)
        // Without an answer, the known sentences apply.
        assertTrue("feed the dog" in c.contar(c.responder(listOf("remind me to feed the dog at 6")), null).fala)
        assertEquals(1, lista.abertas.size)
        c.contar(c.responder(listOf("do fish sleep")), null).run { assertTrue("turned on" in fala); assertFalse(soube) }
        assertEquals(Tom.CONFUSO, c.contar(c.responder(listOf("key or are some")), null).tom)
        // A sensitive subject that is only a note on the list stays with the phone; a question goes to the grown-up.
        assertTrue("done" in c.contar(c.responder(listOf("I fed the dog")), Achado("Ask a grown-up.", false, Achado.DELICADO)).fala.lowercase().replace("off the list", "done"))
        assertEquals("Ask a grown-up.", c.contar(c.responder(listOf("how many can I take")), Achado("Ask a grown-up.", false, Achado.DELICADO)).fala)
        assertEquals(Tom.CONFUSO, c.contar(c.responder(listOf("something strange")), Achado("Sorry.", false, Achado.NAO_ENTENDEU)).tom)
    }

    @Test fun `sem computador ligado ele diz o que falta e onde ligar`() {
        for (r in listOf(milo.responder(listOf("do fish sleep")), listOf(1, 2).map { milo.responder(listOf("key or are some")) }.last()))
            assertTrue(r.fala, "home computer" in r.fala && "Settings" in r.fala)
    }

    @Test fun `as ferramentas mudam a lista com as datas de sempre, e so contam o que ha nela`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        fun usar(nome: String, vararg a: Pair<String, Any?>) = c.mao.usar(nome, mapOf(*a))
        fun tarefa(t: String) = lista.abertas.single { it.texto == t }
        val hoje = agora.toLocalDate()
        usar("add_reminder", "what" to "feed the cat", "when" to "tomorrow morning at eight").run { assertTrue(texto, pronto && "tomorrow at 8:00 AM" in texto) }
        usar("add_reminder", "what" to "do the laundry", "when" to "in 20 minutes")
        assertEquals(agora.plusMinutes(20).toLocalTime().withNano(0), tarefa("do the laundry").quando.hora)
        usar("add_reminder", "what" to "put the recycling out", "when" to "every Tuesday at 7 pm")
        assertTrue(tarefa("put the recycling out").quando.repeticao is Repeticao.Semanal)
        usar("add_reminder", "what" to "soccer practice", "when" to "Friday at 6:30 pm", "who" to "mom")
        assertEquals("mom", tarefa("soccer practice").para)
        assertEquals("To do: feed the cat, tomorrow at 8:00 AM. Not for that time, but also on the list: do the laundry, today at 10:20 AM; Mom: soccer practice, on Friday at 6:30 PM.", usar("get_list", "list" to "reminders", "period" to "tomorrow").texto.replace("put the recycling out, every Tuesday at 7:00 PM; ", "").replace("; put the recycling out, every Tuesday at 7:00 PM", ""))
        // Without a date he asks, and the answer belongs to the phone.
        c.responder(listOf("remind me to call Ana")); assertTrue("When?" in usar("add_reminder", "what" to "call Ana", "when" to "").texto)
        assertNull(c.responder(listOf("tomorrow at 5 pm")).pesquisar); assertEquals(hoje.plusDays(1), tarefa("call Ana").quando.data)
        usar("add_shopping", "items" to listOf("rice", "eggs"))
        assertEquals("Shopping list: rice; eggs.", usar("get_list", "list" to "shopping").texto)
        assertTrue("rice" in usar("mark_done", "what" to "picked up the rice").texto)
        assertTrue("eggs" in usar("remove", "what" to "eggs").texto)
        assertEquals("The shopping list is empty.", usar("get_list", "list" to "shopping").texto)
        usar("mark_done", "what" to "feed the cat")
        assertEquals("Done today: feed the cat.", usar("get_list", "list" to "done").texto)
        usar("mark_done", "what" to "brush my teeth").run { assertTrue(texto, !pronto && "not on any list" in texto) }
        usar("set_timer", "minutes" to 0.5).run { assertTrue(texto, "30 seconds" in texto) }
        for ((n, a) in listOf("set_timer" to mapOf("minutes" to -1), "add_reminder" to emptyMap<String, Any?>(), "nada" to emptyMap(), "add_shopping" to mapOf("items" to "x"))) assertFalse(c.mao.usar(n, a).sabe)
        for (n in listOf("phone_status", "get_list", "add_reminder", "add_shopping", "mark_done", "remove", "set_timer")) assertTrue(n, "\"name\": \"$n\"" in c.mao.ferramentas)
    }

    @Test fun `o timer pedido pelo modelo existe, aparece, toca e pode ser parado`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        assertTrue(c.mao.usar("set_timer", mapOf("minutes" to "5 minutes")).sabe)
        assertEquals(listOf(agora.plusMinutes(5).withNano(0)), c.timers()); assertTrue(c.resumo(), "TIMER: 5 minute timer" in c.resumo())
        assertEquals("Timers running: the 5 minute timer rings in 5 minutes.", c.mao.usar("get_list", mapOf("list" to "timers")).texto)
        assertEquals("Okay, I stopped the 5 minute timer.", c.mao.usar("remove", mapOf("what" to "timer")).texto)
        assertEquals("No timer is running.", c.mao.usar("get_list", mapOf("list" to "timers")).texto)
        c.mao.usar("set_timer", mapOf("minutes" to 5)); agora = agora.plusMinutes(5).plusSeconds(1)
        assertTrue(c.avisar()!!.insistir); assertEquals(emptyList<LocalDateTime>(), c.timers())
    }

    @Test fun `o que o modelo inventa nao vira tarefa, e timers param juntos ou um por vez`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        fun usar(nome: String, vararg a: Pair<String, Any?>) = c.mao.usar(nome, mapOf(*a))
        for (s in listOf("create a task", "a new reminder", "do something", "task for me")) usar("add_reminder", "what" to s, "when" to "today").run { assertFalse(s, sabe || pronto) }
        assertEquals(emptyList<Tarefa>(), lista.abertas)
        assertTrue("When?" in usar("add_reminder", "what" to "wash the car", "when" to "today at 10:00 AM").texto)
        usar("add_reminder", "what" to "call Ana", "when" to "tomorrow at 9 am")
        assertTrue("on the list: wash the car, no date" in usar("get_list", "list" to "reminders", "period" to "tomorrow").texto)
        c.responder(listOf("stop the timer")); usar("set_timer", "minutes" to 5); agora = agora.plusSeconds(5); usar("set_timer", "minutes" to 10)
        assertEquals("Which one: the 5 minute timer, or the 10 minute timer?", usar("remove", "what" to "the timer").texto); assertEquals(2, c.timers().size)
        assertEquals("Okay, I stopped the 10 minute timer. 1 still running.", c.responder(listOf("the 10 minute one")).fala)
        usar("set_timer", "minutes" to 3); assertEquals("Okay, I stopped all 2 timers.", usar("remove", "what" to "timers").texto)
        usar("remove", "what" to "timer").run { assertFalse(sabe); assertEquals("No timer is running.", texto) }
        val p = c.responder(listOf("remember that my favorite color is blue"))
        assertEquals("Blue is nice!", c.contar(p, Achado("Blue is nice!", true)).fala); assertEquals(2, lista.abertas.size)
    }

    @Test fun `cada timer tem nome, e so para o que foi pedido`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        fun pedir(frase: String, nome: String, vararg a: Pair<String, Any?>): String { c.responder(listOf(frase)); return c.mao.usar(nome, mapOf(*a)).texto }
        assertEquals("Okay, pasta timer, 10 minutes, starting now!", pedir("set a timer for 10 minutes for the pasta", "set_timer", "minutes" to 10))
        assertEquals("Okay, rice timer, 20 minutes, starting now!", pedir("rice needs 20 minutes", "set_timer", "minutes" to 20, "name" to "rice"))
        assertEquals("Okay, 5 minutes, starting now!", pedir("5 minutes please", "set_timer", "minutes" to 5, "name" to "5 minutes"))
        assertTrue("The pasta timer rings in 10 minutes." in pedir("how long", "get_list", "list" to "timers"))
        assertEquals("I don't have a pizza timer. Running now: the 5 minute timer, the pasta timer and the rice timer.", pedir("cancel the pizza timer", "remove", "what" to "pizza timer"))
        assertEquals("Okay, I stopped the pasta timer. 2 still running.", pedir("cancel the pasta timer", "remove", "what" to "timer"))
        assertEquals("Okay, I stopped the 5 minute timer. 1 still running.", pedir("stop the five minute timer", "remove", "what" to "five minute timer"))
        agora = agora.plusMinutes(20).plusSeconds(1); assertEquals("Beep beep! Your rice timer is done.", c.avisar()!!.fala)
        for ((f, n) in listOf("set a pasta timer for 10 minutes" to "pasta timer", "start a 5 minute timer for the eggs please" to "eggs timer", "set a timer" to null, "set a 5 minute timer" to null, "set a timer for two minutes" to null, "timer 10 minutes for eggs and 5 minutes for tea" to null))
            assertEquals(f, n, Ingles.nomeDoTimer(f))
    }

    @Test fun `diz o que falta sem precisar de um dia, e tira o que ja foi feito`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        lista.criar("water the test plant", null, Quando(), Tipo.TAREFA, agora).let { lista.concluir(it.id, agora) }
        lista.criar("wash the car", null, Quando(), Tipo.TAREFA, agora)
        c.responder(listOf("what is still left to do"))
        assertEquals("You have one thing to do: wash the car, no date.", c.mao.usar("get_list", mapOf("list" to "reminders", "period" to "today")).texto)
        c.responder(listOf("remove water the test plant"))
        assertEquals("Okay, I took water the test plant off the done list.", c.mao.usar("remove", mapOf("what" to "water the test plant")).texto)
        assertFalse("test plant" in c.resumo()); assertEquals(1, lista.abertas.size)
        assertFalse(c.mao.usar("remove", mapOf("what" to "water the test plant")).sabe)
        assertFalse(c.mao.emTeste); c.responder(listOf("hi"), teste = true); assertTrue(c.mao.emTeste); c.responder(listOf("hi")); assertFalse(c.mao.emTeste)
    }

    @Test fun `nomes parecidos, cada pedido muda so o item certo`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        fun pedir(frase: String, nome: String, what: String) = c.responder(listOf(frase)).let { c.mao.usar(nome, mapOf("what" to what)).texto }
        fun abertas() = lista.abertas.map { it.texto }.toSet()
        for (t in listOf("check the test box", "water the test plant", "milk the cow", "test box")) lista.criar(t, null, Quando(), Tipo.TAREFA, agora)
        c.responder(listOf("5 minutes for the test")); c.mao.usar("set_timer", mapOf("minutes" to 5, "name" to "test"))
        lista.comprar(listOf("test sponges", "test soap", "milk", "oat milk", "dish soap", "shopping bags", "bread"), agora)
        assertEquals("Okay, I took test sponges off the shopping list.", pedir("remove the test sponges from the shopping list", "remove", "test sponges from the shopping list"))
        assertEquals("Okay, I took milk off the shopping list.", pedir("remove milk", "remove", "milk")); assertTrue("milk the cow" in abertas() && "oat milk" in abertas())
        assertEquals("Which one: test soap, or dish soap?", pedir("take the soap off the shopping list", "remove", "soap"))
        assertEquals("Okay, I took dish soap off the list.", c.responder(listOf("the dish soap")).fala)
        assertEquals("Okay, I took test soap and bread off the shopping list.", pedir("remove the test soap and the bread", "remove", "test soap and bread"))
        assertEquals("I couldn't find pizza on the shopping list.", pedir("remove pizza from the shopping list", "remove", "pizza"))
        assertEquals("Okay, I took test box off the list.", pedir("remove the test box", "remove", "test box"))
        assertEquals("Okay, I took check the test box off the list.", pedir("remove check the test box", "remove", "check the test box"))
        assertEquals("Got it, oat milk is off the shopping list.", pedir("I bought the oat milk", "mark_done", "oat milk"))
        assertEquals(setOf("water the test plant", "milk the cow", "test timer", "shopping bags"), abertas())
    }

    @Test fun `quem pergunta pela lista toda ouve a lista, e nao a versao do modelo`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        fun ler(frase: String, qual: String = "reminders", periodo: String = "today") = c.responder(listOf(frase)).let { c.mao.usar("get_list", mapOf("list" to qual, "period" to periodo)) }
        assertEquals("Your list is empty. There's nothing left to do.", ler("what is still left to do").texto)
        lista.criar("check the test box", null, Quando(agora.toLocalDate().plusDays(1), java.time.LocalTime.of(17, 0)), Tipo.TAREFA, agora)
        ler("what is still left to do").run { assertTrue(pronto); assertEquals("You have one thing to do: check the test box, tomorrow at 5:00 PM.", texto) }
        assertEquals("There's nothing for today. Still on the list: check the test box, tomorrow at 5:00 PM.", ler("What do I have to do today?").texto)
        assertEquals("You have one thing to do for tomorrow: check the test box, tomorrow at 5:00 PM.", ler("and what about tomorrow", periodo = "tomorrow").texto)
        assertEquals("Nothing is overdue.", ler("is anything overdue", periodo = "overdue").texto)
        lista.comprar(listOf("milk", "eggs"), agora); assertEquals("You need milk and eggs.", ler("what's on the shopping list", "shopping").texto)
        assertFalse(ler("do we have any milk on the shopping list", "shopping").pronto); assertFalse(ler("did I check the box").pronto)
    }

    @Test fun `se o celular nao grava, ele nao diz que fez`() {
        var cheio = false
        val g = object : Guarda { override fun ler() = emptyList<String>(); override fun gravar(linhas: List<String>) { if (cheio) throw java.io.IOException("sem espaço") } }
        val l = ListaDeTarefas(g); val c = Conversa(l, { agora }, Random(1), temSabio = { false })
        cheio = true
        c.mao.usar("set_timer", mapOf("minutes" to 5)).run { assertFalse(sabe); assertTrue("couldn't save" in texto) }
        assertTrue("couldn't save" in c.responder(listOf("remind me to feed the dog at 6 pm")).fala)
        assertEquals(emptyList<Tarefa>(), l.abertas)
        cheio = false
        assertTrue(c.mao.usar("set_timer", mapOf("minutes" to 5)).sabe); assertEquals(1, l.abertas.size)
    }

    @Test fun `o modelo nao perde um lembrete nem inventa a hora dele`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        val papo = Achado("Sounds fun!", true)
        assertTrue("feed the dog" in c.contar(c.responder(listOf("remind me to feed the dog at 6 pm")), papo).fala)
        val r = c.responder(listOf("I fed the dog")); c.mao.usar("get_list", mapOf("list" to "reminders"))
        c.contar(r, papo); assertEquals(0, lista.abertas.size)
        for (s in listOf("I fed the cat", "tell me a joke", "what do I have to do today")) assertEquals(s, "Sounds fun!", c.contar(c.responder(listOf(s)), papo).fala)
        c.responder(listOf("remind me to fix the bike"))
        assertTrue("When?" in c.mao.usar("add_reminder", mapOf("what" to "fix the bike", "when" to "today at 9:44 PM")).texto)
        assertNull(lista.abertas.single().quando.data)
    }

    @Test fun `se a rede cai depois da ferramenta, ele conta o que fez e nao faz de novo`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        val r = c.responder(listOf("we need milk"))
        val f = c.mao.usar("add_shopping", mapOf("items" to listOf("milk")))
        assertEquals(f.texto, c.contar(r, null).fala); assertEquals(1, lista.abertas.size)
    }

    @Test fun `diante de um estranho as listas nao aparecem nem mudam`() {
        var estranho = false; var par = false
        val c = Conversa(lista, { agora }, Random(1), temSabio = { par }, comEstranho = { estranho })
        c.responder(listOf("we need milk"))
        estranho = true
        for (s in listOf("what's on the shopping list", "we need eggs", "I bought the milk", "what do I have to do today", "remind me to feed the dog at 6", "undo"))
            assertTrue(s, "family" in c.responder(listOf(s)).fala)
        assertTrue("starting" in c.responder(listOf("set a timer for 5 minutes")).fala)
        par = true
        for ((n, a) in listOf("get_list" to mapOf("list" to "shopping"), "add_shopping" to mapOf("items" to listOf("eggs")), "mark_done" to mapOf("what" to "milk"), "remove" to mapOf("what" to "milk"), "add_reminder" to mapOf("what" to "x", "when" to "today")))
            assertFalse(n, c.mao.usar(n, a).run { sabe || !pronto || "milk" in texto })
        assertEquals(listOf("milk"), lista.abertas.filter { it.tipo == Tipo.COMPRA }.map { it.texto })
    }

    @Test fun `com o modelo, so uma despedida inteira fica no celular`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        fun vai(s: String) = c.responder(listOf(s)).pesquisar != null
        for (s in listOf("thanks", "Thank you, Milo!", "okay thanks", "no thank you", "bye", "good night Milo", "stop", "nothing", "never mind", "that's all, thanks", "no", "undo that")) assertFalse(s, vai(s))
        for (s in listOf("thanks what's the weather", "nothing much what about you", "stop the pasta timer", "no I said milk", "good night is a funny thing to say", "that's all my toys", "see you at the park tomorrow is that right", "no more milk", "cancel the dentist", "that's wrong whales are mammals", "not now remind me later")) assertTrue(s, vai(s))
    }

    @Test fun `com o modelo, a pergunta aberta so aceita resposta curta`() {
        val c = Conversa(lista, { agora }, Random(1), temSabio = { true })
        fun dia() { c.mao.usar("add_reminder", mapOf("what" to "wash the car", "when" to "")) }
        dia(); assertTrue(c.responder(listOf("no what's the weather")).pesquisar != null)
        dia(); assertEquals("Okay, no date. It's on the list.", c.responder(listOf("no thanks")).fala)
        dia(); assertTrue("tomorrow" in c.responder(listOf("tomorrow")).fala)
        // "Remember" and "we need" also come up in conversation: unless a reminder or purchase is asked for explicitly, the model decides.
        for (s in listOf("remember when we went to the beach", "we need a bigger house")) c.responder(listOf(s)).let { assertEquals(s, "Fun!", c.contar(it, Achado("Fun!", true)).fala) }
        c.responder(listOf("we need to buy eggs")).let { assertTrue("eggs" in c.contar(it, Achado("Fun!", true)).fala) }
    }
}

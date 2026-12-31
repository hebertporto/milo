package br.casa.robo.conversa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.random.Random

class RotinaTest {
    // Tuesday, 7 am.
    private var agora = LocalDateTime.of(2027, 1, 12, 7, 0)
    private class Memoria : Guarda { var l = emptyList<String>(); override fun ler() = l; override fun gravar(linhas: List<String>) { l = linhas } }
    private val memoria = Memoria()
    private val rotina = Rotina("leo", "Leo", listOf("Get dressed", "Eat breakfast", "Brush your teeth").map { PassoDaRotina(it) }, id = "r")
    private val rotinas = CondutorDeRotinas(memoria, Random(3)).also { it.salvar(rotina) }
    private val milo = Conversa(ListaDeTarefas(Memoria()), { agora }, Random(1), rotinas)

    /** Passes the time with the camera seeing these people and collects what he said. */
    private fun passar(segundos: Int, vararg quem: String): List<Resposta> = (1..segundos).mapNotNull {
        agora = agora.plusSeconds(1)
        rotinas.notar(quem.toSet(), quem.toSet() - "leo", agora, podeFalar = true)
    }
    private fun dizer(s: String) = milo.responder(listOf(s))

    @Test fun `da chegada ao fim, um passo por vez`() {
        assertEquals(emptyList<Resposta>(), passar(60))
        val oi = passar(10, "leo").single()
        assertTrue(oi.fala, "Hi, Leo! You have 59 minutes. First: get dressed." == oi.fala)
        assertTrue(oi.continuar && oi.atenta)
        passar(120)
        val volta = passar(10, "leo").single()
        assertTrue(volta.fala, "Get dressed" in volta.fala && volta.atenta && volta.continuar)
        assertTrue("Next: eat breakfast." in dizer("yes").fala)
        assertTrue("Last one: brush your teeth." in dizer("I ate my breakfast").fala)
        assertTrue(rotinas.ocupa("leo", agora))
        val fim = dizer("done")
        assertTrue(fim.fala, "You did it, Leo!" in fim.fala && "minutes" in fim.fala && !fim.continuar)
        assertFalse(rotinas.ocupa("leo", agora))
        assertEquals(emptyList<Any>(), passar(2_400, "leo") + rotinas.quadros(agora))
        assertEquals("Leo, it's time to go! Have a great day!", passar(1_200, "leo").single().fala)
    }

    @Test fun `lembra pouco e com calma, e avisa a hora de sair`() {
        val falas = passar(3_600, "leo").map { it.fala }
        assertEquals(falas.toString(), 4, falas.size)
        assertTrue(falas[2], "5 minutes until you leave. Left: get dressed, eat breakfast and brush your teeth." in falas[2])
        assertTrue(falas[3], "time to go" in falas[3])
        assertEquals(emptyList<Resposta>(), passar(600, "leo"))
    }

    @Test fun `ainda nao, o que vem agora e pular`() {
        passar(5, "leo"); passar(120); passar(5, "leo")
        assertTrue(dizer("not yet").let { !it.continuar && "Next" !in it.fala })
        assertTrue("Now: get dressed." in dizer("what's next").fala)
        assertTrue("Next: eat breakfast." in dizer("skip it").fala)
        // Outside a question, the rest of the conversation stays the same.
        assertTrue("7:" in dizer("what time is it").fala)
        assertTrue("buy milk" in dizer("remind me to buy milk").fala)
    }

    @Test fun `comeca por voz ou por toque sem a camera`() {
        assertTrue("First: get dressed." in dizer("start my morning").fala)
        assertTrue("Next: eat breakfast." in rotinas.feito("r", agora)!!.fala)
        rotinas.salvar(Rotina("bia", "Bia", listOf(PassoDaRotina("Find your shoes")), id = "b"))
        assertTrue("find your shoes" in dizer("start Bia's morning").fala)
        assertEquals(listOf("Bia", "Leo"), rotinas.quadros(agora).map { it.nome })
        assertNotNull(rotinas.comecar("r", agora))
        assertEquals("Leo", rotinas.quadros(agora)[0].nome)
    }

    @Test fun `quieto no fim de semana, na folga e fora da hora`() {
        agora = LocalDateTime.of(2027, 1, 16, 7, 10)
        assertEquals(emptyList<Resposta>(), passar(30, "leo"))
        agora = LocalDateTime.of(2027, 1, 13, 7, 10)
        rotinas.mudarFolga(Folga(LocalDate.of(2027, 1, 13), LocalDate.of(2027, 1, 14)))
        assertEquals(emptyList<Resposta>(), passar(30, "leo"))
        agora = LocalDateTime.of(2027, 1, 14, 6, 30)
        assertEquals(emptyList<Resposta>(), passar(30, "leo"))
        agora = LocalDateTime.of(2027, 1, 14, 8, 0)
        assertEquals(emptyList<Resposta>(), passar(30, "leo"))
        agora = LocalDateTime.of(2027, 1, 14, 7, 30)
        assertEquals(1, passar(30, "leo").size)
    }

    @Test fun `continua de onde parou depois de reabrir`() {
        passar(5, "leo"); dizer("done")
        rotinas.mudarFolga(Folga(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 5)))
        val outra = CondutorDeRotinas(memoria)
        assertEquals(rotinas.rotinas to rotinas.folga, outra.rotinas to outra.folga)
        assertEquals(rotina, outra.rotinas[0].copy(mudadaEm = null))
        assertEquals("Eat breakfast", outra.quadros(agora).single().atual?.texto)
        assertEquals("Get dressed", outra.quadros(agora.plusDays(1)).single().atual?.texto)
        assertEquals(LocalTime.of(8, 0), outra.rotinas[0].sai)
    }

    @Test fun `outra pessoa nao comeca a rotina, e quem so passou tambem nao`() {
        assertEquals(emptyList<Resposta>(), passar(60, "mae"))
        assertEquals(emptyList<Resposta>(), passar(1, "leo"))
        assertNull(rotinas.notar(emptySet(), emptySet(), agora, true))
    }

    @Test fun `chega em cima da hora e usa o tempo que resta`() {
        agora = LocalDateTime.of(2027, 1, 12, 7, 55, 30)
        val falas = passar(300, "leo").map { it.fala }
        assertEquals(falas.toString(), 2, falas.size)
        assertTrue(falas[0], "You have 5 minutes. First" in falas[0])
    }

    @Test fun `ninguem comecou, chama uma vez na hora marcada`() {
        rotinas.salvar(rotina.copy(chama = LocalTime.of(7, 10)))
        assertEquals(emptyList<Resposta>(), passar(599))
        assertTrue("Are you here?" in passar(1_200).single().fala)
        assertTrue("First: get dressed." in dizer("I'm here").fala)
    }

    @Test fun `passo de conferir nunca manda repetir e chega ao adulto`() {
        rotinas.salvar(rotina.copy(passos = listOf(PassoDaRotina("Feed the fish", conferir = true), PassoDaRotina("Eat breakfast"))))
        val oi = passar(5, "leo").single().fala
        assertTrue(oi, "a check: feed the fish. If you already did it, tell me. If you are not sure, ask a grown-up." in oi)
        assertTrue("ask a grown-up" in dizer("did I feed the fish").fala)
        val d = dizer("I don't remember")
        assertTrue(d.fala, "ask a grown-up" in d.fala && "eat breakfast" in d.fala)
        val recado = passar(10, "mae").single()
        assertTrue(recado.fala, "Feed the fish: I did not get a clear answer. Please check." in recado.fala)
        assertEquals(emptyList<Resposta>(), passar(60, "mae"))
    }

    @Test fun `passo de conferir feito tem hora, pode ser desfeito e o adulto sabe`() {
        rotinas.salvar(rotina.copy(passos = listOf(PassoDaRotina("Feed the fish", conferir = true), PassoDaRotina("Eat breakfast"))))
        passar(5, "leo")
        dizer("I fed the fish")
        assertTrue("told me it was done at 7:00 AM" in dizer("did I feed the fish").fala)
        assertTrue("a check: feed the fish" in dizer("no I didn't").fala)
        dizer("done")
        assertTrue("Leo said it was done at 7:00 AM" in passar(5, "mae").single().fala)
    }

    @Test fun `sem resposta, o adulto fica sabendo depois da hora de sair`() {
        rotinas.salvar(rotina.copy(passos = listOf(PassoDaRotina("Feed the fish", conferir = true))))
        assertEquals(emptyList<Resposta>(), passar(30, "mae"))
        agora = LocalDateTime.of(2027, 1, 12, 8, 30)
        assertTrue("Please check" in passar(10, "mae").single().fala)
        agora = LocalDateTime.of(2027, 1, 16, 8, 30)
        assertEquals(emptyList<Resposta>(), passar(10, "mae"))
    }

    private val fatos = mutableListOf<String>()
    private fun teste() = CondutorDeRotinas(Memoria(), Random(3), fatos::add).also {
        it.salvar(Rotina("eu", "Ana", listOf("Drink a glass of water", "Open the blinds", "Check the milk").map { t -> PassoDaRotina(t) }, comeca = LocalTime.of(6, 40), sai = null, so = LocalDate.of(2027, 1, 12)))
    }
    private fun CondutorDeRotinas.passar(segundos: Int, vararg quem: String) = (1..segundos).mapNotNull { agora = agora.plusSeconds(1); notar(quem.toSet(), quem.toSet(), agora, true) }

    @Test fun `tres tarefas sem hora de sair, uma por vez`() {
        val c = teste()
        val m = Conversa(ListaDeTarefas(Memoria()), { agora }, Random(1), c)
        agora = LocalDateTime.of(2027, 1, 11, 7, 0); assertEquals(emptyList<Resposta>(), c.passar(20, "eu"))
        agora = LocalDateTime.of(2027, 1, 12, 6, 39); assertEquals(emptyList<Resposta>(), c.passar(50, "eu"))
        agora = LocalDateTime.of(2027, 1, 12, 9, 0)
        assertEquals(emptyList<Resposta>(), c.passar(20, "outra"))
        val oi = c.passar(20, "eu").single().fala
        assertTrue(oi, "Ana! I have 3 things for you. First: drink a glass of water." in oi)
        assertTrue("Next: open the blinds." in m.responder(listOf("done")).fala)
        // One reminder, and then silence while the person is around.
        assertEquals(1, c.passar(3_600, "eu").size)
        // Gone for a few minutes and back: the pending one returns once.
        c.passar(400)
        assertTrue("Open the blinds" in c.passar(600, "eu").single().fala)
        assertTrue("Last one: check the milk." in m.responder(listOf("yes I did")).fala)
        assertTrue("Ana!" in c.feito(c.quadros(agora).single().id, agora)!!.fala)
        assertEquals(emptyList<Resposta>(), c.passar(3_600, "eu"))
        assertEquals(listOf("confirmou o passo 1", "confirmou o passo 2", "confirmou o passo 3"), fatos.filter { "confirmou" in it })
        assertTrue(fatos.toString(), "terminou" in fatos && fatos.none { "Ana" in it || "water" in it })
        agora = agora.plusDays(1); assertEquals(emptyList<Resposta>(), c.passar(20, "eu"))
    }

    @Test fun `ser visto na véspera ou de madrugada não gasta a primeira vez da manhã`() {
        // The app is updated in the middle of the night: everything comes back from the file.
        val arquivo = Memoria()
        var c = CondutorDeRotinas(arquivo, Random(3))
        c.salvar(Rotina("eu", "Ana", listOf("Drink a glass of water", "Open the blinds").map { PassoDaRotina(it) }, comeca = LocalTime.of(6, 40), sai = null, so = LocalDate.of(2027, 1, 12), id = "r"))
        fun ver(inicio: LocalDateTime, segundos: Int, podeFalar: Boolean) = (0 until segundos).mapNotNull { c.notar(setOf("eu"), setOf("eu"), inicio.plusSeconds(it.toLong()), podeFalar) }
        val dia = LocalDate.of(2027, 1, 12)
        // Being allowed to speak is the worst case: at night, the app does not even let him.
        for (pode in listOf(false, true)) {
            assertEquals(emptyList<Resposta>(), ver(dia.minusDays(1).atTime(21, 13, 18), 120, pode))
            assertEquals(emptyList<Resposta>(), ver(dia.atTime(0, 5), 300, pode))
            assertEquals(emptyList<Resposta>(), ver(dia.atTime(6, 34), 359, pode))
            assertNull(c.comecar("r", dia.atTime(2, 0)))
            c = CondutorDeRotinas(arquivo, Random(3))
        }
        val fala = ver(dia.atTime(7, 15), 10, true).single().fala
        assertTrue(fala, "2 things" in fala && "drink a glass of water" in fala)
    }

    @Test fun `reaberto no meio da rotina, segue do passo em que estava`() {
        val arquivo = Memoria()
        var c = CondutorDeRotinas(arquivo, Random(3))
        c.salvar(Rotina("eu", "Ana", listOf("Drink a glass of water", "Open the blinds").map { PassoDaRotina(it) }, comeca = LocalTime.of(6, 40), sai = null, id = "r"))
        val hora = LocalDate.of(2027, 1, 12).atTime(7, 0)
        fun ver(inicio: LocalDateTime) = (0 until 10).mapNotNull { c.notar(setOf("eu"), setOf("eu"), inicio.plusSeconds(it.toLong()), true) }
        ver(hora); c.feito("r", hora.plusSeconds(20))
        c = CondutorDeRotinas(arquivo, Random(3))
        val fala = ver(hora.plusMinutes(1)).single().fala
        assertTrue(fala, "Open the blinds" in fala && "things for you" !in fala)
        assertEquals(listOf(true, false), c.quadros(hora.plusMinutes(2)).single().passos.map { it.feito })
    }

    /** The same morning with the model on: [dizer] shows whether the sentence went to it. */
    private val lista = ListaDeTarefas(Memoria())
    private val comModelo = Conversa(lista, { agora }, Random(1), rotinas, temSabio = { true })
    private fun vai(s: String) = comModelo.responder(listOf(s)).pesquisar != null

    @Test fun `com o modelo, conversa que so lembra um passo vai para ele`() {
        rotinas.salvar(rotina.copy(passos = listOf("Drink a glass of water", "Check if we have milk", "Pack your lunch").map { PassoDaRotina(it) }))
        for (s in listOf("did we talk about our vacation", "did we talk about buying a dog", "did we buy milk", "have we met before", "did I take the trash out", "did I pack my lunch")) assertTrue("antes: $s", vai(s))
        passar(5, "leo"); rotinas.feito("r", agora); rotinas.feito("r", agora)
        for (s in listOf(
            "did we talk about our vacation", "did we talk about buying a dog", "did we buy milk", "have we met before", "did we have fun today", "milo did we check the weather", "did I drink water",
            "how long do elephants live", "how much time is left on my timer", "what's next Tuesday", "what should I do for my birthday", "what else can you do", "start a story about my day", "I didn't sleep well",
            "skip to the end of the story", "yes but what about tomorrow", "no I said milk not bread", "wait what time is the game", "I think it will rain", "I have a new dog", "we have a lot of homework",
        )) assertTrue("durante: $s", vai(s))
        for ((s, r) in listOf("what's next" to "pack your lunch", "how much time do I have" to "minutes", "what now" to "pack your lunch", "I packed my lunch" to "You did it", "no I didn't" to "took that back", "skip it" to "You did it")) comModelo.responder(listOf(s)).let { assertTrue("$s: $it", it.pesquisar == null && r in it.fala) }
    }

    @Test fun `com o modelo, a resposta curta ao passo fica no celular, e a comprida vai para ele`() {
        passar(5, "leo"); passar(120); passar(5, "leo")
        assertTrue("Next: eat breakfast." in comModelo.responder(listOf("yes I did")).fala)
        passar(120); passar(5, "leo")
        assertTrue(comModelo.responder(listOf("not yet")).run { pesquisar == null && !continuar })
        // Without an answer from the model, the open question still stands.
        passar(120); passar(200, "leo")
        rotinas.salvar(rotina); passar(400); passar(5, "leo")
    }

    @Test fun `com o modelo, o passo de conferir nunca sai do celular`() {
        rotinas.salvar(rotina.copy(passos = listOf(PassoDaRotina("Feed the fish", conferir = true), PassoDaRotina("Eat breakfast"))))
        passar(5, "leo")
        for (s in listOf("did I feed the fish", "did I do it already", "have we fed the fish today")) comModelo.responder(listOf(s)).let { assertTrue("$s: $it", it.pesquisar == null && "grown-up" in it.fala) }
        assertTrue("fish" !in rotinas.contarPassos(agora)!!)
        assertEquals("Morning steps today: eat breakfast, not done.", rotinas.contarPassos(agora))
        assertTrue("grown-up" in comModelo.responder(listOf("I'm not sure")).fala)
    }

    @Test fun `sem resposta do modelo as regras simples voltam, e o modelo sabe da rotina`() {
        passar(5, "leo")
        val p = comModelo.responder(listOf("so what do I do after that"))
        assertTrue(p.pesquisar != null)
        val q = comModelo.responder(listOf("okay milo what's next for me on the list now"))
        assertTrue(q.pesquisar != null); assertTrue("Now: get dressed." in comModelo.contar(q, null).fala)
        // The model understood "I put my clothes on" and asks to mark it: the step counts.
        val v = comModelo.responder(listOf("I'm all dressed up")); assertTrue("breakfast" !in comModelo.mao.usar("mark_done", mapOf("what" to "get dressed")).texto)
        comModelo.contar(v, Achado("Great!", true)).let { assertTrue("$it", "Next: eat breakfast." in it.fala && it.atenta && it.reservada) }
        assertTrue("get dressed, done at 7:00 AM; eat breakfast, not done" in comModelo.mao.usar("get_list", mapOf("list" to "done")).texto)
    }

    /** The file was written by the code of 0.12.2. A new format must keep opening this one. */
    @Test fun `abre o que a 0_12_2 guardou, e gravar de novo nao perde nada`() {
        val m = Memoria().apply { l = RotinaTest::class.java.getResource("/rotinas-0.12.2.txt")!!.readText().lines().filter { it.isNotBlank() } }
        val antes = m.l
        val c = CondutorDeRotinas(m)
        val (r, so) = c.rotinas
        assertEquals("Léo & Ana" to listOf(PassoDaRotina("Eat breakfast"), PassoDaRotina("Feed the fish", true), PassoDaRotina("Pack 50% of your lunch + water")), r.nome to r.passos)
        assertEquals(listOf(LocalTime.of(6, 40), LocalTime.of(7, 20), LocalTime.of(6, 50)), listOf(r.comeca, r.sai, r.chama))
        assertEquals(LocalDate.of(2027, 1, 12) to null, so.so to so.sai)
        assertEquals(listOf(true, false, false), c.quadros(LocalDateTime.of(2027, 1, 12, 6, 55)).first { it.id == "r1" }.passos.map { it.feito })
        val s = c.resumo(LocalDate.of(2027, 1, 13))
        assertTrue(s, "VALE em 2027-01-13: Léo & Ana" in s && "Feed the fish (conferir)" in s && "não vale em 2027-01-13: Bia, só em 2027-01-12" in s && "folga de 2027-02-01" in s)
        assertEquals("ler não grava", antes, m.l)
        c.mudarFolga(c.folga); assertEquals(antes, m.l)
    }

    @Test fun `quem ja ouviu o oi do dia comeca a rotina sem outro`() {
        val ouvidos = mutableSetOf<String>()
        val c = CondutorDeRotinas(Memoria(), Random(3), cumprimentar = { id, _ -> ouvidos.add(id) })
        val dia = LocalDate.of(2027, 1, 12)
        for (i in 1..2) c.salvar(Rotina("p1", "Leo", listOf(PassoDaRotina("Eat")), comeca = LocalTime.of(6, 40), sai = LocalTime.of(7, 20), so = dia, id = "r$i"))
        c.salvar(Rotina("p1", "Leo", listOf(PassoDaRotina("Eat")), comeca = LocalTime.of(6, 40), sai = null, so = dia, id = "r3"))
        val falas = (1..3).map { c.comecar("r$it", dia.atTime(6, 45))!!.fala }
        assertTrue("$falas", falas[0].startsWith("Hi, Leo! You have") && falas[1].startsWith("Leo, you have") && falas[2].startsWith("Leo, I have one thing"))
    }
}

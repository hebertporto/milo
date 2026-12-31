package br.casa.robo.conversa

import java.net.URLDecoder
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Someone in the family calendar. [TODOS] is the whole household. */
data class Morador(val id: String, val nome: String, val cor: String, val adulto: Boolean)

/** What to do with what is past its deadline. */
enum class Depois { /** Remind later. */ LEMBRA, /** Só dizer que não foi marcado, sem mandar fazer. */ SO_DIZ, /** Perdeu o sentido. */ ESQUECE }

/** A task from the site: the rule, not each day's turn. */
data class Combinado(
    val id: String, val quem: String, val titulo: String,
    /** What he says, in the middle of the sentence: "it's time for breakfast." */
    val fala: String,
    val hora: LocalTime?, /** After this he no longer calls. */ val ate: LocalTime?,
    val dias: Set<DayOfWeek>, /** Only valid on this date, instead of [dias]. */ val data: LocalDate? = null,
    val depois: Depois = Depois.LEMBRA, /** Tell an adult if it was not done. */ val contar: Boolean = false,
    val pulaFolga: Boolean = false, /** Calls even with him asleep. */ val acorda: Boolean = false,
    val mudadaEm: Instant? = null,
)

data class Limites(val chamadas: Int = 2, val intervalo: Long = 3, val tardios: Int = 2, val dorme: LocalTime = LocalTime.of(20, 0), val acorda: LocalTime = LocalTime.of(6, 40))

/** The calendar as the Mac mini sent it. The phone keeps a copy and carries on alone without a network. */
data class Agenda(val moradores: List<Morador>, val tarefas: List<Combinado>, val folgas: List<Folga> = emptyList(), val limites: Limites = Limites())

/** One line of the record. The [id] is born here: sending twice does not count twice. */
data class Fato(val id: String, val quando: String, val dia: LocalDate, val tarefa: String, val quem: String, val oQue: String, val por: String, val nota: String = "")

/** What the Mac mini knows about one of today's tasks: it may have been marked on the site. */
data class Sabido(val chamadas: List<LocalTime>, val feitaEm: LocalDateTime?)

data class BotaoDaTarefa(val id: String, val titulo: String, val nome: String, val cor: String, val linha: String, val feita: Boolean)
data class SinalDaPessoa(val id: String, val nome: String, val cor: String, val quantas: Int)
/** What the screen shows of the day. Buttons and signs never appear together. */
data class PainelDoDia(val botoes: List<BotaoDaTarefa> = emptyList(), val mais: Int = 0, val titulo: String? = null, val sinais: List<SinalDaPessoa> = emptyList())

/**
 * The family's day on the phone: when to call, when to remind later and when to be quiet. Only arithmetic with the clock, no AI, and everything
 * with the time coming from outside, so a whole morning can be tested in an instant. Whoever speaks, draws and uses the network stays outside.
 */
class DiaDaCasa(private val guarda: Guarda, private val registrar: (String) -> Unit = {}, private val zona: () -> ZoneId = ZoneId::systemDefault) {
    private enum class Estado { ABERTA, FEITA, PERDIDA }
    private class Vez(var estado: Estado) {
        val chamadas = mutableListOf<LocalTime>()
        var feitaEm: LocalDateTime? = null
        /** Why he could not call. */
        var impedido: String? = null
    }
    /** Today's late reminders for one person. */
    private class Tardio { var manha = false; var tarde = false; var ultimo: LocalDateTime? = null }

    var agenda: Agenda? = null
        private set
    private var dia: LocalDate = LocalDate.MIN
    private var desde: LocalDateTime? = null
    private val vezes = LinkedHashMap<String, Vez>()
    private val tardios = HashMap<String, Tardio>()
    /** What was already told to an adult. */
    private val contadas = mutableSetOf<String>()
    private val fila = LinkedHashMap<String, Fato>()

    /** Done just now: the button stays a few seconds, to undo. */
    private val recentes = HashMap<String, LocalDateTime>()
    /** Someone's list, opened on screen by a late reminder or by the corner sign. */
    private var aberta: Pair<String, LocalDateTime>? = null
    /** The last call's tasks, for a "done" with nothing else. */
    private var citadas: Pair<List<String>, LocalDateTime>? = null
    private var ultimaPorVoz: Pair<String, LocalDateTime>? = null

    init {
        for (l in guarda.ler()) runCatching {
            val c = l.split("\t").map { URLDecoder.decode(it, "UTF-8") }
            when (c[0]) {
                "desde" -> desde = LocalDateTime.parse(c[1])
                "dia" -> dia = LocalDate.parse(c[1])
                "vez" -> vezes[c[1]] = Vez(Estado.valueOf(c[2])).apply { c[3].split(",").filter { it.isNotEmpty() }.mapTo(chamadas, LocalTime::parse); feitaEm = c[4].ifEmpty { null }?.let(LocalDateTime::parse) }
                "tardio" -> tardios[c[1]] = Tardio().apply { manha = c[2].toBoolean(); tarde = c[3].toBoolean(); ultimo = c[4].ifEmpty { null }?.let(LocalDateTime::parse) }
                "contada" -> contadas += c[1]
                "fato" -> fila[c[1]] = Fato(c[1], c[2], LocalDate.parse(c[3]), c[4], c[5], c[6], c[7], c[8])
            }
        }
    }

    private fun gravar() {
        fun linha(vararg v: Any?) = v.joinToString("\t") { URLEncoder.encode(it?.toString().orEmpty(), "UTF-8") }
        val tudo = listOfNotNull(desde?.let { linha("desde", it) }, linha("dia", dia)) +
            vezes.map { (id, v) -> linha("vez", id, v.estado, v.chamadas.joinToString(","), v.feitaEm) } +
            tardios.map { (id, t) -> linha("tardio", id, t.manha, t.tarde, t.ultimo) } + contadas.map { linha("contada", it) } +
            fila.values.map { linha("fato", it.id, it.quando, it.dia, it.tarefa, it.quem, it.oQue, it.por, it.nota) }
        // Without saving, he goes on with what is in memory: silencing the morning because of the disk would be worse.
        try { guarda.gravar(tudo) } catch (e: java.io.IOException) { registrar("o dia não foi gravado: ${e.javaClass.simpleName}") }
    }

    // ---- Calendar

    /** The saved copy, when the app opens. */
    fun abrir(a: Agenda) { agenda = a }

    /**
     * The new calendar, with what the Mac mini already knows of today. What the phone has not managed to report yet is worth more than what it says.
     */
    fun receber(a: Agenda, dia: LocalDate, sabidos: Map<String, Sabido>, agora: LocalDateTime) {
        virar(agora)
        agenda = a
        if (desde == null) desde = agora
        if (dia == this.dia) for ((id, s) in sabidos) {
            if (fila.values.any { it.tarefa == id && it.dia == dia }) continue
            val v = vezes[id]
            if (s.feitaEm != null && v?.estado != Estado.FEITA) (v ?: nova(id)).run { estado = Estado.FEITA; feitaEm = s.feitaEm }
            else if (s.feitaEm == null && v?.estado == Estado.FEITA) desmarcar(id, agora)
            if (s.chamadas.size > (vezes[id]?.chamadas?.size ?: 0)) (vezes[id] ?: nova(id)).chamadas.run { clear(); addAll(s.chamadas) }
        }
        gravar()
    }

    /** What is left to report to the Mac mini, oldest to newest. */
    fun paraEnviar(ate: Int = 40): List<Fato> = fila.values.take(ate)
    fun enviados(ids: Collection<String>) { if (fila.keys.removeAll(ids.toSet())) gravar() }

    private fun anotar(r: Combinado, oQue: String, por: String, agora: LocalDateTime, nota: String = "") {
        val f = Fato(UUID.randomUUID().toString(), agora.atZone(zona()).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), agora.toLocalDate(), r.id, r.quem, oQue, por, nota)
        fila[f.id] = f
        // Weeks without the Mac mini: keeps the newest.
        while (fila.size > MAIOR_FILA) fila.remove(fila.keys.first())
    }

    private fun virar(agora: LocalDateTime) {
        if (agora.toLocalDate() == dia) return
        dia = agora.toLocalDate()
        vezes.clear(); tardios.clear(); contadas.clear(); recentes.clear(); aberta = null; citadas = null; ultimaPorVoz = null
        gravar()
    }

    private fun nova(id: String) = Vez(Estado.ABERTA).also { vezes[id] = it }
    private fun Combinado.valeEm(d: LocalDate) = if (data != null) data == d else d.dayOfWeek in dias && !(pulaFolga && agenda!!.folgas.any { d in it })
    private fun dorme(h: LocalTime) = agenda!!.limites.run { if (dorme > acorda) h >= dorme || h < acorda else h >= dorme && h < acorda }
    private fun hoje() = agenda?.tarefas.orEmpty().filter { it.valeEm(dia) }
    private fun morador(id: String) = agenda!!.moradores.find { it.id == id } ?: Morador(id, if (id == TODOS) "Everyone" else "Someone", "#d9e3e6", true)
    private fun regra(id: String) = agenda?.tarefas?.find { it.id == id }
    private fun Combinado.inicio() = dia.atTime(hora)
    private fun Combinado.fim() = maxOf(ate ?: LocalTime.MAX, hora!!.plusMinutes(1).takeIf { it > hora } ?: LocalTime.MAX).let(dia::atTime)
    private fun estado(r: Combinado) = vezes[r.id]?.estado
    /** Created or changed after its time, or from before the phone knew the calendar: starts the next day. */
    private fun Combinado.chegouTarde() = listOfNotNull(mudadaEm?.atZone(zona())?.toLocalDateTime(), desde).any { it > inicio() }

    // ---- Calling on time

    /**
     * Moves with the clock. Call always, a few times per second: only returns something when it is time to speak, and the line counts as said.
     * @param impedimento why he cannot speak now, or null if he can.
     */
    fun andar(agora: LocalDateTime, impedimento: String? = null): Resposta? {
        if (agenda == null) return null
        virar(agora)
        val l = agenda!!.limites
        val lista = hoje().filter { it.hora != null }
        val chamar = mutableListOf<Combinado>()
        var mudou = false
        for (r in lista) {
            var v = vezes[r.id]
            if (agora < r.inicio()) continue
            if (v == null) {
                if (r.chegouTarde() && agora >= r.fim()) continue
                val passou = agora >= r.fim().plus(FOLGA_DO_BOTAO)
                val dormia = dorme(r.hora!!) && !r.acorda
                v = nova(r.id); mudou = true
                if (dormia || passou) {
                    v.estado = Estado.PERDIDA
                    anotar(r, "mute", "milo", agora, if (dormia) "he sleeps at that time" else "the app was not running")
                    registrar("tarefa sem chamada: ${if (dormia) "hora de dormir" else "app fechado"}")
                    continue
                }
            }
            if (v.estado != Estado.ABERTA) continue
            // After the deadline he goes quiet. The button stays a few more minutes.
            if (agora >= r.fim().plus(FOLGA_DO_BOTAO)) {
                v.estado = Estado.PERDIDA; mudou = true
                if (v.chamadas.isEmpty()) anotar(r, "mute", "milo", agora, v.impedido ?: "the app was not running")
                registrar("tarefa sem resposta: o prazo acabou, ${v.chamadas.size} chamadas")
                continue
            }
            val ultima = v.chamadas.lastOrNull()?.let(dia::atTime)
            if (agora >= r.fim() || v.chamadas.size >= l.chamadas || agora < r.inicio().plusMinutes(l.intervalo * v.chamadas.size) || ultima != null && agora < ultima.plusMinutes(l.intervalo)) continue
            // Does not repeat if the same person is about to be called: the next call mentions what was left.
            if (ultima != null && lista.any { it.id != r.id && it.quem == r.quem && it.inicio() > agora && it.inicio() <= agora.plus(LOGO) && estado(it) != Estado.FEITA && (!dorme(it.hora!!) || it.acorda) }) continue
            if (impedimento != null) { v.impedido = impedimento; continue }
            chamar += r
        }
        if (chamar.isEmpty()) { if (mudou) gravar(); return null }
        val primeira = chamar.all { vezes[it.id]!!.chamadas.isEmpty() }
        val fala = frase(chamar, primeira)
        val h = agora.toLocalTime().withNano(0)
        for (r in chamar) { vezes[r.id]!!.chamadas += h; anotar(r, "called", "milo", agora) }
        for (r in lista) if (r !in chamar && estado(r) == Estado.ABERTA && chamar.any { it.quem == r.quem }) { vezes[r.id]!!.chamadas += h; anotar(r, "mentioned", "milo", agora) }
        citadas = chamar.map { it.id } to agora
        aberta = null
        gravar()
        registrar("chamou: ${chamar.size} tarefa(s), ${if (primeira) "primeira vez" else "de novo"}")
        return Resposta(fala, if (primeira) Tom.NORMAL else Tom.PREOCUPADO, atenta = true, reservada = true)
    }

    /** Someone just called by name already got the day's hello. */
    fun chamadosAgora(): List<Morador> = citadas?.first.orEmpty().mapNotNull(::regra).map { morador(it.quem) }.distinct()

    private fun frase(chamar: List<Combinado>, primeira: Boolean): String {
        val por = chamar.groupBy { it.quem }
        fun texto(quem: String): String {
            val sobra = hoje().filter { it.quem == quem && it.hora != null && estado(it) == Estado.ABERTA && it !in chamar }
            return por.getValue(quem).joinToString(" And ") { it.fala } + when { sobra.size > 2 -> " And ${sobra.size} more are still open."; sobra.isNotEmpty() -> " Still open: ${Falas.lista(sobra.map(::baixo))}."; else -> "" }
        }
        fun nome(quem: String) = if (quem == TODOS) "everyone" else morador(quem).nome
        val so = por.keys.singleOrNull() ?: return por.keys.joinToString(" ") { "${maiuscula(nome(it))}, ${texto(it)}" }
        return when {
            so == TODOS -> "Hey everyone, ${texto(so)}"
            primeira -> "Hey ${nome(so)}, are you there? ${maiuscula(texto(so))}"
            else -> "${nome(so)}, me again. ${maiuscula(texto(so))}"
        }
    }
    private fun baixo(r: Combinado) = r.titulo.replaceFirstChar(Char::lowercase)
    private fun maiuscula(s: String) = s.replaceFirstChar(Char::uppercase)

    // ---- Reminding later

    /** What is left of the day for this person and still counts. What belongs to the whole home stays with the adults. */
    private fun ficou(quem: String): List<Combinado> = hoje().filter { r ->
        (r.quem == quem || r.quem == TODOS && morador(quem).adulto) && if (r.hora != null) estado(r) == Estado.PERDIDA && r.depois != Depois.ESQUECE else estado(r) != Estado.FEITA
    }

    /**
     * The camera recognized someone: what to remind, or nothing. The answer counts as said. Once in the morning and once after noon, at most.
     * @param nome as in the face enrollment. The calendar has its own numbers, and the name links the two.
     * @param reservado it is fine to mention what belongs only to this person.
     */
    fun lembrar(nome: String, reservado: Boolean, comOi: Boolean, agora: LocalDateTime): Resposta? {
        if (agenda == null) return null
        virar(agora)
        val quem = agenda!!.moradores.find { it.id != TODOS && it.nome.simples() == nome.simples() } ?: return null
        if (!reservado || dorme(agora.toLocalTime()) || vezes.values.any { it.estado == Estado.ABERTA }) return null
        val dela = ficou(quem.id)
        val dosOutros = if (!quem.adulto) emptyList() else hoje().filter { it.contar && it.quem != quem.id && it.quem != TODOS && it.hora != null && estado(it) == Estado.PERDIDA && it.id !in contadas }
        val t = tardios.getOrPut(quem.id) { Tardio() }
        val manha = agora.hour < 12
        val fim = dela.maxOfOrNull { if (it.hora != null) it.fim() else LocalDateTime.MIN }
        val pode = fim != null && agora >= (if (fim == LocalDateTime.MIN) fim else fim.plus(ESPERA)) && !(if (manha) t.manha else t.tarde) &&
            listOf(t.manha, t.tarde).count { it } < agenda!!.limites.tardios && t.ultimo?.let { agora < it.plus(ENTRE) } != true
        if (!pode && dosOutros.isEmpty()) return null
        val falar = if (pode) dela.filter { it.depois != Depois.SO_DIZ || it.hora == null } else emptyList()
        val dizer = if (pode) dela - falar.toSet() else emptyList()
        val texto = listOfNotNull(
            when { falar.size > 3 -> "you still have ${falar.size} things to finish today."; falar.isNotEmpty() -> "don't forget, still open today: ${Falas.lista(falar.map(::baixo))}."; else -> null },
            dizer.takeIf { it.isNotEmpty() }?.let { "${maiuscula(Falas.lista(it.map(::baixo)))} ${if (it.size == 1) "was" else "were"} not checked today." },
            dosOutros.takeIf { it.isNotEmpty() }?.groupBy { it.quem }?.map { (q, l) -> "${morador(q).nome}: ${Falas.lista(l.map(::baixo))} ${if (l.size == 1) "was" else "were"} not checked today." }?.joinToString(" "),
        ).joinToString(" ")
        if (pode) {
            if (manha) t.manha = true else t.tarde = true
            t.ultimo = agora
            dela.forEach { anotar(it, "nudged", "milo", agora) }
            aberta = quem.id to agora.plus(LISTA_NA_TELA)
            citadas = dela.map { it.id } to agora
        }
        dosOutros.forEach { contadas += it.id }
        gravar()
        registrar("lembrou mais tarde: ${dela.size} pendente(s), ${dosOutros.size} de outra pessoa")
        return Resposta((if (comOi) "${Falas.saudacao(agora.toLocalTime())}, ${quem.nome}! ${maiuscula(texto)}" else "${quem.nome}, $texto"), Tom.NORMAL, continuar = pode && falar.isNotEmpty(), atenta = true, reservada = true)
    }

    // ---- Completing

    /** The tap on the button: completes, or undoes what was already done. */
    fun tocar(id: String, agora: LocalDateTime): Resposta? {
        val r = regra(id) ?: return null
        virar(agora)
        aberta = aberta?.let { it.first to agora.plus(LISTA_NA_TELA) }
        if (estado(r) == Estado.FEITA) { desmarcar(id, agora); anotar(r, "undone", "screen", agora); gravar(); return null }
        return completar(listOf(r), "screen", agora)
    }

    private fun completar(quais: List<Combinado>, por: String, agora: LocalDateTime): Resposta {
        for (r in quais) {
            (vezes[r.id] ?: nova(r.id)).run { estado = Estado.FEITA; feitaEm = agora }
            recentes[r.id] = agora.plus(DESFAZER)
            anotar(r, "done", por, agora)
        }
        citadas = citadas?.let { (ids, q) -> (ids - quais.map { it.id }.toSet()) to q }
        gravar()
        registrar("feita: ${quais.size}, $por")
        val quem = quais.map { it.quem }.distinct().singleOrNull()
        val sobra = hoje().any { estado(it) == Estado.ABERTA } || aberta?.let { ficou(it.first).isNotEmpty() } == true
        return Resposta(if (!sobra) "That's everything. Great job!" else if (quem == null || quem == TODOS) "Nice!" else "Nice, ${morador(quem).nome}!", Tom.FELIZ, continuar = false, reservada = true)
    }

    private fun desmarcar(id: String, agora: LocalDateTime) {
        val r = regra(id); val v = vezes[id] ?: return
        recentes.remove(id)
        v.feitaEm = null
        // Marked before its time: waits for it again.
        if (r?.hora == null || agora < r.inicio()) vezes.remove(id)
        else v.estado = if (agora >= r.fim().plus(FOLGA_DO_BOTAO)) Estado.PERDIDA else Estado.ABERTA
    }

    /** The corner sign: shows the person's list for a few seconds. */
    fun mostrar(quem: String, agora: LocalDateTime) { aberta = quem to agora.plus(LISTA_NA_TELA) }

    /** There is a task at this time: it is day, even if he should still be asleep. */
    fun vale(agora: LocalDateTime): Boolean = agenda != null && agora.toLocalDate() == dia && hoje().any {
        it.hora != null && (!dorme(it.hora) || it.acorda) && estado(it) != Estado.FEITA && estado(it) != Estado.PERDIDA && agora >= it.inicio() && agora < it.fim().plus(FOLGA_DO_BOTAO)
    }

    /** The next time he needs the screen on. */
    fun proximaHora(agora: LocalDateTime): LocalDateTime? = agenda?.let { a ->
        (0L..7L).firstNotNullOfOrNull { n ->
            val d = agora.toLocalDate().plusDays(n)
            a.tarefas.filter { it.valeEm(d) && it.hora != null && (!dorme(it.hora) || it.acorda) && !(d == dia && estado(it) == Estado.FEITA) }.map { d.atTime(it.hora) }.filter { it > agora }.minOrNull()
        }
    }

    // ---- Screen

    fun painel(agora: LocalDateTime): PainelDoDia {
        if (agenda == null || agora.toLocalDate() != dia) return PainelDoDia()
        val lista = hoje()
        val abertas = lista.filter { estado(it) == Estado.ABERTA && it.hora != null }
        val vivas = (abertas + lista.filter { r -> estado(r) == Estado.FEITA && recentes[r.id]?.let { agora < it } == true }).toMutableList()
        var titulo: String? = null
        aberta?.takeIf { agora < it.second && abertas.isEmpty() }?.let { (quem, _) ->
            ficou(quem).forEach { if (it !in vivas) vivas += it }
            if (vivas.isNotEmpty()) titulo = "${morador(quem).nome}, still open today"
        }
        if (vivas.isEmpty()) return PainelDoDia(sinais = if (dorme(agora.toLocalTime())) emptyList() else agenda!!.moradores.mapNotNull { m ->
            val n = if (m.id == TODOS) 0 else ficou(m.id).count { it.quem == m.id }
            (if (m.id == TODOS) hoje().count { it.quem == TODOS && (if (it.hora != null) estado(it) == Estado.PERDIDA && it.depois != Depois.ESQUECE else estado(it) != Estado.FEITA) } else n).takeIf { it > 0 }?.let { SinalDaPessoa(m.id, m.nome, m.cor, it) }
        })
        // One from each person first, the youngest in front; then the rest.
        val ordem = vivas.sortedByDescending { it.hora ?: LocalTime.MIN }
        val primeiros = ordem.distinctBy { it.quem }.sortedBy { r -> agenda!!.moradores.indexOfFirst { it.id == r.quem } }
        val todas = primeiros + (ordem - primeiros.toSet())
        return PainelDoDia(todas.take(NA_TELA).map { r ->
            val m = morador(r.quem); val e = estado(r)
            val linha = when { e == Estado.FEITA -> "Done"; r.hora == null -> "Any time today"; e == Estado.PERDIDA -> if (r.depois == Depois.SO_DIZ) "Not checked" else "From ${relogio(r.hora)}"; else -> relogio(r.hora) }
            BotaoDaTarefa(r.id, r.titulo, m.nome, m.cor, linha, e == Estado.FEITA)
        }, (todas.size - NA_TELA).coerceAtLeast(0), titulo)
    }
    private fun relogio(h: LocalTime) = "%d:%02d".format((h.hour + 11) % 12 + 1, h.minute)

    // ---- Voice

    /**
     * What they said, if it is about a calendar task. Null: not from here.
     * @param comEstranho there is someone he does not know: only the "done" of whoever was just called counts.
     */
    internal fun ouvir(dito: String, pedido: Pedido, agora: LocalDateTime, comEstranho: Boolean = false): Resposta? {
        if (agenda == null || agora.toLocalDate() != dia) return null
        val esperando = citadas?.takeIf { agora < it.second.plus(RESPONDER) }?.first.orEmpty().mapNotNull(::regra).filter { estado(it) != Estado.FEITA }
        if (pedido == Pedido.Desfazer) ultimaPorVoz?.takeIf { agora < it.second.plus(RESPONDER) }?.let { (id, _) ->
            ultimaPorVoz = null
            desmarcar(id, agora); regra(id)?.let { anotar(it, "undone", "voice", agora) }; gravar()
            return Resposta("Okay, I put it back.", continuar = false, reservada = true)
        }
        if (esperando.isNotEmpty()) {
            if (pedido == Pedido.Concluir(null) || Ingles.so(dito, SIM)) return if (esperando.size == 1) porVoz(esperando, agora)
                else Resposta("Great! Tap each one on my screen, so I get it right.", Tom.FELIZ, continuar = false, reservada = true).also { mostrar(esperando[0].quem, agora) }
            if (Ingles.so(dito, NAO)) { citadas = null; return Resposta("Okay!", continuar = false, reservada = true) }
        }
        return (pedido as? Pedido.Concluir)?.alvo?.takeUnless { comEstranho }?.let { fizeram(it, agora) }
    }

    /** "I brushed my teeth": searches among today's that are not done yet. */
    internal fun fizeram(oQue: String, agora: LocalDateTime): Resposta? {
        if (agenda == null || agora.toLocalDate() != dia) return null
        val achadas = hoje().filter { estado(it) != Estado.FEITA && Palavras.falaDe(oQue, it.titulo) }
        val r = achadas.singleOrNull() ?: achadas.filter { estado(it) == Estado.ABERTA }.let { l ->
            if (l.isEmpty() && achadas.isEmpty()) return null
            l.singleOrNull() ?: return Resposta("Great! Who did it? Tap the name on my screen.", Tom.FELIZ, continuar = false, reservada = true).also { achadas.firstOrNull()?.let { mostrar(it.quem, agora) } }
        }
        return porVoz(listOf(r), agora)
    }

    private fun porVoz(quais: List<Combinado>, agora: LocalDateTime) = completar(quais, "voice", agora).also { ultimaPorVoz = quais.last().id to agora }

    /** The calendar in full, for the model to answer what is left. */
    fun contar(agora: LocalDateTime, d: LocalDate = agora.toLocalDate()): String? {
        if (agenda == null) return null
        val l = agenda!!.tarefas.filter { it.valeEm(d) }.sortedBy { it.hora ?: LocalTime.MAX }.ifEmpty { return null }
        return "Family calendar for ${if (d == agora.toLocalDate()) "today" else Falas.dia(d, agora.toLocalDate())}: " + l.joinToString("; ") { r ->
            "${morador(r.quem).nome}: ${r.titulo}" + r.hora?.let { " at ${Falas.hora(it)}" }.orEmpty() + if (d == dia && estado(r) == Estado.FEITA) ", done" else if (d == dia && estado(r) == Estado.PERDIDA) ", not done yet" else ""
        } + "."
    }

    /** What is left today, for him to say. */
    internal fun faltaHoje(agora: LocalDateTime): String? {
        if (agenda == null || agora.toLocalDate() != dia) return null
        val l = hoje().filter { estado(it) != Estado.FEITA && !(estado(it) == Estado.PERDIDA && it.depois == Depois.ESQUECE) }.sortedBy { it.hora ?: LocalTime.MAX }
        if (l.isEmpty()) return if (hoje().isEmpty()) null else "Everything on today's family calendar is done."
        return "On today's family calendar: " + l.take(6).joinToString("; ") { r -> "${morador(r.quem).nome}, ${baixo(r)}" + r.hora?.let { " at ${Falas.hora(it)}" }.orEmpty() } + (if (l.size > 6) "; and ${l.size - 6} more" else "") + "."
    }

    /** The day as it is, to check over the cable. Without names or titles. */
    fun resumo(agora: LocalDateTime): String {
        val a = agenda ?: return "calendário: ainda não recebido"
        virar(agora)
        return "calendário: ${a.tarefas.size} tarefas, ${hoje().size} hoje, ${Estado.entries.joinToString { e -> "${e.name.lowercase()} ${vezes.values.count { it.estado == e }}" }}, ${fila.size} fatos por enviar, próxima ${proximaHora(agora) ?: "nenhuma"}"
    }

    companion object {
        const val TODOS = "all"
        private const val NA_TELA = 3
        private const val MAIOR_FILA = 1_000
        /** The button continues after the deadline. */
        private val FOLGA_DO_BOTAO = Duration.ofMinutes(5)
        private val LOGO = Duration.ofMinutes(10)
        /** Someone leaving home does not want to hear what was left. */
        private val ESPERA = Duration.ofMinutes(30)
        private val ENTRE = Duration.ofHours(1)
        private val DESFAZER = Duration.ofSeconds(5)
        private val LISTA_NA_TELA = Duration.ofSeconds(22)
        private val RESPONDER = Duration.ofMinutes(3)
        private const val SIM = "(?:yes|yeah|yep|yup|sure|of course|okay|ok)(?: (?:i did|it is|it's done|done|i'm done|all done))?|i did|done|all done|finished"
        private const val NAO = "(?:no|nope|not yet|almost|later|in a (?:minute|second)|one (?:minute|second)|wait|i'm going|i am going|i'm coming)(?: (?:not yet|wait))?"
    }
}

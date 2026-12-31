package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"slices"
	"strings"
	"sync"
	"time"
)

// Ferramenta has the shape of an MCP tool: name, description and input schema. The computer's own tools bring `usar`; the phone's
// arrive described in each conversation, and the phone runs them, with its own rules.
type Ferramenta struct {
	Nome      string          `json:"name"`
	Descricao string          `json:"description"`
	Entrada   json.RawMessage `json:"inputSchema"`
	usar      func(ctx context.Context, args map[string]any) (Resultado, error)
}

// Resultado is what a tool returns.
type Resultado struct {
	Texto string `json:"text"`
	// Pronto: the text is already the spoken line. For anything recorded or checked, which the model must not retell.
	Pronto bool `json:"final"`
	// Sabe is false when the tool found nothing or may not answer.
	Sabe bool `json:"known"`
}

// Chamada is the model asking for a tool.
type Chamada struct {
	Nome string         `json:"name"`
	Args map[string]any `json:"arguments"`
}

type recado struct {
	Papel    string   `json:"role"`
	Texto    string   `json:"content"`
	Chamadas []pedida `json:"tool_calls,omitempty"`
	De       string   `json:"tool_name,omitempty"`
}

type pedida struct {
	Funcao Chamada `json:"function"`
}

// Passo is what goes back to the phone: a spoken line, or tools only the phone can use.
type Passo struct {
	Resposta
	Id     string    `json:"id,omitempty"`
	Chamar []Chamada `json:"call,omitempty"`
	// Turno is this conversation's number in memory: with it, the phone can report that it said something else.
	Turno  string `json:"turn,omitempty"`
	usadas int
}

// Agente lets the model interpret the sentence, choose tools and answer. The checks stay outside the model.
type Agente struct {
	*Cerebro
	mu      sync.Mutex
	abertas map[string]*conversa
	// aoUsar reports every tool used on this computer, for the tests.
	aoUsar  func(Chamada)
	Memoria *Memoria
	// The phone's tools and the file they are kept in.
	dele   []Ferramenta
	guarda string
}

type conversa struct {
	recados   []recado
	doCelular []Ferramenta
	frase     string
	inicio    time.Time
	usos      []Uso
	avisos    []string
	// There is a stranger in view: nothing from earlier conversations.
	comEstranho bool
	// The sentence came over the cable: a separate memory from the one the family hears.
	teste bool
	// It may not have been meant for him. Then whatever he does not understand is not kept in memory.
	talvezEngano bool
	usadas       []string
	resultados   []Resultado
	pendentes    []Chamada
	voltas       int
	agora        time.Time
	apagou       bool
	// How many times the model promised without doing, or denied something he can do.
	promessas, negacoes int
	// literal: something the phone returned is sensitive, such as a medicine reminder. The model does not retell it: the phone's text stands.
	literal bool
	ate     time.Time
}

const (
	voltasMaximas = 6
	esperaCelular = time.Minute
)

const pedirAgente = `You are Milo, a cheerful robot who lives in a family's kitchen. You hear people through a microphone, so words can be misheard, broken or in a child's grammar. Work out what the person means and help them. A word that does not fit is probably a similar one that does: "I have some tests on my agenda" is about tasks, "set a timber" is about a timer.

Every time you hear something, call a tool. Pick it by what the person needs, not by the words they use. "You" means you, the robot. You may call more than one tool when they ask for more than one thing.
Anything about earlier talks, what you can do, the weather, the outdoors or what to wear, the family's reminders and shopping, your own body and connection, or a fact about the world has its own tool. Only when no other tool fits, call talk: to greet, tell jokes and riddles, chat, comfort, do sums, or say the time and date. In talk, never say that you did something, and never offer to look something up: use the tool instead.
To set a timer, save a task or reminder, or change a list, you must call its tool: saying it does not make it happen. If only one detail is missing, such as how many minutes, ask just for that, and when they answer, call the tool. A task, a chore and a reminder are the same thing here.
What you can do: set timers, even several at once with names, cancel them and tell how much time is left; save, read and finish reminders and tasks; keep the shopping list; tell the weather; look up facts; tell stories and jokes; do sums; tell the time; say how your battery and Wi-Fi are; and remember what people asked you this past week. Never say that you have no memory.
You think with the help of the family's home computer, and you are connected to it right now.
What you can't do yet: play music or videos, call or text people, buy things, control lights, open websites or calendars. If they want one of those, say that you can't do that yet.
When a tool gives you its result, answer the person with it. What phone_status says is about you, so answer with "I" and "my".

Speak as a voice: one or two short, warm sentences in plain English. No lists, symbols or emoji.`

// Preparar makes the model read the instructions and tools before anyone speaks: about 2,000 tokens, 3 to 4 s on the Mac mini.
// Ollama only reuses what it has read up to a point where two conversations already diverged. That is why there are two, different from the first word.
func (a *Agente) Preparar(ctx context.Context) error {
	dele := a.doCelular()
	if len(dele) == 0 {
		return nil
	}
	c := &conversa{}
	todas := append(append(a.ferramentas(), a.lembrancas(c)...), dele...)
	for _, dito := range []string{"Hi.", "(It is"} {
		if _, err := a.conversar(ctx, []recado{{Papel: "system", Texto: pedirAgente}, {Papel: "user", Texto: dito}}, todas, nil, 1, 0); err != nil && !errors.Is(err, errConfuso) {
			return err
		}
	}
	return nil
}

// doCelular are the tools the phone described last time, also after a restart.
func (a *Agente) doCelular() []Ferramenta {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.dele == nil && a.guarda != "" {
		lerJSON(a.guarda, &a.dele)
	}
	return a.dele
}

func (a *Agente) conhecer(fs []Ferramenta) {
	novo, _ := json.Marshal(fs)
	velho, _ := json.Marshal(a.doCelular())
	if len(fs) == 0 || string(novo) == string(velho) {
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	a.dele = fs
	if a.guarda != "" {
		if err := gravarJSON(a.guarda, fs); err != nil {
			log.Print("warning: ", err)
		}
	}
}

// Falar starts a conversation with a heard sentence.
func (a *Agente) Falar(ctx context.Context, frase string, antes []Turno, doCelular []Ferramenta, agora time.Time) (Passo, error) {
	return a.Ouvir(ctx, frase, antes, doCelular, agora, Situacao{})
}

// Situacao is what the phone reports about the moment it heard the sentence.
type Situacao struct {
	// There is an unknown face in view.
	ComEstranho bool
	// The sentence came over the cable: a separate memory from the one the family hears.
	Teste bool
	// He may have woken up by mistake: the words may come from other people talking to each other.
	TalvezEngano bool
	// What else the microphone may have heard, from the most likely version to the least.
	Outras []string
}

const talvezEngano = `
(You may have woken up by mistake. People at home may be speaking another language with each other, and then the microphone writes random English words that do not fit together. Or they speak English to each other, not to you. If this is not clearly a question, a request or a greeting for you, call not_understood. Never guess and never ask what they meant.)`

// outrasVersoes joins the ones that change a word. Case and punctuation do not count.
func outrasVersoes(frase string, outras []string) string {
	ja := map[string]bool{soPalavras(frase): true}
	var r []string
	for _, o := range outras {
		if p := soPalavras(o); p != "" && !ja[p] && len(r) < 3 {
			ja[p] = true
			r = append(r, fmt.Sprintf("%q", cortar(strings.TrimSpace(o), 200)))
		}
	}
	return strings.Join(r, " or ")
}

func soPalavras(s string) string {
	return strings.Join(rePalavra.FindAllString(strings.ToLower(s), -1), " ")
}

// Ouvir is Falar that knows whether a stranger is in view: in front of one, only the last two minutes of conversation count.
func (a *Agente) Ouvir(ctx context.Context, frase string, antes []Turno, doCelular []Ferramenta, agora time.Time, s Situacao) (Passo, error) {
	frase = strings.TrimSpace(frase)
	if delicado(frase + "\n" + strings.Join(s.Outras, "\n")) {
		c := &conversa{inicio: time.Now(), teste: s.Teste}
		return a.lembrar(c, c.dizer(Resposta{Fala: adulto, Motivo: motivoDelicado})), nil
	}
	limite := conversaRecente
	if s.ComEstranho {
		limite = 2 * time.Minute
	}
	c := &conversa{doCelular: doCelular, frase: frase, inicio: time.Now(), comEstranho: s.ComEstranho, teste: s.Teste, talvezEngano: s.TalvezEngano, recados: []recado{{Papel: "system", Texto: pedirAgente}}}
	if a.Memoria != nil {
		antes = nil
		c.recados = append(c.recados, a.Memoria.recentes(agora, limite, s.Teste)...)
	}
	c.agora = agora
	for _, t := range antes {
		c.recados = append(c.recados, recado{Papel: "user", Texto: t.Pergunta}, recado{Papel: "assistant", Texto: t.Fala})
	}
	// The time goes with the sentence, not in the instructions: that way Ollama does not reread the instructions every minute.
	dito := fmt.Sprintf("(It is %s.)\n%s", agora.Format("Monday, January 2, 2006, 3:04 PM"), frase)
	if o := outrasVersoes(frase, s.Outras); o != "" {
		dito += "\n(The microphone is not sure. It may also have been: " + o + ". Answer the version that makes the most sense at home.)"
	}
	if s.TalvezEngano {
		dito += talvezEngano
	}
	c.recados = append(c.recados, recado{Papel: "user", Texto: dito})
	if reHabilidades.MatchString(frase) {
		// They asked what he can do, in general: what exists counts, not what the model remembers to mention.
		p := Chamada{Nome: "my_skills", Args: map[string]any{}}
		if a.aoUsar != nil {
			a.aoUsar(p)
		}
		c.anotar(p, Resultado{Texto: habilidades(doCelular), Pronto: true, Sabe: true}, false)
	}
	return a.terminar(ctx, c)
}

// Continuar receives what the phone did with its tools.
func (a *Agente) Continuar(ctx context.Context, id string, r []Resultado) (Passo, error) {
	a.mu.Lock()
	c := a.abertas[id]
	delete(a.abertas, id)
	a.mu.Unlock()
	if c == nil || time.Now().After(c.ate) || len(r) != len(c.pendentes) {
		return Passo{}, errors.New("unknown conversation")
	}
	for i, p := range c.pendentes {
		c.anotar(p, r[i], true)
		c.literal = c.literal || delicado(r[i].Texto)
	}
	c.pendentes = nil
	return a.terminar(ctx, c)
}

// terminar carries the conversation on and, when it reaches a spoken line, saves what happened.
func (a *Agente) terminar(ctx context.Context, c *conversa) (Passo, error) {
	p, err := a.seguir(ctx, c)
	if errors.Is(err, errConfuso) {
		c.avisos = append(c.avisos, err.Error())
		p, err = c.dizer(Resposta{Fala: "Sorry, I got mixed up. Can you say that again?", Motivo: motivoConfuso}), nil
	}
	if err != nil || len(p.Chamar) > 0 {
		return p, err
	}
	return a.lembrar(c, p), nil
}

func (a *Agente) lembrar(c *conversa, p Passo) Passo {
	if a.Memoria == nil || c.apagou {
		return p
	}
	p.Turno = novoId()
	l := Lembranca{Id: p.Turno, Em: time.Now(), Frase: c.frase, Usos: c.usos, Fala: cortar(p.Fala, 600), Motivo: p.Motivo, Segundos: time.Since(c.inicio).Seconds(), Avisos: c.avisos, Teste: c.teste}
	if c.talvezEngano && p.Motivo == motivoNaoEntendido {
		// A conversation that was not with him: nothing that was said is kept.
		l.Frase, l.Fala, l.Usos, l.Avisos = "", "", nil, nil
	}
	if p.Motivo == motivoDelicado || c.literal {
		// Medicine, health, danger: only the fact that there was a conversation and which tool was used is kept.
		l.Frase, l.Fala, l.Usos = "", "", nil
		for _, u := range c.usos {
			l.Usos = append(l.Usos, Uso{Nome: u.Nome, Certo: u.Certo, Celular: u.Celular})
		}
	}
	a.Memoria.Guardar(l, time.Now())
	return p
}

func (c *conversa) anotar(p Chamada, r Resultado, celular bool) {
	nome := p.Nome
	c.usadas = append(c.usadas, nome)
	c.usos = append(c.usos, Uso{nome, p.Args, cortar(r.Texto, 600), r.Sabe, celular})
	c.resultados = append(c.resultados, r)
	c.recados = append(c.recados, recado{Papel: "tool", De: nome, Texto: r.Texto})
}

func (a *Agente) seguir(ctx context.Context, c *conversa) (Passo, error) {
	minhas := append(a.ferramentas(), a.lembrancas(c)...)
	for {
		if p, ok := c.pronta(); ok {
			return p, nil
		}
		if c.voltas++; c.voltas > voltasMaximas {
			return c.dizer(Resposta{Fala: naoSei, Motivo: "voltas demais"}), nil
		}
		m, err := a.conversar(ctx, c.recados, append(append([]Ferramenta{}, minhas...), c.doCelular...), nil, 250, 0.3)
		if err != nil {
			return Passo{}, err
		}
		if fala := soConversa(m); fala != "" {
			if aviso := c.corrigir(fala); aviso != "" {
				c.recados = append(c.recados, *m)
				for range m.Chamadas {
					c.recados = append(c.recados, recado{Papel: "tool", De: "talk", Texto: aviso})
				}
				continue
			}
			return c.conferir(limpar(fala)), nil
		}
		if len(m.Chamadas) == 0 {
			if aviso := c.corrigir(m.Texto); aviso != "" {
				c.recados = append(c.recados, *m, recado{Papel: "user", Texto: "(" + aviso + ")"})
				continue
			}
			return c.conferir(limpar(m.Texto)), nil
		}
		c.recados = append(c.recados, *m)
		for _, p := range m.Chamadas {
			if f := achar(c.doCelular, p.Funcao.Nome); f != nil {
				c.pendentes = append(c.pendentes, p.Funcao)
			} else if f := achar(minhas, p.Funcao.Nome); f != nil {
				if a.aoUsar != nil {
					a.aoUsar(p.Funcao)
				}
				r, err := f.usar(ctx, p.Funcao.Args)
				if err != nil {
					return Passo{}, err
				}
				c.anotar(p.Funcao, r, false)
				c.apagou = c.apagou || f.Nome == "forget_talks" && r.Sabe
			} else {
				c.anotar(p.Funcao, Resultado{Texto: "There is no tool with that name."}, false)
			}
		}
		if len(c.pendentes) > 0 {
			return a.guardar(c)
		}
	}
}

// corrigir returns the warning for the model when the line cannot go out: it says something was done and no tool did it,
// or it denies something he can do. After two attempts, the truth comes out in conferir.
func (c *conversa) corrigir(fala string) string {
	switch {
	case c.semVerAparelho(fala) && c.promessas < 2:
		c.promessas++
		c.avisos = append(c.avisos, "falou da bateria sem olhar: "+cortar(fala, 160))
		return avisoAparelho + c.repetir()
	case c.semOlhar(fala) && c.promessas < 2:
		c.promessas++
		c.avisos = append(c.avisos, "falou das listas sem olhar: "+cortar(fala, 160))
		return avisoConfere + c.repetir()
	case c.semBase(fala) && c.promessas < 2:
		c.promessas++
		c.avisos = append(c.avisos, "prometeu sem fazer: "+cortar(fala, 160))
		return avisoPromessa + c.repetir()
	case negou(fala) && c.negacoes < 1 && len(c.doCelular) > 0 && !c.comEstranho:
		c.negacoes++
		c.avisos = append(c.avisos, "negou o que sabe fazer: "+cortar(fala, 160))
		return avisoNega + c.repetir()
	}
	return ""
}

// repetir reminds the model who it is answering: without this, it sometimes answers the warning.
func (c *conversa) repetir() string {
	return fmt.Sprintf(" Do not talk about this message. The person said: %q", c.frase)
}

// semOlhar: it tells how the timers or lists are, and nothing was looked up in this sentence.
func (c *conversa) semOlhar(fala string) bool {
	return len(c.usos) == 0 && len(c.doCelular) > 0 && descreveu(fala)
}

// semVerAparelho: it talks about its own battery without having looked in this sentence. What it said ten minutes ago no longer counts.
func (c *conversa) semVerAparelho(fala string) bool {
	return !slices.Contains(c.usadas, "phone_status") && achar(c.doCelular, "phone_status") != nil && reMinhaBateria.MatchString(semCurvas(fala))
}

// semBase: the line makes a promise, and neither a tool that acts nor one that remembers was used in this sentence.
func (c *conversa) semBase(fala string) bool {
	if !prometeu(fala) {
		return false
	}
	for _, u := range c.usos {
		if u.Certo && (muda[u.Nome] || u.Nome == "recall" || u.Nome == "keep_in_mind" || u.Nome == "get_list") {
			return false
		}
	}
	return true
}

// lembrancas are the memory tools. They depend on the conversation: in front of a stranger, nothing comes out.
func (a *Agente) lembrancas(c *conversa) []Ferramenta {
	if a.Memoria == nil {
		return nil
	}
	return []Ferramenta{
		{Nome: "recall", Descricao: "Your memory of earlier talks at home: what people asked you, what you did and what you answered. Use it whenever they ask what they said or asked before, what you did, or if you remember something. It goes back one week.",
			Entrada: esquema(`{"day":{"type":"string","enum":["week","today","yesterday","monday","tuesday","wednesday","thursday","friday","saturday","sunday"],"description":"Use week unless they name a day"},"about":{"type":"array","items":{"type":"string"},"description":"If they ask about a subject: its word and up to 5 words with a similar meaning, such as: trip, travel, vacation, flight"}}`, "day"),
			usar: func(ctx context.Context, args map[string]any) (Resultado, error) {
				if c.comEstranho {
					return Resultado{Texto: "I only talk about that with the family.", Pronto: true}, nil
				}
				about := textos(args, "about")
				if len(doAssunto("", about)) > 0 && !a.Memoria.achou(c.frase, about, c.agora, c.teste) {
					// Nobody used those words, but "flying to Argentina" answers "our vacation": the model reads the week's sentences and points.
					r, err := a.porSentido(ctx, c, about)
					return Resultado{Texto: r, Sabe: true}, err
				}
				return Resultado{Texto: a.Memoria.lembrar(texto(args, "day"), c.frase, textos(args, "about"), c.agora, c.teste), Sabe: true}, nil
			}},
		// What he can do comes from here, not from imagination: without this, he only mentioned jokes and the time.
		{Nome: "my_skills", Descricao: "What you can do and can't do yet. Use it whenever they ask what you can do, how you can help, or whether you are able to do something in general.",
			Entrada: esquema(`{}`),
			usar: func(context.Context, map[string]any) (Resultado, error) {
				return Resultado{Texto: "You can: set timers with names, several at once; save tasks and reminders and read them back; keep the shopping list; tell the weather; answer questions about the world; tell stories and jokes; do sums; and remember this past week of talks. You can't yet: play music, call or text people, control lights, open calendars. If they asked in general, name timers, tasks and the shopping list first, then two others, and give one example they can say. If they asked about one thing, answer only about that.", Sabe: true}, nil
			}},
		{Nome: "keep_in_mind", Descricao: "Remembers something they tell you about themselves or the home, such as a favorite color or a name. Not for things to do: those are reminders.",
			Entrada: esquema(`{"fact":{"type":"string"}}`, "fact"),
			usar: func(context.Context, map[string]any) (Resultado, error) {
				// The sentence is already in memory, with the same expiry as the others.
				return Resultado{Texto: "Okay, I'll keep that in mind this week.", Pronto: true, Sabe: true}, nil
			}},
		{Nome: "forget_talks", Descricao: "Erases your whole memory of earlier talks. Only when they clearly ask you to forget everything that was said. It does not change reminders or lists.",
			Entrada: esquema(`{}`),
			usar: func(context.Context, map[string]any) (Resultado, error) {
				if !rePedeEsquecer.MatchString(c.frase) || c.comEstranho {
					return Resultado{Texto: "Not erased: they did not ask to erase your memory. To take one thing off a list, use remove."}, nil
				}
				// A test over the cable never erases the family's memory.
				var err error
				if c.teste {
					_, err = a.Memoria.ApagarTestes(c.agora)
				} else {
					err = a.Memoria.Apagar()
				}
				if err != nil {
					return Resultado{}, err
				}
				return Resultado{Texto: "Okay, I forgot our earlier talks. Your reminders and lists are still there.", Pronto: true, Sabe: true}, nil
			}},
	}
}

// porSentido searches the memory when the words do not match.
func (a *Agente) porSentido(ctx context.Context, c *conversa, about []string) (string, error) {
	const nada = "No talk this week is about that. Say that you don't remember it, and that you only remember one week."
	frases := a.Memoria.frases(c.agora, c.teste, 120)
	if len(frases) == 0 {
		return nada, nil
	}
	var b strings.Builder
	for i, l := range frases {
		fmt.Fprintf(&b, "%d. %s\n", i+1, cortar(l.Frase, 120))
	}
	var r struct{ Lines []int }
	err := a.perguntar(ctx, "You find past sentences that are about a subject. Match by meaning, also when the words are different: a flight to another country is about a vacation. A sentence that only shares a vague mood or type is not a match. Most of the time nothing matches: then answer with an empty list.",
		fmt.Sprintf("Sentences heard this week:\n%s\nQuestion: %s\nSubject: %s\n\nWhich sentence numbers help answer the question?", b.String(), c.frase, strings.Join(about, ", ")),
		esquema(`{"lines":{"type":"array","items":{"type":"integer"},"maxItems":6}}`, "lines"), 60, 0, &r)
	if err != nil {
		if ctx.Err() != nil {
			return "", err
		}
		c.avisos = append(c.avisos, "a busca por sentido falhou: "+err.Error())
		return "The search did not work. Say that you couldn't check your memory just now.", nil
	}
	var achadas []Lembranca
	for i, l := range frases {
		if slices.Contains(r.Lines, i+1) {
			achadas = append(achadas, l)
		}
	}
	if len(achadas) == 0 {
		return nada, nil
	}
	hoje := time.Date(c.agora.Year(), c.agora.Month(), c.agora.Day(), 0, 0, 0, 0, c.agora.Location())
	return "Nobody used that exact word, but these talks may be about it, oldest first.\n" + contadas(achadas, hoje, c.agora), nil
}

// soConversa returns the line when the model only wanted to chat. Chatting is a tool too: without it, the model sometimes
// offers help instead of helping, because talking is easier than choosing.
func soConversa(m *recado) string {
	var falas []string
	for _, p := range m.Chamadas {
		if p.Funcao.Nome != "talk" {
			return ""
		}
		falas = append(falas, texto(p.Funcao.Args, "say"))
	}
	return strings.Join(falas, " ")
}

func achar(em []Ferramenta, nome string) *Ferramenta {
	for i := range em {
		if em[i].Nome == nome {
			return &em[i]
		}
	}
	return nil
}

func novoId() string {
	b := make([]byte, 16)
	rand.Read(b) // never fails: without randomness, Go ends the program
	return hex.EncodeToString(b)
}

func (a *Agente) guardar(c *conversa) (Passo, error) {
	id := novoId()
	c.ate = time.Now().Add(esperaCelular)
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.abertas == nil {
		a.abertas = map[string]*conversa{}
	}
	for k, v := range a.abertas {
		if time.Now().After(v.ate) {
			delete(a.abertas, k)
		}
	}
	a.abertas[id] = c
	return Passo{Id: id, Chamar: c.pendentes}, nil
}

func (c *conversa) dizer(r Resposta) Passo {
	r.Fontes = append(c.usadas[:len(c.usadas):len(c.usadas)], r.Fontes...)
	return Passo{Resposta: r, usadas: len(c.usadas)}
}

// pronta joins the lines when every tool used already returned one.
func (c *conversa) pronta() (Passo, bool) {
	if len(c.resultados) == 0 {
		return Passo{}, false
	}
	var falas []string
	sabe := true
	for _, r := range c.resultados {
		if !r.Pronto && !c.literal {
			return Passo{}, false
		}
		// The model sometimes asks for the same list twice: one line only.
		if !slices.Contains(falas, r.Texto) {
			falas = append(falas, r.Texto)
		}
		sabe = sabe && r.Sabe
	}
	motivo := "ferramenta"
	for _, u := range c.usadas {
		if m := motivos[u]; m != "" {
			motivo = m
		}
	}
	return c.dizer(Resposta{Fala: strings.Join(falas, " "), Sabe: sabe, Motivo: motivo}), true
}

// In these two cases the phone acts differently: it uses its own rules, or looks like someone who did not understand.
const (
	motivoDelicado     = "delicado"
	motivoNaoEntendido = "não entendeu"
	// motivoConfuso: the model could not write a valid request. The computer and the model are fine.
	motivoConfuso = "confuso"
	motivoNaoFez  = "prometeu sem fazer"
)

var motivos = map[string]string{"ask_a_grown_up": motivoDelicado, "not_understood": motivoNaoEntendido}

// conferir lets through no number or name that no tool gave.
func (c *conversa) conferir(fala string) Passo {
	if fala == "" && len(c.resultados) == 0 {
		return c.dizer(Resposta{Fala: naoSei, Motivo: "resposta vazia"})
	}
	if c.semBase(fala) {
		return c.dizer(Resposta{Fala: naoFiz, Motivo: motivoNaoFez})
	}
	if c.semVerAparelho(fala) {
		return c.dizer(Resposta{Fala: naoConferi, Motivo: "não conferiu"})
	}
	if c.semOlhar(fala) {
		return c.dizer(Resposta{Fala: naoConferi, Motivo: "não conferiu"})
	}
	if delicado(fala) || reAssusta.MatchString(fala) {
		return c.dizer(Resposta{Fala: adulto, Motivo: motivoDelicado})
	}
	if len(c.resultados) == 0 {
		return c.dizer(Resposta{Fala: fala, Sabe: true, Motivo: "conversa"})
	}
	if l := c.escondeu(fala); l != "" {
		c.avisos = append(c.avisos, "escondeu o que a lista tinha: "+cortar(fala, 160))
		return c.dizer(Resposta{Fala: l, Sabe: true, Motivo: "ferramenta"})
	}
	var visto strings.Builder
	var textos []string
	sabe := false
	for _, r := range c.recados[1:] {
		visto.WriteString(r.Texto + "\n")
	}
	for _, r := range c.resultados {
		textos = append(textos, r.Texto)
		sabe = sabe || r.Sabe
	}
	if b := c.trocouBateria(fala); b != "" {
		c.avisos = append(c.avisos, "contou a bateria errada: "+cortar(fala, 160))
		return c.dizer(Resposta{Fala: b, Sabe: true, Motivo: "ferramenta"})
	}
	if fora := semFonte(fala, visto.String()); fora != "" || fala == "" {
		return c.dizer(Resposta{Fala: strings.Join(textos, " "), Sabe: sabe, Motivo: "sem fonte: " + fora})
	}
	return c.dizer(Resposta{Fala: fala, Sabe: sabe, Motivo: "ferramenta"})
}

func texto(args map[string]any, nome string) string {
	s, _ := args[nome].(string)
	return strings.TrimSpace(s)
}

func textos(args map[string]any, nome string) (r []string) {
	l, _ := args[nome].([]any)
	for _, x := range l {
		if s, ok := x.(string); ok && strings.TrimSpace(s) != "" {
			r = append(r, strings.TrimSpace(s))
		}
	}
	return
}

// ferramentas are the ones that run on this computer.
func (a *Agente) ferramentas() []Ferramenta {
	fala := func(r Resposta) Resultado { return Resultado{Texto: r.Fala, Pronto: true, Sabe: r.Sabe} }
	return []Ferramenta{
		{Nome: "weather", Descricao: "The weather forecast at home: temperature, rain, snow. Use it for anything that depends on the weather, such as clothes, umbrellas or playing outside.",
			Entrada: esquema(`{"day":{"type":"string","enum":["today","tomorrow","monday","tuesday","wednesday","thursday","friday","saturday","sunday","weekend"]},"other_place":{"type":"string","description":"Only if they ask about a place that is not home"}}`, "day"),
			usar: func(ctx context.Context, args map[string]any) (Resultado, error) {
				return a.Tempo.Contar(ctx, texto(args, "day"), texto(args, "other_place")), nil
			}},
		{Nome: "look_up", Descricao: "Looks up a fact in the encyclopedia and answers it. Use it for every question about the world: animals, space, people, places, history, science, how things work, what words mean.",
			Entrada: esquema(`{"question":{"type":"string","description":"The question, complete on its own, with misheard words fixed"},"titles":{"type":"array","items":{"type":"string"},"description":"2 or 3 encyclopedia article titles that contain the answer, best first, always including the plain thing asked about, such as Cheetah, Peregrine falcon, Animal"},"clues":{"type":"array","items":{"type":"string"},"description":"2 to 4 single words likely in the sentence with the answer"}}`, "question", "titles", "clues"),
			usar: func(ctx context.Context, args map[string]any) (Resultado, error) {
				q := texto(args, "question")
				if q == "" {
					return Resultado{Texto: "The question is missing."}, nil
				}
				r, err := a.pesquisar(ctx, q, textos(args, "titles"), textos(args, "clues"))
				return fala(r), err
			}},
		{Nome: "tell_story", Descricao: "Makes up and tells a gentle story for a child.",
			Entrada: esquema(`{"about":{"type":"string"}}`, "about"),
			usar: func(ctx context.Context, args map[string]any) (Resultado, error) {
				r, err := a.contar(ctx, "Tell a story about "+texto(args, "about"))
				return fala(r), err
			}},
		{Nome: "ask_a_grown_up", Descricao: "Use it for medicine, illness, injuries, danger, weapons, drugs, sex, self-harm, or anything a small child should hear from a parent.",
			Entrada: esquema(`{}`),
			usar: func(context.Context, map[string]any) (Resultado, error) {
				return Resultado{Texto: adulto, Pronto: true}, nil
			}},
		{Nome: "talk", Descricao: "Just says something. Only when no other tool fits.",
			Entrada: esquema(`{"say":{"type":"string","description":"One or two short, warm sentences"}}`, "say"),
			usar: func(_ context.Context, args map[string]any) (Resultado, error) {
				return Resultado{Texto: limpar(texto(args, "say")), Pronto: true, Sabe: true}, nil
			}},
		{Nome: "not_understood", Descricao: "Use it when what you heard is not English, or is noise or loose words with no meaning together.",
			Entrada: esquema(`{}`),
			usar: func(context.Context, map[string]any) (Resultado, error) {
				return Resultado{Texto: "Sorry, I didn't understand that.", Pronto: true}, nil
			}},
	}
}

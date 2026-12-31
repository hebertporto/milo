package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func TestPromessas(t *testing.T) {
	for _, s := range []string{
		"Okay, I've set a timer for five minutes!", "I set the timer for you.", "I’ll set a timer for five minutes.", "Sure! I will remind you to call Ana at 5.", "Your timer is set.",
		"The timer is now running.", "Got it, milk is on the list.", "I added milk to your list.", "I'll let you know when it's done.", "I have created that task for you.",
		"Five minutes, starting now!", "Let me set that timer for you.", "I just saved it.", "You're all set!", "I'll go ahead and add that to the list. Anything else?",
	} {
		if !prometeu(s) {
			t.Error("devia ser promessa:", s)
		}
	}
	for _, s := range []string{
		"I can set a timer for you. How many minutes?", "I'll set a timer for you! How many minutes do you need?", "How long should the timer be?", "I can help you make a task. What should I remind you to do?",
		"I am happy to see you!", "It is ten past four.", "I love making people laugh. Why did the chicken cross the road?", "Seven plus five is twelve.", "Good morning! How can I help?",
		"I can certainly set a timer for you. How many minutes should I set it for?", "I can set timers, save reminders and keep the shopping list.", "I can't play music yet.", "Great job on your test!",
	} {
		if prometeu(s) {
			t.Error("não é promessa:", s)
		}
	}
	for _, s := range []string{"I don't keep a memory of our past conversations.", "I'm sorry, I can't set timers.", "I don't have access to the home PC.", "I cannot create tasks."} {
		if !negou(s) {
			t.Error("devia ser negação:", s)
		}
	}
	for _, s := range []string{"I don't see any active timers right now.", "You have no tasks today.", "You have two reminders for tomorrow.", "There are no timers running.", "The shopping list is empty."} {
		if !descreveu(s) {
			t.Error("devia pedir para olhar:", s)
		}
	}
	for _, s := range []string{"I can save reminders and set timers.", "Do you have a task for me?", "You have a lovely voice!", "What would you like the reminder to be?"} {
		if descreveu(s) {
			t.Error("não conta nada das listas:", s)
		}
	}
	if negou("I can't play music yet.") || negou("I can remember what you asked.") {
		t.Error("não é negação")
	}
}

func comMemoria(t *testing.T, falas ...string) (*Agente, []Ferramenta) {
	c, _ := casaDeTeste(t, falas...)
	c.agente.Memoria = NovaMemoria(t.TempDir())
	return c.agente, []Ferramenta{{Nome: "set_timer", Descricao: "x", Entrada: esquema(`{}`)}}
}

func TestSoDizQueFezDepoisDeFazer(t *testing.T) {
	promete := usa("talk", `{"say":"Okay, I set a timer for five minutes!"}`)
	a, dele := comMemoria(t, promete, usa("set_timer", `{"minutes":5}`))
	p, err := a.Falar(t.Context(), "set a timer for five minutes", nil, dele, time.Now())
	if err != nil || len(p.Chamar) != 1 || p.Chamar[0].Nome != "set_timer" {
		t.Fatal("devia insistir até usar a ferramenta:", p, err)
	}
	p, err = a.Continuar(t.Context(), p.Id, []Resultado{{Texto: "Okay, 5 minutes, starting now!", Pronto: true, Sabe: true}})
	if err != nil || p.Fala != "Okay, 5 minutes, starting now!" || p.Turno == "" {
		t.Fatal(p, err)
	}
	l := a.Memoria.todas(time.Now(), false)
	if len(l) != 1 || len(l[0].Usos) != 1 || !l[0].Usos[0].Certo || !l[0].Usos[0].Celular || len(l[0].Avisos) != 1 {
		t.Fatalf("%+v", l)
	}

	// The stubborn model does not manage to lie.
	a, dele = comMemoria(t, promete)
	p, err = a.Falar(t.Context(), "set a timer for five minutes", nil, dele, time.Now())
	if err != nil || p.Fala != naoFiz || p.Sabe {
		t.Fatal(p, err)
	}
	// The tool failed on the phone, and the model says it worked.
	a, dele = comMemoria(t, usa("set_timer", `{}`), "Your timer is set!")
	p, _ = a.Falar(t.Context(), "set a timer", nil, dele, time.Now())
	p, err = a.Continuar(t.Context(), p.Id, []Resultado{{Texto: "That did not work: something is missing."}})
	if err != nil || p.Fala != naoFiz {
		t.Fatal(p, err)
	}
}

func TestLembraEntreConversas(t *testing.T) {
	a, dele := comMemoria(t, usa("recall", `{"day":"today"}`), "You asked me for a timer.")
	agora := time.Now()
	uso := []Uso{{"set_timer", map[string]any{"minutes": 5}, "Okay, 5 minutes, starting now!", true, true}}
	a.Memoria.Guardar(Lembranca{Id: "velha", Em: agora.AddDate(0, 0, -8), Frase: "old secret", Fala: "x"}, agora)
	a.Memoria.Guardar(Lembranca{Id: "a", Em: agora.Add(-10 * time.Minute), Frase: "set a timer", Usos: uso, Fala: "Okay, 5 minutes, starting now!"}, agora)
	r := a.Memoria.recentes(agora, conversaRecente, false)
	if len(r) != 4 || r[1].Chamadas[0].Funcao.Nome != "set_timer" || r[2].Papel != "tool" {
		t.Fatalf("%+v", r)
	}
	if len(a.Memoria.recentes(agora, 2*time.Minute, false)) != 0 {
		t.Fatal("diante de um desconhecido, só a conversa dele")
	}
	if s := a.Memoria.contar("week", agora, false); !strings.Contains(s, "set a timer") || !strings.Contains(s, "5 minutes") || strings.Contains(s, "old secret") {
		t.Fatal(s)
	}
	p, err := a.Falar(t.Context(), "what did I ask you before", nil, dele, agora)
	if err != nil || p.Fala != "You asked me for a timer." {
		t.Fatal(p, err)
	}
	b, _ := os.ReadFile(a.Memoria.arquivo)
	if strings.Contains(string(b), "old secret") {
		t.Fatal("a vencida ficou no arquivo")
	}
	if i, _ := os.Stat(a.Memoria.arquivo); i.Mode().Perm() != 0o600 {
		t.Fatal(i.Mode())
	}
	a.Memoria.Corrigir("a", "Got it.", agora)
	if l := a.Memoria.todas(agora, false); l[0].Fala != "Got it." {
		t.Fatalf("%+v", l)
	}

	a.Falar(t.Context(), "how many pills can I take", nil, dele, agora)
	b, _ = os.ReadFile(a.Memoria.arquivo)
	if strings.Contains(string(b), "pills") {
		t.Fatal("assunto delicado não fica escrito")
	}

	a2, _ := comMemoria(t, usa("forget_talks", `{}`))
	a2.Memoria = a.Memoria
	a2.Falar(t.Context(), "forget the library book", nil, dele, agora)
	if len(a.Memoria.todas(agora, false)) == 0 {
		t.Fatal("não pediram para apagar a memória")
	}
	a3, _ := comMemoria(t, usa("forget_talks", `{}`))
	a3.Memoria = a.Memoria
	if p, err := a3.Falar(t.Context(), "forget everything we talked about", nil, dele, agora); err != nil || !p.Sabe || len(a.Memoria.todas(agora, false)) != 0 {
		t.Fatal(p, err)
	}
}

func TestChamadaMalformada(t *testing.T) {
	falhas := 2
	o := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if falhas > 0 {
			falhas--
			w.WriteHeader(500)
			w.Write([]byte(`{"error":"expected 'call:' prefix"}`))
			return
		}
		json.NewEncoder(w).Encode(map[string]any{"message": map[string]any{"content": "Hello!"}})
	}))
	defer o.Close()
	a := &Agente{Cerebro: &Cerebro{Ollama: o.URL, Escolha: func() Escolha { return escolhaPadrao }}}
	if p, err := a.Falar(t.Context(), "hi", nil, nil, time.Now()); err != nil || p.Fala != "Hello!" {
		t.Fatal(p, err)
	}
	falhas = 99
	p, err := a.Falar(t.Context(), "hi", nil, nil, time.Now())
	if err != nil || p.Motivo != motivoConfuso || a.falhou.Load() {
		t.Fatal("não é queda de conexão:", p, err)
	}
}

func TestPerguntasDoCaboFicamSeparadas(t *testing.T) {
	a, dele := comMemoria(t, usa("recall", `{"day":"today"}`), "Nothing.", usa("forget_talks", `{}`))
	agora := time.Now()
	for i, f := range []string{"we need milk", "remind me about the plant", "old cable question"} {
		a.Memoria.Guardar(Lembranca{Id: strings.Repeat(string(rune('a'+i)), 32), Em: agora.Add(-time.Minute), Frase: f, Fala: "ok", Teste: i == 1}, agora)
	}
	if n, err := a.Memoria.MarcarTeste([]string{"cccccccc", "c", "zzzzzzzz"}, agora); n != 1 || err != nil {
		t.Fatal(n, err)
	}
	if s := a.Memoria.contar("week", agora, false); !strings.Contains(s, "milk") || strings.Contains(s, "plant") || strings.Contains(s, "cable") {
		t.Fatal(s)
	}
	if s := a.Memoria.contar("week", agora, true); strings.Contains(s, "milk") || !strings.Contains(s, "plant") {
		t.Fatal(s)
	}
	if _, err := a.Ouvir(t.Context(), "what did I ask", nil, dele, agora, Situacao{Teste: true}); err != nil || len(a.Memoria.todas(agora, true)) != 3 || len(a.Memoria.todas(agora, false)) != 1 {
		t.Fatal("a pergunta do cabo entra no registro, do lado dos testes", err)
	}
	if p, err := a.Ouvir(t.Context(), "forget everything we talked about", nil, dele, agora, Situacao{Teste: true}); err != nil || !p.Sabe {
		t.Fatal(p, err)
	}
	if len(a.Memoria.todas(agora, true)) != 0 || len(a.Memoria.todas(agora, false)) != 1 {
		t.Fatal("um teste não apaga a memória da família")
	}
}

func TestAchaAssuntoAntigo(t *testing.T) {
	m := NovaMemoria(t.TempDir())
	agora := time.Date(2030, 5, 16, 18, 0, 0, 0, time.Local) // thursday
	g := func(dias int, frase, fala string, usos ...Uso) {
		m.Guardar(Lembranca{Id: novoId(), Em: agora.AddDate(0, 0, -dias), Frase: frase, Fala: fala, Usos: usos}, agora)
	}
	g(6, "we are flying to Argentina in July", "How exciting!")
	g(3, "my tooth hurts a little when I chew ice", "Oh no!")
	g(3, "the swimming lessons moved to the big pool", "Okay, I'll keep that in mind this week.")
	for range 30 {
		g(1, "what is the weather", "It is sunny.")
	}
	g(1, "what did I say about swimming", "Lessons moved.", Uso{Nome: "recall"})
	for _, c := range []struct {
		dia, frase string
		perto      []string
		quer       string
	}{
		{"week", "what did I tell you about the swim lesson", nil, "big pool"},
		{"today", "do you remember what I said about swimming", nil, "big pool"},
		{"week", "did we talk about our trip", []string{"trip", "vacation", "flying", "travel"}, "Argentina"},
		{"week", "what did I say about Argentiina", nil, "Argentina"},
		{"monday", "what did we talk about on Monday", nil, "tooth"},
	} {
		s := m.lembrar(c.dia, c.frase, c.perto, agora, false)
		if !strings.Contains(s, c.quer) || strings.Contains(s, "weather") || strings.Contains(s, "what did I say about swimming") {
			t.Errorf("%s: %s", c.frase, s)
		}
	}
	if s := m.lembrar("week", "what did I say about the piano", []string{"music"}, agora, false); !strings.HasPrefix(s, "No talk this week is about") {
		t.Error(s)
	}
	if s := m.lembrar("week", "what did I ask you before", nil, agora, false); strings.HasPrefix(s, "No talk") || !strings.Contains(s, "older talks not shown") {
		t.Error(s)
	}
}

func TestVencidasSaemDoArquivoSemConversaNova(t *testing.T) {
	m := NovaMemoria(t.TempDir())
	agora := time.Now()
	m.Guardar(Lembranca{Id: "a", Em: agora, Frase: "old secret", Fala: "x"}, agora)
	m.Guardar(Lembranca{Id: "b", Em: agora.Add(24 * time.Hour), Frase: "newer", Fala: "x"}, agora)
	m.tirarVencidas(agora.Add(7*24*time.Hour + time.Minute))
	b, _ := os.ReadFile(m.arquivo)
	if strings.Contains(string(b), "old secret") || !strings.Contains(string(b), "newer") {
		t.Fatal(string(b))
	}
}

func TestProcuraPeloSentido(t *testing.T) {
	a, dele := comMemoria(t, usa("recall", `{"day":"week","about":["vacation"]}`), `{"lines":[2,9]}`, "You are flying to Argentina in July.")
	agora := time.Now()
	a.Memoria.Guardar(Lembranca{Id: "b", Em: agora.AddDate(0, 0, -6), Frase: "we need milk", Fala: "Okay!"}, agora)
	a.Memoria.Guardar(Lembranca{Id: "a", Em: agora.AddDate(0, 0, -5), Frase: "we are flying to Argentina in July", Fala: "Nice!"}, agora)
	if p, err := a.Falar(t.Context(), "did we talk about our vacation", nil, dele, agora); err != nil || !strings.Contains(p.Fala, "Argentina") {
		t.Fatal(p, err)
	}
	if l := a.Memoria.todas(agora, false); len(l) != 3 || len(l[2].Usos) != 1 || !strings.Contains(l[2].Usos[0].Resultado, "Argentina") || strings.Contains(l[2].Usos[0].Resultado, "milk") {
		t.Fatalf("%+v", l)
	}
}

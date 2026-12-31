package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// casaDeTeste has a library of two articles and a model that says, in order, whatever the test tells it to.
func casaDeTeste(t *testing.T, falas ...string) (*Casa, http.Handler) {
	t.Helper()
	modelo := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		s := falas[0]
		if len(falas) > 1 {
			falas = falas[1:]
		}
		// Anything starting with "[" is a tool request.
		m := map[string]any{"content": s}
		if strings.HasPrefix(s, "[") {
			m = map[string]any{"content": "", "tool_calls": json.RawMessage(s)}
		}
		json.NewEncoder(w).Encode(map[string]any{"message": m})
	}))
	t.Cleanup(modelo.Close)
	pasta := t.TempDir()
	b := bibliotecaDeTeste(t, pasta)
	_, digital, err := certificado(pasta)
	if err != nil {
		t.Fatal(err)
	}
	c := &Casa{pasta: pasta, digital: digital, agente: &Agente{Cerebro: &Cerebro{Ollama: modelo.URL, Escolha: func() Escolha { return lerEscolha(pasta) }, Biblioteca: b, Tempo: NovoTempo(pasta)}}}
	return c, c.rotas()
}

func bibliotecaDeTeste(t *testing.T, pasta string) *Biblioteca {
	t.Helper()
	tf := filepath.Join(pasta, "a.tfrecord")
	gravarTFRecord(t, tf, map[string]string{
		"Spider": "Spiders are arachnids. A spider has eight legs and makes webs from silk that it uses to catch insects.",
		"Moon":   "The Moon is Earth's only natural satellite. We usually see it in the night sky and also during the day.",
	})
	if err := CriarBiblioteca(filepath.Join(pasta, "biblioteca.db"), []string{tf}); err != nil {
		t.Fatal(err)
	}
	b, err := AbrirBiblioteca(filepath.Join(pasta, "biblioteca.db"))
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func pedir(h http.Handler, metodo, caminho, chave string, corpo any) (int, map[string]any) {
	b, _ := json.Marshal(corpo)
	r := httptest.NewRequest(metodo, caminho, bytes.NewReader(b))
	if chave != "" {
		r.Header.Set("Authorization", "Bearer "+chave)
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	var m map[string]any
	json.Unmarshal(w.Body.Bytes(), &m)
	return w.Code, m
}

func usa(nome, args string) string {
	return `[{"function":{"name":"` + nome + `","arguments":` + args + `}}]`
}

var procuraAranha = usa("look_up", `{"question":"how many legs does a spider have","titles":["Spiders"],"clues":["legs"]}`)

func TestPareiaEResponde(t *testing.T) {
	c, h := casaDeTeste(t, procuraAranha, `{"answer":"A spider has eight legs.","found":true}`)
	pergunta := map[string]any{"text": "how many legs does a spider have"}
	if s, _ := pedir(h, "POST", "/talk", "", pergunta); s != 401 {
		t.Fatal("sem parear:", s)
	}
	parear := func(codigo string) (int, map[string]any) {
		return pedir(h, "POST", "/pair", "", map[string]string{"name": "Milo", "proof": prova(codigo, "milo", c.digital)})
	}
	k, _ := NovoCodigo(c.pasta)
	if s, _ := parear("errado"); s != 403 {
		t.Fatal("código errado:", s)
	}
	s, r := parear(k)
	if s != 200 || r["proof"] != prova(k, "casa", c.digital) {
		t.Fatal(s, r)
	}
	if s, _ := parear(k); s != 410 {
		t.Fatal("o código vale uma vez:", s)
	}
	if s, r := pedir(h, "POST", "/talk", r["token"].(string), pergunta); s != 200 || r["known"] != true || r["say"] != "A spider has eight legs." {
		t.Fatal(s, r)
	}
	if s, _ := pedir(h, "GET", "/health", "outra", nil); s != 401 {
		t.Fatal("outra chave:", s)
	}
}

func TestHistoria(t *testing.T) {
	c, _ := casaDeTeste(t, usa("tell_story", `{"about":"a dinosaur"}`), `{"story":"Once upon a time, Pip *smiled*. The end! 😊"}`)
	r, err := c.agente.Falar(t.Context(), "tell me a dinosaur story", nil, nil, time.Now())
	if err != nil || r.Fala != "Here is a made-up story. Once upon a time, Pip smiled. The end!" || limpar("Hi  there") != "Hi there" {
		t.Error(r, err)
	}
}

func TestCodigoTravaDepoisDeErros(t *testing.T) {
	c, h := casaDeTeste(t, "")
	k, _ := NovoCodigo(c.pasta)
	for range codigoErros {
		pedir(h, "POST", "/pair", "", map[string]string{"proof": "x"})
	}
	if s, _ := pedir(h, "POST", "/pair", "", map[string]string{"proof": prova(k, "milo", c.digital)}); s != 410 {
		t.Fatal(s)
	}
}

func TestNuncaInventa(t *testing.T) {
	for _, p := range []struct{ pergunta, titulo, resposta, motivo string }{
		{"how many legs does a spider have", "Spiders", `{"answer":"A spider has 10 legs.","found":true}`, "sem fonte: 10"},
		{"how many legs does a spider have", "Spiders", `{"answer":"A spider is brown.","found":false}`, "os trechos não respondem"},
		{"tell me about spiders", "Spiders", `{"answer":"A spider eats insects and they die of starvation.","found":true}`, "delicado"},
		{"zorblax teeth", "Zorblax", "", "nada na biblioteca"},
	} {
		c, _ := casaDeTeste(t, p.resposta)
		r, err := c.agente.pesquisar(t.Context(), p.pergunta, []string{p.titulo}, nil)
		if err != nil || r.Sabe || r.Motivo != p.motivo {
			t.Errorf("%s: %+v %v", p.motivo, r, err)
		}
	}
}

// The phone's tools go back and forth: the computer asks, the phone uses them, and the line is checked against what it returned.
func TestFerramentasDoCelular(t *testing.T) {
	estado := usa("phone_status", `{}`)
	bateria := map[string]any{"text": "My battery is at 64 percent.", "known": true}
	dele := []map[string]any{{"name": "phone_status", "inputSchema": map[string]any{"type": "object"}}, {"name": "get_list", "inputSchema": map[string]any{"type": "object"}}}
	for _, p := range []struct {
		nome    string
		modelo  []string
		devolve map[string]any
		fala    string
	}{
		{"reconta", []string{estado, "I have 64 percent left!"}, bateria, "I have 64 percent left!"},
		{"número inventado", []string{estado, "I have 90 percent left!"}, bateria, "My battery is at 64 percent."},
		{"resposta vazia", []string{estado, ""}, bateria, "My battery is at 64 percent."},
		{"já é a fala", []string{estado, "não devia ser usada"}, map[string]any{"text": "Got it.", "final": true, "known": true}, "Got it."},
		{"remédio não é recontado", []string{usa("get_list", `{"list":"reminders"}`), "Take two pills now!"}, map[string]any{"text": "Today: take your medicine at 7:00 AM.", "known": true}, "Today: take your medicine at 7:00 AM."},
	} {
		c, h := casaDeTeste(t, p.modelo...)
		if err := gravarJSON(c.arquivo("aparelhos.json"), []aparelho{{Chave: resumo("k")}}); err != nil {
			t.Fatal(err)
		}
		s, r := pedir(h, "POST", "/talk", "k", map[string]any{"text": "you ok buddy", "tools": dele})
		if s != 200 || r["id"] == nil || r["say"] != "" {
			t.Fatal(p.nome, s, r)
		}
		volta := map[string]any{"id": r["id"], "results": []any{p.devolve}}
		if s, r := pedir(h, "POST", "/talk", "k", volta); s != 200 || r["say"] != p.fala || r["known"] != true || r["call"] != nil {
			t.Error(p.nome, s, r)
		}
		if s, _ := pedir(h, "POST", "/talk", "k", volta); s != 503 {
			t.Error(p.nome, "a conversa vale uma vez:", s)
		}
	}
}

func TestMotivosQueOCelularConhece(t *testing.T) {
	for frase, p := range map[string][2]string{
		"how many pills can I take": {"hi", motivoDelicado},
		"I bumped my head":          {usa("ask_a_grown_up", `{}`), motivoDelicado},
		"a or the of":               {usa("not_understood", `{}`), motivoNaoEntendido},
	} {
		c, _ := casaDeTeste(t, p[0])
		if r, err := c.agente.Falar(t.Context(), frase, nil, nil, time.Now()); err != nil || r.Sabe || r.Motivo != p[1] {
			t.Error(frase, r, err)
		}
	}
	// A model that only asks for tools that do not exist stops after a few rounds.
	c, _ := casaDeTeste(t, usa("nada", `{}`))
	if r, err := c.agente.Falar(t.Context(), "hi", nil, nil, time.Now()); err != nil || r.Sabe || r.Fala != naoSei {
		t.Error(r, err)
	}
}

func TestTrocaDeModelo(t *testing.T) {
	p := t.TempDir()
	if e := lerEscolha(p); e != escolhaPadrao {
		t.Error(e)
	}
	if err := (Escolha{"gemma4:12b", 5}).guardar(p); err != nil || lerEscolha(p) != (Escolha{"gemma4:12b", 5}) {
		t.Error(err, lerEscolha(p))
	}
	for _, e := range []Escolha{{"kimi-k2.5:cloud", 30}, {"gpt-oss:120b-cloud", 30}, {"", 30}, {"gemma4:e4b", 0}} {
		if e.guardar(p) == nil {
			t.Error("aceitou", e)
		}
	}
}

func TestPronto(t *testing.T) {
	var caiu, semModelo atomic.Bool
	var conversas atomic.Int32
	o := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/api/show" && semModelo.Load() || r.URL.Path == "/api/chat" && caiu.Load() {
			w.WriteHeader(404)
			w.Write([]byte(`{"error":"model not found"}`))
			return
		}
		if r.URL.Path == "/api/chat" {
			conversas.Add(1)
		}
		w.Write([]byte(`{"message":{"content":"ok"}}`))
	}))
	c := &Cerebro{Ollama: o.URL, Escolha: func() Escolha { return escolhaPadrao }}
	if !c.Pronto(t.Context()) || conversas.Load() != 0 {
		t.Fatal("devia estar pronto, sem pôr o modelo na memória")
	}
	semModelo.Store(true)
	if c.Pronto(t.Context()) {
		t.Fatal("sem o modelo não está pronto")
	}
	semModelo.Store(false)
	caiu.Store(true)
	if c.aquecer(t.Context()) == nil || c.Pronto(t.Context()) {
		t.Fatal("depois de uma falha não está pronto")
	}
	caiu.Store(false)
	for i := 0; i < 100 && !c.Pronto(t.Context()); i++ {
		time.Sleep(20 * time.Millisecond)
	}
	if !c.Pronto(t.Context()) {
		t.Fatal("devia voltar sozinho")
	}
	o.Close()
	if c.Pronto(t.Context()) {
		t.Fatal("com o Ollama fechado não está pronto")
	}
}

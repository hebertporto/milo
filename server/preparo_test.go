package main

import (
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"net/http/httputil"
	"net/url"
	"strings"
	"testing"
	"time"
)

type pedidoAoModelo struct {
	Messages []recado
	Tools    json.RawMessage
	Options  map[string]any
}

// ouvinte is a fake Ollama that keeps what it received.
func ouvinte(t *testing.T, falas ...string) (*Agente, *[]pedidoAoModelo) {
	t.Helper()
	var vistos []pedidoAoModelo
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var p pedidoAoModelo
		json.NewDecoder(r.Body).Decode(&p)
		vistos = append(vistos, p)
		m := map[string]any{"content": "Hi!"}
		if len(falas) > 0 {
			if m["content"] = falas[0]; strings.HasPrefix(falas[0], "[") {
				m = map[string]any{"content": "", "tool_calls": json.RawMessage(falas[0])}
			}
			falas = falas[1:]
		}
		json.NewEncoder(w).Encode(map[string]any{"message": m})
	}))
	t.Cleanup(s.Close)
	return &Agente{Cerebro: &Cerebro{Ollama: s.URL, Escolha: func() Escolha { return escolhaPadrao }}}, &vistos
}

var doAparelho = []Ferramenta{{Nome: "phone_status", Entrada: esquema(`{}`)}, {Nome: "get_list", Entrada: esquema(`{}`)}}

// What the model read ahead must be, letter by letter, the start of a real conversation. Otherwise it reads everything again.
func TestPreparoServeParaAConversa(t *testing.T) {
	a, v := ouvinte(t)
	a.Memoria = NovaMemoria(t.TempDir())
	a.guarda = t.TempDir() + "/f.json"
	if err := a.Preparar(t.Context()); err != nil || len(*v) != 0 {
		t.Fatal("sem conhecer o celular não há o que ler:", err, len(*v))
	}
	a.conhecer(doAparelho)
	// After a restart, the tools come from the file.
	b := &Agente{Cerebro: a.Cerebro, Memoria: a.Memoria, guarda: a.guarda}
	if err := b.Preparar(t.Context()); err != nil {
		t.Fatal(err)
	}
	if _, err := b.Ouvir(t.Context(), "hello", nil, doAparelho, time.Now(), Situacao{ComEstranho: true, TalvezEngano: true}); err != nil {
		t.Fatal(err)
	}
	p := *v
	if len(p) != 3 || p[0].Options["num_predict"] != 1.0 {
		t.Fatal(len(p))
	}
	for _, x := range p[:2] {
		if string(x.Tools) != string(p[2].Tools) || x.Messages[0].Texto != p[2].Messages[0].Texto || x.Options["num_ctx"] != p[2].Options["num_ctx"] {
			t.Error("o preparo não é o começo da conversa")
		}
	}
	if p[0].Messages[1].Texto[0] == p[1].Messages[1].Texto[0] {
		t.Error("os dois preparos precisam se separar na primeira letra")
	}
}

// After the Mac restarts, Ollama comes up after Milo. Nobody needs to speak or connect the phone for it to recover.
func TestInsisteAteOOllamaSubir(t *testing.T) {
	ocupada, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	endereco := ocupada.Addr().String()
	ocupada.Close()
	a, v := ouvinte(t)
	a.guarda = t.TempDir() + "/f.json"
	a.preparar = a.Preparar
	a.conhecer(doAparelho)
	deVerdade := a.Ollama
	a.Ollama = "http://" + endereco
	fim := make(chan struct{})
	go func() { a.aquecerAoSubir(t.Context(), 20*time.Millisecond, 50*time.Millisecond); close(fim) }()
	time.Sleep(150 * time.Millisecond)
	if !a.falhou.Load() || len(*v) != 0 {
		t.Fatal("era para ainda estar sem o Ollama")
	}
	// Ollama comes up now, at the same address.
	l, err := net.Listen("tcp", endereco)
	if err != nil {
		t.Fatal(err)
	}
	u, _ := url.Parse(deVerdade)
	s := &http.Server{Handler: httputil.NewSingleHostReverseProxy(u)}
	go s.Serve(l)
	defer s.Close()
	select {
	case <-fim:
	case <-time.After(5 * time.Second):
		t.Fatal("desistiu do Ollama")
	}
	if len(*v) != 3 || len((*v)[1].Tools) == 0 || a.falhou.Load() {
		t.Error("depois de carregar, leia as instruções:", len(*v))
	}
}

func TestOutrasVersoesVaoAoModelo(t *testing.T) {
	a, v := ouvinte(t)
	a.Ouvir(t.Context(), "I have some tests", nil, nil, time.Now(), Situacao{Outras: []string{"I have some tests.", "I have some tasks", "i have SOME tasks"}})
	if d := (*v)[0].Messages[1].Texto; !strings.Contains(d, `It may also have been: "I have some tasks". Answer`) {
		t.Error(d)
	}
	a.Ouvir(t.Context(), "hello", nil, nil, time.Now(), Situacao{Outras: []string{"Hello!"}})
	if d := (*v)[1].Messages[1].Texto; strings.Contains(d, "microphone") {
		t.Error(d)
	}
	if r, _ := a.Ouvir(t.Context(), "take my bills", nil, nil, time.Now(), Situacao{Outras: []string{"take my pills"}}); r.Motivo != motivoDelicado {
		t.Error("na dúvida sobre remédio, um adulto:", r)
	}
}

func TestBateriaSoDepoisDeOlhar(t *testing.T) {
	const real = "My battery is at 8 percent, and I'm plugged in. My battery is 31 degrees. I feel just fine."
	for _, p := range []struct{ inventou, fala, quer string }{
		{"I'm not charging, and I have 98 percent.", "I'm not charging right now.", "My battery is at 8 percent, and I'm plugged in."},
		{"My battery is great!", "My battery is at 98 percent!", "My battery is at 8 percent, and I'm plugged in."},
		{"I'm fully charged!", "Yes, I'm plugged in, at 8 percent.", "Yes, I'm plugged in, at 8 percent."},
	} {
		a, v := ouvinte(t, usa("talk", `{"say":"`+p.inventou+`"}`), usa("phone_status", `{}`), p.fala)
		r, err := a.Ouvir(t.Context(), "are you charging", nil, doAparelho, time.Now(), Situacao{})
		if err != nil || len(r.Chamar) != 1 {
			t.Fatal(p.inventou, r, err)
		}
		if r, err = a.Continuar(t.Context(), r.Id, []Resultado{{Texto: real, Sabe: true}}); err != nil || r.Fala != p.quer || len(*v) != 3 {
			t.Error(r, err, len(*v))
		}
	}
	for _, s := range []string{"Batteries store energy.", "I love charging into battle!", "Put the batteries on the list."} {
		if reMinhaBateria.MatchString(s) {
			t.Error(s)
		}
	}
}

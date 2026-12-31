package main

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestAcordadoPorEngano(t *testing.T) {
	var visto []recado
	c, _ := casaDeTeste(t, usa("not_understood", `{}`), usa("not_understood", `{}`), usa("talk", `{"say":"Hi!"}`))
	a := c.agente
	a.Memoria = NovaMemoria(t.TempDir())
	agora := time.Now()
	p, err := a.Ouvir(t.Context(), "owned a key the chavvy", nil, nil, agora, Situacao{TalvezEngano: true})
	if err != nil || p.Motivo != motivoNaoEntendido || p.Turno == "" {
		t.Fatal(p, err)
	}
	if m := a.Memoria.todas(agora, false); len(m) != 1 || m[0].Frase != "" || m[0].Fala != "" {
		t.Fatal("a conversa dos outros não fica guardada", m)
	}
	// Someone who tapped him and was not understood stays in the log, so it can be fixed.
	if _, err := a.Ouvir(t.Context(), "owned a key the chavvy", nil, nil, agora, Situacao{}); err != nil {
		t.Fatal(err)
	}
	if m := a.Memoria.todas(agora, false); len(m) != 2 || m[1].Frase == "" {
		t.Fatal(m)
	}
	if visto = a.Memoria.recentes(agora, time.Hour, false); len(visto) != 0 {
		t.Fatal(visto)
	}
}

// Conversations that are not with him: Portuguese written as English by a recognizer, and English between other people. All invented.
var naoEraComEle = []string{
	"the shower a poor talk oh so", "owned a key the chavvy", "come at a sopa a gory", "vamoose jaunty are", "kay my sue go", "abby a porta poor of four", "too jar come eel",
	"men eno please a row pa", "see lent see oh ah gore a", "a ma nya tame prova", "called a coma chilla",
	"yeah he said he'd be home by six", "put your shoes on buddy we're late", "she was so funny in that show", "and then he told her it was over", "no honey I already paid that one", "welcome back to the second half folks",
	"I told him that yesterday", "okay so then we turned left at the gas station",
}

// Real requests right after "Hey Milo".
var eraComEle = []string{
	"what's the weather today", "set a timer for ten minutes", "we ran out of milk", "remind me to call grandma tomorrow at 5", "why is the sky blue", "tell me a joke", "good morning", "how are you",
	"did we talk about our vacation", "did we talk about buying a dog", "what do we have to do today", "I finished my homework", "can you tell me a story about a dragon", "how much battery do you have", "what is seven times eight",
	"I'm bored", "you're my best friend", "is it cold outside", "what can you do", "add eggs and bread to the shopping list", "me want story dinosaur", "who is the president of Brazil",
}

// Measures with the real model: CASA_MODELO, CASA_PASTA and CASA_ENGANO=1.
func TestMedeEngano(t *testing.T) {
	modelo, pasta := os.Getenv("CASA_MODELO"), os.Getenv("CASA_PASTA")
	if modelo == "" || pasta == "" || os.Getenv("CASA_ENGANO") == "" {
		t.Skip("precisa de CASA_MODELO, CASA_PASTA e CASA_ENGANO")
	}
	b, err := AbrirBiblioteca(filepath.Join(pasta, "biblioteca.db"))
	if err != nil {
		t.Fatal(err)
	}
	tp := NovoTempo(t.TempDir())
	gravarJSON(filepath.Join(tp.pasta, "lugar.json"), Lugar{Nome: "Test City"})
	previsaoDeMentira(t, tp, time.Now())
	a := &Agente{Cerebro: &Cerebro{Ollama: "http://127.0.0.1:11434", Escolha: func() Escolha { return Escolha{modelo, 30} }, Biblioteca: b, Tempo: tp}, Memoria: NovaMemoria(t.TempDir())}
	dele := ferramentasDoCelular(t)
	for i, l := range [][]string{naoEraComEle, eraComEle} {
		calado := 0
		for _, f := range l {
			ini := time.Now()
			p, err := a.Ouvir(context.Background(), f, nil, dele, time.Now(), Situacao{TalvezEngano: true})
			for err == nil && len(p.Chamar) > 0 {
				var r []Resultado
				for _, c := range p.Chamar {
					r = append(r, celularDeMentira(c))
				}
				p, err = a.Continuar(context.Background(), p.Id, r)
			}
			if err != nil {
				t.Fatal(f, err)
			}
			que := "fala"
			if p.Motivo == motivoNaoEntendido {
				que = "cala"
				calado++
			}
			t.Logf("%s %4.1fs %q => %s (%s) %s", que, time.Since(ini).Seconds(), f, cortar(p.Fala, 90), p.Motivo, strings.Join(p.Fontes, ","))
			a.Memoria.Apagar()
		}
		t.Logf("%s: calou em %d de %d", []string{"não era com ele", "era com ele"}[i], calado, len(l))
	}
}

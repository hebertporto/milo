package main

import (
	"strings"
	"testing"
	"time"
)

func TestDizOQueSabeFazer(t *testing.T) {
	for _, s := range []string{"what can you do", "What can you do?", "Hey Milo, what else can you do for us?", "how can you help me", "tell me what you can do", "what are you able to do", "what are your skills", "what can I ask you", "what things can you do"} {
		if !reHabilidades.MatchString(s) {
			t.Error("pergunta geral:", s)
		}
	}
	for _, s := range []string{"can you play music", "what can you do about the smell", "what do you think", "how can you help me with my homework", "what can I do today", "what do you do for fun", "what can you tell me about dogs"} {
		if reHabilidades.MatchString(s) {
			t.Error("não é geral:", s)
		}
	}
	a, dele := comMemoria(t) // no line from the model: it is not consulted
	p, err := a.Falar(t.Context(), "what can you do", nil, dele, time.Now())
	if err != nil || !strings.HasPrefix(p.Fala, "I can set timers, check the weather") || strings.Contains(p.Fala, "shopping") {
		t.Fatal(p, err)
	}
}

func TestNaoEscondeALista(t *testing.T) {
	c := &conversa{}
	c.anotar(Chamada{Nome: "get_list"}, Resultado{Texto: "To do, on any day: check the test box, tomorrow at 5:00 PM.", Sabe: true}, true)
	if c.escondeu("There are no reminders for today.") == "" || c.escondeu("Nothing left to do, all done!") == "" {
		t.Error("escondeu e passou")
	}
	if c.escondeu("There are no reminders for today, but tomorrow you check the test box.") != "" || c.escondeu("You have one reminder tomorrow.") != "" {
		t.Error("não escondeu nada")
	}
	c = &conversa{}
	c.anotar(Chamada{Nome: "get_list"}, Resultado{Texto: "Nothing on the list for that time.", Sabe: true}, true)
	if c.escondeu("There are no reminders for today.") != "" {
		t.Error("a lista está vazia mesmo")
	}
}

func TestMesmaListaDuasVezesEUmaFala(t *testing.T) {
	c := &conversa{}
	for range 2 {
		c.anotar(Chamada{Nome: "get_list"}, Resultado{Texto: "You need milk.", Pronto: true, Sabe: true}, true)
	}
	if p, ok := c.pronta(); !ok || p.Fala != "You need milk." {
		t.Fatal(p.Fala)
	}
}

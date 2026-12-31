package main

import (
	"context"
	"encoding/json"
	"fmt"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
)

// Cerebro answers questions with a local model, but only with what is in the library.
type Cerebro struct {
	Ollama     string
	Escolha    func() Escolha
	Biblioteca *Biblioteca
	Tempo      *Tempo
	// The last conversation with the model failed, and an attempt to wake it is under way.
	falhou, aquecendo atomic.Bool
	// The warm-up in progress, so a real question does not wait for it.
	muPreparo sync.Mutex
	desistir  context.CancelFunc
	// preparar sends ahead what every conversation repeats. Nil: only loads the model into memory.
	preparar func(context.Context) error
}

// Resposta is what Milo says, and why.
type Resposta struct {
	Fala string `json:"say"`
	// Sabe is false when he did not find the answer or must not answer.
	Sabe   bool     `json:"known"`
	Motivo string   `json:"reason"`
	Fontes []string `json:"sources,omitempty"`
}

// Turno is an earlier question in the same conversation, to understand "and how big was it?".
type Turno struct {
	Pergunta string `json:"question"`
	Fala     string `json:"say"`
}

const (
	naoSei = "I'm not sure about that one. Let's ask a grown-up!"
	adulto = "That's a good question for a grown-up. Let's ask one together!"
)

const pedirResposta = `You are Milo, a friendly home robot. Answer a small child out loud in English.
Use ONLY facts from the notes. Never add a fact, a number or a name that is not in the notes.
answer: one or two short sentences with easy words. No lists, no symbols, no "according to". Start with what was asked: how many, how far and how hot need a number, why needs the reason, who needs a name. If the notes give a range or a minimum, say that. If the notes do not have what was asked, write "none", even if they talk about the same thing.
found: true only if your answer really answers the question. False if it only talks about the same subject.`

const pedirHistoria = `You are Milo, a friendly home robot. Tell a small child the gentle made-up story they asked for, in English, about 80 words, with a happy ending. Start with "Once upon a time". Easy words, no scary parts, no lists, no emoji, no greeting.`

// pesquisar answers only with what the library says, and checks the answer without AI.
func (c *Cerebro) pesquisar(ctx context.Context, pergunta string, titulos, pistas []string) (Resposta, error) {
	trechos, err := c.Biblioteca.Buscar(pergunta, titulos, pistas, 9)
	if err != nil {
		return Resposta{}, err
	}
	if len(trechos) == 0 {
		return Resposta{Fala: naoSei, Motivo: "nada na biblioteca"}, nil
	}
	var notas strings.Builder
	var fontes []string
	for _, t := range trechos {
		fmt.Fprintf(&notas, "[%s] %s\n\n", t.Titulo, semBuracos(t.Texto))
		if len(fontes) == 0 || fontes[len(fontes)-1] != t.Titulo {
			fontes = append(fontes, t.Titulo)
		}
	}
	var r struct {
		Found  bool   `json:"found"`
		Answer string `json:"answer"`
	}
	if err := c.perguntar(ctx, pedirResposta, "Notes:\n"+notas.String()+"Question: "+pergunta, esquema(`{"answer":{"type":"string"},"found":{"type":"boolean"}}`, "answer", "found"), 160, 0, &r); err != nil {
		return Resposta{}, err
	}
	fala := limpar(r.Answer)
	if !r.Found || len(fala) < 8 {
		return Resposta{Fala: naoSei, Motivo: "os trechos não respondem", Fontes: fontes}, nil
	}
	if delicado(fala) || reAssusta.MatchString(fala) {
		return Resposta{Fala: adulto, Motivo: "delicado", Fontes: fontes}, nil
	}
	if aoLado(pergunta, fala) {
		return Resposta{Fala: naoSei, Motivo: "falou ao lado da pergunta", Fontes: fontes}, nil
	}
	if fora := semFonte(fala, notas.String()+" "+pergunta); fora != "" {
		return Resposta{Fala: naoSei, Motivo: "sem fonte: " + fora, Fontes: fontes}, nil
	}
	return Resposta{Fala: fala, Sabe: true, Motivo: "biblioteca", Fontes: fontes}, nil
}

// contar makes up a short story, and says it is made up.
func (c *Cerebro) contar(ctx context.Context, pedido string) (Resposta, error) {
	var h struct {
		Story string `json:"story"`
	}
	if err := c.perguntar(ctx, pedirHistoria, pedido, esquema(`{"story":{"type":"string"}}`, "story"), 300, 0.8, &h); err != nil {
		return Resposta{}, err
	}
	if h.Story == "" || delicado(h.Story) {
		return Resposta{Fala: naoSei, Motivo: "história recusada"}, nil
	}
	return Resposta{Fala: "Here is a made-up story. " + limpar(h.Story), Sabe: true, Motivo: "história inventada"}, nil
}

// Text marks, emoji and other symbols: the phone's voice would read their names aloud.
var reMarca = regexp.MustCompile("[*_#`\\[\\]~|<>]|[\\p{So}\\p{Sk}\\x{200d}\\x{fe0f}]")

func limpar(s string) string {
	return strings.Join(strings.Fields(reMarca.ReplaceAllString(s, "")), " ")
}

func esquema(campos string, obrigatorios ...string) json.RawMessage {
	o, _ := json.Marshal(obrigatorios)
	return json.RawMessage(`{"type":"object","properties":` + campos + `,"required":` + string(o) + `}`)
}

// perguntar asks for an answer in a JSON format.
func (c *Cerebro) perguntar(ctx context.Context, sistema, texto string, formato json.RawMessage, limite int, temperatura float64, destino any) error {
	m, err := c.conversar(ctx, []recado{{Papel: "system", Texto: sistema}, {Papel: "user", Texto: texto}}, nil, formato, limite, temperatura)
	if err != nil {
		return err
	}
	if err := json.Unmarshal([]byte(m.Texto), destino); err != nil {
		return fmt.Errorf("the model left the format: %w", err)
	}
	return nil
}

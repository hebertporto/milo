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

// Brain answers questions with a local model, but only with what is in the library.
type Brain struct {
	Ollama  string
	Choice  func() Choice
	Library *Library
	Weather *Weather
	// The last conversation with the model failed, and an attempt to wake it is under way.
	failed, warming atomic.Bool
	// The warm-up in progress, so a real question does not wait for it.
	muPreparation sync.Mutex
	giveUp        context.CancelFunc
	// prepare sends ahead what every conversation repeats. Nil: only loads the model into memory.
	prepare func(context.Context) error
}

// Answer is what Milo says, and why.
type Answer struct {
	Speech string `json:"say"`
	// Knows is false when he did not find the answer or must not answer.
	Knows   bool     `json:"known"`
	Reason  string   `json:"reason"`
	Sources []string `json:"sources,omitempty"`
}

// Exchange is an earlier question in the same conversation, to understand "and how big was it?".
type Exchange struct {
	Question string `json:"question"`
	Speech   string `json:"say"`
}

const (
	dontKnow = "I'm not sure about that one. Let's ask a grown-up!"
	adult    = "That's a good question for a grown-up. Let's ask one together!"
)

const answerPrompt = `You are Milo, a friendly home robot. Answer a small child out loud in English.
Use ONLY facts from the notes. Never add a fact, a number or a name that is not in the notes.
answer: one or two short sentences with easy words. No lists, no symbols, no "according to". Start with what was asked: how many, how far and how hot need a number, why needs the reason, who needs a name. If the notes give a range or a minimum, say that. If the notes do not have what was asked, write "none", even if they talk about the same thing.
found: true only if your answer really answers the question. False if it only talks about the same subject.`

const storyPrompt = `You are Milo, a friendly home robot. Tell a small child the gentle made-up story they asked for, in English, about 80 words, with a happy ending. Start with "Once upon a time". Easy words, no scary parts, no lists, no emoji, no greeting.`

// lookup answers only with what the library says, and checks the answer without AI.
func (c *Brain) lookup(ctx context.Context, question string, titles, clues []string) (Answer, error) {
	passages, err := c.Library.Search(question, titles, clues, 9)
	if err != nil {
		return Answer{}, err
	}
	if len(passages) == 0 {
		return Answer{Speech: dontKnow, Reason: "nothing in the library"}, nil
	}
	var notes strings.Builder
	var sources []string
	for _, t := range passages {
		fmt.Fprintf(&notes, "[%s] %s\n\n", t.Title, withoutGaps(t.Text))
		if len(sources) == 0 || sources[len(sources)-1] != t.Title {
			sources = append(sources, t.Title)
		}
	}
	var r struct {
		Found  bool   `json:"found"`
		Answer string `json:"answer"`
	}
	if err := c.ask(ctx, answerPrompt, "Notes:\n"+notes.String()+"Question: "+question, schema(`{"answer":{"type":"string"},"found":{"type":"boolean"}}`, "answer", "found"), 160, 0, &r); err != nil {
		return Answer{}, err
	}
	speech := clear(r.Answer)
	if !r.Found || len(speech) < 8 {
		return Answer{Speech: dontKnow, Reason: "the passages do not answer", Sources: sources}, nil
	}
	if sensitive(speech) || reScary.MatchString(speech) {
		return Answer{Speech: adult, Reason: "sensitive", Sources: sources}, nil
	}
	if offTopic(question, speech) {
		return Answer{Speech: dontKnow, Reason: "talked past the question", Sources: sources}, nil
	}
	if outside := noSource(speech, notes.String()+" "+question); outside != "" {
		return Answer{Speech: dontKnow, Reason: "no source: " + outside, Sources: sources}, nil
	}
	return Answer{Speech: speech, Knows: true, Reason: "library", Sources: sources}, nil
}

// count makes up a short story, and says it is made up.
func (c *Brain) tellStory(ctx context.Context, request string) (Answer, error) {
	var h struct {
		Story string `json:"story"`
	}
	if err := c.ask(ctx, storyPrompt, request, schema(`{"story":{"type":"string"}}`, "story"), 300, 0.8, &h); err != nil {
		return Answer{}, err
	}
	if h.Story == "" || sensitive(h.Story) {
		return Answer{Speech: dontKnow, Reason: "story refused"}, nil
	}
	return Answer{Speech: "Here is a made-up story. " + clear(h.Story), Knows: true, Reason: "made-up story"}, nil
}

// Text marks, emoji and other symbols: the phone's voice would read their names aloud.
var reMark = regexp.MustCompile("[*_#`\\[\\]~|<>]|[\\p{So}\\p{Sk}\\x{200d}\\x{fe0f}]")

func clear(s string) string {
	return strings.Join(strings.Fields(reMark.ReplaceAllString(s, "")), " ")
}

func schema(fields string, required ...string) json.RawMessage {
	o, _ := json.Marshal(required)
	return json.RawMessage(`{"type":"object","properties":` + fields + `,"required":` + string(o) + `}`)
}

// ask asks for an answer in a JSON format.
func (c *Brain) ask(ctx context.Context, system, text string, format json.RawMessage, limit int, temperature float64, destination any) error {
	m, err := c.converse(ctx, []message{{Role: "system", Text: system}, {Role: "user", Text: text}}, nil, format, limit, temperature)
	if err != nil {
		return err
	}
	if err := json.Unmarshal([]byte(m.Text), destination); err != nil {
		return fmt.Errorf("the model left the format: %w", err)
	}
	return nil
}

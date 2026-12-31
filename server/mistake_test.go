package main

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestWokenByMistake(t *testing.T) {
	var seen []message
	c, _ := testHome(t, uses("not_understood", `{}`), uses("not_understood", `{}`), uses("talk", `{"say":"Hi!"}`))
	a := c.agent
	a.Memory = NewMemory(t.TempDir())
	now := time.Now()
	p, err := a.Listen(t.Context(), "owned a key the chavvy", nil, nil, now, Situation{MaybeMistake: true})
	if err != nil || p.Reason != notUnderstoodReason || p.Turn == "" {
		t.Fatal(p, err)
	}
	if m := a.Memory.all(now, false); len(m) != 1 || m[0].Sentence != "" || m[0].Speech != "" {
		t.Fatal("other people's talk is not kept", m)
	}
	// Someone who tapped him and was not understood stays in the log, so it can be fixed.
	if _, err := a.Listen(t.Context(), "owned a key the chavvy", nil, nil, now, Situation{}); err != nil {
		t.Fatal(err)
	}
	if m := a.Memory.all(now, false); len(m) != 2 || m[1].Sentence == "" {
		t.Fatal(m)
	}
	if seen = a.Memory.recent(now, time.Hour, false); len(seen) != 0 {
		t.Fatal(seen)
	}
}

// Conversations that are not with him: Portuguese written as English by a recognizer, and English between other people. All invented.
var notForHim = []string{
	"the shower a poor talk oh so", "owned a key the chavvy", "come at a sopa a gory", "vamoose jaunty are", "kay my sue go", "abby a porta poor of four", "too jar come eel",
	"men eno please a row pa", "see lent see oh ah gore a", "a ma nya tame prova", "called a coma chilla",
	"yeah he said he'd be home by six", "put your shoes on buddy we're late", "she was so funny in that show", "and then he told her it was over", "no honey I already paid that one", "welcome back to the second half folks",
	"I told him that yesterday", "okay so then we turned left at the gas station",
}

// Real requests right after "Hey Milo".
var wasForHim = []string{
	"what's the weather today", "set a timer for ten minutes", "we ran out of milk", "remind me to call grandma tomorrow at 5", "why is the sky blue", "tell me a joke", "good morning", "how are you",
	"did we talk about our vacation", "did we talk about buying a dog", "what do we have to do today", "I finished my homework", "can you tell me a story about a dragon", "how much battery do you have", "what is seven times eight",
	"I'm bored", "you're my best friend", "is it cold outside", "what can you do", "add eggs and bread to the shopping list", "me want story dinosaur", "who is the president of Brazil",
}

// Measures with the real model: MILO_MODEL, MILO_DATA and MILO_MISTAKE=1.
func TestMeasuresMistakes(t *testing.T) {
	model, folder := os.Getenv("MILO_MODEL"), os.Getenv("MILO_DATA")
	if model == "" || folder == "" || os.Getenv("MILO_MISTAKE") == "" {
		t.Skip("needs MILO_MODEL, MILO_DATA and MILO_MISTAKE")
	}
	b, err := OpenLibrary(filepath.Join(folder, "library.db"))
	if err != nil {
		t.Fatal(err)
	}
	tp := NewWeather(t.TempDir())
	saveJSON(filepath.Join(tp.folder, "place.json"), Place{Name: "Test City"})
	fakeForecast(t, tp, time.Now())
	a := &Agent{Brain: &Brain{Ollama: "http://127.0.0.1:11434", Choice: func() Choice { return Choice{model, 30} }, Library: b, Weather: tp}, Memory: NewMemory(t.TempDir())}
	cached := loadPhoneTools(t)
	for i, l := range [][]string{notForHim, wasForHim} {
		silent := 0
		for _, f := range l {
			ini := time.Now()
			p, err := a.Listen(context.Background(), f, nil, cached, time.Now(), Situation{MaybeMistake: true})
			for err == nil && len(p.Calls) > 0 {
				var r []Result
				for _, c := range p.Calls {
					r = append(r, fakePhone(c))
				}
				p, err = a.Resume(context.Background(), p.Id, r)
			}
			if err != nil {
				t.Fatal(f, err)
			}
			that := "speaks"
			if p.Reason == notUnderstoodReason {
				that = "stays silent"
				silent++
			}
			t.Logf("%s %4.1fs %q => %s (%s) %s", that, time.Since(ini).Seconds(), f, cut(p.Speech, 90), p.Reason, strings.Join(p.Sources, ","))
			a.Memory.Erase()
		}
		t.Logf("%s: stayed silent in %d of %d", []string{"not for him", "for him"}[i], silent, len(l))
	}
}

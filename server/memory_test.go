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

func TestPromises(t *testing.T) {
	for _, s := range []string{
		"Okay, I've set a timer for five minutes!", "I set the timer for you.", "I’ll set a timer for five minutes.", "Sure! I will remind you to call Mia at 5.", "Your timer is set.",
		"The timer is now running.", "Got it, milk is on the list.", "I added milk to your list.", "I'll let you know when it's done.", "I have created that task for you.",
		"Five minutes, starting now!", "Let me set that timer for you.", "I just saved it.", "You're all set!", "I'll go ahead and add that to the list. Anything else?",
	} {
		if !promised(s) {
			t.Error("should be a promise:", s)
		}
	}
	for _, s := range []string{
		"I can set a timer for you. How many minutes?", "I'll set a timer for you! How many minutes do you need?", "How long should the timer be?", "I can help you make a task. What should I remind you to do?",
		"I am happy to see you!", "It is ten past four.", "I love making people laugh. Why did the chicken cross the road?", "Seven plus five is twelve.", "Good morning! How can I help?",
		"I can certainly set a timer for you. How many minutes should I set it for?", "I can set timers, save reminders and keep the shopping list.", "I can't play music yet.", "Great job on your test!",
	} {
		if promised(s) {
			t.Error("not a promise:", s)
		}
	}
	for _, s := range []string{"I don't keep a memory of our past conversations.", "I'm sorry, I can't set timers.", "I don't have access to the home PC.", "I cannot create tasks."} {
		if !denied(s) {
			t.Error("should be a denial:", s)
		}
	}
	for _, s := range []string{"I don't see any active timers right now.", "You have no tasks today.", "You have two reminders for tomorrow.", "There are no timers running.", "The shopping list is empty."} {
		if !described(s) {
			t.Error("should ask to look:", s)
		}
	}
	for _, s := range []string{"I can save reminders and set timers.", "Do you have a task for me?", "You have a lovely voice!", "What would you like the reminder to be?"} {
		if described(s) {
			t.Error("says nothing about the lists:", s)
		}
	}
	if denied("I can't play music yet.") || denied("I can remember what you asked.") {
		t.Error("not a denial")
	}
}

func withMemory(t *testing.T, speeches ...string) (*Agent, []Tool) {
	c, _ := testHome(t, speeches...)
	c.agent.Memory = NewMemory(t.TempDir())
	return c.agent, []Tool{{Name: "set_timer", Description: "x", Input: schema(`{}`)}}
}

func TestSaysDoneOnlyAfterDoing(t *testing.T) {
	promises := uses("talk", `{"say":"Okay, I set a timer for five minutes!"}`)
	a, cached := withMemory(t, promises, uses("set_timer", `{"minutes":5}`))
	p, err := a.Speak(t.Context(), "set a timer for five minutes", nil, cached, time.Now())
	if err != nil || len(p.Calls) != 1 || p.Calls[0].Name != "set_timer" {
		t.Fatal("should insist until the tool is used:", p, err)
	}
	p, err = a.Resume(t.Context(), p.Id, []Result{{Text: "Okay, 5 minutes, starting now!", Ready: true, Knows: true}})
	if err != nil || p.Speech != "Okay, 5 minutes, starting now!" || p.Turn == "" {
		t.Fatal(p, err)
	}
	l := a.Memory.all(time.Now(), false)
	if len(l) != 1 || len(l[0].Uses) != 1 || !l[0].Uses[0].OK || !l[0].Uses[0].Phone || len(l[0].Notices) != 1 {
		t.Fatalf("%+v", l)
	}

	// The stubborn model does not manage to lie.
	a, cached = withMemory(t, promises)
	p, err = a.Speak(t.Context(), "set a timer for five minutes", nil, cached, time.Now())
	if err != nil || p.Speech != didNotDo || p.Knows {
		t.Fatal(p, err)
	}
	// The tool failed on the phone, and the model says it worked.
	a, cached = withMemory(t, uses("set_timer", `{}`), "Your timer is set!")
	p, _ = a.Speak(t.Context(), "set a timer", nil, cached, time.Now())
	p, err = a.Resume(t.Context(), p.Id, []Result{{Text: "That did not work: something is missing."}})
	if err != nil || p.Speech != didNotDo {
		t.Fatal(p, err)
	}
}

func TestRemembersAcrossConversations(t *testing.T) {
	a, cached := withMemory(t, uses("recall", `{"day":"today"}`), "You asked me for a timer.")
	now := time.Now()
	usage := []Use{{"set_timer", map[string]any{"minutes": 5}, "Okay, 5 minutes, starting now!", true, true}}
	a.Memory.Store(Recollection{Id: "old", At: now.AddDate(0, 0, -8), Sentence: "old secret", Speech: "x"}, now)
	a.Memory.Store(Recollection{Id: "a", At: now.Add(-10 * time.Minute), Sentence: "set a timer", Uses: usage, Speech: "Okay, 5 minutes, starting now!"}, now)
	r := a.Memory.recent(now, recentConversation, false)
	if len(r) != 4 || r[1].Calls[0].Function.Name != "set_timer" || r[2].Role != "tool" {
		t.Fatalf("%+v", r)
	}
	if len(a.Memory.recent(now, 2*time.Minute, false)) != 0 {
		t.Fatal("in front of a stranger, only their own conversation")
	}
	if s := a.Memory.tell("week", now, false); !strings.Contains(s, "set a timer") || !strings.Contains(s, "5 minutes") || strings.Contains(s, "old secret") {
		t.Fatal(s)
	}
	p, err := a.Speak(t.Context(), "what did I ask you before", nil, cached, now)
	if err != nil || p.Speech != "You asked me for a timer." {
		t.Fatal(p, err)
	}
	b, _ := os.ReadFile(a.Memory.file)
	if strings.Contains(string(b), "old secret") {
		t.Fatal("the expired one stayed in the file")
	}
	if i, _ := os.Stat(a.Memory.file); i.Mode().Perm() != 0o600 {
		t.Fatal(i.Mode())
	}
	a.Memory.Correct("a", "Got it.", now)
	if l := a.Memory.all(now, false); l[0].Speech != "Got it." {
		t.Fatalf("%+v", l)
	}

	a.Speak(t.Context(), "how many pills can I take", nil, cached, now)
	b, _ = os.ReadFile(a.Memory.file)
	if strings.Contains(string(b), "pills") {
		t.Fatal("a sensitive subject is not written down")
	}

	a2, _ := withMemory(t, uses("forget_talks", `{}`))
	a2.Memory = a.Memory
	a2.Speak(t.Context(), "forget the library book", nil, cached, now)
	if len(a.Memory.all(now, false)) == 0 {
		t.Fatal("nobody asked to erase the memory")
	}
	a3, _ := withMemory(t, uses("forget_talks", `{}`))
	a3.Memory = a.Memory
	if p, err := a3.Speak(t.Context(), "forget everything we talked about", nil, cached, now); err != nil || !p.Knows || len(a.Memory.all(now, false)) != 0 {
		t.Fatal(p, err)
	}
}

func TestMalformedCall(t *testing.T) {
	failures := 2
	o := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if failures > 0 {
			failures--
			w.WriteHeader(500)
			w.Write([]byte(`{"error":"expected 'call:' prefix"}`))
			return
		}
		json.NewEncoder(w).Encode(map[string]any{"message": map[string]any{"content": "Hello!"}})
	}))
	defer o.Close()
	a := &Agent{Brain: &Brain{Ollama: o.URL, Choice: func() Choice { return defaultChoice }}}
	if p, err := a.Speak(t.Context(), "hi", nil, nil, time.Now()); err != nil || p.Speech != "Hello!" {
		t.Fatal(p, err)
	}
	failures = 99
	p, err := a.Speak(t.Context(), "hi", nil, nil, time.Now())
	if err != nil || p.Reason != confusedReason || a.failed.Load() {
		t.Fatal("not a dropped connection:", p, err)
	}
}

func TestCableQuestionsStaySeparate(t *testing.T) {
	a, cached := withMemory(t, uses("recall", `{"day":"today"}`), "Nothing.", uses("forget_talks", `{}`))
	now := time.Now()
	for i, f := range []string{"we need milk", "remind me about the plant", "old cable question"} {
		a.Memory.Store(Recollection{Id: strings.Repeat(string(rune('a'+i)), 32), At: now.Add(-time.Minute), Sentence: f, Speech: "ok", Test: i == 1}, now)
	}
	if n, err := a.Memory.MarkTest([]string{"cccccccc", "c", "zzzzzzzz"}, now); n != 1 || err != nil {
		t.Fatal(n, err)
	}
	if s := a.Memory.tell("week", now, false); !strings.Contains(s, "milk") || strings.Contains(s, "plant") || strings.Contains(s, "cable") {
		t.Fatal(s)
	}
	if s := a.Memory.tell("week", now, true); strings.Contains(s, "milk") || !strings.Contains(s, "plant") {
		t.Fatal(s)
	}
	if _, err := a.Listen(t.Context(), "what did I ask", nil, cached, now, Situation{Test: true}); err != nil || len(a.Memory.all(now, true)) != 3 || len(a.Memory.all(now, false)) != 1 {
		t.Fatal("the cable question goes in the log, on the tests' side", err)
	}
	if p, err := a.Listen(t.Context(), "forget everything we talked about", nil, cached, now, Situation{Test: true}); err != nil || !p.Knows {
		t.Fatal(p, err)
	}
	if len(a.Memory.all(now, true)) != 0 || len(a.Memory.all(now, false)) != 1 {
		t.Fatal("a test does not erase the family's memory")
	}
}

func TestFindsOldTopic(t *testing.T) {
	m := NewMemory(t.TempDir())
	now := time.Date(2030, 5, 16, 18, 0, 0, 0, time.Local) // thursday
	g := func(days int, sentence, speech string, usages ...Use) {
		m.Store(Recollection{Id: newTurnID(), At: now.AddDate(0, 0, -days), Sentence: sentence, Speech: speech, Uses: usages}, now)
	}
	g(6, "we are flying to Argentina in July", "How exciting!")
	g(3, "my tooth hurts a little when I chew ice", "Oh no!")
	g(3, "the swimming lessons moved to the big pool", "Okay, I'll keep that in mind this week.")
	for range 30 {
		g(1, "what is the weather", "It is sunny.")
	}
	g(1, "what did I say about swimming", "Lessons moved.", Use{Name: "recall"})
	for _, c := range []struct {
		day, sentence string
		near          []string
		wants         string
	}{
		{"week", "what did I tell you about the swim lesson", nil, "big pool"},
		{"today", "do you remember what I said about swimming", nil, "big pool"},
		{"week", "did we talk about our trip", []string{"trip", "vacation", "flying", "travel"}, "Argentina"},
		{"week", "what did I say about Argentiina", nil, "Argentina"},
		{"monday", "what did we talk about on Monday", nil, "tooth"},
	} {
		s := m.remember(c.day, c.sentence, c.near, now, false)
		if !strings.Contains(s, c.wants) || strings.Contains(s, "weather") || strings.Contains(s, "what did I say about swimming") {
			t.Errorf("%s: %s", c.sentence, s)
		}
	}
	if s := m.remember("week", "what did I say about the piano", []string{"music"}, now, false); !strings.HasPrefix(s, "No talk this week is about") {
		t.Error(s)
	}
	if s := m.remember("week", "what did I ask you before", nil, now, false); strings.HasPrefix(s, "No talk") || !strings.Contains(s, "older talks not shown") {
		t.Error(s)
	}
}

func TestExpiredLeaveTheFileWithoutNewConversation(t *testing.T) {
	m := NewMemory(t.TempDir())
	now := time.Now()
	m.Store(Recollection{Id: "a", At: now, Sentence: "old secret", Speech: "x"}, now)
	m.Store(Recollection{Id: "b", At: now.Add(24 * time.Hour), Sentence: "newer", Speech: "x"}, now)
	m.removeExpired(now.Add(7*24*time.Hour + time.Minute))
	b, _ := os.ReadFile(m.file)
	if strings.Contains(string(b), "old secret") || !strings.Contains(string(b), "newer") {
		t.Fatal(string(b))
	}
}

func TestSearchByMeaning(t *testing.T) {
	a, cached := withMemory(t, uses("recall", `{"day":"week","about":["vacation"]}`), `{"lines":[2,9]}`, "You are flying to Argentina in July.")
	now := time.Now()
	a.Memory.Store(Recollection{Id: "b", At: now.AddDate(0, 0, -6), Sentence: "we need milk", Speech: "Okay!"}, now)
	a.Memory.Store(Recollection{Id: "a", At: now.AddDate(0, 0, -5), Sentence: "we are flying to Argentina in July", Speech: "Nice!"}, now)
	if p, err := a.Speak(t.Context(), "did we talk about our vacation", nil, cached, now); err != nil || !strings.Contains(p.Speech, "Argentina") {
		t.Fatal(p, err)
	}
	if l := a.Memory.all(now, false); len(l) != 3 || len(l[2].Uses) != 1 || !strings.Contains(l[2].Uses[0].Result, "Argentina") || strings.Contains(l[2].Uses[0].Result, "milk") {
		t.Fatalf("%+v", l)
	}
}

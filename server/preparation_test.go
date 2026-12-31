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

type modelRequest struct {
	Messages []message
	Tools    json.RawMessage
	Options  map[string]any
}

// listener is a fake Ollama that keeps what it received.
func listener(t *testing.T, speeches ...string) (*Agent, *[]modelRequest) {
	t.Helper()
	var seenPeople []modelRequest
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var p modelRequest
		json.NewDecoder(r.Body).Decode(&p)
		seenPeople = append(seenPeople, p)
		m := map[string]any{"content": "Hi!"}
		if len(speeches) > 0 {
			if m["content"] = speeches[0]; strings.HasPrefix(speeches[0], "[") {
				m = map[string]any{"content": "", "tool_calls": json.RawMessage(speeches[0])}
			}
			speeches = speeches[1:]
		}
		json.NewEncoder(w).Encode(map[string]any{"message": m})
	}))
	t.Cleanup(s.Close)
	return &Agent{Brain: &Brain{Ollama: s.URL, Choice: func() Choice { return defaultChoice }}}, &seenPeople
}

var ofDevice = []Tool{{Name: "phone_status", Input: schema(`{}`)}, {Name: "get_list", Input: schema(`{}`)}}

// What the model read ahead must be, letter by letter, the start of a real conversation. Otherwise it reads everything again.
func TestPreparationServesTheConversation(t *testing.T) {
	a, v := listener(t)
	a.Memory = NewMemory(t.TempDir())
	a.storage = t.TempDir() + "/f.json"
	if err := a.Prepare(t.Context()); err != nil || len(*v) != 0 {
		t.Fatal("without knowing the phone there is nothing to read:", err, len(*v))
	}
	a.know(ofDevice)
	// After a restart, the tools come from the file.
	b := &Agent{Brain: a.Brain, Memory: a.Memory, storage: a.storage}
	if err := b.Prepare(t.Context()); err != nil {
		t.Fatal(err)
	}
	if _, err := b.Listen(t.Context(), "hello", nil, ofDevice, time.Now(), Situation{WithStranger: true, MaybeMistake: true}); err != nil {
		t.Fatal(err)
	}
	p := *v
	if len(p) != 3 || p[0].Options["num_predict"] != 1.0 {
		t.Fatal(len(p))
	}
	for _, x := range p[:2] {
		if string(x.Tools) != string(p[2].Tools) || x.Messages[0].Text != p[2].Messages[0].Text || x.Options["num_ctx"] != p[2].Options["num_ctx"] {
			t.Error("the preparation is not the start of the conversation")
		}
	}
	if p[0].Messages[1].Text[0] == p[1].Messages[1].Text[0] {
		t.Error("the two preparations must differ from the first letter")
	}
}

// After the Mac restarts, Ollama comes up after Milo. Nobody needs to speak or connect the phone for it to recover.
func TestRetriesUntilOllamaIsUp(t *testing.T) {
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	address := busy.Addr().String()
	busy.Close()
	a, v := listener(t)
	a.storage = t.TempDir() + "/f.json"
	a.prepare = a.Prepare
	a.know(ofDevice)
	forReal := a.Ollama
	a.Ollama = "http://" + address
	end := make(chan struct{})
	go func() { a.warmUpAtStart(t.Context(), 20*time.Millisecond, 50*time.Millisecond); close(end) }()
	time.Sleep(150 * time.Millisecond)
	if !a.failed.Load() || len(*v) != 0 {
		t.Fatal("Ollama should still be missing here")
	}
	// Ollama comes up now, at the same address.
	l, err := net.Listen("tcp", address)
	if err != nil {
		t.Fatal(err)
	}
	u, _ := url.Parse(forReal)
	s := &http.Server{Handler: httputil.NewSingleHostReverseProxy(u)}
	go s.Serve(l)
	defer s.Close()
	select {
	case <-end:
	case <-time.After(5 * time.Second):
		t.Fatal("gave up on Ollama")
	}
	if len(*v) != 3 || len((*v)[1].Tools) == 0 || a.failed.Load() {
		t.Error("after loading, read the instructions:", len(*v))
	}
}

func TestOtherVersionsReachTheModel(t *testing.T) {
	a, v := listener(t)
	a.Listen(t.Context(), "I have some tests", nil, nil, time.Now(), Situation{Other: []string{"I have some tests.", "I have some tasks", "i have SOME tasks"}})
	if d := (*v)[0].Messages[1].Text; !strings.Contains(d, `It may also have been: "I have some tasks". Answer`) {
		t.Error(d)
	}
	a.Listen(t.Context(), "hello", nil, nil, time.Now(), Situation{Other: []string{"Hello!"}})
	if d := (*v)[1].Messages[1].Text; strings.Contains(d, "microphone") {
		t.Error(d)
	}
	if r, _ := a.Listen(t.Context(), "take my bills", nil, nil, time.Now(), Situation{Other: []string{"take my pills"}}); r.Reason != sensitiveReason {
		t.Error("in doubt about medicine, a grown-up:", r)
	}
}

func TestBatteryOnlyAfterLooking(t *testing.T) {
	const real = "My battery is at 8 percent, and I'm plugged in. My battery is 31 degrees. I feel just fine."
	for _, p := range []struct{ invented, speech, wants string }{
		{"I'm not charging, and I have 98 percent.", "I'm not charging right now.", "My battery is at 8 percent, and I'm plugged in."},
		{"My battery is great!", "My battery is at 98 percent!", "My battery is at 8 percent, and I'm plugged in."},
		{"I'm fully charged!", "Yes, I'm plugged in, at 8 percent.", "Yes, I'm plugged in, at 8 percent."},
	} {
		a, v := listener(t, uses("talk", `{"say":"`+p.invented+`"}`), uses("phone_status", `{}`), p.speech)
		r, err := a.Listen(t.Context(), "are you charging", nil, ofDevice, time.Now(), Situation{})
		if err != nil || len(r.Calls) != 1 {
			t.Fatal(p.invented, r, err)
		}
		if r, err = a.Resume(t.Context(), r.Id, []Result{{Text: real, Knows: true}}); err != nil || r.Speech != p.wants || len(*v) != 3 {
			t.Error(r, err, len(*v))
		}
	}
	for _, s := range []string{"Batteries store energy.", "I love charging into battle!", "Put the batteries on the list."} {
		if reMyBattery.MatchString(s) {
			t.Error(s)
		}
	}
}

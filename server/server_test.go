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

// testHome has a library of two articles and a model that says, in order, whatever the test tells it to.
func testHome(t *testing.T, speeches ...string) (*Home, http.Handler) {
	t.Helper()
	model := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		s := speeches[0]
		if len(speeches) > 1 {
			speeches = speeches[1:]
		}
		// Anything starting with "[" is a tool request.
		m := map[string]any{"content": s}
		if strings.HasPrefix(s, "[") {
			m = map[string]any{"content": "", "tool_calls": json.RawMessage(s)}
		}
		json.NewEncoder(w).Encode(map[string]any{"message": m})
	}))
	t.Cleanup(model.Close)
	folder := t.TempDir()
	b := testLibrary(t, folder)
	_, fingerprint, err := certificate(folder)
	if err != nil {
		t.Fatal(err)
	}
	c := &Home{folder: folder, fingerprint: fingerprint, agent: &Agent{Brain: &Brain{Ollama: model.URL, Choice: func() Choice { return readChoice(folder) }, Library: b, Weather: NewWeather(folder)}}}
	return c, c.routes()
}

func testLibrary(t *testing.T, folder string) *Library {
	t.Helper()
	tf := filepath.Join(folder, "a.tfrecord")
	saveTFRecord(t, tf, map[string]string{
		"Spider": "Spiders are arachnids. A spider has eight legs and makes webs from silk that it uses to catch insects.",
		"Moon":   "The Moon is Earth's only natural satellite. We usually see it in the night sky and also during the day.",
	})
	if err := CreateLibrary(filepath.Join(folder, "library.db"), []string{tf}); err != nil {
		t.Fatal(err)
	}
	b, err := OpenLibrary(filepath.Join(folder, "library.db"))
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func send(h http.Handler, method, filePath, key string, body any) (int, map[string]any) {
	b, _ := json.Marshal(body)
	r := httptest.NewRequest(method, filePath, bytes.NewReader(b))
	if key != "" {
		r.Header.Set("Authorization", "Bearer "+key)
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	var m map[string]any
	json.Unmarshal(w.Body.Bytes(), &m)
	return w.Code, m
}

func uses(name, args string) string {
	return `[{"function":{"name":"` + name + `","arguments":` + args + `}}]`
}

var spiderSearch = uses("look_up", `{"question":"how many legs does a spider have","titles":["Spiders"],"clues":["legs"]}`)

func TestPairsAndAnswers(t *testing.T) {
	c, h := testHome(t, spiderSearch, `{"answer":"A spider has eight legs.","found":true}`)
	question := map[string]any{"text": "how many legs does a spider have"}
	if s, _ := send(h, "POST", "/talk", "", question); s != 401 {
		t.Fatal("without pairing:", s)
	}
	pair := func(code string) (int, map[string]any) {
		return send(h, "POST", "/pair", "", map[string]string{"name": "Milo", "proof": proof(code, "milo", c.fingerprint)})
	}
	k, _ := NewCode(c.folder)
	if s, _ := pair("wrong"); s != 403 {
		t.Fatal("wrong code:", s)
	}
	s, r := pair(k)
	if s != 200 || r["proof"] != proof(k, "home", c.fingerprint) {
		t.Fatal(s, r)
	}
	if s, _ := pair(k); s != 410 {
		t.Fatal("the code works once:", s)
	}
	if s, r := send(h, "POST", "/talk", r["token"].(string), question); s != 200 || r["known"] != true || r["say"] != "A spider has eight legs." {
		t.Fatal(s, r)
	}
	if s, _ := send(h, "GET", "/health", "other", nil); s != 401 {
		t.Fatal("another key:", s)
	}
}

func TestStory(t *testing.T) {
	c, _ := testHome(t, uses("tell_story", `{"about":"a dinosaur"}`), `{"story":"Once upon a time, Pip *smiled*. The end! 😊"}`)
	r, err := c.agent.Speak(t.Context(), "tell me a dinosaur story", nil, nil, time.Now())
	if err != nil || r.Speech != "Here is a made-up story. Once upon a time, Pip smiled. The end!" || clear("Hi  there") != "Hi there" {
		t.Error(r, err)
	}
}

func TestCodeLocksAfterErrors(t *testing.T) {
	c, h := testHome(t, "")
	k, _ := NewCode(c.folder)
	for range codeErrors {
		send(h, "POST", "/pair", "", map[string]string{"proof": "x"})
	}
	if s, _ := send(h, "POST", "/pair", "", map[string]string{"proof": proof(k, "milo", c.fingerprint)}); s != 410 {
		t.Fatal(s)
	}
}

func TestNeverInvents(t *testing.T) {
	for _, p := range []struct{ question, title, answer, reason string }{
		{"how many legs does a spider have", "Spiders", `{"answer":"A spider has 10 legs.","found":true}`, "no source: 10"},
		{"how many legs does a spider have", "Spiders", `{"answer":"A spider is brown.","found":false}`, "the passages do not answer"},
		{"tell me about spiders", "Spiders", `{"answer":"A spider eats insects and they die of starvation.","found":true}`, "sensitive"},
		{"zorblax teeth", "Zorblax", "", "nothing in the library"},
	} {
		c, _ := testHome(t, p.answer)
		r, err := c.agent.lookup(t.Context(), p.question, []string{p.title}, nil)
		if err != nil || r.Knows || r.Reason != p.reason {
			t.Errorf("%s: %+v %v", p.reason, r, err)
		}
	}
}

// The phone's tools go back and forth: the computer asks, the phone uses them, and the line is checked against what it returned.
func TestPhoneTools(t *testing.T) {
	state := uses("phone_status", `{}`)
	battery := map[string]any{"text": "My battery is at 64 percent.", "known": true}
	cached := []map[string]any{{"name": "phone_status", "inputSchema": map[string]any{"type": "object"}}, {"name": "get_list", "inputSchema": map[string]any{"type": "object"}}}
	for _, p := range []struct {
		name    string
		model   []string
		returns map[string]any
		speech  string
	}{
		{"retells", []string{state, "I have 64 percent left!"}, battery, "I have 64 percent left!"},
		{"made-up number", []string{state, "I have 90 percent left!"}, battery, "My battery is at 64 percent."},
		{"empty answer", []string{state, ""}, battery, "My battery is at 64 percent."},
		{"already the spoken line", []string{state, "should not be used"}, map[string]any{"text": "Got it.", "final": true, "known": true}, "Got it."},
		{"medicine is not retold", []string{uses("get_list", `{"list":"reminders"}`), "Take two pills now!"}, map[string]any{"text": "Today: take your medicine at 7:00 AM.", "known": true}, "Today: take your medicine at 7:00 AM."},
	} {
		c, h := testHome(t, p.model...)
		if err := saveJSON(c.file("devices.json"), []device{{Key: digest("k")}}); err != nil {
			t.Fatal(err)
		}
		s, r := send(h, "POST", "/talk", "k", map[string]any{"text": "you ok buddy", "tools": cached})
		if s != 200 || r["id"] == nil || r["say"] != "" {
			t.Fatal(p.name, s, r)
		}
		back := map[string]any{"id": r["id"], "results": []any{p.returns}}
		if s, r := send(h, "POST", "/talk", "k", back); s != 200 || r["say"] != p.speech || r["known"] != true || r["call"] != nil {
			t.Error(p.name, s, r)
		}
		if s, _ := send(h, "POST", "/talk", "k", back); s != 503 {
			t.Error(p.name, "the conversation works once:", s)
		}
	}
}

func TestReasonsThePhoneKnows(t *testing.T) {
	for sentence, p := range map[string][2]string{
		"how many pills can I take": {"hi", sensitiveReason},
		"I bumped my head":          {uses("ask_a_grown_up", `{}`), sensitiveReason},
		"a or the of":               {uses("not_understood", `{}`), notUnderstoodReason},
	} {
		c, _ := testHome(t, p[0])
		if r, err := c.agent.Speak(t.Context(), sentence, nil, nil, time.Now()); err != nil || r.Knows || r.Reason != p[1] {
			t.Error(sentence, r, err)
		}
	}
	// A model that only asks for tools that do not exist stops after a few rounds.
	c, _ := testHome(t, uses("nothing", `{}`))
	if r, err := c.agent.Speak(t.Context(), "hi", nil, nil, time.Now()); err != nil || r.Knows || r.Speech != dontKnow {
		t.Error(r, err)
	}
}

func TestModelChange(t *testing.T) {
	p := t.TempDir()
	if e := readChoice(p); e != defaultChoice {
		t.Error(e)
	}
	if err := (Choice{"gemma4:12b", 5}).store(p); err != nil || readChoice(p) != (Choice{"gemma4:12b", 5}) {
		t.Error(err, readChoice(p))
	}
	for _, e := range []Choice{{"kimi-k2.5:cloud", 30}, {"gpt-oss:120b-cloud", 30}, {"", 30}, {"gemma4:e4b", 0}} {
		if e.store(p) == nil {
			t.Error("accepted", e)
		}
	}
}

func TestReady(t *testing.T) {
	var fell, noModel atomic.Bool
	var conversations atomic.Int32
	o := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/api/show" && noModel.Load() || r.URL.Path == "/api/chat" && fell.Load() {
			w.WriteHeader(404)
			w.Write([]byte(`{"error":"model not found"}`))
			return
		}
		if r.URL.Path == "/api/chat" {
			conversations.Add(1)
		}
		w.Write([]byte(`{"message":{"content":"ok"}}`))
	}))
	c := &Brain{Ollama: o.URL, Choice: func() Choice { return defaultChoice }}
	if !c.Ready(t.Context()) || conversations.Load() != 0 {
		t.Fatal("should be ready, without loading the model into memory")
	}
	noModel.Store(true)
	if c.Ready(t.Context()) {
		t.Fatal("without the model it is not ready")
	}
	noModel.Store(false)
	fell.Store(true)
	if c.warmUp(t.Context()) == nil || c.Ready(t.Context()) {
		t.Fatal("after a failure it is not ready")
	}
	fell.Store(false)
	for i := 0; i < 100 && !c.Ready(t.Context()); i++ {
		time.Sleep(20 * time.Millisecond)
	}
	if !c.Ready(t.Context()) {
		t.Fatal("should come back by itself")
	}
	o.Close()
	if c.Ready(t.Context()) {
		t.Fatal("with Ollama closed it is not ready")
	}
}

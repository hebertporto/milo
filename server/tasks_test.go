package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"
)

// Tuesday, January 12, 2027.
func tue(h, m int) time.Time { return time.Date(2027, 1, 12, h, m, 0, 0, time.Local) }

func testDatabase(t *testing.T) (*Tasks, string) {
	t.Helper()
	x, err := OpenTasks(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { x.db.Close() })
	p, err := x.SavePerson(Person{Name: "Mia", Role: "child"})
	if err != nil {
		t.Fatal(err)
	}
	return x, p.ID
}

func brush(who string) HomeTask {
	return HomeTask{Who: who, Title: "Brush your teeth", Speech: "it's time to brush your teeth.", Time: "07:10", Until: "07:20", Days: []int{1, 2, 3, 4, 5}, Later: "yes", DayOff: true}
}

func factOf(id, task, what string, at time.Time) Fact {
	return Fact{ID: id, When: at.Format(time.RFC3339), Day: at.Format(time.DateOnly), Task: task, What: what, By: "screen"}
}

func turnOf(t *testing.T, x *Tasks, now time.Time) Turn {
	t.Helper()
	v, err := x.Turns("2027-01-01", now)
	if err != nil || len(v) != 1 {
		t.Fatalf("wanted one turn, got %d (%v)", len(v), err)
	}
	return v[0]
}

func TestTurnOfTheDay(t *testing.T) {
	x, mia := testDatabase(t)
	r, err := x.Store(brush(mia), tue(6, 0))
	if err != nil {
		t.Fatal(err)
	}
	check := func(now time.Time, wants string) Turn {
		t.Helper()
		v := turnOf(t, x, now)
		if v.State != wants {
			t.Errorf("at %s wanted %s, got %s", now.Format("15:04"), wants, v.State)
		}
		return v
	}
	check(tue(6, 0), "waiting")
	// If Milo has not fetched the tasks, an expired turn does not become his fault.
	check(tue(8, 0), "waiting")
	x.adjust("milo_since", "2027-01-12")
	check(tue(7, 24), "waiting")
	check(tue(8, 0), "mute")
	called := factOf("a1", r.ID, "called", tue(7, 10))
	for range 2 { // a repeat does not count twice
		if err := x.Record([]Fact{called}); err != nil {
			t.Fatal(err)
		}
	}
	if v := check(tue(7, 11), "open"); len(v.Calls) != 1 || v.Calls[0] != "07:10" {
		t.Error(v.Calls)
	}
	check(tue(7, 26), "missed")
	x.Record([]Fact{factOf("a2", r.ID, "done", tue(7, 40))})
	check(tue(8, 0), "late")
	x.Record([]Fact{factOf("a3", r.ID, "undone", tue(7, 41))})
	check(tue(8, 0), "missed")
	// An old fact that arrives late goes into its place.
	x.Record([]Fact{factOf("a4", r.ID, "done", tue(7, 15))})
	check(tue(8, 0), "missed")
	x.Record([]Fact{factOf("a5", r.ID, "done", tue(7, 42))})
	if v := check(tue(8, 0), "late"); v.By != "screen" {
		t.Error(v.By)
	}
	if err := x.Record([]Fact{{ID: "x", When: "yesterday", Day: "2027-01-12", Task: r.ID, What: "done", By: "screen"}}); err == nil {
		t.Error("accepted a fact without a time")
	}
}

func TestAddedAfterItsTimeIsNotMiloFailure(t *testing.T) {
	x, mia := testDatabase(t)
	x.adjust("milo_since", "2027-01-01")
	x.Store(brush(mia), tue(12, 0))
	if v := turnOf(t, x, tue(12, 1)); v.State != "waiting" {
		t.Error(v.State)
	}
}

func TestChangingTheRuleKeepsThePast(t *testing.T) {
	x, mia := testDatabase(t)
	r, _ := x.Store(brush(mia), tue(6, 0))
	fourth := tue(6, 0).AddDate(0, 0, 1)
	if err := x.PrepareDay(fourth); err != nil {
		t.Fatal(err)
	}
	r.Title, r.Time, r.Until = "Floss", "07:15", "07:25"
	if _, err := x.Store(r, fourth); err != nil {
		t.Fatal(err)
	}
	v, _ := x.Turns("2027-01-01", fourth)
	if len(v) != 2 || v[0].Title != "Brush your teeth" || v[1].Title != "Floss" || v[1].Time != "07:15" {
		t.Fatalf("%+v", v)
	}
	if err := x.Erase(r.ID, fourth); err != nil {
		t.Fatal(err)
	}
	if v, _ = x.Turns("2027-01-01", fourth); len(v) != 1 {
		t.Fatalf("erasing today should leave only the day before: %+v", v)
	}
	if err := x.Restore(r.ID, fourth); err != nil {
		t.Fatal(err)
	}
	if v, _ = x.Turns("2027-01-01", fourth); len(v) != 2 {
		t.Fatalf("undo did not bring back today's turn: %+v", v)
	}
	if err := x.Erase("nothing", fourth); err != errEmpty {
		t.Error(err)
	}
}

func TestDaysAndDaysOff(t *testing.T) {
	x, mia := testDatabase(t)
	f := []DayOff{{From: "2027-02-15", Return: "2027-02-16"}}
	sec, _ := time.ParseInLocation(time.DateOnly, "2027-02-15", time.Local)
	r := brush(mia)
	if r.validOn(sec, f) || !r.validOn(sec.AddDate(0, 0, 1), f) || r.validOn(sec.AddDate(0, 0, 5), f) {
		t.Error("wrong day off, return or Saturday")
	}
	r.DayOff = false
	if !r.validOn(sec, f) {
		t.Error("this one also counts on a day off")
	}
	turnOf := HomeTask{Date: "2027-02-15", DayOff: true}
	if !turnOf.validOn(sec, f) || turnOf.validOn(sec.AddDate(0, 0, 7), f) {
		t.Error("a one-time task only counts on its date")
	}
	if err := x.SaveDayOff(DayOff{From: "2027-01-12", Return: "2027-01-12"}, tue(6, 0)); err == nil {
		t.Error("accepted a day off with no return")
	}
	x.Store(brush(mia), tue(6, 0))
	x.SaveDayOff(DayOff{From: "2027-01-12", Return: "2027-01-13"}, tue(6, 0))
	if v, _ := x.Turns("2027-01-01", tue(6, 0)); len(v) != 0 {
		t.Error("today's day off should remove today's task")
	}
}

func TestRefusals(t *testing.T) {
	x, mia := testDatabase(t)
	for name, touches := range map[string]func(*HomeTask){
		"no person":             func(r *HomeTask) { r.Who = "nobody" },
		"no text":               func(r *HomeTask) { r.Title = "  " },
		"no day":                func(r *HomeTask) { r.Days = nil },
		"odd day":               func(r *HomeTask) { r.Days = []int{8} },
		"odd time":              func(r *HomeTask) { r.Time = "7:10" },
		"ends before it starts": func(r *HomeTask) { r.Until = "07:10" },
		"odd date":              func(r *HomeTask) { r.Date = "2027-02-31" },
		"invalid later":         func(r *HomeTask) { r.Later = "sure" },
	} {
		r := brush(mia)
		touches(&r)
		if _, err := x.Store(r, tue(6, 0)); err == nil {
			t.Error("accepted a task", name)
		}
	}
	x.Store(brush(mia), tue(6, 0))
	if x.DeletePerson(mia) == nil || x.DeletePerson(everyone) == nil {
		t.Error("deleted someone it should not")
	}
	if _, err := x.SavePerson(Person{Name: "mia"}); err == nil {
		t.Error("repeated name")
	}
}

func TestBackup(t *testing.T) {
	x, mia := testDatabase(t)
	x.Store(brush(mia), tue(6, 0))
	folder := t.TempDir()
	for range 2 {
		if err := x.Backup(folder); err != nil {
			t.Fatal(err)
		}
	}
	os.Rename(filepath.Join(folder, "tasks-backup.db"), filepath.Join(folder, "tasks.db"))
	y, err := OpenTasks(folder)
	if err != nil {
		t.Fatal(err)
	}
	defer y.db.Close()
	if r, _ := y.All(); len(r) != 1 {
		t.Error("the backup did not bring the task")
	}
}

type browser struct {
	h          http.Handler
	cookie     *http.Cookie
	from, name string
}

func (n *browser) asks(method, filePath string, body any) (int, map[string]any) {
	b, _ := json.Marshal(body)
	r := httptest.NewRequest(method, "http://"+n.name+filePath, bytes.NewReader(b))
	r.RemoteAddr = n.from
	r.Header.Set("Content-Type", "application/json")
	if n.cookie != nil {
		r.AddCookie(n.cookie)
	}
	w := httptest.NewRecorder()
	n.h.ServeHTTP(w, r)
	for _, c := range w.Result().Cookies() {
		n.cookie = c
	}
	var v map[string]any
	json.Unmarshal(w.Body.Bytes(), &v)
	return w.Code, v
}

func TestSiteNeedsPinAndHomeNetwork(t *testing.T) {
	x, mia := testDatabase(t)
	s := NewSite(x)
	now := tue(6, 0)
	s.now = func() time.Time { return now }
	h := s.routes()
	n := &browser{h: h, from: "192.168.1.9:5000", name: "milo.local"}
	if c, v := n.asks("GET", "/api/state", nil); c != 401 || v["pin"] != false {
		t.Fatal(c, v)
	}
	if c, _ := n.asks("POST", "/api/task", brush(mia)); c != 401 {
		t.Fatal("changed without a PIN", c)
	}
	if c, _ := n.asks("POST", "/api/pin", map[string]string{"pin": "12"}); c != 400 {
		t.Fatal(c)
	}
	if c, _ := n.asks("POST", "/api/pin", map[string]string{"pin": "4821"}); c != 200 || n.cookie == nil || !n.cookie.HttpOnly {
		t.Fatal("did not create the PIN", c)
	}
	if c, v := n.asks("POST", "/api/task", brush(mia)); c != 200 || len(v["tasks"].([]any)) != 1 || len(v["turns"].([]any)) != 1 {
		t.Fatal(c, v)
	}
	if c, v := n.asks("POST", "/api/task", HomeTask{Who: mia}); c != 400 || v["error"] == "" {
		t.Fatal(c, v)
	}
	for _, outside := range []browser{{h: h, from: "8.8.8.8:1", name: "milo.local"}, {h: h, from: "192.168.1.9:1", name: "example.com"}} {
		if c, _ := outside.asks("GET", "/", nil); c != 403 {
			t.Error("answered an outsider", outside.from, outside.name, c)
		}
	}
	r := httptest.NewRequest("POST", "http://milo.local/api/task", bytes.NewReader([]byte("{}")))
	r.RemoteAddr = "192.168.1.9:1"
	r.Header.Set("Content-Type", "application/json")
	r.Header.Set("Origin", "http://other.local")
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 403 {
		t.Error("accepted a request from another page", w.Code)
	}
	other := &browser{h: h, from: "192.168.1.10:5000", name: "milo.local"}
	for range pinErrors {
		if c, _ := other.asks("POST", "/api/pin", map[string]string{"pin": "0000"}); c != 403 {
			t.Fatal(c)
		}
	}
	if c, _ := other.asks("POST", "/api/pin", map[string]string{"pin": "4821"}); c != 429 {
		t.Error("did not lock after five errors", c)
	}
	now = now.Add(pinWait + time.Second)
	if c, _ := other.asks("POST", "/api/pin", map[string]string{"pin": "4821"}); c != 200 {
		t.Error("did not unlock", c)
	}
	x.ChangePin()
	if c, _ := n.asks("GET", "/api/state", nil); c != 401 {
		t.Error("the old device stayed signed in after the PIN reset", c)
	}
}

func TestPhoneFetchesAndReports(t *testing.T) {
	c, _ := testHome(t, "x")
	x, mia := testDatabase(t)
	c.tasks = x
	h := c.routes()
	if e, _ := send(h, "GET", "/calendar", "", nil); e != 401 {
		t.Fatal("handed over the tasks without a key", e)
	}
	if e, _ := send(h, "POST", "/events", "", nil); e != 401 {
		t.Fatal(e)
	}
	w := httptest.NewRecorder()
	r, _ := x.Store(brush(mia), time.Now())
	c.calendar(w, httptest.NewRequest("GET", "/calendar", nil))
	if w.Code != 200 || x.setting("milo_seen") == "" || !bytes.Contains(w.Body.Bytes(), []byte("Brush your teeth")) {
		t.Fatal(w.Code, w.Body)
	}
	b, _ := json.Marshal(map[string]any{"events": []Fact{factOf("e1", r.ID, "done", time.Now())}})
	w = httptest.NewRecorder()
	c.facts(w, httptest.NewRequest("POST", "/events", bytes.NewReader(b)))
	if v, _ := x.Turns(time.Now().Format(time.DateOnly), time.Now()); w.Code != 200 || len(v) != 1 || v[0].Done == "" {
		t.Fatal(w.Code, v)
	}
}

func TestPhoneWaitsAndKnowsAtOnce(t *testing.T) {
	c, _ := testHome(t, "x")
	x, mia := testDatabase(t)
	c.tasks = x
	if e, _ := send(c.routes(), "GET", "/wait", "", nil); e != 401 {
		t.Fatal("waited without a key", e)
	}
	search := func() string {
		w := httptest.NewRecorder()
		c.calendar(w, httptest.NewRequest("GET", "/calendar", nil))
		var r struct{ Version string }
		json.Unmarshal(w.Body.Bytes(), &r)
		return r.Version
	}
	waiting := func(v string) chan string {
		r := make(chan string, 1)
		go func() {
			w := httptest.NewRecorder()
			c.waitFor(w, httptest.NewRequest("GET", "/wait?v="+v, nil))
			r <- w.Body.String()
		}()
		return r
	}
	v := search()
	r := waiting(v)
	select {
	case s := <-r:
		t.Fatal("answered with no news", s)
	case <-time.After(50 * time.Millisecond):
	}
	if _, err := x.Store(brush(mia), time.Now()); err != nil {
		t.Fatal(err)
	}
	x.Changed()
	select {
	case s := <-r:
		if s != "{\"news\":true}\n" {
			t.Fatal(s)
		}
	case <-time.After(time.Second):
		t.Fatal("the change did not arrive")
	}
	// It changed while he was not waiting, or through another program: the old version answers right away.
	select {
	case <-waiting(v):
	case <-time.After(time.Second):
		t.Fatal("did not notice the old version")
	}
	if x.setting("milo_has") != v {
		t.Error("the site would say he already has the change")
	}
	if n := search(); n == v || x.setting("milo_has") != n {
		t.Error("the version did not change", n)
	}
}

func TestRename(t *testing.T) {
	x, mia := testDatabase(t)
	r := brush(mia)
	r.Speech = "mia, brush your teeth."
	if _, err := x.Store(r, time.Now()); err != nil {
		t.Fatal(err)
	}
	for range 2 {
		if n, err := x.Rename("mia", "Anna"); err != nil || n != 1 {
			t.Fatal(n, err)
		}
	}
	ps, _ := x.People()
	ts, _ := x.All()
	if ps[0].ID != mia || ps[0].Name != "Anna" || ps[0].Role != "child" || len(ts) != 1 || ts[0].Who != mia {
		t.Error(ps, ts)
	}
	if _, err := x.Rename("Zoe", "Bea"); err == nil {
		t.Error("accepted someone who does not exist")
	}
}

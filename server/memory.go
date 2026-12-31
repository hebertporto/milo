package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strings"
	"sync"
	"time"
)

// Memory keeps the conversations on this computer, so Milo can remember them and so problems can be investigated.
// A single file, readable only by this user, and nothing outlives memoryDays. Sensitive subjects go in without the text.
type Memory struct {
	file string
	mu   sync.Mutex
}

const (
	memoryDays = 7
	// Recent conversation goes whole to the model, with the tools used; older ones it searches with recall.
	recentConversation = 30 * time.Minute
	recentExchanges    = 6
)

// Recollection is a heard sentence and everything that came of it.
type Recollection struct {
	Id       string    `json:"id"`
	At       time.Time `json:"at"`
	Sentence string    `json:"sentence"`
	Uses     []Use     `json:"tools,omitempty"`
	Speech   string    `json:"speech"`
	Reason   string    `json:"reason"`
	Seconds  float64   `json:"seconds"`
	// Notices lists what had to be corrected along the way, such as a promise without a tool.
	Notices []string `json:"notices,omitempty"`
	// Test: the sentence came over the cable. It stays in the log, but the family never hears it back.
	Test bool `json:"test,omitempty"`
}

// Use is a requested tool, with what it returned. The result of the phone's tools comes from the phone.
type Use struct {
	Name   string         `json:"name"`
	Args   map[string]any `json:"input"`
	Result string         `json:"result"`
	OK     bool           `json:"ok"`
	Phone  bool           `json:"phone"`
}

func NewMemory(folder string) *Memory {
	return &Memory{file: filepath.Join(folder, "conversations.jsonl")}
}

func (m *Memory) read(now time.Time) (r []Recollection) {
	b, err := os.ReadFile(m.file)
	if err != nil {
		return nil
	}
	s := bufio.NewScanner(bytes.NewReader(b))
	s.Buffer(nil, 1<<20)
	for s.Scan() {
		var l Recollection
		if json.Unmarshal(s.Bytes(), &l) == nil && now.Sub(l.At) < memoryDays*24*time.Hour {
			r = append(r, l)
		}
	}
	return
}

func (m *Memory) persist(all []Recollection) error {
	var b bytes.Buffer
	for _, l := range all {
		j, err := json.Marshal(l)
		if err != nil {
			return err
		}
		b.Write(append(j, '\n'))
	}
	if err := os.WriteFile(m.file+".new", b.Bytes(), 0o600); err != nil {
		return err
	}
	return os.Rename(m.file+".new", m.file)
}

// Store adds a memory and removes the expired ones.
func (m *Memory) Store(l Recollection, now time.Time) {
	if m == nil {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := m.persist(append(m.read(now), l)); err != nil {
		log.Print("warning: the conversation was not saved: ", err)
	}
}

// Correct swaps the line for what Milo really said, when the phone decided differently.
func (m *Memory) Correct(id, speech string, now time.Time) {
	if m == nil || id == "" {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	all := m.read(now)
	for i := range all {
		if all[i].Id == id && all[i].Sentence != "" {
			all[i].Speech = cut(speech, 600)
			all[i].Notices = append(all[i].Notices, "the phone answered by its own rule")
			m.persist(all)
			return
		}
	}
}

func (m *Memory) Erase() error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := os.Remove(m.file); err != nil && !os.IsNotExist(err) {
		return err
	}
	return nil
}

// DeleteTests removes only the questions sent over the cable.
func (m *Memory) DeleteTests(now time.Time) (int, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	all := m.read(now)
	var stay []Recollection
	for _, l := range all {
		if !l.Test {
			stay = append(stay, l)
		}
	}
	if len(stay) == len(all) {
		return 0, nil
	}
	return len(all) - len(stay), m.persist(stay)
}

// MarkTest moves saved conversations to the test side. Returns how many it found.
func (m *Memory) MarkTest(ids []string, now time.Time) (int, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	all, n := m.read(now), 0
	for i := range all {
		for _, id := range ids {
			if len(id) >= 6 && strings.HasPrefix(all[i].Id, id) {
				all[i].Test = true
				n++
				break
			}
		}
	}
	if n == 0 {
		return 0, nil
	}
	return n, m.persist(all)
}

// removeExpired erases from the file whatever is past its time.
func (m *Memory) removeExpired(now time.Time) {
	// If it cannot read, it does not rewrite: that would also erase what is still valid.
	if b, err := os.ReadFile(m.file); err != nil || len(b) == 0 {
		return
	}
	if err := m.persist(m.read(now)); err != nil {
		log.Print("warning: the expired conversations were not erased: ", err)
	}
}

// Clear removes the expired ones even when nobody talks.
func (m *Memory) Clear(ctx context.Context) {
	for {
		m.mu.Lock()
		m.removeExpired(time.Now())
		m.mu.Unlock()
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Hour):
		}
	}
}

func (m *Memory) all(now time.Time, test bool) (r []Recollection) {
	if m == nil {
		return nil
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, l := range m.read(now) {
		if l.Test == test {
			r = append(r, l)
		}
	}
	return
}

// recent returns the conversation still in progress, for the model, with the real calls: seeing that an earlier promise
// came from a tool, it uses the tool next time too.
func (m *Memory) recent(now time.Time, limit time.Duration, test bool) (r []message) {
	var l []Recollection
	for _, x := range m.all(now, test) {
		if now.Sub(x.At) < limit && x.Sentence != "" && x.Speech != "" && x.Reason != notUnderstoodReason && x.Reason != confusedReason {
			l = append(l, x)
		}
	}
	if len(l) > recentExchanges {
		l = l[len(l)-recentExchanges:]
	}
	for _, x := range l {
		r = append(r, message{Role: "user", Text: x.Sentence})
		if len(x.Uses) > 0 {
			p := message{Role: "assistant"}
			for _, u := range x.Uses {
				p.Calls = append(p.Calls, requested{Call{u.Name, u.Args}})
			}
			r = append(r, p)
			for _, u := range x.Uses {
				r = append(r, message{Role: "tool", From: u.Name, Text: cut(u.Result, 300)})
			}
		}
		r = append(r, message{Role: "assistant", Text: cut(x.Speech, 300)})
	}
	return
}

func cut(s string, n int) string {
	if r := []rune(s); len(r) > n {
		return string(r[:n]) + "…"
	}
	return s
}

// count summarizes a day's conversations for the model, oldest to newest.
func (m *Memory) tell(day string, now time.Time, test bool) string {
	return m.remember(day, "", nil, now, test)
}

// generic are words from someone asking about the memory, not about the subject.
var generic = set("remember remembered memory recall said say says tell told talk talked talking ask asked asking conversation conversations discuss discussed mention mentioned mentioning request requests anything something everything thing things week weeks day days today yesterday before earlier ago last previous previously time times ever still again know milo monday tuesday wednesday thursday friday saturday sunday morning afternoon evening night family someone anybody anyone everyone recently past stuff lately please first since")

// remember searches the week's conversations. With a subject, those about it count, on any day; without one, those of the requested day.
// The subject comes from the sentence and the similar words the model suggests, and the comparison tolerates plurals, verb tenses and one wrong letter.
func (m *Memory) remember(day, sentence string, similar []string, now time.Time, test bool) string {
	today := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, now.Location())
	from, until := today.AddDate(0, 0, -memoryDays), now.Add(time.Minute)
	switch day {
	case "today":
		from = today
	case "yesterday":
		from, until = today.AddDate(0, 0, -1), today
	default:
		for i := range 7 {
			if d := today.AddDate(0, 0, -i); strings.EqualFold(d.Weekday().String(), day) {
				from, until = d, d.AddDate(0, 0, 1)
			}
		}
	}
	var all []Recollection
	for _, l := range m.all(now, test) {
		if l.Sentence != "" && l.Reason != notUnderstoodReason && l.Reason != confusedReason {
			all = append(all, l)
		}
	}
	var ofDay []Recollection
	for _, l := range all {
		if !l.At.Before(from) && l.At.Before(until) {
			ofDay = append(ofDay, l)
		}
	}
	const max = 12
	notice := "Oldest first, the last line is the most recent.\n"
	topic := onTopic(sentence, similar)
	if len(topic) > 0 {
		// The model sometimes picks the wrong day: if there is nothing in it, the week counts.
		matched := closest(ofDay, topic, max)
		if len(matched) == 0 {
			matched = closest(all, topic, max)
		}
		if len(matched) > 0 {
			return "Talks about that, oldest first.\n" + retell(matched, today, now)
		}
		if len(onTopic("", similar)) > 0 {
			return "No talk this week is about that. Say that you don't remember it, and that you only remember one week."
		}
		notice = "No talk this week matches that subject. If none of the talks below is about it, say that you don't remember it, and that you only remember one week.\n" + notice
	}
	if len(ofDay) == 0 {
		return "Nobody talked with you then, or you do not remember it. You remember one week."
	}
	if n := len(ofDay) - max; n > 0 {
		ofDay = ofDay[n:]
		notice += fmt.Sprintf("There are %d older talks not shown here.\n", n)
	}
	return notice + retell(ofDay, today, now)
}

// knowsAbout says whether any conversation of the week is about the subject.
func (m *Memory) knowsAbout(sentence string, similar []string, now time.Time, test bool) bool {
	return len(closest(m.all(now, test), onTopic(sentence, similar), 1)) > 0
}

// sentences returns the last n conversations with different sentences, oldest to newest, without the questions about the memory itself.
func (m *Memory) sentences(now time.Time, test bool, n int) (r []Recollection) {
	all, views := m.all(now, test), map[string]bool{}
	for i := len(all) - 1; i >= 0 && len(r) < n; i-- {
		l := all[i]
		if k := strings.ToLower(l.Sentence); k != "" && !views[k] && !onlyReminded(l) && l.Reason != notUnderstoodReason && l.Reason != confusedReason {
			views[k] = true
			r = append(r, l)
		}
	}
	slices.Reverse(r)
	return
}

type term struct {
	root   string
	weight float64
}

func onTopic(sentence string, similar []string) (r []term) {
	seen := map[string]bool{}
	join := func(s string, weight float64) {
		for _, p := range words(s) {
			if q := root(p); !generic[p] && !seen[q] {
				seen[q] = true
				r = append(r, term{q, weight})
			}
		}
	}
	join(sentence, 2)
	join(strings.Join(similar, " "), 1)
	return
}

// closest returns the memories most about the subject, in the order they happened.
func closest(l []Recollection, topic []term, n int) []Recollection {
	type score struct {
		i int
		v float64
	}
	texts := make([][]string, len(l))
	at := make([]int, len(topic))
	for i, x := range l {
		if onlyReminded(x) {
			// "What did I say about the dentist?" is not a conversation about the dentist.
			continue
		}
		s := x.Sentence + " " + x.Speech
		for _, u := range x.Uses {
			if u.Phone && changes[u.Name] {
				s += " " + u.Result
			}
		}
		for _, p := range words(s) {
			texts[i] = append(texts[i], root(p))
		}
		for k, t := range topic {
			if has(texts[i], t.root) {
				at[k]++
			}
		}
	}
	var scores []score
	for i := range l {
		v := 0.0
		for k, t := range topic {
			if has(texts[i], t.root) {
				// A rare word says more than one that shows up in every conversation.
				v += t.weight / float64(1+at[k])
			}
		}
		if v > 0 {
			scores = append(scores, score{i, v})
		}
	}
	sort.SliceStable(scores, func(a, b int) bool {
		if scores[a].v != scores[b].v {
			return scores[a].v > scores[b].v
		}
		return scores[a].i > scores[b].i
	})
	scores = scores[:min(n, len(scores))]
	sort.Slice(scores, func(a, b int) bool { return scores[a].i < scores[b].i })
	r := make([]Recollection, len(scores))
	for k, x := range scores {
		r[k] = l[x.i]
	}
	return r
}

func onlyReminded(l Recollection) bool {
	for _, u := range l.Uses {
		if u.Name != "recall" {
			return false
		}
	}
	return len(l.Uses) > 0
}

func has(text []string, p string) bool {
	for _, q := range text {
		if p == q || almostEqual(p, q) {
			return true
		}
	}
	return false
}

// almostEqual: one begins with the other ("swim", "swimming"), or a long word differs by one letter, as in recognizer errors.
func almostEqual(a, b string) bool {
	if len(a) > len(b) {
		a, b = b, a
	}
	if len(a) >= 4 && len(b)-len(a) <= 4 && strings.HasPrefix(b, a) {
		return true
	}
	if len(a) < 6 || len(b)-len(a) > 1 {
		return false
	}
	i := 0
	for i < len(a) && a[i] == b[i] {
		i++
	}
	if len(a) == len(b) {
		return i == len(a) || a[i+1:] == b[i+1:]
	}
	return a[i:] == b[i+1:]
}

func retell(l []Recollection, today, now time.Time) string {
	var lines []string
	for _, l := range l {
		moment := l.At.In(now.Location()).Format("Monday 3:04 PM")
		if !l.At.Before(today) {
			moment = "Today " + l.At.In(now.Location()).Format("3:04 PM")
		}
		s := fmt.Sprintf("%s, someone said: %q.", moment, cut(l.Sentence, 160))
		did := false
		for _, u := range l.Uses {
			if u.Phone && changes[u.Name] {
				did = true
				if u.OK {
					s += " You did it, with this result: " + cut(u.Result, 160)
				} else {
					s += " You tried and it did NOT work: " + cut(u.Result, 160)
				}
			}
		}
		if !did {
			s += " You answered: " + cut(l.Speech, 160)
		}
		lines = append(lines, s)
	}
	return strings.Join(lines, "\n")
}

// reAsksToForget: erase the memory only on a clear request, so "forget the library book" does not take everything.
var reAsksToForget = regexp.MustCompile(`(?i)\b(?:forget|erase|delete|clear|wipe)\b.*\b(?:everything|conversations?|memor(?:y|ies)|talked|said|told|asked|history)\b`)

// Count shows the log in the Terminal.
func (m *Memory) Show(hours int, now time.Time) {
	m.mu.Lock()
	all := m.read(now)
	m.mu.Unlock()
	for _, l := range all {
		if now.Sub(l.At) > time.Duration(hours)*time.Hour {
			continue
		}
		sentence := l.Sentence
		if sentence == "" {
			sentence = "(sensitive subject, text not kept)"
		}
		mark := ""
		if l.Test {
			mark = "  TEST"
		}
		fmt.Printf("%s  [%.8s]%s  %.1fs  HEARD: %s\n", l.At.Local().Format("Jan 02 15:04:05"), l.Id, mark, l.Seconds, sentence)
		for _, u := range l.Uses {
			j, _ := json.Marshal(u.Args)
			where, end := "Mac", "ok"
			if u.Phone {
				where = "phone"
			}
			if !u.OK {
				end = "FAILED"
			}
			fmt.Printf("    %s [%s] %s: %s (%s)\n", u.Name, where, j, u.Result, end)
		}
		for _, a := range l.Notices {
			fmt.Println("    warning:", a)
		}
		fmt.Printf("    SAID: %s (%s)\n", l.Speech, l.Reason)
	}
}

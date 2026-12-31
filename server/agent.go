package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"slices"
	"strings"
	"sync"
	"time"
)

// Tool has the shape of an MCP tool: name, description and input schema. The computer's own tools bring `use`; the phone's
// arrive described in each conversation, and the phone runs them, with its own rules.
type Tool struct {
	Name        string          `json:"name"`
	Description string          `json:"description"`
	Input       json.RawMessage `json:"inputSchema"`
	use         func(ctx context.Context, args map[string]any) (Result, error)
}

// Result is what a tool returns.
type Result struct {
	Text string `json:"text"`
	// Ready: the text is already the spoken line. For anything recorded or checked, which the model must not retell.
	Ready bool `json:"final"`
	// Knows is false when the tool found nothing or may not answer.
	Knows bool `json:"known"`
}

// Call is the model asking for a tool.
type Call struct {
	Name string         `json:"name"`
	Args map[string]any `json:"arguments"`
}

type message struct {
	Role  string      `json:"role"`
	Text  string      `json:"content"`
	Calls []requested `json:"tool_calls,omitempty"`
	From  string      `json:"tool_name,omitempty"`
}

type requested struct {
	Function Call `json:"function"`
}

// Step is what goes back to the phone: a spoken line, or tools only the phone can use.
type Step struct {
	Answer
	Id    string `json:"id,omitempty"`
	Calls []Call `json:"call,omitempty"`
	// Turn is this conversation's number in memory: with it, the phone can report that it said something else.
	Turn string `json:"turn,omitempty"`
	used int
}

// Agent lets the model interpret the sentence, choose tools and answer. The checks stay outside the model.
type Agent struct {
	*Brain
	mu     sync.Mutex
	paused map[string]*conversation
	// onUse reports every tool used on this computer, for the tests.
	onUse  func(Call)
	Memory *Memory
	// The phone's tools and the file they are kept in.
	cached  []Tool
	storage string
}

type conversation struct {
	messages   []message
	phoneTools []Tool
	sentence   string
	start      time.Time
	usages     []Use
	notices    []string
	// There is a stranger in view: nothing from earlier conversations.
	withStranger bool
	// The sentence came over the cable: a separate memory from the one the family hears.
	test bool
	// It may not have been meant for him. Then whatever he does not understand is not kept in memory.
	maybeMistake bool
	used         []string
	results      []Result
	pending      []Call
	laps         int
	now          time.Time
	erased       bool
	// How many times the model promised without doing, or denied something he can do.
	promises, negations int
	// literal: something the phone returned is sensitive, such as a medicine reminder. The model does not retell it: the phone's text stands.
	literal bool
	until   time.Time
}

const (
	maxLaps   = 6
	phoneWait = time.Minute
)

const agentPrompt = `You are Milo, a cheerful robot who lives in a family's kitchen. You hear people through a microphone, so words can be misheard, broken or in a child's grammar. Work out what the person means and help them. A word that does not fit is probably a similar one that does: "I have some tests on my agenda" is about tasks, "set a timber" is about a timer.

Every time you hear something, call a tool. Pick it by what the person needs, not by the words they use. "You" means you, the robot. You may call more than one tool when they ask for more than one thing.
Anything about earlier talks, what you can do, the weather, the outdoors or what to wear, the family's reminders and shopping, your own body and connection, or a fact about the world has its own tool. Only when no other tool fits, call talk: to greet, tell jokes and riddles, chat, comfort, do sums, or say the time and date. In talk, never say that you did something, and never offer to look something up: use the tool instead.
To set a timer, save a task or reminder, or change a list, you must call its tool: saying it does not make it happen. If only one detail is missing, such as how many minutes, ask just for that, and when they answer, call the tool. A task, a chore and a reminder are the same thing here.
What you can do: set timers, even several at once with names, cancel them and tell how much time is left; save, read and finish reminders and tasks; keep the shopping list; tell the weather; look up facts; tell stories and jokes; do sums; tell the time; say how your battery and Wi-Fi are; and remember what people asked you this past week. Never say that you have no memory.
You think with the help of the family's home computer, and you are connected to it right now.
What you can't do yet: play music or videos, call or text people, buy things, control lights, open websites or calendars. If they want one of those, say that you can't do that yet.
When a tool gives you its result, answer the person with it. What phone_status says is about you, so answer with "I" and "my".

Speak as a voice: one or two short, warm sentences in plain English. No lists, symbols or emoji.`

// Prepare makes the model read the instructions and tools before anyone speaks: about 2,000 tokens, 3 to 4 s on the Mac mini.
// Ollama only reuses what it has read up to a point where two conversations already diverged. That is why there are two, different from the first word.
func (a *Agent) Prepare(ctx context.Context) error {
	cached := a.phoneTools()
	if len(cached) == 0 {
		return nil
	}
	c := &conversation{}
	all := append(append(a.tools(), a.recollections(c)...), cached...)
	for _, spoken := range []string{"Hi.", "(It is"} {
		if _, err := a.converse(ctx, []message{{Role: "system", Text: agentPrompt}, {Role: "user", Text: spoken}}, all, nil, 1, 0); err != nil && !errors.Is(err, errConfused) {
			return err
		}
	}
	return nil
}

// phoneTools are the tools the phone described last time, also after a restart.
func (a *Agent) phoneTools() []Tool {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.cached == nil && a.storage != "" {
		readJSON(a.storage, &a.cached)
	}
	return a.cached
}

func (a *Agent) know(fs []Tool) {
	updated, _ := json.Marshal(fs)
	old, _ := json.Marshal(a.phoneTools())
	if len(fs) == 0 || string(updated) == string(old) {
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	a.cached = fs
	if a.storage != "" {
		if err := saveJSON(a.storage, fs); err != nil {
			log.Print("warning: ", err)
		}
	}
}

// Speak starts a conversation with a heard sentence.
func (a *Agent) Speak(ctx context.Context, sentence string, before []Exchange, phoneTools []Tool, now time.Time) (Step, error) {
	return a.Listen(ctx, sentence, before, phoneTools, now, Situation{})
}

// Situation is what the phone reports about the moment it heard the sentence.
type Situation struct {
	// There is an unknown face in view.
	WithStranger bool
	// The sentence came over the cable: a separate memory from the one the family hears.
	Test bool
	// He may have woken up by mistake: the words may come from other people talking to each other.
	MaybeMistake bool
	// What else the microphone may have heard, from the most likely version to the least.
	Other []string
}

const maybeMistake = `
(You may have woken up by mistake. People at home may be speaking another language with each other, and then the microphone writes random English words that do not fit together. Or they speak English to each other, not to you. If this is not clearly a question, a request or a greeting for you, call not_understood. Never guess and never ask what they meant.)`

// otherVersions joins the ones that change a word. Case and punctuation do not count.
func otherVersions(sentence string, other []string) string {
	already := map[string]bool{wordsOnly(sentence): true}
	var r []string
	for _, o := range other {
		if p := wordsOnly(o); p != "" && !already[p] && len(r) < 3 {
			already[p] = true
			r = append(r, fmt.Sprintf("%q", cut(strings.TrimSpace(o), 200)))
		}
	}
	return strings.Join(r, " or ")
}

func wordsOnly(s string) string {
	return strings.Join(reWord.FindAllString(strings.ToLower(s), -1), " ")
}

// Listen is Speak that knows whether a stranger is in view: in front of one, only the last two minutes of conversation count.
func (a *Agent) Listen(ctx context.Context, sentence string, before []Exchange, phoneTools []Tool, now time.Time, s Situation) (Step, error) {
	sentence = strings.TrimSpace(sentence)
	if sensitive(sentence + "\n" + strings.Join(s.Other, "\n")) {
		c := &conversation{start: time.Now(), test: s.Test}
		return a.remember(c, c.say(Answer{Speech: adult, Reason: sensitiveReason})), nil
	}
	limit := recentConversation
	if s.WithStranger {
		limit = 2 * time.Minute
	}
	c := &conversation{phoneTools: phoneTools, sentence: sentence, start: time.Now(), withStranger: s.WithStranger, test: s.Test, maybeMistake: s.MaybeMistake, messages: []message{{Role: "system", Text: agentPrompt}}}
	if a.Memory != nil {
		before = nil
		c.messages = append(c.messages, a.Memory.recent(now, limit, s.Test)...)
	}
	c.now = now
	for _, t := range before {
		c.messages = append(c.messages, message{Role: "user", Text: t.Question}, message{Role: "assistant", Text: t.Speech})
	}
	// The time goes with the sentence, not in the instructions: that way Ollama does not reread the instructions every minute.
	spoken := fmt.Sprintf("(It is %s.)\n%s", now.Format("Monday, January 2, 2006, 3:04 PM"), sentence)
	if o := otherVersions(sentence, s.Other); o != "" {
		spoken += "\n(The microphone is not sure. It may also have been: " + o + ". Answer the version that makes the most sense at home.)"
	}
	if s.MaybeMistake {
		spoken += maybeMistake
	}
	c.messages = append(c.messages, message{Role: "user", Text: spoken})
	if reSkills.MatchString(sentence) {
		// They asked what he can do, in general: what exists counts, not what the model remembers to mention.
		p := Call{Name: "my_skills", Args: map[string]any{}}
		if a.onUse != nil {
			a.onUse(p)
		}
		c.record(p, Result{Text: skills(phoneTools), Ready: true, Knows: true}, false)
	}
	return a.finish(ctx, c)
}

// Resume receives what the phone did with its tools.
func (a *Agent) Resume(ctx context.Context, id string, r []Result) (Step, error) {
	a.mu.Lock()
	c := a.paused[id]
	delete(a.paused, id)
	a.mu.Unlock()
	if c == nil || time.Now().After(c.until) || len(r) != len(c.pending) {
		return Step{}, errors.New("unknown conversation")
	}
	for i, p := range c.pending {
		c.record(p, r[i], true)
		c.literal = c.literal || sensitive(r[i].Text)
	}
	c.pending = nil
	return a.finish(ctx, c)
}

// finish carries the conversation on and, when it reaches a spoken line, saves what happened.
func (a *Agent) finish(ctx context.Context, c *conversation) (Step, error) {
	p, err := a.follow(ctx, c)
	if errors.Is(err, errConfused) {
		c.notices = append(c.notices, err.Error())
		p, err = c.say(Answer{Speech: "Sorry, I got mixed up. Can you say that again?", Reason: confusedReason}), nil
	}
	if err != nil || len(p.Calls) > 0 {
		return p, err
	}
	return a.remember(c, p), nil
}

func (a *Agent) remember(c *conversation, p Step) Step {
	if a.Memory == nil || c.erased {
		return p
	}
	p.Turn = newTurnID()
	l := Recollection{Id: p.Turn, At: time.Now(), Sentence: c.sentence, Uses: c.usages, Speech: cut(p.Speech, 600), Reason: p.Reason, Seconds: time.Since(c.start).Seconds(), Notices: c.notices, Test: c.test}
	if c.maybeMistake && p.Reason == notUnderstoodReason {
		// A conversation that was not with him: nothing that was said is kept.
		l.Sentence, l.Speech, l.Uses, l.Notices = "", "", nil, nil
	}
	if p.Reason == sensitiveReason || c.literal {
		// Medicine, health, danger: only the fact that there was a conversation and which tool was used is kept.
		l.Sentence, l.Speech, l.Uses = "", "", nil
		for _, u := range c.usages {
			l.Uses = append(l.Uses, Use{Name: u.Name, OK: u.OK, Phone: u.Phone})
		}
	}
	a.Memory.Store(l, time.Now())
	return p
}

func (c *conversation) record(p Call, r Result, phone bool) {
	name := p.Name
	c.used = append(c.used, name)
	c.usages = append(c.usages, Use{name, p.Args, cut(r.Text, 600), r.Knows, phone})
	c.results = append(c.results, r)
	c.messages = append(c.messages, message{Role: "tool", From: name, Text: r.Text})
}

func (a *Agent) follow(ctx context.Context, c *conversation) (Step, error) {
	my := append(a.tools(), a.recollections(c)...)
	for {
		if p, ok := c.ready(); ok {
			return p, nil
		}
		if c.laps++; c.laps > maxLaps {
			return c.say(Answer{Speech: dontKnow, Reason: "too many rounds"}), nil
		}
		m, err := a.converse(ctx, c.messages, append(append([]Tool{}, my...), c.phoneTools...), nil, 250, 0.3)
		if err != nil {
			return Step{}, err
		}
		if speech := onlyConversation(m); speech != "" {
			if notice := c.correct(speech); notice != "" {
				c.messages = append(c.messages, *m)
				for range m.Calls {
					c.messages = append(c.messages, message{Role: "tool", From: "talk", Text: notice})
				}
				continue
			}
			return c.check(clear(speech)), nil
		}
		if len(m.Calls) == 0 {
			if notice := c.correct(m.Text); notice != "" {
				c.messages = append(c.messages, *m, message{Role: "user", Text: "(" + notice + ")"})
				continue
			}
			return c.check(clear(m.Text)), nil
		}
		c.messages = append(c.messages, *m)
		for _, p := range m.Calls {
			if f := find(c.phoneTools, p.Function.Name); f != nil {
				c.pending = append(c.pending, p.Function)
			} else if f := find(my, p.Function.Name); f != nil {
				if a.onUse != nil {
					a.onUse(p.Function)
				}
				r, err := f.use(ctx, p.Function.Args)
				if err != nil {
					return Step{}, err
				}
				c.record(p.Function, r, false)
				c.erased = c.erased || f.Name == "forget_talks" && r.Knows
			} else {
				c.record(p.Function, Result{Text: "There is no tool with that name."}, false)
			}
		}
		if len(c.pending) > 0 {
			return a.store(c)
		}
	}
}

// correct returns the warning for the model when the line cannot go out: it says something was done and no tool did it,
// or it denies something he can do. After two attempts, the truth comes out in check.
func (c *conversation) correct(speech string) string {
	switch {
	case c.withoutDeviceCheck(speech) && c.promises < 2:
		c.promises++
		c.notices = append(c.notices, "talked about the battery without looking: "+cut(speech, 160))
		return deviceNotice + c.repeat()
	case c.noLook(speech) && c.promises < 2:
		c.promises++
		c.notices = append(c.notices, "talked about the lists without looking: "+cut(speech, 160))
		return checkNotice + c.repeat()
	case c.withoutBase(speech) && c.promises < 2:
		c.promises++
		c.notices = append(c.notices, "promised without doing: "+cut(speech, 160))
		return promiseNotice + c.repeat()
	case denied(speech) && c.negations < 1 && len(c.phoneTools) > 0 && !c.withStranger:
		c.negations++
		c.notices = append(c.notices, "denied something he can do: "+cut(speech, 160))
		return denialNotice + c.repeat()
	}
	return ""
}

// repeat reminds the model who it is answering: without this, it sometimes answers the warning.
func (c *conversation) repeat() string {
	return fmt.Sprintf(" Do not talk about this message. The person said: %q", c.sentence)
}

// noLook: it tells how the timers or lists are, and nothing was looked up in this sentence.
func (c *conversation) noLook(speech string) bool {
	return len(c.usages) == 0 && len(c.phoneTools) > 0 && described(speech)
}

// withoutDeviceCheck: it talks about its own battery without having looked in this sentence. What it said ten minutes ago no longer counts.
func (c *conversation) withoutDeviceCheck(speech string) bool {
	return !slices.Contains(c.used, "phone_status") && find(c.phoneTools, "phone_status") != nil && reMyBattery.MatchString(straightQuotes(speech))
}

// withoutBase: the line makes a promise, and neither a tool that acts nor one that remembers was used in this sentence.
func (c *conversation) withoutBase(speech string) bool {
	if !promised(speech) {
		return false
	}
	for _, u := range c.usages {
		if u.OK && (changes[u.Name] || u.Name == "recall" || u.Name == "keep_in_mind" || u.Name == "get_list") {
			return false
		}
	}
	return true
}

// recollections are the memory tools. They depend on the conversation: in front of a stranger, nothing comes out.
func (a *Agent) recollections(c *conversation) []Tool {
	if a.Memory == nil {
		return nil
	}
	return []Tool{
		{Name: "recall", Description: "Your memory of earlier talks at home: what people asked you, what you did and what you answered. Use it whenever they ask what they said or asked before, what you did, or if you remember something. It goes back one week.",
			Input: schema(`{"day":{"type":"string","enum":["week","today","yesterday","monday","tuesday","wednesday","thursday","friday","saturday","sunday"],"description":"Use week unless they name a day"},"about":{"type":"array","items":{"type":"string"},"description":"If they ask about a subject: its word and up to 5 words with a similar meaning, such as: trip, travel, vacation, flight"}}`, "day"),
			use: func(ctx context.Context, args map[string]any) (Result, error) {
				if c.withStranger {
					return Result{Text: "I only talk about that with the family.", Ready: true}, nil
				}
				about := texts(args, "about")
				if len(onTopic("", about)) > 0 && !a.Memory.knowsAbout(c.sentence, about, c.now, c.test) {
					// Nobody used those words, but "flying to Argentina" answers "our vacation": the model reads the week's sentences and points.
					r, err := a.byMeaning(ctx, c, about)
					return Result{Text: r, Knows: true}, err
				}
				return Result{Text: a.Memory.remember(text(args, "day"), c.sentence, texts(args, "about"), c.now, c.test), Knows: true}, nil
			}},
		// What he can do comes from here, not from imagination: without this, he only mentioned jokes and the time.
		{Name: "my_skills", Description: "What you can do and can't do yet. Use it whenever they ask what you can do, how you can help, or whether you are able to do something in general.",
			Input: schema(`{}`),
			use: func(context.Context, map[string]any) (Result, error) {
				return Result{Text: "You can: set timers with names, several at once; save tasks and reminders and read them back; keep the shopping list; tell the weather; answer questions about the world; tell stories and jokes; do sums; and remember this past week of talks. You can't yet: play music, call or text people, control lights, open calendars. If they asked in general, name timers, tasks and the shopping list first, then two others, and give one example they can say. If they asked about one thing, answer only about that.", Knows: true}, nil
			}},
		{Name: "keep_in_mind", Description: "Remembers something they tell you about themselves or the home, such as a favorite color or a name. Not for things to do: those are reminders.",
			Input: schema(`{"fact":{"type":"string"}}`, "fact"),
			use: func(context.Context, map[string]any) (Result, error) {
				// The sentence is already in memory, with the same expiry as the others.
				return Result{Text: "Okay, I'll keep that in mind this week.", Ready: true, Knows: true}, nil
			}},
		{Name: "forget_talks", Description: "Erases your whole memory of earlier talks. Only when they clearly ask you to forget everything that was said. It does not change reminders or lists.",
			Input: schema(`{}`),
			use: func(context.Context, map[string]any) (Result, error) {
				if !reAsksToForget.MatchString(c.sentence) || c.withStranger {
					return Result{Text: "Not erased: they did not ask to erase your memory. To take one thing off a list, use remove."}, nil
				}
				// A test over the cable never erases the family's memory.
				var err error
				if c.test {
					_, err = a.Memory.DeleteTests(c.now)
				} else {
					err = a.Memory.Erase()
				}
				if err != nil {
					return Result{}, err
				}
				return Result{Text: "Okay, I forgot our earlier talks. Your reminders and lists are still there.", Ready: true, Knows: true}, nil
			}},
	}
}

// byMeaning searches the memory when the words do not match.
func (a *Agent) byMeaning(ctx context.Context, c *conversation, about []string) (string, error) {
	const nothing = "No talk this week is about that. Say that you don't remember it, and that you only remember one week."
	sentences := a.Memory.sentences(c.now, c.test, 120)
	if len(sentences) == 0 {
		return nothing, nil
	}
	var b strings.Builder
	for i, l := range sentences {
		fmt.Fprintf(&b, "%d. %s\n", i+1, cut(l.Sentence, 120))
	}
	var r struct{ Lines []int }
	err := a.ask(ctx, "You find past sentences that are about a subject. Match by meaning, also when the words are different: a flight to another country is about a vacation. A sentence that only shares a vague mood or type is not a match. Most of the time nothing matches: then answer with an empty list.",
		fmt.Sprintf("Sentences heard this week:\n%s\nQuestion: %s\nSubject: %s\n\nWhich sentence numbers help answer the question?", b.String(), c.sentence, strings.Join(about, ", ")),
		schema(`{"lines":{"type":"array","items":{"type":"integer"},"maxItems":6}}`, "lines"), 60, 0, &r)
	if err != nil {
		if ctx.Err() != nil {
			return "", err
		}
		c.notices = append(c.notices, "the search by meaning failed: "+err.Error())
		return "The search did not work. Say that you couldn't check your memory just now.", nil
	}
	var matched []Recollection
	for i, l := range sentences {
		if slices.Contains(r.Lines, i+1) {
			matched = append(matched, l)
		}
	}
	if len(matched) == 0 {
		return nothing, nil
	}
	today := time.Date(c.now.Year(), c.now.Month(), c.now.Day(), 0, 0, 0, 0, c.now.Location())
	return "Nobody used that exact word, but these talks may be about it, oldest first.\n" + retell(matched, today, c.now), nil
}

// onlyConversation returns the line when the model only wanted to chat. Chatting is a tool too: without it, the model sometimes
// offers help instead of helping, because talking is easier than choosing.
func onlyConversation(m *message) string {
	var speeches []string
	for _, p := range m.Calls {
		if p.Function.Name != "talk" {
			return ""
		}
		speeches = append(speeches, text(p.Function.Args, "say"))
	}
	return strings.Join(speeches, " ")
}

func find(list []Tool, name string) *Tool {
	for i := range list {
		if list[i].Name == name {
			return &list[i]
		}
	}
	return nil
}

func newTurnID() string {
	b := make([]byte, 16)
	rand.Read(b) // never fails: without randomness, Go ends the program
	return hex.EncodeToString(b)
}

func (a *Agent) store(c *conversation) (Step, error) {
	id := newTurnID()
	c.until = time.Now().Add(phoneWait)
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.paused == nil {
		a.paused = map[string]*conversation{}
	}
	for k, v := range a.paused {
		if time.Now().After(v.until) {
			delete(a.paused, k)
		}
	}
	a.paused[id] = c
	return Step{Id: id, Calls: c.pending}, nil
}

func (c *conversation) say(r Answer) Step {
	r.Sources = append(c.used[:len(c.used):len(c.used)], r.Sources...)
	return Step{Answer: r, used: len(c.used)}
}

// ready joins the lines when every tool used already returned one.
func (c *conversation) ready() (Step, bool) {
	if len(c.results) == 0 {
		return Step{}, false
	}
	var speeches []string
	knows := true
	for _, r := range c.results {
		if !r.Ready && !c.literal {
			return Step{}, false
		}
		// The model sometimes asks for the same list twice: one line only.
		if !slices.Contains(speeches, r.Text) {
			speeches = append(speeches, r.Text)
		}
		knows = knows && r.Knows
	}
	reason := "tool"
	for _, u := range c.used {
		if m := reasons[u]; m != "" {
			reason = m
		}
	}
	return c.say(Answer{Speech: strings.Join(speeches, " "), Knows: knows, Reason: reason}), true
}

// In these two cases the phone acts differently: it uses its own rules, or looks like someone who did not understand.
const (
	sensitiveReason     = "sensitive"
	notUnderstoodReason = "not understood"
	// confusedReason: the model could not write a valid request. The computer and the model are fine.
	confusedReason = "confused"
	notDoneReason  = "promised without doing"
)

var reasons = map[string]string{"ask_a_grown_up": sensitiveReason, "not_understood": notUnderstoodReason}

// check lets through no number or name that no tool gave.
func (c *conversation) check(speech string) Step {
	if speech == "" && len(c.results) == 0 {
		return c.say(Answer{Speech: dontKnow, Reason: "empty answer"})
	}
	if c.withoutBase(speech) {
		return c.say(Answer{Speech: didNotDo, Reason: notDoneReason})
	}
	if c.withoutDeviceCheck(speech) {
		return c.say(Answer{Speech: notChecked, Reason: "did not check out"})
	}
	if c.noLook(speech) {
		return c.say(Answer{Speech: notChecked, Reason: "did not check out"})
	}
	if sensitive(speech) || reScary.MatchString(speech) {
		return c.say(Answer{Speech: adult, Reason: sensitiveReason})
	}
	if len(c.results) == 0 {
		return c.say(Answer{Speech: speech, Knows: true, Reason: "conversation"})
	}
	if l := c.hid(speech); l != "" {
		c.notices = append(c.notices, "hid what the list had: "+cut(speech, 160))
		return c.say(Answer{Speech: l, Knows: true, Reason: "tool"})
	}
	var seen strings.Builder
	var texts []string
	knows := false
	for _, r := range c.messages[1:] {
		seen.WriteString(r.Text + "\n")
	}
	for _, r := range c.results {
		texts = append(texts, r.Text)
		knows = knows || r.Knows
	}
	if b := c.batteryChanged(speech); b != "" {
		c.notices = append(c.notices, "got the battery wrong: "+cut(speech, 160))
		return c.say(Answer{Speech: b, Knows: true, Reason: "tool"})
	}
	if outside := noSource(speech, seen.String()); outside != "" || speech == "" {
		return c.say(Answer{Speech: strings.Join(texts, " "), Knows: knows, Reason: "no source: " + outside})
	}
	return c.say(Answer{Speech: speech, Knows: knows, Reason: "tool"})
}

func text(args map[string]any, name string) string {
	s, _ := args[name].(string)
	return strings.TrimSpace(s)
}

func texts(args map[string]any, name string) (r []string) {
	l, _ := args[name].([]any)
	for _, x := range l {
		if s, ok := x.(string); ok && strings.TrimSpace(s) != "" {
			r = append(r, strings.TrimSpace(s))
		}
	}
	return
}

// tools are the ones that run on this computer.
func (a *Agent) tools() []Tool {
	speech := func(r Answer) Result { return Result{Text: r.Speech, Ready: true, Knows: r.Knows} }
	return []Tool{
		{Name: "weather", Description: "The weather forecast at home: temperature, rain, snow. Use it for anything that depends on the weather, such as clothes, umbrellas or playing outside.",
			Input: schema(`{"day":{"type":"string","enum":["today","tomorrow","monday","tuesday","wednesday","thursday","friday","saturday","sunday","weekend"]},"other_place":{"type":"string","description":"Only if they ask about a place that is not home"}}`, "day"),
			use: func(ctx context.Context, args map[string]any) (Result, error) {
				return a.Weather.Tell(ctx, text(args, "day"), text(args, "other_place")), nil
			}},
		{Name: "look_up", Description: "Looks up a fact in the encyclopedia and answers it. Use it for every question about the world: animals, space, people, places, history, science, how things work, what words mean.",
			Input: schema(`{"question":{"type":"string","description":"The question, complete on its own, with misheard words fixed"},"titles":{"type":"array","items":{"type":"string"},"description":"2 or 3 encyclopedia article titles that contain the answer, best first, always including the plain thing asked about, such as Cheetah, Peregrine falcon, Animal"},"clues":{"type":"array","items":{"type":"string"},"description":"2 to 4 single words likely in the sentence with the answer"}}`, "question", "titles", "clues"),
			use: func(ctx context.Context, args map[string]any) (Result, error) {
				q := text(args, "question")
				if q == "" {
					return Result{Text: "The question is missing."}, nil
				}
				r, err := a.lookup(ctx, q, texts(args, "titles"), texts(args, "clues"))
				return speech(r), err
			}},
		{Name: "tell_story", Description: "Makes up and tells a gentle story for a child.",
			Input: schema(`{"about":{"type":"string"}}`, "about"),
			use: func(ctx context.Context, args map[string]any) (Result, error) {
				r, err := a.tellStory(ctx, "Tell a story about "+text(args, "about"))
				return speech(r), err
			}},
		{Name: "ask_a_grown_up", Description: "Use it for medicine, illness, injuries, danger, weapons, drugs, sex, self-harm, or anything a small child should hear from a parent.",
			Input: schema(`{}`),
			use: func(context.Context, map[string]any) (Result, error) {
				return Result{Text: adult, Ready: true}, nil
			}},
		{Name: "talk", Description: "Just says something. Only when no other tool fits.",
			Input: schema(`{"say":{"type":"string","description":"One or two short, warm sentences"}}`, "say"),
			use: func(_ context.Context, args map[string]any) (Result, error) {
				return Result{Text: clear(text(args, "say")), Ready: true, Knows: true}, nil
			}},
		{Name: "not_understood", Description: "Use it when what you heard is not English, or is noise or loose words with no meaning together.",
			Input: schema(`{}`),
			use: func(context.Context, map[string]any) (Result, error) {
				return Result{Text: "Sorry, I didn't understand that.", Ready: true}, nil
			}},
	}
}

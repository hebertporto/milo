package main

import (
	"strings"
	"testing"
	"time"
)

func TestSaysWhatItCanDo(t *testing.T) {
	for _, s := range []string{"what can you do", "What can you do?", "Hey Milo, what else can you do for us?", "how can you help me", "tell me what you can do", "what are you able to do", "what are your skills", "what can I ask you", "what things can you do"} {
		if !reSkills.MatchString(s) {
			t.Error("general question:", s)
		}
	}
	for _, s := range []string{"can you play music", "what can you do about the smell", "what do you think", "how can you help me with my homework", "what can I do today", "what do you do for fun", "what can you tell me about dogs"} {
		if reSkills.MatchString(s) {
			t.Error("not general:", s)
		}
	}
	a, cached := withMemory(t) // no line from the model: it is not consulted
	p, err := a.Speak(t.Context(), "what can you do", nil, cached, time.Now())
	if err != nil || !strings.HasPrefix(p.Speech, "I can set timers, check the weather") || strings.Contains(p.Speech, "shopping") {
		t.Fatal(p, err)
	}
}

func TestDoesNotHideTheList(t *testing.T) {
	c := &conversation{}
	c.record(Call{Name: "get_list"}, Result{Text: "To do, on any day: check the test box, tomorrow at 5:00 PM.", Knows: true}, true)
	if c.hid("There are no reminders for today.") == "" || c.hid("Nothing left to do, all done!") == "" {
		t.Error("hid it and got through")
	}
	if c.hid("There are no reminders for today, but tomorrow you check the test box.") != "" || c.hid("You have one reminder tomorrow.") != "" {
		t.Error("hid nothing")
	}
	c = &conversation{}
	c.record(Call{Name: "get_list"}, Result{Text: "Nothing on the list for that time.", Knows: true}, true)
	if c.hid("There are no reminders for today.") != "" {
		t.Error("the list really is empty")
	}
}

func TestSameListTwiceIsSpokenOnce(t *testing.T) {
	c := &conversation{}
	for range 2 {
		c.record(Call{Name: "get_list"}, Result{Text: "You need milk.", Ready: true, Knows: true}, true)
	}
	if p, ok := c.ready(); !ok || p.Speech != "You need milk." {
		t.Fatal(p.Speech)
	}
}

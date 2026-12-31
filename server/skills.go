package main

import (
	"regexp"
	"strings"
)

// reSkills: they ask what he can do, in general. "Can you play music?" is not included: the model answers that one.
var reSkills = regexp.MustCompile(`(?i)^\W*(?:(?:hey|hi|hello|ok|okay|so|and|well|milo|please|tell (?:me|us)|show (?:me|us)|do you know|i want to know)\W+)*` +
	`(?:what (?:else |all |other |kinds? of |things |stuff )*(?:can|could|do) you (?:do|help)|(?:what|everything|all|the things|things) you (?:can|could|know how to) (?:do|help)|how (?:can|could|do) you help|what are you (?:able to do|good at|capable of|for)|what are your (?:skills|abilities|features|functions)|what do you know how to do|what (?:can|could) (?:i|we) ask)` +
	`(?:\W+(?:me|us|you|for|with|to|do|now|right|today|here|around|the|in|kitchen|house|home|exactly|that|things?|milo|please))*\W*$`)

// skills builds the answer from the tools that exist in this conversation: the phone's change with its version.
func skills(phoneTools []Tool) string {
	has := func(n string) bool { return find(phoneTools, n) != nil }
	var know []string
	example := "what's the weather today?"
	if has("set_timer") {
		know = append(know, "set timers")
		example = "set a timer for ten minutes for the pasta."
	}
	if has("add_reminder") {
		know = append(know, "remember tasks and reminders")
	}
	if has("add_shopping") {
		know = append(know, "keep the shopping list")
	}
	know = append(know, "check the weather", "answer questions", "tell stories")
	return "I can " + strings.Join(know[:len(know)-1], ", ") + ", and " + know[len(know)-1] + ". Try saying: " + example
}

var (
	reOnList      = regexp.MustCompile(`^(?:Overdue|To do|To do, on any day|Shopping list|Timers running|Done today|Done this week): (.+)`)
	reSaysNothing = regexp.MustCompile(`(?i)\b(?:no|any|zero)(?: \w+){0,2} (?:timers?|reminders?|tasks?|chores?|items?|things?)\b|\bnothing\b|\blist is (?:\w+ )?empty\b|\ball (?:done|caught up|clear|set)\b|\beverything is done\b`)
	reQuotable    = regexp.MustCompile(`[a-z]{4,}`)
	// Date words do not prove that he mentioned the item.
	ofDate = map[string]bool{"today": true, "tomorrow": true, "date": true, "every": true, "rings": true, "timer": true, "minutes": true, "minute": true, "seconds": true, "second": true, "hour": true, "hours": true, "list": true, "that": true, "time": true, "also": true}
)

// hid returns the list's text when it has something and the model says there is nothing without mentioning a single item.
func (c *conversation) hid(speech string) string {
	if !reSaysNothing.MatchString(straightQuotes(speech)) {
		return ""
	}
	low := strings.ToLower(speech)
	for i, u := range c.usages {
		if u.Name != "get_list" || i >= len(c.results) {
			continue
		}
		m := reOnList.FindStringSubmatch(c.results[i].Text)
		if m == nil {
			continue
		}
		cited := false
		for _, p := range reQuotable.FindAllString(strings.ToLower(m[1]), -1) {
			cited = cited || !ofDate[p] && strings.Contains(low, p)
		}
		if !cited {
			return c.results[i].Text
		}
	}
	return ""
}

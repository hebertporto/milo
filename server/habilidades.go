package main

import (
	"regexp"
	"strings"
)

// reHabilidades: they ask what he can do, in general. "Can you play music?" is not included: the model answers that one.
var reHabilidades = regexp.MustCompile(`(?i)^\W*(?:(?:hey|hi|hello|ok|okay|so|and|well|milo|please|tell (?:me|us)|show (?:me|us)|do you know|i want to know)\W+)*` +
	`(?:what (?:else |all |other |kinds? of |things |stuff )*(?:can|could|do) you (?:do|help)|(?:what|everything|all|the things|things) you (?:can|could|know how to) (?:do|help)|how (?:can|could|do) you help|what are you (?:able to do|good at|capable of|for)|what are your (?:skills|abilities|features|functions)|what do you know how to do|what (?:can|could) (?:i|we) ask)` +
	`(?:\W+(?:me|us|you|for|with|to|do|now|right|today|here|around|the|in|kitchen|house|home|exactly|that|things?|milo|please))*\W*$`)

// habilidades builds the answer from the tools that exist in this conversation: the phone's change with its version.
func habilidades(doCelular []Ferramenta) string {
	tem := func(n string) bool { return achar(doCelular, n) != nil }
	var sei []string
	exemplo := "what's the weather today?"
	if tem("set_timer") {
		sei = append(sei, "set timers")
		exemplo = "set a timer for ten minutes for the pasta."
	}
	if tem("add_reminder") {
		sei = append(sei, "remember tasks and reminders")
	}
	if tem("add_shopping") {
		sei = append(sei, "keep the shopping list")
	}
	sei = append(sei, "check the weather", "answer questions", "tell stories")
	return "I can " + strings.Join(sei[:len(sei)-1], ", ") + ", and " + sei[len(sei)-1] + ". Try saying: " + exemplo
}

var (
	reTemNaLista = regexp.MustCompile(`^(?:Overdue|To do|To do, on any day|Shopping list|Timers running|Done today|Done this week): (.+)`)
	reDizNada    = regexp.MustCompile(`(?i)\b(?:no|any|zero)(?: \w+){0,2} (?:timers?|reminders?|tasks?|chores?|items?|things?)\b|\bnothing\b|\blist is (?:\w+ )?empty\b|\ball (?:done|caught up|clear|set)\b|\beverything is done\b`)
	reCitavel    = regexp.MustCompile(`[a-z]{4,}`)
	// Date words do not prove that he mentioned the item.
	deData = map[string]bool{"today": true, "tomorrow": true, "date": true, "every": true, "rings": true, "timer": true, "minutes": true, "minute": true, "seconds": true, "second": true, "hour": true, "hours": true, "list": true, "that": true, "time": true, "also": true}
)

// escondeu returns the list's text when it has something and the model says there is nothing without mentioning a single item.
func (c *conversa) escondeu(fala string) string {
	if !reDizNada.MatchString(semCurvas(fala)) {
		return ""
	}
	baixo := strings.ToLower(fala)
	for i, u := range c.usos {
		if u.Nome != "get_list" || i >= len(c.resultados) {
			continue
		}
		m := reTemNaLista.FindStringSubmatch(c.resultados[i].Texto)
		if m == nil {
			continue
		}
		citou := false
		for _, p := range reCitavel.FindAllString(strings.ToLower(m[1]), -1) {
			citou = citou || !deData[p] && strings.Contains(baixo, p)
		}
		if !citou {
			return c.resultados[i].Texto
		}
	}
	return ""
}

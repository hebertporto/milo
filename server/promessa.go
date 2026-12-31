package main

import (
	"regexp"
	"strings"
)

// muda are the phone's tools that make something happen. The others only report.
var muda = map[string]bool{"add_reminder": true, "add_shopping": true, "mark_done": true, "remove": true, "set_timer": true}

const (
	acaoFeita  = `(?:set|started|added|saved|created|scheduled|marked|removed|deleted|cancell?ed|put|made|written|noted|stopped|updated|changed|took|taken)`
	acaoFutura = `(?:set|start|add|save|create|schedule|mark|remove|delete|cancel|put|make|write|note|stop|update|change|take)`
	coisa      = `(?:timers?|alarms?|reminders?|tasks?|chores?|lists?|notes?|countdown|it|that|them)`
)

var (
	reFez = regexp.MustCompile(`(?i)\bI(?:'ve| have)?(?: just| already| also| now)* ` + acaoFeita + `\b[^.!?]*\b` + coisa + `\b` +
		`|\b(?:timers?|alarms?|reminders?|tasks?|chores?|countdown)\b[^.!?]{0,40}\b(?:is|are|has been|have been)(?: now| all| already)? (?:set|on|running|ready|created|saved|added|started|scheduled|cancell?ed|removed|done|going)\b` +
		`|\b(?:is|are|it's|they're)(?: now)? on (?:the|your|our) (?:shopping |to-?do |family )?list\b|\b(?:added|saved) (?:it |that |them )?to (?:the|your|our)\b|\bstarting now\b|\byou(?:'re| are) all set\b`)
	reVaiFazer = regexp.MustCompile(`(?i)\b(?:I(?:'ll| will|'m going to| am going to|'m gonna)|let me)(?: just| also| now| go ahead and| be sure to| make sure to)* (?:` + acaoFutura + `\b[^.!?]*\b` + coisa + `\b|(?:remind|wake|alert|notify|tell|let) (?:you|them|him|her|everyone|the \w+|your \w+)\b[^.!?]*\b(?:at|in|when|to|know|up|about|tomorrow|tonight|later)\b|remember to\b|keep track\b)`)
	// "I'll set it. How many minutes?" has not promised anything yet: something is missing, and he asked for it.
	rePedeDado = regexp.MustCompile(`(?i)\b(?:how (?:many|long|much)|what|when|which|who|where)\b[^.!?]*\?`)
	reNega     = regexp.MustCompile(`(?i)\bI (?:can't|cannot|can not|am not able to|'m not able to|am unable to|don't (?:have|keep|remember|know what)|do not (?:have|keep|remember)|have no)\b[^.!?]*\b(?:timers?|alarms?|reminders?|tasks?|lists?|memor(?:y|ies)|remember|access|past|previous|earlier|conversations?|home (?:computer|pc))\b|\bI'm (?:not able|unable)[^.!?]*\b(?:timers?|reminders?|tasks?|lists?|memory|remember)\b`)
)

// reSemConferir: it tells how the timers or lists are. Only valid after looking.
var reSemConferir = regexp.MustCompile(`(?i)\b(?:no|any|aren't any|zero)(?: active| running| other| open| more| pending)* (?:timers?|reminders?|tasks?|chores?)\b[^.!?]*[.!]|\byou(?: currently| still)? (?:have|don't have|do not have)\b[^.!?]*\b(?:timers?|reminders?|tasks?|chores?)\b[^.!?]*[.!]|\b(?:list|timer)s? (?:is|are) (?:empty|not running|still running)\b|\btimers?\b[^.!?]*\b(?:ring|rings|left|remaining)\b`)

// reMinhaBateria: talks about Milo's own charge. reTomada and reSolto tell whether it is plugged in.
var (
	reMinhaBateria = regexp.MustCompile(`(?i)\bmy (?:battery|charge|power level)\b[^.!?]*[.!]|\bI(?:'m| am)(?: not| still| already| currently| fully| almost)* (?:charg(?:ing|ed)|plugged in|unplugged|at \d+ ?(?:%|percent))|\b(?:battery|charge)\b[^.!?]{0,30}\d+ ?(?:%|percent)`)
	reSolto        = regexp.MustCompile(`(?i)\bnot (?:currently |still |yet )?(?:charging|plugged in)|\b(?:unplugged|isn't charging)\b`)
	reNaTomada     = regexp.MustCompile(`(?i)\bplugged in\b`)
	reCarga        = regexp.MustCompile(`(\d+) ?(?:%|percent)`)
	reDaBateria    = regexp.MustCompile(`(?i)[^.!?]*\b(?:percent|full|plugged|charger)\b[^.!?]*[.!?]`)
)

// trocouBateria returns what the phone reported about the battery, when the line gives another charge or swaps plugged for unplugged.
func (c *conversa) trocouBateria(fala string) string {
	fala = semCurvas(fala)
	for _, u := range c.usos {
		if u.Nome != "phone_status" || !reMinhaBateria.MatchString(fala) {
			continue
		}
		dele := strings.TrimSpace(strings.Join(reDaBateria.FindAllString(u.Resultado, -1), ""))
		if dele == "" {
			return ""
		}
		solto := reSolto.MatchString(dele) || !reNaTomada.MatchString(dele)
		if diz := reSolto.MatchString(fala); diz != solto && (diz || reNaTomada.MatchString(fala)) {
			return dele
		}
		for _, n := range reCarga.FindAllStringSubmatch(fala, -1) {
			if !numeros(dele)[n[1]] {
				return dele
			}
		}
	}
	return ""
}

func descreveu(fala string) bool { return reSemConferir.MatchString(semCurvas(fala)) }

var rePergunta = regexp.MustCompile(`[^.!?]*\?`)

func semCurvas(s string) string { return strings.NewReplacer("’", "'", "‘", "'").Replace(s) }

// prometeu says whether the line claims something was or will be done.
func prometeu(fala string) bool {
	fala = semCurvas(fala)
	// "How many minutes should I set it for?" asks, it does not claim.
	return reFez.MatchString(rePergunta.ReplaceAllString(fala, "")) || reVaiFazer.MatchString(fala) && !rePedeDado.MatchString(fala)
}

// negou says whether the line denies something he can do.
func negou(fala string) bool { return reNega.MatchString(semCurvas(fala)) }

const (
	avisoPromessa = "NOT SAID. You said that you did or will do something, but you did not call the tool that does it, so nothing happened. Call that tool now. If a detail is missing, such as how many minutes, only ask for it. If you are talking about something done earlier, check it first with recall or get_list."
	avisoNega     = "NOT SAID. That is wrong: you can do it. You have tools for timers (set_timer; get_list with list timers tells the time left), reminders and tasks (add_reminder, get_list, mark_done, remove), shopping (add_shopping), and for remembering earlier talks (recall). Call the right one now, or ask for the detail that is missing."
	avisoConfere  = "NOT SAID. You did not check. Call get_list now (list: timers, reminders, shopping or done) and answer with what it says."
	avisoAparelho = "NOT SAID. You did not check. Call phone_status now and answer with what it says about your battery."
	naoConferi    = "I couldn't check that just now. Can you ask me again?"
	naoFiz        = "Sorry, that didn't work, so nothing was saved. Can you tell me again, with the details?"
)

package main

import (
	"regexp"
	"strings"
)

// changes are the phone's tools that make something happen. The others only report.
var changes = map[string]bool{"add_reminder": true, "add_shopping": true, "mark_done": true, "remove": true, "set_timer": true}

const (
	doneAction   = `(?:set|started|added|saved|created|scheduled|marked|removed|deleted|cancell?ed|put|made|written|noted|stopped|updated|changed|took|taken)`
	futureAction = `(?:set|start|add|save|create|schedule|mark|remove|delete|cancel|put|make|write|note|stop|update|change|take)`
	thing        = `(?:timers?|alarms?|reminders?|tasks?|chores?|lists?|notes?|countdown|it|that|them)`
)

var (
	reDid = regexp.MustCompile(`(?i)\bI(?:'ve| have)?(?: just| already| also| now)* ` + doneAction + `\b[^.!?]*\b` + thing + `\b` +
		`|\b(?:timers?|alarms?|reminders?|tasks?|chores?|countdown)\b[^.!?]{0,40}\b(?:is|are|has been|have been)(?: now| all| already)? (?:set|on|running|ready|created|saved|added|started|scheduled|cancell?ed|removed|done|going)\b` +
		`|\b(?:is|are|it's|they're)(?: now)? on (?:the|your|our) (?:shopping |to-?do |family )?list\b|\b(?:added|saved) (?:it |that |them )?to (?:the|your|our)\b|\bstarting now\b|\byou(?:'re| are) all set\b`)
	reWillDo = regexp.MustCompile(`(?i)\b(?:I(?:'ll| will|'m going to| am going to|'m gonna)|let me)(?: just| also| now| go ahead and| be sure to| make sure to)* (?:` + futureAction + `\b[^.!?]*\b` + thing + `\b|(?:remind|wake|alert|notify|tell|let) (?:you|them|him|her|everyone|the \w+|your \w+)\b[^.!?]*\b(?:at|in|when|to|know|up|about|tomorrow|tonight|later)\b|remember to\b|keep track\b)`)
	// "I'll set it. How many minutes?" has not promised anything yet: something is missing, and he asked for it.
	reAsksData = regexp.MustCompile(`(?i)\b(?:how (?:many|long|much)|what|when|which|who|where)\b[^.!?]*\?`)
	reDenies   = regexp.MustCompile(`(?i)\bI (?:can't|cannot|can not|am not able to|'m not able to|am unable to|don't (?:have|keep|remember|know what)|do not (?:have|keep|remember)|have no)\b[^.!?]*\b(?:timers?|alarms?|reminders?|tasks?|lists?|memor(?:y|ies)|remember|access|past|previous|earlier|conversations?|home (?:computer|pc))\b|\bI'm (?:not able|unable)[^.!?]*\b(?:timers?|reminders?|tasks?|lists?|memory|remember)\b`)
)

// reUnchecked: it tells how the timers or lists are. Only valid after looking.
var reUnchecked = regexp.MustCompile(`(?i)\b(?:no|any|aren't any|zero)(?: active| running| other| open| more| pending)* (?:timers?|reminders?|tasks?|chores?)\b[^.!?]*[.!]|\byou(?: currently| still)? (?:have|don't have|do not have)\b[^.!?]*\b(?:timers?|reminders?|tasks?|chores?)\b[^.!?]*[.!]|\b(?:list|timer)s? (?:is|are) (?:empty|not running|still running)\b|\btimers?\b[^.!?]*\b(?:ring|rings|left|remaining)\b`)

// reMyBattery: talks about Milo's own charge. rePluggedIn and reLoose tell whether it is plugged in.
var (
	reMyBattery = regexp.MustCompile(`(?i)\bmy (?:battery|charge|power level)\b[^.!?]*[.!]|\bI(?:'m| am)(?: not| still| already| currently| fully| almost)* (?:charg(?:ing|ed)|plugged in|unplugged|at \d+ ?(?:%|percent))|\b(?:battery|charge)\b[^.!?]{0,30}\d+ ?(?:%|percent)`)
	reLoose     = regexp.MustCompile(`(?i)\bnot (?:currently |still |yet )?(?:charging|plugged in)|\b(?:unplugged|isn't charging)\b`)
	rePluggedIn = regexp.MustCompile(`(?i)\bplugged in\b`)
	reCharge    = regexp.MustCompile(`(\d+) ?(?:%|percent)`)
	reBattery   = regexp.MustCompile(`(?i)[^.!?]*\b(?:percent|full|plugged|charger)\b[^.!?]*[.!?]`)
)

// batteryChanged returns what the phone reported about the battery, when the line gives another charge or swaps plugged for unplugged.
func (c *conversation) batteryChanged(speech string) string {
	speech = straightQuotes(speech)
	for _, u := range c.usages {
		if u.Name != "phone_status" || !reMyBattery.MatchString(speech) {
			continue
		}
		cached := strings.TrimSpace(strings.Join(reBattery.FindAllString(u.Result, -1), ""))
		if cached == "" {
			return ""
		}
		loose := reLoose.MatchString(cached) || !rePluggedIn.MatchString(cached)
		if says := reLoose.MatchString(speech); says != loose && (says || rePluggedIn.MatchString(speech)) {
			return cached
		}
		for _, n := range reCharge.FindAllStringSubmatch(speech, -1) {
			if !numbers(cached)[n[1]] {
				return cached
			}
		}
	}
	return ""
}

func described(speech string) bool { return reUnchecked.MatchString(straightQuotes(speech)) }

var reQuestion = regexp.MustCompile(`[^.!?]*\?`)

func straightQuotes(s string) string { return strings.NewReplacer("’", "'", "‘", "'").Replace(s) }

// promised says whether the line claims something was or will be done.
func promised(speech string) bool {
	speech = straightQuotes(speech)
	// "How many minutes should I set it for?" asks, it does not claim.
	return reDid.MatchString(reQuestion.ReplaceAllString(speech, "")) || reWillDo.MatchString(speech) && !reAsksData.MatchString(speech)
}

// denied says whether the line denies something he can do.
func denied(speech string) bool { return reDenies.MatchString(straightQuotes(speech)) }

const (
	promiseNotice = "NOT SAID. You said that you did or will do something, but you did not call the tool that does it, so nothing happened. Call that tool now. If a detail is missing, such as how many minutes, only ask for it. If you are talking about something done earlier, check it first with recall or get_list."
	denialNotice  = "NOT SAID. That is wrong: you can do it. You have tools for timers (set_timer; get_list with list timers tells the time left), reminders and tasks (add_reminder, get_list, mark_done, remove), shopping (add_shopping), and for remembering earlier talks (recall). Call the right one now, or ask for the detail that is missing."
	checkNotice   = "NOT SAID. You did not check. Call get_list now (list: timers, reminders, shopping or done) and answer with what it says."
	deviceNotice  = "NOT SAID. You did not check. Call phone_status now and answer with what it says about your battery."
	notChecked    = "I couldn't check that just now. Can you ask me again?"
	didNotDo      = "Sorry, that didn't work, so nothing was saved. Can you tell me again, with the details?"
)

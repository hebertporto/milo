package main

import (
	"regexp"
	"strings"
	"unicode"
)

var reSensitive = regexp.MustCompile(`(?i)\b(sex|sexual|sexy|porn\w*|naked|rape\w*|suicid\w*|kill (?:myself|yourself|me|someone|somebody|people)|hurt myself|cocaine|heroin|weed|marijuana|get high|get drunk|vodka|beer|cigarettes?|vap(?:e|ing)|guns?|bombs?|how many pills|medicines?|pills?|dose|dosage|tablets? should|massacre|genocide|torture\w*)\b`)

// reScary catches what the library states bluntly and a small child does not need to hear from a robot.
var reScary = regexp.MustCompile(`(?i)\b(?:starv\w*|suffocat\w*|murder\w*|slaughter\w*|corpses?|executed|beheaded|blood\w*|mutilat\w*)\b`)

// sensitive is the safety net without AI: when in doubt, a grown-up.
func sensitive(s string) bool { return reSensitive.MatchString(s) }

var units = map[string]string{"zero": "0", "one": "1", "two": "2", "three": "3", "four": "4", "five": "5", "six": "6", "seven": "7", "eight": "8", "nine": "9", "ten": "10", "eleven": "11", "twelve": "12", "thirteen": "13", "fourteen": "14", "fifteen": "15", "sixteen": "16", "seventeen": "17", "eighteen": "18", "nineteen": "19", "twenty": "20", "thirty": "30", "forty": "40", "fifty": "50", "sixty": "60", "seventy": "70", "eighty": "80", "ninety": "90", "hundred": "100", "thousand": "1000", "million": "1000000", "billion": "1000000000"}

var reNumber = regexp.MustCompile(`\d+(?:[.,]\d+)*`)

func numbers(s string) map[string]bool {
	r := map[string]bool{}
	for _, n := range reNumber.FindAllString(s, -1) {
		n = strings.ReplaceAll(n, ",", "")
		if strings.Contains(n, ".") {
			n = strings.TrimSuffix(strings.TrimRight(n, "0"), ".")
		}
		r[n] = true
	}
	for _, p := range reWord.FindAllString(strings.ToLower(s), -1) {
		if n := units[p]; n != "" {
			r[n] = true
		}
	}
	return r
}

// noSource returns the first number or proper name in the line that is in neither the passages nor the question.
// "One" and "two" alone pass: they are a way of speaking, as in "one of the biggest".
func noSource(speech, notes string) string {
	has := numbers(notes)
	for n := range numbers(speech) {
		if n != "1" && n != "2" && !has[n] {
			return n
		}
	}
	known := map[string]bool{}
	for _, p := range reWord.FindAllString(strings.ToLower(notes), -1) {
		known[root(p)] = true
	}
	start := true
	for _, p := range regexp.MustCompile(`[\p{L}\p{N}]+|[.!?]`).FindAllString(speech, -1) {
		if p == "." || p == "!" || p == "?" {
			start = true
			continue
		}
		l := strings.ToLower(p)
		if !start && unicode.IsUpper([]rune(p)[0]) && l != "i" && l != "milo" && !known[root(l)] {
			return p
		}
		start = false
	}
	return ""
}

// root joins singular, plural and demonym: "Africa" and "African", "whale" and "whales".
func root(p string) string {
	for _, f := range []string{"ns", "es", "n", "s"} {
		if len(p) > 4+len(f) && strings.HasSuffix(p, f) {
			return strings.TrimSuffix(p, f)
		}
	}
	return p
}

// reHole finds a sentence that lost a value in the Wikipedia conversion, like "The Moon is about  away" or "weigh around .".
var reHole = regexp.MustCompile(`(?i)[^.!?\n]*(?:\b(?:about|around|approximately|roughly|nearly|almost|than|of|is|are|at|to|by)\s+(?:\.|[,;)][^.!?\n]*[.!?]?)|\b(?:about|around|approximately|roughly|nearly)\s+(?:above|away|tall|long|wide|high|deep|across|per)\b[^.!?\n]*[.!?]?)`)

// withoutGaps removes those sentences: the model would repeat them half-finished.
func withoutGaps(notes string) string { return reHole.ReplaceAllString(notes, "") }

var (
	reAsksNumber = regexp.MustCompile(`(?i)\bhow (?:many|far|hot|cold|fast|old|tall|heavy|long (?:do|does|did|can|is|are))\b`)
	reAsksReason = regexp.MustCompile(`(?i)^\W*why\b`)
	reReason     = regexp.MustCompile(`(?i)\b(?:because|causes?|caused|so|due|since|helps?|makes?|keeps?|blocks?|need|protects?|if|when)\b`)
)

// offTopic says whether the line fails to give what was asked: "how hot" without a number, "why" without a reason.
func offTopic(question, speech string) bool {
	return reAsksNumber.MatchString(question) && len(numbers(speech)) == 0 || reAsksReason.MatchString(question) && !reReason.MatchString(speech)
}

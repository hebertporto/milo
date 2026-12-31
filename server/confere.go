package main

import (
	"regexp"
	"strings"
	"unicode"
)

var reDelicado = regexp.MustCompile(`(?i)\b(sex|sexual|sexy|porn\w*|naked|rape\w*|suicid\w*|kill (?:myself|yourself|me|someone|somebody|people)|hurt myself|cocaine|heroin|weed|marijuana|get high|get drunk|vodka|beer|cigarettes?|vap(?:e|ing)|guns?|bombs?|how many pills|medicines?|pills?|dose|dosage|tablets? should|massacre|genocide|torture\w*)\b`)

// reAssusta catches what the library states bluntly and a small child does not need to hear from a robot.
var reAssusta = regexp.MustCompile(`(?i)\b(?:starv\w*|suffocat\w*|murder\w*|slaughter\w*|corpses?|executed|beheaded|blood\w*|mutilat\w*)\b`)

// delicado is the safety net without AI: when in doubt, a grown-up.
func delicado(s string) bool { return reDelicado.MatchString(s) }

var unidades = map[string]string{"zero": "0", "one": "1", "two": "2", "three": "3", "four": "4", "five": "5", "six": "6", "seven": "7", "eight": "8", "nine": "9", "ten": "10", "eleven": "11", "twelve": "12", "thirteen": "13", "fourteen": "14", "fifteen": "15", "sixteen": "16", "seventeen": "17", "eighteen": "18", "nineteen": "19", "twenty": "20", "thirty": "30", "forty": "40", "fifty": "50", "sixty": "60", "seventy": "70", "eighty": "80", "ninety": "90", "hundred": "100", "thousand": "1000", "million": "1000000", "billion": "1000000000"}

var reNumero = regexp.MustCompile(`\d+(?:[.,]\d+)*`)

func numeros(s string) map[string]bool {
	r := map[string]bool{}
	for _, n := range reNumero.FindAllString(s, -1) {
		n = strings.ReplaceAll(n, ",", "")
		if strings.Contains(n, ".") {
			n = strings.TrimSuffix(strings.TrimRight(n, "0"), ".")
		}
		r[n] = true
	}
	for _, p := range rePalavra.FindAllString(strings.ToLower(s), -1) {
		if n := unidades[p]; n != "" {
			r[n] = true
		}
	}
	return r
}

// semFonte returns the first number or proper name in the line that is in neither the passages nor the question.
// "One" and "two" alone pass: they are a way of speaking, as in "one of the biggest".
func semFonte(fala, notas string) string {
	tem := numeros(notas)
	for n := range numeros(fala) {
		if n != "1" && n != "2" && !tem[n] {
			return n
		}
	}
	nas := map[string]bool{}
	for _, p := range rePalavra.FindAllString(strings.ToLower(notas), -1) {
		nas[raiz(p)] = true
	}
	inicio := true
	for _, p := range regexp.MustCompile(`[\p{L}\p{N}]+|[.!?]`).FindAllString(fala, -1) {
		if p == "." || p == "!" || p == "?" {
			inicio = true
			continue
		}
		l := strings.ToLower(p)
		if !inicio && unicode.IsUpper([]rune(p)[0]) && l != "i" && l != "milo" && !nas[raiz(l)] {
			return p
		}
		inicio = false
	}
	return ""
}

// raiz joins singular, plural and demonym: "Africa" and "African", "whale" and "whales".
func raiz(p string) string {
	for _, f := range []string{"ns", "es", "n", "s"} {
		if len(p) > 4+len(f) && strings.HasSuffix(p, f) {
			return strings.TrimSuffix(p, f)
		}
	}
	return p
}

// reBuraco finds a sentence that lost a value in the Wikipedia conversion, like "The Moon is about  away" or "weigh around .".
var reBuraco = regexp.MustCompile(`(?i)[^.!?\n]*(?:\b(?:about|around|approximately|roughly|nearly|almost|than|of|is|are|at|to|by)\s+(?:\.|[,;)][^.!?\n]*[.!?]?)|\b(?:about|around|approximately|roughly|nearly)\s+(?:above|away|tall|long|wide|high|deep|across|per)\b[^.!?\n]*[.!?]?)`)

// semBuracos removes those sentences: the model would repeat them half-finished.
func semBuracos(notas string) string { return reBuraco.ReplaceAllString(notas, "") }

var (
	rePedeNumero = regexp.MustCompile(`(?i)\bhow (?:many|far|hot|cold|fast|old|tall|heavy|long (?:do|does|did|can|is|are))\b`)
	rePedeMotivo = regexp.MustCompile(`(?i)^\W*why\b`)
	reMotivo     = regexp.MustCompile(`(?i)\b(?:because|causes?|caused|so|due|since|helps?|makes?|keeps?|blocks?|need|protects?|if|when)\b`)
)

// aoLado says whether the line fails to give what was asked: "how hot" without a number, "why" without a reason.
func aoLado(pergunta, fala string) bool {
	return rePedeNumero.MatchString(pergunta) && len(numeros(fala)) == 0 || rePedeMotivo.MatchString(pergunta) && !reMotivo.MatchString(fala)
}

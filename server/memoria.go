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

// Memoria keeps the conversations on this computer, so Milo can remember them and so problems can be investigated.
// A single file, readable only by this user, and nothing outlives memoriaDias. Sensitive subjects go in without the text.
type Memoria struct {
	arquivo string
	mu      sync.Mutex
}

const (
	memoriaDias = 7
	// Recent conversation goes whole to the model, with the tools used; older ones it searches with recall.
	conversaRecente = 30 * time.Minute
	trocasRecentes  = 6
)

// Lembranca is a heard sentence and everything that came of it.
type Lembranca struct {
	Id       string    `json:"id"`
	Em       time.Time `json:"em"`
	Frase    string    `json:"frase"`
	Usos     []Uso     `json:"ferramentas,omitempty"`
	Fala     string    `json:"fala"`
	Motivo   string    `json:"motivo"`
	Segundos float64   `json:"segundos"`
	// Avisos lists what had to be corrected along the way, such as a promise without a tool.
	Avisos []string `json:"avisos,omitempty"`
	// Teste: the sentence came over the cable. It stays in the log, but the family never hears it back.
	Teste bool `json:"teste,omitempty"`
}

// Uso is a requested tool, with what it returned. The result of the phone's tools comes from the phone.
type Uso struct {
	Nome      string         `json:"nome"`
	Args      map[string]any `json:"entrada"`
	Resultado string         `json:"resultado"`
	Certo     bool           `json:"certo"`
	Celular   bool           `json:"celular"`
}

func NovaMemoria(pasta string) *Memoria {
	return &Memoria{arquivo: filepath.Join(pasta, "conversas.jsonl")}
}

func (m *Memoria) ler(agora time.Time) (r []Lembranca) {
	b, err := os.ReadFile(m.arquivo)
	if err != nil {
		return nil
	}
	s := bufio.NewScanner(bytes.NewReader(b))
	s.Buffer(nil, 1<<20)
	for s.Scan() {
		var l Lembranca
		if json.Unmarshal(s.Bytes(), &l) == nil && agora.Sub(l.Em) < memoriaDias*24*time.Hour {
			r = append(r, l)
		}
	}
	return
}

func (m *Memoria) gravar(todas []Lembranca) error {
	var b bytes.Buffer
	for _, l := range todas {
		j, err := json.Marshal(l)
		if err != nil {
			return err
		}
		b.Write(append(j, '\n'))
	}
	if err := os.WriteFile(m.arquivo+".novo", b.Bytes(), 0o600); err != nil {
		return err
	}
	return os.Rename(m.arquivo+".novo", m.arquivo)
}

// Guardar adds a memory and removes the expired ones.
func (m *Memoria) Guardar(l Lembranca, agora time.Time) {
	if m == nil {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := m.gravar(append(m.ler(agora), l)); err != nil {
		log.Print("warning: the conversation was not saved: ", err)
	}
}

// Corrigir swaps the line for what Milo really said, when the phone decided differently.
func (m *Memoria) Corrigir(id, fala string, agora time.Time) {
	if m == nil || id == "" {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	todas := m.ler(agora)
	for i := range todas {
		if todas[i].Id == id && todas[i].Frase != "" {
			todas[i].Fala = cortar(fala, 600)
			todas[i].Avisos = append(todas[i].Avisos, "o celular respondeu pela regra dele")
			m.gravar(todas)
			return
		}
	}
}

func (m *Memoria) Apagar() error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := os.Remove(m.arquivo); err != nil && !os.IsNotExist(err) {
		return err
	}
	return nil
}

// ApagarTestes removes only the questions sent over the cable.
func (m *Memoria) ApagarTestes(agora time.Time) (int, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	todas := m.ler(agora)
	var ficam []Lembranca
	for _, l := range todas {
		if !l.Teste {
			ficam = append(ficam, l)
		}
	}
	if len(ficam) == len(todas) {
		return 0, nil
	}
	return len(todas) - len(ficam), m.gravar(ficam)
}

// MarcarTeste moves saved conversations to the test side. Returns how many it found.
func (m *Memoria) MarcarTeste(ids []string, agora time.Time) (int, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	todas, n := m.ler(agora), 0
	for i := range todas {
		for _, id := range ids {
			if len(id) >= 6 && strings.HasPrefix(todas[i].Id, id) {
				todas[i].Teste = true
				n++
				break
			}
		}
	}
	if n == 0 {
		return 0, nil
	}
	return n, m.gravar(todas)
}

// tirarVencidas erases from the file whatever is past its time.
func (m *Memoria) tirarVencidas(agora time.Time) {
	// If it cannot read, it does not rewrite: that would also erase what is still valid.
	if b, err := os.ReadFile(m.arquivo); err != nil || len(b) == 0 {
		return
	}
	if err := m.gravar(m.ler(agora)); err != nil {
		log.Print("warning: the expired conversations were not erased: ", err)
	}
}

// Limpar removes the expired ones even when nobody talks.
func (m *Memoria) Limpar(ctx context.Context) {
	for {
		m.mu.Lock()
		m.tirarVencidas(time.Now())
		m.mu.Unlock()
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Hour):
		}
	}
}

func (m *Memoria) todas(agora time.Time, teste bool) (r []Lembranca) {
	if m == nil {
		return nil
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, l := range m.ler(agora) {
		if l.Teste == teste {
			r = append(r, l)
		}
	}
	return
}

// recentes returns the conversation still in progress, for the model, with the real calls: seeing that an earlier promise
// came from a tool, it uses the tool next time too.
func (m *Memoria) recentes(agora time.Time, limite time.Duration, teste bool) (r []recado) {
	var l []Lembranca
	for _, x := range m.todas(agora, teste) {
		if agora.Sub(x.Em) < limite && x.Frase != "" && x.Fala != "" && x.Motivo != motivoNaoEntendido && x.Motivo != motivoConfuso {
			l = append(l, x)
		}
	}
	if len(l) > trocasRecentes {
		l = l[len(l)-trocasRecentes:]
	}
	for _, x := range l {
		r = append(r, recado{Papel: "user", Texto: x.Frase})
		if len(x.Usos) > 0 {
			p := recado{Papel: "assistant"}
			for _, u := range x.Usos {
				p.Chamadas = append(p.Chamadas, pedida{Chamada{u.Nome, u.Args}})
			}
			r = append(r, p)
			for _, u := range x.Usos {
				r = append(r, recado{Papel: "tool", De: u.Nome, Texto: cortar(u.Resultado, 300)})
			}
		}
		r = append(r, recado{Papel: "assistant", Texto: cortar(x.Fala, 300)})
	}
	return
}

func cortar(s string, n int) string {
	if r := []rune(s); len(r) > n {
		return string(r[:n]) + "…"
	}
	return s
}

// contar summarizes a day's conversations for the model, oldest to newest.
func (m *Memoria) contar(dia string, agora time.Time, teste bool) string {
	return m.lembrar(dia, "", nil, agora, teste)
}

// genericas are words from someone asking about the memory, not about the subject.
var genericas = conjunto("remember remembered memory recall said say says tell told talk talked talking ask asked asking conversation conversations discuss discussed mention mentioned mentioning request requests anything something everything thing things week weeks day days today yesterday before earlier ago last previous previously time times ever still again know milo monday tuesday wednesday thursday friday saturday sunday morning afternoon evening night family someone anybody anyone everyone recently past stuff lately please first since")

// lembrar searches the week's conversations. With a subject, those about it count, on any day; without one, those of the requested day.
// The subject comes from the sentence and the similar words the model suggests, and the comparison tolerates plurals, verb tenses and one wrong letter.
func (m *Memoria) lembrar(dia, frase string, parecidas []string, agora time.Time, teste bool) string {
	hoje := time.Date(agora.Year(), agora.Month(), agora.Day(), 0, 0, 0, 0, agora.Location())
	de, ate := hoje.AddDate(0, 0, -memoriaDias), agora.Add(time.Minute)
	switch dia {
	case "today":
		de = hoje
	case "yesterday":
		de, ate = hoje.AddDate(0, 0, -1), hoje
	default:
		for i := range 7 {
			if d := hoje.AddDate(0, 0, -i); strings.EqualFold(d.Weekday().String(), dia) {
				de, ate = d, d.AddDate(0, 0, 1)
			}
		}
	}
	var todas []Lembranca
	for _, l := range m.todas(agora, teste) {
		if l.Frase != "" && l.Motivo != motivoNaoEntendido && l.Motivo != motivoConfuso {
			todas = append(todas, l)
		}
	}
	var doDia []Lembranca
	for _, l := range todas {
		if !l.Em.Before(de) && l.Em.Before(ate) {
			doDia = append(doDia, l)
		}
	}
	const maximo = 12
	aviso := "Oldest first, the last line is the most recent.\n"
	assunto := doAssunto(frase, parecidas)
	if len(assunto) > 0 {
		// The model sometimes picks the wrong day: if there is nothing in it, the week counts.
		achadas := maisPerto(doDia, assunto, maximo)
		if len(achadas) == 0 {
			achadas = maisPerto(todas, assunto, maximo)
		}
		if len(achadas) > 0 {
			return "Talks about that, oldest first.\n" + contadas(achadas, hoje, agora)
		}
		if len(doAssunto("", parecidas)) > 0 {
			return "No talk this week is about that. Say that you don't remember it, and that you only remember one week."
		}
		aviso = "No talk this week matches that subject. If none of the talks below is about it, say that you don't remember it, and that you only remember one week.\n" + aviso
	}
	if len(doDia) == 0 {
		return "Nobody talked with you then, or you do not remember it. You remember one week."
	}
	if n := len(doDia) - maximo; n > 0 {
		doDia = doDia[n:]
		aviso += fmt.Sprintf("There are %d older talks not shown here.\n", n)
	}
	return aviso + contadas(doDia, hoje, agora)
}

// achou says whether any conversation of the week is about the subject.
func (m *Memoria) achou(frase string, parecidas []string, agora time.Time, teste bool) bool {
	return len(maisPerto(m.todas(agora, teste), doAssunto(frase, parecidas), 1)) > 0
}

// frases returns the last n conversations with different sentences, oldest to newest, without the questions about the memory itself.
func (m *Memoria) frases(agora time.Time, teste bool, n int) (r []Lembranca) {
	todas, vistas := m.todas(agora, teste), map[string]bool{}
	for i := len(todas) - 1; i >= 0 && len(r) < n; i-- {
		l := todas[i]
		if k := strings.ToLower(l.Frase); k != "" && !vistas[k] && !soLembrou(l) && l.Motivo != motivoNaoEntendido && l.Motivo != motivoConfuso {
			vistas[k] = true
			r = append(r, l)
		}
	}
	slices.Reverse(r)
	return
}

type termo struct {
	raiz string
	peso float64
}

func doAssunto(frase string, parecidas []string) (r []termo) {
	visto := map[string]bool{}
	juntar := func(s string, peso float64) {
		for _, p := range palavras(s) {
			if q := raiz(p); !genericas[p] && !visto[q] {
				visto[q] = true
				r = append(r, termo{q, peso})
			}
		}
	}
	juntar(frase, 2)
	juntar(strings.Join(parecidas, " "), 1)
	return
}

// maisPerto returns the memories most about the subject, in the order they happened.
func maisPerto(l []Lembranca, assunto []termo, n int) []Lembranca {
	type nota struct {
		i int
		v float64
	}
	textos := make([][]string, len(l))
	em := make([]int, len(assunto))
	for i, x := range l {
		if soLembrou(x) {
			// "What did I say about the dentist?" is not a conversation about the dentist.
			continue
		}
		s := x.Frase + " " + x.Fala
		for _, u := range x.Usos {
			if u.Celular && muda[u.Nome] {
				s += " " + u.Resultado
			}
		}
		for _, p := range palavras(s) {
			textos[i] = append(textos[i], raiz(p))
		}
		for k, t := range assunto {
			if tem(textos[i], t.raiz) {
				em[k]++
			}
		}
	}
	var notas []nota
	for i := range l {
		v := 0.0
		for k, t := range assunto {
			if tem(textos[i], t.raiz) {
				// A rare word says more than one that shows up in every conversation.
				v += t.peso / float64(1+em[k])
			}
		}
		if v > 0 {
			notas = append(notas, nota{i, v})
		}
	}
	sort.SliceStable(notas, func(a, b int) bool {
		if notas[a].v != notas[b].v {
			return notas[a].v > notas[b].v
		}
		return notas[a].i > notas[b].i
	})
	notas = notas[:min(n, len(notas))]
	sort.Slice(notas, func(a, b int) bool { return notas[a].i < notas[b].i })
	r := make([]Lembranca, len(notas))
	for k, x := range notas {
		r[k] = l[x.i]
	}
	return r
}

func soLembrou(l Lembranca) bool {
	for _, u := range l.Usos {
		if u.Nome != "recall" {
			return false
		}
	}
	return len(l.Usos) > 0
}

func tem(texto []string, p string) bool {
	for _, q := range texto {
		if p == q || quaseIgual(p, q) {
			return true
		}
	}
	return false
}

// quaseIgual: one begins with the other ("swim", "swimming"), or a long word differs by one letter, as in recognizer errors.
func quaseIgual(a, b string) bool {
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

func contadas(l []Lembranca, hoje, agora time.Time) string {
	var linhas []string
	for _, l := range l {
		quando := l.Em.In(agora.Location()).Format("Monday 3:04 PM")
		if !l.Em.Before(hoje) {
			quando = "Today " + l.Em.In(agora.Location()).Format("3:04 PM")
		}
		s := fmt.Sprintf("%s, someone said: %q.", quando, cortar(l.Frase, 160))
		fez := false
		for _, u := range l.Usos {
			if u.Celular && muda[u.Nome] {
				fez = true
				if u.Certo {
					s += " You did it, with this result: " + cortar(u.Resultado, 160)
				} else {
					s += " You tried and it did NOT work: " + cortar(u.Resultado, 160)
				}
			}
		}
		if !fez {
			s += " You answered: " + cortar(l.Fala, 160)
		}
		linhas = append(linhas, s)
	}
	return strings.Join(linhas, "\n")
}

// rePedeEsquecer: erase the memory only on a clear request, so "forget the library book" does not take everything.
var rePedeEsquecer = regexp.MustCompile(`(?i)\b(?:forget|erase|delete|clear|wipe)\b.*\b(?:everything|conversations?|memor(?:y|ies)|talked|said|told|asked|history)\b`)

// Contar shows the log in the Terminal.
func (m *Memoria) Mostrar(horas int, agora time.Time) {
	m.mu.Lock()
	todas := m.ler(agora)
	m.mu.Unlock()
	for _, l := range todas {
		if agora.Sub(l.Em) > time.Duration(horas)*time.Hour {
			continue
		}
		frase := l.Frase
		if frase == "" {
			frase = "(sensitive subject, text not kept)"
		}
		marca := ""
		if l.Teste {
			marca = "  TEST"
		}
		fmt.Printf("%s  [%.8s]%s  %.1fs  HEARD: %s\n", l.Em.Local().Format("Jan 02 15:04:05"), l.Id, marca, l.Segundos, frase)
		for _, u := range l.Usos {
			j, _ := json.Marshal(u.Args)
			onde, fim := "Mac", "ok"
			if u.Celular {
				onde = "phone"
			}
			if !u.Certo {
				fim = "FAILED"
			}
			fmt.Printf("    %s [%s] %s: %s (%s)\n", u.Nome, onde, j, u.Resultado, fim)
		}
		for _, a := range l.Avisos {
			fmt.Println("    warning:", a)
		}
		fmt.Printf("    SAID: %s (%s)\n", l.Fala, l.Motivo)
	}
}

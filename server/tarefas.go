package main

import (
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
)

// Tarefas is the family's database: people, tasks, days off, each task's turn on each day and the record of what happened.
// The task is the rule. The turn keeps a copy of the rule, so changing the task does not change the past.
type Tarefas struct {
	db *sql.DB
	mu sync.Mutex

	muNovidade sync.Mutex
	novidade   chan struct{} // closes when something changes on the site
}

type Pessoa struct {
	ID    string `json:"id"`
	Nome  string `json:"name"`
	Cor   string `json:"color"`
	Papel string `json:"role"` // child or adult
}

type TarefaDaCasa struct {
	ID     string `json:"id"`
	Quem   string `json:"who"`
	Titulo string `json:"title"`
	Fala   string `json:"say"`
	Hora   string `json:"time"`  // empty: no set time
	Ate    string `json:"until"` // after this he no longer calls
	Dias   []int  `json:"days"`  // 0 is Sunday
	Data   string `json:"date"`  // just once, instead of days
	Depois string `json:"late"`  // yes: remind later; ask: only say it was not checked; no: it no longer makes sense
	Avisar bool   `json:"tell"`
	Folga  bool   `json:"skip"`
	Acorda bool   `json:"wake"`
	Muda   string `json:"changed"`
}

type Folga struct {
	ID    string `json:"id"`
	De    string `json:"from"`
	Volta string `json:"back"`
	Nome  string `json:"name"`
}

type Limites struct {
	Chamadas  int    `json:"calls"`
	Intervalo int    `json:"gap"`
	Tardios   int    `json:"nudges"`
	Dorme     string `json:"sleepFrom"`
	Acorda    string `json:"sleepUntil"`
}

// Fato is one line of the record. The id comes from whoever saw it happen: sending it twice does not count twice.
type Fato struct {
	ID     string `json:"id"`
	Quando string `json:"at"`   // the home's local time, with offset
	Dia    string `json:"date"` // the day of the turn
	Tarefa string `json:"task"`
	Quem   string `json:"who"`
	Oque   string `json:"what"` // called, mentioned, nudged, done, undone, mute
	Por    string `json:"by"`   // milo, screen, voice, site
	Nota   string `json:"note"`
}

type Vez struct {
	Dia      string   `json:"date"`
	Tarefa   string   `json:"task"`
	Titulo   string   `json:"title"`
	Quem     string   `json:"who"`
	Hora     string   `json:"time"`
	Ate      string   `json:"until"`
	Situacao string   `json:"state"` // waiting, open, done, late, missed, mute
	Chamadas []string `json:"calls"`
	Feita    string   `json:"doneAt"`
	Por      string   `json:"by"`
	Nota     string   `json:"note"`
}

const (
	tolerancia = 5 * time.Minute // the button stays on screen for a while after the deadline
	todos      = "all"
)

var (
	reHora   = regexp.MustCompile(`^([01]\d|2[0-3]):[0-5]\d$`)
	reCor    = regexp.MustCompile(`^#[0-9a-f]{6}$`)
	reID     = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
	cores    = []string{"#8fb0ff", "#8be0a4", "#ffb27a", "#f3a6e0", "#ffe07a", "#d9e3e6"}
	errVazio = errors.New("not found")
)

// invalido is a request the person can fix; the text goes to the screen.
type invalido string

func (e invalido) Error() string { return string(e) }

func AbrirTarefas(pasta string) (*Tarefas, error) {
	arq := filepath.Join(pasta, "tarefas.db")
	// The file is created closed to the Mac's other users, and SQLite's helper files follow it.
	if a, err := os.OpenFile(arq, os.O_CREATE, 0o600); err != nil {
		return nil, err
	} else {
		a.Close()
	}
	db, err := sql.Open("sqlite", "file:"+strings.ReplaceAll(arq, " ", "%20")+"?_pragma=journal_mode(WAL)&_pragma=synchronous(FULL)&_pragma=busy_timeout(5000)&_txlock=immediate")
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	_, err = db.Exec(`
	CREATE TABLE IF NOT EXISTS pessoa(id TEXT PRIMARY KEY, nome TEXT NOT NULL, cor TEXT NOT NULL, papel TEXT NOT NULL, ordem INTEGER NOT NULL);
	CREATE TABLE IF NOT EXISTS tarefa(id TEXT PRIMARY KEY, quem TEXT NOT NULL, dados TEXT NOT NULL, apagada TEXT NOT NULL DEFAULT '');
	CREATE TABLE IF NOT EXISTS folga(id TEXT PRIMARY KEY, de TEXT NOT NULL, volta TEXT NOT NULL, nome TEXT NOT NULL);
	CREATE TABLE IF NOT EXISTS ajuste(chave TEXT PRIMARY KEY, valor TEXT NOT NULL);
	CREATE TABLE IF NOT EXISTS vez(dia TEXT NOT NULL, tarefa TEXT NOT NULL, titulo TEXT NOT NULL, quem TEXT NOT NULL, hora TEXT NOT NULL, ate TEXT NOT NULL, desde TEXT NOT NULL, PRIMARY KEY(dia, tarefa));
	CREATE TABLE IF NOT EXISTS fato(id TEXT PRIMARY KEY, quando TEXT NOT NULL, dia TEXT NOT NULL, tarefa TEXT NOT NULL, quem TEXT NOT NULL, oque TEXT NOT NULL, por TEXT NOT NULL, nota TEXT NOT NULL);
	CREATE INDEX IF NOT EXISTS fato_dia ON fato(dia, tarefa);
	CREATE TABLE IF NOT EXISTS sessao(resumo TEXT PRIMARY KEY, desde TEXT NOT NULL);
	INSERT OR IGNORE INTO pessoa VALUES('all', 'Everyone', '#d9e3e6', 'adult', 1000);`)
	if err != nil {
		db.Close()
		return nil, err
	}
	return &Tarefas{db: db}, nil
}

// Mudou wakes the phone waiting on /wait, so it fetches the calendar now.
func (t *Tarefas) Mudou() {
	t.muNovidade.Lock()
	defer t.muNovidade.Unlock()
	if t.novidade != nil {
		close(t.novidade)
		t.novidade = nil
	}
}

func (t *Tarefas) avisoDeNovidade() <-chan struct{} {
	t.muNovidade.Lock()
	defer t.muNovidade.Unlock()
	if t.novidade == nil {
		t.novidade = make(chan struct{})
	}
	return t.novidade
}

// Renomear changes only the name: tasks and history follow the person. Repeating it does nothing.
func (t *Tarefas) Renomear(antigo, novo string) (citam int, err error) {
	ps, err := t.Pessoas()
	if err != nil {
		return 0, err
	}
	achar := func(n string) int {
		return slices.IndexFunc(ps, func(p Pessoa) bool { return p.ID != todos && strings.EqualFold(p.Nome, strings.TrimSpace(n)) })
	}
	if i := achar(antigo); i >= 0 {
		ps[i].Nome = novo
		if _, err := t.GuardarPessoa(ps[i]); err != nil {
			return 0, err
		}
	} else if achar(novo) < 0 {
		return 0, fmt.Errorf("there is nobody named %q on the site", antigo)
	}
	x, err := t.Todas()
	for _, r := range x {
		if strings.Contains(strings.ToLower(r.Titulo+" "+r.Fala), strings.ToLower(strings.TrimSpace(antigo))) {
			citam++
		}
	}
	return citam, err
}

func novoID() string {
	b := make([]byte, 9)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}

func (t *Tarefas) ajuste(chave string) string {
	var v string
	t.db.QueryRow(`SELECT valor FROM ajuste WHERE chave=?`, chave).Scan(&v)
	return v
}

func (t *Tarefas) ajustar(chave, valor string) error {
	_, err := t.db.Exec(`INSERT INTO ajuste VALUES(?,?) ON CONFLICT(chave) DO UPDATE SET valor=excluded.valor`, chave, valor)
	return err
}

func (t *Tarefas) Limites() Limites {
	l := Limites{2, 3, 2, "20:00", "06:40"}
	json.Unmarshal([]byte(t.ajuste("limites")), &l)
	return l
}

func (t *Tarefas) GuardarLimites(l Limites) error {
	if l.Chamadas < 1 || l.Chamadas > 3 || l.Intervalo < 1 || l.Intervalo > 15 || l.Tardios < 0 || l.Tardios > 2 || !reHora.MatchString(l.Dorme) || !reHora.MatchString(l.Acorda) || l.Dorme == l.Acorda {
		return invalido("Check the numbers and times.")
	}
	b, _ := json.Marshal(l)
	return t.ajustar("limites", string(b))
}

func (t *Tarefas) Pessoas() ([]Pessoa, error) {
	r := []Pessoa{}
	q, err := t.db.Query(`SELECT id, nome, cor, papel FROM pessoa ORDER BY ordem, rowid`)
	if err != nil {
		return nil, err
	}
	defer q.Close()
	for q.Next() {
		var p Pessoa
		if err := q.Scan(&p.ID, &p.Nome, &p.Cor, &p.Papel); err != nil {
			return nil, err
		}
		r = append(r, p)
	}
	return r, q.Err()
}

func (t *Tarefas) GuardarPessoa(p Pessoa) (Pessoa, error) {
	p.Nome = strings.Join(strings.Fields(p.Nome), " ")
	if p.Nome == "" || len([]rune(p.Nome)) > 24 {
		return p, invalido("Write a name with up to 24 letters.")
	}
	todas, err := t.Pessoas()
	if err != nil {
		return p, err
	}
	for _, x := range todas {
		if x.ID != p.ID && strings.EqualFold(x.Nome, p.Nome) {
			return p, invalido("There is already someone with this name.")
		}
	}
	if p.Papel != "child" {
		p.Papel = "adult"
	}
	if p.Cor == "" {
		p.Cor = cores[(len(todas)-1)%(len(cores)-1)]
	}
	if !reCor.MatchString(p.Cor) {
		return p, invalido("Pick one of the colors.")
	}
	if p.ID == "" {
		p.ID = novoID()
		_, err = t.db.Exec(`INSERT INTO pessoa VALUES(?,?,?,?,?)`, p.ID, p.Nome, p.Cor, p.Papel, len(todas))
		return p, err
	}
	r, err := t.db.Exec(`UPDATE pessoa SET nome=?, cor=?, papel=? WHERE id=?`, p.Nome, p.Cor, p.Papel, p.ID)
	return p, mudou(r, err)
}

func mudou(r sql.Result, err error) error {
	if err != nil {
		return err
	}
	if n, _ := r.RowsAffected(); n == 0 {
		return errVazio
	}
	return nil
}

func (t *Tarefas) ApagarPessoa(id string) error {
	if id == todos {
		return invalido("Everyone can't be removed.")
	}
	var n int
	if err := t.db.QueryRow(`SELECT count(*) FROM tarefa WHERE quem=? AND apagada=''`, id).Scan(&n); err != nil {
		return err
	}
	if n > 0 {
		return invalido("Delete or move this person's tasks first.")
	}
	return mudou(t.db.Exec(`DELETE FROM pessoa WHERE id=?`, id))
}

func (t *Tarefas) Todas() ([]TarefaDaCasa, error) {
	r := []TarefaDaCasa{}
	q, err := t.db.Query(`SELECT dados FROM tarefa WHERE apagada='' ORDER BY rowid`)
	if err != nil {
		return nil, err
	}
	defer q.Close()
	for q.Next() {
		var s string
		var x TarefaDaCasa
		if err := q.Scan(&s); err != nil {
			return nil, err
		}
		if err := json.Unmarshal([]byte(s), &x); err != nil {
			return nil, err
		}
		r = append(r, x)
	}
	return r, q.Err()
}

func dataBoa(s string) bool { _, err := time.Parse(time.DateOnly, s); return err == nil }

func (t *Tarefas) conferir(x *TarefaDaCasa) error {
	x.Titulo = strings.Join(strings.Fields(x.Titulo), " ")
	x.Fala = strings.Join(strings.Fields(x.Fala), " ")
	var n int
	if err := t.db.QueryRow(`SELECT count(*) FROM pessoa WHERE id=?`, x.Quem).Scan(&n); err != nil {
		return err
	}
	switch {
	case n == 0:
		return invalido("Choose who it is for.")
	case x.Titulo == "":
		return invalido("Write what needs to be done.")
	case len([]rune(x.Titulo)) > 48 || len([]rune(x.Fala)) > 140:
		return invalido("This text is too long.")
	case x.Fala == "":
		return invalido("Write what Milo says.")
	case x.Data != "" && !dataBoa(x.Data):
		return invalido("Pick a date.")
	case x.Data == "" && len(x.Dias) == 0:
		return invalido("Pick at least one day.")
	case x.Hora != "" && !reHora.MatchString(x.Hora):
		return invalido("Pick a time.")
	case x.Hora != "" && (!reHora.MatchString(x.Ate) || x.Ate <= x.Hora):
		return invalido("The end must be after the reminder time.")
	case x.Depois != "yes" && x.Depois != "ask" && x.Depois != "no":
		return invalido("Choose what happens if it is not done.")
	}
	if x.Hora == "" {
		x.Ate, x.Acorda = "", false
	}
	if x.Data != "" {
		x.Dias, x.Folga = nil, false
	}
	slices.Sort(x.Dias)
	x.Dias = slices.Compact(x.Dias)
	if x.Dias == nil {
		x.Dias = []int{}
	}
	for _, d := range x.Dias {
		if d < 0 || d > 6 {
			return invalido("Pick at least one day.")
		}
	}
	return nil
}

func (t *Tarefas) Guardar(x TarefaDaCasa, agora time.Time) (TarefaDaCasa, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if err := t.conferir(&x); err != nil {
		return x, err
	}
	x.Muda = agora.UTC().Format(time.RFC3339Nano)
	nova := x.ID == ""
	if nova {
		x.ID = novoID()
	}
	b, _ := json.Marshal(x)
	var err error
	if nova {
		_, err = t.db.Exec(`INSERT INTO tarefa(id, quem, dados) VALUES(?,?,?)`, x.ID, x.Quem, b)
	} else {
		err = mudou(t.db.Exec(`UPDATE tarefa SET quem=?, dados=? WHERE id=? AND apagada=''`, x.Quem, b, x.ID))
	}
	if err != nil {
		return x, err
	}
	return x, t.prepararDia(agora)
}

// Deleting only hides: it can be undone, and the history stays.
func (t *Tarefas) Apagar(id string, agora time.Time) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	if err := mudou(t.db.Exec(`UPDATE tarefa SET apagada=? WHERE id=? AND apagada=''`, agora.Format(time.RFC3339), id)); err != nil {
		return err
	}
	return t.prepararDia(agora)
}

func (t *Tarefas) Voltar(id string, agora time.Time) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	if err := mudou(t.db.Exec(`UPDATE tarefa SET apagada='' WHERE id=? AND quem IN (SELECT id FROM pessoa)`, id)); err != nil {
		return err
	}
	return t.prepararDia(agora)
}

func (t *Tarefas) Folgas() ([]Folga, error) {
	r := []Folga{}
	q, err := t.db.Query(`SELECT id, de, volta, nome FROM folga ORDER BY de`)
	if err != nil {
		return nil, err
	}
	defer q.Close()
	for q.Next() {
		var f Folga
		if err := q.Scan(&f.ID, &f.De, &f.Volta, &f.Nome); err != nil {
			return nil, err
		}
		r = append(r, f)
	}
	return r, q.Err()
}

func (t *Tarefas) GuardarFolga(f Folga, agora time.Time) error {
	f.Nome = strings.Join(strings.Fields(f.Nome), " ")
	if f.Nome == "" {
		f.Nome = "Days off"
	}
	if !dataBoa(f.De) || !dataBoa(f.Volta) || f.Volta <= f.De || len([]rune(f.Nome)) > 40 {
		return invalido("The return day must be after the first day off.")
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	if _, err := t.db.Exec(`INSERT INTO folga VALUES(?,?,?,?)`, novoID(), f.De, f.Volta, f.Nome); err != nil {
		return err
	}
	return t.prepararDia(agora)
}

func (t *Tarefas) ApagarFolga(id string, agora time.Time) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	if err := mudou(t.db.Exec(`DELETE FROM folga WHERE id=?`, id)); err != nil {
		return err
	}
	return t.prepararDia(agora)
}

// valeEm says whether the task belongs to this day.
func (x TarefaDaCasa) valeEm(dia time.Time, folgas []Folga) bool {
	d := dia.Format(time.DateOnly)
	if x.Data != "" {
		return x.Data == d
	}
	if !slices.Contains(x.Dias, int(dia.Weekday())) {
		return false
	}
	return !x.Folga || !slices.ContainsFunc(folgas, func(f Folga) bool { return d >= f.De && d < f.Volta })
}

// PrepararDia writes today's turns. Yesterday's and older never change again.
func (t *Tarefas) PrepararDia(agora time.Time) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.prepararDia(agora)
}

func (t *Tarefas) prepararDia(agora time.Time) error {
	todas, err := t.Todas()
	if err != nil {
		return err
	}
	folgas, err := t.Folgas()
	if err != nil {
		return err
	}
	dia := agora.Format(time.DateOnly)
	x, err := t.db.Begin()
	if err != nil {
		return err
	}
	defer x.Rollback()
	// A turn where nothing happened still follows the rule; one that already has a record stays.
	if _, err := x.Exec(`DELETE FROM vez WHERE dia=? AND NOT EXISTS (SELECT 1 FROM fato f WHERE f.dia=vez.dia AND f.tarefa=vez.tarefa)`, dia); err != nil {
		return err
	}
	for _, r := range todas {
		if r.valeEm(agora, folgas) {
			if _, err := x.Exec(`INSERT OR IGNORE INTO vez VALUES(?,?,?,?,?,?,?)`, dia, r.ID, r.Titulo, r.Quem, r.Hora, r.Ate, r.Muda); err != nil {
				return err
			}
		}
	}
	return x.Commit()
}

// Registrar saves new facts and ignores repeated ones.
func (t *Tarefas) Registrar(fatos []Fato) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	x, err := t.db.Begin()
	if err != nil {
		return err
	}
	defer x.Rollback()
	for _, f := range fatos {
		if _, err := time.Parse(time.RFC3339, f.Quando); err != nil || !reID.MatchString(f.ID) || !dataBoa(f.Dia) || !reID.MatchString(f.Tarefa) || len(f.Nota) > 80 ||
			!slices.Contains([]string{"called", "mentioned", "nudged", "done", "undone", "mute"}, f.Oque) || !slices.Contains([]string{"milo", "screen", "voice", "site"}, f.Por) {
			return invalido("bad event")
		}
		// The phone may report what it saw with a copy the Mac did not prepare that day, because it was off.
		var s string
		if x.QueryRow(`SELECT dados FROM tarefa WHERE id=?`, f.Tarefa).Scan(&s) == nil {
			var r TarefaDaCasa
			json.Unmarshal([]byte(s), &r)
			if _, err := x.Exec(`INSERT OR IGNORE INTO vez VALUES(?,?,?,?,?,?,?)`, f.Dia, r.ID, r.Titulo, r.Quem, r.Hora, r.Ate, r.Muda); err != nil {
				return err
			}
		}
		if _, err := x.Exec(`INSERT OR IGNORE INTO fato VALUES(?,?,?,?,?,?,?,?)`, f.ID, f.Quando, f.Dia, f.Tarefa, f.Quem, f.Oque, f.Por, f.Nota); err != nil {
			return err
		}
	}
	return x.Commit()
}

// Marcar is the site's button.
func (t *Tarefas) Marcar(tarefa, dia string, feita bool, agora time.Time) error {
	var quem string
	if err := t.db.QueryRow(`SELECT quem FROM vez WHERE dia=? AND tarefa=?`, dia, tarefa).Scan(&quem); errors.Is(err, sql.ErrNoRows) {
		return errVazio
	} else if err != nil {
		return err
	}
	oque := "undone"
	if feita {
		oque = "done"
	}
	return t.Registrar([]Fato{{novoID(), agora.Format(time.RFC3339Nano), dia, tarefa, quem, oque, "site", ""}})
}

// Vezes tells what happened since a day, joining the facts in the order they happened.
func (t *Tarefas) Vezes(desde string, agora time.Time) ([]Vez, error) {
	fatos := map[string][]Fato{}
	q, err := t.db.Query(`SELECT id, quando, dia, tarefa, quem, oque, por, nota FROM fato WHERE dia>=?`, desde)
	if err != nil {
		return nil, err
	}
	for q.Next() {
		var f Fato
		if err := q.Scan(&f.ID, &f.Quando, &f.Dia, &f.Tarefa, &f.Quem, &f.Oque, &f.Por, &f.Nota); err != nil {
			q.Close()
			return nil, err
		}
		fatos[f.Dia+f.Tarefa] = append(fatos[f.Dia+f.Tarefa], f)
	}
	q.Close()
	if err := q.Err(); err != nil {
		return nil, err
	}
	// Before Milo fetches the tasks for the first time, a turn without a record is not his fault.
	primeira := t.ajuste("milo_desde")
	r := []Vez{}
	q, err = t.db.Query(`SELECT dia, tarefa, titulo, quem, hora, ate, desde FROM vez WHERE dia>=? ORDER BY dia, hora=''`, desde)
	if err != nil {
		return nil, err
	}
	defer q.Close()
	for q.Next() {
		var desde string
		v := Vez{Situacao: "waiting", Chamadas: []string{}}
		if err := q.Scan(&v.Dia, &v.Tarefa, &v.Titulo, &v.Quem, &v.Hora, &v.Ate, &desde); err != nil {
			return nil, err
		}
		fs := fatos[v.Dia+v.Tarefa]
		slices.SortStableFunc(fs, func(a, b Fato) int { return instante(a.Quando).Compare(instante(b.Quando)) })
		juntar(&v, fs, agora, primeira != "" && v.Dia >= primeira && !depoisDaHora(v, desde, agora.Location()))
		r = append(r, v)
	}
	return r, q.Err()
}

// depoisDaHora: created or changed when today's time had already passed, the task only starts the next day.
func depoisDaHora(v Vez, desde string, l *time.Location) bool {
	h, err := time.ParseInLocation("2006-01-02 15:04", v.Dia+" "+v.Hora, l)
	return err == nil && instante(desde).After(h)
}

func instante(s string) time.Time { t, _ := time.Parse(time.RFC3339, s); return t }

func juntar(v *Vez, fs []Fato, agora time.Time, miloSabia bool) {
	fim := time.Time{}
	if v.Ate != "" {
		fim, _ = time.ParseInLocation("2006-01-02 15:04", v.Dia+" "+v.Ate, agora.Location())
	}
	for _, f := range fs {
		q := instante(f.Quando).In(agora.Location())
		switch f.Oque {
		case "called", "mentioned", "nudged":
			v.Chamadas = append(v.Chamadas, q.Format("15:04"))
			if v.Situacao == "waiting" || v.Situacao == "mute" {
				v.Situacao = "open"
			}
		case "done":
			v.Situacao, v.Feita, v.Por = "done", q.Format(time.RFC3339), f.Por
			if !fim.IsZero() && q.After(fim) {
				v.Situacao = "late"
			}
		case "undone":
			v.Situacao, v.Feita, v.Por = "waiting", "", ""
			if len(v.Chamadas) > 0 {
				v.Situacao = "open"
			}
		case "mute":
			v.Nota = f.Nota
			if v.Situacao == "waiting" {
				v.Situacao = "mute"
			}
		}
	}
	acabou := v.Dia < agora.Format(time.DateOnly) || !fim.IsZero() && agora.After(fim.Add(tolerancia))
	if acabou && v.Situacao == "open" {
		v.Situacao = "missed"
	}
	if acabou && v.Situacao == "waiting" && miloSabia {
		// With a time, he should have called. Without one, he only speaks if he sees the person.
		v.Situacao = "missed"
		if v.Hora != "" {
			v.Situacao = "mute"
		}
	}
}

// CopiaDeSeguranca leaves a whole file alongside, swapped in one go.
func (t *Tarefas) CopiaDeSeguranca(pasta string) error {
	novo := filepath.Join(pasta, "tarefas-copia.db.novo")
	os.Remove(novo)
	if _, err := t.db.Exec(`VACUUM INTO ?`, novo); err != nil {
		return fmt.Errorf("backup of the tasks: %w", err)
	}
	os.Chmod(novo, 0o600)
	return os.Rename(novo, filepath.Join(pasta, "tarefas-copia.db"))
}

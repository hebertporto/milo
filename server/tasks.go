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

// Tasks is the family's database: people, tasks, days off, each task's turn on each day and the record of what happened.
// The task is the rule. The turn keeps a copy of the rule, so changing the task does not change the past.
type Tasks struct {
	db *sql.DB
	mu sync.Mutex

	muNews sync.Mutex
	news   chan struct{} // closes when something changes on the site
}

type Person struct {
	ID    string `json:"id"`
	Name  string `json:"name"`
	Color string `json:"color"`
	Role  string `json:"role"` // child or adult
}

type HomeTask struct {
	ID      string `json:"id"`
	Who     string `json:"who"`
	Title   string `json:"title"`
	Speech  string `json:"say"`
	Time    string `json:"time"`  // empty: no set time
	Until   string `json:"until"` // after this he no longer calls
	Days    []int  `json:"days"`  // 0 is Sunday
	Date    string `json:"date"`  // just once, instead of days
	Later   string `json:"late"`  // yes: remind later; ask: only say it was not checked; no: it no longer makes sense
	Notify  bool   `json:"tell"`
	DayOff  bool   `json:"skip"`
	Wakes   bool   `json:"wake"`
	Changes string `json:"changed"`
}

type DayOff struct {
	ID     string `json:"id"`
	From   string `json:"from"`
	Return string `json:"back"`
	Name   string `json:"name"`
}

type Limits struct {
	Calls    int    `json:"calls"`
	Interval int    `json:"gap"`
	Late     int    `json:"nudges"`
	Sleeps   string `json:"sleepFrom"`
	Wakes    string `json:"sleepUntil"`
}

// Fact is one line of the record. The id comes from whoever saw it happen: sending it twice does not count twice.
type Fact struct {
	ID   string `json:"id"`
	When string `json:"at"`   // the home's local time, with offset
	Day  string `json:"date"` // the day of the turn
	Task string `json:"task"`
	Who  string `json:"who"`
	What string `json:"what"` // called, mentioned, nudged, done, undone, mute
	By   string `json:"by"`   // milo, screen, voice, site
	Note string `json:"note"`
}

type Turn struct {
	Day   string   `json:"date"`
	Task  string   `json:"task"`
	Title string   `json:"title"`
	Who   string   `json:"who"`
	Time  string   `json:"time"`
	Until string   `json:"until"`
	State string   `json:"state"` // waiting, open, done, late, missed, mute
	Calls []string `json:"calls"`
	Done  string   `json:"doneAt"`
	By    string   `json:"by"`
	Note  string   `json:"note"`
}

const (
	tolerance = 5 * time.Minute // the button stays on screen for a while after the deadline
	everyone  = "all"
)

var (
	reTime   = regexp.MustCompile(`^([01]\d|2[0-3]):[0-5]\d$`)
	reColor  = regexp.MustCompile(`^#[0-9a-f]{6}$`)
	reID     = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
	colors   = []string{"#8fb0ff", "#8be0a4", "#ffb27a", "#f3a6e0", "#ffe07a", "#d9e3e6"}
	errEmpty = errors.New("not found")
)

// invalid is a request the person can fix; the text goes to the screen.
type invalid string

func (e invalid) Error() string { return string(e) }

func OpenTasks(folder string) (*Tasks, error) {
	file := filepath.Join(folder, "tasks.db")
	// The file is created closed to the Mac's other users, and SQLite's helper files follow it.
	if a, err := os.OpenFile(file, os.O_CREATE, 0o600); err != nil {
		return nil, err
	} else {
		a.Close()
	}
	db, err := sql.Open("sqlite", "file:"+strings.ReplaceAll(file, " ", "%20")+"?_pragma=journal_mode(WAL)&_pragma=synchronous(FULL)&_pragma=busy_timeout(5000)&_txlock=immediate")
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	_, err = db.Exec(`
	CREATE TABLE IF NOT EXISTS person(id TEXT PRIMARY KEY, name TEXT NOT NULL, color TEXT NOT NULL, role TEXT NOT NULL, position INTEGER NOT NULL);
	CREATE TABLE IF NOT EXISTS task(id TEXT PRIMARY KEY, who TEXT NOT NULL, data TEXT NOT NULL, deleted TEXT NOT NULL DEFAULT '');
	CREATE TABLE IF NOT EXISTS day_off(id TEXT PRIMARY KEY, start TEXT NOT NULL, back TEXT NOT NULL, name TEXT NOT NULL);
	CREATE TABLE IF NOT EXISTS setting(key TEXT PRIMARY KEY, value TEXT NOT NULL);
	CREATE TABLE IF NOT EXISTS turn(day TEXT NOT NULL, task TEXT NOT NULL, title TEXT NOT NULL, who TEXT NOT NULL, time TEXT NOT NULL, until TEXT NOT NULL, since TEXT NOT NULL, PRIMARY KEY(day, task));
	CREATE TABLE IF NOT EXISTS fact(id TEXT PRIMARY KEY, moment TEXT NOT NULL, day TEXT NOT NULL, task TEXT NOT NULL, who TEXT NOT NULL, what TEXT NOT NULL, source TEXT NOT NULL, note TEXT NOT NULL);
	CREATE INDEX IF NOT EXISTS fact_day ON fact(day, task);
	CREATE TABLE IF NOT EXISTS session(digest TEXT PRIMARY KEY, since TEXT NOT NULL);
	INSERT OR IGNORE INTO person VALUES('all', 'Everyone', '#d9e3e6', 'adult', 1000);`)
	if err != nil {
		db.Close()
		return nil, err
	}
	return &Tasks{db: db}, nil
}

// Changed wakes the phone waiting on /wait, so it fetches the calendar now.
func (t *Tasks) Changed() {
	t.muNews.Lock()
	defer t.muNews.Unlock()
	if t.news != nil {
		close(t.news)
		t.news = nil
	}
}

func (t *Tasks) newsNotice() <-chan struct{} {
	t.muNews.Lock()
	defer t.muNews.Unlock()
	if t.news == nil {
		t.news = make(chan struct{})
	}
	return t.news
}

// Rename changes only the name: tasks and history follow the person. Repeating it does nothing.
func (t *Tasks) Rename(old, updated string) (cite int, err error) {
	ps, err := t.People()
	if err != nil {
		return 0, err
	}
	find := func(n string) int {
		return slices.IndexFunc(ps, func(p Person) bool { return p.ID != everyone && strings.EqualFold(p.Name, strings.TrimSpace(n)) })
	}
	if i := find(old); i >= 0 {
		ps[i].Name = updated
		if _, err := t.SavePerson(ps[i]); err != nil {
			return 0, err
		}
	} else if find(updated) < 0 {
		return 0, fmt.Errorf("there is nobody named %q on the site", old)
	}
	x, err := t.All()
	for _, r := range x {
		if strings.Contains(strings.ToLower(r.Title+" "+r.Speech), strings.ToLower(strings.TrimSpace(old))) {
			cite++
		}
	}
	return cite, err
}

func newID() string {
	b := make([]byte, 9)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}

func (t *Tasks) setting(key string) string {
	var v string
	t.db.QueryRow(`SELECT value FROM setting WHERE key=?`, key).Scan(&v)
	return v
}

func (t *Tasks) adjust(key, value string) error {
	_, err := t.db.Exec(`INSERT INTO setting VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value`, key, value)
	return err
}

func (t *Tasks) Limits() Limits {
	l := Limits{2, 3, 2, "20:00", "06:40"}
	json.Unmarshal([]byte(t.setting("limits")), &l)
	return l
}

func (t *Tasks) SaveLimits(l Limits) error {
	if l.Calls < 1 || l.Calls > 3 || l.Interval < 1 || l.Interval > 15 || l.Late < 0 || l.Late > 2 || !reTime.MatchString(l.Sleeps) || !reTime.MatchString(l.Wakes) || l.Sleeps == l.Wakes {
		return invalid("Check the numbers and times.")
	}
	b, _ := json.Marshal(l)
	return t.adjust("limits", string(b))
}

func (t *Tasks) People() ([]Person, error) {
	r := []Person{}
	q, err := t.db.Query(`SELECT id, name, color, role FROM person ORDER BY position, rowid`)
	if err != nil {
		return nil, err
	}
	defer q.Close()
	for q.Next() {
		var p Person
		if err := q.Scan(&p.ID, &p.Name, &p.Color, &p.Role); err != nil {
			return nil, err
		}
		r = append(r, p)
	}
	return r, q.Err()
}

func (t *Tasks) SavePerson(p Person) (Person, error) {
	p.Name = strings.Join(strings.Fields(p.Name), " ")
	if p.Name == "" || len([]rune(p.Name)) > 24 {
		return p, invalid("Write a name with up to 24 letters.")
	}
	all, err := t.People()
	if err != nil {
		return p, err
	}
	for _, x := range all {
		if x.ID != p.ID && strings.EqualFold(x.Name, p.Name) {
			return p, invalid("There is already someone with this name.")
		}
	}
	if p.Role != "child" {
		p.Role = "adult"
	}
	if p.Color == "" {
		p.Color = colors[(len(all)-1)%(len(colors)-1)]
	}
	if !reColor.MatchString(p.Color) {
		return p, invalid("Pick one of the colors.")
	}
	if p.ID == "" {
		p.ID = newID()
		_, err = t.db.Exec(`INSERT INTO person VALUES(?,?,?,?,?)`, p.ID, p.Name, p.Color, p.Role, len(all))
		return p, err
	}
	r, err := t.db.Exec(`UPDATE person SET name=?, color=?, role=? WHERE id=?`, p.Name, p.Color, p.Role, p.ID)
	return p, changed(r, err)
}

func changed(r sql.Result, err error) error {
	if err != nil {
		return err
	}
	if n, _ := r.RowsAffected(); n == 0 {
		return errEmpty
	}
	return nil
}

func (t *Tasks) DeletePerson(id string) error {
	if id == everyone {
		return invalid("Everyone can't be removed.")
	}
	var n int
	if err := t.db.QueryRow(`SELECT count(*) FROM task WHERE who=? AND deleted=''`, id).Scan(&n); err != nil {
		return err
	}
	if n > 0 {
		return invalid("Delete or move this person's tasks first.")
	}
	return changed(t.db.Exec(`DELETE FROM person WHERE id=?`, id))
}

func (t *Tasks) All() ([]HomeTask, error) {
	r := []HomeTask{}
	q, err := t.db.Query(`SELECT data FROM task WHERE deleted='' ORDER BY rowid`)
	if err != nil {
		return nil, err
	}
	defer q.Close()
	for q.Next() {
		var s string
		var x HomeTask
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

func validDate(s string) bool { _, err := time.Parse(time.DateOnly, s); return err == nil }

func (t *Tasks) check(x *HomeTask) error {
	x.Title = strings.Join(strings.Fields(x.Title), " ")
	x.Speech = strings.Join(strings.Fields(x.Speech), " ")
	var n int
	if err := t.db.QueryRow(`SELECT count(*) FROM person WHERE id=?`, x.Who).Scan(&n); err != nil {
		return err
	}
	switch {
	case n == 0:
		return invalid("Choose who it is for.")
	case x.Title == "":
		return invalid("Write what needs to be done.")
	case len([]rune(x.Title)) > 48 || len([]rune(x.Speech)) > 140:
		return invalid("This text is too long.")
	case x.Speech == "":
		return invalid("Write what Milo says.")
	case x.Date != "" && !validDate(x.Date):
		return invalid("Pick a date.")
	case x.Date == "" && len(x.Days) == 0:
		return invalid("Pick at least one day.")
	case x.Time != "" && !reTime.MatchString(x.Time):
		return invalid("Pick a time.")
	case x.Time != "" && (!reTime.MatchString(x.Until) || x.Until <= x.Time):
		return invalid("The end must be after the reminder time.")
	case x.Later != "yes" && x.Later != "ask" && x.Later != "no":
		return invalid("Choose what happens if it is not done.")
	}
	if x.Time == "" {
		x.Until, x.Wakes = "", false
	}
	if x.Date != "" {
		x.Days, x.DayOff = nil, false
	}
	slices.Sort(x.Days)
	x.Days = slices.Compact(x.Days)
	if x.Days == nil {
		x.Days = []int{}
	}
	for _, d := range x.Days {
		if d < 0 || d > 6 {
			return invalid("Pick at least one day.")
		}
	}
	return nil
}

func (t *Tasks) Store(x HomeTask, now time.Time) (HomeTask, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if err := t.check(&x); err != nil {
		return x, err
	}
	x.Changes = now.UTC().Format(time.RFC3339Nano)
	updated := x.ID == ""
	if updated {
		x.ID = newID()
	}
	b, _ := json.Marshal(x)
	var err error
	if updated {
		_, err = t.db.Exec(`INSERT INTO task(id, who, data) VALUES(?,?,?)`, x.ID, x.Who, b)
	} else {
		err = changed(t.db.Exec(`UPDATE task SET who=?, data=? WHERE id=? AND deleted=''`, x.Who, b, x.ID))
	}
	if err != nil {
		return x, err
	}
	return x, t.prepareDay(now)
}

// Deleting only hides: it can be undone, and the history stays.
func (t *Tasks) Erase(id string, now time.Time) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	if err := changed(t.db.Exec(`UPDATE task SET deleted=? WHERE id=? AND deleted=''`, now.Format(time.RFC3339), id)); err != nil {
		return err
	}
	return t.prepareDay(now)
}

func (t *Tasks) Restore(id string, now time.Time) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	if err := changed(t.db.Exec(`UPDATE task SET deleted='' WHERE id=? AND who IN (SELECT id FROM person)`, id)); err != nil {
		return err
	}
	return t.prepareDay(now)
}

func (t *Tasks) DaysOff() ([]DayOff, error) {
	r := []DayOff{}
	q, err := t.db.Query(`SELECT id, start, back, name FROM day_off ORDER BY start`)
	if err != nil {
		return nil, err
	}
	defer q.Close()
	for q.Next() {
		var f DayOff
		if err := q.Scan(&f.ID, &f.From, &f.Return, &f.Name); err != nil {
			return nil, err
		}
		r = append(r, f)
	}
	return r, q.Err()
}

func (t *Tasks) SaveDayOff(f DayOff, now time.Time) error {
	f.Name = strings.Join(strings.Fields(f.Name), " ")
	if f.Name == "" {
		f.Name = "Days off"
	}
	if !validDate(f.From) || !validDate(f.Return) || f.Return <= f.From || len([]rune(f.Name)) > 40 {
		return invalid("The return day must be after the first day off.")
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	if _, err := t.db.Exec(`INSERT INTO day_off VALUES(?,?,?,?)`, newID(), f.From, f.Return, f.Name); err != nil {
		return err
	}
	return t.prepareDay(now)
}

func (t *Tasks) DeleteDayOff(id string, now time.Time) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	if err := changed(t.db.Exec(`DELETE FROM day_off WHERE id=?`, id)); err != nil {
		return err
	}
	return t.prepareDay(now)
}

// validOn says whether the task belongs to this day.
func (x HomeTask) validOn(day time.Time, daysOff []DayOff) bool {
	d := day.Format(time.DateOnly)
	if x.Date != "" {
		return x.Date == d
	}
	if !slices.Contains(x.Days, int(day.Weekday())) {
		return false
	}
	return !x.DayOff || !slices.ContainsFunc(daysOff, func(f DayOff) bool { return d >= f.From && d < f.Return })
}

// PrepareDay writes today's turns. Yesterday's and older never change again.
func (t *Tasks) PrepareDay(now time.Time) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.prepareDay(now)
}

func (t *Tasks) prepareDay(now time.Time) error {
	all, err := t.All()
	if err != nil {
		return err
	}
	daysOff, err := t.DaysOff()
	if err != nil {
		return err
	}
	day := now.Format(time.DateOnly)
	x, err := t.db.Begin()
	if err != nil {
		return err
	}
	defer x.Rollback()
	// A turn where nothing happened still follows the rule; one that already has a record stays.
	if _, err := x.Exec(`DELETE FROM turn WHERE day=? AND NOT EXISTS (SELECT 1 FROM fact f WHERE f.day=turn.day AND f.task=turn.task)`, day); err != nil {
		return err
	}
	for _, r := range all {
		if r.validOn(now, daysOff) {
			if _, err := x.Exec(`INSERT OR IGNORE INTO turn VALUES(?,?,?,?,?,?,?)`, day, r.ID, r.Title, r.Who, r.Time, r.Until, r.Changes); err != nil {
				return err
			}
		}
	}
	return x.Commit()
}

// Record saves new facts and ignores repeated ones.
func (t *Tasks) Record(facts []Fact) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	x, err := t.db.Begin()
	if err != nil {
		return err
	}
	defer x.Rollback()
	for _, f := range facts {
		if _, err := time.Parse(time.RFC3339, f.When); err != nil || !reID.MatchString(f.ID) || !validDate(f.Day) || !reID.MatchString(f.Task) || len(f.Note) > 80 ||
			!slices.Contains([]string{"called", "mentioned", "nudged", "done", "undone", "mute"}, f.What) || !slices.Contains([]string{"milo", "screen", "voice", "site"}, f.By) {
			return invalid("bad event")
		}
		// The phone may report what it saw with a copy the Mac did not prepare that day, because it was off.
		var s string
		if x.QueryRow(`SELECT data FROM task WHERE id=?`, f.Task).Scan(&s) == nil {
			var r HomeTask
			json.Unmarshal([]byte(s), &r)
			if _, err := x.Exec(`INSERT OR IGNORE INTO turn VALUES(?,?,?,?,?,?,?)`, f.Day, r.ID, r.Title, r.Who, r.Time, r.Until, r.Changes); err != nil {
				return err
			}
		}
		if _, err := x.Exec(`INSERT OR IGNORE INTO fact VALUES(?,?,?,?,?,?,?,?)`, f.ID, f.When, f.Day, f.Task, f.Who, f.What, f.By, f.Note); err != nil {
			return err
		}
	}
	return x.Commit()
}

// Mark is the site's button.
func (t *Tasks) Mark(task, day string, done bool, now time.Time) error {
	var who string
	if err := t.db.QueryRow(`SELECT who FROM turn WHERE day=? AND task=?`, day, task).Scan(&who); errors.Is(err, sql.ErrNoRows) {
		return errEmpty
	} else if err != nil {
		return err
	}
	what := "undone"
	if done {
		what = "done"
	}
	return t.Record([]Fact{{newID(), now.Format(time.RFC3339Nano), day, task, who, what, "site", ""}})
}

// Times tells what happened since a day, joining the facts in the order they happened.
func (t *Tasks) Turns(since string, now time.Time) ([]Turn, error) {
	facts := map[string][]Fact{}
	q, err := t.db.Query(`SELECT id, moment, day, task, who, what, source, note FROM fact WHERE day>=?`, since)
	if err != nil {
		return nil, err
	}
	for q.Next() {
		var f Fact
		if err := q.Scan(&f.ID, &f.When, &f.Day, &f.Task, &f.Who, &f.What, &f.By, &f.Note); err != nil {
			q.Close()
			return nil, err
		}
		facts[f.Day+f.Task] = append(facts[f.Day+f.Task], f)
	}
	q.Close()
	if err := q.Err(); err != nil {
		return nil, err
	}
	// Before Milo fetches the tasks for the first time, a turn without a record is not his fault.
	firstOne := t.setting("milo_since")
	r := []Turn{}
	q, err = t.db.Query(`SELECT day, task, title, who, time, until, since FROM turn WHERE day>=? ORDER BY day, time=''`, since)
	if err != nil {
		return nil, err
	}
	defer q.Close()
	for q.Next() {
		var since string
		v := Turn{State: "waiting", Calls: []string{}}
		if err := q.Scan(&v.Day, &v.Task, &v.Title, &v.Who, &v.Time, &v.Until, &since); err != nil {
			return nil, err
		}
		fs := facts[v.Day+v.Task]
		slices.SortStableFunc(fs, func(a, b Fact) int { return instant(a.When).Compare(instant(b.When)) })
		join(&v, fs, now, firstOne != "" && v.Day >= firstOne && !afterTime(v, since, now.Location()))
		r = append(r, v)
	}
	return r, q.Err()
}

// afterTime: created or changed when today's time had already passed, the task only starts the next day.
func afterTime(v Turn, since string, l *time.Location) bool {
	h, err := time.ParseInLocation("2006-01-02 15:04", v.Day+" "+v.Time, l)
	return err == nil && instant(since).After(h)
}

func instant(s string) time.Time { t, _ := time.Parse(time.RFC3339, s); return t }

func join(v *Turn, fs []Fact, now time.Time, miloKnew bool) {
	end := time.Time{}
	if v.Until != "" {
		end, _ = time.ParseInLocation("2006-01-02 15:04", v.Day+" "+v.Until, now.Location())
	}
	for _, f := range fs {
		q := instant(f.When).In(now.Location())
		switch f.What {
		case "called", "mentioned", "nudged":
			v.Calls = append(v.Calls, q.Format("15:04"))
			if v.State == "waiting" || v.State == "mute" {
				v.State = "open"
			}
		case "done":
			v.State, v.Done, v.By = "done", q.Format(time.RFC3339), f.By
			if !end.IsZero() && q.After(end) {
				v.State = "late"
			}
		case "undone":
			v.State, v.Done, v.By = "waiting", "", ""
			if len(v.Calls) > 0 {
				v.State = "open"
			}
		case "mute":
			v.Note = f.Note
			if v.State == "waiting" {
				v.State = "mute"
			}
		}
	}
	ended := v.Day < now.Format(time.DateOnly) || !end.IsZero() && now.After(end.Add(tolerance))
	if ended && v.State == "open" {
		v.State = "missed"
	}
	if ended && v.State == "waiting" && miloKnew {
		// With a time, he should have called. Without one, he only speaks if he sees the person.
		v.State = "missed"
		if v.Time != "" {
			v.State = "mute"
		}
	}
}

// Backup leaves a whole file alongside, swapped in one go.
func (t *Tasks) Backup(folder string) error {
	updated := filepath.Join(folder, "tasks-backup.db.new")
	os.Remove(updated)
	if _, err := t.db.Exec(`VACUUM INTO ?`, updated); err != nil {
		return fmt.Errorf("backup of the tasks: %w", err)
	}
	os.Chmod(updated, 0o600)
	return os.Rename(updated, filepath.Join(folder, "tasks-backup.db"))
}

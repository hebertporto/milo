package main

import (
	"bufio"
	"database/sql"
	"encoding/binary"
	"fmt"
	"io"
	"os"
	"regexp"
	"strings"
	"unicode/utf8"

	_ "modernc.org/sqlite"
)

// Passage is a piece of a library article, short enough to fit several into the question to the model.
type Passage struct {
	Title string
	Text  string
	Order int
}

// Library is Simple English Wikipedia in a single file, with word search.
type Library struct{ db *sql.DB }

func OpenLibrary(filePath string) (*Library, error) {
	if _, err := os.Stat(filePath); err != nil {
		return nil, err
	}
	db, err := sql.Open("sqlite", "file:"+filePath+"?mode=ro&immutable=1")
	if err != nil {
		return nil, err
	}
	return &Library{db}, db.Ping()
}

var empty = set(`a about an and any are as at be because been but by can could did do does for from get give go goes had has have he her him his how i if in into is it its just know let lets like many make makes me more most much my of on or our please really say she should so some tell than that the their them then there these they thing things this those to too up us very was we were what whats when where which who whom whose why will with would you your milo hey world earth called mean means story facts fact explain`)

func set(s string) map[string]bool {
	m := map[string]bool{}
	for _, p := range strings.Fields(s) {
		m[p] = true
	}
	return m
}

var reWord = regexp.MustCompile(`[\p{L}\p{N}]+`)

// words returns what matters in a question, without the linking words.
func words(s string) []string {
	var r []string
	seen := map[string]bool{}
	all := reWord.FindAllString(strings.ToLower(strings.ReplaceAll(strings.ReplaceAll(s, "'s", ""), "’s", "")), -1)
	for _, p := range all {
		if !empty[p] && len(p) > 1 && !seen[p] {
			seen[p] = true
			r = append(r, p)
		}
	}
	return r
}

func quotes(ps []string, between string) string {
	q := make([]string, len(ps))
	for i, p := range ps {
		q[i] = `"` + p + `"`
	}
	return strings.Join(q, between)
}

// Search returns up to n passages for a question. The [titles] are articles the model thinks have the answer:
// the library checks that they exist. The [clues] are words that should be near the answer. Word search alone fails on simple questions, like "why is the sky blue".
func (b *Library) Search(question string, titles, clues []string, n int) ([]Passage, error) {
	var found []Passage
	seen := map[string]bool{}
	join := func(ts []Passage) {
		for _, t := range ts {
			k := fmt.Sprint(t.Title, "/", t.Order)
			if !seen[k] && len(found) < n {
				seen[k] = true
				found = append(found, t)
			}
		}
	}
	ps := words(question)
	var articles []article
	used := map[int64]bool{}
	// The model sometimes forgets the simplest subject: the words of the question can be articles too.
	for i, t := range append(append([]string{}, titles...), ps...) {
		if i >= len(titles) && len(articles) >= 3 {
			break
		}
		a, err := b.article(t)
		if err != nil {
			return nil, err
		}
		if a != nil && (i < len(titles) || a.end > a.start) && !used[a.start] {
			used[a.start] = true
			articles = append(articles, *a)
		}
	}
	// The beginning of each article says what the thing is. The first one, the most likely, gives a little more.
	for i, a := range articles {
		until := a.start
		if i == 0 {
			until = min(a.start+1, a.end)
		}
		ts, err := b.read(`select title, text, position from passages where rowid between ? and ? order by rowid`, a.start, until)
		if err != nil {
			return nil, err
		}
		join(ts)
	}
	if len(ps) == 0 {
		return found, nil
	}
	leftover := n - len(found)
	inside := append(append([]string{}, ps...), words(strings.Join(clues, " "))...)
	for i, a := range articles {
		// Half of what is left goes to the most likely article.
		quota := max(1, (leftover+1)/2)
		if i > 0 {
			quota = max(1, leftover/2/(len(articles)-1))
		}
		ts, err := b.read(`select title, text, position from passages where passages match ? and rowid between ? and ? order by bm25(passages, 0.0, 1.0, 0.0) limit ?`,
			"text : ("+quotes(inside, " OR ")+")", a.start, a.end, quota)
		if err != nil {
			return nil, err
		}
		join(ts)
	}
	for _, between := range []string{" AND ", " OR "} {
		// With the right articles in hand, a stray passage about something else only confuses the model.
		if len(found) >= n || len(articles) > 1 || (len(articles) > 0 && between == " OR ") {
			break
		}
		// The title weighs more than the text, and the start of the article more than the end.
		ts, err := b.read(`select title, text, position from passages where passages match ? order by bm25(passages, 6.0, 1.0, 0.0) + min(position, 8) * 0.25 limit ?`, quotes(ps, between), n)
		if err != nil {
			return nil, err
		}
		join(ts)
	}
	return found, nil
}

type article struct{ start, end int64 }

// article finds a title, ignoring case and plurals.
func (b *Library) article(title string) (*article, error) {
	t := strings.ToLower(strings.TrimSpace(title))
	for _, c := range []string{t, strings.TrimSuffix(t, "s"), strings.TrimSuffix(t, "es"), strings.TrimSuffix(t, "ies") + "y", t + "s"} {
		var a article
		err := b.db.QueryRow(`select first, last from articles where key = ? order by last - first desc limit 1`, c).Scan(&a.start, &a.end)
		if err == nil {
			return &a, nil
		}
		if err != sql.ErrNoRows {
			return nil, err
		}
	}
	return nil, nil
}

func (b *Library) read(sql string, args ...any) ([]Passage, error) {
	lines, err := b.db.Query(sql, args...)
	if err != nil {
		return nil, err
	}
	defer lines.Close()
	var r []Passage
	for lines.Next() {
		var t Passage
		if err := lines.Scan(&t.Title, &t.Text, &t.Order); err != nil {
			return nil, err
		}
		r = append(r, t)
	}
	return r, lines.Err()
}

const passageSize = 700

// split splits the article into passages by paragraph, joining the short ones.
func split(text string) []string {
	var r []string
	var current strings.Builder
	close := func() {
		if s := strings.TrimSpace(current.String()); s != "" {
			r = append(r, s)
		}
		current.Reset()
	}
	for _, p := range strings.Split(text, "\n") {
		p = strings.TrimSpace(p)
		if p == "" || p == "*" || strings.HasPrefix(p, "Category:") {
			continue
		}
		// From here on there are only sources and addresses.
		if p == "References" || p == "Other websites" {
			break
		}
		for len(p) > passageSize*3/2 {
			i := strings.LastIndex(p[:passageSize], ". ")
			if i < passageSize/3 {
				i = strings.LastIndex(p[:passageSize], " ")
			}
			if i < 1 {
				break
			}
			close()
			current.WriteString(p[:i+1])
			p = strings.TrimSpace(p[i+1:])
		}
		if current.Len() > 0 && current.Len()+len(p) > passageSize {
			close()
		}
		current.WriteString(p + "\n")
	}
	close()
	return r
}

// CreateLibrary reads Simple English Wikipedia in the TensorFlow Datasets TFRecord format.
func CreateLibrary(destination string, origins []string) error {
	updated := destination + ".new"
	os.Remove(updated)
	db, err := sql.Open("sqlite", "file:"+updated)
	if err != nil {
		return err
	}
	defer db.Close()
	db.SetMaxOpenConns(1)
	if _, err := db.Exec(`pragma journal_mode=off; pragma synchronous=off;
		create virtual table passages using fts5(title, text, position, tokenize='porter unicode61 remove_diacritics 2');
		create table articles(key text, first integer, last integer)`); err != nil {
		return err
	}
	tx, err := db.Begin()
	if err != nil {
		return err
	}
	by, err := tx.Prepare(`insert into passages(title, text, position) values(?,?,?)`)
	if err != nil {
		return err
	}
	art, err := tx.Prepare(`insert into articles(key, first, last) values(?,?,?)`)
	if err != nil {
		return err
	}
	articles, line := 0, int64(0)
	for _, o := range origins {
		err := readTFRecord(o, func(data []byte) error {
			c := exampleFields(data)
			title, text := c["title"], c["text"]
			if title == "" || len(text) < 60 || strings.Contains(title, "(disambiguation)") {
				return nil
			}
			ts := split(text)
			if len(ts) == 0 {
				return nil
			}
			articles++
			for i, t := range ts {
				if _, err := by.Exec(title, t, i); err != nil {
					return err
				}
			}
			_, err := art.Exec(strings.ToLower(title), line+1, line+int64(len(ts)))
			line += int64(len(ts))
			return err
		})
		if err != nil {
			return fmt.Errorf("%s: %w", o, err)
		}
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	if _, err := db.Exec(`insert into passages(passages) values('optimize'); create index by_key on articles(key); vacuum`); err != nil {
		return err
	}
	db.Close()
	fmt.Println(articles, "articles")
	return os.Rename(updated, destination)
}

func readTFRecord(filePath string, each func([]byte) error) error {
	f, err := os.Open(filePath)
	if err != nil {
		return err
	}
	defer f.Close()
	r := bufio.NewReaderSize(f, 1<<20)
	var cab [12]byte
	for {
		if _, err := io.ReadFull(r, cab[:]); err == io.EOF {
			return nil
		} else if err != nil {
			return err
		}
		n := binary.LittleEndian.Uint64(cab[:8])
		if n > 1<<28 {
			return fmt.Errorf("record of %d bytes: damaged file", n)
		}
		data := make([]byte, n+4)
		if _, err := io.ReadFull(r, data); err != nil {
			return err
		}
		if err := each(data[:n]); err != nil {
			return err
		}
	}
}

// exampleFields reads only what the library uses from a tf.train.Example: texts by name.
func exampleFields(b []byte) map[string]string {
	r := map[string]string{}
	eachField(b, func(_ int, features []byte) {
		eachField(features, func(_ int, input []byte) {
			var name, value string
			eachField(input, func(n int, v []byte) {
				if n == 1 {
					name = string(v)
				} else {
					eachField(v, func(_ int, list []byte) { eachField(list, func(_ int, t []byte) { value = string(t) }) })
				}
			})
			if utf8.ValidString(value) {
				r[name] = value
			}
		})
	})
	return r
}

func eachField(b []byte, f func(number int, value []byte)) {
	for len(b) > 0 {
		key, n := binary.Uvarint(b)
		if n <= 0 || key&7 != 2 {
			return
		}
		b = b[n:]
		sizePx, n := binary.Uvarint(b)
		if n <= 0 || sizePx > uint64(len(b)-n) {
			return
		}
		f(int(key>>3), b[n:n+int(sizePx)])
		b = b[n+int(sizePx):]
	}
}

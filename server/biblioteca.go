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

// Trecho is a piece of a library article, short enough to fit several into the question to the model.
type Trecho struct {
	Titulo string
	Texto  string
	Ordem  int
}

// Biblioteca is Simple English Wikipedia in a single file, with word search.
type Biblioteca struct{ db *sql.DB }

func AbrirBiblioteca(caminho string) (*Biblioteca, error) {
	if _, err := os.Stat(caminho); err != nil {
		return nil, err
	}
	db, err := sql.Open("sqlite", "file:"+caminho+"?mode=ro&immutable=1")
	if err != nil {
		return nil, err
	}
	return &Biblioteca{db}, db.Ping()
}

var vazias = conjunto(`a about an and any are as at be because been but by can could did do does for from get give go goes had has have he her him his how i if in into is it its just know let lets like many make makes me more most much my of on or our please really say she should so some tell than that the their them then there these they thing things this those to too up us very was we were what whats when where which who whom whose why will with would you your milo hey world earth called mean means story facts fact explain`)

func conjunto(s string) map[string]bool {
	m := map[string]bool{}
	for _, p := range strings.Fields(s) {
		m[p] = true
	}
	return m
}

var rePalavra = regexp.MustCompile(`[\p{L}\p{N}]+`)

// palavras returns what matters in a question, without the linking words.
func palavras(s string) []string {
	var r []string
	visto := map[string]bool{}
	todas := rePalavra.FindAllString(strings.ToLower(strings.ReplaceAll(strings.ReplaceAll(s, "'s", ""), "’s", "")), -1)
	for _, p := range todas {
		if !vazias[p] && len(p) > 1 && !visto[p] {
			visto[p] = true
			r = append(r, p)
		}
	}
	return r
}

func aspas(ps []string, entre string) string {
	q := make([]string, len(ps))
	for i, p := range ps {
		q[i] = `"` + p + `"`
	}
	return strings.Join(q, entre)
}

// Buscar returns up to n passages for a question. The [titulos] are articles the model thinks have the answer:
// the library checks that they exist. The [pistas] are words that should be near the answer. Word search alone fails on simple questions, like "why is the sky blue".
func (b *Biblioteca) Buscar(pergunta string, titulos, pistas []string, n int) ([]Trecho, error) {
	var achados []Trecho
	visto := map[string]bool{}
	juntar := func(ts []Trecho) {
		for _, t := range ts {
			k := fmt.Sprint(t.Titulo, "/", t.Ordem)
			if !visto[k] && len(achados) < n {
				visto[k] = true
				achados = append(achados, t)
			}
		}
	}
	ps := palavras(pergunta)
	var artigos []artigo
	usado := map[int64]bool{}
	// The model sometimes forgets the simplest subject: the words of the question can be articles too.
	for i, t := range append(append([]string{}, titulos...), ps...) {
		if i >= len(titulos) && len(artigos) >= 3 {
			break
		}
		a, err := b.artigo(t)
		if err != nil {
			return nil, err
		}
		if a != nil && (i < len(titulos) || a.fim > a.inicio) && !usado[a.inicio] {
			usado[a.inicio] = true
			artigos = append(artigos, *a)
		}
	}
	// The beginning of each article says what the thing is. The first one, the most likely, gives a little more.
	for i, a := range artigos {
		ate := a.inicio
		if i == 0 {
			ate = min(a.inicio+1, a.fim)
		}
		ts, err := b.ler(`select titulo, texto, ordem from trechos where rowid between ? and ? order by rowid`, a.inicio, ate)
		if err != nil {
			return nil, err
		}
		juntar(ts)
	}
	if len(ps) == 0 {
		return achados, nil
	}
	sobra := n - len(achados)
	dentro := append(append([]string{}, ps...), palavras(strings.Join(pistas, " "))...)
	for i, a := range artigos {
		// Half of what is left goes to the most likely article.
		cota := max(1, (sobra+1)/2)
		if i > 0 {
			cota = max(1, sobra/2/(len(artigos)-1))
		}
		ts, err := b.ler(`select titulo, texto, ordem from trechos where trechos match ? and rowid between ? and ? order by bm25(trechos, 0.0, 1.0, 0.0) limit ?`,
			"texto : ("+aspas(dentro, " OR ")+")", a.inicio, a.fim, cota)
		if err != nil {
			return nil, err
		}
		juntar(ts)
	}
	for _, entre := range []string{" AND ", " OR "} {
		// With the right articles in hand, a stray passage about something else only confuses the model.
		if len(achados) >= n || len(artigos) > 1 || (len(artigos) > 0 && entre == " OR ") {
			break
		}
		// The title weighs more than the text, and the start of the article more than the end.
		ts, err := b.ler(`select titulo, texto, ordem from trechos where trechos match ? order by bm25(trechos, 6.0, 1.0, 0.0) + min(ordem, 8) * 0.25 limit ?`, aspas(ps, entre), n)
		if err != nil {
			return nil, err
		}
		juntar(ts)
	}
	return achados, nil
}

type artigo struct{ inicio, fim int64 }

// artigo finds a title, ignoring case and plurals.
func (b *Biblioteca) artigo(titulo string) (*artigo, error) {
	t := strings.ToLower(strings.TrimSpace(titulo))
	for _, c := range []string{t, strings.TrimSuffix(t, "s"), strings.TrimSuffix(t, "es"), strings.TrimSuffix(t, "ies") + "y", t + "s"} {
		var a artigo
		err := b.db.QueryRow(`select inicio, fim from artigos where chave = ? order by fim - inicio desc limit 1`, c).Scan(&a.inicio, &a.fim)
		if err == nil {
			return &a, nil
		}
		if err != sql.ErrNoRows {
			return nil, err
		}
	}
	return nil, nil
}

func (b *Biblioteca) ler(sql string, args ...any) ([]Trecho, error) {
	linhas, err := b.db.Query(sql, args...)
	if err != nil {
		return nil, err
	}
	defer linhas.Close()
	var r []Trecho
	for linhas.Next() {
		var t Trecho
		if err := linhas.Scan(&t.Titulo, &t.Texto, &t.Ordem); err != nil {
			return nil, err
		}
		r = append(r, t)
	}
	return r, linhas.Err()
}

const tamanhoDoTrecho = 700

// partir splits the article into passages by paragraph, joining the short ones.
func partir(texto string) []string {
	var r []string
	var atual strings.Builder
	fechar := func() {
		if s := strings.TrimSpace(atual.String()); s != "" {
			r = append(r, s)
		}
		atual.Reset()
	}
	for _, p := range strings.Split(texto, "\n") {
		p = strings.TrimSpace(p)
		if p == "" || p == "*" || strings.HasPrefix(p, "Category:") {
			continue
		}
		// From here on there are only sources and addresses.
		if p == "References" || p == "Other websites" {
			break
		}
		for len(p) > tamanhoDoTrecho*3/2 {
			i := strings.LastIndex(p[:tamanhoDoTrecho], ". ")
			if i < tamanhoDoTrecho/3 {
				i = strings.LastIndex(p[:tamanhoDoTrecho], " ")
			}
			if i < 1 {
				break
			}
			fechar()
			atual.WriteString(p[:i+1])
			p = strings.TrimSpace(p[i+1:])
		}
		if atual.Len() > 0 && atual.Len()+len(p) > tamanhoDoTrecho {
			fechar()
		}
		atual.WriteString(p + "\n")
	}
	fechar()
	return r
}

// CriarBiblioteca reads Simple English Wikipedia in the TensorFlow Datasets TFRecord format.
func CriarBiblioteca(destino string, origens []string) error {
	novo := destino + ".novo"
	os.Remove(novo)
	db, err := sql.Open("sqlite", "file:"+novo)
	if err != nil {
		return err
	}
	defer db.Close()
	db.SetMaxOpenConns(1)
	if _, err := db.Exec(`pragma journal_mode=off; pragma synchronous=off;
		create virtual table trechos using fts5(titulo, texto, ordem, tokenize='porter unicode61 remove_diacritics 2');
		create table artigos(chave text, inicio integer, fim integer)`); err != nil {
		return err
	}
	tx, err := db.Begin()
	if err != nil {
		return err
	}
	por, err := tx.Prepare(`insert into trechos(titulo, texto, ordem) values(?,?,?)`)
	if err != nil {
		return err
	}
	art, err := tx.Prepare(`insert into artigos(chave, inicio, fim) values(?,?,?)`)
	if err != nil {
		return err
	}
	artigos, linha := 0, int64(0)
	for _, o := range origens {
		err := lerTFRecord(o, func(dados []byte) error {
			c := camposDoExemplo(dados)
			titulo, texto := c["title"], c["text"]
			if titulo == "" || len(texto) < 60 || strings.Contains(titulo, "(disambiguation)") {
				return nil
			}
			ts := partir(texto)
			if len(ts) == 0 {
				return nil
			}
			artigos++
			for i, t := range ts {
				if _, err := por.Exec(titulo, t, i); err != nil {
					return err
				}
			}
			_, err := art.Exec(strings.ToLower(titulo), linha+1, linha+int64(len(ts)))
			linha += int64(len(ts))
			return err
		})
		if err != nil {
			return fmt.Errorf("%s: %w", o, err)
		}
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	if _, err := db.Exec(`insert into trechos(trechos) values('optimize'); create index por_chave on artigos(chave); vacuum`); err != nil {
		return err
	}
	db.Close()
	fmt.Println(artigos, "articles")
	return os.Rename(novo, destino)
}

func lerTFRecord(caminho string, cada func([]byte) error) error {
	f, err := os.Open(caminho)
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
		dados := make([]byte, n+4)
		if _, err := io.ReadFull(r, dados); err != nil {
			return err
		}
		if err := cada(dados[:n]); err != nil {
			return err
		}
	}
}

// camposDoExemplo reads only what the library uses from a tf.train.Example: texts by name.
func camposDoExemplo(b []byte) map[string]string {
	r := map[string]string{}
	cadaCampo(b, func(_ int, features []byte) {
		cadaCampo(features, func(_ int, entrada []byte) {
			var nome, valor string
			cadaCampo(entrada, func(n int, v []byte) {
				if n == 1 {
					nome = string(v)
				} else {
					cadaCampo(v, func(_ int, lista []byte) { cadaCampo(lista, func(_ int, t []byte) { valor = string(t) }) })
				}
			})
			if utf8.ValidString(valor) {
				r[nome] = valor
			}
		})
	})
	return r
}

func cadaCampo(b []byte, f func(numero int, valor []byte)) {
	for len(b) > 0 {
		chave, n := binary.Uvarint(b)
		if n <= 0 || chave&7 != 2 {
			return
		}
		b = b[n:]
		tam, n := binary.Uvarint(b)
		if n <= 0 || tam > uint64(len(b)-n) {
			return
		}
		f(int(chave>>3), b[n:n+int(tam)])
		b = b[n+int(tam):]
	}
}

package main

import (
	"context"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io/fs"
	"log"
	"net"
	"net/http"
	"net/netip"
	"os/exec"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"time"
)

//go:embed site
var arquivosDoSite embed.FS

const (
	nomeDoSite  = "milo.local"
	biscoito    = "milo"
	pinErros    = 5
	pinEspera   = 5 * time.Minute
	diasDeVezes = 35

	esperaDoCelular = 50 * time.Second
)

// Site is the family calendar. It only serves the home network and only after the PIN.
type Site struct {
	t     *Tarefas
	agora func() time.Time
	mu    sync.Mutex
	erros int
	trava time.Time
}

func NovoSite(t *Tarefas) *Site { return &Site{t: t, agora: time.Now} }

var rePin = regexp.MustCompile(`^\d{4}$`)

func (s *Site) rotas() http.Handler {
	m := http.NewServeMux()
	raiz, _ := fs.Sub(arquivosDoSite, "site")
	arquivos := http.FileServerFS(raiz)
	m.HandleFunc("GET /", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-cache")
		arquivos.ServeHTTP(w, r)
	})
	m.HandleFunc("POST /api/pin", s.pin)
	m.HandleFunc("GET /api/state", s.dentro(s.estado))
	// The "Update Milo" button: calls the phone even without a change. The page checks the answer by the time the phone fetched it.
	m.HandleFunc("POST /api/push", s.dentro(func(w http.ResponseWriter, r *http.Request) {
		s.t.Mudou()
		s.estado(w, r)
	}))
	mudar := func(caminho string, f func(json.RawMessage) error) {
		m.HandleFunc("POST /api/"+caminho, s.dentro(func(w http.ResponseWriter, r *http.Request) {
			var corpo json.RawMessage
			if !ler(w, r, &corpo) {
				return
			}
			if err := f(corpo); err != nil {
				falha(w, err)
				return
			}
			s.t.Mudou()
			// Every change returns the new state: the page shows what was saved, not what it assumes.
			s.estado(w, r)
		}))
	}
	mudar("task", com(func(x TarefaDaCasa) error { _, err := s.t.Guardar(x, s.agora()); return err }))
	mudar("task/delete", com(func(x struct{ ID string }) error { return s.t.Apagar(x.ID, s.agora()) }))
	mudar("task/restore", com(func(x struct{ ID string }) error { return s.t.Voltar(x.ID, s.agora()) }))
	mudar("mark", com(func(x struct {
		Task, Date string
		Done       bool
	}) error {
		return s.t.Marcar(x.Task, x.Date, x.Done, s.agora())
	}))
	mudar("person", com(func(x Pessoa) error { _, err := s.t.GuardarPessoa(x); return err }))
	mudar("person/delete", com(func(x struct{ ID string }) error { return s.t.ApagarPessoa(x.ID) }))
	mudar("dayoff", com(func(x Folga) error { return s.t.GuardarFolga(x, s.agora()) }))
	mudar("dayoff/delete", com(func(x struct{ ID string }) error { return s.t.ApagarFolga(x.ID, s.agora()) }))
	mudar("rules", com(s.t.GuardarLimites))
	return s.porta(m)
}

func com[T any](f func(T) error) func(json.RawMessage) error {
	return func(b json.RawMessage) error {
		var v T
		if err := json.Unmarshal(b, &v); err != nil {
			return invalido("bad request")
		}
		return f(v)
	}
}

func falha(w http.ResponseWriter, err error) {
	var i invalido
	switch {
	case errors.As(err, &i):
		responder(w, 400, map[string]string{"error": string(i)})
	case errors.Is(err, errVazio), errors.Is(err, sql.ErrNoRows):
		responder(w, 404, map[string]string{"error": "This was already removed. Reload the page."})
	default:
		log.Print("site: ", err)
		responder(w, 500, map[string]string{"error": "The Mac Mini could not save this. Try again."})
	}
}

// deCasa accepts only local network addresses.
func deCasa(remoto string) bool {
	h, _, err := net.SplitHostPort(remoto)
	if err != nil {
		return false
	}
	a, err := netip.ParseAddr(h)
	if err != nil {
		return false
	}
	a = a.Unmap()
	return a.IsPrivate() || a.IsLoopback() || a.IsLinkLocalUnicast() || mesmaRede(a)
}

// mesmaRede covers public IPv6: at home, each device may have one, with the same prefix as the Mac.
func mesmaRede(a netip.Addr) bool {
	if !a.Is6() {
		return false
	}
	ends, _ := net.InterfaceAddrs()
	for _, e := range ends {
		if n, ok := e.(*net.IPNet); ok && n.IP.To4() == nil && n.IP.IsGlobalUnicast() {
			if ones, _ := n.Mask.Size(); ones >= 48 && ones < 128 && n.Contains(a.AsSlice()) {
				return true
			}
		}
	}
	return false
}

// nomeBom refuses any other name in the address: an outside page cannot pass itself off as the site (DNS rebinding).
func nomeBom(host string) bool {
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	host = strings.Trim(strings.ToLower(strings.TrimSuffix(host, ".")), "[]")
	if host == "localhost" || strings.HasSuffix(host, ".local") {
		return true
	}
	_, err := netip.ParseAddr(host)
	return err == nil
}

func (s *Site) porta(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		c := w.Header()
		c.Set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; font-src 'self'; img-src 'self' data:; connect-src 'self'; manifest-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'")
		c.Set("X-Content-Type-Options", "nosniff")
		c.Set("Referrer-Policy", "no-referrer")
		if !deCasa(r.RemoteAddr) || !nomeBom(r.Host) {
			responder(w, 403, map[string]string{"error": "home network only"})
			return
		}
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			// A form on another page cannot send JSON without this site's permission.
			if !strings.HasPrefix(r.Header.Get("Content-Type"), "application/json") {
				responder(w, 415, map[string]string{"error": "bad request"})
				return
			}
			if o := r.Header.Get("Origin"); o != "" && o != "http://"+r.Host {
				responder(w, 403, map[string]string{"error": "bad request"})
				return
			}
		}
		h.ServeHTTP(w, r)
	})
}

func (s *Site) dentro(f http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if k, err := r.Cookie(biscoito); err == nil {
			var n int
			if s.t.db.QueryRow(`SELECT count(*) FROM sessao WHERE resumo=?`, resumo(k.Value)).Scan(&n); n > 0 {
				f(w, r)
				return
			}
		}
		responder(w, 401, map[string]any{"pin": s.t.ajuste("pin") != ""})
	}
}

func provaDoPin(pin, sal string) (string, error) {
	b, err := pbkdf2.Key(sha256.New, pin, []byte(sal), 200_000, 32)
	return sal + ":" + hex.EncodeToString(b), err
}

// pin creates the PIN the first time and checks it afterwards. Five errors lock it for a few minutes, for everyone.
func (s *Site) pin(w http.ResponseWriter, r *http.Request) {
	var p struct{ Pin string }
	if !ler(w, r, &p) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.agora().Before(s.trava) {
		responder(w, 429, map[string]string{"error": "Too many tries. Wait 5 minutes."})
		return
	}
	if !rePin.MatchString(p.Pin) {
		responder(w, 400, map[string]string{"error": "The PIN has 4 digits."})
		return
	}
	certo := s.t.ajuste("pin")
	if certo == "" {
		novo, err := provaDoPin(p.Pin, novoID())
		if err == nil {
			err = s.t.ajustar("pin", novo)
		}
		if err != nil {
			falha(w, err)
			return
		}
	} else {
		sal, _, _ := strings.Cut(certo, ":")
		if x, err := provaDoPin(p.Pin, sal); err != nil || !iguais(x, certo) {
			if s.erros++; s.erros >= pinErros {
				s.erros, s.trava = 0, s.agora().Add(pinEspera)
			}
			responder(w, 403, map[string]string{"error": "Wrong PIN. Try again."})
			return
		}
	}
	s.erros = 0
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		falha(w, err)
		return
	}
	chave := hex.EncodeToString(b)
	if _, err := s.t.db.Exec(`INSERT INTO sessao VALUES(?,?)`, resumo(chave), s.agora().Format(time.RFC3339)); err != nil {
		falha(w, err)
		return
	}
	http.SetCookie(w, &http.Cookie{Name: biscoito, Value: chave, Path: "/", HttpOnly: true, SameSite: http.SameSiteStrictMode, MaxAge: 400 * 24 * 3600})
	s.estado(w, r)
}

func (t *Tarefas) TrocarPin() error {
	_, err := t.db.Exec(`DELETE FROM ajuste WHERE chave='pin'; DELETE FROM sessao;`)
	return err
}

func (s *Site) estado(w http.ResponseWriter, r *http.Request) {
	agora := s.agora()
	if err := s.t.PrepararDia(agora); err != nil {
		falha(w, err)
		return
	}
	e, err := s.t.agenda(agora)
	if err == nil {
		e["turns"], err = s.t.Vezes(agora.AddDate(0, 0, -diasDeVezes).Format(time.DateOnly), agora)
	}
	if err != nil {
		falha(w, err)
		return
	}
	e["milo"], e["miloHas"] = s.t.ajuste("milo_visto"), s.t.ajuste("milo_tem") == e["version"]
	responder(w, 200, e)
}

// agenda is what the site and the phone need to know what to do.
func (t *Tarefas) agenda(agora time.Time) (map[string]any, error) {
	p, err := t.Pessoas()
	if err != nil {
		return nil, err
	}
	x, err := t.Todas()
	if err != nil {
		return nil, err
	}
	f, err := t.Folgas()
	if err != nil {
		return nil, err
	}
	l := t.Limites()
	return map[string]any{"version": versaoDoCalendario(p, x, f, l), "now": agora.Format(time.RFC3339), "today": agora.Format(time.DateOnly), "time": agora.Format("15:04"), "people": p, "tasks": x, "off": f, "rules": l}, nil
}

// versaoDoCalendario changes when something the phone stores changes.
func versaoDoCalendario(partes ...any) string {
	b, _ := json.Marshal(partes)
	return resumo(string(b))[:16]
}

// Servir listens on port 80, so the address is just milo.local. macOS allows it, without a password, when the port is opened to the whole network.
func (s *Site) Servir(ctx context.Context, endereco string) error {
	for ctx.Err() == nil {
		l, err := net.Listen("tcp", endereco)
		if err != nil {
			log.Printf("site: could not open %s, trying again in 30 s: %v", endereco, err)
			select {
			case <-ctx.Done():
			case <-time.After(30 * time.Second):
			}
			continue
		}
		log.Print("family site at http://", nomeDoSite, " (", endereco, ")")
		h := &http.Server{Handler: s.rotas(), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second, WriteTimeout: 20 * time.Second, IdleTimeout: time.Minute}
		fim := context.AfterFunc(ctx, func() { h.Close() })
		err = h.Serve(l)
		fim()
		if !errors.Is(err, http.ErrServerClosed) {
			log.Print("site: ", err)
		}
	}
	return nil
}

// meuIP is the Mac's address on the home network. Nothing is sent: it only asks the system which way it would go out.
func meuIP() string {
	c, err := net.Dial("udp4", "192.0.2.1:9")
	if err != nil {
		return ""
	}
	defer c.Close()
	a := c.LocalAddr().(*net.UDPAddr).IP
	if !a.IsPrivate() {
		return ""
	}
	return a.String()
}

// anunciarSite gives the Mac the extra name milo.local and renews the announcement when its network address changes.
func anunciarSite(ctx context.Context, porta string) {
	if runtime.GOOS != "darwin" {
		return
	}
	for ctx.Err() == nil {
		ip := meuIP()
		if ip == "" {
			esperar(ctx, 10*time.Second)
			continue
		}
		c, parar := context.WithCancel(ctx)
		go func() {
			for c.Err() == nil {
				esperar(c, 15*time.Second)
				if novo := meuIP(); c.Err() == nil && novo != ip {
					log.Print("site: the Mac's network address changed")
					parar()
				}
			}
		}()
		err := exec.CommandContext(c, "/usr/bin/dns-sd", "-P", "Milo", "_http._tcp", "local", porta, nomeDoSite, ip).Run()
		trocou := c.Err() != nil
		parar()
		if ctx.Err() == nil && !trocou {
			log.Print("site: the announcement of ", nomeDoSite, " stopped, trying again: ", err)
			esperar(ctx, 10*time.Second)
		}
	}
}

func esperar(ctx context.Context, d time.Duration) {
	select {
	case <-ctx.Done():
	case <-time.After(d):
	}
}

// Cuidar prepares each day right at the start, even if nobody opens the site, and makes the backup.
func (t *Tarefas) Cuidar(ctx context.Context, pasta string) {
	copiado := ""
	for ctx.Err() == nil {
		agora := time.Now()
		if err := t.PrepararDia(agora); err != nil {
			log.Print("tasks: ", err)
		}
		if d := agora.Format(time.DateOnly); d != copiado {
			if err := t.CopiaDeSeguranca(pasta); err != nil {
				log.Print(err)
			} else {
				copiado = d
			}
		}
		esperar(ctx, 5*time.Minute)
	}
}

// ---- What Milo's phone uses, over the paired connection.

func (c *Casa) agenda(w http.ResponseWriter, r *http.Request) {
	agora := time.Now()
	e, err := c.tarefas.agenda(agora)
	if err == nil {
		// What was already done today, by any path, so the phone does not call again.
		e["turns"], err = c.tarefas.Vezes(agora.Format(time.DateOnly), agora)
	}
	if err != nil {
		falha(w, err)
		return
	}
	if c.tarefas.ajuste("milo_desde") == "" {
		c.tarefas.ajustar("milo_desde", agora.AddDate(0, 0, 1).Format(time.DateOnly))
	}
	c.tarefas.ajustar("milo_visto", agora.Format(time.RFC3339))
	c.tarefas.ajustar("milo_tem", e["version"].(string))
	responder(w, 200, e)
}

// esperar holds the phone's request until the calendar changes, so the change arrives right away. ?v= is the version it has.
func (c *Casa) esperar(w http.ResponseWriter, r *http.Request) {
	// The notice is taken before comparing: a change in between is not lost.
	novidade := c.tarefas.avisoDeNovidade()
	e, err := c.tarefas.agenda(time.Now())
	if err != nil {
		falha(w, err)
		return
	}
	if v := r.URL.Query().Get("v"); v != e["version"] {
		c.tarefas.ajustar("milo_tem", v)
		responder(w, 200, map[string]bool{"news": true})
		return
	}
	select {
	case <-novidade:
		responder(w, 200, map[string]bool{"news": true})
	case <-time.After(esperaDoCelular):
		responder(w, 200, map[string]bool{"news": false})
	case <-r.Context().Done():
	}
}

func (c *Casa) fatos(w http.ResponseWriter, r *http.Request) {
	var p struct{ Events []Fato }
	if !ler(w, r, &p) {
		return
	}
	if err := c.tarefas.Registrar(p.Events); err != nil {
		falha(w, err)
		return
	}
	responder(w, 200, map[string]any{"ok": len(p.Events)})
}

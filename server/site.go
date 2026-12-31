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
var siteFiles embed.FS

const (
	siteName  = "milo.local"
	cookie    = "milo"
	pinErrors = 5
	pinWait   = 5 * time.Minute
	turnDays  = 35

	waitForPhone = 50 * time.Second
)

// Site is the family calendar. It only serves the home network and only after the PIN.
type Site struct {
	t         *Tasks
	now       func() time.Time
	mu        sync.Mutex
	errorList int
	lock      time.Time
}

func NewSite(t *Tasks) *Site { return &Site{t: t, now: time.Now} }

var rePin = regexp.MustCompile(`^\d{4}$`)

func (s *Site) routes() http.Handler {
	m := http.NewServeMux()
	root, _ := fs.Sub(siteFiles, "site")
	files := http.FileServerFS(root)
	m.HandleFunc("GET /", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-cache")
		files.ServeHTTP(w, r)
	})
	m.HandleFunc("POST /api/pin", s.pin)
	m.HandleFunc("GET /api/state", s.inside(s.state))
	// The "Update Milo" button: calls the phone even without a change. The page checks the answer by the time the phone fetched it.
	m.HandleFunc("POST /api/push", s.inside(func(w http.ResponseWriter, r *http.Request) {
		s.t.Changed()
		s.state(w, r)
	}))
	change := func(filePath string, f func(json.RawMessage) error) {
		m.HandleFunc("POST /api/"+filePath, s.inside(func(w http.ResponseWriter, r *http.Request) {
			var body json.RawMessage
			if !read(w, r, &body) {
				return
			}
			if err := f(body); err != nil {
				failure(w, err)
				return
			}
			s.t.Changed()
			// Every change returns the new state: the page shows what was saved, not what it assumes.
			s.state(w, r)
		}))
	}
	change("task", having(func(x HomeTask) error { _, err := s.t.Store(x, s.now()); return err }))
	change("task/delete", having(func(x struct{ ID string }) error { return s.t.Erase(x.ID, s.now()) }))
	change("task/restore", having(func(x struct{ ID string }) error { return s.t.Restore(x.ID, s.now()) }))
	change("mark", having(func(x struct {
		Task, Date string
		Done       bool
	}) error {
		return s.t.Mark(x.Task, x.Date, x.Done, s.now())
	}))
	change("person", having(func(x Person) error { _, err := s.t.SavePerson(x); return err }))
	change("person/delete", having(func(x struct{ ID string }) error { return s.t.DeletePerson(x.ID) }))
	change("dayoff", having(func(x DayOff) error { return s.t.SaveDayOff(x, s.now()) }))
	change("dayoff/delete", having(func(x struct{ ID string }) error { return s.t.DeleteDayOff(x.ID, s.now()) }))
	change("rules", having(s.t.SaveLimits))
	return s.port(m)
}

func having[T any](f func(T) error) func(json.RawMessage) error {
	return func(b json.RawMessage) error {
		var v T
		if err := json.Unmarshal(b, &v); err != nil {
			return invalid("bad request")
		}
		return f(v)
	}
}

func failure(w http.ResponseWriter, err error) {
	var i invalid
	switch {
	case errors.As(err, &i):
		answer(w, 400, map[string]string{"error": string(i)})
	case errors.Is(err, errEmpty), errors.Is(err, sql.ErrNoRows):
		answer(w, 404, map[string]string{"error": "This was already removed. Reload the page."})
	default:
		log.Print("site: ", err)
		answer(w, 500, map[string]string{"error": "The Mac Mini could not save this. Try again."})
	}
}

// fromHome accepts only local network addresses.
func fromHome(remote string) bool {
	h, _, err := net.SplitHostPort(remote)
	if err != nil {
		return false
	}
	a, err := netip.ParseAddr(h)
	if err != nil {
		return false
	}
	a = a.Unmap()
	return a.IsPrivate() || a.IsLoopback() || a.IsLinkLocalUnicast() || sameNetwork(a)
}

// sameNetwork covers public IPv6: at home, each device may have one, with the same prefix as the Mac.
func sameNetwork(a netip.Addr) bool {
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

// validName refuses any other name in the address: an outside page cannot pass itself off as the site (DNS rebinding).
func validName(host string) bool {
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

func (s *Site) port(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		c := w.Header()
		c.Set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; font-src 'self'; img-src 'self' data:; connect-src 'self'; manifest-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'")
		c.Set("X-Content-Type-Options", "nosniff")
		c.Set("Referrer-Policy", "no-referrer")
		if !fromHome(r.RemoteAddr) || !validName(r.Host) {
			answer(w, 403, map[string]string{"error": "home network only"})
			return
		}
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			// A form on another page cannot send JSON without this site's permission.
			if !strings.HasPrefix(r.Header.Get("Content-Type"), "application/json") {
				answer(w, 415, map[string]string{"error": "bad request"})
				return
			}
			if o := r.Header.Get("Origin"); o != "" && o != "http://"+r.Host {
				answer(w, 403, map[string]string{"error": "bad request"})
				return
			}
		}
		h.ServeHTTP(w, r)
	})
}

func (s *Site) inside(f http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if k, err := r.Cookie(cookie); err == nil {
			var n int
			if s.t.db.QueryRow(`SELECT count(*) FROM session WHERE digest=?`, digest(k.Value)).Scan(&n); n > 0 {
				f(w, r)
				return
			}
		}
		answer(w, 401, map[string]any{"pin": s.t.setting("pin") != ""})
	}
}

func pinProof(pin, salt string) (string, error) {
	b, err := pbkdf2.Key(sha256.New, pin, []byte(salt), 200_000, 32)
	return salt + ":" + hex.EncodeToString(b), err
}

// pin creates the PIN the first time and checks it afterwards. Five errors lock it for a few minutes, for everyone.
func (s *Site) pin(w http.ResponseWriter, r *http.Request) {
	var p struct{ Pin string }
	if !read(w, r, &p) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.now().Before(s.lock) {
		answer(w, 429, map[string]string{"error": "Too many tries. Wait 5 minutes."})
		return
	}
	if !rePin.MatchString(p.Pin) {
		answer(w, 400, map[string]string{"error": "The PIN has 4 digits."})
		return
	}
	right := s.t.setting("pin")
	if right == "" {
		updated, err := pinProof(p.Pin, newID())
		if err == nil {
			err = s.t.adjust("pin", updated)
		}
		if err != nil {
			failure(w, err)
			return
		}
	} else {
		salt, _, _ := strings.Cut(right, ":")
		if x, err := pinProof(p.Pin, salt); err != nil || !equal(x, right) {
			if s.errorList++; s.errorList >= pinErrors {
				s.errorList, s.lock = 0, s.now().Add(pinWait)
			}
			answer(w, 403, map[string]string{"error": "Wrong PIN. Try again."})
			return
		}
	}
	s.errorList = 0
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		failure(w, err)
		return
	}
	key := hex.EncodeToString(b)
	if _, err := s.t.db.Exec(`INSERT INTO session VALUES(?,?)`, digest(key), s.now().Format(time.RFC3339)); err != nil {
		failure(w, err)
		return
	}
	http.SetCookie(w, &http.Cookie{Name: cookie, Value: key, Path: "/", HttpOnly: true, SameSite: http.SameSiteStrictMode, MaxAge: 400 * 24 * 3600})
	s.state(w, r)
}

func (t *Tasks) ChangePin() error {
	_, err := t.db.Exec(`DELETE FROM setting WHERE key='pin'; DELETE FROM session;`)
	return err
}

func (s *Site) state(w http.ResponseWriter, r *http.Request) {
	now := s.now()
	if err := s.t.PrepareDay(now); err != nil {
		failure(w, err)
		return
	}
	e, err := s.t.calendar(now)
	if err == nil {
		e["turns"], err = s.t.Turns(now.AddDate(0, 0, -turnDays).Format(time.DateOnly), now)
	}
	if err != nil {
		failure(w, err)
		return
	}
	e["milo"], e["miloHas"] = s.t.setting("milo_seen"), s.t.setting("milo_has") == e["version"]
	answer(w, 200, e)
}

// calendar is what the site and the phone need to know what to do.
func (t *Tasks) calendar(now time.Time) (map[string]any, error) {
	p, err := t.People()
	if err != nil {
		return nil, err
	}
	x, err := t.All()
	if err != nil {
		return nil, err
	}
	f, err := t.DaysOff()
	if err != nil {
		return nil, err
	}
	l := t.Limits()
	return map[string]any{"version": calendarVersion(p, x, f, l), "now": now.Format(time.RFC3339), "today": now.Format(time.DateOnly), "time": now.Format("15:04"), "people": p, "tasks": x, "off": f, "rules": l}, nil
}

// calendarVersion changes when something the phone stores changes.
func calendarVersion(parts ...any) string {
	b, _ := json.Marshal(parts)
	return digest(string(b))[:16]
}

// Serve listens on port 80, so the address is just milo.local. macOS allows it, without a password, when the port is opened to the whole network.
func (s *Site) Serve(ctx context.Context, address string) error {
	for ctx.Err() == nil {
		l, err := net.Listen("tcp", address)
		if err != nil {
			log.Printf("site: could not open %s, trying again in 30 s: %v", address, err)
			select {
			case <-ctx.Done():
			case <-time.After(30 * time.Second):
			}
			continue
		}
		log.Print("family site at http://", siteName, " (", address, ")")
		h := &http.Server{Handler: s.routes(), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second, WriteTimeout: 20 * time.Second, IdleTimeout: time.Minute}
		end := context.AfterFunc(ctx, func() { h.Close() })
		err = h.Serve(l)
		end()
		if !errors.Is(err, http.ErrServerClosed) {
			log.Print("site: ", err)
		}
	}
	return nil
}

// myIP is the Mac's address on the home network. Nothing is sent: it only asks the system which way it would go out.
func myIP() string {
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

// announceSite gives the Mac the extra name milo.local and renews the announcement when its network address changes.
func announceSite(ctx context.Context, port string) {
	if runtime.GOOS != "darwin" {
		return
	}
	for ctx.Err() == nil {
		ip := myIP()
		if ip == "" {
			waitFor(ctx, 10*time.Second)
			continue
		}
		c, stop := context.WithCancel(ctx)
		go func() {
			for c.Err() == nil {
				waitFor(c, 15*time.Second)
				if updated := myIP(); c.Err() == nil && updated != ip {
					log.Print("site: the Mac's network address changed")
					stop()
				}
			}
		}()
		err := exec.CommandContext(c, "/usr/bin/dns-sd", "-P", "Milo", "_http._tcp", "local", port, siteName, ip).Run()
		swapped := c.Err() != nil
		stop()
		if ctx.Err() == nil && !swapped {
			log.Print("site: the announcement of ", siteName, " stopped, trying again: ", err)
			waitFor(ctx, 10*time.Second)
		}
	}
}

func waitFor(ctx context.Context, d time.Duration) {
	select {
	case <-ctx.Done():
	case <-time.After(d):
	}
}

// Tend prepares each day right at the start, even if nobody opens the site, and makes the backup.
func (t *Tasks) Maintain(ctx context.Context, folder string) {
	copied := ""
	for ctx.Err() == nil {
		now := time.Now()
		if err := t.PrepareDay(now); err != nil {
			log.Print("tasks: ", err)
		}
		if d := now.Format(time.DateOnly); d != copied {
			if err := t.Backup(folder); err != nil {
				log.Print(err)
			} else {
				copied = d
			}
		}
		waitFor(ctx, 5*time.Minute)
	}
}

// ---- What Milo's phone uses, over the paired connection.

func (c *Home) calendar(w http.ResponseWriter, r *http.Request) {
	now := time.Now()
	e, err := c.tasks.calendar(now)
	if err == nil {
		// What was already done today, by any path, so the phone does not call again.
		e["turns"], err = c.tasks.Turns(now.Format(time.DateOnly), now)
	}
	if err != nil {
		failure(w, err)
		return
	}
	if c.tasks.setting("milo_since") == "" {
		c.tasks.adjust("milo_since", now.AddDate(0, 0, 1).Format(time.DateOnly))
	}
	c.tasks.adjust("milo_seen", now.Format(time.RFC3339))
	c.tasks.adjust("milo_has", e["version"].(string))
	answer(w, 200, e)
}

// waitFor holds the phone's request until the calendar changes, so the change arrives right away. ?v= is the version it has.
func (c *Home) waitFor(w http.ResponseWriter, r *http.Request) {
	// The notice is taken before comparing: a change in between is not lost.
	news := c.tasks.newsNotice()
	e, err := c.tasks.calendar(time.Now())
	if err != nil {
		failure(w, err)
		return
	}
	if v := r.URL.Query().Get("v"); v != e["version"] {
		c.tasks.adjust("milo_has", v)
		answer(w, 200, map[string]bool{"news": true})
		return
	}
	select {
	case <-news:
		answer(w, 200, map[string]bool{"news": true})
	case <-time.After(waitForPhone):
		answer(w, 200, map[string]bool{"news": false})
	case <-r.Context().Done():
	}
}

func (c *Home) facts(w http.ResponseWriter, r *http.Request) {
	var p struct{ Events []Fact }
	if !read(w, r, &p) {
		return
	}
	if err := c.tasks.Record(p.Events); err != nil {
		failure(w, err)
		return
	}
	answer(w, 200, map[string]any{"ok": len(p.Events)})
}

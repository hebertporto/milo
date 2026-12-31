package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"log"
	"math/big"
	"net/http"
	"os"
	"path/filepath"
	"sync"
	"time"
)

const (
	port         = 8765
	codeValidity = 10 * time.Minute
	codeErrors   = 5
	maxQuestion  = 400
)

// Home is what Milo looks for on the network: it pairs once and then only serves whoever has a key.
type Home struct {
	folder      string
	agent       *Agent
	tasks       *Tasks
	fingerprint string // of the certificate, in hexadecimal
	mu          sync.Mutex
	turn        sync.Mutex // one question at a time: the model does not go faster with two
}

type code struct {
	Code   string    `json:"code"`
	Until  time.Time `json:"until"`
	Errors int       `json:"errors"`
}

type device struct {
	Name  string    `json:"name"`
	Key   string    `json:"key"` // only the hash: the real key stays on the device
	Since time.Time `json:"since"`
}

func (c *Home) file(n string) string { return filepath.Join(c.folder, n) }

func readJSON(filePath string, v any) error {
	b, err := os.ReadFile(filePath)
	if err != nil {
		return err
	}
	return json.Unmarshal(b, v)
}

// saveJSON swaps the file in one go: if the power fails midway, the previous one stays whole.
func saveJSON(filePath string, v any) error {
	b, err := json.MarshalIndent(v, "", "  ")
	if err != nil {
		return err
	}
	if err := os.WriteFile(filePath+".new", b, 0o600); err != nil {
		return err
	}
	return os.Rename(filePath+".new", filePath)
}

// NewCode creates the code the adult types on Milo. Valid for ten minutes, once.
func NewCode(folder string) (string, error) {
	n, err := rand.Int(rand.Reader, big.NewInt(100_000_000))
	if err != nil {
		return "", err
	}
	s := fmt.Sprintf("%08d", n)
	return s, saveJSON(filepath.Join(folder, "code.json"), code{Code: s, Until: time.Now().Add(codeValidity)})
}

func proof(code, role, fingerprint string) string {
	m := hmac.New(sha256.New, []byte(code))
	m.Write([]byte(role + "|" + fingerprint))
	return hex.EncodeToString(m.Sum(nil))
}

func digest(s string) string { h := sha256.Sum256([]byte(s)); return hex.EncodeToString(h[:]) }

func equal(a, b string) bool { return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1 }

// certificate reads the home certificate, or creates one the first time. Milo stores its fingerprint when pairing.
func certificate(folder string) (tls.Certificate, string, error) {
	cp, kp := filepath.Join(folder, "certificate.pem"), filepath.Join(folder, "key.pem")
	c, err := tls.LoadX509KeyPair(cp, kp)
	if errors.Is(err, os.ErrNotExist) {
		k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return c, "", err
		}
		series, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 120))
		if err != nil {
			return c, "", err
		}
		m := &x509.Certificate{SerialNumber: series, Subject: pkix.Name{CommonName: "Milo home"}, DNSNames: []string{"milo-home"},
			NotBefore: time.Now().Add(-24 * time.Hour), NotAfter: time.Now().AddDate(20, 0, 0),
			KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
		der, err := x509.CreateCertificate(rand.Reader, m, m, &k.PublicKey, k)
		if err != nil {
			return c, "", err
		}
		kb, err := x509.MarshalPKCS8PrivateKey(k)
		if err != nil {
			return c, "", err
		}
		if err := os.WriteFile(kp, pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: kb}), 0o600); err != nil {
			return c, "", err
		}
		if err := os.WriteFile(cp, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), 0o600); err != nil {
			return c, "", err
		}
		c, err = tls.LoadX509KeyPair(cp, kp)
		if err != nil {
			return c, "", err
		}
	} else if err != nil {
		return c, "", err
	}
	h := sha256.Sum256(c.Certificate[0])
	return c, hex.EncodeToString(h[:]), nil
}

func (c *Home) routes() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("POST /pair", c.pair)
	m.HandleFunc("GET /health", c.withKey(func(w http.ResponseWriter, r *http.Request) {
		// Someone started talking to Milo: the model starts loading into memory. The routine check does not do that.
		if r.URL.Query().Get("wake") != "" {
			c.agent.warmUpInBackground()
			if c.agent.Weather != nil {
				go c.agent.Weather.Advance(context.WithoutCancel(r.Context()))
			}
		}
		answer(w, 200, map[string]any{"version": version, "model": c.agent.Choice().Model, "ready": c.agent.Ready(r.Context())})
	}))
	m.HandleFunc("POST /talk", c.withKey(c.speak))
	m.HandleFunc("POST /said", c.withKey(c.spoke))
	if c.tasks != nil {
		m.HandleFunc("GET /calendar", c.withKey(c.calendar))
		m.HandleFunc("GET /wait", c.withKey(c.waitFor))
		m.HandleFunc("POST /events", c.withKey(c.facts))
	}
	return m
}

func answer(w http.ResponseWriter, state int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(state)
	json.NewEncoder(w).Encode(v)
}

func read(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16<<10)).Decode(v); err != nil {
		answer(w, 400, map[string]string{"error": "bad request"})
		return false
	}
	return true
}

func (c *Home) pair(w http.ResponseWriter, r *http.Request) {
	var p struct{ Name, Proof string }
	if !read(w, r, &p) {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	var k code
	if readJSON(c.file("code.json"), &k) != nil || time.Now().After(k.Until) || k.Errors >= codeErrors {
		answer(w, 410, map[string]string{"error": "no code"})
		return
	}
	// The proof carries the fingerprint the device saw: anyone in the middle shows a different one.
	if !equal(p.Proof, proof(k.Code, "milo", c.fingerprint)) {
		k.Errors++
		saveJSON(c.file("code.json"), k)
		answer(w, 403, map[string]string{"error": "wrong code"})
		return
	}
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		answer(w, 500, nil)
		return
	}
	key := hex.EncodeToString(b)
	var everyone []device
	if err := readJSON(c.file("devices.json"), &everyone); err != nil && !errors.Is(err, os.ErrNotExist) {
		answer(w, 500, nil)
		return
	}
	if len(p.Name) > 40 {
		p.Name = p.Name[:40]
	}
	if err := saveJSON(c.file("devices.json"), append(everyone, device{p.Name, digest(key), time.Now()})); err != nil {
		answer(w, 500, nil)
		return
	}
	os.Remove(c.file("code.json"))
	log.Print("device paired")
	answer(w, 200, map[string]string{"token": key, "proof": proof(k.Code, "home", c.fingerprint)})
}

func (c *Home) withKey(f http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		h := r.Header.Get("Authorization")
		var everyone []device
		c.mu.Lock()
		readJSON(c.file("devices.json"), &everyone)
		c.mu.Unlock()
		if len(h) > 7 && h[:7] == "Bearer " {
			q := digest(h[7:])
			for _, a := range everyone {
				if equal(a.Key, q) {
					f(w, r)
					return
				}
			}
		}
		answer(w, 401, map[string]string{"error": "pair first"})
	}
}

// spoke receives the line that really went out, when the phone decided by a rule of its own.
func (c *Home) spoke(w http.ResponseWriter, r *http.Request) {
	var p struct{ Turn, Say string }
	if !read(w, r, &p) {
		return
	}
	c.agent.Memory.Correct(p.Turn, p.Say, time.Now())
	answer(w, 200, map[string]any{})
}

// speak receives a sentence, or what the phone did with its tools, and returns the line or another tool request.
func (c *Home) speak(w http.ResponseWriter, r *http.Request) {
	var p struct {
		Text    string
		History []Exchange
		Tools   []Tool
		Id      string
		Results []Result
		// There is an unknown face in view.
		Stranger bool
		// The sentence came over the cable, not from someone in the house.
		Test bool
		// He may have woken up by mistake, in the middle of other people's conversation.
		Unsure bool
		// The other versions of what the recognizer heard.
		Also []string
	}
	if !read(w, r, &p) {
		return
	}
	if p.Id == "" && p.Text == "" || len(p.Text) > maxQuestion || len(p.History) > 5 || len(p.Tools) > 20 || len(p.Also) > 5 {
		answer(w, 400, map[string]string{"error": "bad request"})
		return
	}
	c.agent.giveTurn()
	c.turn.Lock()
	defer c.turn.Unlock()
	c.agent.know(p.Tools)
	t := time.Now()
	var step Step
	var err error
	if p.Id != "" {
		step, err = c.agent.Resume(r.Context(), p.Id, p.Results)
	} else {
		step, err = c.agent.Listen(r.Context(), p.Text, p.History, p.Tools, time.Now(), Situation{WithStranger: p.Stranger, Test: p.Test, MaybeMistake: p.Unsure, Other: p.Also})
	}
	if err != nil {
		log.Printf("conversation failed after %.1fs: %v", time.Since(t).Seconds(), err)
		answer(w, 503, map[string]string{"error": "model unavailable"})
		return
	}
	// This log keeps neither the sentence nor the answer: they stay only in memory, with an expiry (memory.go).
	if len(step.Calls) > 0 {
		log.Printf("in %.1fs asked the phone for %d tools", time.Since(t).Seconds(), len(step.Calls))
	} else {
		log.Printf("in %.1fs answered: known=%v, %d tools %v, %s", time.Since(t).Seconds(), step.Knows, step.used, step.Sources[:min(step.used, len(step.Sources))], step.Reason)
	}
	answer(w, 200, step)
}

// Serve serves until the context ends.
func (c *Home) Serve(ctx context.Context, address string) error {
	cert, fingerprint, err := certificate(c.folder)
	if err != nil {
		return err
	}
	c.fingerprint = fingerprint
	s := &http.Server{Addr: address, Handler: c.routes(), TLSConfig: &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12},
		ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second, WriteTimeout: 90 * time.Second, IdleTimeout: time.Minute}
	go func() { <-ctx.Done(); s.Close() }()
	if err := s.ListenAndServeTLS("", ""); !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	return nil
}

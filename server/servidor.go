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
	porta          = 8765
	codigoVale     = 10 * time.Minute
	codigoErros    = 5
	perguntaMaxima = 400
)

// Casa is what Milo looks for on the network: it pairs once and then only serves whoever has a key.
type Casa struct {
	pasta   string
	agente  *Agente
	tarefas *Tarefas
	digital string // of the certificate, in hexadecimal
	mu      sync.Mutex
	vez     sync.Mutex // one question at a time: the model does not go faster with two
}

type codigo struct {
	Codigo string    `json:"codigo"`
	Ate    time.Time `json:"ate"`
	Erros  int       `json:"erros"`
}

type aparelho struct {
	Nome  string    `json:"nome"`
	Chave string    `json:"chave"` // only the hash: the real key stays on the device
	Desde time.Time `json:"desde"`
}

func (c *Casa) arquivo(n string) string { return filepath.Join(c.pasta, n) }

func lerJSON(caminho string, v any) error {
	b, err := os.ReadFile(caminho)
	if err != nil {
		return err
	}
	return json.Unmarshal(b, v)
}

// gravarJSON swaps the file in one go: if the power fails midway, the previous one stays whole.
func gravarJSON(caminho string, v any) error {
	b, err := json.MarshalIndent(v, "", "  ")
	if err != nil {
		return err
	}
	if err := os.WriteFile(caminho+".novo", b, 0o600); err != nil {
		return err
	}
	return os.Rename(caminho+".novo", caminho)
}

// NovoCodigo creates the code the adult types on Milo. Valid for ten minutes, once.
func NovoCodigo(pasta string) (string, error) {
	n, err := rand.Int(rand.Reader, big.NewInt(100_000_000))
	if err != nil {
		return "", err
	}
	s := fmt.Sprintf("%08d", n)
	return s, gravarJSON(filepath.Join(pasta, "codigo.json"), codigo{Codigo: s, Ate: time.Now().Add(codigoVale)})
}

func prova(codigo, papel, digital string) string {
	m := hmac.New(sha256.New, []byte(codigo))
	m.Write([]byte(papel + "|" + digital))
	return hex.EncodeToString(m.Sum(nil))
}

func resumo(s string) string { h := sha256.Sum256([]byte(s)); return hex.EncodeToString(h[:]) }

func iguais(a, b string) bool { return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1 }

// certificado reads the home certificate, or creates one the first time. Milo stores its fingerprint when pairing.
func certificado(pasta string) (tls.Certificate, string, error) {
	cp, kp := filepath.Join(pasta, "certificado.pem"), filepath.Join(pasta, "chave.pem")
	c, err := tls.LoadX509KeyPair(cp, kp)
	if errors.Is(err, os.ErrNotExist) {
		k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return c, "", err
		}
		serie, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 120))
		if err != nil {
			return c, "", err
		}
		m := &x509.Certificate{SerialNumber: serie, Subject: pkix.Name{CommonName: "Milo da casa"}, DNSNames: []string{"milo-da-casa"},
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

func (c *Casa) rotas() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("POST /pair", c.parear)
	m.HandleFunc("GET /health", c.comChave(func(w http.ResponseWriter, r *http.Request) {
		// Someone started talking to Milo: the model starts loading into memory. The routine check does not do that.
		if r.URL.Query().Get("wake") != "" {
			c.agente.aquecerPorTras()
			if c.agente.Tempo != nil {
				go c.agente.Tempo.Adiantar(context.WithoutCancel(r.Context()))
			}
		}
		responder(w, 200, map[string]any{"version": versao, "model": c.agente.Escolha().Modelo, "ready": c.agente.Pronto(r.Context())})
	}))
	m.HandleFunc("POST /talk", c.comChave(c.falar))
	m.HandleFunc("POST /said", c.comChave(c.falou))
	if c.tarefas != nil {
		m.HandleFunc("GET /agenda", c.comChave(c.agenda))
		m.HandleFunc("GET /wait", c.comChave(c.esperar))
		m.HandleFunc("POST /events", c.comChave(c.fatos))
	}
	return m
}

func responder(w http.ResponseWriter, estado int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(estado)
	json.NewEncoder(w).Encode(v)
}

func ler(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16<<10)).Decode(v); err != nil {
		responder(w, 400, map[string]string{"error": "bad request"})
		return false
	}
	return true
}

func (c *Casa) parear(w http.ResponseWriter, r *http.Request) {
	var p struct{ Name, Proof string }
	if !ler(w, r, &p) {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	var k codigo
	if lerJSON(c.arquivo("codigo.json"), &k) != nil || time.Now().After(k.Ate) || k.Erros >= codigoErros {
		responder(w, 410, map[string]string{"error": "no code"})
		return
	}
	// The proof carries the fingerprint the device saw: anyone in the middle shows a different one.
	if !iguais(p.Proof, prova(k.Codigo, "milo", c.digital)) {
		k.Erros++
		gravarJSON(c.arquivo("codigo.json"), k)
		responder(w, 403, map[string]string{"error": "wrong code"})
		return
	}
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		responder(w, 500, nil)
		return
	}
	chave := hex.EncodeToString(b)
	var todos []aparelho
	if err := lerJSON(c.arquivo("aparelhos.json"), &todos); err != nil && !errors.Is(err, os.ErrNotExist) {
		responder(w, 500, nil)
		return
	}
	if len(p.Name) > 40 {
		p.Name = p.Name[:40]
	}
	if err := gravarJSON(c.arquivo("aparelhos.json"), append(todos, aparelho{p.Name, resumo(chave), time.Now()})); err != nil {
		responder(w, 500, nil)
		return
	}
	os.Remove(c.arquivo("codigo.json"))
	log.Print("device paired")
	responder(w, 200, map[string]string{"token": chave, "proof": prova(k.Codigo, "casa", c.digital)})
}

func (c *Casa) comChave(f http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		h := r.Header.Get("Authorization")
		var todos []aparelho
		c.mu.Lock()
		lerJSON(c.arquivo("aparelhos.json"), &todos)
		c.mu.Unlock()
		if len(h) > 7 && h[:7] == "Bearer " {
			q := resumo(h[7:])
			for _, a := range todos {
				if iguais(a.Chave, q) {
					f(w, r)
					return
				}
			}
		}
		responder(w, 401, map[string]string{"error": "pair first"})
	}
}

// falou receives the line that really went out, when the phone decided by a rule of its own.
func (c *Casa) falou(w http.ResponseWriter, r *http.Request) {
	var p struct{ Turn, Say string }
	if !ler(w, r, &p) {
		return
	}
	c.agente.Memoria.Corrigir(p.Turn, p.Say, time.Now())
	responder(w, 200, map[string]any{})
}

// falar receives a sentence, or what the phone did with its tools, and returns the line or another tool request.
func (c *Casa) falar(w http.ResponseWriter, r *http.Request) {
	var p struct {
		Text    string
		History []Turno
		Tools   []Ferramenta
		Id      string
		Results []Resultado
		// There is an unknown face in view.
		Stranger bool
		// The sentence came over the cable, not from someone in the house.
		Test bool
		// He may have woken up by mistake, in the middle of other people's conversation.
		Unsure bool
		// The other versions of what the recognizer heard.
		Also []string
	}
	if !ler(w, r, &p) {
		return
	}
	if p.Id == "" && p.Text == "" || len(p.Text) > perguntaMaxima || len(p.History) > 5 || len(p.Tools) > 20 || len(p.Also) > 5 {
		responder(w, 400, map[string]string{"error": "bad request"})
		return
	}
	c.agente.darVez()
	c.vez.Lock()
	defer c.vez.Unlock()
	c.agente.conhecer(p.Tools)
	t := time.Now()
	var passo Passo
	var err error
	if p.Id != "" {
		passo, err = c.agente.Continuar(r.Context(), p.Id, p.Results)
	} else {
		passo, err = c.agente.Ouvir(r.Context(), p.Text, p.History, p.Tools, time.Now(), Situacao{ComEstranho: p.Stranger, Teste: p.Test, TalvezEngano: p.Unsure, Outras: p.Also})
	}
	if err != nil {
		log.Printf("conversation failed after %.1fs: %v", time.Since(t).Seconds(), err)
		responder(w, 503, map[string]string{"error": "model unavailable"})
		return
	}
	// This log keeps neither the sentence nor the answer: they stay only in memory, with an expiry (memoria.go).
	if len(passo.Chamar) > 0 {
		log.Printf("in %.1fs asked the phone for %d tools", time.Since(t).Seconds(), len(passo.Chamar))
	} else {
		log.Printf("in %.1fs answered: known=%v, %d tools %v, %s", time.Since(t).Seconds(), passo.Sabe, passo.usadas, passo.Fontes[:min(passo.usadas, len(passo.Fontes))], passo.Motivo)
	}
	responder(w, 200, passo)
}

// Servir serves until the context ends.
func (c *Casa) Servir(ctx context.Context, endereco string) error {
	cert, digital, err := certificado(c.pasta)
	if err != nil {
		return err
	}
	c.digital = digital
	s := &http.Server{Addr: endereco, Handler: c.rotas(), TLSConfig: &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12},
		ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second, WriteTimeout: 90 * time.Second, IdleTimeout: time.Minute}
	go func() { <-ctx.Done(); s.Close() }()
	if err := s.ListenAndServeTLS("", ""); !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	return nil
}

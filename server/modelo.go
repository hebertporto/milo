package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

// Escolha is the model in use. It lives in modelo.json and applies from the next sentence: switching needs no reinstall or restart.
type Escolha struct {
	Modelo string `json:"modelo"`
	// Minutes the model stays in memory with nobody talking. Longer answers faster and leaves less memory for the rest of the Mac.
	Minutos int `json:"minutos"`
}

var escolhaPadrao = Escolha{Modelo: "gemma4:e4b", Minutos: 30}

func lerEscolha(pasta string) Escolha {
	e := escolhaPadrao
	if lerJSON(filepath.Join(pasta, "modelo.json"), &e) != nil || e.conferir() != nil {
		return escolhaPadrao
	}
	return e
}

// conferir refuses models Ollama runs in the cloud: the family's sentences do not leave home without an explicit decision.
func (e Escolha) conferir() error {
	if strings.HasSuffix(e.Modelo, "cloud") {
		return errors.New("this model runs on the internet, and the home's sentences would leave here")
	}
	if e.Modelo == "" || e.Minutos < 1 || e.Minutos > 24*60 {
		return errors.New("name an Ollama model and, optionally, 1 to 1440 minutes")
	}
	return nil
}

func (e Escolha) guardar(pasta string) error {
	if err := e.conferir(); err != nil {
		return err
	}
	return gravarJSON(filepath.Join(pasta, "modelo.json"), e)
}

// conversar is the only path to the model and notes whether it answered.
func (c *Cerebro) conversar(ctx context.Context, recados []recado, ferramentas []Ferramenta, formato json.RawMessage, limite int, temperatura float64) (*recado, error) {
	var r *recado
	var err error
	// The model sometimes writes a malformed tool call, and Ollama returns an error. Another try, slightly different, fixes it.
	for vez := range 3 {
		r, err = c.pedir(ctx, recados, ferramentas, formato, limite, temperatura+0.2*float64(vez))
		if !errors.Is(err, errConfuso) || ctx.Err() != nil {
			break
		}
		log.Printf("malformed call, attempt %d: %v", vez+1, err)
	}
	// Someone giving up midway, or a malformed request, does not prove the model is down.
	if ctx.Err() == nil {
		c.falhou.Store(err != nil && !errors.Is(err, errConfuso))
	}
	return r, err
}

// errConfuso: the model answered, but wrote something Ollama could not read.
var errConfuso = errors.New("the model wrote a malformed request")

var reMalformado = regexp.MustCompile(`(?i)pars|prefix|tool.?call|unexpected|invalid character|unmarshal`)

// Pronto says whether the model can answer now: Ollama is up, has the chosen model, and the last conversation with it worked.
// It does not load the model into memory, so it can be asked all the time. After a failure, it retries in the background.
func (c *Cerebro) Pronto(ctx context.Context) bool {
	ctx, fim := context.WithTimeout(ctx, 4*time.Second)
	defer fim()
	corpo, _ := json.Marshal(map[string]string{"model": c.Escolha().Modelo})
	req, err := http.NewRequestWithContext(ctx, "POST", c.Ollama+"/api/show", bytes.NewReader(corpo))
	if err != nil {
		return false
	}
	resp, err := cliente.Do(req)
	if err != nil {
		return false
	}
	resp.Body.Close()
	if resp.StatusCode != 200 {
		return false
	}
	if c.falhou.Load() {
		c.aquecerPorTras()
		return false
	}
	return true
}

// errOcupado: another warm-up attempt is already running.
var errOcupado = errors.New("already warming up")

// aquecerUmaVez does not pile up requests: one at a time, and a real question interrupts it.
func (c *Cerebro) aquecerUmaVez(ctx context.Context) error {
	if !c.aquecendo.CompareAndSwap(false, true) {
		return errOcupado
	}
	defer c.aquecendo.Store(false)
	ctx, fim := context.WithTimeout(ctx, 2*time.Minute)
	defer fim()
	c.muPreparo.Lock()
	c.desistir = fim
	c.muPreparo.Unlock()
	if err := c.aquecer(ctx); err != nil {
		return err
	}
	return ctx.Err()
}

func (c *Cerebro) aquecerPorTras() {
	go func() {
		if err := c.aquecerUmaVez(context.Background()); err != nil && !errors.Is(err, errOcupado) && !errors.Is(err, context.Canceled) {
			log.Print("warning: ", err)
		}
	}()
}

// aquecerAoSubir insists until it works. When the Mac restarts, Milo usually opens before Ollama.
func (c *Cerebro) aquecerAoSubir(ctx context.Context, espera, maior time.Duration) {
	for avisado := ""; ; {
		err := c.aquecerUmaVez(ctx)
		if err == nil {
			log.Print("model ready: ", c.Escolha().Modelo)
			return
		}
		if ctx.Err() != nil {
			return
		}
		// The same failure on every attempt does not flood the log.
		if err.Error() != avisado && !errors.Is(err, errOcupado) && !errors.Is(err, context.Canceled) {
			avisado = err.Error()
			log.Print("warning, trying again until it works: ", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(espera):
		}
		espera = min(2*espera, maior)
	}
}

// darVez interrupts the warm-up: whoever speaks now does not wait for it.
func (c *Cerebro) darVez() {
	c.muPreparo.Lock()
	defer c.muPreparo.Unlock()
	if c.desistir != nil {
		c.desistir()
	}
}

// pedir talks to Ollama. To use another service in its place, change this function and Pronto.
func (c *Cerebro) pedir(ctx context.Context, recados []recado, ferramentas []Ferramenta, formato json.RawMessage, limite int, temperatura float64) (*recado, error) {
	e := c.Escolha()
	pedido := map[string]any{"model": e.Modelo, "stream": false, "think": false, "keep_alive": fmt.Sprint(e.Minutos, "m"), "messages": recados,
		"options": map[string]any{"temperature": temperatura, "num_predict": limite, "num_ctx": contexto}}
	if formato != nil {
		pedido["format"] = formato
	}
	if len(ferramentas) > 0 {
		type funcao struct {
			Nome      string          `json:"name"`
			Descricao string          `json:"description"`
			Entrada   json.RawMessage `json:"parameters"`
		}
		var fs []map[string]any
		for _, f := range ferramentas {
			fs = append(fs, map[string]any{"type": "function", "function": funcao{f.Nome, f.Descricao, f.Entrada}})
		}
		pedido["tools"] = fs
	}
	corpo, err := json.Marshal(pedido)
	if err != nil {
		return nil, err
	}
	req, err := http.NewRequestWithContext(ctx, "POST", c.Ollama+"/api/chat", bytes.NewReader(corpo))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := cliente.Do(req)
	if err != nil {
		return nil, fmt.Errorf("Ollama did not answer: %w", err)
	}
	defer resp.Body.Close()
	var r struct {
		Error    string        `json:"error"`
		Message  recado        `json:"message"`
		Carregar time.Duration `json:"load_duration"`
		Ler      time.Duration `json:"prompt_eval_duration"`
		Escrever time.Duration `json:"eval_duration"`
		Lidos    int           `json:"prompt_eval_count"`
		Escritos int           `json:"eval_count"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&r); err != nil {
		return nil, err
	}
	if r.Error != "" {
		if reMalformado.MatchString(r.Error) {
			return nil, fmt.Errorf("%w: %s", errConfuso, r.Error)
		}
		return nil, errors.New("Ollama: " + r.Error)
	}
	if r.Lidos > 0 {
		// Only times and sizes, to know later where an answer was slow.
		log.Printf("model: load %.1fs, read %d in %.1fs, write %d in %.1fs", r.Carregar.Seconds(), r.Lidos, r.Ler.Seconds(), r.Escritos, r.Escrever.Seconds())
	}
	return &r.Message, nil
}

const contexto = 4096

var cliente = &http.Client{Timeout: 3 * time.Minute}

// aquecer loads the model into memory and reads ahead what every conversation repeats.
func (c *Cerebro) aquecer(ctx context.Context) error {
	if _, err := c.conversar(ctx, []recado{}, nil, nil, 1, 0); err != nil || c.preparar == nil {
		return err
	}
	return c.preparar(ctx)
}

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

// Choice is the model in use. It lives in model.json and applies from the next sentence: switching needs no reinstall or restart.
type Choice struct {
	Model string `json:"model"`
	// Minutes the model stays in memory with nobody talking. Longer answers faster and leaves less memory for the rest of the Mac.
	Minutes int `json:"minutes"`
}

var defaultChoice = Choice{Model: "gemma4:e4b", Minutes: 30}

func readChoice(folder string) Choice {
	e := defaultChoice
	if readJSON(filepath.Join(folder, "model.json"), &e) != nil || e.check() != nil {
		return defaultChoice
	}
	return e
}

// check refuses models Ollama runs in the cloud: the family's sentences do not leave home without an explicit decision.
func (e Choice) check() error {
	if strings.HasSuffix(e.Model, "cloud") {
		return errors.New("this model runs on the internet, and the home's sentences would leave here")
	}
	if e.Model == "" || e.Minutes < 1 || e.Minutes > 24*60 {
		return errors.New("name an Ollama model and, optionally, 1 to 1440 minutes")
	}
	return nil
}

func (e Choice) store(folder string) error {
	if err := e.check(); err != nil {
		return err
	}
	return saveJSON(filepath.Join(folder, "model.json"), e)
}

// converse is the only path to the model and notes whether it answered.
func (c *Brain) converse(ctx context.Context, messages []message, tools []Tool, format json.RawMessage, limit int, temperature float64) (*message, error) {
	var r *message
	var err error
	// The model sometimes writes a malformed tool call, and Ollama returns an error. Another try, slightly different, fixes it.
	for turn := range 3 {
		r, err = c.send(ctx, messages, tools, format, limit, temperature+0.2*float64(turn))
		if !errors.Is(err, errConfused) || ctx.Err() != nil {
			break
		}
		log.Printf("malformed call, attempt %d: %v", turn+1, err)
	}
	// Someone giving up midway, or a malformed request, does not prove the model is down.
	if ctx.Err() == nil {
		c.failed.Store(err != nil && !errors.Is(err, errConfused))
	}
	return r, err
}

// errConfused: the model answered, but wrote something Ollama could not read.
var errConfused = errors.New("the model wrote a malformed request")

var reMalformed = regexp.MustCompile(`(?i)pars|prefix|tool.?call|unexpected|invalid character|unmarshal`)

// Ready says whether the model can answer now: Ollama is up, has the chosen model, and the last conversation with it worked.
// It does not load the model into memory, so it can be asked all the time. After a failure, it retries in the contextTokens.
func (c *Brain) Ready(ctx context.Context) bool {
	ctx, end := context.WithTimeout(ctx, 4*time.Second)
	defer end()
	body, _ := json.Marshal(map[string]string{"model": c.Choice().Model})
	req, err := http.NewRequestWithContext(ctx, "POST", c.Ollama+"/api/show", bytes.NewReader(body))
	if err != nil {
		return false
	}
	resp, err := client.Do(req)
	if err != nil {
		return false
	}
	resp.Body.Close()
	if resp.StatusCode != 200 {
		return false
	}
	if c.failed.Load() {
		c.warmUpInBackground()
		return false
	}
	return true
}

// errBusy: another warm-up attempt is already running.
var errBusy = errors.New("already warming up")

// warmUpOnce does not pile up requests: one at a time, and a real question interrupts it.
func (c *Brain) warmUpOnce(ctx context.Context) error {
	if !c.warming.CompareAndSwap(false, true) {
		return errBusy
	}
	defer c.warming.Store(false)
	ctx, end := context.WithTimeout(ctx, 2*time.Minute)
	defer end()
	c.muPreparation.Lock()
	c.giveUp = end
	c.muPreparation.Unlock()
	if err := c.warmUp(ctx); err != nil {
		return err
	}
	return ctx.Err()
}

func (c *Brain) warmUpInBackground() {
	go func() {
		if err := c.warmUpOnce(context.Background()); err != nil && !errors.Is(err, errBusy) && !errors.Is(err, context.Canceled) {
			log.Print("warning: ", err)
		}
	}()
}

// warmUpAtStart insists until it works. When the Mac restarts, Milo usually opens before Ollama.
func (c *Brain) warmUpAtStart(ctx context.Context, waiting, largest time.Duration) {
	for notified := ""; ; {
		err := c.warmUpOnce(ctx)
		if err == nil {
			log.Print("model ready: ", c.Choice().Model)
			return
		}
		if ctx.Err() != nil {
			return
		}
		// The same failure on every attempt does not flood the log.
		if err.Error() != notified && !errors.Is(err, errBusy) && !errors.Is(err, context.Canceled) {
			notified = err.Error()
			log.Print("warning, trying again until it works: ", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(waiting):
		}
		waiting = min(2*waiting, largest)
	}
}

// giveTurn interrupts the warm-up: whoever speaks now does not wait for it.
func (c *Brain) giveTurn() {
	c.muPreparation.Lock()
	defer c.muPreparation.Unlock()
	if c.giveUp != nil {
		c.giveUp()
	}
}

// send talks to Ollama. To use another service in its place, change this function and Ready.
func (c *Brain) send(ctx context.Context, messages []message, tools []Tool, format json.RawMessage, limit int, temperature float64) (*message, error) {
	e := c.Choice()
	request := map[string]any{"model": e.Model, "stream": false, "think": false, "keep_alive": fmt.Sprint(e.Minutes, "m"), "messages": messages,
		"options": map[string]any{"temperature": temperature, "num_predict": limit, "num_ctx": contextTokens}}
	if format != nil {
		request["format"] = format
	}
	if len(tools) > 0 {
		type fn struct {
			Name        string          `json:"name"`
			Description string          `json:"description"`
			Input       json.RawMessage `json:"parameters"`
		}
		var fs []map[string]any
		for _, f := range tools {
			fs = append(fs, map[string]any{"type": "function", "function": fn{f.Name, f.Description, f.Input}})
		}
		request["tools"] = fs
	}
	body, err := json.Marshal(request)
	if err != nil {
		return nil, err
	}
	req, err := http.NewRequestWithContext(ctx, "POST", c.Ollama+"/api/chat", bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("Ollama did not answer: %w", err)
	}
	defer resp.Body.Close()
	var r struct {
		Error     string        `json:"error"`
		Message   message       `json:"message"`
		Load      time.Duration `json:"load_duration"`
		ReadTime  time.Duration `json:"prompt_eval_duration"`
		Write     time.Duration `json:"eval_duration"`
		ReadCount int           `json:"prompt_eval_count"`
		Written   int           `json:"eval_count"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&r); err != nil {
		return nil, err
	}
	if r.Error != "" {
		if reMalformed.MatchString(r.Error) {
			return nil, fmt.Errorf("%w: %s", errConfused, r.Error)
		}
		return nil, errors.New("Ollama: " + r.Error)
	}
	if r.ReadCount > 0 {
		// Only times and sizes, to know later where an answer was slow.
		log.Printf("model: load %.1fs, read %d in %.1fs, write %d in %.1fs", r.Load.Seconds(), r.ReadCount, r.ReadTime.Seconds(), r.Written, r.Write.Seconds())
	}
	return &r.Message, nil
}

const contextTokens = 4096

var client = &http.Client{Timeout: 3 * time.Minute}

// warmUp loads the model into memory and reads ahead what every conversation repeats.
func (c *Brain) warmUp(ctx context.Context) error {
	if _, err := c.converse(ctx, []message{}, nil, nil, 1, 0); err != nil || c.prepare == nil {
		return err
	}
	return c.prepare(ctx)
}

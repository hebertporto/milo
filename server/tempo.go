package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/url"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"
)

// Lugar is where the home is, rounded to about ten kilometers: enough for the forecast without pointing to the house.
type Lugar struct {
	Nome string  `json:"nome"`
	Lat  float64 `json:"lat"`
	Lon  float64 `json:"lon"`
}

// Tempo asks Open-Meteo for the forecast, which needs no account or key. Only the rounded place leaves the home: never the question.
type Tempo struct {
	pasta    string
	previsao string
	cidades  string
	hoje     func() time.Time
	mu       sync.Mutex
	guardada *previsao
	quando   time.Time
	onde     Lugar
}

func NovoTempo(pasta string) *Tempo {
	return &Tempo{pasta: pasta, previsao: "https://api.open-meteo.com/v1/forecast", cidades: "https://geocoding-api.open-meteo.com/v1/search", hoje: time.Now}
}

type previsao struct {
	Current struct {
		Temp     *float64 `json:"temperature_2m"`
		Sensacao *float64 `json:"apparent_temperature"`
		Codigo   *int     `json:"weather_code"`
	} `json:"current"`
	Daily struct {
		Dia    []string   `json:"time"`
		Codigo []*int     `json:"weather_code"`
		Max    []*float64 `json:"temperature_2m_max"`
		Min    []*float64 `json:"temperature_2m_min"`
		Chance []*float64 `json:"precipitation_probability_max"`
	} `json:"daily"`
}

const (
	semLugar   = "I don't know which city we live in yet. Let's ask a grown-up to tell the home computer!"
	semTempo   = "I can't check the weather right now. Let's look out the window!"
	outroLugar = "I only know the weather here at home."
	diaLonge   = "I can only tell the weather for the next few days."
)

const diasDaSemana = `monday|tuesday|wednesday|thursday|friday|saturday|sunday`

var reDiaDaSemana = regexp.MustCompile(`(?i)\b(` + diasDaSemana + `)\b`)

// Contar is the forecast as a tool: one day's numbers, for the model to answer what was asked.
func (t *Tempo) Contar(ctx context.Context, dia, outro string) Resultado {
	var l Lugar
	if lerJSON(filepath.Join(t.pasta, "lugar.json"), &l) != nil {
		return Resultado{Texto: semLugar, Pronto: true}
	}
	if o := strings.ToLower(outro); o != "" && o != "home" && !strings.Contains(strings.ToLower(l.Nome), strings.Split(o, ",")[0]) {
		return Resultado{Texto: outroLugar, Pronto: true}
	}
	p, err := t.buscar(ctx, l)
	if err != nil {
		return Resultado{Texto: semTempo, Pronto: true}
	}
	dias := []string{dia}
	if dia == "weekend" {
		dias = []string{"saturday", "sunday"}
	}
	var falas []string
	for _, d := range dias {
		if f, err := p.falar(t.diaPedido(d, p)); err == nil {
			falas = append(falas, f)
		}
	}
	if len(falas) == 0 {
		return Resultado{Texto: diaLonge, Pronto: true}
	}
	return Resultado{Texto: strings.Join(falas, " "), Sabe: true}
}

// diaPedido returns 0 for today, 1 for tomorrow... The forecast's first day is today, in the home's time.
func (t *Tempo) diaPedido(pergunta string, p *previsao) int {
	s := strings.ToLower(pergunta)
	alvo := ""
	if strings.Contains(s, "yesterday") || strings.Contains(s, "last night") {
		return -1
	} else if strings.Contains(s, "tomorrow") {
		return 1
	} else if m := reDiaDaSemana.FindString(s); m != "" {
		alvo = m
	} else if strings.Contains(s, "weekend") {
		alvo = "saturday"
	}
	for i, d := range p.Daily.Dia {
		if q, err := time.Parse("2006-01-02", d); alvo != "" && err == nil && strings.ToLower(q.Weekday().String()) == alvo {
			return i
		}
	}
	return 0
}

func (p *previsao) falar(dia int) (string, error) {
	d := p.Daily
	if dia < 0 || dia >= len(d.Dia) || dia >= len(d.Codigo) || dia >= len(d.Max) || dia >= len(d.Min) || d.Codigo[dia] == nil || d.Max[dia] == nil || d.Min[dia] == nil {
		return "", errors.New("day outside the forecast")
	}
	max, min := *d.Max[dia], *d.Min[dia]
	var b strings.Builder
	if dia == 0 && p.Current.Temp != nil && p.Current.Codigo != nil {
		fmt.Fprintf(&b, "Right now it's %s and %s.", graus(*p.Current.Temp), ceu(*p.Current.Codigo, true))
		if s := p.Current.Sensacao; s != nil && math.Abs(*s-*p.Current.Temp) >= 4 {
			fmt.Fprintf(&b, " It feels like %s.", numero(*s))
		}
		fmt.Fprintf(&b, " Today's high is %s and the low is %s.", numero(max), numero(min))
	} else {
		nome := "Today"
		if dia == 1 {
			nome = "Tomorrow"
		} else if q, err := time.Parse("2006-01-02", d.Dia[dia]); dia > 1 && err == nil {
			nome = q.Weekday().String()
		}
		fmt.Fprintf(&b, "%s looks %s, with a high of %s and a low of %s.", nome, ceu(*d.Codigo[dia], false), numero(max), numero(min))
	}
	if dia < len(d.Chance) && d.Chance[dia] != nil && *d.Chance[dia] >= 30 {
		fmt.Fprintf(&b, " There's %s %.0f percent chance of %s.", artigoDe(*d.Chance[dia]), *d.Chance[dia], cai(*d.Codigo[dia], max))
	}
	return b.String(), nil
}

func numero(g float64) string {
	n := int(math.Round(g))
	if n < 0 {
		return fmt.Sprint("minus ", -n)
	}
	return fmt.Sprint(n)
}

// artigoDe: "a 70 percent", but "an 80 percent".
func artigoDe(n float64) string {
	if s := fmt.Sprintf("%.0f", n); s[0] == '8' || s == "11" || s == "18" {
		return "an"
	}
	return "a"
}

func graus(g float64) string {
	if n := int(math.Round(g)); n == 1 || n == -1 {
		return numero(g) + " degree"
	}
	return numero(g) + " degrees"
}

// ceu puts the WMO code into words: how it is now, or how the day looks.
func ceu(c int, agora bool) string {
	um := func(a, b string) string {
		if agora {
			return a
		}
		return b
	}
	switch {
	case c == 0:
		return "clear"
	case c == 1:
		return "mostly clear"
	case c == 2:
		return "partly cloudy"
	case c == 45 || c == 48:
		return "foggy"
	case c == 56 || c == 57 || c == 66 || c == 67:
		return um("there's freezing rain", "icy, with freezing rain")
	case c >= 51 && c <= 55:
		return um("drizzling", "drizzly")
	case c >= 61 && c <= 65 || c >= 80 && c <= 82:
		return um("raining", "rainy")
	case c >= 71 && c <= 77 || c == 85 || c == 86:
		return um("snowing", "snowy")
	case c >= 95:
		return "stormy"
	}
	return "cloudy"
}

func cai(c int, max float64) string {
	switch {
	case c >= 71 && c <= 77 || c == 85 || c == 86:
		return "snow"
	case c >= 51:
		return "rain"
	case max <= 2:
		return "rain or snow"
	}
	return "rain"
}

// no redirects: the place only goes to the chosen service.
var clienteDoTempo = &http.Client{Timeout: 8 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

func pegar(ctx context.Context, endereco string, q url.Values, v any) error {
	r, err := http.NewRequestWithContext(ctx, "GET", endereco+"?"+q.Encode(), nil)
	if err != nil {
		return err
	}
	r.Header.Set("User-Agent", "Milo")
	resp, err := clienteDoTempo.Do(r)
	if err != nil {
		// Go's error carries the whole address, with the place: it does not go into the log.
		return errors.New("the service did not answer")
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return fmt.Errorf("the service answered %d", resp.StatusCode)
	}
	return json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(v)
}

// Adiantar fetches the forecast before anyone asks, if the stored one has expired.
func (t *Tempo) Adiantar(ctx context.Context) {
	var l Lugar
	if lerJSON(filepath.Join(t.pasta, "lugar.json"), &l) == nil {
		t.buscar(ctx, l)
	}
}

func (t *Tempo) buscar(ctx context.Context, l Lugar) (*previsao, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.guardada != nil && t.onde == l && t.hoje().Sub(t.quando) < 20*time.Minute && t.hoje().Day() == t.quando.Day() {
		return t.guardada, nil
	}
	var p previsao
	if err := pegar(ctx, t.previsao, url.Values{
		"latitude": {fmt.Sprintf("%.1f", l.Lat)}, "longitude": {fmt.Sprintf("%.1f", l.Lon)}, "timezone": {"auto"}, "forecast_days": {"7"},
		"current": {"temperature_2m,apparent_temperature,weather_code"},
		"daily":   {"weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"},
	}, &p); err != nil {
		return nil, err
	}
	if len(p.Daily.Dia) == 0 {
		return nil, errors.New("the service answered with nothing")
	}
	t.guardada, t.quando, t.onde = &p, t.hoje(), l
	return &p, nil
}

// Morar finds the city and stores the rounded place.
func (t *Tempo) Morar(ctx context.Context, cidade string) (Lugar, error) {
	var r struct {
		Results []struct {
			Name, Country, Admin1 string
			Latitude, Longitude   float64
		}
	}
	if err := pegar(ctx, t.cidades, url.Values{"name": {cidade}, "count": {"1"}, "language": {"en"}}, &r); err != nil {
		return Lugar{}, err
	}
	if len(r.Results) == 0 {
		return Lugar{}, fmt.Errorf("could not find %q; try with the province, as in \"Halifax, Nova Scotia\"", cidade)
	}
	c := r.Results[0]
	l := Lugar{Nome: strings.Join([]string{c.Name, c.Admin1, c.Country}, ", "), Lat: math.Round(c.Latitude*10) / 10, Lon: math.Round(c.Longitude*10) / 10}
	return l, gravarJSON(filepath.Join(t.pasta, "lugar.json"), l)
}

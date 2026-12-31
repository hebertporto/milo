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

// Place is where the home is, rounded to about ten kilometers: enough for the forecast without pointing to the house.
type Place struct {
	Name string  `json:"name"`
	Lat  float64 `json:"lat"`
	Lon  float64 `json:"lon"`
}

// Weather asks Open-Meteo for the forecast, which needs no account or key. Only the rounded place leaves the home: never the question.
type Weather struct {
	folder   string
	forecast string
	cities   string
	today    func() time.Time
	mu       sync.Mutex
	stored   *forecast
	moment   time.Time
	where    Place
}

func NewWeather(folder string) *Weather {
	return &Weather{folder: folder, forecast: "https://api.open-meteo.com/v1/forecast", cities: "https://geocoding-api.open-meteo.com/v1/search", today: time.Now}
}

type forecast struct {
	Current struct {
		Temp      *float64 `json:"temperature_2m"`
		FeelsLike *float64 `json:"apparent_temperature"`
		Code      *int     `json:"weather_code"`
	} `json:"current"`
	Daily struct {
		Day    []string   `json:"time"`
		Code   []*int     `json:"weather_code"`
		Max    []*float64 `json:"temperature_2m_max"`
		Min    []*float64 `json:"temperature_2m_min"`
		Chance []*float64 `json:"precipitation_probability_max"`
	} `json:"daily"`
}

const (
	noPlace    = "I don't know which city we live in yet. Let's ask a grown-up to tell the home computer!"
	noWeather  = "I can't check the weather right now. Let's look out the window!"
	otherPlace = "I only know the weather here at home."
	farDay     = "I can only tell the weather for the next few days."
)

const weekDays = `monday|tuesday|wednesday|thursday|friday|saturday|sunday`

var reWeekDay = regexp.MustCompile(`(?i)\b(` + weekDays + `)\b`)

// Count is the forecast as a tool: one day's numbers, for the model to answer what was asked.
func (t *Weather) Tell(ctx context.Context, day, other string) Result {
	var l Place
	if readJSON(filepath.Join(t.folder, "place.json"), &l) != nil {
		return Result{Text: noPlace, Ready: true}
	}
	if o := strings.ToLower(other); o != "" && o != "home" && !strings.Contains(strings.ToLower(l.Name), strings.Split(o, ",")[0]) {
		return Result{Text: otherPlace, Ready: true}
	}
	p, err := t.search(ctx, l)
	if err != nil {
		return Result{Text: noWeather, Ready: true}
	}
	days := []string{day}
	if day == "weekend" {
		days = []string{"saturday", "sunday"}
	}
	var speeches []string
	for _, d := range days {
		if f, err := p.speak(t.requestedDay(d, p)); err == nil {
			speeches = append(speeches, f)
		}
	}
	if len(speeches) == 0 {
		return Result{Text: farDay, Ready: true}
	}
	return Result{Text: strings.Join(speeches, " "), Knows: true}
}

// requestedDay returns 0 for today, 1 for tomorrow... The forecast's first day is today, in the home's time.
func (t *Weather) requestedDay(question string, p *forecast) int {
	s := strings.ToLower(question)
	target := ""
	if strings.Contains(s, "yesterday") || strings.Contains(s, "last night") {
		return -1
	} else if strings.Contains(s, "tomorrow") {
		return 1
	} else if m := reWeekDay.FindString(s); m != "" {
		target = m
	} else if strings.Contains(s, "weekend") {
		target = "saturday"
	}
	for i, d := range p.Daily.Day {
		if q, err := time.Parse("2006-01-02", d); target != "" && err == nil && strings.ToLower(q.Weekday().String()) == target {
			return i
		}
	}
	return 0
}

func (p *forecast) speak(day int) (string, error) {
	d := p.Daily
	if day < 0 || day >= len(d.Day) || day >= len(d.Code) || day >= len(d.Max) || day >= len(d.Min) || d.Code[day] == nil || d.Max[day] == nil || d.Min[day] == nil {
		return "", errors.New("day outside the forecast")
	}
	max, min := *d.Max[day], *d.Min[day]
	var b strings.Builder
	if day == 0 && p.Current.Temp != nil && p.Current.Code != nil {
		fmt.Fprintf(&b, "Right now it's %s and %s.", degrees(*p.Current.Temp), sky(*p.Current.Code, true))
		if s := p.Current.FeelsLike; s != nil && math.Abs(*s-*p.Current.Temp) >= 4 {
			fmt.Fprintf(&b, " It feels like %s.", number(*s))
		}
		fmt.Fprintf(&b, " Today's high is %s and the low is %s.", number(max), number(min))
	} else {
		name := "Today"
		if day == 1 {
			name = "Tomorrow"
		} else if q, err := time.Parse("2006-01-02", d.Day[day]); day > 1 && err == nil {
			name = q.Weekday().String()
		}
		fmt.Fprintf(&b, "%s looks %s, with a high of %s and a low of %s.", name, sky(*d.Code[day], false), number(max), number(min))
	}
	if day < len(d.Chance) && d.Chance[day] != nil && *d.Chance[day] >= 30 {
		fmt.Fprintf(&b, " There's %s %.0f percent chance of %s.", articleOf(*d.Chance[day]), *d.Chance[day], falls(*d.Code[day], max))
	}
	return b.String(), nil
}

func number(g float64) string {
	n := int(math.Round(g))
	if n < 0 {
		return fmt.Sprint("minus ", -n)
	}
	return fmt.Sprint(n)
}

// articleOf: "a 70 percent", but "an 80 percent".
func articleOf(n float64) string {
	if s := fmt.Sprintf("%.0f", n); s[0] == '8' || s == "11" || s == "18" {
		return "an"
	}
	return "a"
}

func degrees(g float64) string {
	if n := int(math.Round(g)); n == 1 || n == -1 {
		return number(g) + " degree"
	}
	return number(g) + " degrees"
}

// sky puts the WMO code into words: how it is now, or how the day looks.
func sky(c int, now bool) string {
	one := func(a, b string) string {
		if now {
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
		return one("there's freezing rain", "icy, with freezing rain")
	case c >= 51 && c <= 55:
		return one("drizzling", "drizzly")
	case c >= 61 && c <= 65 || c >= 80 && c <= 82:
		return one("raining", "rainy")
	case c >= 71 && c <= 77 || c == 85 || c == 86:
		return one("snowing", "snowy")
	case c >= 95:
		return "stormy"
	}
	return "cloudy"
}

func falls(c int, max float64) string {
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
var weatherClient = &http.Client{Timeout: 8 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

func catch(ctx context.Context, address string, q url.Values, v any) error {
	r, err := http.NewRequestWithContext(ctx, "GET", address+"?"+q.Encode(), nil)
	if err != nil {
		return err
	}
	r.Header.Set("User-Agent", "Milo")
	resp, err := weatherClient.Do(r)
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

// Advance fetches the forecast before anyone asks, if the stored one has expired.
func (t *Weather) Advance(ctx context.Context) {
	var l Place
	if readJSON(filepath.Join(t.folder, "place.json"), &l) == nil {
		t.search(ctx, l)
	}
}

func (t *Weather) search(ctx context.Context, l Place) (*forecast, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.stored != nil && t.where == l && t.today().Sub(t.moment) < 20*time.Minute && t.today().Day() == t.moment.Day() {
		return t.stored, nil
	}
	var p forecast
	if err := catch(ctx, t.forecast, url.Values{
		"latitude": {fmt.Sprintf("%.1f", l.Lat)}, "longitude": {fmt.Sprintf("%.1f", l.Lon)}, "timezone": {"auto"}, "forecast_days": {"7"},
		"current": {"temperature_2m,apparent_temperature,weather_code"},
		"daily":   {"weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"},
	}, &p); err != nil {
		return nil, err
	}
	if len(p.Daily.Day) == 0 {
		return nil, errors.New("the service answered with nothing")
	}
	t.stored, t.moment, t.where = &p, t.today(), l
	return &p, nil
}

// SetPlace finds the city and stores the rounded place.
func (t *Weather) SetPlace(ctx context.Context, city string) (Place, error) {
	var r struct {
		Results []struct {
			Name, Country, Admin1 string
			Latitude, Longitude   float64
		}
	}
	if err := catch(ctx, t.cities, url.Values{"name": {city}, "count": {"1"}, "language": {"en"}}, &r); err != nil {
		return Place{}, err
	}
	if len(r.Results) == 0 {
		return Place{}, fmt.Errorf("could not find %q; try with the province, as in \"Halifax, Nova Scotia\"", city)
	}
	c := r.Results[0]
	l := Place{Name: strings.Join([]string{c.Name, c.Admin1, c.Country}, ", "), Lat: math.Round(c.Latitude*10) / 10, Lon: math.Round(c.Longitude*10) / 10}
	return l, saveJSON(filepath.Join(t.folder, "place.json"), l)
}

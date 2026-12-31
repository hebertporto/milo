package main

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

const previsaoDeTeste = `{"timezone":"America/Toronto","current":{"time":"2026-12-28T15:15","interval":900,"temperature_2m":-3.4,"apparent_temperature":-9.1,"weather_code":3},
"daily":{"time":["2026-12-28","2026-12-29","2026-12-30","2026-12-31","2027-01-01","2027-01-02","2027-01-03"],"weather_code":[73,3,61,0,2,45,95],
"temperature_2m_max":[-1.2,0.6,4.8,2.0,1.0,3.0,5.0],"temperature_2m_min":[-8.0,-5.5,1.2,-4.0,-6.0,-2.0,0.0],"precipitation_probability_max":[80,10,65,0,null,5,40]}}`

func TestTempo(t *testing.T) {
	var pedidos []string
	estado, corpo := 200, previsaoDeTeste
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		pedidos = append(pedidos, r.URL.RawQuery)
		if r.URL.Path == "/cidades" {
			w.Write([]byte(`{"results":[{"name":"Halifax","admin1":"Nova Scotia","country":"Canada","latitude":42.98339,"longitude":-81.23304}]}`))
			return
		}
		w.WriteHeader(estado)
		w.Write([]byte(corpo))
	}))
	defer s.Close()
	hora := time.Date(2026, 12, 28, 15, 0, 0, 0, time.UTC)
	c := NovoTempo(t.TempDir())
	c.previsao, c.cidades, c.hoje = s.URL, s.URL+"/cidades", func() time.Time { return hora }
	if r := c.Contar(t.Context(), "today", ""); r.Texto != semLugar || len(pedidos) != 0 {
		t.Fatal(r)
	}
	if l, err := c.Morar(t.Context(), "Halifax, Nova Scotia"); err != nil || l != (Lugar{"Halifax, Nova Scotia, Canada", 43, -81.2}) {
		t.Fatal(l, err)
	}
	pedidos = nil
	for _, p := range [][3]string{
		{"today", "", "Right now it's minus 3 degrees and cloudy. It feels like minus 9. Today's high is minus 1 and the low is minus 8. There's an 80 percent chance of snow."},
		{"tomorrow", "", "Tomorrow looks cloudy, with a high of 1 and a low of minus 6."},
		{"wednesday", "", "Wednesday looks rainy, with a high of 5 and a low of 1. There's a 65 percent chance of rain."},
		{"today", "Halifax, Nova Scotia", "Right now it's minus 3 degrees and cloudy. It feels like minus 9. Today's high is minus 1 and the low is minus 8. There's an 80 percent chance of snow."},
		{"today", "Brazil", outroLugar},
		{"yesterday", "", diaLonge},
		{"weekend", "", "Saturday looks foggy, with a high of 3 and a low of minus 2. Sunday looks stormy, with a high of 5 and a low of 0. There's a 40 percent chance of rain."},
	} {
		if r := c.Contar(t.Context(), p[0], p[1]); r.Texto != p[2] {
			t.Errorf("%s: %+v", p[0], r)
		}
	}
	if len(pedidos) != 1 || !strings.Contains(pedidos[0], "latitude=43.0&longitude=-81.2") {
		t.Error(pedidos)
	}
	hora = hora.Add(21 * time.Minute)
	estado = 500
	if r := c.Contar(t.Context(), "today", ""); r.Texto != semTempo || r.Sabe {
		t.Error(r)
	}
	estado, corpo = 200, `{}`
	if r := c.Contar(t.Context(), "today", ""); r.Sabe {
		t.Error(r)
	}
}

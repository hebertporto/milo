package main

import (
	"testing"
	"time"
)

func TestFamiliaInventada(t *testing.T) {
	x, err := AbrirTarefas(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	agora := time.Date(2027, 1, 12, 20, 0, 0, 0, time.Local)
	if err := inventarFamilia(x, agora); err != nil {
		t.Fatal(err)
	}
	p, _ := x.Pessoas()
	v, err := x.Vezes(agora.AddDate(0, 0, -20).Format(time.DateOnly), agora)
	if err != nil || len(p) != 5 || len(v) < 40 {
		t.Fatal(len(p), len(v), err)
	}
	como := map[string]int{}
	for _, y := range v {
		como[y.Situacao]++
	}
	if como["done"] < 20 || como["missed"] == 0 || como["late"] == 0 {
		t.Fatal(como)
	}
}

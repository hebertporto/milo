package main

import (
	"fmt"
	"log"
	"net/http"
	"os"
	"time"
)

// demonstrar opens the family site with a made-up family, in a temporary folder that is erased at the end. It is the real site and
// the real database: only the people, the tasks and the last two weeks are invented.
func demonstrar(resto []string) error {
	endereco := "127.0.0.1:8080"
	if len(resto) > 0 {
		endereco = resto[0]
	}
	pasta, err := os.MkdirTemp("", "milo-demo-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(pasta)
	t, err := AbrirTarefas(pasta)
	if err != nil {
		return err
	}
	if err := inventarFamilia(t, time.Now()); err != nil {
		return err
	}
	fmt.Println("Milo's family site, with a made-up family: http://" + endereco)
	fmt.Println("Choose any 4-digit PIN. Nothing is kept after you stop it with Ctrl+C.")
	s := &http.Server{Addr: endereco, Handler: NovoSite(t).rotas(), ReadHeaderTimeout: 5 * time.Second}
	log.SetFlags(0)
	return s.ListenAndServe()
}

// inventarFamilia fills an empty database with a family that does not exist.
func inventarFamilia(t *Tarefas, agora time.Time) error {
	quem := map[string]string{"": todos}
	for _, p := range []Pessoa{{Nome: "Leo", Papel: "child"}, {Nome: "Mia", Papel: "child"}, {Nome: "Alex"}, {Nome: "Sam"}} {
		p, err := t.GuardarPessoa(p)
		if err != nil {
			return err
		}
		quem[p.Nome] = p.ID
	}
	escola, todoDia := []int{1, 2, 3, 4, 5}, []int{0, 1, 2, 3, 4, 5, 6}
	tarefas := []TarefaDaCasa{
		{Quem: "Leo", Titulo: "Breakfast", Hora: "07:00", Ate: "07:30", Dias: escola, Depois: "yes", Folga: true},
		{Quem: "Mia", Titulo: "Feed the fish", Hora: "07:15", Ate: "07:45", Dias: todoDia, Depois: "yes"},
		{Quem: "Leo", Titulo: "Brush your teeth", Hora: "07:30", Ate: "07:45", Dias: escola, Depois: "yes", Folga: true},
		{Quem: "Mia", Titulo: "Lunch box in the backpack", Hora: "07:40", Ate: "08:00", Dias: escola, Depois: "no", Folga: true},
		{Quem: "Alex", Titulo: "Take the recycling out", Hora: "19:00", Ate: "20:00", Dias: []int{2}, Depois: "yes"},
		{Quem: "Leo", Titulo: "Piano practice", Hora: "16:30", Ate: "17:30", Dias: []int{1, 4}, Depois: "yes", Folga: true},
		{Quem: "Sam", Titulo: "Water the plants", Hora: "17:30", Ate: "18:30", Dias: []int{1, 3, 5}, Depois: "yes"},
		{Quem: "", Titulo: "Check the shopping list", Hora: "18:30", Ate: "19:30", Dias: []int{5}, Depois: "yes"},
	}
	for d := 14; d >= 0; d-- {
		dia := agora.AddDate(0, 0, -d)
		for i := range tarefas {
			if d == 14 {
				x := tarefas[i]
				x.Quem, x.Fala = quem[x.Quem], "it's time: "+minusculas(x.Titulo)+"."
				x, err := t.Guardar(x, dia)
				if err != nil {
					return err
				}
				tarefas[i] = x
			}
			x := tarefas[i]
			hora, _ := time.ParseInLocation("2006-01-02 15:04", dia.Format(time.DateOnly)+" "+x.Hora, agora.Location())
			if !x.valeEm(dia, nil) || hora.Add(4*time.Minute).After(agora) {
				continue
			}
			fato := func(depois time.Duration, oque, por string) Fato {
				return Fato{novoID(), hora.Add(depois).Format(time.RFC3339), dia.Format(time.DateOnly), x.ID, x.Quem, oque, por, ""}
			}
			fs := []Fato{fato(0, "called", "milo")}
			switch n := (d*7 + i*5) % 11; {
			case n == 0: // left undone
			case n == 1 && d > 0:
				fs = append(fs, fato(2*time.Hour, "done", "voice"))
			default:
				fs = append(fs, fato(time.Duration(1+n%3)*time.Minute, "done", []string{"screen", "voice"}[n%2]))
			}
			if err := t.Registrar(fs); err != nil {
				return err
			}
		}
	}
	return nil
}

func minusculas(s string) string {
	if s == "" {
		return s
	}
	return string(s[0]|0x20) + s[1:]
}

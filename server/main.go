// Milo's brain at home: a single program, for the Mac mini, with a local model that interprets what was said, chooses tools and answers.
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"log"
	"net"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"syscall"
	"time"
)

const versao = "1.0.0"

const ajuda = `Milo home ` + versao + `

  milo demo [ADDRESS]          opens the family site with a made-up family (default 127.0.0.1:8080); needs no Mac, phone or model
  milo serve                   answers Milo on the home network
  milo pair                    shows the code to type on Milo
  milo place "City, Province"  says where the home is, for the weather forecast
  milo model NAME [MINUTES]    switches the Ollama model and how long it stays in memory when idle
  milo conversations [HOURS]   shows what was asked, done and answered (default: 24 hours; keeps 7 days)
  milo forget [tests]          erases the conversation memory, or only the questions sent over the cable
  milo test NUMBER...          marks conversations as tests, by the number in brackets: kept in the log, out of the family's memory
  milo people NAME...          puts the family on the site; children with :child, as in "Ana:child"
  milo rename OLD NEW          fixes a name on the site; tasks and history follow the person
  milo pin reset               forgets the site's PIN; the next one to open it chooses another
  milo ask "..."               asks a question right here, to try it out
  milo library [FILES...]      builds the library from Simple English Wikipedia; without files, downloads them (about 285 MB)

Options, before the command:
`

// comandos translates the English commands into the names used in the code. The Portuguese ones, from before 1.0, still work.
var comandos = map[string]string{
	"serve": "servir", "pair": "parear", "place": "lugar", "model": "modelo", "conversations": "conversas", "forget": "esquecer", "test": "teste",
	"people": "pessoas", "rename": "renomear", "ask": "pergunte", "library": "biblioteca", "reset": "apagar", "tests": "testes",
}

func emPortugues(s string) string {
	if p, ok := comandos[s]; ok {
		return p
	}
	return s
}

// pastaPadrao is where everything is kept. An installation from before 1.0 stays where it is.
func pastaPadrao() string {
	casa, _ := os.UserHomeDir()
	antiga := filepath.Join(casa, "Milo da casa")
	if _, err := os.Stat(antiga); err == nil {
		return antiga
	}
	return filepath.Join(casa, "Milo home")
}

func main() {
	log.SetFlags(log.LstdFlags)
	var pasta, endereco, site string
	flag.StringVar(&pasta, "data", pastaPadrao(), "where the library, the tasks and the keys are kept")
	flag.StringVar(&pasta, "pasta", pastaPadrao(), "old name of -data")
	ollama := flag.String("ollama", "http://127.0.0.1:11434", "Ollama's address")
	flag.StringVar(&endereco, "listen", ":"+strconv.Itoa(porta), "where to answer Milo")
	flag.StringVar(&endereco, "endereco", ":"+strconv.Itoa(porta), "old name of -listen")
	flag.StringVar(&site, "site", ":80", "where to serve the family site")
	flag.Usage = func() { fmt.Fprint(os.Stderr, ajuda); flag.PrintDefaults() }
	flag.Parse()
	if flag.NArg() == 0 {
		flag.Usage()
		os.Exit(2)
	}
	if err := rodar(pasta, *ollama, endereco, site, emPortugues(flag.Arg(0)), flag.Args()[1:]); err != nil {
		fmt.Fprintln(os.Stderr, "Error:", err)
		os.Exit(1)
	}
}

func rodar(pasta, ollama, endereco, enderecoDoSite, comando string, resto []string) error {
	if comando == "demo" {
		return demonstrar(resto)
	}
	if err := os.MkdirAll(pasta, 0o700); err != nil {
		return err
	}
	arquivo := filepath.Join(pasta, "biblioteca.db")
	tempo := NovoTempo(pasta)
	// To rehearse without internet: another address in place of the forecast service.
	if e := os.Getenv("CASA_PREVISAO"); e != "" {
		tempo.previsao, tempo.cidades = e, e
	}
	switch comando {
	case "lugar":
		if len(resto) == 0 {
			return errors.New(`say the city, as in: milo place "Halifax, Nova Scotia"`)
		}
		l, err := tempo.Morar(context.Background(), strings.Join(resto, " "))
		if err == nil {
			fmt.Println("The forecast will be for:", l.Nome)
		}
		return err
	case "modelo":
		e := lerEscolha(pasta)
		if len(resto) > 0 {
			e.Modelo = resto[0]
		}
		if len(resto) > 1 {
			if e.Minutos, _ = strconv.Atoi(resto[1]); e.Minutos == 0 {
				return e.conferir()
			}
		}
		if err := e.guardar(pasta); err != nil {
			return err
		}
		fmt.Printf("Model: %s, in memory for %d idle minutes.\n", e.Modelo, e.Minutos)
		return nil
	case "conversas":
		horas := 24
		if len(resto) > 0 {
			horas, _ = strconv.Atoi(resto[0])
		}
		NovaMemoria(pasta).Mostrar(horas, time.Now())
		return nil
	case "teste":
		n, err := NovaMemoria(pasta).MarcarTeste(resto, time.Now())
		if err != nil {
			return err
		}
		fmt.Printf("%d conversations marked as tests.\n", n)
		return nil
	case "esquecer":
		if len(resto) > 0 {
			if emPortugues(resto[0]) != "testes" {
				return errors.New("use: milo forget, or milo forget tests")
			}
			n, err := NovaMemoria(pasta).ApagarTestes(time.Now())
			if err != nil {
				return err
			}
			fmt.Printf("%d test questions erased. The family's memory stays.\n", n)
			return nil
		}
		if err := NovaMemoria(pasta).Apagar(); err != nil {
			return err
		}
		fmt.Println("Done: Milo no longer remembers the conversations. Reminders and lists stay on the phone.")
		return nil
	case "pessoas":
		t, err := AbrirTarefas(pasta)
		if err != nil {
			return err
		}
		tem, err := t.Pessoas()
		if err != nil {
			return err
		}
		for _, n := range resto {
			nome, papel, _ := strings.Cut(n, ":")
			if slices.ContainsFunc(tem, func(p Pessoa) bool { return strings.EqualFold(p.Nome, strings.TrimSpace(nome)) }) {
				continue
			}
			if _, err := t.GuardarPessoa(Pessoa{Nome: nome, Papel: papel}); err != nil {
				return err
			}
		}
		tem, err = t.Pessoas()
		fmt.Printf("%d people on the site, not counting \"Everyone\".\n", len(tem)-1)
		return err
	case "renomear":
		if len(resto) != 2 {
			return errors.New(`use: milo rename "Old name" "New name"`)
		}
		t, err := AbrirTarefas(pasta)
		if err != nil {
			return err
		}
		n, err := t.Renomear(resto[0], resto[1])
		if err == nil {
			fmt.Printf("On the site, the name is now %s. Tasks whose text still mentions the old name: %d.\n", resto[1], n)
		}
		return err
	case "pin":
		if len(resto) != 1 || emPortugues(resto[0]) != "apagar" {
			return errors.New("use: milo pin reset")
		}
		t, err := AbrirTarefas(pasta)
		if err != nil {
			return err
		}
		if err = t.TrocarPin(); err == nil {
			fmt.Println("PIN erased. Open http://" + nomeDoSite + " and choose another.")
		}
		return err
	case "biblioteca":
		if len(resto) == 0 {
			var err error
			if resto, err = baixarWikipedia(pasta); err != nil {
				return err
			}
			defer func() {
				for _, f := range resto {
					os.Remove(f)
				}
			}()
		}
		return CriarBiblioteca(arquivo, resto)
	case "parear":
		k, err := NovoCodigo(pasta)
		if err == nil {
			fmt.Printf("On Milo, open Settings > Home computer and type: %s %s\nValid for 10 minutes.\n", k[:4], k[4:])
		}
		return err
	}
	b, err := AbrirBiblioteca(arquivo)
	if err != nil {
		return fmt.Errorf("no library at %s (run: milo library): %w", arquivo, err)
	}
	a := &Agente{Cerebro: &Cerebro{Ollama: ollama, Escolha: func() Escolha { return lerEscolha(pasta) }, Biblioteca: b, Tempo: tempo}}
	ctx, parar := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer parar()
	switch comando {
	case "pergunte":
		for _, q := range resto {
			t := time.Now()
			r, err := a.Falar(ctx, q, nil, nil, time.Now())
			if err != nil {
				return err
			}
			fmt.Printf("%4.1fs  %s\n       %s\n       known: %v (%s) %v\n", time.Since(t).Seconds(), q, r.Fala, r.Sabe, r.Motivo, r.Fontes)
		}
		return nil
	case "servir":
		a.Memoria = NovaMemoria(pasta)
		a.guarda = filepath.Join(pasta, "ferramentas-do-celular.json")
		a.preparar = a.Preparar
		go a.Memoria.Limpar(ctx)
		go anunciar(ctx, endereco)
		t, err := AbrirTarefas(pasta)
		if err != nil {
			return fmt.Errorf("could not open the tasks: %w", err)
		}
		go t.Cuidar(ctx, pasta)
		go NovoSite(t).Servir(ctx, enderecoDoSite)
		if _, p, err := net.SplitHostPort(enderecoDoSite); err == nil {
			go anunciarSite(ctx, p)
		}
		// Loads the model now, so the first question of the day does not wait.
		go a.aquecerAoSubir(ctx, 3*time.Second, time.Minute)
		log.Print("answering Milo at ", endereco)
		return (&Casa{pasta: pasta, agente: a, tarefas: t}).Servir(ctx, endereco)
	}
	flag.Usage()
	return fmt.Errorf("unknown command: %s", comando)
}

// anunciar puts the home computer in the network's device list, with the program macOS already ships.
func anunciar(ctx context.Context, endereco string) {
	if runtime.GOOS != "darwin" {
		return
	}
	_, p, err := net.SplitHostPort(endereco)
	if err != nil {
		log.Print(err)
		return
	}
	for ctx.Err() == nil {
		if err := exec.CommandContext(ctx, "/usr/bin/dns-sd", "-R", "Milo da casa", "_milo-casa._tcp", "local", p).Run(); ctx.Err() == nil {
			log.Print("the network announcement stopped, trying again: ", err)
			time.Sleep(10 * time.Second)
		}
	}
}

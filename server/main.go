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

const version = "1.0.0"

const help = `Milo home ` + version + `

  milo demo [ADDRESS]          opens the family site with a made-up family (default 127.0.0.1:8080); needs no Mac, phone or model
  milo serve                   answers Milo on the home network
  milo pair                    shows the code to type on Milo
  milo place "City, Province"  says where the home is, for the weather forecast
  milo model NAME [MINUTES]    switches the Ollama model and how long it stays in memory when idle
  milo conversations [HOURS]   shows what was asked, done and answered (default: 24 hours; keeps 7 days)
  milo forget [tests]          erases the conversation memory, or only the questions sent over the cable
  milo test NUMBER...          marks conversations as tests, by the number in brackets: kept in the log, out of the family's memory
  milo people NAME...          puts the family on the site; children with :child, as in "Mia:child"
  milo rename OLD NEW          fixes a name on the site; tasks and history follow the person
  milo pin reset               forgets the site's PIN; the next one to open it chooses another
  milo ask "..."               asks a question right here, to try it out
  milo library [FILES...]      builds the library from Simple English Wikipedia; without files, downloads them (about 285 MB)

Options, before the command:
`

// defaultFolder is where everything is kept.
func defaultFolder() string {
	home, _ := os.UserHomeDir()
	return filepath.Join(home, "Milo home")
}

func main() {
	log.SetFlags(log.LstdFlags)
	var folder, address, site string
	flag.StringVar(&folder, "data", defaultFolder(), "where the library, the tasks and the keys are kept")
	ollama := flag.String("ollama", "http://127.0.0.1:11434", "Ollama's address")
	flag.StringVar(&address, "listen", ":"+strconv.Itoa(port), "where to answer Milo")
	flag.StringVar(&site, "site", ":80", "where to serve the family site")
	flag.Usage = func() { fmt.Fprint(os.Stderr, help); flag.PrintDefaults() }
	flag.Parse()
	if flag.NArg() == 0 {
		flag.Usage()
		os.Exit(2)
	}
	if err := run(folder, *ollama, address, site, flag.Arg(0), flag.Args()[1:]); err != nil {
		fmt.Fprintln(os.Stderr, "Error:", err)
		os.Exit(1)
	}
}

func run(folder, ollama, address, siteAddress, command string, rest []string) error {
	if command == "demo" {
		return runDemo(rest)
	}
	if err := os.MkdirAll(folder, 0o700); err != nil {
		return err
	}
	file := filepath.Join(folder, "library.db")
	weather := NewWeather(folder)
	// To rehearse without internet: another address in place of the forecast service.
	if e := os.Getenv("MILO_FORECAST"); e != "" {
		weather.forecast, weather.cities = e, e
	}
	switch command {
	case "place":
		if len(rest) == 0 {
			return errors.New(`say the city, as in: milo place "Halifax, Nova Scotia"`)
		}
		l, err := weather.SetPlace(context.Background(), strings.Join(rest, " "))
		if err == nil {
			fmt.Println("The forecast will be for:", l.Name)
		}
		return err
	case "model":
		e := readChoice(folder)
		if len(rest) > 0 {
			e.Model = rest[0]
		}
		if len(rest) > 1 {
			if e.Minutes, _ = strconv.Atoi(rest[1]); e.Minutes == 0 {
				return e.check()
			}
		}
		if err := e.store(folder); err != nil {
			return err
		}
		fmt.Printf("Model: %s, in memory for %d idle minutes.\n", e.Model, e.Minutes)
		return nil
	case "conversations":
		hours := 24
		if len(rest) > 0 {
			hours, _ = strconv.Atoi(rest[0])
		}
		NewMemory(folder).Show(hours, time.Now())
		return nil
	case "test":
		n, err := NewMemory(folder).MarkTest(rest, time.Now())
		if err != nil {
			return err
		}
		fmt.Printf("%d conversations marked as tests.\n", n)
		return nil
	case "forget":
		if len(rest) > 0 {
			if rest[0] != "tests" {
				return errors.New("use: milo forget, or milo forget tests")
			}
			n, err := NewMemory(folder).DeleteTests(time.Now())
			if err != nil {
				return err
			}
			fmt.Printf("%d test questions erased. The family's memory stays.\n", n)
			return nil
		}
		if err := NewMemory(folder).Erase(); err != nil {
			return err
		}
		fmt.Println("Done: Milo no longer remembers the conversations. Reminders and lists stay on the phone.")
		return nil
	case "people":
		t, err := OpenTasks(folder)
		if err != nil {
			return err
		}
		has, err := t.People()
		if err != nil {
			return err
		}
		for _, n := range rest {
			name, role, _ := strings.Cut(n, ":")
			if slices.ContainsFunc(has, func(p Person) bool { return strings.EqualFold(p.Name, strings.TrimSpace(name)) }) {
				continue
			}
			if _, err := t.SavePerson(Person{Name: name, Role: role}); err != nil {
				return err
			}
		}
		has, err = t.People()
		fmt.Printf("%d people on the site, not counting \"Everyone\".\n", len(has)-1)
		return err
	case "rename":
		if len(rest) != 2 {
			return errors.New(`use: milo rename "Old name" "New name"`)
		}
		t, err := OpenTasks(folder)
		if err != nil {
			return err
		}
		n, err := t.Rename(rest[0], rest[1])
		if err == nil {
			fmt.Printf("On the site, the name is now %s. Tasks whose text still mentions the old name: %d.\n", rest[1], n)
		}
		return err
	case "pin":
		if len(rest) != 1 || rest[0] != "reset" {
			return errors.New("use: milo pin reset")
		}
		t, err := OpenTasks(folder)
		if err != nil {
			return err
		}
		if err = t.ChangePin(); err == nil {
			fmt.Println("PIN erased. Open http://" + siteName + " and choose another.")
		}
		return err
	case "library":
		if len(rest) == 0 {
			var err error
			if rest, err = downloadWikipedia(folder); err != nil {
				return err
			}
			defer func() {
				for _, f := range rest {
					os.Remove(f)
				}
			}()
		}
		return CreateLibrary(file, rest)
	case "pair":
		k, err := NewCode(folder)
		if err == nil {
			fmt.Printf("On Milo, open Settings > Home computer and type: %s %s\nValid for 10 minutes.\n", k[:4], k[4:])
		}
		return err
	}
	b, err := OpenLibrary(file)
	if err != nil {
		return fmt.Errorf("no library at %s (run: milo library): %w", file, err)
	}
	a := &Agent{Brain: &Brain{Ollama: ollama, Choice: func() Choice { return readChoice(folder) }, Library: b, Weather: weather}}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	switch command {
	case "ask":
		for _, q := range rest {
			t := time.Now()
			r, err := a.Speak(ctx, q, nil, nil, time.Now())
			if err != nil {
				return err
			}
			fmt.Printf("%4.1fs  %s\n       %s\n       known: %v (%s) %v\n", time.Since(t).Seconds(), q, r.Speech, r.Knows, r.Reason, r.Sources)
		}
		return nil
	case "serve":
		a.Memory = NewMemory(folder)
		a.storage = filepath.Join(folder, "phone-tools.json")
		a.prepare = a.Prepare
		go a.Memory.Clear(ctx)
		go announce(ctx, address)
		t, err := OpenTasks(folder)
		if err != nil {
			return fmt.Errorf("could not open the tasks: %w", err)
		}
		go t.Maintain(ctx, folder)
		go NewSite(t).Serve(ctx, siteAddress)
		if _, p, err := net.SplitHostPort(siteAddress); err == nil {
			go announceSite(ctx, p)
		}
		// Loads the model now, so the first question of the day does not wait.
		go a.warmUpAtStart(ctx, 3*time.Second, time.Minute)
		log.Print("answering Milo at ", address)
		return (&Home{folder: folder, agent: a, tasks: t}).Serve(ctx, address)
	}
	flag.Usage()
	return fmt.Errorf("unknown command: %s", command)
}

// announce puts the home computer in the network's device list, with the program macOS already ships.
func announce(ctx context.Context, address string) {
	if runtime.GOOS != "darwin" {
		return
	}
	_, p, err := net.SplitHostPort(address)
	if err != nil {
		log.Print(err)
		return
	}
	for ctx.Err() == nil {
		if err := exec.CommandContext(ctx, "/usr/bin/dns-sd", "-R", "Milo home", "_milo-home._tcp", "local", p).Run(); ctx.Err() == nil {
			log.Print("the network announcement stopped, trying again: ", err)
			time.Sleep(10 * time.Second)
		}
	}
}

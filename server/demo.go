package main

import (
	"context"
	"errors"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"
)

// demonstrate opens the family site with a made-up family, in a temporary folder that is erased at the end. It is the real site and
// the real database: only the people, the tasks and the last two weeks are invented.
func runDemo(rest []string) error {
	address := "127.0.0.1:8080"
	if len(rest) > 0 {
		address = rest[0]
	}
	folder, err := os.MkdirTemp("", "milo-demo-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(folder)
	t, err := OpenTasks(folder)
	if err != nil {
		return err
	}
	if err := inventFamily(t, time.Now()); err != nil {
		return err
	}
	fmt.Println("Milo's family site, with a made-up family: http://" + address)
	fmt.Println("Choose any 4-digit PIN. Nothing is kept after you stop it with Ctrl+C.")
	s := &http.Server{Addr: address, Handler: NewSite(t).routes(), ReadHeaderTimeout: 5 * time.Second}
	log.SetFlags(0)
	// Ctrl+C has to come back here, so the folder above is erased.
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() { <-ctx.Done(); s.Close() }()
	if err := s.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	return nil
}

// inventFamily fills an empty database with a family that does not exist.
func inventFamily(t *Tasks, now time.Time) error {
	who := map[string]string{"": everyone}
	for _, p := range []Person{{Name: "Leo", Role: "child"}, {Name: "Mia", Role: "child"}, {Name: "Alex"}, {Name: "Sam"}} {
		p, err := t.SavePerson(p)
		if err != nil {
			return err
		}
		who[p.Name] = p.ID
	}
	school, everyDay := []int{1, 2, 3, 4, 5}, []int{0, 1, 2, 3, 4, 5, 6}
	tasks := []HomeTask{
		{Who: "Leo", Title: "Breakfast", Time: "07:00", Until: "07:30", Days: school, Later: "yes", DayOff: true},
		{Who: "Mia", Title: "Feed the fish", Time: "07:15", Until: "07:45", Days: everyDay, Later: "yes"},
		{Who: "Leo", Title: "Brush your teeth", Time: "07:30", Until: "07:45", Days: school, Later: "yes", DayOff: true},
		{Who: "Mia", Title: "Lunch box in the backpack", Time: "07:40", Until: "08:00", Days: school, Later: "no", DayOff: true},
		{Who: "Alex", Title: "Take the recycling out", Time: "19:00", Until: "20:00", Days: []int{2}, Later: "yes"},
		{Who: "Leo", Title: "Piano practice", Time: "16:30", Until: "17:30", Days: []int{1, 4}, Later: "yes", DayOff: true},
		{Who: "Sam", Title: "Water the plants", Time: "17:30", Until: "18:30", Days: []int{1, 3, 5}, Later: "yes"},
		{Who: "", Title: "Check the shopping list", Time: "18:30", Until: "19:30", Days: []int{5}, Later: "yes"},
	}
	for d := 14; d >= 0; d-- {
		day := now.AddDate(0, 0, -d)
		for i := range tasks {
			if d == 14 {
				x := tasks[i]
				x.Who, x.Speech = who[x.Who], "it's time: "+lowered(x.Title)+"."
				x, err := t.Store(x, day)
				if err != nil {
					return err
				}
				tasks[i] = x
			}
			x := tasks[i]
			clockTime, _ := time.ParseInLocation("2006-01-02 15:04", day.Format(time.DateOnly)+" "+x.Time, now.Location())
			if !x.validOn(day, nil) || clockTime.Add(4*time.Minute).After(now) {
				continue
			}
			fact := func(later time.Duration, what, by string) Fact {
				return Fact{newID(), clockTime.Add(later).Format(time.RFC3339), day.Format(time.DateOnly), x.ID, x.Who, what, by, ""}
			}
			fs := []Fact{fact(0, "called", "milo")}
			switch n := (d*7 + i*5) % 11; {
			case n == 0: // left undone
			case n == 1 && d > 0:
				fs = append(fs, fact(2*time.Hour, "done", "voice"))
			default:
				fs = append(fs, fact(time.Duration(1+n%3)*time.Minute, "done", []string{"screen", "voice"}[n%2]))
			}
			if err := t.Record(fs); err != nil {
				return err
			}
		}
	}
	return nil
}

func lowered(s string) string {
	if s == "" {
		return s
	}
	return string(s[0]|0x20) + s[1:]
}

package main

import (
	"testing"
	"time"
)

func TestInventedFamily(t *testing.T) {
	x, err := OpenTasks(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	now := time.Date(2027, 1, 12, 20, 0, 0, 0, time.Local)
	if err := inventFamily(x, now); err != nil {
		t.Fatal(err)
	}
	p, _ := x.People()
	v, err := x.Turns(now.AddDate(0, 0, -20).Format(time.DateOnly), now)
	if err != nil || len(p) != 5 || len(v) < 40 {
		t.Fatal(len(p), len(v), err)
	}
	how := map[string]int{}
	for _, y := range v {
		how[y.State]++
	}
	if how["done"] < 20 || how["missed"] == 0 || how["late"] == 0 {
		t.Fatal(how)
	}
}

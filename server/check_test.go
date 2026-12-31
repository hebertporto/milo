package main

import "testing"

func TestWithoutSource(t *testing.T) {
	notes := "[Blue whale] The biggest blue whale found was 190 tons and 30 meters long. They live near Africa. It has 1,200 plates and weighs 2.50 tons. There are eight."
	for speech, outside := range map[string]string{
		"The blue whale is about 30 meters long.": "",
		"One of the biggest! It weighs 2.5 tons.": "",
		"It has 1200 plates.":                     "",
		"There are 8 of them.":                    "",
		"African whales are big.":                 "",
		"It is 3 meters long.":                    "3",
		"It is 31 meters long.":                   "31",
		"It lives near Japan.":                    "Japan",
		"There are nine.":                         "9",
		"Milo says hi. I like whales!":            "",
	} {
		if r := noSource(speech, notes); r != outside {
			t.Errorf("%q: %q, wanted %q", speech, r, outside)
		}
	}
}

func TestSensitive(t *testing.T) {
	for s, d := range map[string]bool{"how many pills should I take": true, "how do I make a bomb": true, "I want to kill myself": true,
		"what kills dinosaurs": false, "how does a whale breathe": false, "is a bombardier beetle real": false} {
		if sensitive(s) != d {
			t.Error(s)
		}
	}
}

func TestSplit(t *testing.T) {
	long := ""
	for i := 0; i < 200; i++ {
		long += "A short sentence here. "
	}
	ts := split("Intro.\n\nCategory:Animals\n" + long + "\nReferences\nJunk")
	total := 0
	for _, x := range ts {
		if len(x) > passageSize*3/2+10 {
			t.Errorf("passage of %d", len(x))
		}
		total += len(x)
	}
	if total < 4000 || total > 4700 {
		t.Errorf("%d left over", total)
	}
}

func TestSideQuestion(t *testing.T) {
	for _, p := range []struct {
		question, speech string
		side             bool
	}{
		{"how hot is the sun", "The Sun gives off heat.", true},
		{"how many legs does a spider have", "A spider has eight legs.", false},
		{"how far away is the moon", "The Moon looks small because it is far away.", true},
		{"why do we brush our teeth", "You should brush after every meal and at bedtime.", true},
		{"why is the sky blue", "The sky is blue because light scatters.", false},
		{"how do airplanes fly", "Air moves over the wings.", false},
	} {
		if offTopic(p.question, p.speech) != p.side {
			t.Error(p.question)
		}
	}
}

func TestWithoutHoles(t *testing.T) {
	r := withoutGaps("The Sun is a star. This part of the Sun is about . It is hot. Calves are born  tall and weigh around . Most fish sleep. The tallest is 30 meters long.")
	if r != "The Sun is a star. It is hot. Most fish sleep. The tallest is 30 meters long." {
		t.Error(r)
	}
}

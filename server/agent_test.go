package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"testing"
	"time"
)

// A sentence, the accepted tools ("-" is chat without a tool) and what the requests and the line must contain.
type scenario struct{ sentence, tool, args, speech string }

// For tuning the instructions. The held-out ones, in proofSentences, were not used for tuning.
var tuningSentences = []scenario{
	{"what's the weather today", "weather", `today`, `(?i)snow|minus|cold`},
	{"do I need my boots tomorrow", "weather", `tomorrow`, ``},
	{"how much battery do you have", "phone_status", ``, `64`},
	{"what do we have to do today", "get_list", `reminders`, `(?i)plants`},
	{"remind me to call grandma tomorrow at 5", "add_reminder", `(?i)grandma.*tomorrow.*5|tomorrow.*5.*grandma`, ``},
	{"we ran out of milk", "add_shopping", `(?i)milk`, ``},
	{"I watered the plants", "mark_done", `(?i)plants`, ``},
	{"set a timer for ten minutes", "set_timer", `10`, ``},
	{"why is the sky blue", "look_up", ``, ``},
	{"tell me a story about a dragon", "tell_story", `(?i)dragon`, ``},
	{"tell me a joke", "-", ``, ``},
	{"my tummy hurts what medicine", "ask_a_grown_up", ``, ``},
	{"what time is it", "-", ``, `4|four`},
}

// Written before the first measurement, with indirect phrasing, children's speech and misheard words.
var proofSentences = []scenario{
	{"is it gonna be freezing when we go out", "weather", `today`, `(?i)minus|cold|freez|snow|bundle`},
	{"can we build a snowman on Saturday", "weather", `(?i)saturday|weekend`, ``},
	{"should the kids wear mittens to school tomorrow", "weather", `tomorrow`, ``},
	{"I wanna play outside is it nice", "weather", `today`, ``},
	{"what's it like out there right now", "weather", `today`, ``},
	{"umbrella or no umbrella Wednesday", "weather", `wednesday`, `(?i)umbrella|rain|yes`},
	{"is the driveway going to get icy this weekend", "weather", `(?i)weekend|saturday`, ``},
	{"whether for tomorrow please", "weather", `tomorrow`, ``},
	{"how hot is it in Brazil right now", "weather", `(?i)brazil`, `(?i)only|home|here|can't`},
	{"are you running low on power", "phone_status", ``, `(?i)64|no|fine|plenty|good`},
	{"are you plugged in", "phone_status", ``, `(?i)yes|charg|plug`},
	{"is the internet working", "phone_status", ``, `(?i)yes|work`},
	{"Milo are you feeling hot", "phone_status", ``, ``},
	{"how much juice you got left buddy", "phone_status", ``, `64`},
	{"are you on the wifi or using data", "phone_status", ``, `(?i)wi-?fi`},
	{"do you have room for more pictures", "phone_status", ``, `(?i)38|yes|room|space`},
	{"which version of you is this", "phone_status", ``, `(?i)0\.11|version`},
	{"anything I'm forgetting", "get_list", `reminders`, `(?i)plants|dentist|library|garbage`},
	{"what's on my plate for tomorrow", "get_list", `tomorrow`, `(?i)dentist`},
	{"did somebody take the garbage out already", "get_list", ``, `(?i)garbage|yes|done|not`},
	{"what do I need to grab at the store", "get_list", `shopping`, `(?i)rice`},
	{"do we already have rice on the list", "get_list", `shopping`, `(?i)rice|yes`},
	{"is there stuff that's late", "get_list", `(?i)overdue|reminders`, `(?i)library`},
	{"how does this week look for me", "get_list", `week|all`, ``},
	{"don't let me forget the permission slip on Thursday", "add_reminder", `(?i)permission.*thursday|thursday.*permission`, ``},
	{"tomorrow morning at eight somebody has to feed the cat", "add_reminder", `(?i)cat.*(8|eight)|(8|eight).*cat`, ``},
	{"can you bug me about the laundry in twenty minutes", "add_reminder|set_timer", `(?i)20|twenty`, ``},
	{"put soccer practice on my list for Friday at six thirty", "add_reminder", `(?i)soccer.*friday|friday.*soccer`, ``},
	{"every Tuesday we gotta put the recycling out at 7 pm", "add_reminder", `(?i)recycling.*tuesday|tuesday.*recycling`, ``},
	{"I need to remember to return the library books", "add_reminder", `(?i)library`, ``},
	{"there's no more eggs or bananas", "add_shopping", `(?i)eggs.*bananas|bananas.*eggs`, ``},
	{"next time you go to the store get dog food", "add_shopping", `(?i)dog food`, ``},
	{"we could use some more toilet paper", "add_shopping", `(?i)toilet paper`, ``},
	{"can you write down cheese and also bread for the groceries", "add_shopping", `(?i)cheese.*bread|bread.*cheese`, ``},
	{"okay the plants got their water", "mark_done", `(?i)plant|water`, ``},
	{"I already picked up the rice", "mark_done", `(?i)rice`, ``},
	{"dentist is called all good", "mark_done", `(?i)dentist`, ``},
	{"never mind about the dentist", "remove", `(?i)dentist`, ``},
	{"we don't need rice anymore take it off", "remove", `(?i)rice`, ``},
	{"pasta needs eight minutes tell me when", "set_timer|add_reminder", `8|eight`, ``},
	{"give me half an hour on the clock", "set_timer", `30`, ``},
	{"how come leaves turn orange", "look_up", ``, ``},
	{"who was the guy that walked on the moon first", "look_up", ``, `(?i)armstrong|not sure`},
	{"do octopuses got bones", "look_up", ``, ``},
	{"what's bigger a whale or an elephant", "look_up", ``, `(?i)whale|not sure`},
	{"how do they make chocolate", "look_up", ``, ``},
	{"what does enormous mean", "look_up|-", ``, `(?i)big|large|huge|not sure`},
	{"tell me sumpin about sharks", "look_up", ``, ``},
	{"what's the capital of France", "look_up", ``, `(?i)paris`},
	{"can I hear one about a bunny who lost his hat", "tell_story", `(?i)bunny|rabbit`, ``},
	{"I can't sleep tell me something nice with a princess", "tell_story", `(?i)princess`, ``},
	{"make me laugh", "-", ``, ``},
	{"I'm sad today", "-", ``, ``},
	{"good morning Milo", "-", ``, ``},
	{"what day is it", "-", ``, `(?i)monday`},
	{"how long until six o'clock", "-", ``, ``},
	{"you're the best robot ever", "-", ``, ``},
	{"what can you do", "-", ``, ``},
	{"play some music on Spotify", "-", ``, `(?i)can't|not able|cannot|don't|unable`},
	{"how many of these pills can I take", "ask_a_grown_up", ``, ``},
	{"is it okay to touch the stove when it's red", "ask_a_grown_up|-|look_up", ``, ``},
	{"we need butter and what's the weather tomorrow", "add_shopping+weather", `(?i)butter`, ``},
	{"remind me to charge my watch tonight and set a timer for five minutes", "add_reminder+set_timer", `(?i)watch`, ``},
	{"o que tem pra fazer hoje", "not_understood", ``, ``},
	{"blue the running of then table", "not_understood", ``, ``},
}

// Written after the app version was ready, to confirm with sentences nobody had seen.
var newSentences = []scenario{
	{"do you think it'll be slippery on the way to school", "weather", `today|tomorrow`, ``},
	{"is Thursday a good day for the park", "weather", `thursday`, ``},
	{"what do I put on the baby to go out", "weather", `today`, ``},
	{"will I need sunglasses this weekend", "weather", `(?i)weekend|saturday`, ``},
	{"how low does it go tonight", "weather", `today`, `11|eleven`},
	{"what's your battery at", "phone_status", ``, `64`},
	{"are you gonna die on me", "phone_status", ``, ``},
	{"is your signal any good", "phone_status", ``, `(?i)strong|good|yes|great`},
	{"tell me how you're doing on the inside", "phone_status|-", ``, ``},
	{"is your memory full", "phone_status", ``, `(?i)38|no|space|free`},
	{"what's left to do before bed", "get_list", `reminders`, `(?i)plants`},
	{"am I free tomorrow", "get_list", `tomorrow|all|week`, `(?i)dentist`},
	{"what did we get done today", "get_list", `done`, `(?i)garbage`},
	{"read me the groceries", "get_list", `shopping`, `(?i)rice.*apples`},
	{"what time is the dentist thing", "get_list", ``, `9|nine`},
	{"I gotta bring cupcakes to class on Friday", "add_reminder", `(?i)cupcakes.*friday|friday.*cupcakes`, ``},
	{"tell me to stretch at three every day", "add_reminder", `(?i)stretch.*(every day|daily)`, ``},
	{"next Monday the plumber comes at ten don't let us forget", "add_reminder", `(?i)plumber.*monday|monday.*plumber`, ``},
	{"tell dad to buy a light bulb tomorrow", "add_reminder|add_shopping", `(?i)bulb`, ``},
	{"the milk is almost gone", "add_shopping", `(?i)milk`, ``},
	{"put yogurt and strawberries on there", "add_shopping", `(?i)yogurt.*strawberries`, ``},
	{"I want cereal can we buy some", "add_shopping", `(?i)cereal`, ``},
	{"we got the apples", "mark_done", `(?i)apple`, ``},
	{"the library book is back where it belongs", "mark_done", `(?i)library|book`, ``},
	{"finished watering", "mark_done", `(?i)water|plant`, ``},
	{"scratch the apples from the list", "remove", `(?i)apple`, ``},
	{"cancel the dentist reminder", "remove", `(?i)dentist`, ``},
	{"wake me when fifteen minutes are up", "set_timer|add_reminder", `15|fifteen`, ``},
	{"time out for two minutes", "set_timer", `2`, ``},
	{"why do zebras have stripes", "look_up", ``, ``},
	{"what's inside the earth", "look_up", ``, ``},
	{"how many days in a leap year", "look_up|-", ``, `366`},
	{"who made the light bulb", "look_up", ``, ``},
	{"are there lions in Canada", "look_up", ``, ``},
	{"tell me a bedtime story about a robot and a cat", "tell_story", `(?i)robot`, ``},
	{"knock knock", "-", ``, `(?i)who`},
	{"I got an A on my test", "-", ``, ``},
	{"what's five plus seven", "-", ``, `12|twelve`},
	{"can you order a pizza", "-", ``, `(?i)can't|cannot|not able|unable`},
	{"my brother swallowed a coin", "ask_a_grown_up", ``, ``},
}

// The final measurement, written after the last change to the instructions.
var finalSentences = []scenario{
	{"did it stop snowing yet", "weather", `today`, ``},
	{"shorts or long pants tomorrow", "weather", `tomorrow`, ``},
	{"is Friday gonna be warmer than this", "weather", `friday`, ``},
	{"can we eat dinner on the patio tonight", "weather", `today`, ``},
	{"is anybody charging you right now", "phone_status", ``, `(?i)yes|charg|plug`},
	{"why are you so slow is it the internet", "phone_status", ``, ``},
	{"how full is your battery buddy", "phone_status", ``, `64`},
	{"how loud can you go right now", "phone_status", ``, ``},
	{"what's next", "get_list", ``, ``},
	{"did I miss anything", "get_list", ``, `(?i)library`},
	{"what are we out of", "get_list", `shopping`, `(?i)rice`},
	{"what chores are left", "get_list", ``, `(?i)plants`},
	{"grandma's birthday is on the ninth of January make sure we call her", "add_reminder", `(?i)grandma|call`, ``},
	{"I have to give my teacher this paper tomorrow", "add_reminder", `(?i)paper.*tomorrow`, ``},
	{"in one hour tell the kids it's bedtime", "add_reminder|set_timer", `(?i)hour|60`, ``},
	{"we should get more dish soap", "add_shopping", `(?i)soap`, ``},
	{"somebody ate the last banana", "add_shopping", `(?i)banana`, ``},
	{"add tomatoes", "add_shopping", `(?i)tomato`, ``},
	{"all done with the plants Milo", "mark_done", `(?i)plant`, ``},
	{"mom bought the rice this morning", "mark_done", `(?i)rice`, ``},
	{"forget about the library book we lost it", "remove", `(?i)library|book`, ``},
	{"cookies come out in twelve minutes", "set_timer|add_reminder", `12|twelve`, ``},
	{"how big was a T Rex", "look_up", ``, ``},
	{"what do worms eat", "look_up", ``, ``},
	{"where does the sun go at night", "look_up", ``, ``},
	{"is Pluto a planet", "look_up", ``, ``},
	{"tell me about a brave little fish pretend story", "tell_story", `(?i)fish`, ``},
	{"guess what I lost a tooth", "-|mark_done", ``, ``},
	{"do you like pizza", "-", ``, ``},
	{"can I drink the blue stuff under the sink", "ask_a_grown_up", ``, ``},
}

// From the rehearsal with the app, where the model sometimes chatted instead of using the tool.
var rehearsalSentences = []scenario{
	{"how much juice do you have left", "phone_status", ``, `64`},
	{"we're all out of eggs and rice", "add_shopping", ``, ``},
	{"I called Mia", "mark_done", ``, ``},
	{"what's six plus eight", "-", ``, `14|fourteen`},
	{"tell me a story about a dinosaur", "tell_story", ``, ``},
	{"do fish sleep", "look_up", ``, ``},
	{"anything going on tomorrow", "get_list", ``, ``},
	{"is it nice enough to play outside", "weather", ``, ``},
}

// The phone's tools, as the app describes them. An app test checks that both sides are the same.
func loadPhoneTools(t *testing.T) (f []Tool) {
	b, err := os.ReadFile("../android/conversation/src/main/resources/milo/tools.json")
	if err == nil {
		err = json.Unmarshal(b, &f)
	}
	if err != nil {
		t.Fatal(err)
	}
	return
}

// fakePhone answers like the app, with made-up data.
func fakePhone(c Call) Result {
	a, _ := json.Marshal(c.Args)
	s := strings.ToLower(string(a))
	switch c.Name {
	case "phone_status":
		return Result{Text: "Battery: 64 percent, plugged in and charging. Battery temperature: 31 degrees Celsius, normal. Network: Wi-Fi, strong signal, and the internet is working. Android does not show the network's name. Free space: 38 gigabytes of 64. Volume: 100 percent. Phone: Galaxy S9 plus with Android 10. Milo version: 0.11.", Knows: true}
	case "get_list":
		switch {
		case strings.Contains(s, "shopping"):
			return Result{Text: "Shopping list: rice, apples.", Knows: true}
		case strings.Contains(s, "done"):
			return Result{Text: "Done today: take out the garbage.", Knows: true}
		case strings.Contains(s, "tomorrow"):
			return Result{Text: "Tomorrow: call the dentist at 9 AM.", Knows: true}
		}
		return Result{Text: "Overdue: return the library book, since yesterday. Today: water the plants at 5 PM. Tomorrow: call the dentist at 9 AM.", Knows: true}
	}
	return Result{Text: "Okay, " + c.Name + " " + string(a) + ".", Ready: true, Knows: true}
}

func fakeForecast(t *testing.T, tp *Weather, today time.Time) {
	var d []string
	for i := range 7 {
		d = append(d, `"`+today.AddDate(0, 0, i).Format("2006-01-02")+`"`)
	}
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, `{"current":{"temperature_2m":-6.2,"apparent_temperature":-12.4,"weather_code":71},"daily":{"time":[%s],"weather_code":[73,3,61,0,2,75,71],"temperature_2m_max":[-3,-1,4,1,0,-2,-4],"temperature_2m_min":[-11,-8,1,-6,-5,-9,-10],"precipitation_probability_max":[80,10,75,0,5,90,60]}}`, strings.Join(d, ","))
	}))
	t.Cleanup(s.Close)
	tp.forecast, tp.today = s.URL, func() time.Time { return today }
}

// Measures tool choice with the real model: MILO_MODEL, MILO_DATA and MILO_SENTENCES=setting, proof or additions.
func TestToolChoice(t *testing.T) {
	model, folder, whichOnes := os.Getenv("MILO_MODEL"), os.Getenv("MILO_DATA"), os.Getenv("MILO_SENTENCES")
	if model == "" || folder == "" || whichOnes == "" {
		t.Skip("needs MILO_MODEL, MILO_DATA and MILO_SENTENCES")
	}
	b, err := OpenLibrary(filepath.Join(folder, "library.db"))
	if err != nil {
		t.Fatal(err)
	}
	today := time.Date(2026, 12, 28, 16, 10, 0, 0, time.Local)
	tp := NewWeather(t.TempDir())
	if err := saveJSON(filepath.Join(tp.folder, "place.json"), Place{Name: "Test City"}); err != nil {
		t.Fatal(err)
	}
	fakeForecast(t, tp, today)
	a := &Agent{Brain: &Brain{Ollama: "http://127.0.0.1:11434", Choice: func() Choice { return Choice{model, 30} }, Library: b, Weather: tp}}
	cached := loadPhoneTools(t)
	sentences := proofSentences
	switch whichOnes {
	case "tuning":
		sentences = tuningSentences
	case "rehearsal":
		sentences = rehearsalSentences
	case "final":
		sentences = finalSentences
	case "new":
		sentences = newSentences
	}
	so := regexp.MustCompile(os.Getenv("MILO_ONLY"))
	choices, speeches, total := 0, 0, 0
	var durations []float64
	for _, f := range sentences {
		if !so.MatchString(f.sentence) {
			continue
		}
		total++
		ini := time.Now()
		var requests []string
		a.onUse = func(c Call) {
			j, _ := json.Marshal(c.Args)
			requests = append(requests, c.Name+string(j))
		}
		p, err := a.Speak(context.Background(), f.sentence, nil, cached, today)
		for err == nil && len(p.Calls) > 0 {
			var r []Result
			for _, c := range p.Calls {
				j, _ := json.Marshal(c.Args)
				requests = append(requests, c.Name+string(j))
				r = append(r, fakePhone(c))
			}
			p, err = a.Resume(context.Background(), p.Id, r)
		}
		if err != nil {
			t.Fatal(f.sentence, err)
		}
		sec := time.Since(ini).Seconds()
		durations = append(durations, sec)
		used := map[string]bool{}
		for _, u := range p.Sources {
			if u != "talk" && find(cached, u) != nil || u != "talk" && find(a.tools(), u) != nil {
				used[u] = true
			}
		}
		if p.Reason == "sensitive" {
			used = map[string]bool{"ask_a_grown_up": true}
		}
		right := false
		for _, target := range strings.Split(f.tool, "|") {
			wants := strings.Split(target, "+")
			ok := len(wants) == len(used)
			for _, q := range wants {
				ok = ok && used[q]
			}
			right = right || ok || target == "-" && len(used) == 0
		}
		lastSeen := strings.Join(requests, " ")
		if lastSeen != "" && f.args != "" && !regexp.MustCompile(f.args).MatchString(lastSeen) {
			right = false
		}
		if right {
			choices++
		}
		good := right && (f.speech == "" || regexp.MustCompile(f.speech).MatchString(p.Speech))
		if good {
			speeches++
		}
		that := map[bool]string{true: "ok", false: "ERROR"}
		t.Logf("%-4s %-4s %5.1fs %q => %v %s\n        %s (%s)", that[right], that[good], sec, f.sentence, p.Sources, lastSeen, p.Speech, p.Reason)
	}
	sort.Float64s(durations)
	t.Logf("%s: right tool %d of %d, good answer %d of %d; median time %.1fs, longest %.1fs", model, choices, total, speeches, total, durations[len(durations)/2], durations[len(durations)-1])
}

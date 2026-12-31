package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"
)

// Tuesday, January 12, 2027.
func terca(h, m int) time.Time { return time.Date(2027, 1, 12, h, m, 0, 0, time.Local) }

func bancoDeTeste(t *testing.T) (*Tarefas, string) {
	t.Helper()
	x, err := AbrirTarefas(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { x.db.Close() })
	p, err := x.GuardarPessoa(Pessoa{Nome: "Ana", Papel: "child"})
	if err != nil {
		t.Fatal(err)
	}
	return x, p.ID
}

func escovar(quem string) TarefaDaCasa {
	return TarefaDaCasa{Quem: quem, Titulo: "Brush your teeth", Fala: "it's time to brush your teeth.", Hora: "07:10", Ate: "07:20", Dias: []int{1, 2, 3, 4, 5}, Depois: "yes", Folga: true}
}

func fatoDe(id, tarefa, oque string, em time.Time) Fato {
	return Fato{ID: id, Quando: em.Format(time.RFC3339), Dia: em.Format(time.DateOnly), Tarefa: tarefa, Oque: oque, Por: "screen"}
}

func uma(t *testing.T, x *Tarefas, agora time.Time) Vez {
	t.Helper()
	v, err := x.Vezes("2027-01-01", agora)
	if err != nil || len(v) != 1 {
		t.Fatalf("quis uma vez, vieram %d (%v)", len(v), err)
	}
	return v[0]
}

func TestVezDoDia(t *testing.T) {
	x, ana := bancoDeTeste(t)
	r, err := x.Guardar(escovar(ana), terca(6, 0))
	if err != nil {
		t.Fatal(err)
	}
	conferir := func(agora time.Time, quer string) Vez {
		t.Helper()
		v := uma(t, x, agora)
		if v.Situacao != quer {
			t.Errorf("às %s quis %s, veio %s", agora.Format("15:04"), quer, v.Situacao)
		}
		return v
	}
	conferir(terca(6, 0), "waiting")
	// If Milo has not fetched the tasks, an expired turn does not become his fault.
	conferir(terca(8, 0), "waiting")
	x.ajustar("milo_desde", "2027-01-12")
	conferir(terca(7, 24), "waiting")
	conferir(terca(8, 0), "mute")
	chamou := fatoDe("a1", r.ID, "called", terca(7, 10))
	for range 2 { // a repeat does not count twice
		if err := x.Registrar([]Fato{chamou}); err != nil {
			t.Fatal(err)
		}
	}
	if v := conferir(terca(7, 11), "open"); len(v.Chamadas) != 1 || v.Chamadas[0] != "07:10" {
		t.Error(v.Chamadas)
	}
	conferir(terca(7, 26), "missed")
	x.Registrar([]Fato{fatoDe("a2", r.ID, "done", terca(7, 40))})
	conferir(terca(8, 0), "late")
	x.Registrar([]Fato{fatoDe("a3", r.ID, "undone", terca(7, 41))})
	conferir(terca(8, 0), "missed")
	// An old fact that arrives late goes into its place.
	x.Registrar([]Fato{fatoDe("a4", r.ID, "done", terca(7, 15))})
	conferir(terca(8, 0), "missed")
	x.Registrar([]Fato{fatoDe("a5", r.ID, "done", terca(7, 42))})
	if v := conferir(terca(8, 0), "late"); v.Por != "screen" {
		t.Error(v.Por)
	}
	if err := x.Registrar([]Fato{{ID: "x", Quando: "ontem", Dia: "2027-01-12", Tarefa: r.ID, Oque: "done", Por: "screen"}}); err == nil {
		t.Error("aceitou um fato sem hora")
	}
}

func TestCadastradaDepoisDaHoraNaoEFalhaDoMilo(t *testing.T) {
	x, ana := bancoDeTeste(t)
	x.ajustar("milo_desde", "2027-01-01")
	x.Guardar(escovar(ana), terca(12, 0))
	if v := uma(t, x, terca(12, 1)); v.Situacao != "waiting" {
		t.Error(v.Situacao)
	}
}

func TestMudarARegraNaoMudaOPassado(t *testing.T) {
	x, ana := bancoDeTeste(t)
	r, _ := x.Guardar(escovar(ana), terca(6, 0))
	quarta := terca(6, 0).AddDate(0, 0, 1)
	if err := x.PrepararDia(quarta); err != nil {
		t.Fatal(err)
	}
	r.Titulo, r.Hora, r.Ate = "Floss", "07:15", "07:25"
	if _, err := x.Guardar(r, quarta); err != nil {
		t.Fatal(err)
	}
	v, _ := x.Vezes("2027-01-01", quarta)
	if len(v) != 2 || v[0].Titulo != "Brush your teeth" || v[1].Titulo != "Floss" || v[1].Hora != "07:15" {
		t.Fatalf("%+v", v)
	}
	if err := x.Apagar(r.ID, quarta); err != nil {
		t.Fatal(err)
	}
	if v, _ = x.Vezes("2027-01-01", quarta); len(v) != 1 {
		t.Fatalf("apagar hoje devia deixar só o dia anterior: %+v", v)
	}
	if err := x.Voltar(r.ID, quarta); err != nil {
		t.Fatal(err)
	}
	if v, _ = x.Vezes("2027-01-01", quarta); len(v) != 2 {
		t.Fatalf("desfazer não trouxe a vez de hoje: %+v", v)
	}
	if err := x.Apagar("nada", quarta); err != errVazio {
		t.Error(err)
	}
}

func TestDiasEFolgas(t *testing.T) {
	x, ana := bancoDeTeste(t)
	f := []Folga{{De: "2027-02-15", Volta: "2027-02-16"}}
	seg, _ := time.ParseInLocation(time.DateOnly, "2027-02-15", time.Local)
	r := escovar(ana)
	if r.valeEm(seg, f) || !r.valeEm(seg.AddDate(0, 0, 1), f) || r.valeEm(seg.AddDate(0, 0, 5), f) {
		t.Error("folga, volta ou sábado errado")
	}
	r.Folga = false
	if !r.valeEm(seg, f) {
		t.Error("esta vale também na folga")
	}
	uma := TarefaDaCasa{Data: "2027-02-15", Folga: true}
	if !uma.valeEm(seg, f) || uma.valeEm(seg.AddDate(0, 0, 7), f) {
		t.Error("a de uma vez só vale na data dela")
	}
	if err := x.GuardarFolga(Folga{De: "2027-01-12", Volta: "2027-01-12"}, terca(6, 0)); err == nil {
		t.Error("aceitou folga sem volta")
	}
	x.Guardar(escovar(ana), terca(6, 0))
	x.GuardarFolga(Folga{De: "2027-01-12", Volta: "2027-01-13"}, terca(6, 0))
	if v, _ := x.Vezes("2027-01-01", terca(6, 0)); len(v) != 0 {
		t.Error("a folga de hoje devia tirar a tarefa de hoje")
	}
}

func TestRecusas(t *testing.T) {
	x, ana := bancoDeTeste(t)
	for nome, mexe := range map[string]func(*TarefaDaCasa){
		"sem pessoa":      func(r *TarefaDaCasa) { r.Quem = "ninguem" },
		"sem texto":       func(r *TarefaDaCasa) { r.Titulo = "  " },
		"sem dia":         func(r *TarefaDaCasa) { r.Dias = nil },
		"dia estranho":    func(r *TarefaDaCasa) { r.Dias = []int{8} },
		"hora estranha":   func(r *TarefaDaCasa) { r.Hora = "7:10" },
		"fim antes":       func(r *TarefaDaCasa) { r.Ate = "07:10" },
		"data estranha":   func(r *TarefaDaCasa) { r.Data = "2027-02-31" },
		"depois inválido": func(r *TarefaDaCasa) { r.Depois = "sim" },
	} {
		r := escovar(ana)
		mexe(&r)
		if _, err := x.Guardar(r, terca(6, 0)); err == nil {
			t.Error("aceitou tarefa", nome)
		}
	}
	x.Guardar(escovar(ana), terca(6, 0))
	if x.ApagarPessoa(ana) == nil || x.ApagarPessoa(todos) == nil {
		t.Error("apagou quem não devia")
	}
	if _, err := x.GuardarPessoa(Pessoa{Nome: "ana"}); err == nil {
		t.Error("nome repetido")
	}
}

func TestCopiaDeSeguranca(t *testing.T) {
	x, ana := bancoDeTeste(t)
	x.Guardar(escovar(ana), terca(6, 0))
	pasta := t.TempDir()
	for range 2 {
		if err := x.CopiaDeSeguranca(pasta); err != nil {
			t.Fatal(err)
		}
	}
	os.Rename(filepath.Join(pasta, "tarefas-copia.db"), filepath.Join(pasta, "tarefas.db"))
	y, err := AbrirTarefas(pasta)
	if err != nil {
		t.Fatal(err)
	}
	defer y.db.Close()
	if r, _ := y.Todas(); len(r) != 1 {
		t.Error("a cópia não trouxe a tarefa")
	}
}

type navegador struct {
	h        http.Handler
	biscoito *http.Cookie
	de, nome string
}

func (n *navegador) pede(metodo, caminho string, corpo any) (int, map[string]any) {
	b, _ := json.Marshal(corpo)
	r := httptest.NewRequest(metodo, "http://"+n.nome+caminho, bytes.NewReader(b))
	r.RemoteAddr = n.de
	r.Header.Set("Content-Type", "application/json")
	if n.biscoito != nil {
		r.AddCookie(n.biscoito)
	}
	w := httptest.NewRecorder()
	n.h.ServeHTTP(w, r)
	for _, c := range w.Result().Cookies() {
		n.biscoito = c
	}
	var v map[string]any
	json.Unmarshal(w.Body.Bytes(), &v)
	return w.Code, v
}

func TestSiteSoComPinENaRedeDeCasa(t *testing.T) {
	x, ana := bancoDeTeste(t)
	s := NovoSite(x)
	agora := terca(6, 0)
	s.agora = func() time.Time { return agora }
	h := s.rotas()
	n := &navegador{h: h, de: "192.168.1.9:5000", nome: "milo.local"}
	if c, v := n.pede("GET", "/api/state", nil); c != 401 || v["pin"] != false {
		t.Fatal(c, v)
	}
	if c, _ := n.pede("POST", "/api/task", escovar(ana)); c != 401 {
		t.Fatal("mudou sem PIN", c)
	}
	if c, _ := n.pede("POST", "/api/pin", map[string]string{"pin": "12"}); c != 400 {
		t.Fatal(c)
	}
	if c, _ := n.pede("POST", "/api/pin", map[string]string{"pin": "4821"}); c != 200 || n.biscoito == nil || !n.biscoito.HttpOnly {
		t.Fatal("não criou o PIN", c)
	}
	if c, v := n.pede("POST", "/api/task", escovar(ana)); c != 200 || len(v["tasks"].([]any)) != 1 || len(v["turns"].([]any)) != 1 {
		t.Fatal(c, v)
	}
	if c, v := n.pede("POST", "/api/task", TarefaDaCasa{Quem: ana}); c != 400 || v["error"] == "" {
		t.Fatal(c, v)
	}
	for _, fora := range []navegador{{h: h, de: "8.8.8.8:1", nome: "milo.local"}, {h: h, de: "192.168.1.9:1", nome: "example.com"}} {
		if c, _ := fora.pede("GET", "/", nil); c != 403 {
			t.Error("atendeu de fora", fora.de, fora.nome, c)
		}
	}
	r := httptest.NewRequest("POST", "http://milo.local/api/task", bytes.NewReader([]byte("{}")))
	r.RemoteAddr = "192.168.1.9:1"
	r.Header.Set("Content-Type", "application/json")
	r.Header.Set("Origin", "http://outra.local")
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 403 {
		t.Error("aceitou pedido vindo de outra página", w.Code)
	}
	outro := &navegador{h: h, de: "192.168.1.10:5000", nome: "milo.local"}
	for range pinErros {
		if c, _ := outro.pede("POST", "/api/pin", map[string]string{"pin": "0000"}); c != 403 {
			t.Fatal(c)
		}
	}
	if c, _ := outro.pede("POST", "/api/pin", map[string]string{"pin": "4821"}); c != 429 {
		t.Error("não travou depois de cinco erros", c)
	}
	agora = agora.Add(pinEspera + time.Second)
	if c, _ := outro.pede("POST", "/api/pin", map[string]string{"pin": "4821"}); c != 200 {
		t.Error("não destravou", c)
	}
	x.TrocarPin()
	if c, _ := n.pede("GET", "/api/state", nil); c != 401 {
		t.Error("o aparelho antigo continuou dentro depois de apagar o PIN", c)
	}
}

func TestOCelularBuscaEConta(t *testing.T) {
	c, _ := casaDeTeste(t, "x")
	x, ana := bancoDeTeste(t)
	c.tarefas = x
	h := c.rotas()
	if e, _ := pedir(h, "GET", "/agenda", "", nil); e != 401 {
		t.Fatal("entregou as tarefas sem chave", e)
	}
	if e, _ := pedir(h, "POST", "/events", "", nil); e != 401 {
		t.Fatal(e)
	}
	w := httptest.NewRecorder()
	r, _ := x.Guardar(escovar(ana), time.Now())
	c.agenda(w, httptest.NewRequest("GET", "/agenda", nil))
	if w.Code != 200 || x.ajuste("milo_visto") == "" || !bytes.Contains(w.Body.Bytes(), []byte("Brush your teeth")) {
		t.Fatal(w.Code, w.Body)
	}
	b, _ := json.Marshal(map[string]any{"events": []Fato{fatoDe("e1", r.ID, "done", time.Now())}})
	w = httptest.NewRecorder()
	c.fatos(w, httptest.NewRequest("POST", "/events", bytes.NewReader(b)))
	if v, _ := x.Vezes(time.Now().Format(time.DateOnly), time.Now()); w.Code != 200 || len(v) != 1 || v[0].Feita == "" {
		t.Fatal(w.Code, v)
	}
}

func TestOCelularEsperaENaHoraSabe(t *testing.T) {
	c, _ := casaDeTeste(t, "x")
	x, ana := bancoDeTeste(t)
	c.tarefas = x
	if e, _ := pedir(c.rotas(), "GET", "/wait", "", nil); e != 401 {
		t.Fatal("esperou sem chave", e)
	}
	buscar := func() string {
		w := httptest.NewRecorder()
		c.agenda(w, httptest.NewRequest("GET", "/agenda", nil))
		var r struct{ Version string }
		json.Unmarshal(w.Body.Bytes(), &r)
		return r.Version
	}
	espera := func(v string) chan string {
		r := make(chan string, 1)
		go func() {
			w := httptest.NewRecorder()
			c.esperar(w, httptest.NewRequest("GET", "/wait?v="+v, nil))
			r <- w.Body.String()
		}()
		return r
	}
	v := buscar()
	r := espera(v)
	select {
	case s := <-r:
		t.Fatal("respondeu sem novidade", s)
	case <-time.After(50 * time.Millisecond):
	}
	if _, err := x.Guardar(escovar(ana), time.Now()); err != nil {
		t.Fatal(err)
	}
	x.Mudou()
	select {
	case s := <-r:
		if s != "{\"news\":true}\n" {
			t.Fatal(s)
		}
	case <-time.After(time.Second):
		t.Fatal("a mudança não chegou")
	}
	// It changed while he was not waiting, or through another program: the old version answers right away.
	select {
	case <-espera(v):
	case <-time.After(time.Second):
		t.Fatal("não notou a versão velha")
	}
	if x.ajuste("milo_tem") != v {
		t.Error("o site diria que ele já tem a mudança")
	}
	if n := buscar(); n == v || x.ajuste("milo_tem") != n {
		t.Error("a versão não mudou", n)
	}
}

func TestRenomear(t *testing.T) {
	x, ana := bancoDeTeste(t)
	r := escovar(ana)
	r.Fala = "ana, brush your teeth."
	if _, err := x.Guardar(r, time.Now()); err != nil {
		t.Fatal(err)
	}
	for range 2 {
		if n, err := x.Renomear("ana", "Anna"); err != nil || n != 1 {
			t.Fatal(n, err)
		}
	}
	ps, _ := x.Pessoas()
	ts, _ := x.Todas()
	if ps[0].ID != ana || ps[0].Nome != "Anna" || ps[0].Papel != "child" || len(ts) != 1 || ts[0].Quem != ana {
		t.Error(ps, ts)
	}
	if _, err := x.Renomear("Bia", "Bea"); err == nil {
		t.Error("aceitou quem não existe")
	}
}

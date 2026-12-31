// The "Mac mini" of this demo: the family's data, in memory, behind the same requests the real server answers (server/site.go).
// Nothing leaves this page and nothing is saved. The family does not exist.
class House {
  constructor() {
    this.today = '2027-03-09'; this.now = 418; // a Tuesday, 6:58 AM
    this.people = [['leo', 'Leo', '#8fb0ff', 'child'], ['mia', 'Mia', '#8be0a4', 'child'], ['alex', 'Alex', '#ffb27a', 'adult'], ['sam', 'Sam', '#f3a6e0', 'adult'], ['all', 'Everyone', '#d9e3e6', 'adult']].map(([id, name, color, role]) => ({ id, name, color, role }));
    this.rules = { calls: 2, gap: 3, nudges: 2, sleepFrom: '20:00', sleepUntil: '06:40' };
    this.off = [{ id: 'o1', from: '2027-03-15', back: '2027-03-20', name: 'March break' }];
    const school = [1, 2, 3, 4, 5], all = [0, 1, 2, 3, 4, 5, 6];
    this.tasks = [
      ['breakfast', 'leo', 'Breakfast', "it's time for breakfast.", '07:00', '07:20', school],
      ['fish', 'mia', 'Feed the fish', "it's time to feed the fish.", '07:00', '07:30', all, { skip: false }],
      ['recycling', 'alex', 'Take the recycling out', 'today is recycling day.', '07:00', '07:30', [2], { skip: false }],
      ['teeth', 'leo', 'Brush your teeth', "it's time to brush your teeth.", '07:30', '07:45', school],
      ['lunch', 'mia', 'Lunch box in the backpack', 'put your lunch box in your backpack.', '07:40', '08:00', school, { late: 'no' }],
      ['piano', 'leo', 'Piano practice', "it's time for piano practice.", '16:30', '17:30', [1, 4]],
      ['plants', 'sam', 'Water the plants', "it's time to water the plants.", '17:30', '18:30', [1, 3, 5], { skip: false }],
      ['shopping', 'all', 'Check the shopping list', "it's time to check the shopping list.", '18:30', '19:30', [5], { skip: false }],
      ['poster', 'sam', 'Buy poster board', 'remember the poster board.', '17:00', '18:00', [], { date: '2027-03-11' }]
    ].map(([id, who, title, say, time, until, days, x]) => ({ id, who, title, say, time, until, days, date: '', late: 'yes', tell: false, skip: true, wake: false, changed: '', ...x }));
    this.turns = []; this.deleted = {}; this.version = 1; this.phoneHas = 1; this.phoneAt = this.stamp(); this.onchange = () => {};
    for (let d = 7; d > 0; d--) {
      const date = House.plus(this.today, -d);
      this.tasks.filter(t => !t.date && t.days.includes(House.weekday(date))).forEach((t, i) => {
        const n = (d * 7 + i * 5) % 11, done = House.min(t.time) + (n === 1 ? 130 : 1 + n % 3);
        this.turns.push({ date, task: t.id, title: t.title, who: t.who, time: t.time, until: t.until, state: n === 0 ? 'missed' : n === 1 ? 'late' : 'done', calls: [t.time], doneAt: n ? this.stamp(date, done) : '', by: n ? (n % 2 ? 'voice' : 'screen') : '', note: '' });
      });
    }
  }
  static day(s) { return new Date(s + 'T12:00'); }
  static weekday(s) { return House.day(s).getDay(); }
  static plus(s, n) { const d = House.day(s), p = x => String(x).padStart(2, 0); d.setDate(d.getDate() + n); return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`; }
  static min(t) { return t ? +t.slice(0, 2) * 60 + +t.slice(3) : null; }
  static hhmm(m) { return `${String(Math.floor(m / 60)).padStart(2, 0)}:${String(m % 60).padStart(2, 0)}`; }
  stamp(date = this.today, m = this.now) { return `${date}T${House.hhmm(m)}:00-05:00`; }
  person(id) { return this.people.find(p => p.id === id); }
  isOff(d) { return this.off.some(o => d >= o.from && d < o.back); }
  due(d = this.today) { return this.tasks.filter(t => t.date ? t.date === d : t.days.includes(House.weekday(d)) && !(t.skip && this.isOff(d))); }
  turn(id, date = this.today) { return this.turns.find(t => t.task === id && t.date === date); }
  open(t, date = this.today) {
    let o = this.turn(t.id, date);
    if (!o) this.turns.push(o = { date, task: t.id, title: t.title, who: t.who, time: t.time, until: t.until, state: 'open', calls: [], doneAt: '', by: '', note: '' });
    return o;
  }
  mark(id, date, done, by) {
    const t = this.tasks.find(x => x.id === id) || this.turn(id, date); if (!t) throw 'This was already removed. Reload the page.';
    const o = this.open(t, date);
    if (done) { o.doneAt = this.stamp(); o.by = by; o.state = date < this.today || (o.until && this.now >= House.min(o.until) + 5) ? 'late' : 'done'; }
    else { o.doneAt = o.by = ''; o.state = date < this.today || (o.until && this.now >= House.min(o.until) + 5) ? 'missed' : 'open'; if (!o.calls.length && o.state === 'open' && this.now < (House.min(o.time) ?? 0)) this.turns.splice(this.turns.indexOf(o), 1); }
  }
  state() {
    return structuredClone({ version: String(this.version), now: this.stamp(), today: this.today, time: House.hhmm(this.now), people: this.people, tasks: this.tasks, off: this.off, rules: this.rules, turns: this.turns, milo: this.phoneAt, miloHas: this.phoneHas === this.version });
  }
  // What the phone does in real life with GET /wait: it is told of the change and fetches the calendar.
  changed() { this.version++; const v = this.version; setTimeout(() => { this.phoneHas = v; this.phoneAt = this.stamp(); this.onchange(); }, 900); this.onchange(); }
  change(path, b) {
    const id = () => 'n' + Math.random().toString(36).slice(2, 10);
    switch (path) {
      case 'push': break;
      case 'task': { if (b.id) Object.assign(this.tasks.find(t => t.id === b.id), b); else this.tasks.push({ ...b, id: id(), changed: this.stamp() }); break; }
      case 'task/delete': { const i = this.tasks.findIndex(t => t.id === b.id); [this.deleted[b.id]] = this.tasks.splice(i, 1); break; }
      case 'task/restore': if (this.deleted[b.id]) { this.tasks.push(this.deleted[b.id]); delete this.deleted[b.id]; } break;
      case 'mark': this.mark(b.task, b.date, b.done, 'site'); break;
      case 'person': {
        const name = (b.name || '').trim(); if (!name) throw 'Write a name with up to 24 letters.';
        if (this.people.some(p => p.id !== b.id && p.name.toLowerCase() === name.toLowerCase())) throw 'There is already someone with this name.';
        if (b.id) Object.assign(this.person(b.id), b, { name });
        else this.people.splice(-1, 0, { id: id(), name, role: b.role, color: ['#ffe07a', '#8fb0ff', '#8be0a4'][this.people.length % 3] });
        break;
      }
      case 'person/delete': if (this.tasks.some(t => t.who === b.id)) throw "Delete or move this person's tasks first."; this.people = this.people.filter(p => p.id !== b.id); break;
      case 'dayoff': if (!b.name.trim() || !b.from || !b.back) throw 'Fill in the name and both days.'; this.off.push({ ...b, id: id() }); break;
      case 'dayoff/delete': this.off = this.off.filter(o => o.id !== b.id); break;
      case 'rules': this.rules = b; break;
      default: throw 'Not in this demo.';
    }
    this.changed();
  }
  // Stands in for fetch() inside the family site.
  async fetch(url, options) {
    const path = String(url).replace(/^\/api\//, ''), answer = (v, status = 200) => new Response(JSON.stringify(v), { status, headers: { 'Content-Type': 'application/json' } });
    await new Promise(r => setTimeout(r, 60));
    try { if (path !== 'state') this.change(path, JSON.parse(options.body)); return answer(this.state()); }
    catch (e) { return answer({ error: String(e) }, 400); }
  }
}

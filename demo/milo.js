// Milo in this demo: the face, the reminders and the scripted talks. The reminder rules follow DiaDaCasa.kt.
const $ = s => document.querySelector(s), esc = s => String(s ?? '').replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`);
const house = window.house = new House(), face = new Face($('#face'));
const { min } = House, clock = m => `${Math.floor(m / 60) % 12 || 12}:${String(m % 60).padStart(2, 0)}`, ampm = m => `${clock(m)} ${m < 720 ? 'AM' : 'PM'}`;
const LONG = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];
const GRACE = 5, SOON = 10; // minutes
const and = xs => xs.join(', ').replace(/, ([^,]*)$/, ' and $1'), cap = s => s[0].toUpperCase() + s.slice(1);
const wait = ms => new Promise(r => setTimeout(r, ms));
let spoken = '', until = 0, happy = 0, listening = false, thinking = false, fresh = {}, running = false, talking = false, shopping = ['eggs', 'bread'], timers = [];

const asleep = m => { const a = min(house.rules.sleepFrom), b = min(house.rules.sleepUntil); return a > b ? m >= a || m < b : m >= a && m < b; };

function speak(text) {
  spoken = text; until = performance.now() + 900 + text.length * 55;
  if ($('#voice').checked && window.speechSynthesis) { speechSynthesis.cancel(); const u = new SpeechSynthesisUtterance(text); u.lang = 'en-US'; speechSynthesis.speak(u); }
}

// One minute of the house. Milo calls at the time, once more after a few minutes, and then stays quiet.
function minute() {
  house.now++;
  if (house.now >= 1440) { house.now = 0; house.today = House.plus(house.today, 1); }
  const calls = [], list = house.due().filter(t => t.time && (!asleep(min(t.time)) || t.wake));
  for (const t of list) {
    const a = min(t.time), b = Math.max(a + 1, min(t.until)); let o = house.turn(t.id);
    if (!o && house.now >= a && house.now < b) o = house.open(t);
    if (!o || o.state !== 'open') continue;
    if (house.now >= b + GRACE) { o.state = 'missed'; continue; }
    if (house.now >= b || o.calls.length >= house.rules.calls || house.now < a + house.rules.gap * o.calls.length) continue;
    // No second call if the same person is about to be called for something else: that call mentions what was left.
    if (o.calls.length && list.some(x => x !== t && x.who === t.who && min(x.time) > house.now && min(x.time) - house.now <= SOON)) continue;
    calls.push(t);
  }
  if (!calls.length) return;
  const again = calls.every(t => house.turn(t.id).calls.length), by = {};
  for (const t of calls) { house.turn(t.id).calls.push(House.hhmm(house.now)); (by[t.who] ??= []).push(t.say); }
  const parts = Object.entries(by).map(([who, says]) => [who === 'all' ? 'everyone' : house.person(who).name, says.join(' And ')]);
  speak(parts.length === 1 ? `Hey ${parts[0][0]}, ${again ? 'me again. ' + cap(parts[0][1]) : parts[0][1]}` : (again ? 'Me again. ' : '') + parts.map(([n, s]) => `${cap(n)}, ${s}`).join(' '));
}

function buttons() {
  const live = house.due().filter(t => house.turn(t.id)?.state === 'open' || fresh[t.id] > performance.now()), first = [], rest = [];
  live.sort((a, b) => (min(b.time) ?? 0) - (min(a.time) ?? 0)).forEach(t => (first.some(f => f.who === t.who) ? rest : first).push(t));
  const order = id => house.people.findIndex(p => p.id === id);
  return first.sort((a, b) => order(a.who) - order(b.who)).concat(rest).slice(0, 3);
}
let drawn = '';
function phone() {
  const bs = buttons(), busy = bs.length > 0;
  face.dock.to = busy ? 1 : 0; $('#screen').classList.toggle('busy', busy);
  $('#clock').innerHTML = `<b>${clock(house.now)}</b><span>${LONG[House.weekday(house.today)]}</span>`;
  $('#time').textContent = `${LONG[House.weekday(house.today)].slice(0, 3)} ${ampm(house.now)}`;
  const html = bs.map(t => { const o = house.turn(t.id), did = !!o?.doneAt, p = house.person(t.who); return `<button class="rb ${did ? 'did' : ''}" data-tap="${t.id}" style="--c:${p.color}" aria-label="${esc(t.title)}, ${esc(p.name)}, ${did ? 'undo' : 'mark as done'}"><span class="tx"><span class="tg">${esc(p.name)}</span><span class="tt">${esc(t.title)}</span></span><span class="ok">${did ? 'Undo' : 'Done'}</span></button>`; }).join('');
  if (html !== drawn) $('#btns').innerHTML = drawn = html;
  const n = upcoming(); $('#next').hidden = !n; if (n) $('#next').textContent = running ? 'Time is passing' : `Skip to ${ampm(n)}`; $('#next').disabled = running;
}
const upcoming = () => house.due().map(t => t.time && (!asleep(min(t.time)) || t.wake) ? min(t.time) : 0).filter(m => m > house.now).sort((a, b) => a - b)[0];
// The site only asks again every 30 seconds; here the page around it knows when something changed.
function refreshSite() { const w = $('#family').contentWindow; try { w.eval('typeof refresh === "function" && refresh()'); } catch { /* still loading */ } }
house.onchange = () => phone();

$('#btns').addEventListener('click', e => {
  const b = e.target.closest('[data-tap]'); if (!b) return;
  const id = b.dataset.tap, o = house.turn(id), t = house.tasks.find(x => x.id === id);
  if (o?.doneAt) { house.mark(id, house.today, false); delete fresh[id]; }
  else {
    house.mark(id, house.today, true, 'screen'); fresh[id] = performance.now() + 4000; happy = performance.now() + 2400;
    const left = house.due().some(x => house.turn(x.id)?.state === 'open');
    speak(left ? `Nice${t.who === 'all' ? '' : ', ' + house.person(t.who).name}!` : "That's everything. Great job!"); setTimeout(phone, 4050);
  }
  phone(); refreshSite();
});
$('#next').addEventListener('click', async () => {
  const to = upcoming(); if (!to || running) return;
  running = true;
  // Something due soon passes minute by minute; hours go by faster.
  while (house.now < to) { const left = to - house.now; for (let i = 0; i < Math.ceil(left / 40) && house.now < to; i++) minute(); phone(); await wait(50); }
  running = false; phone(); refreshSite();
});
setInterval(() => { if (!running && !talking && performance.now() > until) { const n = house.turns.length; minute(); phone(); if (house.turns.length !== n) refreshSite(); } }, 9000);

// Scripted talks. The steps shown are the ones of the real project: who decides is the model, who acts is the phone.
const LIST = () => { const t = house.due().filter(x => min(x.time) > house.now); return t.length ? `Next is ${t[0].title.toLowerCase()} for ${house.person(t[0].who).name}, at ${clock(min(t[0].time))}.` : 'Nothing else has a time today.'; };
const TALKS = [
  ["We're out of milk", { tool: 'add_shopping(milk)', where: 'phone', did: 'Saves it to the shopping list', reply: () => { if (!shopping.includes('milk')) shopping.push('milk'); return `Milk is on the list, with ${and(shopping.filter(x => x !== 'milk'))}.`; } }],
  ['Set a 3 minute timer', { tool: 'set_timer(3 min)', where: 'phone', did: 'Starts the countdown', reply: () => { timers.push(house.now + 3); return 'Three minutes, starting now.'; } }],
  ["What's next today?", { tool: 'get_list()', where: 'phone', did: 'Reads the list it keeps', reply: LIST }],
  ['Do I need a jacket?', { tool: 'weather()', where: 'mac', did: 'Asks Open-Meteo, with a rounded location', reply: () => 'Yes. It is 3 degrees now, and rain comes after lunch.' }],
  ['Tell me a story', { tool: 'tell_story()', where: 'mac', did: 'The local model makes it up', reply: () => 'Once, a small dinosaur was afraid of the dark. So the fireflies walked her home, and she slept.' }],
];
const HINT = '<li class="hint">Pick a phrase to see the path it takes between the phone and the Mac mini.</li>';
$('#trace').innerHTML = HINT;
$('#chips').innerHTML = TALKS.map(([t], i) => `<button data-talk="${i}">${esc(t)}</button>`).join('');
$('#chips').addEventListener('click', async e => {
  const b = e.target.closest('[data-talk]'); if (!b || talking) return;
  const [text, x] = TALKS[b.dataset.talk], step = (who, title, body) => $('#trace').insertAdjacentHTML('beforeend', `<li class="${who}"><b>${title}</b>${body}</li>`);
  talking = true; document.querySelectorAll('#chips button').forEach(c => c.disabled = true); $('#trace').innerHTML = ''; until = 0; happy = 0;
  listening = true; step('phone1', 'Phone hears', `“${esc(text)}”`); await wait(1300);
  listening = false; thinking = true; step('mac', 'Mac mini decides', `<code>${esc(x.tool)}</code>`); await wait(1000);
  step(x.where === 'phone' ? 'phone1' : 'mac', x.where === 'phone' ? 'Phone acts' : 'Mac mini acts', esc(x.did)); await wait(800);
  thinking = false; step('phone1', 'Phone answers', 'Out loud, with its own voice'); speak(x.reply());
  await wait(900); talking = false; document.querySelectorAll('#chips button').forEach(c => c.disabled = false);
});

const calm = matchMedia('(prefers-reduced-motion: reduce)');
let last = 0, seen = 0;
function frame(t) {
  const bs = $('#screen').classList.contains('busy'), now = performance.now();
  if (timers.length && house.now >= timers[0] && now > until) { timers.shift(); happy = now + 2500; speak('Your 3 minute timer is done!'); }
  face.set(listening || thinking ? 'listen' : now < happy ? 'happy' : now < until ? 'talk' : asleep(house.now) && !bs ? 'sleep' : 'awake');
  if (bs) face.look || face.watch(.6, 1); else if (thinking) face.look || face.watch(.7, -.6); else if (face.look) face.watch();
  const s = listening ? "I'm listening…" : now < until ? spoken : '';
  // While the head moves between the center and the top, the words wait: they would run over the face.
  $('#say').style.opacity = Math.abs(face.dock.v - face.dock.to) < .22 ? 1 : 0;
  if ($('#say').textContent !== s) $('#say').textContent = s;
  if (!calm.matches || t - seen > 400) { face.step(calm.matches ? .1 : (t - last) / 1000); face.draw(310, 668, Math.min(2, devicePixelRatio || 1)); seen = t; }
  last = t; requestAnimationFrame(frame);
}
phone(); requestAnimationFrame(frame);

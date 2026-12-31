'use strict';
// The family calendar. What appears is what the Mac mini saved: every change returns the new state.
const $ = s => document.querySelector(s), esc = s => String(s ?? '').replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`);
const DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'], LONG = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];
const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
const day = iso => new Date(iso + 'T12:00'), wd = iso => day(iso).getDay();
const iso = d => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, 0)}-${String(d.getDate()).padStart(2, 0)}`;
const plus = (s, n) => { const d = day(s); d.setDate(d.getDate() + n); return iso(d); };
const nice = s => `${DAYS[wd(s)]}, ${MONTHS[day(s).getMonth()].slice(0, 3)} ${day(s).getDate()}`;
const min = t => t ? +t.slice(0, 2) * 60 + +t.slice(3) : null, hhmm = m => `${String(Math.floor(m / 60)).padStart(2, 0)}:${String(m % 60).padStart(2, 0)}`;
const clock = m => `${Math.floor(m / 60) % 12 || 12}:${String(m % 60).padStart(2, 0)}`, ampm = m => `${clock(m)} ${m < 720 ? 'AM' : 'PM'}`;
const SCHOOL = [1, 2, 3, 4, 5], ALL = [0, 1, 2, 3, 4, 5, 6];
const COLORS = ['#8fb0ff', '#ffb27a', '#8be0a4', '#f3a6e0', '#ffe07a', '#d9e3e6'];
let D = null; // what came from the Mac mini
let TODAY = '';
const S = { view: 'cal', who: 'all', week: 0, weekend: false, day: '', more: false, glow: false, cell: null, form: null, toast: null, saved: null, pin: '', first: '', hasPin: true, pinMsg: '', busy: false, pick: null, sync: '', fresh: false, off: { name: '', from: '', back: '' }, np: { name: '', child: false } };
const GONE = { id: '', name: 'Removed', color: '#d9e3e6' };
const P = id => D.people.find(p => p.id === id) || GONE, R = id => D.tasks.find(r => r.id === id);
const isOff = d => D.off.some(o => d >= o.from && d < o.back);
const onDay = (r, d) => r.date ? r.date === d : r.days.includes(wd(d)) && !(r.skip && isOff(d));
const asleep = m => { const a = min(D.rules.sleepFrom), b = min(D.rules.sleepUntil); return a > b ? m >= a || m < b : m >= a && m < b; };
const turn = (id, d) => D.turns.find(t => t.task === id && t.date === d);
const tick = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 12.5l4.6 4.6L19 7.4" fill="none" stroke="currentColor" stroke-width="3.4" stroke-linecap="round" stroke-linejoin="round"/></svg>';

let sent = 0, seen = 0;
async function call(path, body) {
  let r, v = {}; const n = ++sent;
  try {
    r = await fetch('/api/' + path, body === undefined ? { cache: 'no-store' } : { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
    v = await r.json();
  } catch { throw new Error(body === undefined ? 'The Mac Mini is not answering.' : 'The Mac Mini is not answering. Nothing was saved.'); }
  if (r.status === 401) { S.view = 'pin'; S.hasPin = v.pin; S.pin = S.first = ''; throw Object.assign(new Error(''), { out: true }); }
  if (!r.ok) throw new Error(v.error || 'That did not work. Try again.');
  // A read that left before a change does not erase what the change brought.
  if (n < seen) return;
  seen = n; D = v; TODAY = D.today; S.day ||= TODAY;
}
// Sends a change and shows what was saved. Without an answer, nothing changes on screen.
async function send(path, body, said) {
  if (S.busy) return false;
  S.busy = true;
  try { await call(path, body); if (said) toast(said); follow(); return true; }
  catch (e) { if (!e.out) toast(e.message); return false; }
  finally { S.busy = false; }
}

const tag = id => `<span class="tag" style="--c:${P(id).color}">${esc(P(id).name)}</span>`;
const eyes = '<svg class="eyes" viewBox="0 0 44 26" aria-hidden="true"><rect x="2" y="1" width="17" height="24" rx="8"/><rect x="25" y="1" width="17" height="24" rx="8"/><g fill="#031018"><ellipse cx="11.5" cy="13.5" rx="4.6" ry="6.4"/><ellipse cx="34.5" cy="13.5" rx="4.6" ry="6.4"/></g></svg>';
const byTime = (a, b) => (min(a.time) ?? 9999) - (min(b.time) ?? 9999);
const monday = d => plus(d, -((wd(d) + 6) % 7));
const autoSay = t => t ? `it's time: ${t.trim().replace(/[.!]+$/, '').toLowerCase()}.` : '';
const repOf = r => r.date ? 'once' : r.days.length === 7 ? 'daily' : r.days.join() === SCHOOL.join() ? 'week' : 'some';
const listed = ds => ds.map(d => LONG[d]).join(', ').replace(/, ([^,]*)$/, ' and $1');
const when = r => ({ once: `on ${nice(r.date || TODAY)}`, daily: 'every day', week: 'Monday to Friday', some: `every ${listed(r.days)}` })[repOf(r)];
const blank = date => ({ id: '', who: S.who === 'all' ? '' : S.who, title: '', time: '07:30', days: [...SCHOOL], date: date || '', say: '', auto: true, until: '08:00', late: 'yes', tell: false, skip: true, wake: false });
const PARTS = [['Morning', m => m !== null && m < 720], ['Afternoon', m => m >= 720 && m < 1020], ['Evening', m => m >= 1020], ['Any time', m => m === null]];
const MARK = { yes: ['✓', 'Done'], late: ['✓', 'Done late'], no: ['✕', 'Not done'], mute: ['!', 'Milo could not speak'] };
const KIND = { done: 'yes', late: 'late', missed: 'no', mute: 'mute' };
const BY = { screen: "on Milo's screen", voice: 'by voice', site: 'on this site', milo: 'by Milo' };
const local = iso => +iso.slice(11, 13) * 60 + +iso.slice(14, 16);

const people = () => `<div class="people" role="group" aria-label="Whose calendar">${[{ id: 'all', name: 'Family', color: '#06222a' }, ...D.people.slice(0, -1)].map(p => `<button data-who="${p.id}" aria-pressed="${S.who === p.id}" style="--c:${p.color}"><i>${p.id === 'all' ? eyes : esc(p.name[0])}</i>${esc(p.name)}</button>`).join('')}</div>`;
const mine = r => S.who === 'all' || r.who === S.who || r.who === 'all';

// Does Milo have what is saved? The line says so, and the button sends it now.
const MARGIN = 20000;
function sync() {
  const at = D.milo && `${D.milo.slice(0, 10) === TODAY ? '' : nice(D.milo.slice(0, 10)) + ', '}${ampm(local(D.milo))}`, away = D.milo && new Date(D.now) - new Date(D.milo) > 36e5;
  const [k, t] = !D.milo ? ['wait', 'Saved on the Mac Mini. Milo starts using it after his next app update.']
    : S.sync === 'sending' ? ['wait', 'Sending to Milo…']
    : S.sync === 'none' ? ['off', `Milo did not answer. He gets it by himself as soon as he is on and on the Wi-Fi. Last contact: ${at}.`]
    : !D.miloHas ? ['wait', 'Milo does not have your last changes yet.']
    : away ? ['off', `Milo last checked at ${at}. Check if the phone is on.`]
    : ['ok', `Milo has everything. Checked at ${at}.`];
  return `<p class="${k}" role="status">${k === 'ok' ? tick : ''}<span>${t}</span></p><button class="quiet" data-push ${S.sync === 'sending' ? 'disabled' : ''}>Update Milo</button>`;
}
const showSync = () => { const b = $('#sync'); if (b) { const f = document.activeElement?.dataset?.push !== undefined; b.innerHTML = sync(); if (f) b.querySelector('button').focus({ preventScroll: true }); } };
let watch = 0;
// After saving or pressing the button, asks the Mac mini until Milo fetches it.
async function follow(push) {
  if (!D?.milo) { if (push) toast('Milo needs his app update before he can read the calendar.'); return; }
  const me = ++watch, from = Date.now(); let since = '';
  S.sync = 'sending'; showSync();
  try { if (push) { await call('push', {}); since = D.now; } } catch (e) { S.sync = ''; if (e.out) return site(true); showSync(); return toast(e.message); }
  // The phone may take half a minute to notice, depending on its version.
  while (me === watch && !(D.miloHas && (!since || D.milo >= since)) && Date.now() - from < 2 * MARGIN) {
    await new Promise(r => setTimeout(r, 1000));
    if (me === watch && !S.busy) try { await call('state'); } catch (e) { if (e.out) return site(true); break; }
  }
  if (me !== watch) return;
  const got = D.miloHas && (!since || D.milo >= since);
  S.sync = got ? '' : 'none'; showSync();
  if (push) toast(got ? 'Milo has the latest calendar.' : 'Milo did not answer yet.');
}

// ---- Time and date: everything visible, in big buttons. Two taps choose a time.
const PICKS = {
  time: { get: () => S.form.time, set: v => { const f = S.form, long = Math.max(5, min(f.until) - min(f.time)); f.time = v; f.until = hhmm(Math.min(1439, min(v) + long)); } },
  until: { get: () => S.form.until, set: v => { S.form.until = v; } },
  date: { get: () => S.form.date, set: v => { S.form.date = v; }, min: () => TODAY },
  offFrom: { get: () => S.off.from, set: v => { S.off.from = v; if (S.off.back <= v) S.off.back = plus(v, 1); }, min: () => TODAY },
  offBack: { get: () => S.off.back, set: v => { S.off.back = v; }, min: () => plus(S.off.from || TODAY, 1) },
  // Sleep is only saved when the person finishes choosing.
  sleepFrom: { get: () => S.pick?.v ?? D.rules.sleepFrom, set: v => { S.pick.v = v; }, save: true },
  sleepUntil: { get: () => S.pick?.v ?? D.rules.sleepUntil, set: v => { S.pick.v = v; }, save: true },
};
const pickValue = k => S.pick && S.pick.k !== k && PICKS[k].save ? D.rules[k] : PICKS[k].get();
const field = (k, label, kind = 'time') => { const v = pickValue(k), on = S.pick?.k === k; return `<div class="fld"><span id="l-${k}">${label}</span><button type="button" class="pk ${v ? '' : 'none'}" id="p-${k}" data-pick="${k}" data-kind="${kind}" aria-expanded="${on}" aria-labelledby="l-${k} p-${k}">${v ? kind === 'time' ? ampm(min(v)) : nice(v) : 'Choose a day'}</button></div>`; };
function picker(...keys) {
  if (!S.pick || !keys.includes(S.pick.k)) return '';
  const v = PICKS[S.pick.k].get();
  if (S.pick.kind === 'date') {
    const m = S.pick.m, first = `${m}-01`, lo = PICKS[S.pick.k].min(), n = new Date(+m.slice(0, 4), +m.slice(5), 0).getDate(), pad = (wd(first) + 6) % 7;
    return `<div class="picker" role="group" aria-label="Choose a day"><div class="wk"><button type="button" class="quiet" data-month="-1" aria-label="Previous month" ${m <= lo.slice(0, 7) ? 'disabled' : ''}>‹</button><strong>${MONTHS[+m.slice(5) - 1]} ${m.slice(0, 4)}</strong><button type="button" class="quiet" data-month="1" aria-label="Next month">›</button></div>
    <div class="month">${[1, 2, 3, 4, 5, 6, 0].map(d => `<span aria-hidden="true">${DAYS[d].slice(0, 2)}</span>`).join('')}${Array.from({ length: n }, (_, i) => { const d = plus(first, i); return `<button type="button" data-date="${d}" ${i ? '' : `style="grid-column:${pad + 1}"`} aria-pressed="${d === v}" class="${d === TODAY ? 'today' : ''}" aria-label="${LONG[wd(d)]}, ${MONTHS[day(d).getMonth()]} ${i + 1}" ${d < lo ? 'disabled' : ''}>${i + 1}</button>`; }).join('')}</div></div>`;
  }
  const t = min(v), h = Math.floor(t / 60), mm = t % 60, pm = h >= 12;
  const b = (to, on, text, label) => `<button type="button" data-at="${hhmm(to)}" aria-pressed="${on}" ${label ? `aria-label="${label}"` : ''}>${text}</button>`;
  return `<div class="picker" role="group" aria-label="Choose a time"><div class="ptop"><strong aria-live="polite">${ampm(t)}</strong><div class="half">${b(t % 720, !pm, 'AM')}${b(t % 720 + 720, pm, 'PM')}</div></div>
  <span class="cap">Hour</span><div class="twelve">${[12, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11].map(x => { const to = (x % 12 + (pm ? 12 : 0)) * 60 + mm; return b(to, to === t, x, `${x} o'clock`); }).join('')}</div>
  <span class="cap">Minutes</span><div class="twelve">${Array.from({ length: 12 }, (_, i) => i * 5).map(x => b(h * 60 + x, x === mm, ':' + String(x).padStart(2, 0), `${x} minutes`).replace('data-at', 'data-end="1" data-at')).join('')}</div>
  <div class="pend"><button type="button" class="quiet" data-at="${hhmm((t + 1439) % 1440)}" aria-label="One minute earlier">− 1 min</button><button type="button" class="quiet" data-at="${hhmm((t + 1) % 1440)}" aria-label="One minute later">+ 1 min</button><button type="button" class="main" data-ok>OK</button></div></div>`;
}
async function closePick() {
  const p = S.pick; S.pick = null;
  if (p && PICKS[p.k].save && p.v && p.v !== D.rules[p.k]) await send('rules', { ...D.rules, [p.k]: p.v }, 'Saved.');
}
function calendar() {
  const start = plus(monday(TODAY), 7 * S.week), ds = (S.weekend ? [0, 1, 2, 3, 4, 5, 6] : [0, 1, 2, 3, 4]).map(i => plus(start, i));
  if (!ds.includes(S.day)) S.day = ds.includes(TODAY) ? TODAY : ds[0];
  const all = D.tasks.filter(mine);
  // A past day shows that day's copy; a task created later appears only as an outline.
  const at = d => {
    const xs = all.filter(r => onDay(r, d)).map(r => { const t = turn(r.id, d); return t && d < TODAY ? { ...r, title: t.title, time: t.time, who: t.who } : r; });
    if (d < TODAY) D.turns.filter(t => t.date === d && !xs.some(r => r.id === t.task) && mine(t)).forEach(t => xs.push({ ...t, id: t.task }));
    return xs.sort(byTime);
  };
  const card = (r, d) => { const t = turn(r.id, d), k = t && KIND[t.state], old = d < TODAY && !k;
    return `<button class="ev ${old ? 'old' : ''} ${r.id === S.saved && S.glow ? 'glow' : ''}" data-edit="${r.id}" data-on="${d}" style="--c:${P(r.who).color}"><span class="t">${r.time ? ampm(min(r.time)) : 'Any time'}${k ? `<i class="m ${k}" title="${MARK[k][1]}">${MARK[k][0]}<span class="sr">${MARK[k][1]}</span></i>` : t?.state === 'open' ? '<em>Now</em>' : ''}</span><b>${esc(r.title)}</b>${S.who === 'all' || r.who === 'all' ? `<span class="n">${esc(P(r.who).name)}</span>` : ''}</button>`; };
  const used = PARTS.filter(([, t]) => ds.some(d => at(d).some(r => t(min(r.time)))));
  const m = s => MONTHS[day(s).getMonth()].slice(0, 3), wk = plus(start, 5), hidden = new Set([...at(wk), ...at(plus(start, 6))].map(r => r.id)).size;
  return `<div class="tools2"><div class="wk"><button class="quiet" data-week="-1" aria-label="Previous week">‹</button><h2>${m(start)} ${day(start).getDate()} to ${m(ds.at(-1))} ${day(ds.at(-1)).getDate()}</h2><button class="quiet" data-week="1" aria-label="Next week">›</button>${S.week ? '<button class="quiet" data-week="0">This week</button>' : ''}</div>
    <button class="quiet" data-weekend aria-expanded="${S.weekend}">${S.weekend ? 'Hide weekend' : `Show weekend (${hidden})`}</button></div>
  <div class="strip" role="group" aria-label="Day">${ds.map(d => `<button data-day1="${d}" aria-pressed="${d === S.day}">${DAYS[wd(d)]}<b>${day(d).getDate()}</b><small>${at(d).length}</small></button>`).join('')}</div>
  <div class="cal" style="--n:${ds.length}">${ds.map((d, i) => `<div class="dh c ${d === S.day ? 'sel' : ''} ${d === TODAY ? 'now' : ''}" style="grid-column:${i + 1};grid-row:1"><b>${LONG[wd(d)]}</b><span>${day(d).getDate()}${d === TODAY ? ', today' : ''}</span></div>`).join('')}
  ${used.map(([n, t], k) => `<h3 style="grid-row:${2 + k * 2}">${n}</h3>` + ds.map((d, i) => { const ev = at(d).filter(r => t(min(r.time))); return `<div class="cell c ${d === S.day ? 'sel' : ''} ${d === TODAY ? 'now' : ''} ${ev.length ? '' : 'mt'}" style="grid-column:${i + 1};grid-row:${3 + k * 2}">${ev.map(r => card(r, d)).join('')}</div>`; }).join('')).join('')}
  ${ds.map((d, i) => `<div class="c add1 ${d === S.day ? 'sel' : ''} ${d === TODAY ? 'now' : ''}" style="grid-column:${i + 1};grid-row:${2 + used.length * 2}">${isOff(d) ? '<p>Day off</p>' : ''}${d < TODAY ? '' : `<button data-add="${d}" aria-label="Add a task on ${nice(d)}">+ Add</button>`}</div>`).join('')}</div>`;
}
const opt = (v, cur, t) => `<option value="${v}" ${v === cur ? 'selected' : ''}>${t}</option>`;
function panel() {
  const f = S.form; if (!f) return '';
  const t = min(f.time), late = t !== null && asleep(t), rep = f.rep ??= repOf(f), o = f.id && f.day && turn(f.id, f.day), can = !!o, did = o && !!o.doneAt, on = f.day === TODAY ? 'today' : `on ${nice(f.day || TODAY)}`;
  return `<div class="veil ${S.fresh ? 'in' : ''}" data-veil><form id="form" class="panel" novalidate role="dialog" aria-modal="true" aria-labelledby="f-head"><div class="ph"><h2 id="f-head">${f.id ? 'Edit task' : f.who ? `New task for ${esc(f.who === 'all' ? 'everyone' : P(f.who).name)}` : 'New task'}</h2><button type="button" class="quiet x" data-close aria-label="Close">✕</button></div><div class="pbody">
  ${can ? `<button type="button" class="quiet" data-${did ? 'undo' : 'done'}="${f.id}">${did ? `Done at ${ampm(local(o.doneAt))}. Undo` : f.day === TODAY ? 'Mark done for today' : `Mark done ${on}`}</button>` : ''}
  ${S.who === 'all' || f.id ? `<fieldset><legend>Who?</legend><div class="chips">${D.people.map(p => `<button type="button" data-f="who" data-v="${p.id}" aria-pressed="${f.who === p.id}" style="--c:${p.color}">${esc(p.name)}</button>`).join('')}</div></fieldset>` : ''}
  <label for="f-title">What?<input id="f-title" data-i="title" value="${esc(f.title)}" maxlength="48" placeholder="Feed the fish" autocomplete="off"></label>
  <fieldset><legend>How often?</legend><div class="reps">${[['daily', 'Every day'], ['week', 'Monday to Friday'], ['some', 'Some days'], ['once', 'Just once']].map(([k, n]) => `<button type="button" data-rep="${k}" aria-pressed="${rep === k}">${n}</button>`).join('')}</div>
  ${rep === 'some' ? `<div class="days">${[1, 2, 3, 4, 5, 6, 0].map(d => `<button type="button" data-day="${d}" aria-pressed="${f.days.includes(d)}" aria-label="${LONG[d]}">${DAYS[d]}</button>`).join('')}</div>` : ''}
  ${rep === 'once' ? field('date', 'Day', 'date') + picker('date') : ''}</fieldset>
  ${f.time ? `<div class="two">${field('time', 'Remind at')}${field('until', 'Until')}</div>${picker('time', 'until')}<button type="button" class="link1" data-f="time" data-v="">No set time</button>
  <label for="f-late">If it is not done by ${ampm(min(f.until))}<select id="f-late" data-s="late">${[['yes', 'Remind once later that day'], ['ask', 'Only say it was not checked'], ['no', 'Drop it, too late to matter']].map(([v, n]) => opt(v, f.late, n)).join('')}</select></label>` : `<div class="tm2"><p>No set time. Milo says it when he sees the person.</p><button type="button" class="quiet" data-f="time" data-v="07:30">Set a time</button></div>`}
  ${late ? `<label class="check warn" for="f-wake"><input type="checkbox" id="f-wake" data-c="wake" ${f.wake ? 'checked' : ''}>Milo is asleep at this time. Wake him up for this one</label>` : ''}
  <details id="more" ${S.more ? 'open' : ''}><summary>More options</summary><div class="fields">
  <label for="f-say">What Milo says<textarea id="f-say" data-i="say" rows="2" maxlength="140">${esc(f.auto ? autoSay(f.title) : f.say)}</textarea></label>
  ${rep !== 'once' ? `<label class="check" for="f-skip"><input type="checkbox" id="f-skip" data-c="skip" ${f.skip ? 'checked' : ''}>Skip on days off</label>` : ''}
  <label class="check" for="f-tell"><input type="checkbox" id="f-tell" data-c="tell" ${f.tell ? 'checked' : ''}>Tell a grown-up if it was not done</label></div></details></div>
  <div class="pfoot"><p class="err" id="err" role="alert"></p><div class="acts"><button class="main" type="submit">Save</button>${f.id ? '<button type="button" class="quiet" data-del>Delete</button>' : '<button type="button" class="quiet" data-close>Cancel</button>'}</div></div></form></div>`;
}
const vCal = () => `<div id="sync">${sync()}</div><div class="calhead">${people()}<button class="main" data-add="">+ Add task${S.who === 'all' ? '' : ` for ${esc(P(S.who).name)}`}</button></div><div id="calbox">${calendar()}</div>`;

function vHistory() {
  const ds = [-6, -5, -4, -3, -2, -1, 0].map(n => plus(TODAY, n)), ts = D.turns.filter(t => t.date >= ds[0] && KIND[t.state] && mine(t));
  const rows = [...new Map(ts.map(t => [t.task, t])).values()].sort(byTime);
  const [cid, cd] = S.cell || [], c = ts.find(t => t.task === cid && t.date === cd);
  const talk = c && [c.calls.length ? `Milo reminded at ${c.calls.map(t => ampm(min(t))).join(', ')}.` : c.state === 'mute' ? `Milo did not speak${c.note ? `: ${c.note}` : '. He may have been off or without Wi-Fi'}. Nobody was reminded.` : '',
    c.doneAt ? `Marked done ${c.doneAt.slice(0, 10) === cd ? '' : `on ${nice(c.doneAt.slice(0, 10))} `}at ${ampm(local(c.doneAt))} ${BY[c.by] || ''}.` : c.state === 'missed' ? 'Nobody marked it as done.' : ''].filter(Boolean).join(' ');
  return `${people()}<h2>Last 7 days</h2>${rows.length ? `
  <div class="scroll"><table class="hist"><thead><tr><th scope="col">Task</th>${ds.map(d => `<th scope="col">${DAYS[wd(d)]}<br>${day(d).getDate()}</th>`).join('')}</tr></thead><tbody>${rows.map(r => `<tr><th scope="row">${esc(r.title)}<br>${tag(r.who)}</th>${ds.map(d => { const x = ts.find(t => t.task === r.task && t.date === d), k = x && KIND[x.state]; return `<td>${x ? `<button class="m ${k}" data-cell="${r.task}|${d}" aria-pressed="${r.task === cid && d === cd}" aria-label="${esc(r.title)}, ${nice(d)}: ${MARK[k][1]}">${MARK[k][0]}</button>` : ''}</td>`; }).join('')}</tr>`).join('')}</tbody></table></div>
  <p class="keys">${Object.entries(MARK).map(([k, v]) => `<span><i class="m ${k}">${v[0]}</i>${v[1]}</span>`).join('')}</p>
  ${c ? `<div class="detail" aria-live="polite"><strong>${esc(c.title)}, ${nice(cd)}</strong><p>${esc(talk)}</p></div>` : '<p>Tap a mark to see what happened.</p>'}` : '<p>Nothing to show yet. Each task gets a mark here once its time passes or someone does it.</p>'}`;
}
function vFamily() {
  const r = D.rules;
  return `<div id="sync">${sync()}</div><h2>People and rules</h2><div class="cols"><section><h3>Names and colors</h3>${D.people.map(p => `<div class="person"><input id="name-${p.id}" data-name="${p.id}" value="${esc(p.name)}" aria-label="Name" maxlength="24"><div class="dots" role="group" aria-label="Color for ${esc(p.name)}">${COLORS.map((c, i) => `<button style="--c:${c}" data-color="${p.id}|${c}" aria-pressed="${p.color === c}" aria-label="Color ${i + 1}">${p.color === c ? tick : ''}</button>`).join('')}</div>${p.id === 'all' ? '' : `<button class="rm" data-delperson="${p.id}" aria-label="Remove ${esc(p.name)}">Remove</button>`}</div>`).join('')}
  <form id="newperson" class="add" novalidate><label for="np-name">Add a person<input id="np-name" data-np="name" value="${esc(S.np.name)}" maxlength="24" placeholder="Name" autocomplete="off"></label><label class="check" for="np-child"><input type="checkbox" id="np-child" data-np="child" ${S.np.child ? 'checked' : ''}>Child</label><button class="quiet" type="submit">Add person</button></form></section>
  <section><h3>Days off</h3><p>Tasks marked “Skip on days off” stay quiet on these days.</p>${D.off.map(o => `<div class="off"><span><strong>${esc(o.name)}</strong><br>${nice(o.from)}, back on ${nice(o.back)}</span><button class="quiet" data-deloff="${o.id}">Remove</button></div>`).join('') || '<p>None planned.</p>'}
  <label for="off-n">What is it?<input id="off-n" data-offname value="${esc(S.off.name)}" maxlength="40" placeholder="March break" autocomplete="off"></label><div class="two">${field('offFrom', 'First day off', 'date')}${field('offBack', 'Back on', 'date')}</div>${picker('offFrom', 'offBack')}<button class="quiet" data-addoff>Add days off</button>
  <h3>Milo sleeps</h3><div class="two">${field('sleepFrom', 'From')}${field('sleepUntil', 'Until')}</div>${picker('sleepFrom', 'sleepUntil')}
  <h3>How much Milo insists</h3><div class="two"><label for="r-calls">Calls at the time<select id="r-calls" data-r="calls">${[1, 2, 3].map(v => opt(v, r.calls, v === 1 ? 'Once' : v + ' times')).join('')}</select></label><label for="r-gap">Minutes between<select id="r-gap" data-r="gap">${[2, 3, 5].map(v => opt(v, r.gap, v)).join('')}</select></label></div><label for="r-n">Later, when Milo sees the person<select id="r-n" data-r="nudges">${[[0, 'Never remind'], [1, 'Remind once a day'], [2, 'Once in the morning, once after noon']].map(([v, n]) => opt(v, r.nudges, n)).join('')}</select></label></section></div>`;
}
function vPin() {
  const t = S.hasPin ? ['Family PIN', 'Only once on this device.'] : S.first ? ['Type it again', 'Just to be sure.'] : ['Choose a family PIN', '4 numbers. The family uses it once on each phone or computer.'];
  return `<div class="pin">${eyes}<h2>${t[0]}</h2><p>${t[1]}</p><p class="err" role="alert">${esc(S.pinMsg)}</p><div class="four" role="img" aria-label="${S.pin.length} of 4 digits">${[0, 1, 2, 3].map(i => `<i class="${i < S.pin.length ? 'on' : ''}"></i>`).join('')}</div><div class="keys9">${[1, 2, 3, 4, 5, 6, 7, 8, 9, '', 0, 'x'].map(k => k === '' ? '<span></span>' : `<button data-key="${k}" ${k === 'x' ? 'aria-label="Delete digit"' : ''}>${k === 'x' ? '⌫' : k}</button>`).join('')}</div></div>`;
}

function site(top) {
  const V = { cal: vCal, history: vHistory, family: vFamily, pin: vPin }, v = S.view;
  if (!D && v !== 'pin') { $('#site').innerHTML = `<div class="body"><div class="pin">${eyes}<h2>The Mac Mini is not answering</h2><p>Check that it is on and that you are on the home Wi-Fi.</p><button class="main" data-retry>Try again</button></div></div>`; return; }
  const y = $('.pbody')?.scrollTop || 0, modal = v === 'cal' && !!S.form;
  $('#site').innerHTML = `<div class="page" ${modal ? 'inert' : ''}>` + (v !== 'pin' ? `<header><span class="logo">${eyes}Milo</span><nav aria-label="Site">${[['cal', 'Calendar'], ['history', 'History'], ['family', 'People']].map(([k, n]) => `<button data-go="${k}" ${k === v ? 'aria-current="page"' : ''}>${n}</button>`).join('')}</nav></header>` : '') + `<main class="body">${V[v]()}</main></div>${modal ? panel() : ''}<div id="toast"></div>`;
  document.documentElement.classList.toggle('still', modal); S.fresh = false;
  if (modal) $('.pbody').scrollTop = y;
  showToast(); if (top) scrollTo(0, 0);
}
let tt = 0;
function showToast() { const b = $('#toast'); if (b) b.innerHTML = S.toast ? `<div class="toast" role="status">${esc(S.toast.t)}${S.toast.id ? `<button data-restore="${S.toast.id}">Undo</button>` : ''}</div>` : ''; }
function toast(t, id) { S.toast = { t, id }; showToast(); clearTimeout(tt); tt = setTimeout(() => { S.toast = null; S.glow = false; showToast(); }, 7000); }
const shape = () => JSON.stringify({ ...S.form, rep: 0 });
function openForm(f) { S.form = f; S.more = false; S.pick = null; S.fresh = true; S.toast = null; S.form.start = ''; S.form.start = shape(); }
const touched = () => { const a = S.form.start; S.form.start = ''; const b = shape(); S.form.start = a; return a !== b; };
function closeForm() { const id = S.form.id, on = S.form.day, d = S.form.from; S.form = S.pick = null; site(); (id ? [...document.querySelectorAll('.ev')].find(x => x.dataset.edit === id && x.dataset.on === on) : document.querySelector(`[data-add="${d}"]`))?.focus({ preventScroll: true }); }

async function digit(k) {
  if (S.busy) return;
  S.pinMsg = ''; S.pin = k === 'x' ? S.pin.slice(0, -1) : (S.pin + k).slice(0, 4);
  if (S.pin.length < 4) return site();
  const pin = S.pin; S.pin = '';
  if (!S.hasPin && !S.first) { S.first = pin; return site(); }
  if (!S.hasPin && S.first !== pin) { S.first = ''; S.pinMsg = 'The two were different. Choose again.'; return site(); }
  S.busy = true;
  try { await call('pin', { pin }); S.view = 'cal'; S.first = ''; } catch (e) { S.pinMsg = e.message; S.first = ''; }
  S.busy = false; site(true);
}
addEventListener('keydown', e => {
  if (e.key === 'Escape' && S.pick) { const k = S.pick.k; closePick().then(() => { site(); $('#p-' + k)?.focus(); }); }
  else if (e.key === 'Escape' && S.form && !S.busy) closeForm();
  if (S.view === 'pin' && !e.metaKey && !e.ctrlKey && (/^\d$/.test(e.key) || e.key === 'Backspace')) { e.preventDefault(); digit(e.key === 'Backspace' ? 'x' : e.key); }
});

$('#site').addEventListener('click', async e => {
  // Tapping outside only closes what was not touched: a wrong tap does not erase what was written.
  if ('veil' in e.target.dataset && !S.busy && !touched()) return closeForm();
  const b = e.target.closest('button'); if (!b || b.type === 'submit' && b.form) return;
  const d = b.dataset, f = S.form; let top = false, focus = '';
  if (d.key) return digit(d.key);
  if ('retry' in d) return refresh();
  if ('push' in d) return follow(true);
  if ('close' in d) return closeForm();
  if (d.pick) {
    const k = d.pick, open = S.pick?.k === k; await closePick();
    if (!open) { S.pick = { k, kind: d.kind }; if (d.kind === 'date') S.pick.m = (PICKS[k].get() || PICKS[k].min()).slice(0, 7); }
    site(); $('#p-' + k)?.focus({ preventScroll: true }); if (S.pick) $('.picker').scrollIntoView({ block: 'nearest' }); return;
  }
  if (d.at || d.date || 'ok' in d) {
    const k = S.pick.k; if (d.at || d.date) PICKS[k].set(d.at || d.date);
    // The minutes and the day are the last tap: it closes by itself.
    if (d.end || d.date || 'ok' in d) { await closePick(); focus = '#p-' + k; }
  }
  else if (d.month) { const x = day(S.pick.m + '-01'); x.setMonth(x.getMonth() + +d.month); S.pick.m = iso(x).slice(0, 7); }
  else if (d.go) { top = true; await closePick(); S.form = null; S.view = d.go; }
  else if ('add' in d) { openForm({ ...blank(d.add), from: d.add }); if (d.add) S.day = d.add; focus = '#f-title'; }
  else if (d.edit) { const r = R(d.edit); if (!r) { S.view = 'history'; S.cell = [d.edit, d.on]; top = true; } else { openForm({ ...r, days: r.days.length ? [...r.days] : [...SCHOOL], auto: false, day: d.on, lateSet: true }); focus = '.panel .x'; } }
  else if (d.who) { S.who = d.who; S.form = null; }
  else if (d.week) S.week = d.week === '0' ? 0 : S.week + +d.week;
  else if ('weekend' in d) S.weekend = !S.weekend;
  else if (d.day1) S.day = d.day1;
  else if (d.done || d.undo) { if (await send('mark', { task: d.done || d.undo, date: f.day, done: !!d.done }, d.done ? 'Marked as done.' : 'Not done anymore.')) S.form = null; }
  else if (d.cell) S.cell = d.cell.split('|');
  else if (d.rep) { S.pick = null; f.rep = d.rep; f.date = d.rep === 'once' ? f.date || (S.day >= TODAY ? S.day : TODAY) : ''; if (d.rep === 'daily') f.days = [...ALL]; if (d.rep === 'week') f.days = [...SCHOOL]; if (d.rep === 'some') f.days = [wd(S.day || TODAY)]; if (d.rep !== 'once') f.skip = d.rep === 'week'; }
  else if (d.f) { f[d.f] = d.v; if (d.f === 'time') { S.pick = null; if (d.v && !(f.until > d.v)) f.until = hhmm(min(d.v) + 30); } }
  else if (d.day) { const n = +d.day; f.days = f.days.includes(n) ? f.days.filter(x => x !== n) : [...f.days, n].sort(); }
  else if ('del' in d) { const r = R(f.id); if (await send('task/delete', { id: f.id })) { S.form = null; toast(`“${r.title}” deleted.`, r.id); } }
  else if (d.restore) await send('task/restore', { id: d.restore }, 'It is back.');
  else if (d.color) { const [i, color] = d.color.split('|'); await send('person', { ...P(i), color }); }
  else if (d.delperson) { const n = P(d.delperson).name; await send('person/delete', { id: d.delperson }, `${n} removed.`); if (!D.people.some(p => p.id === S.who)) S.who = 'all'; }
  else if (d.deloff) await send('dayoff/delete', { id: d.deloff }, 'Days off removed.');
  else if ('addoff' in d) { S.pick = null; if (!await send('dayoff', S.off, 'Days off saved.')) return site(); S.off = { name: '', from: '', back: '' }; }
  else return;
  const key = Object.entries(d)[0]; site(top);
  if (focus) $(focus)?.focus({ preventScroll: true });
  else if (!top && key) [...document.querySelectorAll('#site button')].find(x => x.dataset[key[0]] === key[1])?.focus({ preventScroll: true });
});
$('#site').addEventListener('input', e => {
  const t = e.target, d = t.dataset, f = S.form;
  if (d.i) { f[d.i] = t.value; if (d.i === 'say') f.auto = false;
    if (d.i === 'title') { if (!f.lateSet && f.time) { f.late = /medicin|pill|vitamin|meds/i.test(f.title) ? 'ask' : 'yes'; $('#f-late').value = f.late; } $('#err').textContent = ''; if (f.auto) $('#f-say').value = autoSay(f.title); } }
  else if (d.np) S.np[d.np] = d.np === 'child' ? t.checked : t.value;
  else if ('offname' in d) S.off.name = t.value;
  else if (d.s) { f[d.s] = t.value; f.lateSet = true; }
  else if (d.c) f[d.c] = t.checked;
});
$('#site').addEventListener('change', async e => {
  const t = e.target, d = t.dataset;
  if (d.name) { await send('person', { ...P(d.name), name: t.value }, 'Name saved.'); site(); }
  else if (d.r) { if (!t.value) return; await send('rules', { ...D.rules, [d.r]: +t.value }, 'Saved.'); site(); }
  else return;
  document.getElementById(t.id)?.focus({ preventScroll: true });
});
$('#site').addEventListener('toggle', e => { if (e.target.id === 'more') S.more = e.target.open; }, true);
$('#site').addEventListener('submit', async e => {
  e.preventDefault();
  if (e.target.id === 'newperson') { const { name, child } = S.np; if (await send('person', { name, role: child ? 'child' : 'adult' }, `${name.trim()} added.`)) { S.np = { name: '', child: false }; site(); } return; }
  const f = S.form, err = $('#err'); if (S.busy) return;
  f.title = f.title.trim();
  if (!f.who) { err.textContent = 'Choose who it is for.'; return; }
  if (!f.title) { err.textContent = 'Write what needs to be done.'; return $('#f-title').focus(); }
  if (!f.date && !f.days.length) { err.textContent = 'Pick at least one day.'; return; }
  if (f.time && f.until <= f.time) { err.textContent = 'The end must be after the reminder time.'; return $('#p-until').focus(); }
  const { id, who, title, time, until, days, date, late, tell, skip, wake } = f, r = { id, who, title, time, until, days, date, late, tell, skip, wake, say: f.auto || !f.say.trim() ? autoSay(title) : f.say.trim() };
  const before = new Set(D.tasks.map(x => x.id));
  S.busy = true; $('#form .main').textContent = 'Saving…';
  try { await call('task', r); } catch (x) { if (x.out) return site(true); $('#err').textContent = x.message; $('#form .main').textContent = 'Save'; return; } finally { S.busy = false; }
  S.saved = id || D.tasks.find(x => !before.has(x.id))?.id; S.glow = true; S.form = S.pick = null;
  if (!date && !days.some(d => SCHOOL.includes(d))) S.weekend = true;
  if (S.day < TODAY || !onDay(r, S.day)) {
    const next = Array.from({ length: 14 }, (_, i) => plus(TODAY, i)).find(x => onDay(r, x)) || date;
    if (next) { S.day = next; S.week = Math.round((day(monday(next)) - day(monday(TODAY))) / 6048e5); }
  }
  const at = `${when(r)}${time ? ' at ' + ampm(min(time)) : ''}`, name = who === 'all' ? 'everyone' : P(who).name;
  toast(D.milo ? `Saved. Milo reminds ${name} ${at}.` : `Saved for ${name}, ${at}.`); site(); follow();
  const g = [...document.querySelectorAll('.ev.glow')].find(x => x.offsetParent); if (g) g.scrollIntoView({ block: 'nearest' });
});

// Someone else may have changed something, or Milo recorded a finished task: the page refreshes when nobody is typing.
async function refresh() {
  try { await call('state'); } catch (e) { if (!e.out && D) return; }
  if (!S.form && !S.pick && !['INPUT', 'SELECT'].includes(document.activeElement?.tagName)) site();
}
setInterval(() => { if (!document.hidden && !S.form && !S.pick && S.view !== 'pin' && !S.busy) refresh(); }, 30000);
document.addEventListener('visibilitychange', () => { if (!document.hidden && !S.form && !S.pick && S.view !== 'pin' && !S.busy) refresh(); });
refresh();

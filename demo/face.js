// Milo's face, ported from Rosto.kt, Contorno.kt and PintorDoRosto.kt: same measures, springs and timings.
const NEUTRAL = { upL: 1, upR: 1, loL: 1, loR: 1, tiltL: 0, tiltR: 0, shutL: 0, shutR: 0, sizeL: 1, sizeR: 1, curve: 0, pupil: 1, glow: 1, rot: 0, high: 0, mCurve: .28, mOpen: 0, mWide: 1, mTilt: 0, r: .42, g: .91, b: 1 };
const SPRING = { upL: [5, .72], upR: [4.8, .72], loL: [4.5, .75], loR: [4.3, .75], tiltL: [4, .7], tiltR: [4, .7], shutL: [3.4, .9], shutR: [3.2, .9], sizeL: [3.6, .52], sizeR: [3.5, .52], curve: [4, .65], pupil: [2.8, .72], glow: [1.6, 1], rot: [1.8, .6], high: [2.2, .6], mCurve: [3.8, .6], mOpen: [9, .8], mWide: [4.2, .65], mTilt: [3, .65], r: [1.4, 1], g: [1.4, 1], b: [1.4, 1] };
const MOOD = {
  sleep: { pace: .38, breath: .02, still: 1, gy: .25, to: { shutL: 1, shutR: 1, glow: .3, high: .045, rot: 2.5, sizeL: .95, sizeR: .95, mCurve: .14, mWide: .55, r: .4, g: .62, b: 1 } },
  awake: { ax: .6, ay: .3, min: .6, max: 2.4, to: {} },
  listen: { ax: .1, ay: .07, min: .9, max: 2.6, to: { sizeL: 1.07, sizeR: 1.05, pupil: 1.16, rot: 5, glow: 1.12, mWide: .62, mCurve: .2, g: 1, b: .86 } },
  talk: { ax: .32, ay: .14, min: .7, max: 2.2, to: { glow: 1.08, mCurve: .22, mWide: .9 } },
  happy: { ax: .3, ay: .1, min: .8, max: 2, pace: 1.15, dip: 1, to: { upL: .6, upR: .6, loL: -.24, loR: -.24, curve: .3, sizeL: 1.06, sizeR: 1.06, pupil: 0, glow: 1.2, high: -.012, mCurve: .85, mWide: 1.25, mOpen: .22, r: 1, g: .84, b: .46 } },
  worry: { gy: .18, ax: .45, ay: .14, min: .35, max: 1.2, pace: .85, to: { tiltL: .62, tiltR: .62, loL: .86, loR: .86, pupil: 1.08, glow: .86, mCurve: -.5, mWide: .72, r: .6, g: .74, b: 1 } }
};
const rnd = (a, b) => a + Math.random() * (b - a), clamp = (v, a, b) => Math.min(b, Math.max(a, v));

class Spring {
  constructor(v, f, z) { this.v = this.to = v; this.f = f; this.z = z; this.s = 0; }
  step(dt, pace = 1) {
    const w = 2 * Math.PI * this.f * pace, z = clamp(this.z, .05, 1), x0 = this.v - this.to, e = Math.exp(-z * w * dt);
    if (z > .999) { const b = this.s + w * x0; this.v = this.to + (x0 + b * dt) * e; this.s = (b - w * (x0 + b * dt)) * e; return; }
    const d = w * Math.sqrt(1 - z * z), b = (this.s + z * w * x0) / d, c = Math.cos(d * dt), s = Math.sin(d * dt);
    this.v = this.to + e * (x0 * c + b * s); this.s = e * ((b * d - z * w * x0) * c - (x0 * d + z * w * b) * s);
  }
}

const N = 49, XS = Array.from({ length: N }, (_, i) => -Math.cos(Math.PI * i / (N - 1))), THICK = .055;

class Face {
  constructor(canvas) {
    this.cv = canvas; this.c = canvas.getContext('2d');
    this.m = {}; for (const k in NEUTRAL) this.m[k] = new Spring(NEUTRAL[k], ...SPRING[k]);
    this.gx = new Spring(0, 9.5, .84); this.gy = new Spring(0, 9.5, .84);
    this.fx = new Spring(0, 2.1, .7); this.fy = new Spring(0, 2.1, .7);
    this.dock = new Spring(0, .62, .8);        // 0: big face in the center. 1: smaller, at the top left.
    this.scale = new Spring(.74, 1.2, .9);
    this.mood = 'awake'; this.t = 0; this.since = 0; this.dip = 0; this.nextLook = .5; this.nextBlink = 2; this.blink = null;
    this.phase = 0; this.period = 4.8; this.syl = 0; this.nextSyl = 0; this.left = 6; this.look = null; this.turn = 35; this.yaw = new Spring(0, .9, .75); this.seed = rnd(0, 100);
  }
  set(m) { if (m === this.mood) return; this.mood = m; this.since = this.t; this.dip = MOOD[m].dip ? this.t + .13 : 0; this.nextLook = this.t + rnd(.05, .18); this.nextSyl = this.t + .15; this.syl = 0; }
  watch(x, y) { this.look = x === undefined ? null : [x, y]; this.nextLook = this.t; }
  step(dt) {
    dt = clamp(dt, 0, .1); this.t += dt;
    const o = MOOD[this.mood], m = this.m, t = this.t;
    for (const k in m) m[k].to = o.to[k] ?? NEUTRAL[k];
    if (t < this.dip) { m.sizeL.to = m.sizeR.to = .88; m.upL.to = m.upR.to = .7; m.loL.to = m.loR.to = .74; m.high.to = .028; m.mWide.to = .7; m.mOpen.to = 0; }
    if (this.mood === 'talk') {
      if (t >= this.nextSyl) {
        if (this.left-- > 0) { this.syl = this.syl > .3 ? rnd(.06, .24) : rnd(.34, .66); this.nextSyl = t + rnd(.075, .16); }
        else { this.syl = 0; this.left = Math.floor(rnd(5, 13)); this.nextSyl = t + rnd(.28, .7); }
      }
      m.mOpen.to = this.syl; m.mWide.to = .98 - this.syl * .5; m.upL.to = m.upR.to = 1 + this.syl * .06; m.high.to = -this.syl * .014;
    }
    if (t >= this.nextLook) {
      if (o.still) { this.gx.to = 0; this.gy.to = o.gy; this.nextLook = t + .5; }
      else if (this.look && Math.random() < .88) { this.gx.to = this.look[0] + rnd(-.05, .05); this.gy.to = this.look[1] + rnd(-.04, .04); this.nextLook = t + rnd(.6, 2.2); }
      else { this.gx.to = (rnd(-1, 1) + rnd(-1, 1)) / 2 * o.ax * 1.3; this.gy.to = (o.gy || 0) + (rnd(-1, 1) + rnd(-1, 1)) / 2 * o.ay * 1.3; this.nextLook = t + rnd(o.min, o.max); }
    }
    if (this.blink && t - this.blink.at > this.blink.dur) this.blink = null;
    if (!this.blink && t >= this.nextBlink) {
      if (o.still) this.nextBlink = t + .5;
      else { const a = rnd(.07, .1), b = rnd(.16, .24), d = rnd(.01, .02), L = Math.random() < .5; this.blink = { at: t, a, b, dl: L ? d : 0, dr: L ? 0 : d, dur: a + .03 + b + d }; this.nextBlink = t + (Math.random() < .16 ? a + b + .15 : rnd(2, 7)); }
    }
    const pace = t < this.dip ? 1.6 : (o.pace || 1);
    for (const k in m) m[k].step(dt, k === 'mOpen' ? 1 : pace);
    this.gx.step(dt); this.gy.step(dt); this.fx.to = this.gx.to; this.fy.to = this.gy.to; this.fx.step(dt); this.fy.step(dt);
    this.dock.step(dt); this.scale.step(dt); this.yaw.to = this.dock.to * this.turn; this.yaw.step(dt);
    this.phase += dt / this.period; if (this.phase >= 1) { this.phase -= 1; this.period = rnd(4.2, 5.4); }
    const s = x => .5 - .5 * Math.cos(Math.PI * x), f = this.phase;
    this.breath = (f < .42 ? s(f / .42) : 1 - s((f - .42) / .58)) * (o.breath || .014);
  }
  // The head turns to the list: each eye sits on a sphere, and the one moving away shrinks and narrows.
  side3(side) {
    const R = .55, D = 1.45, a = Math.asin(.232 / R), t = this.yaw.v * Math.PI / 180, z = q => 1 / (D - R * Math.cos(q)), q = side * a + t;
    const mid = R * (Math.sin(a + t) + Math.sin(t - a)) / 2, p = z(q) / z(a);
    return { x: R * Math.sin(q) - mid, w: (1 + (Math.cos(q) / Math.cos(a) - 1) * .65) * p, h: p };
  }
  closing(delay) {
    const b = this.blink; if (!b) return 0; const t = this.t - b.at - delay;
    if (t <= 0) return 0; if (t < b.a) return Math.pow(t / b.a, 1.9); if (t < b.a + .03) return 1;
    if (t < b.a + .03 + b.b) { const u = Math.pow((t - b.a - .03) / b.b, 1.35) - 1; return 1 - (1 + 2.15 * u * u * u + 1.15 * u * u); }
    return 0;
  }
  draw(W, H, px) {
    const c = this.c, m = this.m, v = k => m[k].v, d = this.dock.v, u = W * (1 - (1 - this.scale.v) * d), mix = (a, b) => a + (b - a) * d;
    if (this.cv.width !== Math.round(W * px)) { this.cv.width = Math.round(W * px); this.cv.height = Math.round(H * px); }
    c.setTransform(px, 0, 0, px, 0, 0); c.clearRect(0, 0, W, H);
    const cx = mix(W / 2, 14 + u * .44) + this.fx.v * u * .03, cy = mix(H * .445, 38 + u * .42) + this.fy.v * u * mix(.075, .03) + (v('high') - this.breath * .35) * u;
    const glow = Math.max(0, v('glow')), k = clamp(.42 + .58 * glow, 0, 1), w = clamp((glow - 1) * .5, 0, .15);
    const rgb = ['r', 'g', 'b'].map(q => { const z = clamp(v(q), 0, 1); return Math.round(clamp((z + (1 - z) * w) * k * 255, 0, 255)); });
    c.save(); c.translate(cx, cy); c.rotate((v('rot') + this.yaw.v * .22 + Math.sin((this.t + this.seed) * .41) * .35) * Math.PI / 180); c.scale(1 + this.breath, 1 + this.breath);
    this.eye(c, u, -1, rgb, glow); this.eye(c, u, 1, rgb, glow); this.mouth(c, u, rgb, glow); c.restore();
  }
  eye(c, u, side, rgb, glow) {
    const m = this.m, L = side < 0, v = k => m[k].v, col = (q, a) => `rgba(${q},${a})`;
    const follow = -this.gy.v * (this.gy.v > 0 ? .24 : .1);
    const up = v(L ? 'upL' : 'upR') + follow, lo = v(L ? 'loL' : 'loR'), tilt = v(L ? 'tiltL' : 'tiltR'), curve = v('curve');
    const f0 = clamp(v(L ? 'shutL' : 'shutR'), -.05, 1), bl = this.closing(this.blink ? (L ? this.blink.dl : this.blink.dr) : 0);
    const shut = bl <= 0 ? f0 + bl * (1 - f0) : 1 - (1 - f0) * (1 - bl), near = 1 + .05 * this.fx.v * side, size = v(L ? 'sizeL' : 'sizeR'), cl = Math.max(0, shut);
    const q3 = this.side3(side), rx = u * .183 * size * near * q3.w * (1 + .13 * cl), ry = u * .285 * size * near * q3.h;
    const edge = (x, top) => {
      const form = Math.pow(Math.max(0, 1 - Math.pow(Math.abs(x), 2.7)), 1 / 2.7), a = up - tilt * (.5 + .5 * x * side), b = Math.max(lo, -a + .12);
      const open = (top ? -form * a : form * b) + curve * (x * x - .33), line = .3 + .16 * (1 - x * x) - .096, y = open + (line - open) * shut;
      const th = THICK + .085 * clamp((.3 - lo) / .54, 0, 1) * (1 - clamp(shut, 0, 1)), r = th * 1.35, tip = clamp((Math.abs(x) - (1 - r)) / r, 0, 1), e = th * Math.sqrt(1 - tip * tip);
      return top ? y - e : y + e;
    };
    c.save(); c.translate(u * q3.x + this.gx.v * u * .012, u * -.1 + this.gy.v * u * .026);
    const mid = (lo - up) / 2, open = clamp((lo + up) / 2, 0, 1.1);
    c.save(); c.translate(0, ry * (mid + (.3 - mid) * cl)); c.scale(rx * 2, ry * (.85 + .9 * open * (1 - cl)));
    c.globalAlpha = clamp(glow * (1 - .45 * cl) * 92 / 255, 0, 1);
    const h = c.createRadialGradient(0, 0, 0, 0, 0, 1); [[0, 1], [.38, .59], [.64, .227], [.86, .055], [1, 0]].forEach(([p, a]) => h.addColorStop(p, col(rgb, a)));
    c.fillStyle = h; c.beginPath(); c.arc(0, 0, 1, 0, 7); c.fill(); c.restore();
    c.scale(rx, ry);
    const lit = (q, to, t) => q.map((z, i) => Math.round(z + (to[i] - z) * t)), g = c.createLinearGradient(0, -1, 0, 1);
    g.addColorStop(0, col(lit(rgb, [255, 255, 255], .41), 1)); g.addColorStop(.42, col(rgb, 1)); g.addColorStop(.5, col(rgb, 1)); g.addColorStop(1, col(lit(rgb, [0, 10, 40], .37), 1));
    c.fillStyle = g; this.shape(c, XS.map(x => [x, edge(x, true)]), XS.map(x => [x, edge(x, false)]));
    const pu = v('pupil');
    if (pu > .02) {
      const ratio = rx / ry, pr = .56 * pu, pry = pr * ratio * 1.22, px = this.gx.v * .4, py = this.gy.v * .34 + .02, gap = THICK * 1.3;
      const oval = (ox, oy, r1, r2, gp) => {
        let big = 0; const A = [], B = [];
        for (const q of XS) { const x = clamp(ox + q * r1, -1, 1), hh = r2 * Math.sqrt(1 - q * q); let a = Math.max(oy - hh, edge(x, true) + gp), b = Math.min(oy + hh, edge(x, false) - gp); if (b < a) a = b = (a + b) / 2; big = Math.max(big, b - a); A.push([x, a]); B.push([x, b]); }
        if (big > .02) this.shape(c, A, B);
      };
      c.fillStyle = 'rgb(3,8,16)'; oval(px, py, pr, pry, gap);
      const al = clamp(glow * 235 / 255, 0, .96);
      c.fillStyle = `rgba(255,255,255,${al})`; oval(px * .72 - pr * .34, py * .72 - pr * ratio * .52, pr * .3, pr * .3 * ratio, THICK * 1.8);
      c.fillStyle = `rgba(255,255,255,${al * .6})`; oval(px * .72 + pr * .36, py * .72 + pr * ratio * .5, pr * .14, pr * .14 * ratio, THICK * 1.8);
    }
    c.restore();
  }
  mouth(c, u, rgb, glow) {
    const v = k => this.m[k].v, turn = Math.cos(this.yaw.v * Math.PI / 180), half = u * .125 * turn * Math.max(.1, v('mWide')), th = u * .0125, op = u * .105 * Math.max(0, v('mOpen')), cu = u * .062 * v('mCurve'), sm = clamp(v('mCurve'), 0, 1), A = [], B = [];
    for (const x of XS) {
      const mid = cu * (1 - x * x) - cu * .5 + v('mTilt') * u * .05 * x, gap = op * ((1 - x * x) * sm + Math.sqrt(Math.max(0, 1 - x * x)) * (1 - sm)), p = x * half;
      const tip = clamp((Math.abs(p) - (half - th)) / th, 0, 1), e = th * Math.sqrt(1 - tip * tip);
      A.push([p, mid - gap * .75 * (1 - sm) - e]); B.push([p, mid + gap + e]);
    }
    c.save(); c.translate(this.gx.v * u * .012 + u * .05 * Math.sin(this.yaw.v * Math.PI / 180), u * (.39 - .02 * this.dock.v) + this.gy.v * u * .008);
    c.fillStyle = `rgba(${rgb},${clamp((150 + 90 * (glow - .3)) / 255, .47, .92)})`; this.shape(c, A, B); c.restore();
  }
  shape(c, A, B) {
    const p = A.concat(B.reverse()), n = p.length; c.beginPath(); c.moveTo((p[n - 1][0] + p[0][0]) / 2, (p[n - 1][1] + p[0][1]) / 2);
    for (let i = 0; i < n; i++) { const q = p[(i + 1) % n]; c.quadraticCurveTo(p[i][0], p[i][1], (p[i][0] + q[0]) / 2, (p[i][1] + q[1]) / 2); }
    c.closePath(); c.fill();
  }
}

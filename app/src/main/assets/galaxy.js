"use strict";
/* The galaxy (and the two other reactors, Classic and Orbit): the same shader as JOEL on the PC, at phone size.
   Galaxy.at(x, y, radius, tilt, flat) says where it should be; it glides there. Nothing else in the app draws on these canvases. */
(function () {
const SHADER = String.raw`#version 300 es
precision highp float;
uniform vec2 uSize; uniform float uT, uPh, uLevel, uEnergy, uBusy, uTalk, uBoot, uHover, uDim; uniform vec3 uA, uB, uC, uW; uniform float uBare; uniform float uDay; uniform int uStyle; uniform float uTilt, uFlat; uniform float uV[64];
out vec4 o;
const float PI = 3.14159265, TAU = 6.2831853, EDGE = 1.62;   // the canvas reaches 1.62 radii from the centre
float hash(vec2 p) { uvec2 q = uvec2(ivec2(floor(p * 16.))) * uvec2(1597334673u, 3812015801u); uint n = (q.x ^ q.y) * 1597334673u; n ^= n >> 15; n *= 2246822519u; n ^= n >> 13; return float(n >> 8) / 16777216.; }   // whole numbers only: no rounding, so no torn edges
float noise(vec2 p) { vec2 i = floor(p), f = fract(p); f = f * f * (3. - 2. * f); return mix(mix(hash(i), hash(i + vec2(1, 0)), f.x), mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), f.x), f.y); }
float fbm(vec2 p) { float s = 0., a = .5; for (int i = 0; i < 5; i++) { s += a * noise(p); p = mat2(1.6, 1.2, -1.2, 1.6) * p; a *= .5; } return s; }
float px;                                                             // one pixel, in radii
float hair(float d, float w) { return smoothstep(w + px, w - px * .2, abs(d)); }          // crisp line
float glow(float d, float w) { return w / (abs(d) + w) * exp(-abs(d) * 3.2); }              // light around it
float voice(float a) { float x = abs(a) / PI * 63.; int i = int(x); return mix(uV[i], uV[min(i + 1, 63)], fract(x)); }   // a = 0 at the top, both sides alike

// A rounded arc: distance from p (in the ring's own turned frame) to a stroke of half-width w. t = 0 at its tail, 1 at its head.
float stroke(float r, float a, float r0, float n, float ext, float w, out float t) {
  float cell = TAU / n, x = mod(a, cell) - cell * .5, over = max(abs(x) - ext * .5, 0.) * r0;
  t = clamp(x / ext + .5, 0., 1.);
  return length(vec2(over, r - r0)) - w;
}
float hexa(vec2 p, float size, float turn) { p = mat2(cos(turn), -sin(turn), sin(turn), cos(turn)) * p; p = abs(p); return max(dot(p, vec2(.8660254, .5)), p.y) - size * .8660254; }
vec3 lit(float d, vec3 body, vec3 halo, float spread) { return body * smoothstep(px, -px, d) + halo * exp(-max(d, 0.) * spread); }

// JOEL's own reactor: dial, three rings of turning arcs, the voice ring, twin hexagon, core.
vec3 reactor(vec2 p, float r, float a) {
  vec3 c = vec3(0.), hot = mix(uW, vec3(1.), .55 * (1. - uDay)); float t;
  // dial
  float da = a + uPh * .05, n = 72., tick = fract(da / TAU * n) - .5, id = mod(floor(da / TAU * n), 6.), big = step(id, .5);
  float w = abs(tick) / n * TAU * r, in0 = mix(.972, .935, big);
  c += smoothstep(mix(.0016, .0034, big) + px, mix(.0016, .0034, big) - px * .3, w) * smoothstep(in0 - px, in0 + px, r) * smoothstep(1. + px, 1. - px, r) * mix(uA * .34, uA * 1.25, big);
  c += uA * (hair(r - 1.03, .0012) * .42 + hair(r - .87, .001) * .22 + hair(r - .675, .001) * .26);
  // arcs: bright at the head, fading along the tail
  float d = stroke(r, a + uPh * .6 * -1. + .4, .87, 3., .78, .0092, t);  float f = mix(.25, 1., smoothstep(0., .9, t));
  c += lit(d, mix(uA, hot, smoothstep(.72, 1., t) * .75) * 1.5 * f, uA * .62 * f, 34.);
  d = stroke(r, -a - uPh * .9 + 1.1, .79, 5., .36, .0058, t); f = mix(.35, 1., t);
  c += lit(d, uB * 1.35 * f, uB * .36 * f, 46.);
  d = stroke(r, a - uPh * .48 + 2.2, .722, 2., 1.35, .0042, t); f = mix(.1, 1., t * t);
  c += lit(d, uB * 1.2 * f, uB * .3 * f, 50.);
  // three riders outside the dial
  for (int i = 0; i < 3; i++) { float k = -uPh * .7 + float(i) * TAU / 3.; float e = length(p - 1.085 * vec2(sin(k), cos(k))); c += lit(e - .0095, mix(uB, vec3(1.), .5 * (1. - uDay)) * 1.6, uB * .75, 42.); }
  // voice ring: bars stand on the inner ring, both sides alike
  float bars = 96., cell = fract(a / TAU * bars) - .5, am = (floor(a / TAU * bars) + .5) / bars * TAU; am = am > PI ? am - TAU : am;
  float h = voice(am), from = .405, len = .004 + h * .262, bw = abs(cell) / bars * TAU * r, x = r - from;
  float shape = smoothstep(.0074 + px * .7, .0074 - px * .7, bw) * smoothstep(-px, px, x) * smoothstep(len + px, len - px, x);
  c += shape * mix(uA * .95, mix(uB, vec3(1.), .25 * (1. - uDay)) * 1.6, clamp(x / .22, 0., 1.)) * (.8 + h * .8);
  c += smoothstep(.0034 + px, .0034 - px, bw) * smoothstep(-px, px, x) * smoothstep(.258, .252, x) * uA * .07;
  float v = voice(a); c += uA * exp(-abs(x - v * .13) * 13.) * (.05 + v * .55) * step(.33, r);
  c += lit(abs(r - .392) - .0016, mix(uA, uW, .4) * 1.1, uA * .22, 40.);
  // thinking: a comet runs round the dial side
  float k = mod(a - uPh * 3.2, TAU) / TAU, run = pow(k, 9.) * uBusy; c += run * (hot * 2.2 * smoothstep(.0105 + px, .0105 - px, abs(r - .675)) + uA * 1.1 * exp(-abs(r - .675) * 34.));
  // twin hexagon
  c += lit(abs(hexa(p, .345, uPh * .15)) - .0028, mix(uA, uW, .35) * 1.35, uA * .26, 44.);
  c += lit(abs(hexa(p, .305, -uPh * .105)) - .0014, uB * .95, uB * .12, 50.);
  // core
  float s = .205 + .006 * sin(uT * 1.1) + uTalk * .02 + uLevel * .03, q = fbm(p * 8. + vec2(uT * .22, -uT * .16));
  c += uA * exp(-r * r * 15.) * (.62 + uLevel * .5) * (1. - uDay * .45) + uW * exp(-r * r * 44.) * (.7 + q * .5);
  c += mix(vec3(1., .95, .92), uA * .6, uDay) * 3. * exp(-r * r * 210.) * (.85 + q * .4);
  c += lit(abs(r - s) - .0026, hot * 1.15, uA * .5, 36.);
  return c;
}

// ---- the other reactors. Same light, same two colours, same voice; a different machine each.
vec3 white(vec3 c, float k) { return mix(c, vec3(1.), k * (1. - uDay)); }
vec3 heart(float r, float s) {                                           // a small bright core of size s
  vec3 c = uA * exp(-r * r * 1.9 / (s * s)) * (.8 + uLevel * .6) * (1. - uDay * .4) + mix(vec3(1., .95, .92), uA * .6, uDay) * 3. * exp(-r * r * 11. / (s * s));
  return c + lit(abs(r - s * (1. + uTalk * .08 + uLevel * .12)) - .0026, white(uA, .4) * 1.15, uA * .45, 36.);
}
float comet(float a, float sharp) { return pow(mod(a - uPh * 3.2, TAU) / TAU, sharp) * uBusy; }

// ORBIT: three tilted paths round a small sun, each with a traveller and its trail
vec3 orbit(vec2 p, float r, float a) {
  vec3 c = heart(r, .17); float v = voice(a);
  for (int i = 0; i < 3; i++) {
    float f = float(i), k = f * PI / 3. + uPh * .05, B = .335 + .05 * sin(uT * .4 + f) + uLevel * .12; vec2 q = mat2(cos(k), -sin(k), sin(k), cos(k)) * p, e = q / vec2(.93, B);
    float l = length(e), d = (l - 1.) * l / max(length(e / vec2(.93, B)), .001), w = atan(e.y, e.x), at = mod(w - uPh * (1. + uBusy * 1.3) * (i == 1 ? -1. : 1.) - f * 2.1, TAU) / TAU; if (i == 1) at = 1. - at;
    vec3 k1 = i == 1 ? uB : uA; float trail = pow(at, 3.) * smoothstep(1., .985, at), go = uPh * (1. + uBusy * 1.3) * (i == 1 ? -1. : 1.) + f * 2.1;
    c += lit(length(q - vec2(.93, B) * vec2(cos(go), sin(go))) - .017, white(k1, .75) * 1.7, k1 * .8, 30.);
    c += lit(abs(d) - .0016 - trail * .0042, k1 * (.34 + trail * 1.5)  , k1 * (.08 + trail * .5), 38.);
  }
  float from = .255, cell = fract(a / TAU * 60.) - .5, x = r - from, len = .006 + v * .13; c += smoothstep(.006 + px, .006 - px, abs(cell) / 60. * TAU * r) * smoothstep(-px, px, x) * smoothstep(len + px, len - px, x) * white(uB, .2) * 1.3;
  return c;
}
// GALAXY: a tilted spiral of dust and stars. Your voice runs outward through the arms; thinking spins it up.
mat2 spun(float k) { float c = cos(k), s = sin(k); return mat2(c, -s, s, c); }
vec3 stars(vec2 g, float n, float many, float size, float seed) {
  vec2 u = g * n, c = floor(u); float h = hash(c + seed), on = step(1. - many, h); if (on < .5) return vec3(0.);
  vec2 d = (fract(u) - .25 - .5 * vec2(hash(c + seed + 3.1), hash(c + seed + 7.7))) / n; d.y *= .5; float b = hash(c + seed + 11.), e = size * (.6 + b * .9) + px * .55;
  return mix(mix(uA, uB, step(.55, b)), vec3(1.), .62 * (1. - uDay)) * exp(-dot(d, d) / (e * e)) * (.35 + b * 1.3) * (.78 + .22 * sin(uT * (1. + b * 2.5) + b * 40.));
}
vec3 galaxy(vec2 p, float r, float a) {
  vec2 q = spun(uTilt) * p; q.y /= uFlat; float R = length(q), turn = -uPh * .12, L0 = log(R + .09);
  vec2 g = spun(turn) * q, u = spun(turn - 2.75 * L0) * q; float A = atan(u.y, u.x), v = max(voice(R * .72) - .09, 0.);              // u: the arms unwound, so clouds stretch along them
  float cloud = fbm(u * 2.7 + 3.), fine = fbm(u * 7.5 + 11.), wob = (cloud - .5) * 1.5;
  float arm = pow(.5 + .5 * cos(A * 2. + wob), 3.2) + .42 * pow(.5 + .5 * cos(A * 2. + 2.5 + wob), 7.), fade = smoothstep(1.52, .35, R);
  float disc = exp(-R * 2.3) * .34 + exp(-R * 1.25) * arm * .62 * smoothstep(.04, .30, R); disc *= mix(.35, 1.55, smoothstep(.28, .74, cloud)) * (.60 + .80 * fine) * fade;
  float lane = smoothstep(.46, .66, fbm(u * 4.3 + 21.)) * smoothstep(.12, .30, R) * smoothstep(.15, .8, .5 + .5 * cos(A * 2. + wob - .9));                       // dark dust on the inner side of each arm
  disc *= (1. - .86 * lane) * (1. + v * 3.2 + uTalk * .2);
  float knots = smoothstep(.60, .76, fbm(u * 5.6 + 40.)) * arm * smoothstep(.22, .42, R) * smoothstep(1.25, .8, R);
  vec3 c = mix(uB * 1.15, uA, smoothstep(.06, .52, R + (fine - .5) * .22)) * disc * 2.35 + uC * knots * disc * 3.4 + white(uB, .55) * pow(disc, 2.2) * 2.;
  float bulge = length(vec2(q.x, q.y * .62)), s = 1. + uLevel * .6 + uTalk * .15; c += uB * (exp(-bulge * 7.5 / s) * .85 + exp(-bulge * bulge * 90. / s) * .8) * (1. - uDay * .4) + mix(vec3(1., .95, .88), uB * .7, uDay) * 2.2 * exp(-bulge * bulge * 380. / s);
  if (uBare < .5) { float rich = exp(-R * 1.3) * (.3 + arm) * fade; c += stars(g, 20., .42, .0036, 1.) * rich * 2.2 + stars(g, 37., .5, .0022, 5.) * rich * 1.8; }
  float wave = fract(uT * .55), ring = abs(R - wave * 1.3); c += uB * uBusy * (1. - wave) * (hair(ring, .006) * .8 + exp(-ring * 15.) * .4);
  return c;
}
void main() {
  vec2 p = (gl_FragCoord.xy / uSize * 2. - 1.) * EDGE; px = 2. * EDGE / uSize.y;
  p /= .82 + .18 * uBoot; p *= 1. - uHover * .012;
  float r = length(p), a = atan(p.x, p.y);
  vec3 c = uStyle == 1 ? orbit(p, r, a) : uStyle == 2 ? galaxy(p, r, a) : reactor(p, r, a);
  if (uStyle != 2) c += uA * exp(-r * 2.1) * (.10 + uLevel * .16 + uEnergy * .05) * (1. - uDay);              // light in the air
  c *= uBoot * mix(1., .42, uDim) * smoothstep(EDGE, EDGE * .72, r);
  c = pow(1. - exp(-c * 1.25), vec3(.72));
  c += (hash(gl_FragCoord.xy + fract(uT)) - .5) / 190. * step(.004, c.r + c.g + c.b);    // no banding
  c = max(c, 0.); float cover = clamp(max(c.r, max(c.g, c.b)), 0., 1.);
  if (uDay > .5) c = c / max(cover, .001) * cover * .74;                       // on a light screen it is ink, not light
  o = vec4(c, cover);
}
`;

const sky = document.getElementById("sky"), disc = document.getElementById("disc"), calm = matchMedia("(prefers-reduced-motion: reduce)"), EDGE = 1.62;
const G = { state: "ready", level: 0, style: 2, day: 0, a: [255, 59, 48], b: [255, 178, 122], c: [255, 90, 125], dim: 0, offY: 0 };
const now = { x: 0, y: 0, R: 0, tilt: 0.27, flat: 0.44, dim: 0 }, to = { x: 0, y: 0, R: 0, tilt: 0.27, flat: 0.44 }, voice = new Float32Array(64), levels = new Array(120).fill(0);
let phase = 1.2, energy = 0.3, busy = 0, talk = 0, boot = 0, smooth = 0, last = 0, running = false, W = 0, H = 0;

const gpu = (() => {
  const g = disc.getContext("webgl2", { premultipliedAlpha: true, antialias: false, powerPreference: "low-power" }); if (!g) return null;
  const p = g.createProgram();
  for (const [kind, src] of [[g.VERTEX_SHADER, "#version 300 es\nin vec2 q; void main() { gl_Position = vec4(q, 0, 1); }"], [g.FRAGMENT_SHADER, SHADER]]) {
    const s = g.createShader(kind); g.shaderSource(s, src); g.compileShader(s);
    if (!g.getShaderParameter(s, g.COMPILE_STATUS)) { console.warn("galaxy:", g.getShaderInfoLog(s)); return null; } g.attachShader(p, s);
  }
  g.linkProgram(p); if (!g.getProgramParameter(p, g.LINK_STATUS)) { console.warn("galaxy:", g.getProgramInfoLog(p)); return null; }
  g.useProgram(p); g.bindBuffer(g.ARRAY_BUFFER, g.createBuffer()); g.bufferData(g.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), g.STATIC_DRAW);
  const q = g.getAttribLocation(p, "q"); g.enableVertexAttribArray(q); g.vertexAttribPointer(q, 2, g.FLOAT, false, 0, 0);
  const at = {}; for (const n of ["uSize", "uT", "uPh", "uLevel", "uEnergy", "uBusy", "uTalk", "uBoot", "uHover", "uDim", "uA", "uB", "uC", "uW", "uBare", "uDay", "uStyle", "uV", "uTilt", "uFlat"]) at[n] = g.getUniformLocation(p, n);
  disc.addEventListener("webglcontextlost", e => e.preventDefault()); disc.addEventListener("webglcontextrestored", () => location.reload());
  return { g, at };
})();

const light = c => c.map(v => Math.pow(v / 255, 1.9)), ease = (v, t, k, dt) => v + (t - v) * (1 - Math.exp(-dt * k));
function warm(c) { const m = Math.max(...c); return c.map((v, i) => Math.min(255, v + (m - v) * [0.1, 0.35, 0.15][i] + 8)); }    // a slightly warmer neighbour of the main colour
function paintDisc(size, style, tilt, flat, day, full) {
  const { g, at } = gpu; if (disc.width !== size) { disc.width = disc.height = size; } g.viewport(0, 0, size, size);
  g.uniform2f(at.uSize, size, size); g.uniform1f(at.uT, performance.now() / 1000 % 1000); g.uniform1f(at.uPh, phase); g.uniform1f(at.uLevel, full ? 0.1 : smooth); g.uniform1f(at.uEnergy, full ? 0.3 : energy); g.uniform1f(at.uBusy, full ? 0 : busy);
  g.uniform1f(at.uTalk, full ? 0 : talk); g.uniform1f(at.uBoot, full ? 1 : boot * boot * (3 - 2 * boot)); g.uniform1f(at.uHover, 0); g.uniform1f(at.uDim, 0); g.uniform1f(at.uBare, 1); g.uniform1f(at.uDay, day); g.uniform1i(at.uStyle, style);
  g.uniform3fv(at.uA, light(G.a)); g.uniform3fv(at.uB, light(G.b)); g.uniform3fv(at.uC, light(G.c)); g.uniform3fv(at.uW, light(warm(G.a))); g.uniform1f(at.uTilt, tilt); g.uniform1f(at.uFlat, flat); g.uniform1fv(at.uV, voice);
  g.drawArrays(g.TRIANGLES, 0, 3);
}

// The gas is the shader's job. The stars are drawn one by one, sharp, and turn with it.
let seed = 11; const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647, stars = [], far = [];
while (stars.length < 4200) {
  const arms = rnd() < 0.72, R = Math.pow(rnd(), 0.62) * 1.42 + 0.03; if (rnd() > Math.exp(-R * 0.55)) continue;
  const spread = (rnd() + rnd() + rnd() - 1.5) * (arms ? 0.85 : 6.3), th = (arms ? (rnd() < 0.5 ? 0 : Math.PI) : 0) + spread - 2.75 * Math.log(R + 0.09), b = Math.pow(rnd(), 9);
  stars.push({ R, th, s: 0.34 + rnd() * 0.42 + b * 1.25, a: (0.16 + rnd() * 0.5 + b * 0.6) * Math.min(1, (1.5 - R) * 2.2), c: R < 0.3 ? 1 : rnd() < 0.16 ? 1 : rnd() < 0.1 ? 2 : rnd() < 0.5 ? 0 : 3, tw: rnd() * 6.3 });
}
for (let i = 0; i < 170; i++) { const b = Math.pow(rnd(), 6); far.push({ x: rnd(), y: rnd(), s: 0.3 + rnd() * 0.45 + b * 0.8, a: 0.1 + rnd() * 0.3 + b * 0.4, c: rnd() < 0.15 ? 1 : 3 }); }
function paintStars(x, cx, cy, R, tilt, flat, day, power) {
  const ink = day ? [60, 56, 70] : [236, 240, 255], cols = [G.a, G.b, G.c, ink].map((v, k) => `rgb(${v.map(n => Math.round(day ? n * 0.8 : n + (255 - n) * (k === 3 ? 0 : 0.5)))})`);
  const n = Math.min(stars.length, Math.round(R * R * 0.07) + 220), turn = -phase * 0.12, ct = Math.cos(tilt), st = Math.sin(tilt), t = performance.now() / 1000, scale = Math.min(1.25, 0.55 + R / 420);
  for (let i = 0; i < n; i++) {
    const s = stars[i], a = s.th + turn, X0 = Math.cos(a) * s.R, Y0 = Math.sin(a) * s.R * flat, X = cx + (X0 * ct - Y0 * st) * R, Y = cy - (X0 * st + Y0 * ct) * R; if (X < -2 || X > W + 2 || Y < -2 || Y > H + 2) continue;
    const v = voice[Math.min(63, Math.floor(s.R * 45))], z = s.s * scale; x.globalAlpha = Math.min(1, s.a * (0.8 + 0.2 * Math.sin(t * 1.3 + s.tw)) * (1 + Math.max(0, v - 0.1) * 2.4)) * power; x.fillStyle = cols[s.c];
    if (z < 0.75) x.fillRect(X - z, Y - z, z * 2, z * 2); else { x.beginPath(); x.arc(X, Y, z, 0, 6.3); x.fill(); }
  }
  x.globalAlpha = 1; return cols;
}
function draw(dt) {
  const d = Math.min(2, devicePixelRatio || 1), k = calm.matches || !now.R ? 1e6 : 9; W = innerWidth; H = innerHeight;
  for (const n of ["x", "y", "R", "tilt", "flat"]) now[n] = ease(now[n], to[n], k, dt); now.dim = ease(now.dim, G.dim, 8, dt);
  const y = now.y - G.offY, day = G.day, power = (1 - now.dim) * boot, seen = y + now.R * 1.5 > 0 && power > 0.01;
  if (sky.width !== Math.round(W * d) || sky.height !== Math.round(H * d)) { sky.width = Math.round(W * d); sky.height = Math.round(H * d); }
  const x = sky.getContext("2d"); x.setTransform(d, 0, 0, d, 0, 0); x.clearRect(0, 0, W, H);
  if (!day) for (const s of far) { if (G.words && s.y * H > now.y + now.R - G.offY) continue; x.globalAlpha = s.a; x.fillStyle = s.c === 1 ? `rgb(${G.b})` : "rgb(236,240,255)"; x.beginPath(); x.arc(s.x * W, s.y * H, s.s, 0, 6.3); x.fill(); }
  if (seen && (G.style === 2 || !gpu)) paintStars(x, now.x, y, now.R, now.tilt, now.flat, day, power);
  disc.style.visibility = seen ? "" : "hidden"; if (!seen || !gpu) return;
  const size = now.R * EDGE * 2 * (G.style === 2 ? 1 : 0.86); disc.style.width = disc.style.height = size + "px"; disc.style.transform = `translate(${now.x - size / 2}px,${y - size / 2}px)`; disc.style.opacity = 1 - now.dim;
  paintDisc(Math.max(64, Math.min(900, Math.round(to.R * EDGE * 2 * Math.min(1.5, d) / 8) * 8)), G.style, now.tilt, now.flat, day);
}
function frame(t) {
  if (!running) return; requestAnimationFrame(frame);
  const active = G.state !== "ready" || Math.abs(now.R - to.R) + Math.abs(now.x - to.x) + Math.abs(now.y - to.y) > 1 || G.moved; if (!active && t - last < 30) return;      // 30 pictures a second is plenty while nothing happens
  G.moved = false; const dt = Math.min(0.06, (t - last) / 1000); last = t; const s = t / 1000, st = G.state, still = calm.matches;
  levels.pop(); levels.unshift(G.level); G.level *= 0.86; smooth = ease(smooth, levels[0], 12, dt);
  energy = ease(energy, { thinking: 1, speaking: 0.75, listening: 0.65, focus: 0.05 }[st] ?? 0.3, 3, dt); busy = ease(busy, st === "thinking" ? 1 : 0, 5, dt); talk = ease(talk, st === "speaking" ? 0.5 + 0.5 * Math.sin(s * 7) : 0, 9, dt);
  phase += dt * (0.22 + energy * 0.95) * (still ? 0.1 : 1); boot = Math.min(1, boot + dt * 1.1);
  for (let i = 0; i < 64; i++) {
    let v = (levels[Math.floor(i * 1.3)] || 0) * 1.25; const idle = (0.1 + 0.05 * Math.sin(s * 1.1 + i * 0.37) + 0.04 * Math.sin(s * 0.63 - i * 0.71)) * (still ? 0.4 : 1);
    if (st === "thinking") v = Math.max(v, 0.08 + 0.34 * Math.pow(0.5 + 0.5 * Math.sin(phase * 3 - i * 0.3), 4));
    if (st === "speaking") v = Math.max(v, (0.22 + 0.3 * Math.sin(s * 9.1 + i * 0.95) * Math.sin(s * 3.7 - i * 0.4) + 0.34 * Math.abs(Math.sin(s * 5.3 + i * 1.7))) * (1 - i / 64 * 0.75));
    v = Math.min(1, Math.max(0.015, idle, v)); voice[i] = ease(voice[i], v, v > voice[i] ? 28 : 9, dt);
  }
  draw(dt);
}
/** A still picture on a clear background, as a canvas: for the Look page and the home screen widgets. */
function picture(style, size) {
  const c = document.createElement("canvas"); c.width = c.height = size; const x = c.getContext("2d"), was = disc.width, R = size / 2 / 1.18, full = R * EDGE * 2;
  if (gpu) { paintDisc(Math.round(Math.min(640, full)), style, 0.5, 0.5, 0, true); x.drawImage(disc, size / 2 - full / 2, size / 2 - full / 2, full, full); disc.width = disc.height = was; }
  if (style === 2 || !gpu) { const w = W, h = H; W = H = size; paintStars(x, size / 2, size / 2, R, 0.5, 0.5, 0, 1); W = w; H = h; } return c;
}
window.Galaxy = Object.assign(G, { picture,
  at(x, y, R, tilt, flat) { Object.assign(to, { x, y, R, tilt, flat }); if (!now.R) Object.assign(now, to); },
  hit: (x, y) => Math.hypot(x - now.x, y - (now.y - G.offY)) < now.R * 0.8,
  run(on) { if (on === running) return; running = on; if (on) { last = performance.now(); requestAnimationFrame(frame); } } });
})();

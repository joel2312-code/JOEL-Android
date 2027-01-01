"use strict";
/* The optional connection to JOEL on a PC. Everything else in the app works without it.
   PC.on is true while the PC answers; app.js draws the My PC page from PC.data. */
(function () {
const N = window.JoelNative, calls = {}; let id = 0, fails = 0, busy = false, watching = false, paused = false, version = null, live = true, searching = false, lastSearch = 0, tail = null;
const PC = { on: false, data: null, trouble: "", rescan: false, changed() {}, reply() {}, note() {} };
PC.pairing = () => { try { return JSON.parse(N.getPairing()); } catch (e) { return {}; } };
PC.paired = () => !!PC.pairing().base;
PC.answered = (n, status, text) => { const f = calls[n]; if (f) { delete calls[n]; f({ status, text }); } };
function req(method, path, body, ms = 12000) { return new Promise(done => { const n = ++id; calls[n] = done; N.request(n, method, path, body ? JSON.stringify(body) : ""); setTimeout(() => PC.answered(n, 0, "timeout"), ms); }); }
function online(on) { if (PC.on === on) return; PC.on = on; N.usePcVoice(on); PC.changed("on"); }
function problem(r) {
  const key = r.status === 403 && /key/i.test(r.text || "");
  PC.rescan = key; PC.trouble = key ? "JOEL made a new key. Click Show QR on the PC and scan it again." : r.status === 403 ? "JOEL only answers phones on his own network. Join the same Wi-Fi as the PC." : r.status === 429 ? "Too many wrong keys, so JOEL is ignoring this phone for 15 minutes." : "Can't reach the PC. Is JOEL running there, and is this phone on the same Wi-Fi?";
  if (++fails > 1 || r.status) { online(false); PC.changed("trouble"); }
  // no answer for a while: the PC may have a new address on the Wi-Fi, so look for it, at most every five minutes
  if (!r.status && fails >= 3 && !searching && Date.now() - lastSearch > 300000) { searching = true; lastSearch = Date.now(); N.rediscover(++id); }
}
PC.found = base => { searching = false; if (base) { fails = 0; version = null; PC.refresh(); watch(); } };
function apply(text) {
  let d; try { d = JSON.parse(text); } catch (e) { return null; }
  fails = 0; PC.trouble = ""; const old = PC.data; PC.data = d; online(true);
  const lines = d.lines || [], key = l => l[0] + "\u0001" + l[1];      // which lines are new? the PC sends a sliding window of the last 40
  if (tail === null) tail = lines.slice(-3).map(key);
  else {
    let fresh = tail.length ? lines.slice(-1) : lines; for (let i = lines.length - tail.length; tail.length && i >= 0; i--) if (tail.every((t, j) => key(lines[i + j]) === t)) { fresh = lines.slice(i + tail.length); break; }
    tail = lines.slice(-3).map(key); const said = fresh.filter(l => l[0] === "joel").map(l => l[1]); if (said.length) PC.reply(said.join(" "));
  }
  const notes = d.notes || [], seen = old && old.notes && old.notes.length ? old.notes[old.notes.length - 1][0] : old ? 0 : Infinity; for (const [t, text] of notes) if (t > seen) PC.note(text);
  const parts = x => x && JSON.stringify([x.state, x.reminders, x.habits, x.info, x.brain, x.focus, x.stats && [x.stats.battery, x.stats.charging, Math.round((x.stats.cpu || 0) / 10)], (x.lines || []).slice(-1)]); if (parts(old) !== parts(d)) PC.changed("data"); return d;
}
PC.refresh = async () => { if (busy || paused || !PC.paired()) return; busy = true; try { const r = await req("GET", "/api/state"); if (r.status === 200) apply(r.text); else problem(r); return r.status === 200; } finally { busy = false; } };
async function watch() {   // one request stays open, and the PC answers it the moment anything changes
  if (watching || !live) return; watching = true;
  try { while (!paused && PC.paired() && live) {
    const r = await req("GET", "/api/state?wait=" + (version ?? "none"), null, 32000); if (paused) break; if (r.status !== 200) { problem(r); await new Promise(f => setTimeout(f, Math.min(30000, 1500 * fails))); continue; }
    const d = apply(r.text); if (!d) continue; if (d.version === undefined) { live = false; break; } version = d.version;
  } } finally { watching = false; }
}
setInterval(() => { if (!live && !paused) PC.refresh(); }, 3000);
async function post(path, body) { const r = await req("POST", path, body); if (r.status !== 200) { problem(r); online(false); return false; } setTimeout(PC.refresh, 300); return true; }
PC.command = text => post("/api/command", { text }); PC.act = (name, value) => post("/api/action", { name, value });
PC.pause = p => { paused = p; if (!p && PC.paired()) { tail = null; PC.refresh(); watch(); } };
PC.start = async () => { fails = 0; tail = null; version = null; live = true; PC.data = null; if (!PC.paired()) return false; let r = await req("GET", "/api/state"); if (!r.status) r = await req("GET", "/api/state");   // Wi-Fi that was asleep often misses the first try
  if (r.status === 200) apply(r.text); else { fails = 1; problem(r); } watch(); return PC.on; };
/** The PC's own reminders and timers, so the phone can ring them too: [{id, text, due (ms)}]. */
PC.reminders = () => (PC.data && PC.data.reminders || []).map(r => ({ id: String(r.id || r.due), text: String(r.text || "Timer").slice(0, 200), due: Math.round(r.due * 1000) })).filter(r => r.due > Date.now());
PC.forget = () => { N.forget(); online(false); PC.data = null; PC.trouble = ""; PC.changed("on"); };
window.PC = PC;
})();

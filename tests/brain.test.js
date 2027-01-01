// Checks JOEL's brain on the phone without a phone: node --test tests/
const test = require("node:test"), assert = require("node:assert");
const box = {}; globalThis.localStorage = { getItem: k => k in box ? box[k] : null, setItem: (k, v) => { box[k] = String(v); } };
require("../app/src/main/assets/brain.js");
const B = globalThis.Brain; let alarms, opened, have, replies, sent;
const N = { setAlarms: j => alarms = JSON.parse(j), keys: () => JSON.stringify(have), torch: () => "", volume: () => {}, media: () => {}, phoneInfo: () => '{"battery":81,"charging":true}',
  open: (w, a) => { opened.push([w, JSON.parse(a)]); return w === "app" && !/spotify/i.test(a) ? "No app" : ""; },
  ai: (id, p, kind, body) => { sent.push([p, kind, body && JSON.parse(body)]); const r = replies.shift(); setTimeout(() => B.answered(id, r[0], typeof r[1] === "string" ? r[1] : JSON.stringify(r[1])), 0); },
  web: id => setTimeout(() => B.answered(id, 0, ""), 0), calendar: id => setTimeout(() => B.answered(id, 403, ""), 0) };
const says = (content, tool_calls) => [200, { choices: [{ message: { role: "assistant", content, tool_calls } }] }];
test.beforeEach(() => { for (const k in box) delete box[k]; alarms = null; opened = []; have = []; replies = []; sent = []; B.start(N, {}); B.setPc(null); });
const at = (due, h, m = 0) => { const d = new Date(due); assert.deepEqual([d.getHours(), d.getMinutes()], [h, m]); };

test("lengths", () => { for (const [t, s] of [["10 minutes", 600], ["1 hour and 20 minutes", 4800], ["half an hour", 1800], ["an hour", 3600], ["ninety seconds", 90], ["two and a half hours", 9000], ["5m", 300]]) assert.equal(B.lengthIn(t), s, t); });
test("times", () => {
  const near = (t, s) => assert.ok(Math.abs(B.timeIn(t).due - Date.now() - s * 1000) < 2000, t);
  near("in 10 minutes check the oven", 600); near("to stretch in an hour", 3600); near("in half an hour call back", 1800);
  let d = B.timeIn("tomorrow at 9 call the dentist"); at(d.due, 9); assert.equal(d.rest, "call the dentist");
  d = B.timeIn("to call Mum at 6:30 pm"); at(d.due, 18, 30); assert.equal(d.rest, "to call Mum"); assert.ok(d.due > Date.now());
  d = B.timeIn("on friday at noon to pay rent"); at(d.due, 12); assert.equal(new Date(d.due).getDay(), 5);
  at(B.timeIn("tomorrow morning to run").due, 9); at(B.timeIn("tomorrow at 3 to nap").due, 15); assert.equal(B.timeIn("to buy milk"), null);
});
test("timer", async () => { assert.match((await B.ask("set a timer for 10 minutes for the pasta")).text, /10 minutes for the pasta/); assert.equal(alarms[0].text, "Pasta"); assert.equal(alarms[0].kind, "timer"); await B.ask("start a 5 minute tea timer"); assert.equal(alarms[0].text, "Tea"); await B.ask("timer 30 seconds"); assert.equal(alarms[0].text, "Timer"); await B.ask("stop the pasta timer"); assert.ok(!alarms.some(a => a.text === "Pasta")); });
test("reminder", async () => { assert.match((await B.ask("Hey Joel, remind me to call Mum at 6 pm.")).text, /call Mum/); assert.equal(alarms[0].text, "Call Mum"); await B.ask("cancel the reminder to call mum"); assert.equal(alarms.length, 0); });
test("notes, facts, habits", async () => {
  await B.ask("note that the code is 12"); assert.equal(B.notes.all()[0].text, "The code is 12");
  await B.ask("remember that I like tea"); assert.deepEqual(B.facts.all(), ["I like tea"]);
  B.habits.add("Read"); await B.ask("log read"); assert.equal(B.habits.overview()[0].streak, 1); B.habits.undo("Read"); assert.equal(B.habits.overview()[0].streak, 0);
});
test("streak counts back from yesterday", () => { const k = n => { const d = new Date(); d.setDate(d.getDate() - n); return B.dayKey(d); }; B.store.set("habits", [{ name: "Walk", days: [k(3), k(2), k(1)] }]); const h = B.habits.overview()[0]; assert.equal(h.streak, 3); assert.equal(h.done_today, false); });
test("sums", async () => { assert.equal(B.sum("2+3*4"), 14); assert.equal(B.sum("(1+2)^2"), 9); assert.equal(B.sum("-5+2"), -3); assert.equal(B.sum("alert(1)"), null); assert.match((await B.ask("what's 12 x 12")).text, /144/); });
test("opens apps, asks the AI when there is none", async () => { await B.ask("open Spotify"); assert.equal(opened[0][1].name, "Spotify"); assert.ok((await B.ask("open the pod bay doors")).needKey); });
test("uses tools, then answers", async () => {
  have = ["openai"]; replies = [says(null, [{ id: "c1", type: "function", function: { name: "set_timer", arguments: '{"seconds":300,"name":"Eggs"}' } }]), says("**Done**, five minutes.")];
  const r = await B.ask("eggs take five, keep an eye on it"); assert.equal(r.text, "Done, five minutes."); assert.equal(alarms[0].text, "Eggs");
  const m = sent[1][2].messages; assert.equal(m.at(-1).role, "tool"); assert.equal(m.at(-2).tool_calls[0].id, "c1"); assert.equal(sent[0][2].messages.filter(x => x.role === "user").length, 1);
});
test("Claude's format", async () => {
  have = ["anthropic"]; replies = [[200, { content: [{ type: "tool_use", id: "t1", name: "battery", input: {} }] }], [200, { content: [{ type: "text", text: "81 percent." }] }]];
  assert.equal((await B.ask("am I about to run out of juice?")).text, "81 percent."); const b = sent[1][2];
  assert.equal(b.messages.at(-1).content[0].tool_use_id, "t1"); assert.equal(b.messages.at(-2).content[0].id, "t1"); assert.ok(b.system); assert.ok(b.tools[0].input_schema);
});
test("moves on when a key runs out, explains a bad one", async () => {
  have = ["gemini", "openai"]; replies = [[429, "{}"], says("Hello!")]; assert.equal((await B.ask("how are you doing")).text, "Hello!"); assert.deepEqual(sent.map(s => s[0]), ["gemini", "openai"]);
  have = ["gemini"]; replies = [[401, "{}"]]; assert.match((await B.ask("tell me a joke")).text, /didn't accept the key/);
});
test("a PC command needs a connected PC", async () => { assert.match(await B.TOOLS.ask_pc[3]({ command: "x" }), /isn't connected/); let got; B.setPc(async c => (got = c, true)); await B.TOOLS.ask_pc[3]({ command: "lock" }); assert.equal(got, "lock"); });
test("what rings", () => {
  const day = 864e5, soon = Date.now() + 3600e3; B.habits.add("Read"); B.habits.add("Stretch"); let h = alarms.find(a => a.kind === "habits"); at(h.due, 20); assert.ok(h.due > Date.now() && h.due < Date.now() + day + 36e5); assert.equal(h.text, "Read, Stretch");
  B.habits.log("Read"); h = alarms.find(a => a.kind === "habits"); if (new Date(h.due).getDate() === new Date().getDate()) assert.equal(h.text, "Stretch");
  B.habits.log("Stretch"); h = alarms.find(a => a.kind === "habits"); assert.notEqual(new Date(h.due).getDate(), new Date().getDate());
  B.store.set("pcReminders", [{ id: "7", text: "Report", due: soon }, { id: "8", text: "Old", due: 5 }]); assert.deepEqual(alarms.filter(a => a.kind === "pc"), [{ id: "pc-7", text: "Report", due: soon, kind: "pc" }]);
  B.store.set("tell", { habits: false, pc: false }); assert.deepEqual(alarms, []);
});

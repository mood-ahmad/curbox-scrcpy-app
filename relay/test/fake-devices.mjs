// Fake Horus phones to prove election + failover against the relay, no app needed.
// Usage: BASE=http://localhost:8799 DEVICE_KEY=testkey PAGE_PASSWORD=testpw node test/fake-devices.mjs
// Run the relay with ONLINE_MS=6000 so failover takes seconds instead of 90 s.
const BASE = process.env.BASE || "http://localhost:8799";
const KEY = process.env.DEVICE_KEY || "testkey";
const PW = process.env.PAGE_PASSWORD || "testpw";
const HB = 1000;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const post = (p, b, h) => fetch(BASE + p, { method: "POST", headers: { "content-type": "application/json", ...h }, body: JSON.stringify(b) }).then((r) => r.json());
let token;
const page = (p, o = {}) => fetch(BASE + p, { ...o, headers: { authorization: "Bearer " + token, "content-type": "application/json" } }).then(async (r) => ({ s: r.status, j: await r.json() }));

class Phone {
  constructor(id) { this.id = id; this.engine = "stopped"; this.up = false; this.role = "?"; this.epoch = 0; this.n = 0; }
  async beat() {
    const r = await post("/api/device/heartbeat", {
      id: this.id, name: "Fake " + this.id, version: "1.2.171", engine: this.engine, localUrl: null,
      publicUrl: this.engine === "running" ? `https://${this.id.toLowerCase()}-${this.n}.trycloudflare.com` : null,
    }, { authorization: "Bearer " + KEY });
    this.role = r.role; this.epoch = r.epoch;
    for (const c of r.commands || []) {
      if (c.type === "START") { this.engine = "running"; this.n++; }
      if (c.type === "STOP") this.engine = "stopped";
      await post("/api/device/ack", { id: this.id, commandId: c.id, ok: true, note: "fake" }, { authorization: "Bearer " + KEY });
    }
  }
  start() { this.up = true; this.loop(); }
  kill() { this.up = false; this.engine = "stopped"; } // phone dies: no more heartbeats
  async loop() { while (this.up) { try { await this.beat(); } catch {} await sleep(HB); } }
}
const log = (...a) => console.log(new Date().toISOString().slice(11, 19), ...a);
let fails = 0;
const check = (name, ok, extra = "") => { log(ok ? "PASS" : "FAIL", name, extra); if (!ok) fails++; };
async function state() { const { j } = await page("/api/devices"); return j; }
async function waitFor(fn, ms = 20000) { const t = Date.now(); while (Date.now() - t < ms) { const s = await state(); if (fn(s)) return s; await sleep(500); } return await state(); }
const leaders = (s) => s.devices.filter((d) => d.role === "leader" && d.online).map((d) => d.id);

token = (await post("/api/login", { password: PW })).token;
const A = new Phone("A"), B = new Phone("B"), C = new Phone("C");
log("zero devices:", JSON.stringify(await (await fetch(BASE + "/api/status")).json()), JSON.stringify((await page("/api/live")).j));
A.start(); await sleep(300); B.start(); C.start();
let s = await waitFor((s) => leaders(s).length === 1 && s.devices.find((d) => d.role === "leader").engine === "running");
check("exactly one leader, engine started by START command", leaders(s).length === 1, `leader=${leaders(s)} epoch=${s.leader?.epoch}`);
const first = leaders(s)[0]; const e1 = s.leader.epoch;
log("live:", JSON.stringify((await page("/api/live")).j));
check("/api/live returns leader url", (await page("/api/live")).j.ok === true);
const ph = { A, B, C }[first];
ph.kill(); log("killed leader", first);
s = await waitFor((s) => leaders(s).length === 1 && leaders(s)[0] !== first, 25000);
const second = leaders(s)[0];
check("failover to another phone", second && second !== first, `new leader=${second} epoch=${s.leader?.epoch} reason=${s.failover?.reason}`);
check("epoch increased", s.leader.epoch > e1);
s = await waitFor((s) => s.devices.find((d) => d.id === second)?.engine === "running");
check("new leader engine running + live url", (await page("/api/live")).j.ok === true, JSON.stringify((await page("/api/live")).j));
ph.start(); await sleep(4000); s = await state();
check("old leader returns as spare, no split-brain", leaders(s).length === 1 && leaders(s)[0] === second && ph.role === "spare", `leaders=${leaders(s)} oldRole=${ph.role}`);
// manual STOP on leader moves leadership and does not auto-restart it
const cur = { A, B, C }[second];
await page(`/api/devices/${second}/command`, { method: "POST", body: JSON.stringify({ type: "STOP" }) });
s = await waitFor((s) => leaders(s).length === 1 && leaders(s)[0] !== second, 15000);
check("manual STOP hands leadership to another phone", leaders(s)[0] !== second, `leader=${leaders(s)}`);
await sleep(4000); s = await state();
check("stopped phone is not auto-restarted", s.devices.find((d) => d.id === second).engine === "stopped");
// all die
A.kill(); B.kill(); C.kill(); await sleep(8000);
log("all three phones dead");
s = await state(); const st = await (await fetch(BASE + "/api/status")).json(); const lv = await page("/api/live");
check("zero devices: offline", st.online === 0 && lv.s === 503 && lv.j.reason === "offline", JSON.stringify(st) + JSON.stringify(lv.j));
// comes back
B.start(); s = await waitFor((s) => leaders(s)[0] === "B" && s.devices.find((d) => d.id === "B").engine === "running", 15000);
check("one phone back: site live again", (await page("/api/live")).j.ok === true, JSON.stringify((await page("/api/live")).j));
log("failover record:", JSON.stringify(s.failover));
B.kill(); log(fails ? `${fails} FAILED` : "ALL PASSED"); process.exit(fails ? 1 : 0);

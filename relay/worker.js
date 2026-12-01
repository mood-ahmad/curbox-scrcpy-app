// Horus relay: central Devices page + API. Free Cloudflare Workers + Durable Object.
// Phones: Authorization: Bearer <DEVICE_KEY>. Page: Authorization: Bearer <session token>.
const ONLINE_MS = 90_000;
const CMD_TTL_MS = 10 * 60_000;
const SESSION_MS = 30 * 24 * 3600_000;
const enc = new TextEncoder();

const json = (o, s = 200) =>
  new Response(JSON.stringify(o), {
    status: s,
    headers: { "content-type": "application/json", "cache-control": "no-store" },
  });

async function hmac(secret, msg) {
  const k = await crypto.subtle.importKey("raw", enc.encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("HMAC", k, enc.encode(msg));
  return [...new Uint8Array(sig)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function safeEq(a, b) {
  if (a.length !== b.length) return false;
  let r = 0;
  for (let i = 0; i < a.length; i++) r |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return r === 0;
}

const bearer = (req) => (req.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");

async function sessionOk(req, env) {
  const t = bearer(req).split(".");
  if (t.length !== 2 || !(Number(t[0]) > Date.now())) return false;
  return safeEq(await hmac(env.SESSION_SECRET, "s" + t[0]), t[1]);
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const p = url.pathname;
    if (!p.startsWith("/api/")) return env.ASSETS.fetch(req);

    if (p === "/api/login" && req.method === "POST") {
      const b = await req.json().catch(() => ({}));
      // small delay slows guessing
      await new Promise((r) => setTimeout(r, 400));
      if (typeof b.password !== "string" || !safeEq(b.password, env.PAGE_PASSWORD)) return json({ error: "bad password" }, 401);
      const exp = String(Date.now() + SESSION_MS);
      return json({ token: exp + "." + (await hmac(env.SESSION_SECRET, "s" + exp)) });
    }

    const hub = env.HUB.get(env.HUB.idFromName("main"));
    const forward = (path, init) => hub.fetch("https://hub" + path, init);

    if (p.startsWith("/api/device/")) {
      if (!safeEq(bearer(req), env.DEVICE_KEY || "")) return json({ error: "unauthorized" }, 401);
      return forward(p.replace("/api/device", ""), { method: req.method, body: req.method === "POST" ? await req.text() : undefined });
    }

    if (!(await sessionOk(req, env))) return json({ error: "unauthorized" }, 401);
    if (p === "/api/devices" && req.method === "GET") return forward("/list", { method: "GET" });
    const m = p.match(/^\/api\/devices\/([^/]+)\/command$/);
    if (m && req.method === "POST") {
      const b = await req.json().catch(() => ({}));
      return forward("/command", { method: "POST", body: JSON.stringify({ id: decodeURIComponent(m[1]), type: b.type }) });
    }
    const d = p.match(/^\/api\/devices\/([^/]+)$/);
    if (d && req.method === "DELETE") return forward("/forget", { method: "POST", body: JSON.stringify({ id: decodeURIComponent(d[1]) }) });
    return json({ error: "not found" }, 404);
  },
};

export class Hub {
  constructor(state) {
    this.s = state.storage;
  }
  async fetch(req) {
    const p = new URL(req.url).pathname;
    const body = req.method === "POST" ? await req.json().catch(() => ({})) : {};
    const now = Date.now();

    if (p === "/heartbeat") {
      const id = String(body.id || "").slice(0, 64);
      if (!id) return json({ error: "id required" }, 400);
      const prev = (await this.s.get("d:" + id)) || {};
      let cmd = prev.cmd && now - prev.cmd.at < CMD_TTL_MS ? prev.cmd : null;
      const dev = {
        id,
        name: String(body.name || id).slice(0, 80),
        version: String(body.version || "").slice(0, 32),
        engine: ["running", "stopped", "starting", "stopping"].includes(body.engine) ? body.engine : "unknown",
        localUrl: body.localUrl ? String(body.localUrl).slice(0, 300) : null,
        publicUrl: body.publicUrl ? String(body.publicUrl).slice(0, 300) : null,
        lastResult: prev.lastResult || null,
        lastSeen: now,
        cmd,
      };
      await this.s.put("d:" + id, dev);
      return json({ ok: true, now, commands: cmd ? [{ id: cmd.id, type: cmd.type }] : [] });
    }

    if (p === "/ack") {
      const id = String(body.id || "");
      const dev = await this.s.get("d:" + id);
      if (!dev) return json({ error: "unknown device" }, 404);
      if (dev.cmd && dev.cmd.id === body.commandId) {
        dev.lastResult = { type: dev.cmd.type, ok: !!body.ok, note: String(body.note || "").slice(0, 200), at: now };
        dev.cmd = null;
        await this.s.put("d:" + id, dev);
      }
      return json({ ok: true });
    }

    if (p === "/command") {
      const dev = await this.s.get("d:" + body.id);
      if (!dev) return json({ error: "unknown device" }, 404);
      if (body.type !== "START" && body.type !== "STOP") return json({ error: "type must be START or STOP" }, 400);
      dev.cmd = { id: crypto.randomUUID(), type: body.type, at: now };
      await this.s.put("d:" + body.id, dev);
      return json({ ok: true, commandId: dev.cmd.id });
    }

    if (p === "/forget") {
      await this.s.delete("d:" + body.id);
      return json({ ok: true });
    }

    if (p === "/list") {
      const all = [...(await this.s.list({ prefix: "d:" })).values()];
      const devices = all
        .map((d) => ({
          id: d.id,
          name: d.name,
          version: d.version,
          engine: d.engine,
          online: now - d.lastSeen < ONLINE_MS,
          lastSeen: d.lastSeen,
          localUrl: d.localUrl,
          publicUrl: d.publicUrl,
          pending: d.cmd && now - d.cmd.at < CMD_TTL_MS ? d.cmd.type : null,
          lastResult: d.lastResult,
        }))
        .sort((a, b) => Number(b.online) - Number(a.online) || a.name.localeCompare(b.name));
      return json({ now, devices });
    }
    return json({ error: "not found" }, 404);
  }
}

# Horus relay API contract (for the app side)

Base URL: the deployed worker, e.g. https://horus-relay.<account>.workers.dev (set by the owner later).
Phone auth on every /api/device/* call: header `Authorization: Bearer <DEVICE_KEY>` (shared secret, same on all phones; store in app config, not in source).
All bodies and replies are JSON.

## POST /api/device/heartbeat  (every 30 s, also while the engine is stopped)
Request:
{ "id": "<stable device id, max 64>", "name": "Samsung SM-A528B",
  "version": "1.2.171", "engine": "running" | "stopped" | "starting" | "stopping",
  "localUrl": "http://192.168.x.x:PORT/..." | null,
  "publicUrl": "https://xxxx.trycloudflare.com/..." | null,
  "loc": { "lat": 30.59, "lon": 31.50, "acc": 25, "at": <ms of the fix> } }   // optional; omit when there is no fresh fix
Send the current links every time; the page updates automatically when they change.
Reply: { "ok": true, "now": <ms>, "commands": [ { "id": "<commandId>", "type": "START" | "STOP" } ] }
`commands` has at most one entry. It repeats on every heartbeat until acked or 10 min old.

## POST /api/device/ack
{ "id": "<device id>", "commandId": "<from heartbeat>", "ok": true|false, "note": "short text" }
Send after the command finished (or failed). Do not run the same commandId twice.

## App behavior required
- Heartbeat loop runs in the app process (not the engine), so it keeps running after STOP and can run START.
- STOP = stop the engine fully (same as existing stop). START = same as existing start. Existing email commands stay unchanged.
- Send a heartbeat right after any engine state change.
- Device id: stable per install (e.g. ANDROID_ID hash or stored random UUID).

## Page API (session token from POST /api/login {password})
GET /api/devices -> { now, devices:[{id,name,version,engine,online,lastSeen,localUrl,publicUrl,pending,lastResult,loc}] }  // loc = last reported {lat,lon,acc,at} or null; the page shows it on a map
POST /api/devices/:id/command {type:"START"|"STOP"}
DELETE /api/devices/:id (forget device; not exposed in UI yet)
A device is "online" if its last heartbeat was under 90 s ago.

## Deploy (needs the owner's Cloudflare account, free plan)
npm i -g wrangler; wrangler login (or CLOUDFLARE_API_TOKEN);
wrangler secret put PAGE_PASSWORD; wrangler secret put DEVICE_KEY; wrangler secret put SESSION_SECRET; wrangler deploy
Free tier: Durable Object SQLite is on the free plan; 30 s heartbeats are about 2,900 writes per device per day, within the daily free limits for a handful of phones.

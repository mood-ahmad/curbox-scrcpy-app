/* Injected by Horus: Live Location button + inline mini-map panel in the console.
   Source: /device-location.json, written by the app's LocationReporter. */
(function () {
  if (window.__horusLiveLocInjected) return;
  window.__horusLiveLocInjected = true;

  var POLL_MS = 5000, STALE_MS = 120000, OFF_MS = 600000;
  var LEAFLET_JS = 'https://unpkg.com/leaflet@1.9.4/dist/leaflet.js';
  var LEAFLET_CSS = 'https://unpkg.com/leaflet@1.9.4/dist/leaflet.css';
  var KEY = 'horus_locpanel';
  var btn, panel, mapEl, statusEl, dot, fb, big = false;
  var map = null, marker = null, circle = null, lastFix = null, pollTimer = null, leafletState = 0;

  function el(tag, css, text) {
    var e = document.createElement(tag);
    if (css) e.style.cssText = css;
    if (text) e.textContent = text;
    return e;
  }

  function fmtAge(ms) {
    var s = Math.max(0, Math.round(ms / 1000));
    if (s < 60) return s + 's ago';
    var m = Math.floor(s / 60);
    if (m < 60) return m + 'm ago';
    return Math.floor(m / 60) + 'h ' + (m % 60) + 'm ago';
  }

  function loadLeaflet(cb) {
    if (window.L) { cb(); return; }
    if (leafletState === 2) { cb(); return; }
    if (leafletState === 1) { setTimeout(function () { loadLeaflet(cb); }, 300); return; }
    leafletState = 1;
    var l = document.createElement('link');
    l.rel = 'stylesheet'; l.href = LEAFLET_CSS;
    document.head.appendChild(l);
    var s = document.createElement('script');
    s.src = LEAFLET_JS;
    s.onload = function () { leafletState = 2; cb(); };
    s.onerror = function () { leafletState = 3; cb(); };
    document.head.appendChild(s);
  }

  function render(f) {
    if (!f) return;
    var age = Date.now() - f.ts;
    var acc = (typeof f.acc === 'number') ? ' \u00b1' + Math.round(f.acc) + ' m' : '';
    statusEl.textContent = 'Fix ' + fmtAge(age) + acc + (f.mock ? ' (mock)' : '');
    dot.style.background = age < STALE_MS ? '#22c55e' : (age < OFF_MS ? '#f59e0b' : '#ef4444');
    if (!window.L) {
      fb.style.display = 'block';
      fb.textContent = f.lat.toFixed(6) + ', ' + f.lon.toFixed(6);
      mapEl.style.display = 'none';
      return;
    }
    fb.style.display = 'none';
    mapEl.style.display = 'block';
    var ll = [f.lat, f.lon];
    if (!map) {
      map = L.map(mapEl, { zoomControl: true, attributionControl: true });
      L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '&copy; OpenStreetMap' }).addTo(map);
      map.setView(ll, 16);
      marker = L.marker(ll).addTo(map);
      marker.bindTooltip(f.name || 'This device', { permanent: true, direction: 'top', offset: [-15, -20] });
      circle = L.circle(ll, { radius: 0, color: '#3b82f6', weight: 1, opacity: 0.6, fillOpacity: 0.12 }).addTo(map);
    }
    marker.setLatLng(ll);
    if (f.name && marker.getTooltip()) marker.setTooltipContent(f.name);
    if (typeof f.acc === 'number') circle.setLatLng(ll).setRadius(f.acc);
    if (age < STALE_MS) map.panTo(ll);
    setTimeout(function () { map.invalidateSize(); }, 50);
  }

  var RELAY_LOC = '__HORUS_RELAY_LOC_URL__';
  function getFix() {
    // The console server only serves files that existed when it started, so
    // the live fix comes from the relay; the local file is a fallback.
    var viaRelay = RELAY_LOC && RELAY_LOC.charAt(0) !== '_'
      ? fetch(RELAY_LOC, { cache: 'no-store' }).then(function (r) { if (!r.ok) throw new Error('http'); return r.json(); })
      : Promise.reject(new Error('norelay'));
    return viaRelay.catch(function () {
      return fetch('/device-location.json', { cache: 'no-store' })
        .then(function (r) { if (!r.ok) throw new Error('http'); return r.json(); });
    });
  }

  function poll() {
    getFix()
      .then(function (f) {
        if (typeof f.lat !== 'number' || typeof f.lon !== 'number') throw new Error('bad');
        lastFix = f; render(f);
      })
      .catch(function () {
        if (!lastFix) { statusEl.textContent = 'No location yet (waiting for the first fix)'; dot.style.background = '#ef4444'; }
      });
  }

  function open() {
    panel.style.display = 'block';
    try { localStorage.setItem(KEY, '1'); } catch (e) {}
    loadLeaflet(function () { poll(); if (lastFix) render(lastFix); });
    if (pollTimer) clearInterval(pollTimer);
    pollTimer = setInterval(poll, POLL_MS);
  }
  function close() {
    panel.style.display = 'none';
    try { localStorage.removeItem(KEY); } catch (e) {}
    if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
  }
  function resize() {
    big = !big;
    panel.style.width = big ? 'min(96vw,900px)' : '320px';
    panel.style.height = big ? '80vh' : '300px';
    if (map) setTimeout(function () { map.invalidateSize(); }, 80);
  }

  function build() {
    if (document.getElementById('horus-live-loc-btn')) return;
    map = null; marker = null; circle = null;
    btn = el('button',
      'position:fixed;right:16px;bottom:16px;z-index:2147483647;background:#1f6feb;color:#fff;border:0;' +
      'font:700 15px/1 "Segoe UI",Roboto,system-ui,sans-serif;padding:14px 18px;border-radius:999px;' +
      'box-shadow:0 4px 14px rgba(0,0,0,.45);cursor:pointer', '\ud83d\udccd Location');
    btn.id = 'horus-live-loc-btn';
    btn.onclick = function () { if (panel.style.display === 'block') close(); else open(); };

    panel = el('div',
      'position:fixed;right:16px;bottom:70px;width:320px;height:300px;z-index:2147483646;display:none;' +
      'background:#0b1220;color:#dbe4f3;border:1px solid #1e293b;border-radius:12px;overflow:hidden;' +
      'box-shadow:0 8px 28px rgba(0,0,0,.55);font:13px/1.3 "Segoe UI",Roboto,system-ui,sans-serif');
    var head = el('div', 'height:38px;display:flex;align-items:center;gap:8px;padding:0 10px;background:#111a2e;border-bottom:1px solid #1e293b');
    dot = el('span', 'width:9px;height:9px;border-radius:50%;background:#64748b;flex:0 0 auto');
    statusEl = el('span', 'flex:1;color:#9db0cf;white-space:nowrap;overflow:hidden;text-overflow:ellipsis', 'Loading...');
    var bigBtn = el('button', 'background:none;border:0;color:#9db0cf;font-size:16px;cursor:pointer', '\u2922');
    bigBtn.title = 'Enlarge'; bigBtn.onclick = resize;
    var page = el('a', 'color:#58a6ff;text-decoration:none;font-size:12px', 'Full page');
    page.href = '/location.html'; page.target = '_blank'; page.rel = 'noopener';
    var x = el('button', 'background:none;border:0;color:#9db0cf;font-size:18px;cursor:pointer', '\u00d7');
    x.onclick = close;
    head.appendChild(dot); head.appendChild(statusEl); head.appendChild(page); head.appendChild(bigBtn); head.appendChild(x);
    mapEl = el('div', 'position:absolute;top:38px;left:0;right:0;bottom:0');
    fb = el('div', 'display:none;position:absolute;top:38px;left:0;right:0;bottom:0;padding:24px;text-align:center;font-size:20px');
    panel.appendChild(head); panel.appendChild(mapEl); panel.appendChild(fb);
    document.body.appendChild(panel);
    document.body.appendChild(btn);
    try { if (localStorage.getItem(KEY) === '1') open(); } catch (e) {}
  }

  function ensure() {
    if (!document.body) return;
    if (location.pathname.indexOf('/location.html') === 0) return;
    if (!document.getElementById('horus-live-loc-btn')) {
      if (panel && panel.parentNode) panel.parentNode.removeChild(panel);
      build();
    }
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', ensure); else ensure();
  // the console is an SPA; re-add if a re-render drops the button
  setInterval(ensure, 3000);
})();

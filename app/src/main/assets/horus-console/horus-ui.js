/*
 * Horus console UI fixes (injected next to the vendor bundle, which stays untouched).
 *
 * Device-window title bar, left to right (buttons are matched by icon, and the
 * Picture-in-Picture button is absent in browsers without PiP support):
 *   Picture-in-Picture (optional)   Web Fullscreen (expand)   Fullscreen
 *   Multi-device icon (split)       Float Window              Close
 *
 *  - Float window: after the vendor switches to the floating window, fit it
 *    inside the browser viewport. The vendor already supports drag and resize.
 *  - Split (multi-device icon): half the screen for the device, half for the site; click again
 *    to restore the previous width.
 *  - Fullscreen: the picture fills the whole screen, no side margins, without
 *    stretching (crop-to-fill). A small Fill/Fit pill switches back to fit.
 *    Touch mapping stays correct because the vendor maps taps from the video
 *    element's own bounding rect, which the scale transform keeps consistent.
 *  - Expand: vendor behaviour, unchanged.
 *
 * Every step is wrapped so a failure leaves the vendor behaviour in place.
 */
(function () {
  if (window.__horusUiInjected) return;
  window.__horusUiInjected = true;

  var FILL_KEY = 'horus_fullscreen_fill';
  var fillPref = localStorage.getItem(FILL_KEY) !== '0';
  var splitSavedWidth = null;
  var fillTimer = null;

  function q(s, r) { return (r || document).querySelector(s); }
  function panel() { return q('.control-panel-wrapper'); }

  /*
   * Identify a title-bar button by its icon, not by position. The vendor only
   * renders the Picture-in-Picture button when the browser supports it and the
   * stream is not on canvas, so the bar has 5 buttons in Firefox, some Safari
   * versions and canvas mode. Index based matching then silently did nothing.
   */
  function roleOf(btn) {
    try {
      if (!btn) return '';
      if (btn.classList.contains('close')) return 'close';
      var svg = btn.querySelector('svg');
      if (!svg) return '';
      var h = svg.innerHTML;
      if (h.indexOf('15 3 21 3 21 9') !== -1) return 'expand';
      if (h.indexOf('M8 3H5a2') !== -1) return 'fullscreen';
      if (h.indexOf('x="14"') !== -1 && h.indexOf('width="8"') !== -1) return 'split';
      if (h.indexOf('x="2"') !== -1 && h.indexOf('width="20"') !== -1) return 'pip';
      if (h.indexOf('x="3"') !== -1 && h.indexOf('width="18"') !== -1) return 'float';
    } catch (e) { /* unknown button */ }
    return '';
  }

  function toolBtn(role) {
    var all = document.querySelectorAll('.panel-tools .tool-btn');
    for (var i = 0; i < all.length; i++) {
      if (roleOf(all[i]) === role) return all[i];
    }
    return null;
  }

  function fire(el, type, x, y) {
    var ev = new MouseEvent(type, {
      bubbles: true, cancelable: true, view: window,
      clientX: x, clientY: y, button: 0, buttons: type === 'mouseup' ? 0 : 1
    });
    el.dispatchEvent(ev);
  }

  /* Drive a vendor drag handle with synthetic mouse events. */
  function dragHandle(el, dx, dy) {
    var r = el.getBoundingClientRect();
    var x = r.left + r.width / 2, y = r.top + r.height / 2;
    fire(el, 'mousedown', x, y);
    var steps = 4;
    for (var i = 1; i <= steps; i++) {
      fire(document, 'mousemove', x + dx * i / steps, y + dy * i / steps);
    }
    fire(document, 'mouseup', x + dx, y + dy);
  }

  /* ---------- Float: fit inside the viewport ---------- */
  function fitFloating() {
    try {
      var p = panel();
      if (!p || !p.classList.contains('is-floating')) return;
      var vw = window.innerWidth, vh = window.innerHeight;
      var tw = Math.min(480, vw - 40);
      var th = Math.min(vh - 40, 860);
      var r = p.getBoundingClientRect();

      var corner = q('.resize-corner', p);
      if (corner) {
        dragHandle(corner, tw - r.width, th - r.height);
      }
      r = p.getBoundingClientRect();
      var bar = q('.panel-top-bar', p);
      if (bar) {
        var bx = bar.getBoundingClientRect();
        var grab = { left: bx.left + 60, top: bx.top + bx.height / 2 };
        var destLeft = vw - r.width - 20, destTop = 20;
        fire(bar, 'mousedown', grab.left, grab.top);
        fire(document, 'mousemove', grab.left + (destLeft - r.left) / 2, grab.top + (destTop - r.top) / 2);
        fire(document, 'mousemove', grab.left + (destLeft - r.left), grab.top + (destTop - r.top));
        fire(document, 'mouseup', grab.left + (destLeft - r.left), grab.top + (destTop - r.top));
      }
    } catch (e) { /* keep vendor geometry */ }
  }

  /* ---------- Split: half / half ---------- */
  function toggleSplit() {
    try {
      var p = panel();
      if (!p) return;
      if (p.classList.contains('is-floating')) {
        var fb = toolBtn('float');
        if (fb) fb.click();
        setTimeout(toggleSplit, 250);
        return;
      }
      var resizer = q('.side-resizer', p);
      if (!resizer) return;
      var cur = p.getBoundingClientRect().width;
      var half = Math.round(window.innerWidth / 2);
      if (splitSavedWidth === null && Math.abs(cur - half) > 8) {
        splitSavedWidth = cur;
        dragHandle(resizer, cur - half, 0);
      } else {
        var back = splitSavedWidth || 420;
        splitSavedWidth = null;
        dragHandle(resizer, cur - back, 0);
      }
    } catch (e) { /* keep vendor layout */ }
  }

  /* ---------- Fullscreen: fill without stretching ---------- */
  function videoEl() {
    var vs = document.querySelectorAll('video.video-stream');
    for (var i = 0; i < vs.length; i++) {
      var r = vs[i].getBoundingClientRect();
      if (r.width > 0 && r.height > 0) return vs[i];
    }
    return null;
  }

  function clearFill() {
    var v = q('video.video-stream');
    if (v) { v.style.transform = ''; v.style.transformOrigin = ''; }
    var w = v && v.parentElement;
    if (w) w.style.overflow = '';
  }

  function applyFill() {
    var fsEl = document.fullscreenElement;
    var pill = q('#horus-fill-pill');
    if (!fsEl) {
      clearFill();
      if (pill) pill.remove();
      if (fillTimer) { clearInterval(fillTimer); fillTimer = null; }
      return;
    }
    ensurePill();
    var v = videoEl();
    if (!v) return;
    if (!fillPref || !v.videoWidth || !v.videoHeight) { clearFill(); return; }

    v.style.transform = '';
    v.style.transformOrigin = '50% 50%';
    var r = v.getBoundingClientRect();
    var a = v.videoWidth / v.videoHeight;
    var imgW, imgH;
    if (r.width / r.height > a) { imgH = r.height; imgW = r.height * a; }
    else { imgW = r.width; imgH = r.width / a; }
    var s = Math.max(r.width / imgW, r.height / imgH);
    /* A portrait phone on a landscape screen would need a huge crop: keep fit then. */
    if (s > 2.0) { clearFill(); return; }
    if (s > 1.002) {
      v.style.transform = 'scale(' + s.toFixed(4) + ')';
      if (v.parentElement) v.parentElement.style.overflow = 'hidden';
    }
  }

  function ensurePill() {
    if (q('#horus-fill-pill')) { updatePill(); return; }
    var host = document.fullscreenElement;
    if (!host) return;
    var b = document.createElement('button');
    b.id = 'horus-fill-pill';
    b.type = 'button';
    b.style.cssText = [
      'position:absolute', 'top:12px', 'left:12px', 'z-index:2147483647',
      'padding:6px 12px', 'border:0', 'border-radius:999px', 'cursor:pointer',
      'background:rgba(15,23,42,.82)', 'color:#fff',
      'font:600 12px/1 system-ui,sans-serif', 'opacity:.75'
    ].join(';');
    b.addEventListener('click', function (e) {
      e.stopPropagation();
      fillPref = !fillPref;
      localStorage.setItem(FILL_KEY, fillPref ? '1' : '0');
      updatePill();
      applyFill();
    }, true);
    host.appendChild(b);
    updatePill();
  }

  function updatePill() {
    var b = q('#horus-fill-pill');
    if (b) b.textContent = fillPref ? 'Fill (tap to fit)' : 'Fit (tap to fill)';
  }

  document.addEventListener('fullscreenchange', function () {
    setTimeout(applyFill, 150);
    if (document.fullscreenElement && !fillTimer) {
      fillTimer = setInterval(applyFill, 700);
    }
  });
  window.addEventListener('resize', function () { setTimeout(applyFill, 100); });

  /* ---------- Title bar clicks ---------- */
  document.addEventListener('click', function (e) {
    try {
      var btn = e.target && e.target.closest && e.target.closest('.panel-tools .tool-btn');
      if (!btn) return;
      var role = roleOf(btn);
      if (role === 'split') {
        e.preventDefault();
        e.stopPropagation();
        e.stopImmediatePropagation();
        toggleSplit();
      } else if (role === 'float') {
        setTimeout(fitFloating, 250);
      }
    } catch (err) { /* vendor behaviour continues */ }
  }, true);

  /* Relabel the split icon so its tooltip matches what it now does. */
  setInterval(function () {
    var sp = toolBtn('split');
    if (sp && sp.title !== 'Split screen') {
      sp.title = 'Split screen';
      sp.setAttribute('data-tooltip', 'Split screen');
    }
  }, 1500);
})();

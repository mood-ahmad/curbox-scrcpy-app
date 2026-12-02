/* Injected by Horus: floating entry point to the Live Location page. */
(function () {
  if (window.__horusLiveLocInjected) return;
  window.__horusLiveLocInjected = true;

  function addButton() {
    if (document.getElementById('horus-live-loc-btn')) return;
    if (location.pathname.indexOf('/location.html') === 0) return;
    var b = document.createElement('a');
    b.id = 'horus-live-loc-btn';
    b.href = '/location.html';
    b.target = '_blank';
    b.rel = 'noopener';
    b.textContent = '📍 Live Location';
    b.style.cssText = [
      'position:fixed', 'right:16px', 'bottom:16px', 'z-index:2147483647',
      'background:#1f6feb', 'color:#fff', 'font:600 13px/1 "Segoe UI",Roboto,system-ui,sans-serif',
      'padding:10px 14px', 'border-radius:999px', 'text-decoration:none',
      'box-shadow:0 4px 14px rgba(0,0,0,0.45)', 'cursor:pointer',
      'display:flex', 'align-items:center', 'gap:6px'
    ].join(';');
    document.body.appendChild(b);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', addButton);
  } else {
    addButton();
  }
  // the console is an SPA; re-add if a re-render drops the button
  setInterval(addButton, 3000);
})();

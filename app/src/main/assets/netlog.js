/*
 * Records what a login page sends (fetch, XHR, form submits, beacons) so a failure report shows the
 * actual login request. Kept in sessionStorage so it survives page changes on the same site.
 * Password-like values are never stored. Safe to inject more than once.
 */
(function () {
  if (window.__cpaHooked) return;
  window.__cpaHooked = true;
  var KEY = '__cpaNet', MAX = 60;
  var SECRET = /pass|pwd|secret|pin\b|cvv|cvc|card/i;

  function log(e) {
    try {
      var a = JSON.parse(sessionStorage.getItem(KEY) || '[]');
      e.t = Date.now();
      e.page = location.href;
      a.push(e);
      if (a.length > MAX) a = a.slice(-MAX);
      sessionStorage.setItem(KEY, JSON.stringify(a));
    } catch (x) { }
  }

  function abs(u) { try { return new URL(String(u), location.href).href; } catch (x) { return String(u); } }

  function pairs(list) {
    return list.map(function (p) {
      return encodeURIComponent(p[0]) + '=' + encodeURIComponent(SECRET.test(p[0]) ? '***' : String(p[1]));
    }).join('&');
  }

  function body(b) {
    if (b == null) return null;
    try {
      if (typeof b !== 'string') {
        if (typeof URLSearchParams !== 'undefined' && b instanceof URLSearchParams) {
          var l = []; b.forEach(function (v, k) { l.push([k, v]); }); return pairs(l);
        }
        if (typeof FormData !== 'undefined' && b instanceof FormData) {
          var f = []; b.forEach(function (v, k) { f.push([k, typeof v === 'string' ? v : '[file]']); }); return pairs(f);
        }
        return '[' + ((b.constructor && b.constructor.name) || typeof b) + ']';
      }
    } catch (x) { return null; }
    var s = String(b).slice(0, 4000);
    // key=value and "key":"value" forms
    s = s.replace(/((?:^|&)[^=&]*(?:pass|pwd|secret)[^=&]*=)[^&]*/gi, '$1***');
    s = s.replace(/("[^"]*(?:pass|pwd|secret)[^"]*"\s*:\s*)("(?:[^"\\]|\\.)*"|[^,}\s]+)/gi, '$1"***"');
    return s;
  }

  var F = window.fetch;
  if (F) {
    window.fetch = function (input, init) {
      try {
        log({ kind: 'fetch', method: String((init && init.method) || (input && input.method) || 'GET').toUpperCase(),
              url: abs((input && input.url) || input), body: body(init && init.body) });
      } catch (x) { }
      return F.apply(this, arguments);
    };
  }

  var X = XMLHttpRequest.prototype, open = X.open, send = X.send;
  X.open = function (m, u) { this.__cpa = { method: String(m).toUpperCase(), url: abs(u) }; return open.apply(this, arguments); };
  X.send = function (b) {
    try { if (this.__cpa) log({ kind: 'xhr', method: this.__cpa.method, url: this.__cpa.url, body: body(b) }); } catch (x) { }
    return send.apply(this, arguments);
  };

  function formLog(f, how) {
    try {
      var l = [];
      for (var i = 0; i < f.elements.length; i++) {
        var e = f.elements[i];
        if (!e.name || e.disabled) continue;
        if ((e.type === 'checkbox' || e.type === 'radio') && !e.checked) continue;
        if (e.type === 'submit' || e.type === 'button' || e.type === 'image') continue;
        l.push([e.name, e.type === 'password' ? '***' : e.value]);
      }
      log({ kind: 'form-' + how, method: String(f.getAttribute('method') || 'GET').toUpperCase(),
            url: abs(f.getAttribute('action') || location.href), target: f.getAttribute('target') || '', body: pairs(l) });
    } catch (x) { }
  }
  document.addEventListener('submit', function (e) { if (e.target && e.target.tagName === 'FORM') formLog(e.target, 'submit'); }, true);
  var submit = HTMLFormElement.prototype.submit;
  HTMLFormElement.prototype.submit = function () { formLog(this, 'call'); return submit.apply(this, arguments); };

  if (navigator.sendBeacon) {
    var beacon = navigator.sendBeacon.bind(navigator);
    navigator.sendBeacon = function (u, d) { log({ kind: 'beacon', method: 'POST', url: abs(u), body: body(d) }); return beacon(u, d); };
  }
})();

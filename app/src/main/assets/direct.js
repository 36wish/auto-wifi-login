/*
 * Only used when the login page is loaded through the WiFi directly (see Net.java).
 * Android lets the app answer page requests itself, but it never shows the app what a form or a
 * script sends in a POST. So this script turns each POST into a request the app can see: the body
 * travels in three extra URL fields, which the app strips off before sending the real POST.
 */
(function () {
  if (window.__cpaDirect) return;
  window.__cpaDirect = 1;
  var M = '__cpa_m', B = '__cpa_b', T = '__cpa_t';

  // Put the address bar back to the real URL after a POST result page loads.
  try {
    var i = location.href.indexOf(M + '=');
    if (i > 0) {
      var clean = location.href.slice(0, i - 1);
      history.replaceState(history.state, '', clean);
    }
  } catch (e) { }

  function b64(s) {
    try { return btoa(unescape(encodeURIComponent(s))); } catch (e) { return btoa(s); }
  }
  function wrap(url, method, body, type) {
    var u = new URL(url, location.href);
    var base = u.href.split('#')[0];
    return base + (base.indexOf('?') >= 0 ? '&' : '?') + M + '=' + encodeURIComponent(method) +
      '&' + B + '=' + encodeURIComponent(b64(body || '')) + (type ? '&' + T + '=' + encodeURIComponent(type) : '');
  }
  function encodeParams(fd) {
    var p = [];
    fd.forEach(function (v, k) {
      if (typeof v === 'string') p.push(encodeURIComponent(k).replace(/%20/g, '+') + '=' + encodeURIComponent(v).replace(/%20/g, '+'));
    });
    return p.join('&');
  }
  function needsBody(m) { m = (m || 'GET').toUpperCase(); return m !== 'GET' && m !== 'HEAD'; }

  // ---- forms
  function postForm(form, submitter) {
    var method = (submitter && submitter.getAttribute && submitter.getAttribute('formmethod')) || form.getAttribute('method') || 'get';
    if (method.toLowerCase() !== 'post') return false;
    var action = (submitter && submitter.getAttribute && submitter.getAttribute('formaction')) || form.getAttribute('action') || location.href;
    var fd = new FormData(form);
    if (submitter && submitter.name) fd.append(submitter.name, submitter.value || '');
    var win = window;
    var target = (submitter && submitter.getAttribute && submitter.getAttribute('formtarget')) || form.getAttribute('target');
    if (target === '_top') win = window.top; else if (target === '_parent') win = window.parent;
    go(win, wrap(action, 'POST', encodeParams(fd), 'application/x-www-form-urlencoded'));
    return true;
  }
  // A browser keeps only the last form submission planned in one go: a page whose button calls
  // form.submit() and then lets the button submit too sends one POST, not two. Do the same, because
  // here each navigation really is sent (Cisco's consent page refused the second one with an empty reply).
  var pending = null;
  function go(win, url) {
    if (pending) clearTimeout(pending);
    pending = setTimeout(function () { pending = null; win.location.assign(url); }, 0);
  }
  window.addEventListener('submit', function (e) {
    if (e.defaultPrevented) return;
    var f = e.target;
    if (!f || f.tagName !== 'FORM') return;
    if (postForm(f, e.submitter)) e.preventDefault();
  }, false);
  var nativeSubmit = HTMLFormElement.prototype.submit;
  HTMLFormElement.prototype.submit = function () {
    if (!postForm(this, null)) nativeSubmit.call(this);
  };

  // ---- XMLHttpRequest
  var X = XMLHttpRequest.prototype, xOpen = X.open, xSend = X.send, xHeader = X.setRequestHeader;
  X.open = function (method, url, async, user, pass) {
    this.__cpa = { method: method, url: url, async: async !== false, headers: [] };
    return xOpen.apply(this, arguments);
  };
  X.setRequestHeader = function (k, v) {
    if (this.__cpa) this.__cpa.headers.push([k, v]);
    return xHeader.apply(this, arguments);
  };
  X.send = function (body) {
    var c = this.__cpa;
    if (c && needsBody(c.method)) {
      var type = null, text = '';
      for (var i = 0; i < c.headers.length; i++) if (String(c.headers[i][0]).toLowerCase() === 'content-type') type = c.headers[i][1];
      if (body == null) text = '';
      else if (typeof body === 'string') { text = body; if (!type) type = 'text/plain;charset=UTF-8'; }
      else if (body instanceof URLSearchParams) { text = body.toString(); type = type || 'application/x-www-form-urlencoded;charset=UTF-8'; }
      else if (body instanceof FormData) { text = encodeParams(body); type = 'application/x-www-form-urlencoded'; }
      else { try { text = String(body); } catch (e) { text = ''; } }
      xOpen.call(this, 'GET', wrap(c.url, c.method.toUpperCase(), text, type), c.async);
      for (var j = 0; j < c.headers.length; j++) {
        if (String(c.headers[j][0]).toLowerCase() !== 'content-type') xHeader.call(this, c.headers[j][0], c.headers[j][1]);
      }
      return xSend.call(this, null);
    }
    return xSend.apply(this, arguments);
  };

  // ---- fetch
  if (window.fetch) {
    var nativeFetch = window.fetch;
    window.fetch = function (input, init) {
      var req;
      try { req = new Request(input, init); } catch (e) { return nativeFetch.apply(this, arguments); }
      if (!needsBody(req.method)) return nativeFetch.apply(this, arguments);
      var method = req.method.toUpperCase(), type = req.headers.get('content-type');
      return req.clone().text().then(function (text) {
        var h = new Headers(req.headers);
        h.delete('content-type');
        return nativeFetch(wrap(req.url, method, text, type), {
          method: 'GET', headers: h, credentials: req.credentials, cache: 'no-store',
          redirect: req.redirect, referrer: req.referrer, signal: init && init.signal
        });
      });
    };
  }
})();

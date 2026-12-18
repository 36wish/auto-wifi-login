/*
 * Snapshot of the page for the failure report, with enough to rebuild it later:
 *   html     the live DOM, including open shadow roots (as declarative <template shadowrootmode>)
 *   frames   same-origin frames, the same way
 *   styles   every stylesheet: its address, and its text when the page lets us read it
 *   scripts  script addresses (inline scripts are already in the html)
 *   fields   live state of every form field (typed values, ticks, disabled); passwords never stored
 *   storage  cookies visible to scripts, localStorage and sessionStorage (short values only)
 *   net      what the page sent (see netlog.js)
 *   view     viewport, scroll position, pixel ratio, user agent
 * Returns a plain object; the app turns it into files.
 */
(function () {
  var MAX_HTML = 1500000, MAX_CSS = 300000, MAX_CSS_TOTAL = 2000000;

  function roots(d) {
    var r = [];
    try {
      var els = d.querySelectorAll('*');
      for (var i = 0; i < els.length && i < 20000; i++) {
        var s = els[i].shadowRoot;
        if (s) { r.push(s); r = r.concat(roots(s)); }
      }
    } catch (e) { }
    return r;
  }

  function attrs(el) {
    var s = '';
    for (var i = 0; i < el.attributes.length; i++) {
      var a = el.attributes[i];
      s += ' ' + a.name + '="' + String(a.value).replace(/&/g, '&amp;').replace(/"/g, '&quot;') + '"';
    }
    return s;
  }

  function ser(d) {
    try {
      var el = d.documentElement, inner;
      var rs = roots(d);
      if (el.getHTML) inner = el.getHTML({ serializableShadowRoots: true, shadowRoots: rs });
      else inner = el.innerHTML;
      var dt = d.doctype ? '<!DOCTYPE ' + d.doctype.name + '>\n' : '';
      var h = dt + '<html' + attrs(el) + '>' + inner + '</html>';
      if (h.length > MAX_HTML) h = h.slice(0, MAX_HTML) + '<!-- truncated -->';
      return '<!-- ' + d.location.href + ' -->\n' + h;
    } catch (e) { return ''; }
  }

  function scopes(d) { return [d].concat(roots(d)); }

  function path(el) {
    var p = [];
    for (var n = el; n && n.nodeType === 1 && p.length < 12; n = n.parentElement) {
      var s = n.tagName.toLowerCase();
      if (n.id) { p.unshift(s + '#' + n.id); break; }
      var i = 1, sib = n;
      while ((sib = sib.previousElementSibling)) if (sib.tagName === n.tagName) i++;
      p.unshift(s + ':nth-of-type(' + i + ')');
    }
    return p.join(' > ');
  }

  var cssTotal = 0;
  function sheetText(sh) {
    try {
      var rules = sh.cssRules, t = '';
      for (var i = 0; i < rules.length && t.length < MAX_CSS; i++) t += rules[i].cssText + '\n';
      cssTotal += t.length;
      return cssTotal > MAX_CSS_TOTAL ? null : t;
    } catch (e) { return null; } // another site's stylesheet: the app downloads it instead
  }

  var d = document, out = { url: location.href, title: d.title, html: ser(d), frames: [],
                            styles: [], scripts: [], fields: [], storage: {}, net: [], view: {} };

  var fr = d.querySelectorAll('iframe,frame');
  for (var i = 0; i < fr.length && i < 5; i++) {
    try { out.frames.push(ser(fr[i].contentDocument) || '<!-- empty frame -->'); }
    catch (e) { out.frames.push('<!-- cross-origin frame: ' + (fr[i].src || '') + ' -->'); }
  }

  scopes(d).forEach(function (scope, si) {
    var sheets = [];
    try { if (scope.styleSheets) for (var k = 0; k < scope.styleSheets.length; k++) sheets.push(scope.styleSheets[k]); } catch (e) { }
    try { if (scope.adoptedStyleSheets) scope.adoptedStyleSheets.forEach(function (s) { sheets.push(s); }); } catch (e) { }
    sheets.forEach(function (sh) {
      if (out.styles.length >= 80) return;
      var owner = sh.ownerNode ? sh.ownerNode.tagName.toLowerCase() : 'adopted';
      out.styles.push({ href: sh.href || '', media: sh.media ? sh.media.mediaText : '', owner: owner,
                        scope: si === 0 ? 'document' : 'shadow', text: owner === 'style' ? null : sheetText(sh) });
    });
    try {
      scope.querySelectorAll('script').forEach(function (s) {
        if (out.scripts.length < 80) out.scripts.push({ src: s.src || '', type: s.type || '', module: s.type === 'module', inlineChars: s.src ? 0 : (s.textContent || '').length });
      });
    } catch (e) { }
    try {
      scope.querySelectorAll('input,select,textarea,button,[role=checkbox],[role=button],[contenteditable=true]').forEach(function (el) {
        if (out.fields.length >= 300) return;
        var r = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 0, height: 0, x: 0, y: 0 };
        var f = { path: path(el), scope: si === 0 ? 'document' : 'shadow', tag: el.tagName.toLowerCase(), type: el.type || '',
                  name: el.getAttribute('name') || '', id: el.id || '', disabled: !!el.disabled, readOnly: !!el.readOnly,
                  required: !!el.required, rect: [Math.round(r.x), Math.round(r.y), Math.round(r.width), Math.round(r.height)] };
        if (el.type === 'checkbox' || el.type === 'radio') f.checked = !!el.checked;
        else if (el.getAttribute('role') === 'checkbox') f.checked = el.getAttribute('aria-checked') === 'true';
        else if (el.type === 'password') f.value = el.value ? '***' : '';
        else if (el.tagName === 'BUTTON') f.text = (el.innerText || el.textContent || '').trim().slice(0, 80);
        else if ('value' in el) f.value = String(el.value).slice(0, 300);
        out.fields.push(f);
      });
    } catch (e) { }
  });

  function store(s) {
    var o = {};
    try {
      for (var i = 0; i < s.length && i < 50; i++) {
        var k = s.key(i);
        if (k === '__cpaNet') continue;
        var v = s.getItem(k) || '';
        o[k] = v.length > 500 ? v.slice(0, 500) + '...(' + v.length + ' chars)' : v;
      }
    } catch (e) { }
    return o;
  }
  try { out.storage.cookie = d.cookie; } catch (e) { }
  try { out.storage.local = store(localStorage); } catch (e) { }
  try { out.storage.session = store(sessionStorage); } catch (e) { }
  try { out.net = JSON.parse(sessionStorage.getItem('__cpaNet') || '[]'); } catch (e) { }
  out.view = { w: innerWidth, h: innerHeight, scrollX: scrollX, scrollY: scrollY, dpr: devicePixelRatio,
               ua: navigator.userAgent, lang: navigator.language };
  return out;
})()

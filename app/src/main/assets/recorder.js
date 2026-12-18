/*
 * Recorder used on the visible login page: watches what the user taps and types so the app can
 * replay it next time on this portal. Passwords are never recorded. Returns and clears the buffer
 * each time it is called.
 */
(function (profile) {
  'use strict';
  var w = window;
  if (!w.__cpaRec) {
    w.__cpaRec = [];
    var clip = function (s, n) { s = (s || '').replace(/\s+/g, ' ').trim(); return s.length > n ? s.slice(0, n) : s; };
    var desc = function (el) {
      var tag = el.tagName.toLowerCase();
      var idx = Array.prototype.indexOf.call(document.getElementsByTagName(tag), el);
      return { tag: tag, id: el.id || '', name: el.getAttribute('name') || '', type: el.type || '',
               text: clip(el.innerText || el.textContent || el.value || el.getAttribute('aria-label') || '', 60),
               f: 0, idx: idx };
    };
    var kindFor = function (v) {
      for (var k in profile) if (profile[k] && profile[k] === v) return k;
      return null;
    };
    document.addEventListener('change', function (e) {
      var el = e.target;
      if (!el || !el.tagName) return;
      var type = (el.type || '').toLowerCase();
      if (type === 'password') return;
      if (type === 'checkbox') { if (el.checked) w.__cpaRec.push({ type: 'check', d: desc(el) }); return; }
      if (type === 'radio') { if (el.checked) w.__cpaRec.push({ type: 'radio', d: desc(el) }); return; }
      if (el.tagName === 'SELECT') { w.__cpaRec.push({ type: 'select', d: desc(el), v: el.value }); return; }
      if (el.value) {
        var k = kindFor(el.value);
        w.__cpaRec.push(k ? { type: 'fill', d: desc(el), kind: k } : { type: 'fill', d: desc(el), kind: 'literal', v: el.value });
      }
    }, true);
    document.addEventListener('click', function (e) {
      var el = e.target && e.target.closest ?
        e.target.closest('button,input[type=submit],input[type=button],input[type=image],a,[role=button],[onclick],[data-ember-action],[ng-click],[data-ng-click],[jsaction]') : null;
      if (el) w.__cpaRec.push({ type: 'click', d: desc(el) });
    }, true);
    document.addEventListener('submit', function (e) {
      if (e.target && e.target.tagName === 'FORM') w.__cpaRec.push({ type: 'submit', d: desc(e.target) });
    }, true);
  }
  var out = { pageKey: location.host + location.pathname, actions: w.__cpaRec.slice() };
  w.__cpaRec.length = 0;
  return out;
})

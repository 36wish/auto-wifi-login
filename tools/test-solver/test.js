const { JSDOM } = require('jsdom');
const fs = require('fs');
const src = fs.readFileSync(process.argv[2], 'utf8');
const profile = { firstName: 'Felix', lastName: 'Lee', fullName: 'Felix Lee', email: 'f@example.com', phone: '021000000', room: '512', zip: '', company: '' };

function run(html, cfg) {
  const dom = new JSDOM(html, { runScripts: 'dangerously', url: 'http://portal.example.net/login' });
  const w = dom.window;
  w.__clicks = [];
  w.document.addEventListener('click', e => w.__clicks.push((e.target.innerText || e.target.textContent || e.target.value || '').trim()), true);
  w.HTMLFormElement.prototype.requestSubmit = function () { w.__clicks.push('SUBMIT:' + (this.id || 'form')); };
  w.HTMLFormElement.prototype.submit = function () { w.__clicks.push('SUBMIT:' + (this.id || 'form')); };
  const fn = w.eval(src);
  const r = fn(Object.assign({ profile, acceptTerms: true, act: true, recipe: null, avoid: [] }, cfg || {}));
  return { r, w };
}
let fail = 0;
function t(name, html, check, cfg) {
  const { r, w } = run(html, cfg);
  let ok, msg = '';
  try { ok = check(r, w); } catch (e) { ok = false; msg = e.message; }
  if (!ok) fail++;
  console.log((ok ? 'PASS ' : 'FAIL ') + name + (ok ? '' : '\n   ' + msg + ' ' + JSON.stringify({ clicked: r.clicked && r.clicked.text, actions: r.actions.map(a => a.type + ':' + (a.kind || a.d.text || a.d.name)), blockers: r.blockers, cand: r.candidates, mustStop: r.mustStop })));
}
const v = (w, sel) => w.document.querySelector(sel);

t('cafe click-through, skips newsletter, enables disabled button', `
 <h1>Welcome to Bean Cafe Free WiFi</h1>
 <a href="/terms">Terms and Conditions</a>
 <label><input type=checkbox id=tos onclick="document.getElementById('go').disabled=!this.checked"> I accept the terms and conditions</label>
 <label><input type=checkbox id=news> Send me special offers by email</label>
 <button id=go disabled>Connect</button>`,
 (r, w) => v(w,'#tos').checked && !v(w,'#news').checked && r.clicked && r.clicked.id === 'go');

t('hotel room + surname, avoids premium', `
 <form><p>Guest internet</p>
 <label for=r>Room number *</label><input id=r name=room required>
 <label for=s>Surname *</label><input id=s name=lname required>
 <button type=button>Buy Premium 24h $9.99</button>
 <input type=submit value="Log in"></form>`,
 (r, w) => v(w,'#r').value === '512' && v(w,'#s').value === 'Lee' && r.clicked && r.clicked.text === 'Log in');

t('email gate, avoids Facebook login', `
 <form id=f><input name=fullname placeholder="Your name"><input type=email name=em placeholder="Email address">
 <button type=button class=fb>Continue with Facebook</button>
 <button type=submit>Get online</button></form>`,
 (r, w) => v(w,'[name=fullname]').value === 'Felix Lee' && v(w,'[name=em]').value === 'f@example.com' && r.clicked.text === 'Get online');

t('voucher page stops for user', `
 <form><label>Access code</label><input name=code required><button>Connect</button></form>`,
 (r) => r.mustStop && r.blockers.some(b => b.kind === 'code') && !r.clicked);

t('spanish', `
 <div><input type=checkbox id=a><label for=a>Acepto los términos y condiciones</label></div>
 <button onclick="0">Cancelar</button><button id=c>Conectar</button>`,
 (r, w) => v(w,'#a').checked && r.clicked.id === 'c');

t('chinese', `
 <label><input type=checkbox id=a>我已阅读并同意《服务条款》</label>
 <a href="#" id=b class="btn">一键上网</a>`,
 (r, w) => v(w,'#a').checked && r.clicked.id === 'b');

t('free vs premium radio', `
 <form><label><input type=radio name=plan value=free id=fr> Free 30 minutes</label>
 <label><input type=radio name=plan value=p id=pr> Premium unlimited $5</label>
 <input type=submit value=Continue></form>`,
 (r, w) => v(w,'#fr').checked && !v(w,'#pr').checked && r.clicked.text === 'Continue');

t('success page detected, nothing pressed', `<h2>You are now connected!</h2><a href="/logout">Log out</a>`,
 (r) => r.success && !r.clicked);

t('div button', `<p>Free WiFi by CityNet</p><div class="btn-primary" id=d onclick="0">Start browsing</div><div class=footer><a href=/privacy>Privacy policy</a></div>`,
 (r) => r.clicked && r.clicked.id === 'd');

t('terms off -> stops', `<label><input type=checkbox id=tos> I agree to the terms</label><button>Connect</button>`,
 (r, w) => r.mustStop && !v(w,'#tos').checked && !r.clicked, { acceptTerms: false });

t('password page stops', `<form><input name=user placeholder=Username><input type=password name=pw><button>Sign in</button></form>`,
 (r) => r.mustStop && r.blockers.some(b => b.kind === 'password') && !r.clicked);

t('only a single unlabeled-ish button', `<p>Bienvenue</p><form><input type=image src=x.png alt="" id=img></form>`,
 (r) => r.clicked && r.clicked.id === 'img');

t('form with no button gets submitted', `<form id=f><input type=email name=e></form><p>Enter email to continue</p>`,
 (r, w) => w.__clicks.includes('SUBMIT:f'));

t('replay recipe clicks recorded element over heuristic', `
 <input id=x name=guestcode><button id=a>Connect</button><span id=b role=button>Next step</span>`,
 (r, w) => v(w,'#x').value === 'ABC' && r.clicked.id === 'b' && r.replayed,
 { recipe: { 'portal.example.net/login': [ { type: 'fill', kind: 'literal', v: 'ABC', d: { tag: 'input', id: 'x', f: 0, idx: 0 } }, { type: 'click', d: { tag: 'span', id: 'b', f: 0, idx: 0 } } ] } });

t('avoid list lowers repeated button', `<button id=a>Continue</button><button id=b>Connect</button>`,
 (r) => r.clicked.id === 'a' || r.clicked.id === 'b');

console.log(fail ? fail + ' FAILED' : 'ALL PASSED');
t('nav-heavy page picks the real action', `
 <nav><a href="/">Home</a><a href="/help">Help</a><a href="/lang">English</a><a href="/about">About us</a></nav>
 <main><h1>Airport Free WiFi</h1><p>Enjoy 2 hours free.</p><a href="/auth?go=1" class="cta" id=cta>Accept &amp; Connect</a>
 <a href="/premium">Upgrade to Premium</a></main><footer><a href="/terms">Terms of use</a></footer>`,
 (r) => r.clicked && r.clicked.id === 'cta');
t('styled hidden checkbox with label', `
 <style>.cb{display:none}</style><input type=checkbox class=cb id=k><label for=k>I have read and agree to the Acceptable Use Policy</label>
 <button id=g>Continue</button>`,
 (r, w) => v(w,'#k').checked && r.clicked.id === 'g');
console.log(fail ? fail + ' FAILED' : 'ALL PASSED (extra)');
process.exitCode = fail ? 1 : 0;

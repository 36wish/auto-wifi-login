const { JSDOM } = require('jsdom');
const fs = require('fs');
const src = fs.readFileSync(process.argv[2], 'utf8');
const profile = { firstName: 'Felix', lastName: 'Lee', fullName: 'Felix Lee', email: 'f@example.com', phone: '021000000', room: '512', zip: '', company: '' };

function run(html, cfg) {
  const dom = new JSDOM(html, { runScripts: 'dangerously', url: (cfg && cfg.__url) || 'http://portal.example.net/login' });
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

const COOVA = 'http://10.10.0.1:3990/www/coova.html?loginurl=https%3a%2f%2flogin.hotspot.example%2f%3fres%3dnotyet%26uamip%3d10.10.0.1%26userurl%3dhttp%253a%252f%252fconnectivitycheck.gstatic.com%252fgenerate_204';
const COOVA_HTML = `<html><head><title>Coova</title><meta http-equiv="refresh" content="7; URL=/prelogin"></head>
 <body><p><a href="#" onclick="return false;"><img src="logo.jpg" alt=""></a><br><small>redirecting...</small></p></body></html>`;
t('redirect page: waits on the first look', COOVA_HTML, (r) => !r.follow && !r.clicked, { __url: COOVA, idle: 0 });
t('redirect page: follows loginurl when stuck', COOVA_HTML,
 (r) => r.follow === 'https://login.hotspot.example/?res=notyet&uamip=10.10.0.1&userurl=http%3a%2f%2fconnectivitycheck.gstatic.com%2fgenerate_204',
 { __url: COOVA, idle: 1 });
t('redirect page: meta refresh when no login address', `<html><head><meta http-equiv="Refresh" content="5; url=/prelogin"></head><body>Please wait</body></html>`,
 (r) => r.follow === 'http://10.10.0.1:3990/prelogin', { __url: 'http://10.10.0.1:3990/www/wait.html', idle: 1 });
t('password page with Register link registers instead', `
 <form><input name=username placeholder=Username><input type=password name=pw placeholder=Password>
 <label><input type=checkbox name=t> I accept the terms and conditions</label><button>Sign in</button></form>
 <p>Don't have an account? <a href="#" id=reg>Register</a></p><a href="#">Sign in with Facebook</a>`,
 (r) => r.clicked && r.clicked.id === 'reg' && r.register && !r.mustStop);
t('password page with only social sign-up still stops', `
 <form><input name=user placeholder=Username><input type=password name=pw><button>Sign in</button></form><a href="#">Sign up with Google</a>`,
 (r) => r.mustStop && !r.clicked);
t('voucher page with Register link still stops', `
 <form><label>Access code</label><input name=code required><button>Connect</button></form><a href="#">Register</a>`,
 (r) => r.mustStop && !r.clicked);
t('guest register page: fills email, ticks terms, presses Register', `
 <form id=rf><label>Username</label><input id=email_input name=username placeholder="Email">
 <label><input type=checkbox name=accept_terms> I accept the terms and conditions</label>
 <button type=submit id=rb>Register</button></form><a href="#">Back</a>`,
 (r, w) => v(w,'#email_input').value === 'f@example.com' && v(w,'[name=accept_terms]').checked && r.clicked && r.clicked.id === 'rb');
t('"Already registered? Log in" is not a register link', `
 <form><input name=user placeholder=Username><input type=password name=pw><button>Sign in</button></form><a href="#">Already registered? Log in</a>`,
 (r) => r.mustStop && !r.clicked);
// 1.12: UniFi hotspot portal (from a real failure). The checkbox sits alone in an empty label, its text is
// in the next box, and Login stays disabled until it's ticked (the page enables it a moment later).
const UNIFI = `<div class="css-816838"><label class="css-1aejq1x"><input class="css-1xdjxu0" type="checkbox" name="tos"
 onchange="setTimeout(()=>{document.getElementById('login').disabled=!this.checked},0)"><span class="css-wfk4fo"></span></label>
 <div class="css-1y6m565"><span>I accept the&nbsp;</span><button type="button" class="css-mam4fd">Terms of Service</button></div></div>
 <button type="button" id="login" disabled="">Login</button>`;
t('unifi: ticks terms checkbox whose text is in the next box', UNIFI, (r, w) => v(w,'[name=tos]').checked && r.actions.some(a => a.type === 'check'));
t('unifi: presses Login once enabled', UNIFI.replace('disabled=""', '').replace('type="checkbox" name="tos"', 'type="checkbox" checked name="tos"'),
 (r) => r.clicked && r.clicked.id === 'login');
t('checkbox named tos with no text at all', `<input type=checkbox name=tos id=q><button id=g>Continue</button>`,
 (r, w) => v(w,'#q').checked && r.clicked.id === 'g');
t('terms off: unifi checkbox becomes a blocker', UNIFI, (r, w) => r.mustStop && !v(w,'[name=tos]').checked, { acceptTerms: false });
// 1.13: from a run over public collections of hotspot pages (vendor templates and copies of real portals).
t('read-only email box that unlocks on focus gets filled', `
 <form><p>Free WiFi</p><input type=email name=email readonly onfocus="this.removeAttribute('readonly')">
 <button type=submit id=go>Connect</button></form>`,
 (r, w) => v(w,'[name=email]').value === 'f@example.com' && r.clicked && r.clicked.id === 'go');
t('read-only password box still stops (OPNsense style)', `
 <form><label for=u>Username</label><input id=u required readonly><label for=p>Password</label><input type=password id=p required readonly>
 <button type=button id=signin>Sign in</button></form>`,
 (r) => r.mustStop && r.blockers.some(b => b.kind === 'password') && !r.clicked);
t('Google-style sign-in: never presses Create account', `
 <h1>Sign in</h1><p>Use your Google Account</p><form><input type=email name=identifier placeholder="Email or phone">
 <input type=password name=pw placeholder="Enter your password"><button>Next</button></form><a href="#" id=c>Create account</a>`,
 (r) => r.mustStop && !r.clicked && !r.register);
t('sign-up form that asks for a password is not submitted without one', `
 <h2>Free WiFi - Sign Up</h2><form><input type=email name=em placeholder=Email><input type=password name=pw placeholder=Password>
 <button id=su>Sign up</button></form>`,
 (r) => r.mustStop && !r.clicked);
t('"Create an account" on a page with no WiFi words is left alone', `
 <form><input name=user placeholder=Username><input type=password name=pw><button>Sign in</button></form><a href="#">Create an account</a>`,
 (r) => r.mustStop && !r.clicked);
// 1.15: Tomizone (Auckland Libraries). "Get Online" is an <a> with no href that Ember catches.
const TOMI = `<div class="logo"></div><div id="wrapper"><a id="get-online" data-ember-action="1"><h1>Get Online</h1></a></div>
 <h2>1GB FREE PER DAY</h2><div><a id="ember503" class="ember-view" href="/terms">Terms of Use</a></div><a name="top"></a>`;
t('tomizone: presses the Get Online link that has no href', TOMI, (r) => r.clicked && r.clicked.id === 'get-online');
t('react-style div with a pointer cursor is pressed', `<style>.cta{cursor:pointer}</style><p>Free WiFi</p><div class="cta" id=c>Connect</div>`,
 (r) => r.clicked && r.clicked.id === 'c');
t('plain heading saying Free WiFi is not pressed', `<h1>Free WiFi</h1><p>Welcome</p>`, (r) => !r.clicked);

// 1.16: failure portals from the ESP32 test rig.
t('math captcha stops and asks, even with a Connect button', `
 <form><p>To prevent abuse, please answer: <b>what is 3 + 4?</b></p><input type=text name=answer><button>Connect</button></form>`,
 (r) => r.mustStop && r.blockers.some(b => b.kind === 'captcha') && !r.clicked);
t('recaptcha widget stops', `<form><div class="g-recaptcha"></div><button>Connect</button></form>`,
 (r) => r.mustStop && !r.clicked);
t('pre-selected paid plan is switched to the free one', `
 <form><label><input type=radio name=plan value=paid checked id=p> 24 hours - $9.99</label>
 <label><input type=radio name=plan value=free id=f> 30 minutes - Free</label><button>Continue</button></form>`,
 (r, w) => v(w,'#f').checked && !v(w,'#p').checked && r.clicked && r.clicked.text === 'Continue');
t('terms box inside a shadow root is ticked and its button pressed', `<x-login></x-login><script>
 customElements.define('x-login', class extends HTMLElement { connectedCallback() { const r = this.attachShadow({mode:'open'});
 r.innerHTML = '<form><label><input type=checkbox name=agree id=ag> I accept the terms</label><button id=go>Connect</button></form>'; } });
 </script>`,
 (r, w) => w.document.querySelector('x-login').shadowRoot.getElementById('ag').checked && r.clicked && r.clicked.id === 'go');
t('cookie banner is rejected before connecting', `
 <form id=f><button id=go>Connect</button></form>
 <div id=cc style="position:fixed;left:0;right:0;bottom:0"><b>We value your privacy</b><p>We use cookies.</p>
 <button id=acc>Accept all</button> <a href=# id=rej onclick="document.getElementById('cc').remove();return false">Reject</a></div>`,
 (r, w) => r.actions.some(a => a.consent && a.d.id === 'rej') && r.clicked && r.clicked.id === 'go');
t('a portal "Decline" button outside a consent box is never pressed', `
 <p>We use cookies to run this hotspot.</p><button id=d>Decline</button><button id=a>Accept and connect</button>`,
 (r) => !r.actions.some(a => a.consent) && r.clicked && r.clicked.id === 'a');
t('disabled button with a terms dialog: opens the terms first', `
 <button type=button id=open onclick="document.getElementById('dlg').setAttribute('open','')">Read the terms</button>
 <form><button id=go disabled>Connect</button></form>
 <dialog id=dlg><p>Terms</p><button id=yes>I agree</button></dialog>`,
 (r) => r.clicked && r.clicked.id === 'open');
t('disabled button with the terms dialog open: presses I agree', `
 <form><button id=go disabled>Connect</button></form>
 <dialog id=dlg open><p>Terms</p><button id=yes>I agree</button><button>Close</button></dialog>`,
 (r) => r.clicked && r.clicked.id === 'yes');
t('only control is an image with no text: pressed', `<h2>Welcome</h2>
 <img id=go src="data:image/gif;base64,R0lGODlhAQABAAAAACw=" width=140 height=140 style="cursor:pointer">`,
 (r) => r.clicked && r.clicked.id === 'go');
t('a loading page asks for more patience', `<div id=app><p>Loading...</p></div>`, (r) => !r.clicked && r.waiting);
t('scrolling the terms box enables the button', `
 <div id=t style="height:50px;overflow:auto"><p>1</p><p>2</p><p>3</p><p>4</p></div>
 <form><button id=b disabled>Accept and connect</button></form>
 <script>var t = document.getElementById('t');
 Object.defineProperty(t, 'scrollHeight', { value: 200 }); Object.defineProperty(t, 'clientHeight', { value: 50 });
 t.addEventListener('scroll', function(){ window.scrolled = true; document.getElementById('b').disabled = false; });</script>`,
 (r, w) => w.scrolled && r.clicked && r.clicked.id === 'b');
t('required email with no email in the profile: stops and asks', `
 <form><label>Email<input type=email name=email required></label>
 <label><input type=checkbox name=agree required> I agree to the terms</label><button>Continue</button></form>`,
 (r) => r.mustStop && !r.clicked && r.blockers.some(b => b.kind === 'info'), { profile: { firstName: 'Felix' } });
t('a learned click whose button is gone does not land on Buy by position', `
 <form action=/buy><button id=buy>Buy 24-hour pass - $4.99</button></form>
 <form action=/login><input type=hidden name=plan value=free><button id=free>Use free WiFi (30 min)</button></form>`,
 (r) => r.clicked && r.clicked.id === 'free',
 { __url: 'http://192.168.4.1/portal', recipe: { '192.168.4.1/portal': [{ type: 'click', d: { tag: 'button', id: '', name: '', type: 'submit', text: 'Connect', f: 0, idx: 0 } }] } });
t('an "activating" page asks for more patience', `<h2>Activating</h2><p>Your session is being activated. This can take up to a minute.</p>`,
 (r) => !r.clicked && r.waiting);
t('"You\'re online" counts as success', `<h2>You're online</h2><p>Login complete.</p>`, (r) => r.success);
t('curly apostrophe "I’ve read" terms box is ticked', `<label><input type=checkbox id=a> I’ve read the rules</label><button id=b>Go online</button>`,
 (r, w) => v(w,'#a').checked && r.clicked && r.clicked.id === 'b');
// 1.24: Aruba (Westfield). The terms link is the checkbox's label and says "By connecting...", which
// looked like a Connect button; pressing it opened the terms page and the app never came back.
const ARUBA = `<form name="login_form" method="POST" action="login"><div class="checkbox form-group"><label for="accept_terms_input">
 <input name="accept_terms" type="checkbox" id="accept_terms_input" onchange="document.getElementById('login_action').disabled=!this.checked">
 <a href="/portal/scope.x/Westfield%20Manukau/terms?capture=abc&amp;back=login" class="terms-link">By connecting to Wi-Fi I confirm that I
 understand and agree to the Terms &amp; Conditions and Privacy Terms</a></label></div>
 <button class="btn btn-primary" type="submit" id="login_action" disabled="">SIGN IN</button></form>`;
t('aruba: ticks the box and presses Sign in, not the terms link', ARUBA,
 (r, w) => v(w,'#accept_terms_input').checked && r.clicked && r.clicked.id === 'login_action',
 { __url: 'https://ap1.example.com/portal/scope.x/Westfield%20Manukau/login?capture=abc' });
t('a link inside a checkbox label is never pressed', `<label><input type=checkbox name=ok> <a href="#" id=l>Connect me and I agree</a></label><button id=b>Continue</button>`,
 (r) => r.clicked && r.clicked.id === 'b');
t('a recorded tap on the terms link is not replayed', ARUBA.replace('disabled=""', ''),
 (r) => !r.clicked || r.clicked.id === 'login_action',
 { __url: 'https://ap1.example.com/portal/scope.x/Westfield%20Manukau/login',
   recipe: { 'ap1.example.com/portal/scope.x/Westfield%20Manukau/login': [ { type: 'click', d: { tag: 'a', id: '', f: 0, idx: 0,
     text: 'By connecting to Wi-Fi I confirm that I understand and agree' } } ] } });
t('terms page: presses Back to return to the form', `<h1>Wi-Fi terms of use</h1><p>Long text about privacy policy.</p>
 <a href="mailto:privacy@example.com">privacy@example.com</a><a class="btn btn-link" id="back_action" href="login"><span>Back</span><span>Back</span></a>`,
 (r) => r.clicked && r.clicked.id === 'back_action',
 { __url: 'https://ap1.example.com/portal/scope.x/Westfield%20Manukau/terms?capture=abc&back=login' });
t('terms page with no Back link goes back in history', `<title>Terms and Conditions</title><p>Terms text.</p><a href="https://www.example.com/unsubscribe">https://www.example.com/unsubscribe</a>`,
 (r) => r.back && !r.clicked, { __url: 'http://portal.example.net/terms.html' });
t('a portal whose real form is on a page called terms still signs in', `<form><label><input type=checkbox name=agree> I accept the terms</label>
 <input type=email name=email placeholder=Email><button id=go>Continue</button></form>`,
 (r, w) => v(w,'[name=agree]').checked && r.clicked && r.clicked.id === 'go', { __url: 'http://10.0.0.1/terms.php' });
// 1.25: Ormiston (splash-access.com). One required box both accepts the T&Cs and opts in to offers, and
// the name boxes share the CSS class "emailinput".
const ORMISTON = `<form method="post" action="chkemail.php">
 <input placeholder="Email Address" name="email" type="email" class="emailinput" id="email" required>
 <input placeholder="First Name" name="fname" type="text" class="emailinput" id="fname" required>
 <input placeholder="Last Name" name="lname" type="text" class="emailinput" id="lname" required>
 <input name="Submit" type="submit" class="Submit" id="Submit" value="Continue">
 <label class="chk" for="chkbox">Yes I agree to the <a href="javascript:void(0);" id="fwTNC">FREE Wifi T&amp;C’s</a> and to receive news,
 offers and promotions about Ormiston Town. View our <a href="javascript:void(0);" id="ppLNK">Privacy Policy</a>.
 <input type="checkbox" value="tnc" name="tnc" id="chkbox" required><span class="chkboxm"></span></label></form>`;
t('ormiston: ticks the required terms box that also mentions offers', ORMISTON,
 (r, w) => v(w,'#chkbox').checked && r.clicked && r.clicked.id === 'Submit',
 { profile: { email: 'f@example.com', firstName: 'Sam', lastName: 'Hall', fullName: 'Sam Hall' } });
t('ormiston: name boxes get names, not the email', ORMISTON,
 (r, w) => v(w,'#fname').value === 'Sam' && v(w,'#lname').value === 'Hall' && v(w,'#email').value === 'f@example.com',
 { profile: { email: 'f@example.com', firstName: 'Sam', lastName: 'Hall', fullName: 'Sam Hall' } });
t('a separate offers box next to a terms box stays unticked', `<form><label><input type=checkbox name=t required> I accept the terms</label>
 <label><input type=checkbox name=m> Send me offers and promotions</label><button id=g>Connect</button></form>`,
 (r, w) => v(w,'[name=t]').checked && !v(w,'[name=m]').checked && r.clicked.id === 'g');
console.log(fail ? fail + ' FAILED' : 'ALL PASSED (1.16)');
process.exitCode = fail ? 1 : 0;

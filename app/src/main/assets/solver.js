/*
 * Captive portal solver. Injected into the login page; does ONE round of work and returns a report.
 * The Java side calls it repeatedly (after each page load / click) until the probe says we're online.
 *
 * Input (cfg):  { profile:{firstName,lastName,fullName,email,phone,room,zip,company},
 *                 acceptTerms:bool, act:bool, recipe:{ "host/path":[actions] } | null, avoid:[descriptorKey],
 *                 idle:int (rounds on this page with nothing done) }
 * Output:       { url, title, success, actions:[...], clicked, blockers:[...], candidates:[...],
 *                 follow?:url (a redirect page that didn't move on), register?:true }
 */
(function (cfg) {
  'use strict';
  cfg = cfg || {};
  var profile = cfg.profile || {};
  var avoid = cfg.avoid || [];
  var act = cfg.act !== false;
  var out = { url: location.href, title: document.title, success: false, actions: [], clicked: null,
              blockers: [], candidates: [], replayed: false, pageKey: location.host + location.pathname };

  // ---------- helpers ----------
  function norm(s) {
    s = (s == null ? '' : String(s)).toLowerCase();
    try { s = s.normalize('NFD').replace(/[̀-ͯ]/g, ''); } catch (e) {}
    // Apostrophes become spaces, so "you're online" matches "you re online" and "I've read" matches "i ve read".
    return s.replace(/[_\-'\u2019`]+/g, ' ').replace(/\s+/g, ' ').trim();
  }
  function clip(s, n) { s = (s || '').replace(/\s+/g, ' ').trim(); return s.length > n ? s.slice(0, n) : s; }

  // Collect the top document, any same-origin frames, and open shadow roots (web components).
  var docs = [];
  (function collect(d, depth) {
    if (!d || depth > 3 || docs.length > 30) return;
    docs.push(d);
    var frames = d.querySelectorAll('iframe,frame');
    for (var i = 0; i < frames.length; i++) {
      try { collect(frames[i].contentDocument, depth + 1); } catch (e) { /* cross-origin */ }
    }
    var els = d.querySelectorAll('*');
    for (var j = 0; j < els.length && j < 5000; j++) if (els[j].shadowRoot) collect(els[j].shadowRoot, depth + 1);
  })(document, 0);
  // A shadow root has querySelectorAll and getElementById, but not the getElementsBy* lists.
  function byTag(root, tag) { return root.getElementsByTagName ? root.getElementsByTagName(tag) : root.querySelectorAll(tag); }
  function byName(root, name) {
    if (root.getElementsByName) return root.getElementsByName(name);
    try { return root.querySelectorAll('[name="' + name.replace(/"/g, '\\"') + '"]'); } catch (e) { return []; }
  }
  function rootOf(el) { return el.getRootNode ? el.getRootNode() : el.ownerDocument; }

  function all(sel) {
    var r = [];
    docs.forEach(function (d, fi) {
      var list = d.querySelectorAll(sel);
      for (var i = 0; i < list.length; i++) { list[i].__cpaFrame = fi; r.push(list[i]); }
    });
    return r;
  }

  var body = document.body;
  var layoutWorks = !!(body && body.getBoundingClientRect && body.getBoundingClientRect().width > 0);

  function visible(el) {
    if (!el || !el.ownerDocument) return false;
    if (el.type === 'hidden') return false;
    var win = el.ownerDocument.defaultView;
    for (var n = el; n && n.nodeType === 1; n = n.parentElement) {
      var cs = win && win.getComputedStyle ? win.getComputedStyle(n) : null;
      if (n.hidden) return false;
      if (cs && (cs.display === 'none' || cs.visibility === 'hidden')) return false;
      if (cs && n === el && parseFloat(cs.opacity) === 0 && el.type !== 'checkbox' && el.type !== 'radio') return false;
    }
    if (layoutWorks) {
      var r = el.getBoundingClientRect();
      // Styled checkboxes are often 0x0 or off-screen with a visible <label>; treat those as visible.
      if ((r.width === 0 || r.height === 0) && el.type !== 'checkbox' && el.type !== 'radio') return false;
    }
    return true;
  }

  function labelText(el) {
    var parts = [];
    var d = rootOf(el);
    if (el.id) {
      try {
        var l = d.querySelector('label[for="' + (window.CSS && CSS.escape ? CSS.escape(el.id) : el.id) + '"]');
        if (l) parts.push(l.textContent);
      } catch (e) {}
    }
    var wrap = el.closest ? el.closest('label') : null;
    if (wrap) parts.push(wrap.textContent);
    if (el.getAttribute('aria-label')) parts.push(el.getAttribute('aria-label'));
    var lb = el.getAttribute('aria-labelledby');
    if (lb) lb.split(/\s+/).forEach(function (id) { var x = d.getElementById(id); if (x) parts.push(x.textContent); });
    if (el.placeholder) parts.push(el.placeholder);
    if (el.title) parts.push(el.title);
    // Nearby text: previous sibling element, or the parent's own text (bounded).
    if (!parts.length || el.type === 'checkbox' || el.type === 'radio') {
      var prev = el.previousElementSibling;
      if (prev && prev.textContent && prev.textContent.length < 200) parts.push(prev.textContent);
      var next = el.nextElementSibling;
      if (next && next.textContent && next.textContent.length < 300) parts.push(next.textContent);
      var par = el.parentElement;
      if (par && par.textContent && par.textContent.length < 400) parts.push(par.textContent);
      // A styled checkbox often sits alone in an empty <label>, with its text in a neighbouring box
      // ("I accept the Terms of Service"). Climb a few levels to the first ancestor that has short text.
      if ((el.type === 'checkbox' || el.type === 'radio' || el.getAttribute('role') === 'checkbox') && !parts.join('').trim()) {
        for (var up = par && par.parentElement, i = 0; up && i < 3; up = up.parentElement, i++) {
          var tx = (up.textContent || '').trim();
          if (tx) { if (tx.length < 400) parts.push(tx); break; }
        }
      }
    }
    return clip(parts.join(' '), 300);
  }

  function hintOf(el) {
    return norm([el.type, el.name, el.id, el.getAttribute('autocomplete'), el.getAttribute('data-name'),
                 el.className && el.className.baseVal === undefined ? el.className : '', labelText(el)].join(' '));
  }

  function isRequired(el) {
    if (el.required || el.getAttribute('aria-required') === 'true') return true;
    var lt = labelText(el);
    return /\*\s*$|\*\s/.test(lt) || /\brequired\b|obligatori|pflicht|requis/i.test(lt);
  }

  function descriptor(el) {
    var tag = el.tagName.toLowerCase();
    var text = clip(el.innerText || el.textContent || el.value || el.getAttribute('aria-label') || el.alt || '', 60);
    var sameTag = byTag(docs[el.__cpaFrame || 0], tag);
    var idx = Array.prototype.indexOf.call(sameTag, el);
    return { tag: tag, id: el.id || '', name: el.getAttribute('name') || '', type: el.type || '',
             text: text, f: el.__cpaFrame || 0, idx: idx };
  }
  function dkey(d) { return [d.f, d.tag, d.id, d.name, d.text, d.idx].join('|'); }

  // A link that opens a terms, privacy or policy page. Pressing it only takes us away from the form.
  var TERMS_PATH = /terms|condition|privacy|policy|legal|disclaimer|\bagb\b|datenschutz|\btos\b|\btoc\b|\beula\b|\baup\b|acceptable use|nutzungsbedingungen|condiciones|cgu\b|mentions legales/;
  function leadsToTerms(el) {
    var a = el && el.closest ? el.closest('a[href]') : null;
    if (!a) return false;
    var href = a.getAttribute('href') || '';
    if (!href || /^(#|javascript:)/i.test(href)) return false;
    var path = href;
    try { var u = new URL(href, location.href); path = u.pathname + ' ' + u.hash; } catch (e) { }
    try { path = decodeURIComponent(path); } catch (e) { }
    path = norm(path).replace(/[\/._=?&]+/g, ' ');
    return TERMS_PATH.test(path) && !/accept|agree|login|connect|auth|continue|submit|grant/.test(path);
  }
  // Something pressable inside the label of a checkbox or radio: it's the label's own link, not the way on.
  function inChoiceLabel(el) {
    var lab = el && el.closest ? el.closest('label') : null;
    if (!lab || lab === el) return false;
    var c = lab.control || lab.querySelector('input');
    return !!(c && c !== el && /checkbox|radio/.test(c.type || ''));
  }
  // Are we on a terms or privacy page (often reached by mistake)?
  function onTermsPage() {
    var path = norm(location.pathname).replace(/[\/._]+/g, ' ');
    var title = norm(document.title);
    return TERMS_PATH.test(path) || /^(terms|privacy|conditions|terms (and|&) conditions|terms of (use|service)|acceptable use|legal|nutzungsbedingungen|datenschutz)/.test(title);
  }

  function resolve(d) {
    var doc = docs[d.f || 0] || document, el = null;
    if (d.id) el = doc.getElementById(d.id);
    if (!el && d.name) {
      var named = byName(doc, d.name);
      for (var i = 0; i < named.length; i++) if (named[i].tagName.toLowerCase() === d.tag) { el = named[i]; break; }
    }
    if (!el && d.text) {
      var list = byTag(doc, d.tag);
      for (var j = 0; j < list.length; j++) {
        var t = clip(list[j].innerText || list[j].textContent || list[j].value || '', 60);
        if (t && t === d.text) { el = list[j]; break; }
      }
    }
    if (!el && d.idx >= 0) el = byTag(doc, d.tag)[d.idx] || null;
    if (el) el.__cpaFrame = d.f || 0;
    return el;
  }

  function setValue(el, v) {
    var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype :
                el.tagName === 'SELECT' ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
    try { el.focus(); } catch (e) {}
    if (desc && desc.set) desc.set.call(el, v); else el.value = v;
    ['input', 'change', 'keyup', 'blur'].forEach(function (t) {
      el.dispatchEvent(new Event(t, { bubbles: true }));
    });
  }

  function setChecked(el, on) {
    if (el.checked === on) return;
    // A real click runs the page's own handlers (many portals enable the button on click).
    el.click();
    if (el.checked !== on) {
      var desc = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'checked');
      if (desc && desc.set) desc.set.call(el, on); else el.checked = on;
      el.dispatchEvent(new Event('change', { bubbles: true }));
      el.dispatchEvent(new Event('input', { bubbles: true }));
    }
  }

  // Where a redirect page wants to go: a login address in the page's own query string, or its meta refresh.
  function redirectTarget() {
    var here = location.href.split('#')[0];
    var names = ['loginurl', 'login_url', 'redirect', 'redirect_url', 'redirecturl', 'redirect_uri', 'url', 'dst',
                 'continue', 'target', 'next', 'return_url', 'returnurl'];
    var found = null;
    try {
      var q = new URL(here).searchParams;
      q.forEach(function (v, k) {
        if (found || names.indexOf(k.toLowerCase()) < 0) return;
        v = (v || '').trim();
        if (!/^https?:\/\//i.test(v) || v.split('#')[0] === here) return;
        var u = new URL(v);
        // Not the phone's own "am I online?" address (it often rides along as userurl).
        if (/generate_204|connectivitycheck|captive\.apple\.com|msftconnecttest|nmcheck|hotspot-detect/i.test(u.host + u.pathname)) return;
        found = v;
      });
    } catch (e) { }
    if (found) return found;
    var meta = document.querySelector('meta[http-equiv="refresh" i]');
    var m = meta && /url\s*=\s*['"]?([^'"\s]+)/i.exec(meta.getAttribute('content') || '');
    if (m) {
      try { var u = new URL(m[1], here).href; if (u.split('#')[0] !== here) return u; } catch (e) { }
    }
    return null;
  }

  // ---------- vocabulary (normalised: lowercase, no accents) ----------
  var RX = {
    email: /e ?mail|correo|courriel|posta elettronica|邮箱|电子邮件|メール|이메일|почт|eposta|e posta/,
    phone: /phone|mobile|\btel\b|telephone|cell|movil|celular|telefono|telefon|handy|手机|电话|電話|携帯|전화|휴대|телефон/,
    otp: /\botp\b|one time|verification|verify code|sms code|\bpin\b|voucher|access code|accesscode|passcode|pass code|coupon|ticket|token|codigo|code d acces|zugangscode|gutschein|验证码|认证码|上网码|認証|コード|인증|код/,
    room: /room|zimmer|habitacion|chambre|camera n|quarto|kamer|房间|房號|房号|部屋|객실|номер комнат|oda no/,
    lastName: /last ?name|lastname|surname|family ?name|\blname\b|nachname|apellido|nom de famille|cognome|sobrenome|achternaam|姓氏|苗字|фамили|soyad/,
    firstName: /first ?name|firstname|given ?name|\bfname\b|vorname|prenom|nome proprio|primeiro nome|voornaam|名字/,
    fullName: /full ?name|your name|\bname\b|nombre|\bnom\b|\bnome\b|naam|姓名|名前|이름|имя|isim/,
    zip: /\bzip|postal|postcode|post code|\bplz\b|codigo postal|code postal|cap\b|邮编|郵便/,
    company: /company|organi[sz]ation|employer|empresa|firma|societe|azienda|公司|会社|회사|компани/,
    sensitive: /birth|\bdob\b|\bage\b|geburt|nacimiento|naissance|nascita|生日|生年|생년|рожден|gender|\bsex\b|passport|national id|\bid number|\bssn\b|tax|nationality/,
    search: /search|\bq\b|suche|buscar|recherche/,
    terms: /agree|accept|terms|\btos\b|\btoc\b|\bt ?& ?c\b|\bt ?and ?c\b|\beula\b|\bagb\b|conditions|policy|privacy|\baup\b|acceptable use|consent|i have read|i ve read|read and|confirm|acknowledge|acepto|acuerdo|condiciones|terminos|politica|accepte|j accepte|conditions generales|akzeptiere|bedingungen|zustimme|einverstanden|nutzungsbedingungen|accetto|condizioni|termini|concordo|aceito|termos|ga akkoord|voorwaarden|akkoord|zgadzam|akceptuje|regulamin|kabul|sartlar|kosullar|dong y|dieu khoan|setuju|syarat|ketentuan|同意|条款|条件|协议|規約|利用規約|동의|약관|соглас|услови|ยอมรับ|เงื่อนไข/,
    marketing: /newsletter|marketing|offers|offer from|promotion|promotional|promo|special offers|deals|news and|updates from|subscribe|mailing list|partners|third part|advertis|e mail updates|email updates|keep me|send me|boletin|ofertas|publicidad|werbung|angebote|offres|promozion|offerte|营销|推广|优惠|広告|メルマガ|광고|рассылк|реклам|kampanya/,
    free: /free|complimentary|gratis|gratuit|kostenlos|gratuito|basic|standard|guest|免费|無料|무료|бесплат|ucretsiz|mien phi/,
    paid: /premium|paid|buy|purchase|upgrade|pay|\$|€|£|¥|plan|pass|day pass|hour pass/,
    success: /you are (now )?connected|you re (now )?connected|you are (now )?online|you re (now )?online|successfully (connected|logged|signed)|connection (was )?successful|login successful|logged in successfully|you have been (connected|logged in)|enjoy (your|the) (free )?(wifi|wi fi|internet|connection)|internet access (is )?(granted|enabled)|已连接|连接成功|认证成功|登录成功|接続しました|接続されました|연결되었습니다|подключены|baglandiniz|conectado con exito|vous etes connecte|sie sind (jetzt )?(verbunden|online)/
  };

  var STRONG = /connect|get online|go online|start browsing|browse now|start surfing|surf now|access (the )?(internet|wifi|wi fi)|free (wifi|wi fi|internet|access)|accept (and|&) (connect|continue)|agree (and|&) (connect|continue)|connect now|get connected|join (the )?network|conectar|conectarse|navegar|connexion|se connecter|verbinden|jetzt surfen|zum internet|connetti|naviga|conecte|ligar|verbinden|polacz|baglan|ket noi|hubungkan|sambungkan|连接|上网|開始|接続|연결|подключ|войти в интернет|เชื่อมต่อ/;
  var MEDIUM = /accept|agree|continue|\blog ?in\b|login|sign ?in|signin|submit|proceed|\benter\b|\bjoin\b|confirm|\bgo\b|\bok\b|okay|\bstart\b|\bnext\b|\baccess\b|browse|activate|i agree|i accept|aceptar|acepto|continuar|acceder|entrar|ingresar|accepter|j accepte|continuer|valider|akzeptieren|zustimmen|weiter|anmelden|einloggen|los|accetta|accetto|continua|accedi|entra|aceitar|aceito|prosseguir|accepteren|doorgaan|inloggen|akceptuj|dalej|zaloguj|kabul|devam|giris|dong y|tiep tuc|dang nhap|setuju|lanjut|masuk|接受|同意|继续|登录|登入|確認|同意する|続行|ログイン|次へ|동의|계속|로그인|확인|принять|продолжить|войти|далее|ยอมรับ|ดำเนินการต่อ|เข้าสู่ระบบ/;
  var HARD_NEG = /decline|reject|refuse|cancel|disagree|deny|no thanks|not now|premium|buy|purchase|\bpay\b|payment|upgrade|sign ?up|register|create (an )?account|facebook|google|apple id|with apple|twitter|linkedin|instagram|wechat|weixin|line login|kakao|sms|text me|send code|get code|voucher|forgot|reset|log ?out|sign ?out|disconnect|download|install|app store|play store|call us|rechazar|cancelar|ablehnen|abbrechen|refuser|annuler|rifiuta|annulla|拒绝|取消|拒否|キャンセル|거부|취소|отказ|отмена/;
  var SOFT_NEG = /terms|conditions|policy|privacy|learn more|more info|details|read more|help|faq|support|language|english|espanol|francais|deutsch|\bback\b|home|contact|about|close|imprint|impressum|cookie/;

  // A question only a person should answer: "what is 3 + 4?", "type the characters", "not a robot".
  var CAPTCHA = /captcha|security (question|check)|are you (a )?human|not a robot|anti ?spam|prove you|type the (characters|letters|text|word)|enter the (characters|letters|text) (shown|above|below|in the)|what is \d+ ?(\+|plus|minus|times|x|\*|×) ?\d+|\d+ ?(\+|×|\*) ?\d+ ?=? ?\?|验证码|驗證碼|認証コード|보안 문자|капч/;

  // ---------- page state ----------
  var pageText = norm((body && (body.innerText || body.textContent)) || '').slice(0, 20000);
  if (RX.success.test(pageText)) out.success = true;

  function record(type, el, extra) {
    var a = { type: type, d: descriptor(el) };
    if (extra) for (var k in extra) a[k] = extra[k];
    out.actions.push(a);
  }

  // ---------- 1. replay a learned recipe for this page, if any ----------
  var recipeActions = cfg.recipe && cfg.recipe[out.pageKey];
  var replayClick = null;
  if (act && recipeActions && recipeActions.length) {
    out.replayed = true;
    recipeActions.forEach(function (a) {
      var el = resolve(a.d || {});
      if (!el) return;
      if (a.type === 'fill') {
        var v = a.kind && a.kind !== 'literal' ? profile[a.kind] : a.v;
        if (v && !el.value) { setValue(el, v); record('fill', el, { kind: a.kind, v: a.kind === 'literal' ? a.v : undefined }); }
      } else if (a.type === 'check') {
        if (!el.checked) { setChecked(el, true); record('check', el); }
      } else if (a.type === 'select' || a.type === 'radio') {
        if (a.type === 'radio') { if (!el.checked) { setChecked(el, true); record('radio', el); } }
        else if (a.v != null && el.value !== a.v) { setValue(el, a.v); record('select', el, { v: a.v }); }
      } else if (a.type === 'click' || a.type === 'submit') {
        // Only press it again if it's still the same button: a page can change, and a lookup by
        // position alone could land on "Buy" or "Log out".
        var now = norm(clip(el.innerText || el.textContent || el.value || '', 60));
        var was = norm((a.d && a.d.text) || '');
        if (was && now !== was) return;
        if (!was && HARD_NEG.test(now)) return;
        if (a.type === 'click' && (leadsToTerms(el) || inChoiceLabel(el))) return; // a recorded tap on the terms link
        replayClick = { el: el, type: a.type };
      }
    });
  }

  // Widget captchas (reCAPTCHA, hCaptcha, Turnstile) can't be done for the user.
  if (all('.g-recaptcha,.h-captcha,.cf-turnstile,iframe[src*="recaptcha"],iframe[src*="hcaptcha"],iframe[src*="turnstile"]').length) {
    out.blockers.push({ kind: 'captcha', label: 'a "not a robot" check' });
  }

  // ---------- 2. heuristics: fill text fields ----------
  var inputs = all('input,textarea,select').filter(visible);
  var filledSomething = false, needsInfo = [], needsEls = [];

  inputs.forEach(function (el) {
    var tag = el.tagName.toLowerCase();
    var type = (el.type || 'text').toLowerCase();
    if (el.disabled) return;
    // A password box is a stop even when it starts read-only (a common trick against autofill).
    if (type === 'password') {
      if (!el.value) out.blockers.push({ kind: 'password', label: clip(labelText(el), 60) });
      return;
    }
    if (el.readOnly && act && tag !== 'select') {
      // Many portals make boxes read-only until they get focus, so a browser won't autofill them.
      try { el.focus(); el.dispatchEvent(new Event('focus')); } catch (e) {}
    }
    if (el.readOnly) return;
    var h = hintOf(el);
    if (/cc ?number|card ?number|cardnumber|\bcvv|\bcvc|security code|expir|cc exp|cc csc/.test(h) ||
        /^cc-/.test(el.getAttribute('autocomplete') || '')) {
      out.blockers.push({ kind: 'payment', label: clip(labelText(el), 60) });
      return;
    }
    if (tag === 'select') {
      if (!el.value && isRequired(el) && !RX.sensitive.test(h)) {
        for (var i = 0; i < el.options.length; i++) {
          if (el.options[i].value && !el.options[i].disabled) {
            if (act) { setValue(el, el.options[i].value); record('select', el, { v: el.options[i].value }); }
            break;
          }
        }
      } else if (!el.value && isRequired(el)) {
        needsInfo.push(clip(labelText(el), 60));
      }
      return;
    }
    if (type === 'checkbox' || type === 'radio' || type === 'submit' || type === 'button' ||
        type === 'image' || type === 'reset' || type === 'file' || type === 'hidden' || type === 'range' ||
        type === 'color') return;
    if (type === 'search' || (RX.search.test(norm(el.name)) && !isRequired(el))) return;
    if (el.value) return; // already filled (by the page, the recipe, or autofill)

    if (CAPTCHA.test(h)) { out.blockers.push({ kind: 'captcha', label: clip(labelText(el), 60) }); return; }
    function kindOf(x) {
      if (type === 'email' || RX.email.test(x)) return 'email';
      if (RX.otp.test(x)) return 'otp';
      if (RX.sensitive.test(x)) return 'sensitive';
      if (RX.room.test(x)) return 'room';
      if (type === 'tel' || RX.phone.test(x)) return 'phone';
      if (/full ?name|your name|complete name|nombre completo|nom complet|vollstandiger name/.test(x)) return 'fullName';
      if (RX.lastName.test(x)) return 'lastName';
      if (RX.firstName.test(x)) return 'firstName';
      if (RX.zip.test(x)) return 'zip';
      if (RX.company.test(x)) return 'company';
      if (RX.fullName.test(x)) return 'fullName';
      return null;
    }
    // Go by the name, id and label first: a CSS class is shared between boxes (Ormiston styles its First
    // Name and Last Name boxes with class "emailinput"). The class is only a last hint.
    var kind = kindOf(norm([el.type, el.name, el.id, el.getAttribute('autocomplete'), el.getAttribute('data-name'),
                            labelText(el)].join(' '))) || kindOf(h);

    if (kind === 'otp') { out.blockers.push({ kind: 'code', label: clip(labelText(el), 60) }); return; }
    if (kind === 'sensitive' || !kind) {
      if (isRequired(el)) { needsInfo.push(clip(labelText(el) || el.name || type, 60)); needsEls.push(el); }
      return;
    }
    var v = profile[kind];
    if (!v) {
      if (isRequired(el) || kind === 'room') needsInfo.push(clip(labelText(el) || kind, 60));
      if (isRequired(el)) needsEls.push(el);
      return;
    }
    if (act) { setValue(el, v); record('fill', el, { kind: kind }); filledSomething = true; }
  });

  // ---------- 3. checkboxes and radio buttons ----------
  var checkedSomething = false;
  var termsOnlyBox = all('input[type=checkbox],[role=checkbox]').some(function (el) {
    var h = norm(labelText(el) + ' ' + (el.name || '') + ' ' + (el.id || ''));
    return RX.terms.test(h) && !RX.marketing.test(h) && !el.disabled;
  });
  all('input[type=checkbox],[role=checkbox]').forEach(function (el) {
    var isNative = el.tagName === 'INPUT';
    if (el.disabled) return;
    var on = isNative ? el.checked : el.getAttribute('aria-checked') === 'true';
    var h = norm(labelText(el) + ' ' + (el.name || '') + ' ' + (el.id || ''));
    var termsLike = RX.terms.test(h);
    // Never opt in to marketing, unless the one terms box also includes it ("I agree to the T&Cs and to
    // receive offers"): then it has to be ticked to get online.
    if (RX.marketing.test(h) && !(termsLike && (isRequired(el) || !termsOnlyBox))) return;
    if (!termsLike && !(isNative && el.required)) return;
    if (!visible(el) && !(el.closest && el.closest('label')) && !(el.id && rootOf(el).querySelector('label[for="' + el.id + '"]'))) return;
    if (on) return;
    if (!cfg.acceptTerms) { out.blockers.push({ kind: 'terms', label: clip(labelText(el), 80) }); return; }
    if (!act) return;
    if (isNative) setChecked(el, true); else el.click();
    record('check', el);
    checkedSomething = true;
  });

  var radioGroups = {};
  all('input[type=radio]').forEach(function (el) {
    if (el.disabled) return;
    var g = (el.__cpaFrame || 0) + ':' + (el.name || el.id);
    (radioGroups[g] = radioGroups[g] || []).push(el);
  });
  Object.keys(radioGroups).forEach(function (g) {
    var group = radioGroups[g];
    var picked = group.filter(function (r) { return r.checked; })[0];
    if (picked) {
      // A paid plan ticked by default next to a free one: switch to the free one.
      var ph = norm(labelText(picked) + ' ' + picked.value);
      if (!(RX.paid.test(ph.replace(/free/g, '')) && !RX.free.test(ph))) return;
      var freeOne = group.filter(function (r) {
        var h = norm(labelText(r) + ' ' + r.value);
        return r !== picked && RX.free.test(h) && !RX.paid.test(h.replace(/free|\$ ?0(\.00)?\b|0 ?\$/g, ''));
      })[0];
      if (freeOne && act) { setChecked(freeOne, true); record('radio', freeOne); checkedSomething = true; }
      return;
    }
    var best = null;
    group.forEach(function (r) {
      var h = norm(labelText(r) + ' ' + r.value);
      if (RX.free.test(h) && !RX.paid.test(h.replace(/free/g, ''))) best = best || r;
    });
    if (!best && group.some(isRequired)) {
      group.forEach(function (r) { var h = norm(labelText(r) + ' ' + r.value); if (!best && !RX.paid.test(h)) best = r; });
    }
    if (best && act) { setChecked(best, true); record('radio', best); checkedSomething = true; }
  });

  // ---------- 3b. cookie banners ----------
  // A consent banner in front of the page can stop the real button working. Answer it, preferring
  // "reject" / "necessary only". Only inside something that floats over the page (fixed, dialog) or
  // is named like a consent box, so a portal's own "Decline" for its terms is never touched.
  var REJECT_COOKIES = /^(reject|decline|refuse|deny)( all)?( cookies)?$|^(only|use) (necessary|essential)( cookies)?( only)?$|^(necessary|essential)( cookies)? only$|^continue without accepting$/;
  var ACCEPT_COOKIES = /^(accept|allow|agree)( all)?( cookies)?$|^(ok|okay|got it|i understand|understood)$/;
  function inConsentBox(el) {
    for (var n = el.parentElement, i = 0; n && n.nodeType === 1 && i < 8; n = n.parentElement, i++) {
      var named = norm((n.id || '') + ' ' + (typeof n.className === 'string' ? n.className : ''));
      var cs = null;
      try { cs = n.ownerDocument.defaultView.getComputedStyle(n); } catch (e) { }
      var floats = (cs && (cs.position === 'fixed' || cs.position === 'sticky')) || n.tagName === 'DIALOG' ||
                   n.getAttribute('role') === 'dialog' || n.getAttribute('aria-modal') === 'true';
      if (/cookie|consent|gdpr|\bcmp\b|onetrust|cookiebot|didomi/.test(named)) return true;
      if (floats) return /cookie|consent|gdpr/.test(norm(n.textContent || '').slice(0, 1500));
    }
    return false;
  }
  if (act) {
    var consentBtns = all('button,a,[role=button],input[type=button],input[type=submit]').filter(function (el) {
      return visible(el) && inConsentBox(el);
    });
    var consentPick = null;
    [REJECT_COOKIES, ACCEPT_COOKIES].forEach(function (rx) {
      consentBtns.forEach(function (el) {
        if (!consentPick && rx.test(norm(el.innerText || el.textContent || el.value || ''))) consentPick = el;
      });
    });
    if (consentPick) { record('click', consentPick, { consent: true }); consentPick.click(); }
  }

  // ---------- 3c. "scroll to the end of the terms" ----------
  // Some portals keep the button disabled until the terms box (or the page) has been scrolled to the end.
  if (act && all('button[disabled],input[type=submit][disabled],[aria-disabled=true]').some(visible)) {
    all('div,section,article,textarea,pre,ul,ol,p,form,fieldset,main').forEach(function (el) {
      if (el.scrollHeight <= el.clientHeight + 8) return;
      var cs = null;
      try { cs = el.ownerDocument.defaultView.getComputedStyle(el); } catch (e) { }
      if (cs && !/auto|scroll/.test(cs.overflowY + ' ' + cs.overflow)) return;
      el.scrollTop = el.scrollHeight;
      el.dispatchEvent(new Event('scroll'));
    });
    try {
      window.scrollTo(0, document.documentElement.scrollHeight);
      window.dispatchEvent(new Event('scroll'));
      document.dispatchEvent(new Event('scroll'));
    } catch (e) { }
  }

  // ---------- 4. choose what to press ----------
  var REGISTER = /register|registration|sign ?up|create (an |your )?account|new user|guest (access|login|registration)|registrieren|registrarse|registrate|inscri|iscriviti|cadastr|注册|登録|가입|регистрац/;
  var SOCIAL = /facebook|google|apple|twitter|linkedin|instagram|wechat|weixin|line|kakao|microsoft/;
  var passwordOnPage = all('input[type=password]').some(visible);
  // Any <a>: one with no href only exists for a script to catch the tap (Ember, Angular, jQuery...).
  var clickables = all('button,input[type=submit],input[type=button],input[type=image],a,' +
                       '[role=button],[onclick],[data-ember-action],[ng-click],[data-ng-click],[x-on\\:click],[jsaction],' +
                       'div[class*=btn],span[class*=btn],div[class*=button],span[class*=button]');
  // Frameworks like React add no attribute at all. Catch a short "Get online" style element that
  // looks pressable (pointer cursor or keyboard focusable) and isn't inside one we already have.
  // A pressable picture with no words at all (an arrow or WiFi icon) is kept aside as a last resort.
  var bareTargets = [];
  all('div,span,p,li,h1,h2,h3,h4,h5,img,svg,label,section').forEach(function (el) {
    if (clickables.some(function (c) { return c === el || c.contains(el) || el.contains(c); })) return;
    var t = norm((el.innerText || el.textContent || '') + ' ' + (el.alt || '') + ' ' + (el.getAttribute('aria-label') || ''));
    var cs = null;
    try { cs = el.ownerDocument.defaultView.getComputedStyle(el); } catch (e) { }
    if (!t && (el.tagName === 'IMG' || el.tagName.toLowerCase() === 'svg') && cs && cs.cursor === 'pointer' && visible(el)) {
      var br = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
      if (!layoutWorks || (br && br.width >= 40 && br.height >= 40)) bareTargets.push(el);
      return;
    }
    if (!t || t.length > 40 || !STRONG.test(t)) return;
    var pointer = cs && cs.cursor === 'pointer';
    var focusable = el.hasAttribute('tabindex') && el.getAttribute('tabindex') !== '-1';
    if (pointer || focusable) clickables.push(el);
  });
  var seen = [];
  var scored = [];
  clickables.forEach(function (el) {
    if (seen.indexOf(el) >= 0) return; seen.push(el);
    if (!visible(el)) return;
    var tag = el.tagName.toLowerCase();
    var raw = (el.innerText || el.textContent || '') + ' ' + (el.value || '') + ' ' +
              (el.getAttribute('aria-label') || '') + ' ' + (el.title || '') + ' ' + (el.alt || '');
    var img = el.querySelector && el.querySelector('img[alt]');
    if (img) raw += ' ' + img.alt;
    var t = norm(raw);
    var meta = norm((el.id || '') + ' ' + (el.getAttribute('name') || '') + ' ' +
                    (typeof el.className === 'string' ? el.className : ''));
    if (t.length > 120) return; // a big container, not a button
    var href = tag === 'a' ? (el.getAttribute('href') || '') : '';
    if (/^(mailto|tel|sms|intent|market):/i.test(href)) return;
    if (tag === 'a' && !href && !t && !el.getAttribute('onclick') && !el.hasAttribute('data-ember-action')) return; // a bare anchor

    // Never open the terms or privacy page, or press a link inside a checkbox's label (tick the box instead).
    if (leadsToTerms(el) || (tag !== 'input' && inChoiceLabel(el))) {
      scored.push({ el: el, s: -50, d: descriptor(el) });
      return;
    }

    var s = 0;
    var strong = STRONG.test(t), medium = MEDIUM.test(t);
    if (strong) s += 12; else if (medium) s += 7;
    else if (STRONG.test(meta)) s += 6; else if (MEDIUM.test(meta)) s += 4;
    // A "Register" button on a form we just filled (no password asked) is how guest sign-up pages finish.
    var registerSubmit = REGISTER.test(t) && !SOCIAL.test(t) && !passwordOnPage && el.form && filledSomething &&
        !/\bpay\b|buy|premium|purchase|upgrade|cancel|back/.test(t);
    if (registerSubmit) s += 9;
    else if (HARD_NEG.test(t) || (!t && HARD_NEG.test(meta))) s -= 40;
    if (SOFT_NEG.test(t) && !strong && !medium) s -= 15;
    if (SOFT_NEG.test(t) && tag === 'a' && /terms|conditions|policy|privacy/.test(t) && !/accept|agree/.test(t)) s -= 15;

    var type = (el.type || '').toLowerCase();
    if (tag === 'button' || type === 'submit' || type === 'image') s += 2;
    if (type === 'submit' || (tag === 'button' && type !== 'button' && el.form)) s += 3;
    if (el.form && (filledSomething || checkedSomething)) s += 3;
    if (el.disabled || el.getAttribute('aria-disabled') === 'true') s -= 6;
    if (tag === 'a' && href && !/^(#|javascript:)/i.test(href) && !strong && !medium) s -= 5;

    var d = descriptor(el);
    if (avoid.indexOf(dkey(d)) >= 0) s -= 8; // we already pressed this on this page without progress
    scored.push({ el: el, s: s, d: d });
  });
  scored.sort(function (a, b) { return b.s - a.s; });
  out.candidates = scored.slice(0, 4).map(function (c) { return { s: c.s, text: c.d.text, tag: c.d.tag }; });

  var target = null, how = 'click';
  if (replayClick && !(replayClick.el.disabled)) { target = replayClick.el; how = replayClick.type; }
  else if (scored.length && scored[0].s >= 5) target = scored[0].el;
  else if (scored.length === 1 && scored[0].s >= 2) target = scored[0].el; // the only button on the page
  else if (filledSomething || checkedSomething) {
    // No obvious button: submit the form we just filled.
    var forms = all('form');
    if (forms.length === 1) { target = forms[0]; how = 'submit'; }
  }
  if (!target && !scored.some(function (c) { return c.s >= 2; }) && bareTargets.length === 1 && !passwordOnPage &&
      avoid.indexOf(dkey(descriptor(bareTargets[0]))) < 0) {
    target = bareTargets[0]; // the only thing on the page that looks pressable
  }

  // We ended up on a terms or privacy page: go back to the form instead of reading it.
  // (Only when there's nothing to fill or tick: some portals put the real form on a page called "terms".)
  var termsPage = onTermsPage() && !all('input,select,textarea').some(function (e) {
    return visible(e) && !/hidden|submit|button|image|reset|radio/.test((e.type || '').toLowerCase()) && !e.disabled;
  });
  if (termsPage && !replayClick && !(target && (STRONG.test(norm(target.innerText || target.value || '')) ||
      /\b(i )?(agree|accept)\b/.test(norm(target.innerText || target.value || ''))))) {
    var backEl = null;
    clickables.forEach(function (el) {
      if (backEl || !visible(el) || el.disabled) return;
      var t = norm((el.innerText || el.textContent || '') + ' ' + (el.value || '') + ' ' + (el.getAttribute('aria-label') || ''));
      if (t && t.length <= 30 && /\bback|\breturn|\bclose\b|\bdone\b|zuruck|volver|retour|indietro|voltar|返回|戻る|뒤로|назад/.test(t)) backEl = el;
    });
    target = backEl; how = 'click';
    if (!backEl) { out.back = true; if (act) { record('back', document.body); try { history.back(); } catch (e) { } } }
  }

  // The best button is disabled: first try what a person would do to unlock it.
  if (target && how === 'click' && (target.disabled || target.getAttribute('aria-disabled') === 'true')) {
    var unlock = null, opener = null;
    clickables.forEach(function (el) {
      if (el === target || !visible(el) || el.disabled || avoid.indexOf(dkey(descriptor(el))) >= 0) return;
      var t = norm((el.innerText || el.textContent || '') + ' ' + (el.value || '') + ' ' + (el.getAttribute('aria-label') || ''));
      if (!t || t.length > 40 || HARD_NEG.test(t)) return;
      var tag = el.tagName.toLowerCase(), href = tag === 'a' ? (el.getAttribute('href') || '') : '';
      var leaves = href && !/^(#|javascript:)/i.test(href);
      // "I agree" / "Accept" (often inside a terms dialog) is what enables the button.
      if (!unlock && /\b(i )?(agree|accept)\b|acepto|j accepte|akzeptieren|同意|동의/.test(t) && !leaves) unlock = el;
      // "Read the terms" that opens a dialog on this page.
      if (!opener && /terms|conditions|policy|read|view/.test(t) && !leaves) opener = el;
    });
    if (unlock) target = unlock;
    else if (opener) target = opener;
  }

  // Blockers only matter if we can't move forward without them.
  var hard = out.blockers.filter(function (b) { return b.kind === 'password' || b.kind === 'code' || b.kind === 'payment' || b.kind === 'captcha'; });

  // A password box with a "Register" link next to it: guest WiFi often lets you register with just an email.
  var onlyPassword = hard.length > 0 && hard.every(function (b) { return b.kind === 'password'; });
  // Never sign up for an account with a big identity provider (a fake hotspot page may look like one).
  var pageText = norm((body && body.textContent || '').slice(0, 5000) + ' ' + document.title);
  var idProvider = /google|gmail|yahoo|facebook|instagram|twitter|\bx\.com|microsoft|outlook|live\.com|apple|icloud|amazon|linkedin/
      .test(norm(document.title + ' ' + location.hostname)) ||
      /(google|microsoft|apple|yahoo|amazon|facebook) (account|id)\b|apple id/.test(pageText);
  var wifiWords = /wi ?fi|wireless|hotspot|internet access|free internet|guest (wi ?fi|network|internet|access)|wlan/.test(pageText);
  if (onlyPassword && !replayClick && !idProvider) {
    var reg = null;
    clickables.forEach(function (el) {
      if (reg || !visible(el) || el.disabled) return;
      var t = norm((el.innerText || el.textContent || '') + ' ' + (el.value || '') + ' ' + (el.getAttribute('aria-label') || ''));
      if (!t || t.length > 60) return;
      if (!REGISTER.test(t) || SOCIAL.test(t) || /already|log ?in|sign ?in|forgot|reset/.test(t) || /\bpay\b|buy|premium|purchase|upgrade/.test(t)) return;
      // The sign-up button of a form that itself asks for a password would make an account with no password.
      if (el.form && el.form.querySelector('input[type=password]')) return;
      // "Create an account" on a page that never mentions WiFi is an ordinary website, not guest sign-up.
      if (/create (an |a |your |new )?\w* ?account|sign up for/.test(t) && !wifiWords) return;
      if (avoid.indexOf(dkey(descriptor(el))) >= 0) return;
      reg = el;
    });
    if (reg) { target = reg; how = 'click'; hard = []; out.register = true; }
  }
  if (needsInfo.length) out.blockers.push({ kind: 'info', label: needsInfo.slice(0, 3).join(', ') });
  var mustStop = hard.length > 0 && !(target && STRONG.test(norm(target.innerText || target.value || '')) &&
                                      !hard.some(function (b) { return b.kind === 'payment' || b.kind === 'captcha'; }));
  if (out.blockers.some(function (b) { return b.kind === 'terms'; })) mustStop = true; // user said don't accept terms
  // A required box we have nothing for, in the form we'd submit: the browser won't send it, so ask.
  if (target && needsEls.some(function (e) { return !target.form || !e.form || e.form === target.form || e.form === target; })) mustStop = true;

  // A "redirecting..." page that hasn't moved on by itself: go to the login address it names.
  if (!target && !mustStop && !out.success && (cfg.idle || 0) >= 1) {
    var next = redirectTarget();
    if (next && act) out.follow = next;
  }

  if (target && act && !mustStop && !out.success) {
    if (how === 'submit' && target.tagName === 'FORM') {
      record('submit', target);
      try { if (target.requestSubmit) target.requestSubmit(); else target.submit(); } catch (e) { target.submit(); }
    } else {
      record('click', target);
      if (target.disabled) { target.disabled = false; target.removeAttribute('disabled'); }
      target.click();
    }
    out.clicked = descriptor(target);
    out.clickedKey = dkey(out.clicked);
  }
  out.mustStop = mustStop;
  // Nothing to press yet on a page that says it's loading (or is nearly empty): ask for more patience.
  if (!target && !out.follow && !mustStop && !out.success) {
    var shown = norm((body && (body.innerText || body.textContent)) || '');
    out.waiting = shown.length < 40 || /loading|please wait|one moment|just a moment|preparing|initiali[sz]ing|connecting|activat|being (set up|prepared)|almost there|cargando|chargement|wird geladen|caricamento|carregando|加载|載入|読み込み|로딩|загрузк/.test(shown.slice(0, 2000));
  }
  return out;
})

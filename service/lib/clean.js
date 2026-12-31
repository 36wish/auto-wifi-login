// Checks and cleans a report from the app. The app already cleans it (ReportCleaner.java); this
// runs the same rules again so nothing personal is stored even if an old or modified app sends it.

export const MAX_BYTES = 60_000;

const EMAIL = /[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}/g;
const MAC = /\b[0-9a-f]{2}([:-])[0-9a-f]{2}(\1[0-9a-f]{2}){4}\b/gi;
const IPV6 = /\b(?:[0-9a-f]{1,4}:){4,7}[0-9a-f]{1,4}\b|\b(?:[0-9a-f]{1,4}:){1,6}:[0-9a-f]{1,4}\b/gi;
const IPV4 = /\b(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)\b/g;
const TOKEN_LONG = /(?<![A-Za-z0-9+/_\-])(?=[A-Za-z0-9+/_\-]*\d)(?=[A-Za-z0-9+/_\-]*[A-Za-z])[A-Za-z0-9+/_\-]{32,}={0,2}/g;
const TOKEN_WORD = /(?<![A-Za-z0-9])(?=[A-Za-z0-9]*\d)(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{16,}(?![A-Za-z0-9])/g;
const PHONE = /(?<![\w.#])\+?\d[\d \-()]{6,}\d(?![\w.])/g;

export function scrub(s) {
  if (typeof s !== 'string' || !s) return '';
  return s
    .replace(EMAIL, '[email]')
    .replace(MAC, '[mac]')
    .replace(IPV6, '[ip]')
    .replace(IPV4, '[ip]')
    .replace(TOKEN_LONG, '[token]')
    .replace(TOKEN_WORD, '[token]')
    .replace(PHONE, (m) => (m.replace(/\D/g, '').length >= 8 ? '[number]' : m));
}

export function cleanUrl(u) {
  if (typeof u !== 'string') return '';
  const cut = u.search(/[?#&]/);
  return scrub(cut >= 0 ? u.slice(0, cut) : u).slice(0, 300);
}

const clip = (s, n) => (typeof s === 'string' ? s.slice(0, n) : '');
const text = (s, n) => clip(scrub(clip(s, n * 2)), n);

export const CODE_RE = /^[A-HJ-NP-Z2-9]{5}-[A-HJ-NP-Z2-9]{5}$/;
const HOST_RE = /^[a-z0-9.\-]{1,253}$/;

function cleanHtml(h) {
  if (typeof h !== 'string') return '';
  return scrub(
    h
      .replace(/<script\b[\s\S]*?<\/script\s*>/gi, '')
      .replace(/<style\b[\s\S]*?<\/style\s*>/gi, '')
      .replace(/<!--[\s\S]*?-->/g, '')
      .replace(/(\svalue\s*=\s*)("[^"]*"|'[^']*'|[^\s>]+)/gi, '$1""')
      .replace(/(\s(?:href|src|action|formaction)\s*=\s*)("[^"]*"|'[^']*')/gi,
        (m, a, v) => `${a}"${cleanUrl(v.slice(1, -1))}"`),
  ).slice(0, 40_000);
}

function cleanEl(d, keepText) {
  if (!d || typeof d !== 'object') return undefined;
  const o = { tag: clip(d.tag, 20), type: clip(d.type, 20), name: text(d.name, 60), id: text(d.id, 60) };
  if (keepText) o.text = text(d.text, 80);
  return o;
}

function cleanRound(x) {
  if (!x || typeof x !== 'object') return null;
  const o = {};
  for (const k of ['event', 'reason', 'title', 'error']) if (typeof x[k] === 'string') o[k] = text(x[k], 300);
  if (typeof x.url === 'string') o.url = cleanUrl(x.url);
  for (const k of ['success', 'mustStop', 'replayed']) if (typeof x[k] === 'boolean') o[k] = x[k];
  if (Array.isArray(x.actions)) {
    o.actions = x.actions.slice(0, 20).filter((a) => a && typeof a === 'object').map((a) => {
      const c = { type: clip(a.type, 20) };
      if (typeof a.kind === 'string') c.kind = clip(a.kind, 30);
      const el = cleanEl(a.el, c.type !== 'fill' && c.type !== 'select');
      if (el) c.el = el;
      return c;
    });
  }
  if (x.clicked) o.clicked = cleanEl(x.clicked, true);
  if (Array.isArray(x.candidates)) {
    o.candidates = x.candidates.slice(0, 6).filter((c) => c && typeof c === 'object')
      .map((c) => ({ s: Number.isFinite(c.s) ? c.s : 0, tag: clip(c.tag, 20), text: text(c.text, 80) }));
  }
  if (Array.isArray(x.blockers)) {
    o.blockers = x.blockers.slice(0, 6).filter((b) => b && typeof b === 'object')
      .map((b) => ({ kind: clip(b.kind, 20), label: text(b.label, 80) }));
  }
  return o;
}

/** Returns { report } when it's usable, or { error } with a short reason. */
export function validate(body, rawBytes) {
  if (rawBytes > MAX_BYTES) return { error: 'too large' };
  if (!body || typeof body !== 'object' || Array.isArray(body)) return { error: 'not a report' };
  if (body.v !== 1) return { error: 'unknown version' };
  if (typeof body.code !== 'string' || !CODE_RE.test(body.code)) return { error: 'bad code' };
  const portal = typeof body.portal === 'string' ? body.portal.toLowerCase().trim() : '';
  if (!HOST_RE.test(portal) && portal !== '' && portal !== '[ip]') return { error: 'bad portal' };
  if (!/^\d{4}-\d{2}-\d{2}$/.test(body.date || '')) return { error: 'bad date' };
  const appVersion = clip(body.appVersion, 20);
  if (!/^\d+(\.\d+){0,3}$/.test(appVersion)) return { error: 'bad app version' };
  const report = {
    v: 1,
    code: body.code,
    portal: /^(\d{1,3}\.){3}\d{1,3}$/.test(portal) ? '[ip]' : (portal || 'unknown'),
    reason: text(body.reason, 200),
    appVersion,
    android: Number.isInteger(body.android) && body.android > 0 && body.android < 1000 ? body.android : 0,
    date: body.date,
    startUrl: cleanUrl(body.startUrl),
    rounds: (Array.isArray(body.rounds) ? body.rounds.slice(0, 12) : []).map(cleanRound).filter(Boolean),
    pages: (Array.isArray(body.pages) ? body.pages.slice(0, 3) : [])
      .filter((p) => p && typeof p === 'object')
      .map((p) => ({ url: cleanUrl(p.url), title: text(p.title, 200), html: cleanHtml(p.html) })),
  };
  return { report };
}

/** Same failure, same app version, same page: counted, not stored again. */
export async function fingerprint(r) {
  const shape = JSON.stringify([
    r.portal, r.appVersion, r.reason,
    r.rounds.map((x) => [x.url, (x.actions || []).map((a) => a.type + ':' + (a.kind || ''))]),
    r.pages.map((p) => p.url + '|' + p.html.length),
  ]);
  const d = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(shape));
  return Buffer.from(d).toString('hex').slice(0, 32);
}

/** Compares dotted versions: 1.28 > 1.9. */
export function newerOrSame(a, b) {
  const pa = String(a).split('.').map(Number), pb = String(b).split('.').map(Number);
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const x = pa[i] || 0, y = pb[i] || 0;
    if (x !== y) return x > y;
  }
  return true;
}

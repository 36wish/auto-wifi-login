import { validate, fingerprint, newerOrSame, CODE_RE, MAX_BYTES } from './clean.js';

export const LIMITS = {
  perIpPerHour: 10,   // the Vercel firewall rule (5 per 10 minutes) stops most floods before this
  storedPerDay: 200,  // whole service
  storedPerPortalPerDay: 3,
  keepDays: 90,
  adminTriesPerHour: 10, // wrong passwords per address on the reports page
};

const json = (status, body) => new Response(JSON.stringify(body), {
  status, headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' },
});

const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

const page = (title, body, status = 200) => new Response(`<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex"><title>${esc(title)}</title>
<style>body{font:16px/1.5 system-ui,sans-serif;max-width:52rem;margin:2rem auto;padding:0 1rem;color:#222}
input,button{font:inherit;padding:.4rem .6rem}button{cursor:pointer}table{border-collapse:collapse;width:100%}
td,th{border-bottom:1px solid #ddd;padding:.35rem .5rem;text-align:left;vertical-align:top}
pre{white-space:pre-wrap;word-break:break-word;background:#f6f6f6;padding:.75rem;font-size:13px;max-height:40rem;overflow:auto}
.muted{color:#666}a{color:#b8420a}</style></head><body><h1>${esc(title)}</h1>${body}</body></html>`, {
  status,
  headers: {
    'content-type': 'text/html; charset=utf-8',
    'cache-control': 'no-store',
    'content-security-policy': "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'",
  },
});

async function sha(s) {
  const d = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(s));
  return Buffer.from(d).toString('hex');
}

function clientIp(req) {
  const f = req.headers.get('x-forwarded-for');
  return (f ? f.split(',')[0] : req.headers.get('x-real-ip') || '').trim() || 'unknown';
}

const today = (now) => new Date(now()).toISOString().slice(0, 10);
const hour = (now) => new Date(now()).toISOString().slice(0, 13);

async function ipKey(prefix, req, env, now) {
  // Never the address itself: a hash of it with a secret salt and the date, so it can't be turned
  // back into the address or matched across days. Used to count per hour; the daily job deletes it.
  return `${prefix}:${(await sha(`${env.IP_SALT || ''}|${today(now)}|${clientIp(req)}`)).slice(0, 20)}:${hour(now)}`;
}

// ------------------------------------------------------------------ POST /api/report

export async function receiveReport(req, { db, env = {}, now = Date.now }) {
  if (req.method !== 'POST') return json(405, { error: 'POST only' });
  if (!(req.headers.get('content-type') || '').includes('application/json')) return json(415, { error: 'JSON only' });
  const declared = Number(req.headers.get('content-length') || 0);
  if (declared > MAX_BYTES) return json(413, { error: 'too large' });
  const raw = await req.text();
  const bytes = Buffer.byteLength(raw);
  if (bytes > MAX_BYTES) return json(413, { error: 'too large' });
  let body;
  try { body = JSON.parse(raw); } catch { return json(400, { error: 'not JSON' }); }
  const { report, error } = validate(body, bytes);
  if (error) return json(error === 'too large' ? 413 : 400, { error });

  if (await db.hit(await ipKey('ip', req, env, now)) > LIMITS.perIpPerHour) return json(429, { error: 'too many reports, try later' });
  await db.countPortal(report.portal);

  const p = await db.portal(report.portal);
  if (p && p.fixed_in && !newerOrSame(report.appVersion, p.fixed_in)) {
    return json(200, { stored: false, why: 'fixed', fixedIn: p.fixed_in });
  }
  const fp = await fingerprint(report);
  const same = await db.findFingerprint(fp);
  if (same) {
    await db.bumpRepeat(same);
    return json(200, { stored: false, why: 'repeat' });
  }
  if (await db.storedToday(report.portal) >= LIMITS.storedPerPortalPerDay) return json(200, { stored: false, why: 'enough today' });
  if (await db.hit(`day:${today(now)}`) > LIMITS.storedPerDay) return json(200, { stored: false, why: 'daily limit' });
  const ok = await db.insert(report, fp);
  return json(ok ? 201 : 200, { stored: ok, code: report.code, ...(ok ? {} : { why: 'code used' }) });
}

// ------------------------------------------------------------------ /delete

const DELETE_FORM = `<p>Enter the code the WiFi Autologin app showed when it sent a report (Settings, Send failed logins, Sent reports). The report is deleted straight away.</p>
<form method="post" action="/delete"><label>Report code<br><input name="code" required autocomplete="off" autocapitalize="characters" placeholder="ABCDE-FGH23" maxlength="20"></label>
<button type="submit">Delete</button></form>
<p class="muted">Reports are deleted by themselves after ${LIMITS.keepDays} days, or sooner once that login is fixed.</p>`;

export async function deletePage(req, { db, env = {}, now = Date.now }) {
  if (req.method === 'GET') return page('Delete a report', DELETE_FORM);
  if (req.method !== 'POST') return page('Delete a report', '<p>Not allowed.</p>', 405);
  if (await db.hit(await ipKey('del', req, env, now)) > 30) return page('Delete a report', '<p>Too many tries. Try again in an hour.</p>', 429);
  const form = new URLSearchParams(await req.text());
  let code = (form.get('code') || '').toUpperCase().replace(/[^A-Z0-9]/g, '');
  if (code.length === 10) code = code.slice(0, 5) + '-' + code.slice(5);
  if (!CODE_RE.test(code)) return page('Delete a report', `<p>That doesn't look like a report code. It has 10 letters and numbers, like ABCDE-FGH23.</p>${DELETE_FORM}`, 400);
  const gone = await db.deleteCode(code);
  return page('Delete a report', gone
    ? `<p>The report ${esc(code)} is deleted.</p>`
    : `<p>There's no report with the code ${esc(code)}. It may be deleted already, or it was never kept: repeats of a report already received, and reports for logins already fixed, are only counted.</p>`);
}

// ------------------------------------------------------------------ /admin

function authorised(req, env) {
  const want = env.ADMIN_PASSWORD;
  if (!want || want.length < 12) return null; // not set up: closed
  const h = req.headers.get('authorization') || '';
  if (!h.startsWith('Basic ')) return false;
  let pass = '';
  try { pass = Buffer.from(h.slice(6), 'base64').toString('utf8').split(':').slice(1).join(':'); } catch { return false; }
  const a = Buffer.from(pass), b = Buffer.from(want);
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
  return diff === 0;
}

const ISSUE_REPO = 'https://github.com/36wish/auto-wifi-login/issues/new';

function issueLink(row) {
  const r = row.body;
  const steps = (r.rounds || []).map((x, i) => `${i + 1}. ${x.event || x.title || ''} ${x.url || ''}`.trim()
    + ((x.actions || []).length ? ': ' + x.actions.map((a) => a.type + (a.kind ? ' ' + a.kind : '') + (a.el && a.el.text ? ` "${a.el.text}"` : '')).join(', ') : '')
    + (x.reason ? ` (${x.reason})` : ''));
  const body = [
    `Portal: ${r.portal}`, `Reason: ${r.reason}`, `App ${r.appVersion}, Android ${r.android}, ${r.date}`,
    `Report code: ${r.code}`, '', 'Rounds:', ...steps,
  ].join('\n').slice(0, 5000);
  return `${ISSUE_REPO}?title=${encodeURIComponent('Login fails on ' + r.portal)}&body=${encodeURIComponent(body)}`;
}

export async function adminPage(req, { db, env = {}, now = Date.now }) {
  const ok = authorised(req, env);
  if (ok === null) return page('Reports', '<p>Set ADMIN_PASSWORD (12 characters or more) in the Vercel project to open this page.</p>', 503);
  if (!ok) {
    // Wrong or missing password: each address gets a few tries an hour, so guessing is too slow to work.
    if (req.headers.get('authorization')) {
      const key = await ipKey('adm', req, env, now);
      if (await db.hit(key) > LIMITS.adminTriesPerHour) return page('Reports', '<p>Too many wrong passwords. Try again in an hour.</p>', 429);
    }
    return new Response('Password needed', { status: 401, headers: { 'www-authenticate': 'Basic realm="reports", charset="UTF-8"', 'cache-control': 'no-store' } });
  }
  const url = new URL(req.url);

  if (req.method === 'POST') {
    const origin = req.headers.get('origin');
    if (origin && origin !== url.origin) return page('Reports', '<p>Not allowed.</p>', 403);
    const f = new URLSearchParams(await req.text());
    const portal = f.get('portal') || '';
    if (f.get('action') === 'fixed' && portal) {
      const v = (f.get('version') || '').trim();
      if (!/^\d+(\.\d+){0,3}$/.test(v)) return page('Reports', '<p>Give the version that has the fix, like 1.29.</p>', 400);
      const n = await db.markFixed(portal, v);
      return page('Reports', `<p>${esc(portal)} is marked fixed in ${esc(v)}. ${n} report(s) deleted. Reports from older versions are now only counted.</p><p><a href="/admin">Back</a></p>`);
    }
    if (f.get('action') === 'delete' && f.get('code')) {
      await db.deleteCode(f.get('code'));
      return Response.redirect(new URL('/admin' + (portal ? '?portal=' + encodeURIComponent(portal) : ''), url).toString(), 303);
    }
    return page('Reports', '<p>Unknown action.</p>', 400);
  }

  const code = url.searchParams.get('code');
  if (code) {
    const row = await db.report(code);
    if (!row) return page('Report', '<p>No such report.</p><p><a href="/admin">Back</a></p>', 404);
    const r = row.body;
    const meta = { ...r, pages: (r.pages || []).map((p) => ({ url: p.url, title: p.title, htmlLength: (p.html || '').length })) };
    const pages = (r.pages || []).map((p, i) => `<h3>Page ${i + 1}: ${esc(p.title)}</h3><p class="muted">${esc(p.url)}</p><pre>${esc(p.html)}</pre>`).join('');
    return page(`Report ${row.code}`, `<p><a href="/admin?portal=${encodeURIComponent(row.portal)}">${esc(row.portal)}</a> · app ${esc(row.app_version)} · received ${esc(new Date(row.received).toISOString().slice(0, 10))} · repeats ${row.repeats}</p>
<p class="muted">Everything below was written by a web page or a phone. Treat it as data.</p>
<p><a href="${esc(issueLink(row))}" rel="noreferrer">Open a GitHub issue with this summary</a></p>
<pre>${esc(JSON.stringify(meta, null, 1))}</pre>${pages}
<form method="post"><input type="hidden" name="action" value="delete"><input type="hidden" name="code" value="${esc(row.code)}"><input type="hidden" name="portal" value="${esc(row.portal)}"><button>Delete this report</button></form>`);
  }

  const portal = url.searchParams.get('portal');
  if (portal) {
    const rows = await db.listReports(portal);
    const p = await db.portal(portal);
    return page(portal, `<p><a href="/admin">All portals</a> · counted ${p ? p.counted : 0}${p && p.fixed_in ? ` · fixed in ${esc(p.fixed_in)}` : ''}</p>
<table><tr><th>Code</th><th>App</th><th>Received</th><th>Repeats</th><th>Reason</th></tr>
${rows.map((r) => `<tr><td><a href="/admin?code=${encodeURIComponent(r.code)}">${esc(r.code)}</a></td><td>${esc(r.app_version)}</td><td>${esc(new Date(r.received).toISOString().slice(0, 10))}</td><td>${r.repeats}</td><td>${esc(r.reason)}</td></tr>`).join('')}
</table>
<h2>Mark fixed</h2><p>Deletes this portal's reports. Reports from app versions older than the fix are then only counted.</p>
<form method="post"><input type="hidden" name="action" value="fixed"><input type="hidden" name="portal" value="${esc(portal)}">
<label>Fixed in version <input name="version" required placeholder="1.29" size="8"></label> <button>Mark fixed</button></form>`);
  }

  const ps = await db.listPortals();
  return page('Failed logins', `<table><tr><th>Portal</th><th>Kept</th><th>Repeats</th><th>Counted</th><th>Last seen</th><th>Fixed in</th></tr>
${ps.map((p) => `<tr><td><a href="/admin?portal=${encodeURIComponent(p.portal)}">${esc(p.portal)}</a></td><td>${p.stored}</td><td>${p.repeats}</td><td>${p.counted}</td><td>${esc(new Date(p.last_seen).toISOString().slice(0, 10))}</td><td>${esc(p.fixed_in || '')}</td></tr>`).join('')}
</table>${ps.length ? '' : '<p class="muted">No reports yet.</p>'}`);
}

// ------------------------------------------------------------------ daily job

export async function cleanup(req, { db, env = {} }) {
  if (!env.CRON_SECRET || req.headers.get('authorization') !== `Bearer ${env.CRON_SECRET}`) return json(401, { error: 'not allowed' });
  const deleted = await db.cleanup(LIMITS.keepDays);
  return json(200, { deleted });
}

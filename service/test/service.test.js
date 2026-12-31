import { test } from 'node:test';
import assert from 'node:assert/strict';
import { memoryDb } from '../lib/db.js';
import { receiveReport, deletePage, adminPage, cleanup, LIMITS } from '../lib/handlers.js';
import { validate, scrub, newerOrSame } from '../lib/clean.js';

const env = { ADMIN_PASSWORD: 'correct horse battery', CRON_SECRET: 'cron-secret-1234', IP_SALT: 's' };

function report(over = {}) {
  return {
    v: 1, code: 'ABCDE-FGH23', portal: 'wifi.example.com', reason: 'no button to press', appVersion: '1.28',
    android: 37, date: '2026-12-31', startUrl: 'http://connectivitycheck.gstatic.com/generate_204',
    rounds: [{ title: 'Guest WiFi', url: 'https://wifi.example.com/login', success: false,
      actions: [{ type: 'fill', kind: 'email', el: { tag: 'input', type: 'email', name: 'email', id: 'e', text: 'me@x.com' } }] }],
    pages: [{ url: 'https://wifi.example.com/login', title: 'Guest WiFi', html: '<form><input name=email value="a@b.co"><button>Go</button></form>' }],
    ...over,
  };
}

const post = (body, ip = '1.2.3.4') => new Request('https://r.example/api/report', {
  method: 'POST', headers: { 'content-type': 'application/json', 'x-forwarded-for': ip }, body: typeof body === 'string' ? body : JSON.stringify(body),
});

let codeN = 0;
const code = () => {
  const abc = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  let n = ++codeN, s = '';
  for (let i = 0; i < 10; i++) { s += abc[n % 32]; n = Math.floor(n / 32); }
  return s.slice(0, 5) + '-' + s.slice(5);
};

test('scrub blanks personal details and keeps ordinary words', () => {
  assert.equal(scrub('mail me@example.com mac c6:0c:5d:08:f5:c6 ip 10.1.2.3'), 'mail [email] mac [mac] ip [ip]');
  assert.equal(scrub('ap1.cloudguest.central.arubanetworks.com'), 'ap1.cloudguest.central.arubanetworks.com');
  assert.match(scrub('tok ImYwMzE5YmQ5ZjRhYmI2ZDEyMTM5MGQ2MDA5YTYxMzNh'), /\[token\]/);
});

test('validate cleans again what the app sent', () => {
  const { report: r } = validate(report({ pages: [{ url: 'https://x.com/a?mac=1', title: 't', html: '<script>bad()</script><input value="me@x.com">' }] }), 100);
  assert.equal(r.pages[0].url, 'https://x.com/a');
  assert.ok(!r.pages[0].html.includes('bad()') && !r.pages[0].html.includes('me@x.com'));
  assert.equal(r.rounds[0].actions[0].el.text, undefined, 'typed text of a fill is dropped');
  assert.equal(validate(report({ code: 'nope' }), 100).error, 'bad code');
  assert.equal(validate(report(), 70_000).error, 'too large');
  assert.equal(validate({ ...report(), v: 2 }, 100).error, 'unknown version');
});

test('a report is stored, its repeat only counted, and it can be deleted by its code', async () => {
  const db = memoryDb();
  let res = await receiveReport(post(report()), { db, env });
  assert.equal(res.status, 201);
  assert.equal((await res.json()).stored, true);
  res = await receiveReport(post(report({ code: code() })), { db, env });
  assert.deepEqual(await res.json(), { stored: false, why: 'repeat' });
  assert.equal(db.reports.get('ABCDE-FGH23').repeats, 1);
  assert.equal(db.portals.get('wifi.example.com').counted, 2);

  const del = (c) => deletePage(new Request('https://r.example/delete', { method: 'POST', body: 'code=' + c, headers: { 'content-type': 'application/x-www-form-urlencoded' } }), { db, env });
  res = await del('abcde fgh23');
  assert.match(await res.text(), /is deleted/);
  assert.equal(db.reports.size, 0);
  res = await del('ABCDE-FGH23');
  assert.match(await res.text(), /no report/);
  res = await del('<script>');
  assert.equal(res.status, 400);
});

test('at most 3 kept per portal per day, and the whole service has a daily cap', async () => {
  const db = memoryDb();
  for (let i = 0; i < 5; i++) {
    await receiveReport(post(report({ code: code(), reason: 'reason ' + i }), '9.9.9.' + i), { db, env });
  }
  assert.equal(db.reports.size, LIMITS.storedPerPortalPerDay);
  db.limits.set('day:' + new Date().toISOString().slice(0, 10), LIMITS.storedPerDay);
  const res = await receiveReport(post(report({ code: code(), portal: 'other.example.com' }), '8.8.8.8'), { db, env });
  assert.equal((await res.json()).why, 'daily limit');
});

test('one address can send only so many reports an hour', async () => {
  const db = memoryDb();
  let last;
  for (let i = 0; i <= LIMITS.perIpPerHour; i++) last = await receiveReport(post(report({ code: code(), portal: `p${i}.example.com` })), { db, env });
  assert.equal(last.status, 429);
  assert.ok([...db.limits.keys()].every((k) => !k.includes('1.2.3.4')), 'only a hash of the address is kept');
});

test('bad requests are refused', async () => {
  const db = memoryDb();
  assert.equal((await receiveReport(post('{not json'), { db, env })).status, 400);
  assert.equal((await receiveReport(post('x'.repeat(61_000)), { db, env })).status, 413);
  assert.equal((await receiveReport(new Request('https://r.example/api/report'), { db, env })).status, 405);
});

test('marking a portal fixed deletes its reports and counts older versions only', async () => {
  const db = memoryDb();
  await receiveReport(post(report()), { db, env });
  const auth = { authorization: 'Basic ' + Buffer.from('x:' + env.ADMIN_PASSWORD).toString('base64') };
  const res = await adminPage(new Request('https://r.example/admin', {
    method: 'POST', headers: { ...auth, 'content-type': 'application/x-www-form-urlencoded', origin: 'https://r.example' },
    body: 'action=fixed&portal=wifi.example.com&version=1.29',
  }), { db, env });
  assert.match(await res.text(), /1 report\(s\) deleted/);
  let r = await receiveReport(post(report({ code: code() })), { db, env });
  assert.equal((await r.json()).why, 'fixed');
  r = await receiveReport(post(report({ code: code(), appVersion: '1.30' })), { db, env });
  assert.equal(r.status, 201, 'a report from the fixed version or newer is kept: the fix did not work');
});

test('the reports page needs the password and escapes what pages wrote', async () => {
  const db = memoryDb();
  await receiveReport(post(report({ reason: '<img src=x onerror=alert(1)>' })), { db, env });
  assert.equal((await adminPage(new Request('https://r.example/admin'), { db, env })).status, 401);
  const wrong = { authorization: 'Basic ' + Buffer.from('x:wrong').toString('base64') };
  assert.equal((await adminPage(new Request('https://r.example/admin', { headers: wrong }), { db, env })).status, 401);
  assert.equal((await adminPage(new Request('https://r.example/admin'), { db, env: {} })).status, 503);
  const auth = { authorization: 'Basic ' + Buffer.from('x:' + env.ADMIN_PASSWORD).toString('base64') };
  const list = await (await adminPage(new Request('https://r.example/admin', { headers: auth }), { db, env })).text();
  assert.match(list, /wifi\.example\.com/);
  const detail = await (await adminPage(new Request('https://r.example/admin?code=ABCDE-FGH23', { headers: auth }), { db, env })).text();
  assert.ok(!detail.includes('<img src=x'), 'page text is escaped');
  assert.match(detail, /github\.com\/36wish\/auto-wifi-login\/issues\/new\?title=/);
  let locked;
  for (let i = 0; i <= LIMITS.adminTriesPerHour; i++) locked = await adminPage(new Request('https://r.example/admin', { headers: { ...wrong, 'x-forwarded-for': '7.7.7.7' } }), { db, env });
  assert.equal(locked.status, 429, 'password guessing is limited');
  const cross = await adminPage(new Request('https://r.example/admin', {
    method: 'POST', headers: { ...auth, origin: 'https://evil.example' }, body: 'action=delete&code=ABCDE-FGH23',
  }), { db, env });
  assert.equal(cross.status, 403);
});

test('the daily job needs the cron secret and deletes reports older than 90 days', async () => {
  let t = Date.now();
  const db = memoryDb(() => t);
  await receiveReport(post(report()), { db, env, now: () => t });
  assert.equal((await cleanup(new Request('https://r.example/api/cleanup'), { db, env })).status, 401);
  t += 91 * 86_400_000;
  const res = await cleanup(new Request('https://r.example/api/cleanup', { headers: { authorization: 'Bearer ' + env.CRON_SECRET } }), { db, env });
  assert.deepEqual(await res.json(), { deleted: 1 });
});

test('versions compare as numbers', () => {
  assert.ok(newerOrSame('1.30', '1.29'));
  assert.ok(newerOrSame('1.29', '1.29'));
  assert.ok(!newerOrSame('1.9', '1.29'));
});

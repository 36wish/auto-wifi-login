// Storage. The Neon version is used on Vercel (DATABASE_URL comes from the Neon integration);
// the memory version is used by the tests. Both have the same methods.

const SCHEMA = [
  `CREATE TABLE IF NOT EXISTS reports (
     code text PRIMARY KEY,
     portal text NOT NULL,
     app_version text NOT NULL,
     received timestamptz NOT NULL DEFAULT now(),
     fingerprint text NOT NULL,
     repeats integer NOT NULL DEFAULT 0,
     body jsonb NOT NULL)`,
  `CREATE INDEX IF NOT EXISTS reports_portal ON reports (portal, received)`,
  `CREATE INDEX IF NOT EXISTS reports_fp ON reports (fingerprint)`,
  `CREATE TABLE IF NOT EXISTS portals (
     portal text PRIMARY KEY,
     counted integer NOT NULL DEFAULT 0,
     last_seen timestamptz NOT NULL DEFAULT now(),
     fixed_in text)`,
  `CREATE TABLE IF NOT EXISTS limits (
     key text PRIMARY KEY,
     n integer NOT NULL,
     day date NOT NULL DEFAULT current_date)`,
];

export function neonDb(sql) {
  let ready = null;
  const q = async (text, params = []) => {
    if (!ready) ready = (async () => { for (const s of SCHEMA) await sql.query(s); })();
    await ready;
    return sql.query(text, params);
  };
  return {
    async hit(key) {
      const rows = await q(`INSERT INTO limits (key, n) VALUES ($1, 1)
        ON CONFLICT (key) DO UPDATE SET n = limits.n + 1 RETURNING n`, [key]);
      return rows[0].n;
    },
    async portal(portal) {
      const rows = await q(`SELECT portal, counted, last_seen, fixed_in FROM portals WHERE portal = $1`, [portal]);
      return rows[0] || null;
    },
    async countPortal(portal) {
      await q(`INSERT INTO portals (portal, counted) VALUES ($1, 1)
        ON CONFLICT (portal) DO UPDATE SET counted = portals.counted + 1, last_seen = now()`, [portal]);
    },
    async storedToday(portal) {
      const rows = await q(`SELECT count(*)::int AS n FROM reports WHERE portal = $1 AND received > now() - interval '1 day'`, [portal]);
      return rows[0].n;
    },
    async findFingerprint(fp) {
      const rows = await q(`SELECT code FROM reports WHERE fingerprint = $1 LIMIT 1`, [fp]);
      return rows[0] ? rows[0].code : null;
    },
    async bumpRepeat(code) {
      await q(`UPDATE reports SET repeats = repeats + 1 WHERE code = $1`, [code]);
    },
    async insert(r, fp) {
      const rows = await q(`INSERT INTO reports (code, portal, app_version, fingerprint, body)
        VALUES ($1, $2, $3, $4, $5) ON CONFLICT (code) DO NOTHING RETURNING code`,
      [r.code, r.portal, r.appVersion, fp, JSON.stringify(r)]);
      return rows.length === 1;
    },
    async deleteCode(code) {
      const rows = await q(`DELETE FROM reports WHERE code = $1 RETURNING code`, [code]);
      return rows.length === 1;
    },
    async listPortals() {
      return q(`SELECT p.portal, p.counted, p.last_seen, p.fixed_in, count(r.code)::int AS stored,
          coalesce(sum(r.repeats), 0)::int AS repeats
        FROM portals p LEFT JOIN reports r ON r.portal = p.portal
        GROUP BY p.portal ORDER BY count(r.code) DESC, p.last_seen DESC LIMIT 500`);
    },
    async listReports(portal) {
      return q(`SELECT code, app_version, received, repeats, body->>'reason' AS reason
        FROM reports WHERE portal = $1 ORDER BY received DESC LIMIT 200`, [portal]);
    },
    async report(code) {
      const rows = await q(`SELECT code, portal, app_version, received, repeats, body FROM reports WHERE code = $1`, [code]);
      return rows[0] || null;
    },
    async markFixed(portal, version) {
      await q(`INSERT INTO portals (portal, fixed_in) VALUES ($1, $2)
        ON CONFLICT (portal) DO UPDATE SET fixed_in = $2`, [portal, version]);
      const rows = await q(`DELETE FROM reports WHERE portal = $1 RETURNING code`, [portal]);
      return rows.length;
    },
    async cleanup(days) {
      const old = await q(`DELETE FROM reports WHERE received < now() - make_interval(days => $1) RETURNING code`, [days]);
      await q(`DELETE FROM limits WHERE day < current_date`);
      await q(`DELETE FROM portals p WHERE last_seen < now() - make_interval(days => $1)
        AND NOT EXISTS (SELECT 1 FROM reports r WHERE r.portal = p.portal)`, [days]);
      return old.length;
    },
  };
}

export function memoryDb(now = () => Date.now()) {
  const reports = new Map(), portals = new Map(), limits = new Map();
  const DAY = 86_400_000;
  return {
    reports, portals, limits,
    async hit(key) { const n = (limits.get(key) || 0) + 1; limits.set(key, n); return n; },
    async portal(p) { return portals.get(p) || null; },
    async countPortal(p) {
      const x = portals.get(p) || { portal: p, counted: 0, fixed_in: null };
      x.counted++; x.last_seen = new Date(now()); portals.set(p, x);
    },
    async storedToday(p) {
      return [...reports.values()].filter((r) => r.portal === p && now() - r.received < DAY).length;
    },
    async findFingerprint(fp) { const r = [...reports.values()].find((x) => x.fingerprint === fp); return r ? r.code : null; },
    async bumpRepeat(code) { reports.get(code).repeats++; },
    async insert(r, fp) {
      if (reports.has(r.code)) return false;
      reports.set(r.code, { code: r.code, portal: r.portal, app_version: r.appVersion, received: now(), fingerprint: fp, repeats: 0, body: r });
      return true;
    },
    async deleteCode(code) { return reports.delete(code); },
    async listPortals() {
      return [...portals.values()].map((p) => {
        const rs = [...reports.values()].filter((r) => r.portal === p.portal);
        return { ...p, stored: rs.length, repeats: rs.reduce((a, r) => a + r.repeats, 0) };
      });
    },
    async listReports(p) {
      return [...reports.values()].filter((r) => r.portal === p)
        .map((r) => ({ code: r.code, app_version: r.app_version, received: new Date(r.received), repeats: r.repeats, reason: r.body.reason }));
    },
    async report(code) { const r = reports.get(code); return r ? { ...r, received: new Date(r.received) } : null; },
    async markFixed(p, v) {
      const x = portals.get(p) || { portal: p, counted: 0 };
      x.fixed_in = v; portals.set(p, x);
      let n = 0;
      for (const [k, r] of reports) if (r.portal === p) { reports.delete(k); n++; }
      return n;
    },
    async cleanup(days) {
      let n = 0;
      for (const [k, r] of reports) if (now() - r.received > days * DAY) { reports.delete(k); n++; }
      limits.clear();
      return n;
    },
  };
}

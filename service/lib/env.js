import { neon } from '@neondatabase/serverless';
import { neonDb } from './db.js';

let db = null;

/** Names of the variables the Neon integration may set, newest first. A custom prefix adds e.g. STORAGE_DATABASE_URL. */
export function databaseUrl(env = process.env) {
  if (env.DATABASE_URL) return env.DATABASE_URL;
  if (env.POSTGRES_URL) return env.POSTGRES_URL;
  const k = Object.keys(env).find((n) => /(^|_)(DATABASE_URL|POSTGRES_URL)$/.test(n) && env[n]);
  return k ? env[k] : '';
}

export class SetupError extends Error {}

/** The database and settings for a request on Vercel. */
export function deps() {
  if (!db) {
    const url = databaseUrl();
    if (!url) throw new SetupError('No database address: connect the Neon database to this Vercel project, then redeploy.');
    db = neonDb(neon(url));
  }
  return {
    db,
    env: {
      ADMIN_PASSWORD: process.env.ADMIN_PASSWORD,
      CRON_SECRET: process.env.CRON_SECRET,
      IP_SALT: process.env.IP_SALT || process.env.CRON_SECRET || '',
    },
  };
}

/** Runs a handler, and turns a crash into a short answer instead of Vercel's error page. */
export async function run(handler, req) {
  try {
    return await handler(req, deps());
  } catch (e) {
    console.error(e);
    const msg = e instanceof SetupError ? e.message : 'Something went wrong on the server. The error is in the Vercel logs.';
    return new Response(msg, { status: e instanceof SetupError ? 503 : 500, headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store' } });
  }
}

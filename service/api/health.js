import { neon } from '@neondatabase/serverless';
import { databaseUrl } from '../lib/env.js';

// Says whether the setup is complete. Only yes or no for each setting, never a value.
export async function GET() {
  const url = databaseUrl();
  const out = {
    database: Boolean(url),
    adminPassword: (process.env.ADMIN_PASSWORD || '').length >= 12,
    cronSecret: Boolean(process.env.CRON_SECRET),
    databaseReachable: false,
  };
  if (url) {
    try {
      await neon(url).query('SELECT 1');
      out.databaseReachable = true;
    } catch (e) {
      console.error(e);
    }
  }
  return new Response(JSON.stringify(out), { headers: { 'content-type': 'application/json', 'cache-control': 'no-store' } });
}

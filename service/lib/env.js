import { neon } from '@neondatabase/serverless';
import { neonDb } from './db.js';

let db = null;

/** The database and settings for a request on Vercel. DATABASE_URL comes from the Neon integration. */
export function deps() {
  if (!db) {
    const url = process.env.DATABASE_URL || process.env.POSTGRES_URL;
    if (!url) throw new Error('DATABASE_URL is not set: add Neon to this project from the Vercel Marketplace');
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

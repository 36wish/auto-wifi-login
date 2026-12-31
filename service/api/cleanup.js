import { cleanup } from '../lib/handlers.js';
import { run } from '../lib/env.js';

// Vercel's daily cron calls this with "Authorization: Bearer $CRON_SECRET".
export const GET = (req) => run(cleanup, req);

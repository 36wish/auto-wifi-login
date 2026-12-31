import { cleanup } from '../lib/handlers.js';
import { deps } from '../lib/env.js';

// Vercel's daily cron calls this with "Authorization: Bearer $CRON_SECRET".
export const GET = (req) => cleanup(req, deps());

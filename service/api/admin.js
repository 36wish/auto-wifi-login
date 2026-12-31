import { adminPage } from '../lib/handlers.js';
import { run } from '../lib/env.js';

export const GET = (req) => run(adminPage, req);
export const POST = (req) => run(adminPage, req);

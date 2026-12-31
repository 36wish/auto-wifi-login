import { deletePage } from '../lib/handlers.js';
import { run } from '../lib/env.js';

export const GET = (req) => run(deletePage, req);
export const POST = (req) => run(deletePage, req);

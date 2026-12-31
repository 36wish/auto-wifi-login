import { deletePage } from '../lib/handlers.js';
import { deps } from '../lib/env.js';

export const GET = (req) => deletePage(req, deps());
export const POST = (req) => deletePage(req, deps());

import { adminPage } from '../lib/handlers.js';
import { deps } from '../lib/env.js';

export const GET = (req) => adminPage(req, deps());
export const POST = (req) => adminPage(req, deps());

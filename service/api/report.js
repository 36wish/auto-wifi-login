import { receiveReport } from '../lib/handlers.js';
import { deps } from '../lib/env.js';

export const POST = (req) => receiveReport(req, deps());
export const GET = () => new Response('POST a report here.', { status: 405 });

import { receiveReport } from '../lib/handlers.js';
import { run } from '../lib/env.js';

export const POST = (req) => run(receiveReport, req);
export const GET = () => new Response('POST a report here.', { status: 405 });

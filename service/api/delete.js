// Deleting a report by its code is switched off for now. To bring it back, restore the lines below
// and the "/delete" rewrite in vercel.json, and the Sent reports list in the app (ReportUi.java).
//
// import { deletePage } from '../lib/handlers.js';
// import { run } from '../lib/env.js';
//
// export const GET = (req) => run(deletePage, req);
// export const POST = (req) => run(deletePage, req);

const off = () => new Response('Not available.', { status: 404, headers: { 'content-type': 'text/plain; charset=utf-8' } });
export const GET = off;
export const POST = off;

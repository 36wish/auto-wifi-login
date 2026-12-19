// Runs the app's solver on each saved portal page. Page scripts are NOT run (the pages are untrusted data).
const { JSDOM, VirtualConsole } = require('jsdom'); const fs = require('fs');
const src = fs.readFileSync(process.argv[2], 'utf8');
const profile = { firstName: 'Felix', lastName: 'Lee', fullName: 'Felix Lee', email: 'f@example.com', phone: '021000000', room: '512', zip: '', company: '' };
for (const file of process.argv.slice(3)) {
  let html = fs.readFileSync(file, 'utf8');
  html = html.replace(/<\?php[\s\S]*?(\?>|$)/g, '').replace(/<\?=[\s\S]*?\?>/g, '');
  const vc = new VirtualConsole();
  const dom = new JSDOM(html, { runScripts: 'outside-only', url: ((html.match(/^<!-- (https?:\/\/\S+) -->/) || [])[1] || 'http://portal.example.net/login'), virtualConsole: vc });
  const w = dom.window;
  w.HTMLFormElement.prototype.requestSubmit = function () {}; w.HTMLFormElement.prototype.submit = function () {};
  let r;
  try { r = w.eval(src)({ profile, acceptTerms: true, act: true, recipe: null, avoid: [] }); }
  catch (e) { console.log(JSON.stringify({ file, error: e.message })); continue; }
  console.log(JSON.stringify({ file: file.replace('/home/claude/', ''), title: w.document.title.slice(0, 40),
    clicked: r.clicked ? (r.clicked.text || r.clicked.tag + '#' + r.clicked.id) : null,
    actions: r.actions.map(a => a.type + ':' + (a.kind || a.d.name || a.d.text || '')),
    blockers: r.blockers.map(b => b.kind + ':' + b.label), mustStop: r.mustStop, success: r.success, register: r.register,
    cand: r.candidates.map(c => c.s + ':' + c.text) }));
}

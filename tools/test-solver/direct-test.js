// Tests for assets/direct.js, the script that turns form posts into requests the app can see.
// Run: node direct-test.js ../../app/src/main/assets/direct.js
const { JSDOM, VirtualConsole } = require('jsdom');
const fs = require('fs');
const shim = fs.readFileSync(process.argv[2], 'utf8');
let fail = 0;

function run(name, html, act, check) {
  return new Promise((done) => {
    const vc = new VirtualConsole();
    const navs = [];
    vc.on('jsdomError', (e) => { if (/navigation/.test(e.message)) navs.push(1); });
    const dom = new JSDOM(html, { runScripts: 'dangerously', url: 'https://wifi.example/login.html', virtualConsole: vc });
    dom.window.eval(shim);
    act(dom.window);
    setTimeout(() => {
      const ok = check(navs.length);
      console.log((ok ? 'PASS ' : 'FAIL ') + name + ' (' + navs.length + ' navigations)');
      if (!ok) fail++;
      done();
    }, 100);
  });
}

(async () => {
  // 1.25: Cisco's consent page (ASB guest WiFi). The button calls form.submit() and then lets the
  // button submit too. A browser sends one POST; the app sent two and the hotspot dropped the second.
  await run('button that calls form.submit() and also submits sends one post', `
    <form method="post" action="/login.html"><input type=hidden name=consent_status value=accept>
    <input type="submit" name="ok" value="Accept" onclick="return submitAction();"></form>
    <script>var isSubmitted=false;function submitAction(){if(!isSubmitted){document.forms[0].submit();isSubmitted=true;return true;}return false;}</script>`,
    (w) => w.document.querySelector('input[type=submit]').click(), (n) => n === 1);
  await run('a plain post form still sends its post', `
    <form method="post" action="/login.html"><input name=e value=x><button id=b>Go</button></form>`,
    (w) => w.document.getElementById('b').click(), (n) => n === 1);
  console.log(fail ? fail + ' FAILED' : 'ALL PASSED (direct)');
  process.exitCode = fail ? 1 : 0;
})();

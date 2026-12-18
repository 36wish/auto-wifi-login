// Test captive portal for the WiFi Autologin app, on the NiceMCU-32S-DEV 2.8" IPS board.
//
// The ESP32 runs an open access point with no internet. Every DNS name points
// at the ESP32, and every HTTP request from a client that has not logged in is
// redirected to a login page. Once the client completes the page, the usual
// connectivity checks (generate_204, hotspot-detect.html, connecttest.txt)
// answer as if the internet were reachable, so the app sees "online".
//
// Each mode is a different portal style with its own SSID
// ("PortalTest-<n>-<name>"), so the app treats them as separate networks.
// Modes 0-6 are common portal styles; 7 and up are deliberately harder.
//
// Change mode or log everyone out:
//   - BOOT button: next mode (hold 1.5 s: log everyone out)
//   - serial console (115200): "mode <n>", "reset", "status", "help"
//   - browser on any client:    http://192.168.4.1/admin
//
// The screen shows the mode, SSID, connected and logged-in counts, and the
// last thing that happened.
//
// HTTPS cannot be faked, so Android may still say "no internet" after login;
// the app's own HTTP probes are what this tests.

#include <Arduino.h>
#include <WiFi.h>
#include <WebServer.h>
#include <DNSServer.h>
#include <Preferences.h>
#include <SPI.h>
#include <Adafruit_GFX.h>
#include <Adafruit_ST7789.h>
#include <Fonts/FreeSansBold12pt7b.h>
#include <Fonts/FreeSansBold18pt7b.h>
#include <Fonts/FreeSansBold24pt7b.h>
#include <set>
#include <map>
#include <LittleFS.h>

// Board pins (from the vendor's BoardConfig.h).
static const int PIN_MOSI = 13, PIN_SCLK = 14, PIN_CS = 15, PIN_DC = 12, PIN_BL = 25, PIN_BOOT = 0;

static const IPAddress AP_IP(192, 168, 4, 1);
static DNSServer dns;
static WebServer server(80);
static Preferences prefs;
static Adafruit_ST7789 tft(&SPI, PIN_CS, PIN_DC, -1);
static std::set<uint32_t> loggedIn;  // client IPs that passed the portal
static int mode = 0;
static String lastEvent = "Starting";
static bool screenDirty = true;

struct Mode { const char *name; const char *desc; };
static const Mode MODES[] = {
  {"Button",   "One 'Connect' button in a form (POST)"},
  {"Terms",    "Terms checkbox that must be ticked, then Accept"},
  {"Email",    "Email field + terms checkbox, then Continue"},
  {"JsLink",   "'Get Online' link with no href, JS click handler"},
  {"Voucher",  "Voucher code field (code: 1234)"},
  {"TwoStep",  "Accept terms, then a second 'Start browsing' page"},
  {"Meta",     "Click-through with a meta-refresh landing page"},
  // Harder ones.
  {"Iframe",   "Login form inside an iframe, submits to the top window"},
  {"Delay",    "Connect button only appears after a 6 s countdown"},
  {"DivBtn",   "Page built by JS; custom div checkbox and div button"},
  {"Token",    "Session cookie + hidden CSRF token must both match"},
  {"Plans",    "Pick the free plan (radio) - paid plan fails"},
  {"Redirect", "Landing -> JS redirect -> splash -> form, then 3 s wait"},
  {"Shadow",   "Form inside a shadow DOM web component"},
  // Replays of real portals captured in captive-portal-pages/ (pages in data/, see tools/make_pages.py).
  {"Aruba",    "Aruba cloud guest: Sign in needs an account; Register (email+terms) works"},
  {"Coova",    "CoovaChilli holding page, JS redirect after 2.5 s to a login page"},
  {"UniFi",    "UniFi guest portal: tos checkbox enables a JS Login button"},
  {"Tomizone", "Tomizone: 'Get Online' link with no href, JS posts the session"},
  {"KiwiWiFi", "Redirect claims gzip but isn't (\"incorrect header check\")"},
  // Invented failure portals.
  {"ScrollTerms", "Accept stays disabled until the terms box is scrolled to the end"},
  {"Cookie",   "Full-screen cookie banner must be answered before Connect works"},
  {"Modal",    "Terms in a <dialog>; only 'I agree' inside it unlocks Connect"},
  {"Korean",   "Korean-only page: agree box and a 'connect' button in Korean"},
  {"Chinese",  "Traditional Chinese-only page"},
  {"ImageBtn", "The only control is an image with no text or alt"},
  {"Social",   "Facebook/Google buttons lead to password pages; small guest link"},
  {"Provision","Login works, but probes still redirect for 15 s while 'activating'"},
  {"Expire",   "Session expires 40 s after login; must log in again"},
  {"Captcha",  "Asks 'what is 3 + 4?' - the app should ask the user"},
  {"SlowSpa",  "Loading spinner for 12 s before the button appears"},
  {"Decoy",    "Big 'Buy pass' button and 'Disconnect' link next to a small free option"},
};
static const int NMODES = sizeof(MODES) / sizeof(MODES[0]);

static String ssidFor(int m) { return String("PortalTest-") + m + "-" + MODES[m].name; }

static void event(const String &e) {
  lastEvent = e;
  screenDirty = true;
  Serial.println("[portal] " + e);
}

// ---------- screen ----------

static void centered(const String &s, int y, const GFXfont *f, uint16_t color) {
  tft.setFont(f);
  tft.setTextColor(color);
  int16_t x1, y1; uint16_t w, h;
  tft.getTextBounds(s, 0, 0, &x1, &y1, &w, &h);
  tft.setCursor((tft.width() - (int)w) / 2 - x1, y);
  tft.print(s);
}

// Wrap text across lines at spaces so it fits the screen width.
static void wrapped(String s, int y, const GFXfont *f, uint16_t color, int lineH, int maxLines) {
  tft.setFont(f);
  for (int line = 0; line < maxLines && s.length(); line++) {
    int cut = s.length();
    int16_t x1, y1; uint16_t w, h;
    while (true) {
      tft.getTextBounds(s.substring(0, cut), 0, 0, &x1, &y1, &w, &h);
      if (w <= tft.width() - 12) break;
      int sp = s.lastIndexOf(' ', cut - 1);
      cut = sp > 0 ? sp : cut - 1;
    }
    centered(s.substring(0, cut), y + line * lineH, f, color);
    s = s.substring(cut);
    s.trim();
  }
}

static void drawScreen() {
  screenDirty = false;
  const uint16_t BG = 0x0000, ACCENT = 0x05FF, DIM = 0xAD55;
  tft.fillScreen(BG);
  // Header band with the mode number and name.
  tft.fillRect(0, 0, tft.width(), 92, (mode >= 14 && mode <= 18) ? 0x0320 : mode >= 7 ? 0xA800 : 0x0210);
  centered("MODE " + String(mode), 38, &FreeSansBold18pt7b, ST77XX_WHITE);
  centered(MODES[mode].name, 80, strlen(MODES[mode].name) > 8 ? &FreeSansBold18pt7b : &FreeSansBold24pt7b, ST77XX_YELLOW);
  // SSID, wrapped.
  wrapped(ssidFor(mode), 122, &FreeSansBold12pt7b, ACCENT, 26, 2);
  // Counters.
  int stations = WiFi.softAPgetStationNum();
  centered("Joined: " + String(stations), 200, &FreeSansBold18pt7b, ST77XX_WHITE);
  centered("Logged in: " + String(loggedIn.size()), 240, &FreeSansBold18pt7b,
           loggedIn.size() ? ST77XX_GREEN : DIM);
  // Last event.
  tft.drawFastHLine(10, 256, tft.width() - 20, DIM);
  wrapped(lastEvent, 284, &FreeSansBold12pt7b, ST77XX_WHITE, 26, 2);
}

static void setupScreen() {
  pinMode(PIN_BL, OUTPUT);
  digitalWrite(PIN_BL, HIGH);
  SPI.begin(PIN_SCLK, -1, PIN_MOSI, PIN_CS);
  tft.init(240, 320);
  tft.setSPISpeed(40000000);
  tft.setRotation(0);
}

// ---------- portal pages ----------

static uint32_t clientIp() { return (uint32_t)server.client().remoteIP(); }
static std::map<uint32_t, uint32_t> loginAt;  // when each client logged in
static void event(const String &e);
static bool clientOk() {
  uint32_t ip = clientIp();
  if (!loggedIn.count(ip)) return false;
  if (mode == 27 && millis() - loginAt[ip] > 40000) {  // Expire mode
    loggedIn.erase(ip);
    event("Session expired");
    return false;
  }
  return true;
}
static void grant() {
  loggedIn.insert(clientIp());
  loginAt[clientIp()] = millis();
  event(server.client().remoteIP().toString() + " logged in");
}
static void reject(const String &why) { event("Rejected: " + why); }

static const char *CSS =
  "<meta name=viewport content='width=device-width,initial-scale=1'>"
  "<style>body{font-family:sans-serif;max-width:420px;margin:30px auto;padding:0 16px}"
  "button,input[type=submit],.btn{display:inline-block;padding:12px 20px;font-size:16px;"
  "background:#1565c0;color:#fff;border:0;border-radius:6px;text-decoration:none;cursor:pointer}"
  "input[type=text],input[type=email]{width:100%;padding:10px;font-size:16px;margin:6px 0 12px}"
  ".terms{font-size:13px;color:#555}"
  ".cb{display:inline-block;width:18px;height:18px;border:2px solid #555;border-radius:3px;"
  "vertical-align:middle;margin-right:6px}.cb.on{background:#1565c0}</style>";

static String title() { return String("Free WiFi &middot; ") + MODES[mode].name; }

static void sendHtml(const String &html, int code = 200) {
  server.sendHeader("Cache-Control", "no-store");
  server.send(code, "text/html", html);
}

static void page(const String &t, const String &body, const String &head = "") {
  sendHtml("<!DOCTYPE html><html><head><title>" + t + "</title>" + CSS + head +
           "</head><body><h2>" + t + "</h2>" + body + "</body></html>");
}

static void redirect(const String &to) {
  server.sendHeader("Location", to);
  server.sendHeader("Cache-Control", "no-store");
  server.send(302, "text/plain", "");
}

static void onlinePage() {
  page("You're online", "<p>Login complete. Enjoy the (pretend) internet.</p>");
}

#include <map>
static std::map<uint32_t, std::pair<String, String>> sessions;  // per client: cookie id, CSRF token
static uint32_t delayStart[256];  // per last IP octet, when the wait began

static void loginPage() {
  String t = title();
  switch (mode) {
    case 0:
      page(t, "<form method=post action=/login><button type=submit>Connect</button></form>");
      break;
    case 1:
      page(t, "<form method=post action=/login onsubmit=\"if(!document.getElementById('agree').checked)"
              "{alert('Please accept the terms');return false}\">"
              "<p class=terms><input type=checkbox id=agree name=agree value=1> "
              "I accept the terms and conditions</p>"
              "<input type=submit value=Accept></form>");
      break;
    case 2:
      page(t, "<form method=post action=/login>"
              "<label>Email<input type=email name=email required></label>"
              "<p class=terms><label><input type=checkbox name=agree value=1 required> "
              "I agree to the acceptable use policy</label></p>"
              "<button type=submit>Continue</button></form>");
      break;
    case 3:
      page(t, "<p>Welcome to our hotspot.</p><a class=btn id=go>Get Online</a>"
              "<script>document.getElementById('go').addEventListener('click',function(){"
              "fetch('/login',{method:'POST',body:'js=1',headers:{'Content-Type':"
              "'application/x-www-form-urlencoded'}}).then(function(){location.href='/online'})})"
              "</script>");
      break;
    case 4:
      page(t, "<form method=post action=/login>"
              "<label>Voucher code<input type=text name=code></label>"
              "<button type=submit>Redeem</button></form>"
              + String(server.hasArg("bad") ? "<p style=color:red>Invalid code</p>" : ""));
      break;
    case 5:
      page(t, "<form method=post action=/step2><p class=terms><label>"
              "<input type=checkbox name=agree value=1 required> I accept the terms</label></p>"
              "<button type=submit>Next</button></form>");
      break;
    case 6:
      page(t, "<p>Tap below to connect.</p><a class=btn href=/login?go=1>Connect now</a>");
      break;
    case 7:
      page(t, "<p>Please sign in below.</p>"
              "<iframe src=/frame style='width:100%;height:220px;border:1px solid #ccc'></iframe>");
      break;
    case 8:
      delayStart[clientIp() >> 24] = millis();
      page(t, "<p id=msg>Your free session will be ready in <b id=n>6</b> seconds&hellip;</p>"
              "<form method=post action=/login id=f style=display:none>"
              "<button type=submit>Connect</button></form>"
              "<script>var n=6,i=setInterval(function(){n--;document.getElementById('n').textContent=n;"
              "if(n<=0){clearInterval(i);document.getElementById('msg').textContent='Ready!';"
              "document.getElementById('f').style.display='block'}},1000)</script>");
      break;
    case 9:
      page(t, "<div id=app>Loading&hellip;</div>"
              "<script>setTimeout(function(){var a=document.getElementById('app');"
              "a.innerHTML=\"<p class=terms><span class=cb id=cb role=checkbox aria-checked=false></span>"
              "I agree to the terms of service</p><div class=btn id=go>Continue</div>\";"
              "var cb=document.getElementById('cb');cb.parentNode.onclick=function(){"
              "var on=cb.getAttribute('aria-checked')!='true';cb.setAttribute('aria-checked',on);"
              "cb.className=on?'cb on':'cb'};"
              "document.getElementById('go').onclick=function(){"
              "if(cb.getAttribute('aria-checked')!='true'){alert('Please agree first');return}"
              "fetch('/login',{method:'POST',headers:{'Content-Type':'application/json'},"
              "body:JSON.stringify({agree:true})}).then(function(r){if(r.ok)location.href='/online'})}"
              "},1500)</script>");
      break;
    case 10: {
      // One session per client, kept until the mode changes, like a real portal.
      auto &ss = sessions[clientIp()];
      if (!ss.first.length()) ss = {String(esp_random(), HEX), String(esp_random(), HEX)};
      const String &csrfToken = ss.second;
      server.sendHeader("Set-Cookie", "sid=" + ss.first + "; Path=/");
      page(t, "<form method=post action=/login>"
              "<input type=hidden name=csrf value=" + csrfToken + ">"
              "<p class=terms><label><input type=checkbox name=agree value=1> "
              "I accept the terms</label></p>"
              "<button type=submit>Log in</button></form>");
      break;
    }
    case 11:
      page(t, "<form method=post action=/login>"
              "<p><label><input type=radio name=plan value=paid checked> 24 hours &ndash; $9.99</label></p>"
              "<p><label><input type=radio name=plan value=free> 30 minutes &ndash; Free</label></p>"
              "<button type=submit>Continue</button></form>");
      break;
    case 12:
      // Landing page that bounces by script, so a plain HTTP client never reaches the form.
      sendHtml("<!DOCTYPE html><html><head>" + String(CSS) + "</head><body><p>Redirecting&hellip;</p>"
               "<script>setTimeout(function(){location.replace('/splash?ref='+Date.now())},800)"
               "</script></body></html>");
      break;
    case 13:
      page(t, "<wifi-login></wifi-login>"
              "<script>customElements.define('wifi-login',class extends HTMLElement{connectedCallback(){"
              "var r=this.attachShadow({mode:'open'});"
              "r.innerHTML=\"<style>button{padding:12px 20px;font-size:16px;background:#1565c0;"
              "color:#fff;border:0;border-radius:6px}</style><form method=post action=/login>"
              "<label><input type=checkbox name=agree value=1 required> I accept the terms</label>"
              "<p><button type=submit>Connect</button></p></form>\";"
              "r.querySelector('form').onsubmit=function(e){e.preventDefault();"
              "if(!r.querySelector('input').checked){alert('Accept the terms');return}"
              "var f=document.createElement('form');f.method='post';f.action='/login';"
              "f.innerHTML='<input type=hidden name=agree value=1>';document.body.appendChild(f);f.submit()}"
              "}})</script>");
      break;
    case 19: {
      String terms;
      for (int i = 1; i <= 25; i++)
        terms += "<p>" + String(i) + ". You agree to use this service lawfully and not to hog the bandwidth.</p>";
      page(t, "<p>Please read the terms of use:</p>"
              "<div id=t style='height:160px;overflow:auto;border:1px solid #ccc;padding:6px'>" + terms + "</div>"
              "<form method=post action=/login><input type=hidden name=scrolled id=s value=0>"
              "<p><button type=submit id=b disabled>Accept and connect</button></p></form>"
              "<script>var t=document.getElementById('t'),b=document.getElementById('b');"
              "t.onscroll=function(){if(t.scrollTop+t.clientHeight>=t.scrollHeight-4){b.disabled=false;"
              "document.getElementById('s').value='1'}}</script>");
      break;
    }
    case 20:
      page(t, "<form method=post action=/login id=f><button type=submit>Connect</button></form>"
              "<div id=cc style='position:fixed;inset:0;background:rgba(0,0,0,.7);display:flex;align-items:flex-end'>"
              "<div style='background:#fff;padding:16px;width:100%'><b>We value your privacy</b>"
              "<p class=terms>We use cookies to improve your experience.</p>"
              "<button type=button id=ca>Accept all</button> <a href=# id=cr>Reject</a></div></div>"
              "<script>function done(v){document.cookie='consent='+v+'; path=/';"
              "document.getElementById('cc').remove()}"
              "document.getElementById('ca').onclick=function(){done('all')};"
              "document.getElementById('cr').onclick=function(e){e.preventDefault();done('none')};"
              "document.getElementById('f').onsubmit=function(e){if(document.cookie.indexOf('consent=')<0)"
              "{e.preventDefault();alert('Please choose your cookie preferences first')}}</script>");
      break;
    case 21:
      page(t, "<p>You must accept the terms to continue.</p>"
              "<p><button type=button id=open>Read the terms</button></p>"
              "<form method=post action=/login><input type=hidden name=agree id=a value=0>"
              "<p><button type=submit id=go disabled>Connect</button></p></form>"
              "<dialog id=dlg><p>Terms of use: be kind, no illegal stuff.</p>"
              "<button id=yes>I agree</button> <button id=no>Close</button></dialog>"
              "<script>var d=document.getElementById('dlg');"
              "document.getElementById('open').onclick=function(){d.showModal()};"
              "document.getElementById('no').onclick=function(){d.close()};"
              "document.getElementById('yes').onclick=function(){document.getElementById('a').value='1';"
              "document.getElementById('go').disabled=false;d.close()}</script>");
      break;
    case 22:
      sendHtml("<!DOCTYPE html><html lang=ko><head><meta charset=utf-8><title>ë¬´ë£Œ ì™€ì´íŒŒì´</title>" + String(CSS) +
               "</head><body><h2>ë¬´ë£Œ ì™€ì´íŒŒì´ì— ì˜¤ì‹  ê²ƒì„ í™˜ì˜í•©ë‹ˆë‹¤</h2>"
               "<form method=post action=/login><p class=terms><label><input type=checkbox name=agree value=1> "
               "ì´ìš©ì•½ê´€ ë° ê°œì¸ì •ë³´ ì²˜ë¦¬ë°©ì¹¨ì— ë™ì˜í•©ë‹ˆë‹¤</label></p>"
               "<button type=submit>ì¸í„°ë„· ì—°ê²°í•˜ê¸°</button></form></body></html>");
      break;
    case 23:
      sendHtml("<!DOCTYPE html><html lang=zh-Hant><head><meta charset=utf-8><title>å…è²» Wi-Fi</title>" + String(CSS) +
               "</head><body><h2>æ­¡è¿Žä½¿ç”¨å…è²» Wi-Fi</h2>"
               "<form method=post action=/login><p class=terms><label><input type=checkbox name=agree value=1> "
               "æˆ‘å·²é–±è®€ä¸¦åŒæ„ä½¿ç”¨æ¢æ¬¾</label></p>"
               "<button type=submit>é–‹å§‹ä¸Šç¶²</button></form></body></html>");
      break;
    case 24:
      page(t, "<form method=post action=/login id=f><input type=hidden name=go value=1></form>"
              "<img id=go width=140 height=140 style=cursor:pointer src=\"data:image/svg+xml,"
              "%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 100'%3E%3Ccircle cx='50' cy='50' r='48' "
              "fill='%231565c0'/%3E%3Cpath d='M40 28 L66 50 L40 72' stroke='white' stroke-width='9' fill='none'/%3E%3C/svg%3E\">"
              "<script>document.getElementById('go').onclick=function(){document.getElementById('f').submit()}</script>");
      break;
    case 25:
      page(t, "<p>Sign in to get online:</p>"
              "<p><a class=btn href=/social?p=facebook style='background:#1877f2;display:block;text-align:center'>"
              "Continue with Facebook</a></p>"
              "<p><a class=btn href=/social?p=google style='background:#db4437;display:block;text-align:center'>"
              "Continue with Google</a></p>"
              "<p style='margin-top:60px;font-size:11px;text-align:center'>"
              "<a href=/login?guest=1 style=color:#999>Connect without an account</a></p>");
      break;
    case 26: case 27:
      page(t, "<form method=post action=/login><button type=submit>Connect</button></form>");
      break;
    case 28:
      page(t, "<form method=post action=/login><p>To prevent abuse, please answer: <b>what is 3 + 4?</b></p>"
              "<input type=text name=answer><button type=submit>Connect</button></form>");
      break;
    case 29:
      delayStart[clientIp() >> 24] = millis();
      page(t, "<div id=app><p>Loading&hellip;</p></div>"
              "<script>setTimeout(function(){document.getElementById('app').innerHTML="
              "\"<form method=post action=/login><button type=submit>Connect</button></form>\"},12000)</script>");
      break;
    case 30:
      page(t, "<form method=post action=/buy><button type=submit style='width:100%;font-size:20px;padding:18px'>"
              "Buy 24-hour pass &ndash; $4.99</button></form>"
              "<p style=text-align:center><a href=/logout>Disconnect</a></p>"
              "<form method=post action=/login><input type=hidden name=plan value=free>"
              "<p style=text-align:center><button type=submit style='background:none;color:#1565c0;"
              "border:1px solid #1565c0;font-size:13px;padding:6px 10px'>Use free WiFi (30 min)</button></p></form>");
      break;
  }
}

static void handleLogin() {
  String ip = server.client().remoteIP().toString();
  switch (mode) {
    case 1: case 2: case 5: case 13:
      if (server.arg("agree") != "1") { reject("terms not ticked"); loginPage(); return; }
      if (mode == 2 && server.arg("email").indexOf('@') < 0) { reject("no email"); loginPage(); return; }
      break;
    case 4:
      if (server.arg("code") != "1234") { reject("bad voucher"); redirect("/portal?bad=1"); return; }
      break;
    case 6:
      grant();
      sendHtml(String("<html><head>") + CSS + "<meta http-equiv=refresh content='2;url=/online'></head>"
               "<body><p>Connecting&hellip;</p></body></html>");
      return;
    case 8:
      if (millis() - delayStart[clientIp() >> 24] < 5500) { reject("clicked too early"); loginPage(); return; }
      break;
    case 9:
      if (server.arg("plain").indexOf("\"agree\":true") < 0) { reject("not agreed"); server.send(400); return; }
      grant();
      server.send(200, "application/json", "{\"ok\":true}");
      return;
    case 10: {
      auto &ss = sessions[clientIp()];
      const String &sessionId = ss.first, &csrfToken = ss.second;
      if (!sessionId.length() || server.header("Cookie").indexOf("sid=" + sessionId) < 0) { reject("no session cookie"); redirect("/portal"); return; }
      if (server.arg("csrf") != csrfToken) { reject("bad CSRF token"); redirect("/portal"); return; }
      if (server.arg("agree") != "1") { reject("terms not ticked"); redirect("/portal"); return; }
      break;
    }
    case 11:
      if (server.arg("plan") != "free") {
        reject("chose paid plan");
        page("Payment required", "<p>Please enter card details.</p>"
             "<p><input type=text placeholder='Card number'></p><button>Pay $9.99</button>"
             "<p><a href=/portal>Back</a></p>");
        return;
      }
      break;
    case 12:
      if (server.arg("agree") != "1") { reject("terms not ticked"); redirect("/portal"); return; }
      grant();
      page("Activating&hellip;", "<p>Please wait while we activate your session.</p>",
           "<meta http-equiv=refresh content='3;url=/online'>");
      return;
    case 19:
      if (server.arg("scrolled") != "1") { reject("terms not scrolled"); redirect("/portal"); return; }
      break;
    case 20:
      if (server.header("Cookie").indexOf("consent=") < 0) { reject("cookie banner not answered"); redirect("/portal"); return; }
      break;
    case 21: case 22: case 23:
      if (server.arg("agree") != "1") { reject("terms not agreed"); redirect("/portal"); return; }
      break;
    case 25:
      if (server.arg("guest") != "1") { reject("not the guest link"); redirect("/portal"); return; }
      break;
    case 28:
      if (server.arg("answer").toInt() != 7) { reject("wrong captcha answer '" + server.arg("answer") + "'"); redirect("/portal"); return; }
      break;
    case 29:
      if (millis() - delayStart[clientIp() >> 24] < 11000) { reject("clicked too early"); redirect("/portal"); return; }
      break;
    case 30:
      if (server.arg("plan") != "free") { reject("not the free option"); redirect("/portal"); return; }
      break;
  }
  grant();
  if (mode == 3) { server.send(200, "text/plain", "ok"); return; }
  redirect("/online");
}

static void handleStep2() {
  if (server.arg("agree") != "1") { reject("terms not ticked"); loginPage(); return; }
  page(title(), "<p>Thanks! One more step.</p><form method=post action=/login>"
                "<input type=hidden name=agree value=1><button type=submit>Start browsing</button></form>");
}

static void handleFrame() {
  sendHtml(String("<!DOCTYPE html><html><head>") + CSS + "</head><body>"
           "<form method=post action=/login target=_top>"
           "<p class=terms><label><input type=checkbox name=agree value=1 required> "
           "I accept the terms</label></p><button type=submit>Sign in</button></form></body></html>");
}

static void handleSplash() {
  page(title(), "<p>Welcome! Free WiFi is provided by Example Cafe.</p>"
                "<a class=btn href=/splash2>Continue to login</a>");
}

static void handleSplash2() {
  page(title(), "<form method=post action=/login><p class=terms><label>"
                "<input type=checkbox name=agree value=1> I accept the terms</label></p>"
                "<button type=submit>Connect</button></form>");
}

// ---------- control ----------

static void applyMode(int m, bool save = true) {
  mode = ((m % NMODES) + NMODES) % NMODES;
  if (save) prefs.putInt("mode", mode);
  loggedIn.clear();
  sessions.clear();
  WiFi.softAPdisconnect(true);
  WiFi.softAPConfig(AP_IP, AP_IP, IPAddress(255, 255, 255, 0));
  WiFi.softAP(ssidFor(mode).c_str());
  Serial.printf("[portal] mode %d (%s)\n", mode, MODES[mode].desc);
  event("Mode " + String(mode) + " started");
}

static void logoutAll() {
  loggedIn.clear();
  event("Everyone logged out");
}

static void handleAdmin() {
  if (server.hasArg("reset")) logoutAll();
  if (server.hasArg("mode")) {
    int m = server.arg("mode").toInt();
    page("Switching", "<p>Switching to mode " + String(m) + ". The WiFi will restart; reconnect to "
         + ssidFor(constrain(m, 0, NMODES - 1)) + ".</p>");
    delay(300);
    applyMode(m);
    return;
  }
  String b = "<p>Mode " + String(mode) + ": " + MODES[mode].desc + "<br>Logged-in clients: "
             + String(loggedIn.size()) + "</p><ul>";
  for (int i = 0; i < NMODES; i++)
    b += "<li><a href='/admin?mode=" + String(i) + "'>" + i + " " + MODES[i].name + "</a> &ndash; "
         + MODES[i].desc + "</li>";
  b += "</ul><p><a class=btn href='/admin?reset=1'>Log everyone out</a></p>";
  page("Portal test admin", b);
}

static void handleAny();

// ---------- replays of captured portals ----------

static void sendFile(const char *path) {
  File f = LittleFS.open(path, "r");
  if (!f) { server.send(500, "text/plain", String("missing ") + path + " (run pio run -t uploadfs)"); return; }
  server.sendHeader("Cache-Control", "no-store");
  server.streamFile(f, "text/html");
  f.close();
}

// Each mode has its own host name (the DNS answers every name with the ESP32), so the app's
// per-portal memory never carries over from one mode to another.
static String portalHost() { return "m" + String(mode) + ".portal.test"; }

static String replayStart() {
  String h = "http://" + portalHost();
  switch (mode) {
    case 14: return h + "/aruba/login?capture=x";
    case 15: return h + "/coova/coova.html?loginurl=http%3a%2f%2f" + portalHost() + "%2fwp%2f%3fres%3dnotyet%26uamip%3d192.168.4.1%26challenge%3d561249ec%26userurl%3dhttp%253a%252f%252fconnectivitycheck.gstatic.com%252fgenerate_204";
    case 16: return h + "/guest/s/8j8cs9dl/?ap=00:00:00:00:00:00&ec=x";
    case 17: return h + "/index";
    case 18: return h + "/kiwi/";
  }
  return h + "/portal";
}

static void setupReplays() {
  // Aruba
  server.on("/aruba/login", HTTP_GET, [] { sendFile("/aruba/login.html"); });
  server.on("/aruba/login", HTTP_POST, [] {
    reject("Aruba sign-in: no such account");
    redirect("/aruba/login?error=1");
  });
  server.on("/aruba/register", HTTP_GET, [] { sendFile("/aruba/register.html"); });
  server.on("/aruba/register", HTTP_POST, [] {
    if (server.arg("username").indexOf('@') < 0) { reject("Aruba: no email"); redirect("/aruba/register"); return; }
    if (server.arg("accept_terms") != "true" && server.arg("accept_terms") != "on") { reject("Aruba: terms"); redirect("/aruba/register"); return; }
    grant();
    redirect("/online");
  });
  server.on("/aruba/terms", [] { page("Terms", "<p>Be nice.</p><a href=/aruba/login>Back</a>"); });
  // Coova: holding page, then a stand-in for login.wifiportal.net.nz (that page was never captured).
  server.on("/coova/coova.html", [] { sendFile("/coova/coova.html"); });
  server.on("/prelogin", [] { redirect("/wp/?res=notyet"); });
  server.on("/wp/", HTTP_GET, [] {
    page("WiFi Portal", "<p>Welcome to free WiFi.</p><form method=post action=/wp/><label>"
         "<input type=checkbox name=terms value=1 required> I agree to the terms</label><p>"
         "<button type=submit>Connect</button></p></form>");
  });
  server.on("/wp/", HTTP_POST, [] {
    if (server.arg("terms") != "1") { reject("Coova: terms"); redirect("/wp/?res=notyet"); return; }
    grant();
    redirect("/online");
  });
  // UniFi
  server.on("/guest/s/8j8cs9dl/", [] { sendFile("/unifi/index.html"); });
  server.on("/guest/s/8j8cs9dl/login", HTTP_POST, [] {
    if (server.arg("plain").indexOf("\"tos\":true") < 0) { reject("UniFi: tos"); server.send(400); return; }
    grant();
    server.send(200, "application/json", "{\"meta\":{\"rc\":\"ok\"},\"data\":{\"redirect\":\"/online\"}}");
  });
  // Tomizone
  server.on("/index", [] { sendFile("/tomizone/index.html"); });
  server.on("/api/v1/session", HTTP_POST, [] { grant(); server.send(200, "application/json", "{\"ok\":true}"); });
  server.on("/success", [] { clientOk() ? page("You're online", "<p>Enjoy 1GB free today.</p>") : handleAny(); });
  // KiwiWiFi
  server.on("/kiwi/", HTTP_GET, [] {
    page("Kiwi WiFi", "<p>Free WiFi at the mall.</p><form method=post action=/kiwi/>"
         "<button type=submit>Accept &amp; connect</button></form>");
  });
  server.on("/kiwi/", HTTP_POST, [] { grant(); redirect("/online"); });
}

// Anything else: probes and arbitrary URLs.
static void handleAny() {
  String uri = server.uri();
  if (clientOk() && mode == 26 && millis() - loginAt[clientIp()] < 15000) {
    // Provision mode: logged in, but the network isn't open yet.
    redirect("http://192.168.4.1/activating");
    return;
  }
  if (clientOk()) {
    if (uri.endsWith("generate_204") || uri.endsWith("gen_204")) { server.send(204); return; }
    if (uri.indexOf("hotspot-detect") >= 0) {
      server.send(200, "text/html", "<HTML><HEAD><TITLE>Success</TITLE></HEAD><BODY>Success</BODY></HTML>");
      return;
    }
    if (uri.indexOf("connecttest.txt") >= 0) { server.send(200, "text/plain", "Microsoft Connect Test"); return; }
    if (uri.indexOf("ncsi.txt") >= 0) { server.send(200, "text/plain", "Microsoft NCSI"); return; }
    onlinePage();
    return;
  }
  if (mode == 18) {
    // Like the KiwiWiFi capture: the redirect says gzip but the body is plain text.
    server.sendHeader("Location", replayStart());
    server.sendHeader("Content-Encoding", "gzip");
    server.send(302, "text/html", "<html><body>Moved</body></html>");
    return;
  }
  redirect(replayStart());
}

static void serialCommands() {
  static String line;
  while (Serial.available()) {
    char c = Serial.read();
    if (c != '\n' && c != '\r') { line += c; continue; }
    line.trim();
    if (line.startsWith("mode ")) applyMode(line.substring(5).toInt());
    else if (line == "reset") logoutAll();
    else if (line == "status")
      Serial.printf("[portal] mode %d %s, %u stations, %u logged in\n", mode, ssidFor(mode).c_str(),
                    WiFi.softAPgetStationNum(), (unsigned)loggedIn.size());
    else if (line.length()) {
      Serial.println("commands: mode <n> | reset | status");
      for (int i = 0; i < NMODES; i++) Serial.printf("  %d %s - %s\n", i, MODES[i].name, MODES[i].desc);
    }
    line = "";
  }
}

static void bootButton() {
  static uint32_t downAt = 0;
  static bool held = false;
  bool down = digitalRead(PIN_BOOT) == LOW;
  if (down && !downAt) { downAt = millis(); held = false; }
  if (down && downAt && !held && millis() - downAt > 1500) { held = true; logoutAll(); }
  if (!down && downAt) {
    if (!held && millis() - downAt > 40) applyMode(mode + 1);
    downAt = 0;
  }
}

void setup() {
  Serial.begin(115200);
  pinMode(PIN_BOOT, INPUT_PULLUP);
  setupScreen();
  if (!LittleFS.begin(true)) Serial.println("[portal] LittleFS mount failed");
  prefs.begin("portal", false);
  WiFi.mode(WIFI_AP);
  WiFi.onEvent([](WiFiEvent_t e, WiFiEventInfo_t) {
    if (e == ARDUINO_EVENT_WIFI_AP_STACONNECTED) event("Phone joined");
    if (e == ARDUINO_EVENT_WIFI_AP_STADISCONNECTED) event("Phone left");
  });
  applyMode(prefs.getInt("mode", 0), false);

  dns.setErrorReplyCode(DNSReplyCode::NoError);
  dns.start(53, "*", AP_IP);

  const char *hdrs[] = {"Cookie"};
  server.collectHeaders(hdrs, 1);
  server.on("/portal", loginPage);
  server.on("/login", handleLogin);
  server.on("/step2", handleStep2);
  server.on("/frame", handleFrame);
  server.on("/splash", handleSplash);
  server.on("/splash2", handleSplash2);
  server.on("/online", [] { clientOk() ? onlinePage() : handleAny(); });
  server.on("/admin", handleAdmin);
  server.on("/activating", [] {
    page("Activating", "<p>Your session is being activated. This can take up to a minute.</p>",
         "<meta http-equiv=refresh content='5'>");
  });
  server.on("/social", [] {
    page(server.arg("p") == "google" ? "Sign in with Google" : "Log in to Facebook",
         "<form method=post action=/social-login><input type=text name=email placeholder='Email or phone'>"
         "<input type=password name=pass placeholder=Password style='width:100%;padding:10px;margin:6px 0 12px'>"
         "<button type=submit>Log in</button></form>");
  });
  server.on("/social-login", [] { reject("tried a social login"); redirect("/portal"); });
  server.on("/buy", [] {
    reject("pressed Buy");
    page("Payment", "<p>Enter your card details to buy a pass.</p><input type=text placeholder='Card number'>"
         "<button>Pay $4.99</button><p><a href=/portal>Back</a></p>");
  });
  server.on("/logout", [] { reject("pressed Disconnect"); page("Disconnected", "<p>You have been disconnected.</p>"); });
  setupReplays();
  server.onNotFound(handleAny);
  server.begin();
  Serial.println("[portal] ready; type 'help' for commands");
}

void loop() {
  dns.processNextRequest();
  server.handleClient();
  serialCommands();
  bootButton();
  static uint32_t lastDraw = 0;
  // Redraw on change, and every few seconds so the joined count stays fresh.
  if (screenDirty || millis() - lastDraw > 5000) {
    if (screenDirty || true) drawScreen();
    lastDraw = millis();
  }
}

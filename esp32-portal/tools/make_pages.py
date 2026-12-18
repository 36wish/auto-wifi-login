"""Build the replay portal pages for the ESP32 from the captures in captive-portal-pages/.

The captures are DOM snapshots of single-page apps, so their scripts and styles
live on servers the ESP32 can't reach. This keeps each page's markup, removes
every script and external stylesheet, and adds a small script that behaves like
the real portal did (what enables the button, what is sent, where it goes).

Run from esp32-portal/:  python tools/make_pages.py   then   pio run -t uploadfs
"""
import os
import re

HERE = os.path.dirname(os.path.abspath(__file__))
CAPS = os.path.join(HERE, "..", "..", "captive-portal-pages")
OUT = os.path.join(HERE, "..", "data")


def read(name):
    with open(os.path.join(CAPS, name, "page-1.html"), encoding="utf8", errors="replace") as f:
        return f.read()


def strip(html):
    html = re.sub(r"^<!--.*?-->\s*", "", html, flags=re.S)  # capture URL comment
    html = re.sub(r"<script\b.*?</script>", "", html, flags=re.S | re.I)
    html = re.sub(r"<link\b[^>]*>", "", html, flags=re.I)
    return html


def add_script(html, js):
    tag = "<script>" + js + "</script>"
    i = html.lower().rfind("</body>")
    return html[:i] + tag + html[i:] if i >= 0 else html + tag


def scrub(html):
    """Blank out device addresses and session tokens from the capture."""
    html = re.sub(r"\b([0-9A-Fa-f]{2})([:-])(?:[0-9A-Fa-f]{2}\2){4}[0-9A-Fa-f]{2}\b",
                  lambda m: m.group(2).join(["00"] * 6), html)
    html = re.sub(r'(name="(?:csrf_token|capture)"[^>]*value=")[^"]*"', r'\1x"', html)
    html = re.sub(r'(value=")[^"]*("[^>]*name="(?:csrf_token|capture)")', r'\1x\2', html)
    return html


def save(path, html):
    html = scrub(html)
    p = os.path.join(OUT, path.lstrip("/"))
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, "w", encoding="utf8", newline="\n") as f:
        f.write(html)
    print(f"{path}: {len(html)} bytes")


# ---- Aruba Central cloud guest (Botany Town Centre) ----
ARUBA_BASE = "/portal/scope.cust-4f42bc21bf4e4f258ff21df66d54254e/Captive%20Portal/"
aruba = strip(read("20261216-153853_ap1.cloudguest.central.arubanetworks.com"))
# Absolute portal links -> short local ones (LittleFS names can't hold the long path).
aruba = re.sub(r'href="' + re.escape(ARUBA_BASE) + r'(\w+)\?[^"]*"', r'href="/aruba/\1"', aruba)
aruba = aruba.replace('action="login"', 'action="/aruba/login"')
# The real Svelte app enables "Sign in" once both fields are filled and terms are ticked.
aruba_login = add_script(aruba, """
var f=document.forms.login_form,b=document.getElementById('login_action');
function upd(){b.disabled=!(f.username.value&&f.password.value&&f.accept_terms.checked)}
f.addEventListener('input',upd);f.addEventListener('change',upd);upd();
""")
save("/aruba/login.html", aruba_login)
# Register page: not captured. Built from the login page and the steps recorded there:
# email_input (name username), accept_terms_input, then submit register_form.
m = re.search(r"<form name=\"login_form\".*?</form>", aruba, flags=re.S)
reg_form = (
    '<form name="register_form" method="POST" class="skin controls narrow" action="/aruba/register">'
    '<div class="form-group"><label for="email_input">Username</label>'
    '<input name="username" id="email_input" type="text" inputmode="email" class="form-control" '
    'required placeholder="Email"></div>'
    '<div class="form-group"><label><input name="accept_terms" type="checkbox" id="accept_terms_input" value="true"> '
    'I accept the <a href="/aruba/terms" class="terms-link">terms and conditions</a></label></div>'
    '<div class="form-group"><button class="btn btn-lg btn-primary btn-block" type="submit" '
    'id="register_submit" disabled>Register</button></div>'
    '<div class="form-group"><a class="btn btn-lg btn-block" href="/aruba/login">Back</a></div></form>'
)
aruba_reg = aruba[: m.start()] + reg_form + aruba[m.end():]
aruba_reg = re.sub(r"<hr class=\"skin\">.*?</a></div>", "", aruba_reg, count=1, flags=re.S)
aruba_reg = add_script(aruba_reg, """
var f=document.forms.register_form,b=document.getElementById('register_submit');
function upd(){b.disabled=!(/@/.test(f.username.value)&&f.accept_terms.checked)}
f.addEventListener('input',upd);f.addEventListener('change',upd);upd();
""")
save("/aruba/register.html", aruba_reg)

# ---- Coova Chilli holding page (10.10.0.1) ----
coova = read("20261216-161857_10.10.0.1")
coova = re.sub(r"^<!--.*?-->\s*", "", coova, flags=re.S)
save("/coova/coova.html", coova)  # kept as is: its own script does the redirect

# ---- UniFi guest portal (Marina Medical) ----
unifi = strip(read("20261218-133251_unifi.purelogic.co.nz"))
unifi = add_script(unifi, """
var tos=document.querySelector('input[name=tos]');
var btns=[].slice.call(document.querySelectorAll('button'));
var login=btns.filter(function(b){return b.textContent.trim()=='Login'})[0];
var err=document.querySelector('.css-q46h77');
tos.addEventListener('change',function(){login.disabled=!tos.checked});
login.addEventListener('click',function(){
  if(!tos.checked)return;login.disabled=true;
  fetch('/guest/s/8j8cs9dl/login',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({by:'tos',tos:true})}).then(function(r){return r.json()}).then(function(j){
      if(j.meta&&j.meta.rc=='ok')location.href=j.data.redirect;else{err.textContent='Login failed';login.disabled=false}})
});
""")
save("/unifi/index.html", unifi)

# ---- Tomizone (Auckland WiFi, Auckland Libraries) ----
tomi = strip(read("20261218-151043_portal.tomizone.com"))
tomi = add_script(tomi, """
document.getElementById('get-online').addEventListener('click',function(e){
  e.preventDefault();
  fetch('/api/v1/session',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({plan:'free-1gb'})}).then(function(r){if(r.ok)location.href='/success'})
});
""")
save("/tomizone/index.html", tomi)
print("done")

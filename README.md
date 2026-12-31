# WiFi Autologin (Android)

Gets you through WiFi login pages ("captive portals") at hotels, airports, cafes and campuses
without touching the screen, and works out new networks on its own.

![Home, Networks, Details and Settings in light mode, and Home in dark mode](docs/screenshots.png)

## The app

Four pages behind a bottom navigation bar, in a Material 3 style with light and dark themes:

- **Home:** whether auto sign-in is on, the current network, Check now and Open login page,
  open setup steps, counts, and recent activity.
- **Networks:** networks it has learned, and login pages it couldn't get through, with export as zip.
- **Details:** what login forms may ask for. The Email section has a Fixed email / Random email picker:
  Fixed uses one address you type, Random makes up addresses on your own domain. Saved as you type.
- **Settings:** Notifications opens Android's notification settings for the app, where each kind (Watching WiFi,
  Signing in, Signed in, Needs you to finish signing in) can be turned off. The Setup section checks whether the app
  may run in the background, whether WiFi names can be shown (precise location and the Location switch), and on
  Samsung phones whether Developer options > Live notifications for all apps is on, with a tick or a warning for each.
  Then the activity log and version.

Longer explanations live on a separate How it works page, opened from the help button or a Learn more link.

## How it works

1. **Watch.** A small foreground service listens for WiFi network changes (no polling, so no battery
   drain while idle). A network counts as "behind a login page" when Android flags it
   `NET_CAPABILITY_CAPTIVE_PORTAL`, or when it stays unvalidated and the app's own probe
   (`generate_204` on Google, Apple and Microsoft check servers) gets a redirect or an HTML page back.
2. **Solve.** The portal is loaded in a hidden WebView bound to that WiFi network
   (`bindProcessToNetwork`), even when mobile data is the default. After each page load
   `assets/solver.js` reads the page and does one round of work:
   - fills name / email / phone / room number / surname / postcode / company from your saved details,
     recognised from labels, placeholders, names and autocomplete hints in about 15 languages;
   - ticks "I agree to the terms" boxes (always; this is built in) and never ticks newsletter or marketing boxes;
   - picks the free option when a page offers free vs paid;
   - scores every button or link (Connect, Accept, Continue, Log in, Get online, 连接, Conectar, Verbinden, ...)
     and presses the best one, steering away from Buy, Premium, Decline, social logins, SMS and Terms links;
   - submits the form if there is no button.
   It repeats on each new page and probes the network every few seconds until it is online.
   - **Redirect pages:** a "redirecting..." page (CoovaChilli's `coova.html?loginurl=...`, meta refresh)
     that hasn't moved on after a few seconds is followed by hand, to its `loginurl` or refresh target.
   - **Guest registration:** if a page asks for a password but has a Register / Sign up link, the solver
     follows it and completes the guest sign-up with the made-up email instead of stopping.
   - **Email from your own domain:** choose Random email and set only a domain (e.g. `mydomain.com`), and the app makes up
     the part before the @ for you, such as `hiltonhotels.k3x9qa@mydomain.com`. By default every
     connection gets a brand-new address; switch "New address every time I connect" off to keep one fixed
     address per network instead. The address also shows which network passed it on. Works best with a
     catch-all domain. With Fixed email chosen, the address in the Email box is used instead.
3. **Remember.** What worked is saved per portal host and replayed first next time.
4. **Hand over.** If a page needs a password, a voucher or SMS code, payment, or information it doesn't
   have, you get a "needs you" notification. Tapping it opens the page; whatever you tap and type there
   (except passwords) is recorded, so the next visit is automatic.

   Login pages and the online checks always go straight through the WiFi and the DNS server the hotspot
   handed out, whatever the phone's Private DNS setting (see below). Terms and privacy links are never
   opened; the app ticks the box instead, and goes back if it ever lands on a terms page.

5. **Keep the failures.** Every page it gets stuck on is saved on the phone (newest 30): the HTML of each
   page reached, what the solver saw and pressed each round, and why it stopped. If you then finish the
   login by hand, your steps are added as `manual-steps.json`. "Export saved pages (zip)" writes them all
   to one zip you can analyse or send back to improve `solver.js`. Nothing leaves the phone unless you export it.

The app also registers for the system's "Sign in to network" action, so on phones that offer a choice
you can pick it as the login handler.

### Private DNS and login pages

With Private DNS set to a provider name (Settings > Network > Private DNS), Android sends every name lookup to that provider. A WiFi with a login page blocks it, so pages fail with "name not resolved". Android's own login screen avoids this with a system-only copy of the network. Apps can't use that, so the app always loads login pages through `Net.java`: it asks the WiFi's own DNS servers itself, connects over the WiFi only, and hands each response to the WebView. If the WiFi's DNS doesn't answer a name, the app falls back to Android's normal lookup. Certificates are still checked normally. Because Android never shows an app what a POST sends, `assets/direct.js` turns form posts, `XMLHttpRequest` and `fetch` posts into requests the app can see, and the app sends the real POST.

## Status bar chip lab (switched off)

The lab below is commented out from 1.23 (`ChipLabActivity.java`, `ChipLabService.java`, and the lines marked
"Chip lab" in the manifest, `page_settings.xml`, `MainActivity.java`, `Notifier.java` and `ShotsTest.java`).
It found that the chip needs the app's own icon and, on Samsung, Developer options > Live notifications for all apps.


Samsung phones add their own rules on top of Android 16's Live Updates, so the "Logging in" chip often
doesn't show there. The Chip lab (when switched on: Settings, tap Version seven times) posted test notifications made in
different ways: a plain Live Update, Live Updates with Samsung's `ongoingActivityNoti` extras, a countdown,
`ProgressStyle`, a "now playing" media session (with or without silent audio), an ongoing call, and a control.
You run one, look at the status bar from the home screen, and mark what you saw; the lab records what Android
did with each (promotable, promoted, foreground service, grouping, channel importance) and copies everything as a
text report. The recipe that works can be made the one the real "Logging in" notification uses.
`docs/status-bar-chip.md` lists the Galaxy settings involved and what is known about One UI 8.5 and 9.
`tools/build-apk.sh` can still make a side-by-side test build that targets another API level
(`TARGET_SDK=36 APP_ID=com.captiveautologin.sdk36 APP_LABEL="..."`); it showed the target API makes no difference.

## Install the ready-made APK

1. Download the APK from the newest [release](https://github.com/36wish/auto-wifi-login/releases/latest),
   open it on the phone, and allow "install unknown apps" for your file manager or browser when asked.
2. Open **WiFi Autologin**, allow notifications, fill in the details you're happy to use on guest
   WiFi forms, and turn on **Watch WiFi and sign in automatically**.
3. Recommended: tap **Let it run in the background** and set the app to *Unrestricted*
   (Samsung, Xiaomi and Oppo phones are aggressive about stopping background apps).
4. Optional: **Allow showing WiFi names** (location permission). Sign-in works without it; it only
   labels networks by name.

Needs Android 8.0 or newer.

**Updates:** Settings > Check for updates asks GitHub for the newest release. If it's newer than the
installed version, the app downloads the APK, checks that it is WiFi Autologin with a higher version,
and hands it to Android's installer, which asks you to confirm. The first time, Android asks you to
allow WiFi Autologin to install apps. Android only installs it over the app if it is signed with the
same key, so releases must come from this repository's build.

## Signing key

The signing key is **not** in this repo. Keep `signing.keystore` somewhere safe (a password manager or
private cloud folder). Builds signed with it install as updates over each other; lose it and the app has
to be uninstalled before a build with a new key will install. To build, point the script at it:
`KEYSTORE=/path/to/signing.keystore bash tools/build-apk.sh` (default location: a
`wifi-autologin-signing/` folder next to this repo).

## Build it yourself

**Android Studio:** open this folder and press Run. (A Studio build is signed with your debug key,
so uninstall the APK version first.)

**Command line without Android Studio** (how the included APK was built, on Ubuntu 24.04):

```
sudo apt install aapt dalvik-exchange zipalign apksigner openjdk-17-jdk
bash tools/build-apk.sh        # -> /tmp/cpa-build/WiFiAutologin.apk
```

**Automatic builds (GitHub Actions):** every push to `main` runs the solver tests, then builds and signs
the APK, and publishes it as a GitHub Release tagged `v{version}-{code}` (for example `v1.27-128`), so
the app's Check for updates button can find it. Each build gets a higher version code (100 + the run
number), so it installs over the last one. Local builds use the next code in the same series. One-time setup in the repo's *Settings > Secrets and variables > Actions*:

- `SIGNING_KEYSTORE_BASE64`: the keystore as base64 (`base64 -w0 signing.keystore`)
- `SIGNING_KEYSTORE_PASSWORD`: the keystore password

**Solver tests** (runs `solver.js` against 62 sample portal pages in jsdom, then `direct-test.js` checks the form-post script):

```
cd tools/test-solver && npm install && npm test
```

**Network tests** (feeds badly formed hotspot replies through the app's own HTTP client: mislabelled
packing, missing status lines, wrong lengths, odd DNS replies, wrong page types). Run after a build:

```
bash tools/test-net/run.sh
```

## Previewing the screens

`tools/ui-preview/run.sh` renders every screen off-device with Robolectric (Maven needed) after a
build from `tools/build-apk.sh`, and writes PNGs to `tools/ui-preview/shots`. It catches layout
inflation errors and shows light and dark mode without a phone.

## Sending failed logins (off by default)

Settings > Send failed logins lets you send a cleaned copy of a login page the app couldn't get
through, so it can be fixed in a later version. Choose Ask me each time (tap a failed login under
Networks to see exactly what would be sent) or Send automatically. Until the reports service is
set up (`report_service_url` in `strings.xml` is empty) the row says Not available yet.

What's sent: the login page's address without its query part, the page's layout and wording with
scripts, styles and anything typed or filled in removed, what the app tried (typed text shown only as
its kind, like "email"), the app and Android version, and the date. Email, device and IP addresses,
phone numbers and long codes are blanked out on the phone (`ReportCleaner.java`) and again by the
service. Never sent: the network's name, the time, the phone model, cookies, screenshots, downloaded
files or your manual steps. Your internet address isn't stored with a report: to limit reports per
address the service keeps a salted hash of it, which can't be turned back into the address, for at
most a day (Vercel also keeps its own short request logs). Reports are kept up to 90 days, or until that login is fixed. Each sent
report has a code (Settings > Send failed logins > Sent reports); entering it on the service's
`/delete` page deletes the report straight away. There's no account and no email.

The service is in `service/`: a Vercel project with a Neon Postgres database. See `service/README.md`.

## Limits

- Portals that need an SMS code, a voucher, a room-plus-PIN you haven't entered, a paid plan or a
  social-media login can't be done automatically; you'll get the "needs you" notification.
- Pages that hide their form inside a frame from another site, or behind a CAPTCHA, need you too.
- It never clicks through HTTPS certificate warnings, which also protects you from fake hotspots.
- Login pages change; if a remembered recipe stops working, the app falls back to its normal
  guessing, and "Forget all networks" clears memory.
- The app always agrees to each network's terms for you; this can't be turned off.
- Android requires a notification while the app watches in the background. It sits in a minimised, silent channel, Watching WiFi, which you can turn off (Settings > Notifications) without stopping the app. A separate "Signing in" channel shows only while a login page is being worked on. On Android 16 and newer it also asks to appear as a Live Update, a small chip in the status bar whose text follows the sign-in (Opening, Filling in, Sending, Checking), and failure reports record whether Android promoted it. Samsung phones show the chip only with Developer options > Live notifications for all apps on; Settings > Setup shows whether it is, and tapping it opens Developer options. On a Galaxy S25 with One UI 9 the chip showed once the notification used the app's own icon (and after a reboot); see `docs/status-bar-chip.md` and the Chip lab in debug mode.

## Credits

App icon: "wifi" by Adrien Coquet from the [Noun Project](https://thenounproject.com/icon/wifi-2146863/).
Signed in icon: "thumb_up" from Google's Material Icons, Apache License 2.0.

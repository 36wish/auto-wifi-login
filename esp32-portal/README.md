# ESP32 test portal

Firmware for a NiceMCU-32S-DEV (ESP32, 2.8" ST7789 screen) that runs an open
WiFi network with a captive portal, for testing the app against many kinds of
login page. Each mode has its own network name, `PortalTest-<n>-<name>`.

- 0–6: common portal styles (button, terms box, email, JS link, voucher `1234`, two steps, meta refresh)
- 7–13: harder ones (iframe, delayed button, div button, CSRF token, paid/free plans, redirect chain, shadow DOM)
- 14–18: replays of real portals from `captive-portal-pages/` (Aruba, Coova, UniFi, Tomizone, KiwiWiFi)
- 19–30: invented failure cases (scroll-to-accept, cookie banner, modal terms, Korean, Chinese,
  image button, social login decoys, slow provisioning, session expiry, captcha, slow SPA, paid decoy)

The screen shows the mode, how many phones joined and logged in, and the last event.
BOOT button: next mode; hold 1.5 s to log everyone out. Serial (115200): `mode <n>`, `reset`, `status`.
From a joined phone: `http://192.168.4.1/admin`.

Build and flash (PlatformIO):

    python tools/make_pages.py      # only after changing the captures; output is in data/
    pio run -t uploadfs             # page files for modes 14–18
    pio run -t upload

Opening the serial port with DTR/RTS asserted resets the board and logs everyone out.

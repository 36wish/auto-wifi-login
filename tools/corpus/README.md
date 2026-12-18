# Running the solver over collections of saved hotspot pages

`run.js` runs `solver.js` on saved portal pages and prints one line per page: what it filled, what it
pressed, and what stopped it. Page scripts are not run, since the pages are someone else's files.

```
npm install --prefix /tmp/jsd jsdom
NODE_PATH=/tmp/jsd/node_modules node tools/corpus/run.js app/src/main/assets/solver.js page1.html page2.php ...
```

Collections used for 1.13 (18 Dec 2026), 49 pages:

- Vendor templates: nodogsplash and openNDS splash pages, CoovaChilli `coova.html` and `hotspotlogin.html`,
  Meraki `js-splash`, an OPNsense portal template (mixmint/opnsense-captive-portal-template).
- Copies of real hotspot and sign-in pages kept for WiFi security testing: kleo/evilportals,
  SgtFoose/Evil-Portals, ElectronicCats/flipper-zero-evil-portal. Most of these ask for an account
  password, so the right result there is to stop.

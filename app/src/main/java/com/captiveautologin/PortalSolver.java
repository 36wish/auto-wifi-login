package com.captiveautologin;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.http.SslError;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Drives one login attempt on one network.
 *
 * Auto mode (headless WebView, used by the background service): load the portal, run solver.js after
 * every page load, let it fill / tick / press, and keep probing the network until it is online, a
 * step limit or timeout is reached, or the page needs something only a person can give.
 *
 * Manual mode (visible WebView in PortalActivity): only probes for success and runs the solver when asked;
 * what the user does is recorded by the activity and saved through {@link #addLearned}.
 */
public final class PortalSolver {

    public enum Outcome { SUCCESS, NEEDS_USER, ABORTED }

    public interface Listener {
        void onStatus(String msg);
        void onPageFinished(WebView view, String url);
        void onDone(Outcome outcome, String detail);
    }

    private static final int MAX_ACTIONS = 12;
    private static final int MAX_IDLE = 3;
    private static final long TIMEOUT_MS = 100_000;
    private static final long PROBE_EVERY_MS = 4_000;

    private static PortalSolver active; // only one solver may bind the process to a network at a time

    private final Context ctx;
    private final Network network;
    private final String ssid;
    private final String startUrl;
    private final boolean auto;
    private final Listener listener;
    private final Store store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private WebView web;
    private boolean ownsWeb;
    private boolean done;
    private boolean bound;
    private boolean probing;
    private int actions;
    private int idle;
    private String portalKey;
    private JSONObject recipePages;
    private final JSONObject learned = new JSONObject();
    private final Map<String, List<String>> avoidByUrl = new HashMap<>();
    private String lastBlocker;
    private String script;

    public PortalSolver(Context ctx, Network network, String ssid, String startUrl, boolean auto,
                        WebView existing, Listener listener) {
        this.ctx = ctx;
        this.network = network;
        this.ssid = ssid == null ? "" : ssid;
        this.startUrl = startUrl == null ? PortalDetector.DEFAULT_PORTAL_TRIGGER : startUrl;
        this.auto = auto;
        this.listener = listener;
        this.store = new Store(ctx);
        this.web = existing;
        String h = PortalDetector.hostOf(this.startUrl);
        if (!PortalDetector.isProbeHost(h)) setPortalKey(h);
    }

    public static boolean isBusy() { return active != null; }

    public String portalKey() { return portalKey; }

    private void setPortalKey(String host) {
        if (portalKey != null || host == null) return;
        portalKey = host;
        JSONObject r = store.recipe(host);
        recipePages = r == null ? null : r.optJSONObject("pages");
        if (recipePages != null) status("Known portal " + host + ", replaying what worked last time");
    }

    // ------------------------------------------------------------------ lifecycle

    @SuppressLint("SetJavaScriptEnabled")
    public void start() {
        if (active != null && active != this) active.stop(Outcome.ABORTED, "replaced by a new attempt");
        active = this;
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (network != null && cm != null) bound = cm.bindProcessToNetwork(network);

        if (web == null) {
            ownsWeb = true;
            web = new WebView(ctx);
            int w = 1080, h = 2340;
            web.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            web.layout(0, 0, w, h);
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportMultipleWindows(false); // target=_blank opens in the same view
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new Client());
        web.setWebChromeClient(auto ? new HeadlessChrome() : new WebChromeClient());

        status("Opening login page " + startUrl);
        web.loadUrl(startUrl);
        main.postDelayed(probeLoop, PROBE_EVERY_MS);
        if (auto) main.postDelayed(timeout, TIMEOUT_MS);
    }

    public void stop(Outcome outcome, String detail) {
        if (done) return;
        done = true;
        main.removeCallbacksAndMessages(null);
        if (bound) {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) cm.bindProcessToNetwork(null);
            bound = false;
        }
        if (ownsWeb && web != null) {
            web.stopLoading();
            web.destroy();
        }
        web = null;
        if (active == this) active = null;
        bg.shutdownNow();
        if (outcome == Outcome.SUCCESS) {
            if (network != null) {
                ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) cm.reportNetworkConnectivity(network, true); // ask Android to re-check now
            }
            String key = portalKey != null ? portalKey : (ssid.isEmpty() ? null : "ssid:" + ssid);
            store.saveRecipe(key, ssid, learned, auto ? "automatically" : "from you");
        }
        if (outcome == Outcome.NEEDS_USER && auto) {
            FailureLog.record(ctx, portalKey, ssid, startUrl, detail, rounds, new ArrayList<>(pages.values()));
        } else if (outcome == Outcome.SUCCESS && !auto) {
            FailureLog.attachManualSteps(ctx, portalKey, learned);
        }
        listener.onDone(outcome, detail);
    }

    private final Runnable timeout = new Runnable() {
        @Override public void run() {
            stop(Outcome.NEEDS_USER, lastBlocker != null ? lastBlocker : "the page didn't finish within " + (TIMEOUT_MS / 1000) + "s");
        }
    };

    private final Runnable probeLoop = new Runnable() {
        @Override public void run() {
            if (done) return;
            probeNow();
            main.postDelayed(this, PROBE_EVERY_MS);
        }
    };

    private void probeNow() {
        if (probing || done) return;
        probing = true;
        try {
            bg.execute(new Runnable() {
                @Override public void run() {
                    final PortalDetector.Result r = PortalDetector.probe(network);
                    main.post(new Runnable() {
                        @Override public void run() {
                            probing = false;
                            if (done) return;
                            if (r.state == PortalDetector.State.ONLINE) stop(Outcome.SUCCESS, "online");
                        }
                    });
                }
            });
        } catch (RuntimeException e) {
            probing = false;
        }
    }

    // ------------------------------------------------------------------ solver rounds

    private final Runnable analyzeTask = new Runnable() {
        @Override public void run() { runSolver(true); }
    };

    private void analyzeSoon(long delayMs) {
        main.removeCallbacks(analyzeTask);
        if (!done) main.postDelayed(analyzeTask, delayMs);
    }

    private String sessionEmail; // one made-up address for this whole connection attempt

    /** Profile for this attempt: with "new address every time", the same fresh address on every page. */
    public JSONObject profileFor(String key) {
        if (sessionEmail == null && store.emailPerConnection()) sessionEmail = store.freshEmail(key);
        return store.profileJson(key, sessionEmail);
    }

    /** Manual mode: run one solving round on whatever page is showing. */
    public void solveOnce() {
        runSolver(true);
    }

    // Copies of the pages reached during this attempt, kept for the failure report.
    private final java.util.LinkedHashMap<String, JSONObject> pages = new java.util.LinkedHashMap<>();
    private final JSONArray rounds = new JSONArray();
    private static final int MAX_PAGES = 8;
    private static final String CAPTURE_JS =
            "(function(){var MAX=1500000;function ser(d){try{var h=d.documentElement.outerHTML;"
            + "return '<!-- '+d.location.href+' -->\\n'+(h.length>MAX?h.slice(0,MAX)+'<!-- truncated -->':h)}catch(e){return ''}}"
            + "var o={url:location.href,title:document.title,html:ser(document),frames:[]};"
            + "var fr=document.querySelectorAll('iframe,frame');"
            + "for(var i=0;i<fr.length&&i<5;i++){try{var s=ser(fr[i].contentDocument);o.frames.push(s||'<!-- empty frame -->')}"
            + "catch(e){o.frames.push('<!-- cross-origin frame: '+(fr[i].src||'')+' -->')}}return o;})()";

    private void runSolver(final boolean act) {
        if (done || web == null) return;
        // Snapshot the page before the solver touches it, then solve.
        web.evaluateJavascript(CAPTURE_JS, new ValueCallback<String>() {
            @Override public void onReceiveValue(String value) {
                keepSnapshot(value);
                runSolverNow(act);
            }
        });
    }

    private void keepSnapshot(String value) {
        try {
            Object o = new JSONTokener(value == null ? "null" : value).nextValue();
            if (!(o instanceof JSONObject)) return;
            JSONObject snap = (JSONObject) o;
            String url = snap.optString("url");
            pages.remove(url);
            pages.put(url, snap);
            while (pages.size() > MAX_PAGES) pages.remove(pages.keySet().iterator().next());
        } catch (JSONException ignored) { }
    }

    private void runSolverNow(final boolean act) {
        if (done || web == null) return;
        JSONObject cfg = new JSONObject();
        final String url = web.getUrl() == null ? "" : web.getUrl();
        try {
            String key = portalKey;
            if (key == null) {
                String h = PortalDetector.hostOf(url);
                if (!PortalDetector.isProbeHost(h)) key = h;
            }
            if (key == null && !ssid.isEmpty()) key = "ssid:" + ssid;
            cfg.put("profile", profileFor(key));
            cfg.put("acceptTerms", store.acceptTerms());
            cfg.put("act", act);
            if (recipePages != null) cfg.put("recipe", recipePages);
            List<String> avoid = avoidByUrl.get(url);
            cfg.put("avoid", new JSONArray(avoid == null ? new ArrayList<String>() : avoid));
        } catch (JSONException ignored) { }
        web.evaluateJavascript(script() + "(" + cfg + ")", new ValueCallback<String>() {
            @Override public void onReceiveValue(String value) { onSolverResult(url, value); }
        });
    }

    private void onSolverResult(String url, String value) {
        if (done) return;
        JSONObject r = null;
        try {
            Object o = new JSONTokener(value == null ? "null" : value).nextValue();
            if (o instanceof JSONObject) r = (JSONObject) o;
        } catch (JSONException ignored) { }
        if (r == null) {
            idle++;
            if (auto && idle <= MAX_IDLE) analyzeSoon(2500);
            else if (auto) stop(Outcome.NEEDS_USER, "couldn't read the login page");
            return;
        }
        if (rounds.length() < 25) rounds.put(r);
        String pageKey = r.optString("pageKey");
        JSONArray acts = r.optJSONArray("actions");
        if (acts != null && acts.length() > 0) addLearned(pageKey, acts);
        String host = PortalDetector.hostOf(r.optString("url"));
        if (!PortalDetector.isProbeHost(host)) setPortalKey(host);

        String summary = summarize(r);
        status(summary);
        lastBlocker = describeBlockers(r.optJSONArray("blockers"));

        if (r.optJSONObject("clicked") != null) {
            actions++;
            idle = 0;
            String k = r.optString("clickedKey");
            List<String> avoid = avoidByUrl.get(url);
            if (avoid == null) { avoid = new ArrayList<>(); avoidByUrl.put(url, avoid); }
            if (!k.isEmpty()) avoid.add(k);
            if (auto && actions >= MAX_ACTIONS) {
                stop(Outcome.NEEDS_USER, "pressed " + actions + " buttons and the network still isn't open");
                return;
            }
            main.postDelayed(new Runnable() { @Override public void run() { probeNow(); } }, 2500);
            if (auto) analyzeSoon(5000); // if the page doesn't navigate (single-page portals), look again
            return;
        }
        if (!auto) return;
        if (r.optBoolean("mustStop")) {
            stop(Outcome.NEEDS_USER, lastBlocker != null ? lastBlocker : "the page needs your input");
            return;
        }
        if (r.optBoolean("success")) { probeNow(); analyzeSoon(4000); return; }
        idle++;
        if (idle <= MAX_IDLE) analyzeSoon(2500); // page may still be building itself with JavaScript
        else stop(Outcome.NEEDS_USER, lastBlocker != null ? lastBlocker : "couldn't find a button to press");
    }

    /** Merge actions seen on one page into what will be remembered for this portal. */
    public void addLearned(String pageKey, JSONArray acts) {
        if (pageKey == null || pageKey.isEmpty() || acts == null) return;
        try {
            JSONArray list = learned.optJSONArray(pageKey);
            if (list == null) { list = new JSONArray(); learned.put(pageKey, list); }
            for (int i = 0; i < acts.length(); i++) {
                JSONObject a = acts.optJSONObject(i);
                if (a == null) continue;
                String sig = a.optString("type") + "|" + a.optJSONObject("d");
                boolean dup = false;
                for (int j = 0; j < list.length(); j++) {
                    JSONObject b = list.optJSONObject(j);
                    if (b != null && sig.equals(b.optString("type") + "|" + b.optJSONObject("d"))) { dup = true; break; }
                }
                if (!dup) list.put(a);
            }
        } catch (JSONException ignored) { }
    }

    private static String summarize(JSONObject r) {
        StringBuilder sb = new StringBuilder();
        JSONArray acts = r.optJSONArray("actions");
        int fills = 0, checks = 0;
        String clicked = null;
        if (acts != null) for (int i = 0; i < acts.length(); i++) {
            JSONObject a = acts.optJSONObject(i);
            if (a == null) continue;
            String t = a.optString("type");
            if (t.equals("fill") || t.equals("select")) fills++;
            else if (t.equals("check") || t.equals("radio")) checks++;
            else if (t.equals("click") || t.equals("submit")) {
                JSONObject d = a.optJSONObject("d");
                clicked = d == null ? t : (d.optString("text").isEmpty() ? d.optString("tag") : "\"" + d.optString("text") + "\"");
            }
        }
        sb.append(PortalDetector.hostOf(r.optString("url"))).append(": ");
        if (r.optBoolean("replayed")) sb.append("replayed recipe, ");
        if (fills > 0) sb.append("filled ").append(fills).append(" field(s), ");
        if (checks > 0) sb.append("ticked ").append(checks).append(" box(es), ");
        if (clicked != null) sb.append("pressed ").append(clicked);
        else if (r.optBoolean("success")) sb.append("page says connected");
        else {
            sb.append("nothing to press");
            JSONArray c = r.optJSONArray("candidates");
            if (c != null && c.length() > 0) sb.append(" (best guess ").append(c.optJSONObject(0)).append(")");
        }
        String b = describeBlockers(r.optJSONArray("blockers"));
        if (b != null) sb.append(" | ").append(b);
        return sb.toString();
    }

    private static String describeBlockers(JSONArray b) {
        if (b == null || b.length() == 0) return null;
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < b.length(); i++) {
            JSONObject o = b.optJSONObject(i);
            if (o == null) continue;
            String kind = o.optString("kind"), label = o.optString("label");
            String text;
            switch (kind) {
                case "password": text = "it asks for a password"; break;
                case "code": text = "it asks for a code or voucher" + (label.isEmpty() ? "" : " (" + label + ")"); break;
                case "payment": text = "it asks for payment"; break;
                case "terms": text = "it has a terms box, and auto-accepting terms is off"; break;
                case "info": text = "it asks for: " + label; break;
                default: text = kind;
            }
            if (!parts.contains(text)) parts.add(text);
        }
        return parts.isEmpty() ? null : android.text.TextUtils.join("; ", parts);
    }

    private void status(String msg) {
        store.log(msg);
        listener.onStatus(msg);
    }

    private String script() {
        if (script == null) script = readAsset(ctx, "solver.js");
        return script;
    }

    static String readAsset(Context c, String name) {
        try (InputStream in = c.getAssets().open(name)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    // ------------------------------------------------------------------ WebView callbacks

    private final class Client extends WebViewClient {
        @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
            main.removeCallbacks(analyzeTask);
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (done) return;
            listener.onPageFinished(view, url);
            if (auto) analyzeSoon(1500);
            probeNow();
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            String scheme = req.getUrl().getScheme();
            if (scheme == null) return true;
            scheme = scheme.toLowerCase(java.util.Locale.ROOT);
            return !(scheme.equals("http") || scheme.equals("https") || scheme.equals("about") || scheme.equals("data"));
        }

        @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            // Never click through certificate errors: that is exactly what a fake hotspot would want.
            status("Certificate problem on " + error.getUrl() + ", not continuing on that page");
            handler.cancel();
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
            if (req.isForMainFrame()) status("Page error: " + err.getDescription() + " (" + req.getUrl() + ")");
        }
    }

    /** No window to show dialogs in, so answer them: alerts are dismissed, confirms follow the terms setting. */
    private final class HeadlessChrome extends WebChromeClient {
        @Override public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
            status("Page alert: " + message);
            result.confirm();
            return true;
        }

        @Override public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
            status("Page asked to confirm: " + message);
            if (store.acceptTerms()) result.confirm(); else result.cancel();
            return true;
        }

        @Override public boolean onJsPrompt(WebView view, String url, String message, String def, JsPromptResult result) {
            status("Page asked for text (" + message + "), skipped");
            result.cancel();
            return true;
        }
    }
}

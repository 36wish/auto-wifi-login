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
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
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
        /** A short word for where the sign-in is now, for the status bar chip. */
        void onStep(String step);
        void onPageFinished(WebView view, String url);
        void onDone(Outcome outcome, String detail);
    }

    private static final int MAX_ACTIONS = 12;
    private static final int MAX_IDLE = 3;
    private static final int MAX_IDLE_LOADING = 10; // a page that says "loading" gets about 25 s to show its button
    private static final long TIMEOUT_MS = 100_000;
    private static final long PROBE_EVERY_MS = 4_000;
    private static final long LOOKUP_WAIT_MS = 3_000;
    private static final long NAV_WAIT_MS = 7_000; // a page that hasn't started showing by now is probably stuck on a lookup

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
    private volatile boolean done;
    private volatile boolean direct; // pages fetched by Net through the WiFi's own DNS
    private String userAgent;
    private String directJs;
    private String lastLoadError;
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
    private String pendingNav; // main-frame address we're waiting on
    private final java.util.Set<String> followed = new java.util.HashSet<>();

    private final Runnable navWatch = new Runnable() {
        @Override public void run() {
            if (done || web == null || pendingNav == null) return;
            String url = pendingNav;
            String host = PortalDetector.hostOf(url);
            note(new String[] {"event", "slow page", "url", url, "direct", String.valueOf(direct)});
            if (!direct && network != null && host != null && !Net.isIpLiteral(host)) {
                enableDirect("the page " + host + " didn't start loading");
                load(url);
            }
        }
    };

    /** Load a main-frame address and watch that it actually starts. */
    private void load(String url) {
        if (done || web == null) return;
        armNavWatch(url);
        web.loadUrl(url);
    }

    private void armNavWatch(String url) {
        pendingNav = url;
        main.removeCallbacks(navWatch);
        main.postDelayed(navWatch, NAV_WAIT_MS);
    }

    private void navArrived() {
        pendingNav = null;
        main.removeCallbacks(navWatch);
    }

    private void note(String[] kv) {
        if (rounds.length() >= 40) return;
        try {
            JSONObject o = new JSONObject();
            for (int i = 0; i + 1 < kv.length; i += 2) o.put(kv[i], kv[i + 1]);
            rounds.put(o);
        } catch (JSONException ignored) { }
    }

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

        userAgent = s.getUserAgentString();
        directJs = readAsset(ctx, "direct.js");

        status("Opening login page " + startUrl);
        step(R.string.step_opening);
        // Always reach the login page through the WiFi itself and the DNS server the hotspot handed out,
        // whatever the phone's Private DNS setting. Private DNS (and some VPN-like DNS apps) can't see the
        // hotspot's own names, and a public DNS can send the page somewhere the hotspot doesn't let through.
        if (network != null) {
            enableDirect(Net.privateDnsStrict(ctx, network)
                    ? "login pages always use the WiFi's own DNS (Private DNS is set to a fixed provider)"
                    : "login pages always use the WiFi's own DNS");
        }
        load(startUrl);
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
            FailureLog.record(ctx, portalKey, ssid, startUrl, detail, rounds, new ArrayList<>(pages.values()),
                    new ArrayList<>(requests), network, userAgent);
        } else if (outcome == Outcome.SUCCESS && !auto) {
            FailureLog.attachManualSteps(ctx, portalKey, learned);
        } else if (!auto && worthSaving()) {
            // Opened on screen and left without getting online: keep it for analysis too.
            String why = "opened on screen and closed before the network opened"
                    + (lastLoadError != null ? "; last error: " + lastLoadError : "");
            FailureLog.record(ctx, portalKey, ssid, startUrl, why, rounds, new ArrayList<>(pages.values()),
                    new ArrayList<>(requests), network, userAgent);
        }
        listener.onDone(outcome, detail);
    }

    /** Something worth keeping from a session that never got online: a load error or a real login page. */
    private boolean worthSaving() {
        if (lastLoadError != null) return true;
        for (String u : pages.keySet()) {
            String h = PortalDetector.hostOf(u);
            if (h != null && !PortalDetector.isProbeHost(h)) return true;
        }
        return false;
    }

    private void enableDirect(String reason) {
        if (direct || network == null) return;
        direct = true;
        // Recorded in the failure report only, not in the activity log.
        try { rounds.put(new JSONObject().put("event", "direct mode").put("reason", reason)); } catch (JSONException ignored) { }
    }

    /** Main thread. A page or part of it couldn't be loaded. */
    private void noteLoadError(String url, String error, boolean mainFrame) {
        if (done) return;
        if (mainFrame || lastLoadError == null) lastLoadError = error + " (" + url + ")";
        try {
            if (rounds.length() < 40) rounds.put(new JSONObject().put("event", "load error").put("url", url)
                    .put("error", error).put("mainFrame", mainFrame).put("direct", direct));
        } catch (JSONException ignored) { }
        if (!mainFrame) return;
        status("Page error: " + error + " (" + url + ")");
        if (auto) stop(Outcome.NEEDS_USER, "the login page wouldn't load: " + error);
    }

    private void noteLoadErrorLater(final String url, final String error, final boolean mainFrame) {
        main.post(new Runnable() { @Override public void run() { noteLoadError(url, error, mainFrame); } });
    }

    // ------------------------------------------------------------------ direct loading

    private static final String P_METHOD = "__cpa_m=", P_BODY = "__cpa_b=", P_TYPE = "__cpa_t=";

    /** Background thread (WebView calls this). Fetch one request through the WiFi and hand it to the page. */
    private WebResourceResponse fetchDirect(WebResourceRequest req) {
        String url = req.getUrl().toString();
        String method = req.getMethod() == null ? "GET" : req.getMethod().toUpperCase(Locale.ROOT);
        Map<String, String> headers = new HashMap<>();
        if (req.getRequestHeaders() != null) headers.putAll(req.getRequestHeaders());
        byte[] body = null;
        boolean wrapped = false;
        int at = url.indexOf(P_METHOD);
        if (at > 0 && (url.charAt(at - 1) == '?' || url.charAt(at - 1) == '&')) {
            wrapped = true;
            String tail = url.substring(at);
            url = url.substring(0, at - 1);
            String type = null;
            for (String part : tail.split("&")) {
                try {
                    if (part.startsWith(P_METHOD)) method = java.net.URLDecoder.decode(part.substring(P_METHOD.length()), "UTF-8").toUpperCase(Locale.ROOT);
                    else if (part.startsWith(P_BODY)) body = android.util.Base64.decode(java.net.URLDecoder.decode(part.substring(P_BODY.length()), "UTF-8"), android.util.Base64.DEFAULT);
                    else if (part.startsWith(P_TYPE)) type = java.net.URLDecoder.decode(part.substring(P_TYPE.length()), "UTF-8");
                } catch (IOException | IllegalArgumentException ignored) { }
            }
            for (String k : new ArrayList<>(headers.keySet())) if (k.equalsIgnoreCase("content-type")) headers.remove(k);
            if (type != null) headers.put("Content-Type", type);
        }
        boolean hasUa = false;
        String accept = null;
        for (Map.Entry<String, String> h : headers.entrySet()) {
            if (h.getKey().equalsIgnoreCase("user-agent")) hasUa = true;
            if (h.getKey().equalsIgnoreCase("accept")) accept = h.getValue();
        }
        if (!hasUa && userAgent != null) headers.put("User-Agent", userAgent);
        boolean nav = req.isForMainFrame() || (accept != null && accept.startsWith("text/html"));
        try {
            Net.Response r;
            try {
                r = Net.fetch(ctx, network, method, new URL(url), headers, body, nav ? 0 : 5, true);
            } catch (IOException first) {
                // Some hotspot servers drop a connection now and then (an empty reply or a reset). Ask once
                // more, but only for a plain GET: sending a form twice can undo the login.
                if (first instanceof java.net.UnknownHostException || first instanceof javax.net.ssl.SSLException
                        || wrapped || !"GET".equals(method)) throw first;
                r = Net.fetch(ctx, network, method, new URL(url), headers, body, nav ? 0 : 5, true);
            }
            String loc = r.header("location");
            if (r.code >= 300 && r.code < 400 && loc != null) {
                // A page can't be handed a redirect, so send the page on with a tiny bounce page.
                String to = new URL(r.url, loc).toString();
                String html = "<!doctype html><meta http-equiv=\"refresh\" content=\"0;url=" + attr(to) + "\">"
                        + "<script>location.replace(" + JSONObject.quote(to) + ")</script>";
                return response(200, "OK", "text/html", "UTF-8", noStore(), html.getBytes("UTF-8"));
            }
            String ct = r.header("content-type");
            String mime = null, charset = null;
            if (ct != null) {
                String[] parts = ct.split(";");
                mime = parts[0].trim().toLowerCase(Locale.ROOT);
                for (int i = 1; i < parts.length; i++) {
                    String p = parts[i].trim();
                    if (p.toLowerCase(Locale.ROOT).startsWith("charset=")) charset = p.substring(8).replace("\"", "").trim();
                }
            }
            byte[] data = r.body;
            mime = fixMime(mime, data, url, nav);
            if (charset != null) {
                try {
                    if (!java.nio.charset.Charset.isSupported(charset)) charset = null;
                } catch (IllegalArgumentException e) {
                    charset = null; // a made-up charset name: let the page's own meta tag decide
                }
            }
            if ("text/html".equals(mime) || "application/xhtml+xml".equals(mime)) data = injectShim(data);
            Map<String, String> out = new HashMap<>();
            for (Map.Entry<String, List<String>> h : r.headers.entrySet()) {
                String k = h.getKey();
                if (k.equals("content-length") || k.equals("transfer-encoding") || k.equals("connection")
                        || k.equals("keep-alive") || k.equals("set-cookie") || k.equals("content-encoding")
                        || k.startsWith("content-security-policy") || k.equals("content-type")) continue;
                out.put(k, android.text.TextUtils.join(", ", h.getValue()));
            }
            int code = r.code;
            if (code < 100 || code > 599 || (code >= 300 && code < 400)) code = 200;
            String reason = asciiReason(r.reason);
            return response(code, reason, mime == null ? "application/octet-stream" : mime, charset, out, data);
        } catch (java.net.UnknownHostException e) {
            // The WiFi's own DNS didn't answer either. Unless Private DNS is in the way, let the page load
            // the normal way: the phone's lookup may only have been slow when direct mode was switched on.
            if (!Net.privateDnsStrict(ctx, network)) {
                noteLater(new String[] {"event", "lookup fallback", "url", url});
                return null;
            }
            return failDirect(url, "couldn't look up " + e.getMessage(), req.isForMainFrame(), nav);
        } catch (IOException | RuntimeException e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (e instanceof javax.net.ssl.SSLException) msg = "certificate problem: " + msg;
            return failDirect(url, msg, req.isForMainFrame(), nav);
        }
    }

    /**
     * Hotspots often label pages wrongly: a login page sent as text/plain or with no type would show as text
     * or as a download. Go by what the bytes are when the label can't be right.
     */
    static String fixMime(String mime, byte[] data, String url, boolean nav) {
        boolean generic = mime == null || mime.isEmpty() || mime.equals("text/plain")
                || mime.equals("application/octet-stream") || mime.equals("binary/octet-stream")
                || mime.equals("application/unknown") || mime.equals("unknown/unknown") || !mime.contains("/");
        if (!generic) return mime;
        if (looksLikeHtml(data)) return "text/html";
        String path = url;
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        int hash = path.indexOf('#');
        if (hash >= 0) path = path.substring(0, hash);
        path = path.toLowerCase(Locale.ROOT);
        if (path.endsWith(".js") || path.endsWith(".mjs")) return "application/javascript";
        if (path.endsWith(".css")) return "text/css";
        if (path.endsWith(".json")) return "application/json";
        if (path.endsWith(".svg")) return "image/svg+xml";
        if (path.endsWith(".png")) return "image/png";
        if (path.endsWith(".jpg") || path.endsWith(".jpeg")) return "image/jpeg";
        if (path.endsWith(".gif")) return "image/gif";
        if (path.endsWith(".webp")) return "image/webp";
        if (path.endsWith(".ico")) return "image/x-icon";
        if (path.endsWith(".woff")) return "font/woff";
        if (path.endsWith(".woff2")) return "font/woff2";
        if (path.endsWith(".html") || path.endsWith(".htm") || path.endsWith(".php") || path.endsWith(".asp")
                || path.endsWith(".aspx") || path.endsWith(".jsp")) return "text/html";
        if (mime == null || mime.isEmpty() || !mime.contains("/")) return nav ? "text/html" : "application/octet-stream";
        return mime;
    }

    /** True if the bytes start like an HTML page (after a byte-order mark, spaces and comments). */
    static boolean looksLikeHtml(byte[] data) {
        if (data == null || data.length == 0) return false;
        int n = Math.min(data.length, 1024);
        String head;
        try {
            head = new String(data, 0, n, "ISO-8859-1");
        } catch (IOException e) {
            return false;
        }
        if (head.startsWith("\u00ef\u00bb\u00bf")) head = head.substring(3);
        head = head.replaceAll("(?s)^\\s*(<!--.*?-->\\s*)*", "").toLowerCase(Locale.ROOT);
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<head")
                || head.startsWith("<body") || head.startsWith("<form") || head.startsWith("<meta")
                || head.startsWith("<script") || head.startsWith("<title");
    }

    /** WebView refuses a status text that is empty or not plain ASCII, so tidy it. */
    static String asciiReason(String reason) {
        if (reason == null) return "OK";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < reason.length(); i++) {
            char c = reason.charAt(i);
            if (c >= 0x20 && c < 0x7f) sb.append(c);
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? "OK" : out;
    }

    private WebResourceResponse failDirect(String url, String msg, boolean mainFrame, boolean nav) {
        noteLoadErrorLater(url, msg, mainFrame);
        byte[] page = new byte[0];
        if (nav) {
            try {
                page = ("<!doctype html><meta name=viewport content=\"width=device-width\"><body style=\"font:16px sans-serif;padding:24px\">"
                        + "<h3>This page couldn't be loaded</h3><p>" + html(msg) + "</p><p>" + html(url) + "</p>").getBytes("UTF-8");
            } catch (IOException ignored) { }
        }
        return response(502, "Bad Gateway", "text/html", "UTF-8", noStore(), page);
    }

    private void noteLater(final String[] kv) {
        main.post(new Runnable() { @Override public void run() { note(kv); } });
    }

    private static WebResourceResponse response(int code, String reason, String mime, String charset,
                                                Map<String, String> headers, byte[] data) {
        WebResourceResponse r = new WebResourceResponse(mime, charset, new ByteArrayInputStream(data));
        r.setStatusCodeAndReasonPhrase(code, reason);
        r.setResponseHeaders(headers);
        return r;
    }

    private static Map<String, String> noStore() {
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "no-store");
        return h;
    }

    /** Put direct.js at the top of an HTML page, after its doctype so the page keeps its layout mode. */
    private byte[] injectShim(byte[] data) {
        if (directJs == null) return data;
        try {
            String latin = new String(data, "ISO-8859-1"); // byte-for-byte, so offsets match the original
            String lower = latin.length() > 20000 ? latin.substring(0, 20000).toLowerCase(Locale.ROOT) : latin.toLowerCase(Locale.ROOT);
            int pos = afterTag(lower, "<head");
            if (pos < 0) pos = afterTag(lower, "<html");
            if (pos < 0) pos = afterTag(lower, "<!doctype");
            if (pos < 0) pos = 0;
            byte[] script = ("<script>" + directJs + "</script>").getBytes("UTF-8");
            byte[] out = new byte[data.length + script.length];
            System.arraycopy(data, 0, out, 0, pos);
            System.arraycopy(script, 0, out, pos, script.length);
            System.arraycopy(data, pos, out, pos + script.length, data.length - pos);
            return out;
        } catch (IOException e) {
            return data;
        }
    }

    private static int afterTag(String lower, String tag) {
        int i = lower.indexOf(tag);
        while (i >= 0) {
            int next = i + tag.length();
            if (next < lower.length()) {
                char c = lower.charAt(next);
                if (c == '>' || c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    int close = lower.indexOf('>', next);
                    return close < 0 ? -1 : close + 1;
                }
            }
            i = lower.indexOf(tag, next);
        }
        return -1;
    }

    private static String html(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String attr(String s) {
        return html(s).replace("\"", "&quot;");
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
                    final PortalDetector.Result r = PortalDetector.probe(ctx, network);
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
    private String captureJs, netlogJs;
    private String captureJs() { if (captureJs == null) captureJs = readAsset(ctx, "capture.js"); return captureJs; }
    private String netlogJs() { if (netlogJs == null) netlogJs = readAsset(ctx, "netlog.js"); return netlogJs; }

    // Every request the page made, in order, so a failure report can include the page's own files.
    private final List<JSONObject> requests = java.util.Collections.synchronizedList(new ArrayList<JSONObject>());
    private static final int MAX_REQUESTS = 500;

    private void logRequest(WebResourceRequest req) {
        if (requests.size() >= MAX_REQUESTS) return;
        try {
            JSONObject o = new JSONObject().put("url", req.getUrl().toString())
                    .put("method", req.getMethod() == null ? "GET" : req.getMethod())
                    .put("mainFrame", req.isForMainFrame()).put("t", System.currentTimeMillis());
            Map<String, String> h = req.getRequestHeaders();
            if (h != null) for (Map.Entry<String, String> e : h.entrySet()) {
                if (e.getKey().equalsIgnoreCase("accept")) o.put("accept", e.getValue());
            }
            requests.add(o);
        } catch (JSONException ignored) { }
    }

    // One picture per page, when the WebView can draw (pages on screen always can; the hidden one may not).
    private final Map<String, String> shots = new HashMap<>();

    private void screenshot() {
        if (web == null) return;
        String u = web.getUrl();
        if (u == null || shots.containsKey(u) || shots.size() >= MAX_PAGES * 2) return;
        try {
            int w = web.getWidth(), h = web.getHeight();
            if (w <= 0 || h <= 0) return;
            float scale = Math.min(1f, 720f / w);
            Bitmap bm = Bitmap.createBitmap(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(bm);
            cv.scale(scale, scale);
            web.draw(cv);
            if (blank(bm)) { bm.recycle(); shots.put(u, ""); return; }
            java.io.ByteArrayOutputStream os = new java.io.ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.JPEG, 70, os);
            bm.recycle();
            shots.put(u, android.util.Base64.encodeToString(os.toByteArray(), android.util.Base64.NO_WRAP));
        } catch (Throwable ignored) {
            shots.put(u, "");
        }
    }

    private static boolean blank(Bitmap bm) {
        int first = bm.getPixel(0, 0);
        for (int y = 0; y < 12; y++) for (int x = 0; x < 12; x++) {
            if (bm.getPixel(x * (bm.getWidth() - 1) / 11, y * (bm.getHeight() - 1) / 11) != first) return false;
        }
        return true;
    }

    private void runSolver(final boolean act) {
        if (done || web == null) return;
        // Snapshot the page before the solver touches it, then solve.
        web.evaluateJavascript(netlogJs(), null);
        screenshot();
        web.evaluateJavascript(captureJs(), new ValueCallback<String>() {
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
            String shot = shots.get(url);
            if (shot != null && !shot.isEmpty()) snap.put("screenshot", shot);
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
            cfg.put("idle", idle);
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
        if (acts != null && acts.length() > 0 && r.optJSONObject("clicked") == null) step(R.string.step_filling);
        lastBlocker = describeBlockers(r.optJSONArray("blockers"));

        if (r.optJSONObject("clicked") != null) {
            step(R.string.step_sending);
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
            main.postDelayed(new Runnable() { @Override public void run() { step(R.string.step_checking); probeNow(); } }, 2500);
            if (auto) analyzeSoon(5000); // if the page doesn't navigate (single-page portals), look again
            return;
        }
        String follow = r.optString("follow", "");
        if (auto && !follow.isEmpty() && followed.add(follow)) {
            actions++;
            idle = 0;
            status("The page is stuck on \"redirecting\", going to " + PortalDetector.hostOf(follow) + " myself");
            step(R.string.step_opening);
            note(new String[] {"event", "followed redirect", "url", follow});
            load(follow);
            analyzeSoon(8000);
            return;
        }
        if (!auto) return;
        if (r.optBoolean("mustStop")) {
            stop(Outcome.NEEDS_USER, lastBlocker != null ? lastBlocker : "the page needs your input");
            return;
        }
        if (r.optBoolean("success")) { step(R.string.step_checking); probeNow(); analyzeSoon(4000); return; }
        if (r.optBoolean("waiting")) step(R.string.step_waiting);
        idle++;
        // More patience on a page that says it's loading, or after we've already pressed something
        // (a "thanks" page with nothing to press while the hotspot opens up).
        int limit = r.optBoolean("waiting") || actions > 0 ? MAX_IDLE_LOADING : MAX_IDLE;
        if (idle <= limit) analyzeSoon(2500); // page may still be building itself with JavaScript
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
                case "captcha": text = "it asks a question only you can answer" + (label.isEmpty() ? "" : " (" + label + ")"); break;
                case "terms": text = "it has a terms box it couldn't tick"; break;
                case "info": text = "it asks for: " + label; break;
                default: text = kind;
            }
            if (!parts.contains(text)) parts.add(text);
        }
        return parts.isEmpty() ? null : android.text.TextUtils.join("; ", parts);
    }

    private String lastStep;

    private void step(int res) {
        String st = ctx.getString(res);
        if (st.equals(lastStep) || done) return;
        lastStep = st;
        listener.onStep(st);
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

        @Override public void onPageCommitVisible(WebView view, String url) {
            navArrived();
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (done) return;
            navArrived();
            view.evaluateJavascript(netlogJs(), null);
            if (!auto) {
                // Keep a copy of each page shown on screen, so a session that ends without success can be saved.
                screenshot();
                view.evaluateJavascript(captureJs(), new ValueCallback<String>() {
                    @Override public void onReceiveValue(String value) { if (!done) keepSnapshot(value); }
                });
            }
            listener.onPageFinished(view, url);
            if (auto) analyzeSoon(1500);
            probeNow();
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            String scheme = req.getUrl().getScheme();
            if (scheme == null) return true;
            scheme = scheme.toLowerCase(java.util.Locale.ROOT);
            boolean isWeb = scheme.equals("http") || scheme.equals("https");
            if (isWeb && req.isForMainFrame() && !done) armNavWatch(req.getUrl().toString());
            return !(isWeb || scheme.equals("about") || scheme.equals("data"));
        }

        @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            // Never click through certificate errors: that is exactly what a fake hotspot would want.
            status("Certificate problem on " + error.getUrl() + ", not continuing on that page");
            note(new String[] {"event", "certificate problem", "url", String.valueOf(error.getUrl()),
                    "error", String.valueOf(error.getPrimaryError())});
            handler.cancel();
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            if (req.getUrl() != null && !done) logRequest(req);
            if (!direct || done || req.getUrl() == null) return null;
            String scheme = req.getUrl().getScheme();
            if (scheme == null) return null;
            scheme = scheme.toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) return null;
            return fetchDirect(req);
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
            if (done) return;
            if (!direct && network != null && err.getErrorCode() == ERROR_HOST_LOOKUP) {
                // The WebView couldn't look the name up (typically Private DNS). Retry through the WiFi directly.
                enableDirect("the page couldn't look up " + req.getUrl().getHost());
                if (req.isForMainFrame()) load(req.getUrl().toString());
                else view.reload();
                return;
            }
            noteLoadError(req.getUrl().toString(), String.valueOf(err.getDescription()), req.isForMainFrame());
        }
    }

    /** No window to show dialogs in, so answer them: alerts are dismissed, confirms are accepted (terms are always accepted). */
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

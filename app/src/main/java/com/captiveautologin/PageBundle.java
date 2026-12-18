package com.captiveautologin;

import android.content.Context;
import android.net.Network;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Downloads the files a failed login page used (scripts, stylesheets, images, fonts, data), so the
 * page can be rebuilt later exactly as the phone saw it. Fetched through the same WiFi with the same
 * cookies as the page, after the attempt has stopped.
 *
 * Only GET requests are repeated, and never an address that looks like an action (log in, log out,
 * accept, connect...), so saving a report can't change anything on the hotspot.
 */
final class PageBundle {
    private static final int MAX_FILES = 150;
    private static final int MAX_FILE = 2_000_000;
    private static final long MAX_TOTAL = 8_000_000;
    private static final long DEADLINE_MS = 60_000;

    private static final Pattern STATIC = Pattern.compile(
            "\\.(js|mjs|css|png|jpe?g|gif|svg|webp|avif|ico|bmp|woff2?|ttf|otf|eot|json|map|html?|txt|xml)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ACTION = Pattern.compile(
            "log ?out|logoff|sign ?out|signoff|disconnect|log ?in|logon|sign ?in|auth|accept|agree|connect|submit|register|grant|activate|redeem|approve|pay|purchase|buy",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MEDIA = Pattern.compile("\\.(mp4|webm|mov|m4v|mp3|ogg|wav|m3u8|ts)$", Pattern.CASE_INSENSITIVE);

    private PageBundle() { }

    /**
     * @param requests what the WebView asked for, in order: {url, method, mainFrame, accept}
     * @param pages    the page snapshots (their stylesheet and script addresses are added too)
     * @return the manifest: one entry per address, with the file it was saved as or why it wasn't
     */
    static JSONArray download(Context ctx, Network network, String userAgent, List<JSONObject> requests,
                              List<JSONObject> pages, File dir) {
        JSONArray manifest = new JSONArray();
        if (network == null) return manifest;
        Map<String, Boolean> urls = new LinkedHashMap<>(); // url -> was a main-frame page
        for (JSONObject r : requests) {
            if (!"GET".equalsIgnoreCase(r.optString("method", "GET"))) continue;
            String u = r.optString("url");
            if (!urls.containsKey(u)) urls.put(u, r.optBoolean("mainFrame"));
        }
        java.util.Set<String> pageUrls = new java.util.HashSet<>();
        for (JSONObject p : pages) {
            pageUrls.add(p.optString("url"));
            addAll(urls, p.optJSONArray("styles"), "href");
            addAll(urls, p.optJSONArray("scripts"), "src");
        }

        long start = SystemClock.elapsedRealtime(), total = 0;
        int saved = 0;
        Map<String, Integer> names = new HashMap<>();
        for (Map.Entry<String, Boolean> e : urls.entrySet()) {
            String url = e.getKey();
            boolean doc = e.getValue();
            JSONObject m = new JSONObject();
            try {
                m.put("url", url);
                if (doc) m.put("mainFrame", true);
                String skip = whySkip(url, doc, pageUrls);
                if (skip == null && saved >= MAX_FILES) skip = "file limit reached";
                if (skip == null && total >= MAX_TOTAL) skip = "size limit reached";
                if (skip == null && SystemClock.elapsedRealtime() - start > DEADLINE_MS) skip = "time limit reached";
                if (skip != null) { m.put("skipped", skip); manifest.put(m); continue; }

                Map<String, String> h = new HashMap<>();
                if (userAgent != null) h.put("User-Agent", userAgent);
                h.put("Accept", doc ? "text/html,application/xhtml+xml,*/*;q=0.8" : "*/*");
                Net.Response r = Net.fetch(ctx, network, "GET", new URL(url), h, null, 5, true);
                m.put("status", r.code);
                String ct = r.header("content-type");
                if (ct != null) m.put("type", ct);
                JSONObject keep = new JSONObject();
                for (String k : new String[] {"content-type", "cache-control", "location", "content-security-policy"}) {
                    String v = r.header(k);
                    if (v != null) keep.put(k, v);
                }
                List<String> cookies = r.headers.get("set-cookie");
                if (cookies != null) {
                    JSONArray cn = new JSONArray();
                    for (String c : cookies) cn.put(c.split("=", 2)[0].trim()); // names only
                    keep.put("set-cookie names", cn);
                }
                if (keep.length() > 0) m.put("headers", keep);
                if (!r.url.toString().equals(url)) m.put("finalUrl", r.url.toString());
                byte[] body = r.body == null ? new byte[0] : r.body;
                if (body.length > MAX_FILE) { m.put("skipped", "larger than " + (MAX_FILE / 1000) + " kB (" + body.length + " bytes)"); manifest.put(m); continue; }
                String file = fileName(url, ct, doc, names);
                File out = new File(dir, file);
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream os = new FileOutputStream(out)) { os.write(body); }
                m.put("file", "res/" + file);
                m.put("bytes", body.length);
                total += body.length;
                saved++;
            } catch (IOException | RuntimeException | JSONException ex) {
                try { m.put("error", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()); } catch (JSONException ignored) { }
            }
            manifest.put(m);
        }
        return manifest;
    }

    private static void addAll(Map<String, Boolean> urls, JSONArray list, String key) {
        if (list == null) return;
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            String u = o == null ? "" : o.optString(key);
            if (!u.isEmpty() && !urls.containsKey(u)) urls.put(u, false);
        }
    }

    private static String whySkip(String url, boolean doc, java.util.Set<String> pageUrls) {
        URL u;
        try { u = new URL(url); } catch (IOException e) { return "not a web address"; }
        String scheme = u.getProtocol().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) return "not a web address";
        if (PortalDetector.isProbeHost(u.getHost())) return "the phone's online check";
        String path = u.getPath() == null ? "" : u.getPath();
        if (MEDIA.matcher(path).find()) return "audio or video";
        String where = path + "?" + (u.getQuery() == null ? "" : u.getQuery());
        if (doc) {
            // A page the app saw: fetch its original HTML, unless the address itself does something.
            if (!pageUrls.contains(url)) return "page not kept";
            if (ACTION.matcher(where).find()) return "looks like an action, not fetched again";
            return null;
        }
        if (!STATIC.matcher(path).find() && ACTION.matcher(where).find()) return "looks like an action, not fetched again";
        return null;
    }

    /** host/path/name, made safe for a file system; a query string becomes a short hash in the name. */
    private static String fileName(String url, String type, boolean doc, Map<String, Integer> used) {
        String name;
        try {
            URL u = new URL(url);
            String path = u.getPath() == null || u.getPath().isEmpty() ? "/" : u.getPath();
            if (path.endsWith("/")) path += "index";
            if (u.getQuery() != null) {
                int dot = path.lastIndexOf('.'), slash = path.lastIndexOf('/');
                String q = "_q" + Integer.toHexString(u.getQuery().hashCode());
                path = dot > slash ? path.substring(0, dot) + q + path.substring(dot) : path + q;
            }
            if (path.lastIndexOf('.') <= path.lastIndexOf('/')) path += extension(type, doc);
            String host = u.getHost() + (u.getPort() > 0 ? "_" + u.getPort() : "");
            name = host + path;
        } catch (IOException e) {
            name = "file" + Integer.toHexString(url.hashCode());
        }
        name = name.replaceAll("[^A-Za-z0-9._/-]", "_").replaceAll("/+", "/").replaceAll("(^|/)\\.+(?=/|$)", "$1_");
        if (name.length() > 160) name = name.substring(0, 120) + "_" + Integer.toHexString(name.hashCode()) + name.substring(name.lastIndexOf('.'));
        Integer n = used.get(name);
        used.put(name, n == null ? 1 : n + 1);
        if (n != null) {
            int dot = name.lastIndexOf('.');
            name = dot > name.lastIndexOf('/') ? name.substring(0, dot) + "_" + n + name.substring(dot) : name + "_" + n;
        }
        return name;
    }

    private static String extension(String type, boolean doc) {
        String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if (doc || t.contains("html")) return ".html";
        if (t.contains("javascript") || t.contains("ecmascript")) return ".js";
        if (t.contains("css")) return ".css";
        if (t.contains("json")) return ".json";
        if (t.contains("svg")) return ".svg";
        if (t.contains("png")) return ".png";
        if (t.contains("jpeg") || t.contains("jpg")) return ".jpg";
        if (t.contains("gif")) return ".gif";
        if (t.contains("webp")) return ".webp";
        if (t.contains("woff2")) return ".woff2";
        if (t.contains("woff")) return ".woff";
        return ".bin";
    }
}

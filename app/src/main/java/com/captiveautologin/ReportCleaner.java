package com.captiveautologin;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a saved failure folder into the small, cleaned report that may be sent to the reports
 * service. Plain Java (no Android classes), so it is tested off the phone on real saved reports.
 *
 * Sent: portal host, reason, app and Android version, the date (no time), each round with typed
 * values replaced by their kind, and up to 3 pages of HTML with scripts, styles, field values,
 * hidden values, query strings, emails, MAC and IP addresses, phone numbers and long tokens removed.
 * Never sent: network name, exact time, phone model, cookies and storage, the request list,
 * screenshots, downloaded files, CSS, the user's manual steps, the status chip line.
 */
public final class ReportCleaner {
    public static final int MAX_BYTES = 60_000;
    static final int MAX_PAGES = 3;
    static final int MAX_ROUNDS = 12;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private ReportCleaner() { }

    // ------------------------------------------------------------------ scrubbing

    static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");
    static final Pattern MAC = Pattern.compile("(?i)\\b[0-9a-f]{2}([:-])[0-9a-f]{2}(\\1[0-9a-f]{2}){4}\\b");
    static final Pattern IPV4 = Pattern.compile("\\b(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\b");
    static final Pattern IPV6 = Pattern.compile("(?i)\\b(?:[0-9a-f]{1,4}:){4,7}[0-9a-f]{1,4}\\b|(?i)\\b(?:[0-9a-f]{1,4}:){1,6}:[0-9a-f]{1,4}\\b");
    // Session ids, CSRF tokens, signed blobs: a long run with both letters and digits.
    static final Pattern TOKEN_LONG = Pattern.compile("(?<![A-Za-z0-9+/_\\-])(?=[A-Za-z0-9+/_\\-]*\\d)(?=[A-Za-z0-9+/_\\-]*[A-Za-z])[A-Za-z0-9+/_\\-]{32,}={0,2}");
    static final Pattern TOKEN_WORD = Pattern.compile("(?<![A-Za-z0-9])(?=[A-Za-z0-9]*\\d)(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{16,}(?![A-Za-z0-9])");
    // Phone numbers: 8 or more digits, maybe with a leading + and spaces or dashes between.
    static final Pattern PHONE = Pattern.compile("(?<![\\w.#])\\+?\\d[\\d \\-()]{6,}\\d(?![\\w.])");

    /** Blanks anything that could identify a person or a session. Safe to run more than once. */
    public static String scrub(String s) {
        if (s == null || s.isEmpty()) return "";
        s = EMAIL.matcher(s).replaceAll("[email]");
        s = MAC.matcher(s).replaceAll("[mac]");
        s = IPV6.matcher(s).replaceAll("[ip]");
        s = IPV4.matcher(s).replaceAll("[ip]");
        s = replaceTokens(s);
        s = replacePhones(s);
        return s;
    }

    private static String replaceTokens(String s) {
        s = TOKEN_LONG.matcher(s).replaceAll("[token]");
        return TOKEN_WORD.matcher(s).replaceAll("[token]");
    }

    private static String replacePhones(String s) {
        Matcher m = PHONE.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            int digits = 0;
            for (int i = 0; i < m.group().length(); i++) if (Character.isDigit(m.group().charAt(i))) digits++;
            m.appendReplacement(sb, digits >= 8 ? "[number]" : Matcher.quoteReplacement(m.group()));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Host and path only: query strings and fragments carry MAC and IP addresses and session ids. */
    public static String cleanUrl(String url) {
        if (url == null) return "";
        int cut = url.length();
        int q = url.indexOf('?'), h = url.indexOf('#'), amp = url.indexOf('&');
        if (q >= 0) cut = Math.min(cut, q);
        if (h >= 0) cut = Math.min(cut, h);
        // Some portals put parameters after the path with & and no ? (wifi.asb.co.nz/login.html&ap_mac=...).
        if (amp >= 0) cut = Math.min(cut, amp);
        return scrub(url.substring(0, cut));
    }

    private static final Pattern SCRIPT = Pattern.compile("(?is)<script\\b.*?</script\\s*>");
    private static final Pattern STYLE = Pattern.compile("(?is)<style\\b.*?</style\\s*>");
    private static final Pattern COMMENT = Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern NOSCRIPT = Pattern.compile("(?is)<noscript\\b.*?</noscript\\s*>");
    private static final Pattern VALUE_ATTR = Pattern.compile("(?i)(\\svalue\\s*=\\s*)(\"[^\"]*\"|'[^']*'|[^\\s>]+)");
    private static final Pattern URL_ATTR = Pattern.compile("(?i)(\\s(?:href|src|action|formaction|data-[\\w-]*url)\\s*=\\s*)(\"[^\"]*\"|'[^']*')");
    private static final Pattern DATA_URI = Pattern.compile("(?i)data:[a-z]+/[a-z0-9.+\\-]+;base64,[A-Za-z0-9+/=]+");
    private static final Pattern EVENT_ATTR = Pattern.compile("(?i)\\son[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*')");
    private static final Pattern STYLE_ATTR = Pattern.compile("(?i)\\sstyle\\s*=\\s*(\"[^\"]*\"|'[^']*')");
    private static final Pattern SPACE = Pattern.compile("[ \\t\\x0B\\f\\r]+");
    private static final Pattern BLANK_LINES = Pattern.compile("\\n\\s*\\n+");

    /** The page's structure and words, without scripts, styles or anything the user or the portal filled in. */
    public static String cleanHtml(String html, int max) {
        if (html == null) return "";
        String s = html;
        // The capture's first line is "<!-- url -->": it goes with the other comments.
        s = SCRIPT.matcher(s).replaceAll("");
        s = STYLE.matcher(s).replaceAll("");
        s = NOSCRIPT.matcher(s).replaceAll("");
        s = COMMENT.matcher(s).replaceAll("");
        s = DATA_URI.matcher(s).replaceAll("data:");
        s = EVENT_ATTR.matcher(s).replaceAll("");
        s = STYLE_ATTR.matcher(s).replaceAll("");
        s = VALUE_ATTR.matcher(s).replaceAll("$1\"\"");
        Matcher m = URL_ATTR.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String v = m.group(2);
            String inner = v.substring(1, v.length() - 1);
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + "\"" + cleanUrl(inner) + "\""));
        }
        m.appendTail(sb);
        s = sb.toString();
        s = scrub(s);
        s = SPACE.matcher(s).replaceAll(" ");
        s = BLANK_LINES.matcher(s).replaceAll("\n");
        s = s.trim();
        if (s.length() > max) s = s.substring(0, max) + "\n<!-- cut: " + (s.length() - max) + " more characters -->";
        return s;
    }

    // ------------------------------------------------------------------ building the report

    /** A random code the user keeps to delete the report later. 10 letters and digits, no look-alikes. */
    public static String newCode(SecureRandom rnd) {
        String abc = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            if (i == 5) sb.append('-');
            sb.append(abc.charAt(rnd.nextInt(abc.length())));
        }
        return sb.toString();
    }

    /** Reads one saved failure folder and returns the report to send, or null if the folder isn't usable. */
    public static JSONObject build(File folder, String code) throws IOException, JSONException {
        File rf = new File(folder, "report.json");
        if (!rf.exists()) return null;
        JSONObject r = new JSONObject(read(rf));
        JSONObject out = new JSONObject();
        out.put("v", 1);
        out.put("code", code);
        out.put("portal", cleanHost(r.optString("portal")));
        out.put("reason", clip(scrub(r.optString("reason")), 200));
        out.put("appVersion", clip(r.optString("appVersion"), 20));
        out.put("android", r.optInt("android"));
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        df.setTimeZone(TimeZone.getTimeZone("UTC"));
        out.put("date", df.format(new Date(r.optLong("time", System.currentTimeMillis()))));
        out.put("startUrl", cleanUrl(r.optString("startUrl")));

        JSONArray rounds = r.optJSONArray("rounds");
        JSONArray cr = new JSONArray();
        if (rounds != null) {
            for (int i = 0; i < rounds.length() && cr.length() < MAX_ROUNDS; i++) {
                JSONObject x = rounds.optJSONObject(i);
                if (x != null) cr.put(cleanRound(x));
            }
        }
        out.put("rounds", cr);

        JSONArray pages = r.optJSONArray("pages");
        JSONArray cp = new JSONArray();
        if (pages != null) {
            for (int i = 0; i < pages.length() && cp.length() < MAX_PAGES; i++) {
                JSONObject p = pages.optJSONObject(i);
                if (p == null) continue;
                File hf = new File(folder, p.optString("file"));
                if (!hf.getName().matches("page-\\d+\\.html") || !hf.exists()) continue;
                JSONObject page = new JSONObject();
                page.put("url", cleanUrl(p.optString("url")));
                page.put("title", clip(scrub(p.optString("title")), 200));
                page.put("html", cleanHtml(read(hf), 30_000));
                cp.put(page);
            }
        }
        out.put("pages", cp);
        fitSize(out);
        return out;
    }

    /** Keeps the report under MAX_BYTES: fewer pages first, then shorter HTML, then fewer rounds. */
    static void fitSize(JSONObject out) throws JSONException {
        JSONArray pages = out.getJSONArray("pages");
        while (bytes(out) > MAX_BYTES && pages.length() > 1) pages.remove(pages.length() - 1);
        if (bytes(out) > MAX_BYTES && pages.length() == 1) {
            JSONObject p = pages.getJSONObject(0);
            String h = p.optString("html");
            int over = bytes(out) - MAX_BYTES;
            int keep = Math.max(0, h.length() - over - 200);
            p.put("html", h.substring(0, keep) + "\n<!-- cut to fit -->");
        }
        JSONArray rounds = out.getJSONArray("rounds");
        while (bytes(out) > MAX_BYTES && rounds.length() > 1) rounds.remove(rounds.length() - 1);
    }

    static int bytes(JSONObject o) {
        return o.toString().getBytes(UTF8).length;
    }

    private static JSONObject cleanRound(JSONObject x) throws JSONException {
        JSONObject o = new JSONObject();
        for (String k : new String[] {"event", "reason", "title", "error"}) {
            if (x.has(k)) o.put(k, clip(scrub(x.optString(k)), 300));
        }
        if (x.has("url")) o.put("url", cleanUrl(x.optString("url")));
        if (x.has("success")) o.put("success", x.optBoolean("success"));
        if (x.has("mustStop")) o.put("mustStop", x.optBoolean("mustStop"));
        if (x.has("replayed")) o.put("replayed", x.optBoolean("replayed"));
        JSONArray acts = x.optJSONArray("actions");
        if (acts != null) {
            JSONArray ca = new JSONArray();
            for (int i = 0; i < acts.length() && i < 20; i++) {
                JSONObject a = acts.optJSONObject(i);
                if (a == null) continue;
                JSONObject c = new JSONObject();
                String type = a.optString("type");
                c.put("type", type);
                if (a.has("kind")) c.put("kind", clip(a.optString("kind"), 30));
                JSONObject d = a.optJSONObject("d");
                // A fill's text is what was typed: only its kind is sent.
                if (d != null) c.put("el", cleanDescriptor(d, !"fill".equals(type) && !"select".equals(type)));
                ca.put(c);
            }
            o.put("actions", ca);
        }
        JSONObject clicked = x.optJSONObject("clicked");
        if (clicked != null) o.put("clicked", cleanDescriptor(clicked, true));
        JSONArray cand = x.optJSONArray("candidates");
        if (cand != null) {
            JSONArray cc = new JSONArray();
            for (int i = 0; i < cand.length() && i < 6; i++) {
                JSONObject c = cand.optJSONObject(i);
                if (c == null) continue;
                cc.put(new JSONObject().put("s", c.optInt("s")).put("tag", clip(c.optString("tag"), 20))
                        .put("text", clip(scrub(c.optString("text")), 80)));
            }
            o.put("candidates", cc);
        }
        JSONArray bl = x.optJSONArray("blockers");
        if (bl != null) {
            JSONArray cb = new JSONArray();
            for (int i = 0; i < bl.length() && i < 6; i++) {
                JSONObject b = bl.optJSONObject(i);
                if (b == null) continue;
                cb.put(new JSONObject().put("kind", clip(b.optString("kind"), 20)).put("label", clip(scrub(b.optString("label")), 80)));
            }
            o.put("blockers", cb);
        }
        return o;
    }

    private static JSONObject cleanDescriptor(JSONObject d, boolean keepText) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("tag", clip(d.optString("tag"), 20));
        o.put("type", clip(d.optString("type"), 20));
        o.put("name", clip(scrub(d.optString("name")), 60));
        o.put("id", clip(scrub(d.optString("id")), 60));
        if (keepText) o.put("text", clip(scrub(d.optString("text")), 80));
        return o;
    }

    static String cleanHost(String host) {
        if (host == null) return "";
        String h = host.toLowerCase(Locale.ROOT).trim();
        return h.matches("[a-z0-9.\\-]{1,253}") ? (IPV4.matcher(h).matches() ? "[ip]" : h) : "";
    }

    static String clip(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }

    private static String read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 4_000_000)];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            return new String(b, 0, off, UTF8);
        }
    }
}

package com.captiveautologin;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Keeps a copy of every login page the app couldn't get through, so the solver can be improved later.
 * Each failure is a folder in the app's private storage:
 *   report.json        when, which network, why it stopped, and what the solver saw and did each round
 *   page-N.html        the live HTML of each page reached, shadow DOM included (frames: page-N-frame-M.html)
 *   page-N.json        that page's form state, stylesheets, scripts, cookies and storage, and what it sent
 *   page-N-style-M.css stylesheet text the page let us read
 *   page-N.jpg         a picture of the page, when the WebView could draw one
 *   requests.json      every request the page made, in order
 *   resources.json     the page's own files (scripts, styles, images...) and where each was saved in res/
 *   manual-steps.json  added if you then finished the login by hand: what you tapped and typed (no passwords)
 * Passwords are never stored. Nothing leaves the phone unless you export it.
 */
public final class FailureLog {
    private static final int KEEP = 30;
    private static final int KEEP_FILES = 10; // only the newest reports keep the downloaded page files
    private static final long MANUAL_MATCH_MS = 48L * 3600_000;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private FailureLog() { }

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "failures");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static void record(final Context ctx, final String portalKey, final String ssid, final String startUrl,
                              final String reason, final JSONArray rounds, final List<JSONObject> pages,
                              final List<JSONObject> requests, final android.net.Network network, final String userAgent) {
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String host = portalKey == null ? "unknown" : portalKey.replaceAll("[^A-Za-z0-9.-]", "_");
                    String name = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + "_" + host;
                    File f = new File(dir(app), name);
                    f.mkdirs();
                    JSONObject report = new JSONObject();
                    report.put("time", System.currentTimeMillis());
                    report.put("portal", portalKey == null ? "" : portalKey);
                    report.put("ssid", ssid == null ? "" : ssid);
                    report.put("startUrl", startUrl);
                    report.put("reason", reason);
                    report.put("appVersion", versionName(app));
                    report.put("android", android.os.Build.VERSION.SDK_INT);
                    if (!Notifier.chipState.isEmpty()) report.put("statusChip", Notifier.chipState);
                    report.put("rounds", rounds);
                    JSONArray pageList = new JSONArray();
                    for (int i = 0; i < pages.size(); i++) {
                        JSONObject p = pages.get(i);
                        String file = "page-" + (i + 1) + ".html";
                        write(new File(f, file), p.optString("html"));
                        JSONObject meta = new JSONObject().put("file", file)
                                .put("url", p.optString("url")).put("title", p.optString("title"));
                        writePageData(f, i + 1, p, meta);
                        JSONArray frames = p.optJSONArray("frames");
                        if (frames != null) {
                            JSONArray frameFiles = new JSONArray();
                            for (int j = 0; j < frames.length(); j++) {
                                String ff = "page-" + (i + 1) + "-frame-" + (j + 1) + ".html";
                                write(new File(f, ff), frames.optString(j));
                                frameFiles.put(ff);
                            }
                            meta.put("frames", frameFiles);
                        }
                        pageList.put(meta);
                    }
                    report.put("pages", pageList);
                    write(new File(f, "report.json"), report.toString(2));
                    ReportSender.onFailureSaved(app, f); // only if the user chose "Send automatically"
                    if (requests != null && !requests.isEmpty()) {
                        write(new File(f, "requests.json"), new JSONArray(requests).toString(2));
                        // Last: this waits on the network, and the report above is already safe.
                        JSONArray res = PageBundle.download(app, network, userAgent, requests, pages, new File(f, "res"));
                        if (res.length() > 0) write(new File(f, "resources.json"), res.toString(2));
                    }
                    prune(app);
                } catch (JSONException | IOException e) {
                    new Store(app).log("Couldn't save the failed page: " + e.getMessage());
                }
            }
        }).start();
    }

    /** After a manual finish, add what the user did to the newest failure for that portal. */
    public static void attachManualSteps(Context ctx, String portalKey, JSONObject steps) {
        if (portalKey == null || steps == null || steps.length() == 0) return;
        for (File f : folders(ctx)) {
            JSONObject r = report(f);
            if (r == null) continue;
            if (System.currentTimeMillis() - r.optLong("time") > MANUAL_MATCH_MS) break;
            if (portalKey.equals(r.optString("portal"))) {
                try { write(new File(f, "manual-steps.json"), steps.toString(2)); } catch (Exception ignored) { }
                return;
            }
        }
    }

    public static int count(Context ctx) { return folders(ctx).length; }

    /** Saved failure reports, newest first. Each has an extra "manual" flag when the user's steps were saved. */
    public static java.util.List<JSONObject> reports(Context ctx) {
        java.util.List<JSONObject> out = new java.util.ArrayList<JSONObject>();
        for (File f : folders(ctx)) {
            JSONObject r = report(f);
            if (r == null) continue;
            try {
                r.put("manual", new File(f, "manual-steps.json").exists());
                r.put("folder", f.getName());
            } catch (Exception ignored) { }
            out.add(r);
        }
        return out;
    }

    public static String describe(Context ctx) {
        File[] fs = folders(ctx);
        if (fs.length == 0) return ctx.getString(R.string.failures_none);
        SimpleDateFormat df = new SimpleDateFormat("d MMM HH:mm", Locale.getDefault());
        StringBuilder sb = new StringBuilder();
        for (File f : fs) {
            JSONObject r = report(f);
            if (r == null) continue;
            String ssid = r.optString("ssid"), portal = r.optString("portal");
            sb.append("• ").append(df.format(new Date(r.optLong("time")))).append("  ")
                    .append(ssid.isEmpty() ? portal : ssid + " (" + portal + ")")
                    .append("\n   ").append(r.optString("reason"));
            if (new File(f, "manual-steps.json").exists()) sb.append("\n   (your steps to finish it were saved too)");
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    /** Writes every saved failure into one zip. */
    public static int exportZip(Context ctx, OutputStream os) throws IOException {
        File[] fs = folders(ctx);
        ZipOutputStream zip = new ZipOutputStream(os);
        byte[] buf = new byte[16384];
        for (File f : fs) addToZip(zip, f, f.getName(), buf);
        zip.finish();
        zip.flush();
        return fs.length;
    }

    private static void addToZip(ZipOutputStream zip, File dir, String prefix, byte[] buf) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files);
        for (File file : files) {
            String name = prefix + "/" + file.getName();
            if (file.isDirectory()) { addToZip(zip, file, name, buf); continue; }
            zip.putNextEntry(new ZipEntry(name));
            try (InputStream in = new FileInputStream(file)) {
                int n;
                while ((n = in.read(buf)) > 0) zip.write(buf, 0, n);
            }
            zip.closeEntry();
        }
    }

    public static void deleteAll(Context ctx) {
        for (File f : folders(ctx)) deleteTree(f);
    }

    // ------------------------------------------------------------------ helpers

    /** page-N.json (everything the snapshot has besides the HTML), its stylesheets and its picture. */
    private static void writePageData(File f, int n, JSONObject p, JSONObject meta) throws JSONException, IOException {
        JSONObject data = new JSONObject();
        java.util.Iterator<String> keys = p.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            if (k.equals("html") || k.equals("frames") || k.equals("screenshot")) continue;
            data.put(k, p.get(k));
        }
        JSONArray styles = data.optJSONArray("styles");
        if (styles != null) {
            for (int j = 0; j < styles.length(); j++) {
                JSONObject st = styles.optJSONObject(j);
                if (st == null || st.isNull("text") || st.optString("text").isEmpty()) { if (st != null) st.remove("text"); continue; }
                String css = "page-" + n + "-style-" + (j + 1) + ".css";
                write(new File(f, css), (st.optString("href").isEmpty() ? "" : "/* " + st.optString("href") + " */\n") + st.optString("text"));
                st.remove("text");
                st.put("file", css);
            }
        }
        if (data.length() > 0) {
            write(new File(f, "page-" + n + ".json"), data.toString(2));
            meta.put("data", "page-" + n + ".json");
        }
        String shot = p.optString("screenshot");
        if (!shot.isEmpty()) {
            try (OutputStream os = new FileOutputStream(new File(f, "page-" + n + ".jpg"))) {
                os.write(android.util.Base64.decode(shot, android.util.Base64.DEFAULT));
                meta.put("screenshot", "page-" + n + ".jpg");
            } catch (IllegalArgumentException ignored) { }
        }
    }

    /** The saved failure folder with this name, or null. */
    static File folder(Context ctx, String name) {
        if (name == null || !name.matches("[A-Za-z0-9._-]+")) return null;
        File f = new File(dir(ctx), name);
        return f.isDirectory() ? f : null;
    }

    private static File[] folders(Context ctx) {
        File[] fs = dir(ctx).listFiles();
        if (fs == null) return new File[0];
        Arrays.sort(fs, new Comparator<File>() {
            @Override public int compare(File a, File b) { return b.getName().compareTo(a.getName()); }
        });
        return fs;
    }

    private static JSONObject report(File f) {
        File r = new File(f, "report.json");
        if (!r.exists()) return null;
        try (InputStream in = new FileInputStream(r)) {
            byte[] b = new byte[(int) Math.min(r.length(), 4_000_000)];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            return new JSONObject(new String(b, 0, off, UTF8));
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    private static void prune(Context ctx) {
        File[] fs = folders(ctx);
        for (int i = KEEP; i < fs.length; i++) deleteTree(fs[i]);
        for (int i = KEEP_FILES; i < Math.min(KEEP, fs.length); i++) deleteTree(new File(fs[i], "res"));
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private static void write(File f, String s) throws IOException {
        try (OutputStream o = new FileOutputStream(f)) { o.write((s == null ? "" : s).getBytes(UTF8)); }
    }

    private static String versionName(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }
}

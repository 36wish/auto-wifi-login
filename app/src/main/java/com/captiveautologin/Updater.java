package com.captiveautologin;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Settings > Check for updates. Each GitHub build publishes a release tagged v{name}-{code}
 * (for example v1.27-128) with the APK attached. This asks GitHub for the newest release, and if
 * its version code is higher than the installed one, downloads the APK and hands it to Android's
 * installer. Android shows its own confirmation, and only installs it over this app if it carries
 * the same signing key.
 */
final class Updater {
    static final String REPO = "36wish/auto-wifi-login";
    private static final String LATEST = "https://api.github.com/repos/" + REPO + "/releases/latest";
    static final String ACTION_DONE = "com.captiveautologin.UPDATE_INSTALLED";

    private Updater() { }

    /** What the newest release offers. */
    static final class Release {
        String name;      // "1.27"
        long code;        // 128
        String apkUrl;    // browser_download_url of the .apk asset
        long size;
    }

    /** Version code from a tag like "v1.27-128". -1 if the tag doesn't have one. */
    static long codeFromTag(String tag) {
        if (tag == null) return -1;
        int dash = tag.lastIndexOf('-');
        if (dash < 0 || dash == tag.length() - 1) return -1;
        try { return Long.parseLong(tag.substring(dash + 1)); } catch (NumberFormatException e) { return -1; }
    }

    /** Version name from a tag like "v1.27-128". */
    static String nameFromTag(String tag) {
        if (tag == null) return "";
        String t = tag.startsWith("v") ? tag.substring(1) : tag;
        int dash = t.lastIndexOf('-');
        return dash > 0 ? t.substring(0, dash) : t;
    }

    /** Reads GitHub's answer for the latest release. Null if it has no APK or no version code. */
    static Release parse(String json) {
        try {
            JSONObject o = new JSONObject(json);
            Release r = new Release();
            String tag = o.optString("tag_name");
            r.code = codeFromTag(tag);
            r.name = nameFromTag(tag);
            JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String n = a.optString("name");
                    String u = a.optString("browser_download_url");
                    if (n.toLowerCase(java.util.Locale.ROOT).endsWith(".apk") && u.startsWith("https://github.com/" + REPO + "/")) {
                        r.apkUrl = u;
                        r.size = a.optLong("size");
                        break;
                    }
                }
            }
            return r.code > 0 && r.apkUrl != null ? r : null;
        } catch (Exception e) {
            return null;
        }
    }

    static String installedName(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException e) { return ""; }
    }

    static long installedCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ the button

    /** Main thread. Checks, asks, downloads and installs. status shows progress under the row. */
    static void check(final Activity a, final TextView status) {
        final Handler main = new Handler(Looper.getMainLooper());
        final CharSequence before = status.getText();
        status.setVisibility(android.view.View.VISIBLE);
        status.setText(R.string.update_checking);
        new Thread(new Runnable() {
            @Override public void run() {
                Release r = null;
                String err = null;
                try {
                    r = parse(new String(get(LATEST, 1 << 20), "UTF-8"));
                    if (r == null) err = a.getString(R.string.update_none_found);
                } catch (IOException e) {
                    err = a.getString(R.string.update_failed, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
                final Release rel = r;
                final String error = err;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (a.isFinishing()) return;
                        status.setText(before);
                        if (before.length() == 0) status.setVisibility(android.view.View.GONE);
                        if (error != null) { Toast.makeText(a, error, Toast.LENGTH_LONG).show(); return; }
                        if (rel.code <= installedCode(a)) {
                            Toast.makeText(a, a.getString(R.string.update_up_to_date, installedName(a)), Toast.LENGTH_LONG).show();
                            return;
                        }
                        new AlertDialog.Builder(a)
                                .setTitle(a.getString(R.string.update_available_title, rel.name))
                                .setMessage(R.string.update_available_body)
                                .setPositiveButton(R.string.update_install, new android.content.DialogInterface.OnClickListener() {
                                    @Override public void onClick(android.content.DialogInterface d, int w) { download(a, status, rel); }
                                })
                                .setNegativeButton(R.string.update_not_now, null)
                                .show();
                    }
                });
            }
        }).start();
    }

    private static void download(final Activity a, final TextView status, final Release rel) {
        // Android asks once per app before it lets an app install others.
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(a, R.string.update_allow_installs, Toast.LENGTH_LONG).show();
            try {
                a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + a.getPackageName())));
            } catch (RuntimeException ignored) { }
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        final CharSequence before = status.getText();
        status.setText(a.getString(R.string.update_downloading, rel.name));
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                try {
                    File dir = new File(a.getCacheDir(), "update");
                    dir.mkdirs();
                    File apk = new File(dir, "WiFiAutologin.apk");
                    byte[] data = get(rel.apkUrl, 64 << 20);
                    try (OutputStream os = new FileOutputStream(apk)) { os.write(data); }
                    // Check it is this app, and newer, before handing it to the installer.
                    PackageInfo pi = a.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
                    long code = pi == null ? -1 : (Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode);
                    if (pi == null || !a.getPackageName().equals(pi.packageName)) err = a.getString(R.string.update_bad_file);
                    else if (code <= installedCode(a)) err = a.getString(R.string.update_bad_file);
                    else install(a, apk);
                } catch (IOException | RuntimeException e) {
                    err = a.getString(R.string.update_failed, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
                final String error = err;
                main.post(new Runnable() {
                    @Override public void run() {
                        status.setText(before);
                        if (before.length() == 0) status.setVisibility(android.view.View.GONE);
                        if (error != null && !a.isFinishing()) Toast.makeText(a, error, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    /** Background thread. Hands the APK to Android's package installer, which asks the user. */
    private static void install(Context c, File apk) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        int id = pi.createSession(params);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite("app.apk", 0, apk.length())) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent done = new Intent(c, Result.class).setAction(ACTION_DONE);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent p = PendingIntent.getBroadcast(c, id, done, flags);
            s.commit(p.getIntentSender());
        }
    }

    /** Android reports back here: first that it needs the user's OK, then how the install ended. */
    public static final class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { c.startActivity(confirm); } catch (RuntimeException ignored) { }
                }
                return;
            }
            if (st != PackageInstaller.STATUS_SUCCESS) {
                String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                if (st != PackageInstaller.STATUS_FAILURE_ABORTED) {
                    Toast.makeText(c, c.getString(R.string.update_failed, msg == null ? "status " + st : msg), Toast.LENGTH_LONG).show();
                }
                new Store(c).log("Update didn't install: " + (msg == null ? "status " + st : msg));
            }
        }
    }

    // ------------------------------------------------------------------ network

    /** GET over the phone's normal internet connection, following redirects (GitHub sends the APK from another host). */
    static byte[] get(String url, int max) throws IOException {
        URL u = new URL(url);
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            try {
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", "WiFiAutologin-updater");
                c.setRequestProperty("Accept", url.contains("api.github.com") ? "application/vnd.github+json" : "application/octet-stream");
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null) throw new IOException("redirect without an address");
                    URL next = new URL(u, loc);
                    if (!"https".equals(next.getProtocol())) throw new IOException("refused a non-https redirect");
                    u = next;
                    continue;
                }
                if (code == 404) throw new IOException("no release published yet");
                if (code != 200) throw new IOException("GitHub answered " + code);
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bo.write(buf, 0, n);
                        if (bo.size() > max) throw new IOException("download too large");
                    }
                    return bo.toByteArray();
                }
            } finally {
                c.disconnect();
            }
        }
        throw new IOException("too many redirects");
    }
}

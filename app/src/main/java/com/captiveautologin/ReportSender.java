package com.captiveautologin;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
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
import java.nio.charset.Charset;
import java.security.SecureRandom;

/**
 * Sends cleaned failure reports to the reports service, if the user turned it on.
 *
 * Off by default. "Ask each time": the user taps a failure, sees exactly what will be sent and taps
 * Send. "Send automatically": each new failure is queued as soon as it's saved. Queued reports go
 * out when Android says the internet works (a JobScheduler job with a network condition), are tried
 * again for up to 7 days, and the report code of each sent report is kept so the user can delete it.
 */
final class ReportSender {
    static final String MODE_OFF = "off", MODE_ASK = "ask", MODE_AUTO = "auto";
    private static final int JOB_ID = 4711;
    private static final long KEEP_TRYING_MS = 7L * 24 * 3600_000;
    private static final int MAX_SENT_KEPT = 50;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private ReportSender() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("reports", Context.MODE_PRIVATE);
    }

    /** The service's address, empty until the service is set up (then reporting can't be turned on). */
    static String serviceUrl(Context c) {
        return c.getString(R.string.report_service_url).trim().replaceAll("/+$", "");
    }

    static boolean available(Context c) { return !serviceUrl(c).isEmpty(); }

    static String mode(Context c) {
        return available(c) ? prefs(c).getString("mode", MODE_OFF) : MODE_OFF;
    }

    static void setMode(Context c, String mode) {
        prefs(c).edit().putString("mode", mode).putBoolean("noticeSeen", true).apply();
    }

    static boolean noticeSeen(Context c) { return prefs(c).getBoolean("noticeSeen", false); }

    // ------------------------------------------------------------------ building and queueing

    /** The report as it would be sent, for the preview. Null if the folder can't be read. */
    static JSONObject preview(File folder) {
        try {
            return ReportCleaner.build(folder, "XXXXX-XXXXX");
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    /** Builds the report with a fresh code and puts it in the queue. Returns the code, or null. */
    static String enqueue(Context c, File folder) {
        if (!available(c)) return null;
        try {
            String done = prefs(c).getString("queuedFolders", "");
            if (done.contains("|" + folder.getName() + "|")) return null; // already sent or queued
            String code = ReportCleaner.newCode(new SecureRandom());
            JSONObject r = ReportCleaner.build(folder, code);
            if (r == null) return null;
            File q = queueDir(c);
            File f = new File(q, code + ".json");
            try (OutputStream os = new FileOutputStream(f)) {
                os.write(new JSONObject().put("queued", System.currentTimeMillis()).put("report", r).toString().getBytes(UTF8));
            }
            String list = done.isEmpty() ? "|" : done;
            if (list.length() > 4000) list = "|" + list.substring(list.length() - 3000);
            prefs(c).edit().putString("queuedFolders", list + folder.getName() + "|").apply();
            schedule(c);
            return code;
        } catch (IOException | JSONException e) {
            new Store(c).log("Couldn't prepare a report to send: " + e.getMessage());
            return null;
        }
    }

    /** Called when a failure has just been saved. Queues it only in "Send automatically" mode. */
    static void onFailureSaved(Context c, File folder) {
        if (MODE_AUTO.equals(mode(c))) enqueue(c, folder);
    }

    static File queueDir(Context c) {
        File d = new File(c.getFilesDir(), "report-queue");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static int queued(Context c) {
        File[] fs = queueDir(c).listFiles();
        return fs == null ? 0 : fs.length;
    }

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, Job.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY) // a network Android has checked has internet
                .setBackoffCriteria(15 * 60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(false)
                .build();
        try { js.schedule(job); } catch (RuntimeException ignored) { }
    }

    // ------------------------------------------------------------------ sent reports

    /** Sent reports, newest first: {code, portal, date, stored}. */
    static JSONArray sent(Context c) {
        try { return new JSONArray(prefs(c).getString("sent", "[]")); }
        catch (JSONException e) { return new JSONArray(); }
    }

    private static void rememberSent(Context c, JSONObject report, boolean stored) {
        try {
            JSONArray old = sent(c), now = new JSONArray();
            now.put(new JSONObject().put("code", report.optString("code")).put("portal", report.optString("portal"))
                    .put("date", report.optString("date")).put("stored", stored));
            for (int i = 0; i < old.length() && now.length() < MAX_SENT_KEPT; i++) now.put(old.get(i));
            prefs(c).edit().putString("sent", now.toString()).apply();
        } catch (JSONException ignored) { }
    }

    // ------------------------------------------------------------------ sending

    /** Background thread. Sends everything queued. True when nothing is left to retry. */
    static boolean flush(Context c) {
        if (!available(c)) return true;
        File[] fs = queueDir(c).listFiles();
        if (fs == null) return true;
        boolean retry = false;
        for (File f : fs) {
            JSONObject entry;
            try {
                entry = new JSONObject(read(f));
            } catch (IOException | JSONException e) {
                f.delete();
                continue;
            }
            JSONObject report = entry.optJSONObject("report");
            if (report == null || System.currentTimeMillis() - entry.optLong("queued") > KEEP_TRYING_MS) {
                f.delete(); // stays on the phone as a saved failure for Export
                continue;
            }
            try {
                String[] answer = new String[1];
                int code = post(serviceUrl(c) + "/api/report", report, answer);
                if (code >= 200 && code < 300) {
                    boolean stored = true;
                    try { stored = new JSONObject(answer[0]).optBoolean("stored", true); } catch (JSONException ignored) { }
                    rememberSent(c, report, stored); // not stored: a repeat or already fixed, only counted
                    f.delete();
                    new Store(c).log("Sent the failed login on " + report.optString("portal") + " (code " + report.optString("code") + ")");
                } else if (code == 429 || code >= 500) {
                    retry = true; // busy or down: try later
                } else {
                    f.delete(); // refused as invalid: sending it again won't help
                    new Store(c).log("The reports service refused the report for " + report.optString("portal") + " (" + code + ")");
                }
            } catch (IOException e) {
                retry = true;
            }
        }
        return !retry;
    }

    /** Sends the report. Returns the HTTP status; answer[0] gets the reply's body. */
    private static int post(String url, JSONObject body, String[] answer) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", "WiFiAutologin-reports");
            byte[] b = body.toString().getBytes(UTF8);
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream os = c.getOutputStream()) { os.write(b); }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            answer[0] = "";
            if (in != null) {
                try {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while (bo.size() < 8192 && (n = in.read(buf)) > 0) bo.write(buf, 0, n);
                    answer[0] = new String(bo.toByteArray(), UTF8);
                } finally {
                    in.close();
                }
            }
            return code;
        } finally {
            c.disconnect();
        }
    }

    private static String read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), UTF8);
        }
    }

    /** Runs when Android says the internet works. */
    public static final class Job extends JobService {
        @Override public boolean onStartJob(final JobParameters params) {
            new Thread(new Runnable() {
                @Override public void run() {
                    boolean done = flush(Job.this);
                    jobFinished(params, !done);
                }
            }).start();
            return true;
        }

        @Override public boolean onStopJob(JobParameters params) { return true; }
    }
}

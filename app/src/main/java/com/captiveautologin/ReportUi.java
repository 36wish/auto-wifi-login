package com.captiveautologin;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;

/** Settings and dialogs for sending failed logins to the reports service. */
final class ReportUi {
    private ReportUi() { }

    static String subtitle(Context c) {
        if (!ReportSender.available(c)) return c.getString(R.string.reports_unavailable);
        String mode = ReportSender.mode(c);
        String s = c.getString(ReportSender.MODE_AUTO.equals(mode) ? R.string.reports_auto
                : ReportSender.MODE_ASK.equals(mode) ? R.string.reports_ask : R.string.reports_off);
        int q = ReportSender.queued(c);
        return q > 0 ? s + " · " + c.getString(R.string.reports_queued_count, q) : s;
    }

    /** The settings row: pick Off, Ask me each time or Send automatically. Shows what's sent first. */
    static void choose(final Activity a, final Runnable changed) {
        if (!ReportSender.available(a)) {
            Toast.makeText(a, R.string.reports_unavailable_toast, Toast.LENGTH_LONG).show();
            return;
        }
        if (!ReportSender.noticeSeen(a)) {
            notice(a, new Runnable() { @Override public void run() { pick(a, changed); } });
            return;
        }
        pick(a, changed);
    }

    private static void pick(final Activity a, final Runnable changed) {
        final String[] modes = {ReportSender.MODE_OFF, ReportSender.MODE_ASK, ReportSender.MODE_AUTO};
        String[] labels = {a.getString(R.string.reports_mode_off), a.getString(R.string.reports_ask), a.getString(R.string.reports_auto)};
        int now = 0;
        for (int i = 0; i < modes.length; i++) if (modes[i].equals(ReportSender.mode(a))) now = i;
        new AlertDialog.Builder(a)
                .setTitle(R.string.reports_choose)
                .setSingleChoiceItems(labels, now, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        ReportSender.setMode(a, modes[w]);
                        d.dismiss();
                        changed.run();
                    }
                })
                .setNeutralButton(R.string.reports_what, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { notice(a, null); }
                })
                // Deleting a report by its code is switched off for now; bring this back with the service's /delete page.
                // .setNegativeButton(R.string.reports_sent_list, new DialogInterface.OnClickListener() {
                //     @Override public void onClick(DialogInterface d, int w) { sentList(a); }
                // })
                .show();
    }

    private static void notice(final Activity a, final Runnable then) {
        AlertDialog.Builder b = new AlertDialog.Builder(a)
                .setTitle(R.string.reports_notice_title)
                .setMessage(R.string.reports_notice);
        if (then != null) {
            b.setNegativeButton(R.string.btn_cancel, null);
            b.setPositiveButton(R.string.btn_continue_reports, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { then.run(); }
            });
        } else {
            b.setPositiveButton(android.R.string.ok, null);
        }
        b.show();
    }

    /** The sent reports with their codes and the delete page. Not shown while deleting by code is switched off. */
    @SuppressWarnings("unused")
    private static void sentList(final Activity a) {
        JSONArray sent = ReportSender.sent(a);
        final String site = ReportSender.serviceUrl(a) + "/delete";
        if (sent.length() == 0) {
            Toast.makeText(a, R.string.reports_none_sent, Toast.LENGTH_LONG).show();
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sent.length(); i++) {
            JSONObject s = sent.optJSONObject(i);
            if (s == null) continue;
            sb.append(s.optString("code")).append("  ").append(s.optString("portal")).append(", ").append(s.optString("date"));
            if (!s.optBoolean("stored", true)) sb.append(" ").append(a.getString(R.string.reports_counted_only));
            sb.append('\n');
        }
        new AlertDialog.Builder(a)
                .setTitle(R.string.reports_sent_list)
                .setMessage(a.getString(R.string.reports_sent_body, site, sb.toString().trim()))
                .setNegativeButton(android.R.string.ok, null)
                .setPositiveButton(R.string.reports_open_site, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(site))); } catch (Exception ignored) { }
                    }
                })
                .show();
    }

    /** Tapping a saved failure: show exactly what would be sent, and send it on Send. */
    static void offerSend(final Activity a, final String folderName, final Runnable changed) {
        if (!ReportSender.available(a)) {
            Toast.makeText(a, R.string.reports_unavailable_toast, Toast.LENGTH_LONG).show();
            return;
        }
        final File f = FailureLog.folder(a, folderName);
        if (f == null) return;
        JSONObject r = ReportSender.preview(f);
        if (r == null) return;
        String shown;
        try { shown = r.toString(1).replace("\\/", "/"); } catch (JSONException e) { shown = r.toString(); }
        TextView tv = new TextView(a);
        int pad = Ui.dp(a, 20);
        tv.setPadding(pad, pad / 2, pad, pad / 2);
        tv.setTextIsSelectable(true);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextSize(11);
        tv.setText(a.getString(R.string.reports_preview_body, r.optString("portal"),
                Math.max(1, ReportCleaner.bytes(r) / 1024)) + "\n\n" + shown);
        ScrollView sv = new ScrollView(a);
        sv.addView(tv);
        new AlertDialog.Builder(a)
                .setTitle(R.string.reports_preview_title)
                .setView(sv)
                .setNegativeButton(R.string.btn_cancel, null)
                .setNeutralButton(R.string.reports_what, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { notice(a, null); }
                })
                .setPositiveButton(R.string.btn_send, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (!ReportSender.noticeSeen(a)) ReportSender.setMode(a, ReportSender.MODE_ASK);
                        String code = ReportSender.enqueue(a, f);
                        Toast.makeText(a, code == null ? a.getString(R.string.reports_already)
                                : a.getString(R.string.reports_queued), Toast.LENGTH_LONG).show();
                        // With deleting by code back on: a.getString(R.string.reports_queued_code, code)
                        if (changed != null) changed.run();
                    }
                })
                .show();
    }
}

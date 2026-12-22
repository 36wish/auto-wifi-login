package com.captiveautologin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.Network;
import android.os.Build;
import android.os.Bundle;

final class Notifier {
    static final String CH_WATCH = "watch_quiet";
    static final String CH_WATCH_OLD = "watch";
    static final String CH_ACTIVITY_OLD = "signing_in";
    static final String CH_ACTIVITY = "signing_in_v2";
    static final String CH_RESULT = "result";
    static final String CH_NEEDS_YOU = "needs_you";
    static final int ID_WATCH = 1;
    static final int ID_RESULT = 2;
    static final int ID_NEEDS_YOU = 3;
    static final int ID_ACTIVITY = 4;

    private Notifier() { }

    static void createChannels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        // A fresh channel id, so the watcher starts minimised even if the old channel was changed.
        nm.deleteNotificationChannel(CH_WATCH_OLD);
        NotificationChannel watch = new NotificationChannel(CH_WATCH, c.getString(R.string.ch_watch), NotificationManager.IMPORTANCE_MIN);
        watch.setDescription(c.getString(R.string.ch_watch_desc));
        watch.setShowBadge(false);
        watch.setSound(null, null);
        watch.enableVibration(false);
        nm.createNotificationChannel(watch);
        // DEFAULT, not LOW: a LOW channel is "silent", and silent notifications never get a
        // status bar icon or Live Update chip. Sound and vibration are off, so it stays quiet.
        // Channel importance can't be raised after creation, hence the new id.
        nm.deleteNotificationChannel(CH_ACTIVITY_OLD);
        NotificationChannel act = new NotificationChannel(CH_ACTIVITY, c.getString(R.string.ch_activity), NotificationManager.IMPORTANCE_DEFAULT);
        act.setDescription(c.getString(R.string.ch_activity_desc));
        act.setShowBadge(false);
        act.setSound(null, null);
        act.enableVibration(false);
        nm.createNotificationChannel(act);
        // Creating a channel that exists only updates its name and description, so renames reach old installs.
        NotificationChannel result = new NotificationChannel(CH_RESULT, c.getString(R.string.ch_result), NotificationManager.IMPORTANCE_LOW);
        result.setDescription(c.getString(R.string.ch_result_desc));
        nm.createNotificationChannel(result);
        NotificationChannel needs = new NotificationChannel(CH_NEEDS_YOU, c.getString(R.string.ch_needs_you), NotificationManager.IMPORTANCE_HIGH);
        needs.setDescription(c.getString(R.string.ch_needs_you_desc));
        nm.createNotificationChannel(needs);
    }

    /** The watcher's last text, to put it back after the Logging in notification borrowed the service. */
    private static volatile String lastWatchText;

    static Notification watching(Context c, String text) {
        lastWatchText = text;
        PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c, CH_WATCH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_SECRET);
        return b.build();
    }

    static void update(Context c, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(ID_WATCH, watching(c, text));
    }

    /** Shown only while a login page is being worked on. */
    static void signingIn(Context c, String name) { signingIn(c, name, (String) null); }

    /**
     * step: the chip's text for where the sign-in is now ("Opening", "Filling in", "Sending", "Checking").
     * Null for the first post. Re-posting the same notification only changes its text.
     */
    static void signingIn(Context c, String name, String step) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        // Chip lab: a recipe picked there replaced the default (test K). Switched off with the lab.
        // ChipRecipe recipe = new Store(c).chipRecipe();
        // if (recipe != null) { signingIn(c, name, recipe); return; }
        PendingIntent open = PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c, CH_ACTIVITY)
                // The app's own icon (Chip lab test K). One UI 9 drew no chip at all for the
                // LOG IN text icon, which is a bitmap; with this resource icon the chip shows.
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(c.getString(R.string.signing_in_title, name))
                .setProgress(0, 0, true)
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                // Its own group: otherwise Android bundles it with the watcher notification
                // under an automatic group summary, and a grouped notification gets no chip.
                .setGroup("signing_in");
        if (step != null) b.setContentText(step);
        promote(b, step == null ? c.getString(R.string.signing_in_chip) : step);
        Notification n = b.build();
        nm.notify(ID_ACTIVITY, n);
        if (step == null) checkChipSoon(c, n);
    }

    /**
     * A status bar icon made of up to two short lines of text ("LOG" / "IN"), drawn white on clear
     * like any status bar icon so the system can tint it. Falls back to the normal icon if drawing fails.
     */
    static android.graphics.drawable.Icon textIcon(Context c, String text) {
        try {
            float dp = c.getResources().getDisplayMetrics().density;
            int size = Math.round(24 * dp);
            android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(bm);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setColor(0xFFFFFFFF);
            p.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            String[] lines = text.split("\n");
            int n = Math.min(lines.length, 2);
            // Largest text size that fits every line across and both lines down.
            float ts = size / (n == 1 ? 1.6f : 2.1f);
            for (int i = 0; i < n; i++) {
                p.setTextSize(ts);
                float w = p.measureText(lines[i]);
                if (w > size * 0.98f) ts = ts * size * 0.98f / w;
            }
            p.setTextSize(ts);
            android.graphics.Paint.FontMetrics fm = p.getFontMetrics();
            float lineH = ts * 0.95f;
            float top = (size - lineH * n) / 2f;
            for (int i = 0; i < n; i++) {
                float baseline = top + lineH * i + (lineH - (fm.ascent + fm.descent)) / 2f;
                cv.drawText(lines[i], size / 2f, baseline, p);
            }
            return android.graphics.drawable.Icon.createWithBitmap(bm);
        } catch (Throwable t) {
            return android.graphics.drawable.Icon.createWithResource(c, R.drawable.ic_stat);
        }
    }

    /**
     * Android 16 (API 36) can show an ongoing notification as a Live Update: a chip in the
     * status bar with a short text. The app is built against an older SDK, so the two
     * builder methods are looked up at run time. Older phones keep the plain notification.
     */
    static void promote(Notification.Builder b, String chip) {
        if (Build.VERSION.SDK_INT < 36) return;
        try {
            Notification.Builder.class.getMethod("setRequestPromotedOngoing", boolean.class).invoke(b, true);
            java.lang.reflect.Method m;
            try {
                m = Notification.Builder.class.getMethod("setShortCriticalText", String.class);
            } catch (NoSuchMethodException e) {
                m = Notification.Builder.class.getMethod("setShortCriticalText", CharSequence.class);
            }
            m.invoke(b, chip);
            return;
        } catch (Throwable ignored) { }
        try {
            Bundle x = new Bundle();
            x.putBoolean("android.requestPromotedOngoing", true);
            x.putString("android.shortCriticalText", chip);
            b.addExtras(x);
        } catch (Throwable ignored) { }
    }

    /** What Android did with the chip request last time, for the activity log and failure reports. */
    static volatile String chipState = "";

    /** Android 16+: can this app post Live Updates at all (permission and the user's switch)? Null if unknown. */
    static Boolean canPostChip(Context c) {
        if (Build.VERSION.SDK_INT < 36) return null;
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            return (Boolean) NotificationManager.class.getMethod("canPostPromotedNotifications").invoke(nm);
        } catch (Throwable t) { return null; }
    }

    /**
     * Samsung's developer option "Live notifications for all apps", which One UI needs before it shows
     * the chip for apps it hasn't approved. Read from the setting it writes (seen on One UI 9).
     * True or false, or null when it can't be read or this isn't a Samsung phone.
     */
    static final String LIVE_ALL_KEY = "enable_notification_nowbar_test";

    static Boolean liveNotificationsForAllApps(Context c) {
        if (!ChipLab.isSamsung()) return null;
        try {
            String v = android.provider.Settings.Secure.getString(c.getContentResolver(), LIVE_ALL_KEY);
            if (v == null) return devOptionsOn(c) ? null : Boolean.FALSE;
            return "1".equals(v.trim());
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean devOptionsOn(Context c) {
        try {
            return android.provider.Settings.Global.getInt(c.getContentResolver(),
                    android.provider.Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Opens the system page where the user allows Live Updates for this app. Phones differ: Android 16
     * has a per-app page, and Samsung shows a list of the apps it approved instead. False if none opens.
     */
    static boolean openChipSettings(Context c) {
        if (Build.VERSION.SDK_INT < 36) return false;
        java.util.LinkedHashSet<String> actions = new java.util.LinkedHashSet<String>();
        for (String field : new String[]{"ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS", "ACTION_MANAGE_APP_PROMOTED_NOTIFICATIONS"}) {
            try { actions.add((String) android.provider.Settings.class.getField(field).get(null)); }
            catch (Throwable ignored) { }
        }
        actions.add("android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS");
        actions.add("android.settings.MANAGE_APP_PROMOTED_NOTIFICATIONS");
        for (String action : actions) {
            Intent i = new Intent(action)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, c.getPackageName())
                    .setData(android.net.Uri.fromParts("package", c.getPackageName(), null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (c.getPackageManager().resolveActivity(i, 0) == null) {
                i.setData(null);
                if (c.getPackageManager().resolveActivity(i, 0) == null) continue;
            }
            try { c.startActivity(i); return true; } catch (Throwable ignored) { }
        }
        return false;
    }

    private static void checkChipSoon(final Context c, final Notification n) {
        if (Build.VERSION.SDK_INT < 36) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                chipState = ChipLab.describe(ChipLab.inspect(c, ID_ACTIVITY, n));
                // Kept for failure reports only; the activity log doesn't show it.
            }
        }, 1500);
    }

    // ---------------------------------------------------------------- a recipe chosen in the Chip lab

    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private static Runnable ticker;
    /** True while the Logging in notification is the watcher service's own notification. */
    private static volatile boolean borrowedService;

    /**
     * The Logging in notification built from the recipe picked in the Chip lab (Settings, Version
     * tapped seven times). Media recipes start a "now playing" session for as long as it shows, and
     * foreground service recipes swap it in as the watcher service's notification.
     */
    static void signingIn(final Context c, final String name, final ChipRecipe r) {
        final NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        stopTicker();
        final boolean media = r.style == ChipRecipe.STYLE_MEDIA;
        final String chip = r.text.isEmpty() ? c.getString(R.string.signing_in_chip) : r.text;
        final ChipLab.Content k = new ChipLab.Content();
        k.channel = r.importance == NotificationManager.IMPORTANCE_DEFAULT ? CH_ACTIVITY : ChipLab.channel(c, r.importance);
        k.chipText = chip;
        k.iconText = c.getString(R.string.signing_in_icon);
        k.group = "signing_in";
        k.start = System.currentTimeMillis();
        k.end = k.start + 10 * 60_000;
        k.open = PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        if (r.style == ChipRecipe.STYLE_CALL) { k.stop = k.open; k.stopLabel = c.getString(R.string.lab_open); }
        final String baseTitle = media ? chip : c.getString(R.string.signing_in_title, name);
        k.title = baseTitle;
        k.body = media ? name : null;
        if (media) {
            k.media = ChipLab.REAL_MEDIA.start(c, r, k.title, name, k.end - k.start, 0, null);
        }
        Notification n = ChipLab.build(c, r, k);
        boolean asService = (r.fgs != ChipRecipe.FGS_NONE || r.style == ChipRecipe.STYLE_CALL) && c instanceof Service;
        try {
            if (asService) {
                ((Service) c).startForeground(ID_ACTIVITY, n);
                borrowedService = true;
            } else {
                nm.notify(ID_ACTIVITY, n);
            }
        } catch (RuntimeException e) {
            new Store(c).log("Logging in notification (" + r.id + ") failed: " + e);
            if (asService) try { nm.notify(ID_ACTIVITY, n); } catch (RuntimeException ignored) { }
        }
        checkChipSoon(c, n);
        if (r.tick) {
            ticker = new Runnable() {
                @Override public void run() {
                    long now = System.currentTimeMillis();
                    long s = (now - k.start) / 1000;
                    k.title = baseTitle + " " + (s / 60) + ":" + String.format(java.util.Locale.ROOT, "%02d", s % 60);
                    k.notes.clear();
                    if (media) ChipLab.REAL_MEDIA.update(r, k.title, name, k.end - k.start, now - k.start);
                    try {
                        Notification next = ChipLab.build(c, r, k);
                        if (borrowedService && c instanceof Service) ((Service) c).startForeground(ID_ACTIVITY, next);
                        else nm.notify(ID_ACTIVITY, next);
                    } catch (RuntimeException ignored) { }
                    main.postDelayed(this, 1000);
                }
            };
            main.postDelayed(ticker, 1000);
        }
    }

    private static void stopTicker() {
        if (ticker != null) main.removeCallbacks(ticker);
        ticker = null;
    }

    static void cancelSigningIn(Context c) { cancelSigningIn(c, true); }

    /** restoreWatcher: false when the watcher service is stopping anyway. */
    static void cancelSigningIn(Context c, boolean restoreWatcher) {
        stopTicker();
        if (borrowedService && c instanceof Service) {
            borrowedService = false;
            if (restoreWatcher) {
                try {
                    String text = lastWatchText != null ? lastWatchText : c.getString(R.string.watching_idle);
                    ((Service) c).startForeground(ID_WATCH, watching(c, text));
                } catch (RuntimeException ignored) { }
            }
        }
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(ID_ACTIVITY);
        ChipLab.REAL_MEDIA.stop(c);
    }

    static void success(Context c, String name) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.cancel(ID_NEEDS_YOU);
        Notification n = new Notification.Builder(c, CH_RESULT)
                .setSmallIcon(R.drawable.ic_thumb_up)
                .setContentTitle(c.getString(R.string.signed_in_title, name))
                .setAutoCancel(true)
                .setTimeoutAfter(15_000)
                .build();
        nm.notify(ID_RESULT, n);
    }

    static void needsYou(Context c, Network network, String url, String name, String reason) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        Intent i = new Intent(c, PortalActivity.class)
                .putExtra(PortalActivity.EXTRA_NETWORK, network)
                .putExtra(PortalActivity.EXTRA_URL, url)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, 1, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String line = reason == null || reason.isEmpty()
                ? c.getString(R.string.needs_you_title_plain, name)
                : c.getString(R.string.needs_you_title, name, reason);
        Notification n = new Notification.Builder(c, CH_NEEDS_YOU)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(line)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify(ID_NEEDS_YOU, n);
    }

    static void cancelNeedsYou(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(ID_NEEDS_YOU);
    }
}

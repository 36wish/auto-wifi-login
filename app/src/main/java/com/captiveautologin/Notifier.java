package com.captiveautologin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Network;
import android.os.Build;
import android.os.Bundle;

final class Notifier {
    static final String CH_WATCH = "watch_quiet";
    static final String CH_WATCH_OLD = "watch";
    static final String CH_ACTIVITY = "signing_in";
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
        watch.setShowBadge(false);
        watch.setSound(null, null);
        watch.enableVibration(false);
        nm.createNotificationChannel(watch);
        NotificationChannel act = new NotificationChannel(CH_ACTIVITY, c.getString(R.string.ch_activity), NotificationManager.IMPORTANCE_LOW);
        act.setShowBadge(false);
        nm.createNotificationChannel(act);
        nm.createNotificationChannel(new NotificationChannel(CH_RESULT, c.getString(R.string.ch_result), NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CH_NEEDS_YOU, c.getString(R.string.ch_needs_you), NotificationManager.IMPORTANCE_HIGH));
    }

    static Notification watching(Context c, String text) {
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
    static void signingIn(Context c, String name) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        PendingIntent open = PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c, CH_ACTIVITY)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(c.getString(R.string.signing_in_title, name))
                .setProgress(0, 0, true)
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS);
        promote(b, c.getString(R.string.signing_in_chip));
        nm.notify(ID_ACTIVITY, b.build());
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

    static void cancelSigningIn(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(ID_ACTIVITY);
    }

    static void success(Context c, String name) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.cancel(ID_NEEDS_YOU);
        Notification n = new Notification.Builder(c, CH_RESULT)
                .setSmallIcon(R.drawable.ic_stat)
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

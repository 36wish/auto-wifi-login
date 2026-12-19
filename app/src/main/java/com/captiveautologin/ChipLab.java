package com.captiveautologin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Builds notifications from a {@link ChipRecipe}, runs the media session and silent audio some
 * recipes need, checks what Android did with the result, and keeps the Chip lab's results.
 * Used by the Chip lab tests and, when a recipe has been chosen, by the real "Logging in" notification.
 *
 * The app builds against API 34, so Android 16+ calls (Live Updates, ProgressStyle) are looked up at run time.
 */
final class ChipLab {
    private ChipLab() { }

    /** The real app's package. Test builds installed beside it use another one. */
    static final String BASE_PACKAGE = "com.captiveautologin";
    static final String CH_PREFIX = "chiplab_imp";
    static final String GROUP_TEST = "chiplab";
    static final String EXTRA_PROMOTED = "android.requestPromotedOngoing";
    static final String EXTRA_SHORT_TEXT = "android.shortCriticalText";
    static final String SAMSUNG = "android.ongoingActivityNoti.";
    private static final String PREFS_RESULTS = "chiplab_results";
    private static final int MAX_RESULTS = 60;

    // ------------------------------------------------------------------ channels

    /** A channel per importance, since a channel's importance can't be raised once it exists. */
    static String channel(Context c, int importance) {
        String id = CH_PREFIX + importance;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(id,
                    c.getString(R.string.lab_channel, ChipRecipe.importanceName(importance)), importance);
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setShowBadge(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
        return id;
    }

    // ------------------------------------------------------------------ building

    /** What to put in one notification built from a recipe. */
    static final class Content {
        String channel;
        String title;
        String body;
        String chipText;
        String iconText;
        String group;
        long start;
        long end;
        PendingIntent open;
        PendingIntent stop;
        String stopLabel;
        MediaSession.Token media;
        /** Problems met while building, such as an API this phone doesn't have. */
        final List<String> notes = new ArrayList<String>();
    }

    static Notification build(Context c, ChipRecipe r, Content k) {
        Notification.Builder b = new Notification.Builder(c, k.channel)
                .setContentTitle(k.title)
                .setOnlyAlertOnce(true)
                .setOngoing(r.ongoing)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (k.body != null && !k.body.isEmpty()) b.setContentText(k.body);
        if (k.open != null) b.setContentIntent(k.open);
        if (r.textIcon && k.iconText != null) b.setSmallIcon(Notifier.textIcon(c, k.iconText));
        else b.setSmallIcon(R.drawable.ic_stat);
        if (!r.category.isEmpty()) b.setCategory(r.category);
        if (r.ownGroup && k.group != null) b.setGroup(k.group);
        if (r.colorized) b.setColorized(true).setColor(c.getColor(R.color.md_primary));

        boolean addStop = k.stop != null;
        switch (r.style) {
            case ChipRecipe.STYLE_BIGTEXT:
                b.setStyle(new Notification.BigTextStyle().bigText(k.body == null ? k.title : k.body));
                break;
            case ChipRecipe.STYLE_PROGRESS_BAR:
                if (r.tick) b.setProgress(100, percent(k), false); else b.setProgress(0, 0, true);
                break;
            case ChipRecipe.STYLE_PROGRESS:
                Notification.Style ps = progressStyle(r.tick ? percent(k) : -1);
                if (ps != null) b.setStyle(ps);
                else { k.notes.add("ProgressStyle needs Android 16; used a progress bar"); b.setProgress(0, 0, true); }
                break;
            case ChipRecipe.STYLE_MEDIA:
                Notification.MediaStyle ms = new Notification.MediaStyle();
                if (k.media != null) ms.setMediaSession(k.media);
                else k.notes.add("no media session");
                if (addStop) {
                    b.addAction(new Notification.Action.Builder(
                            Icon.createWithResource(c, R.drawable.ic_close), k.stopLabel, k.stop).build());
                    ms.setShowActionsInCompactView(0);
                    addStop = false;
                }
                b.setStyle(ms);
                break;
            case ChipRecipe.STYLE_CALL:
                if (Build.VERSION.SDK_INT >= 31 && k.stop != null) {
                    android.app.Person who = new android.app.Person.Builder()
                            .setName(k.chipText == null || k.chipText.isEmpty() ? k.title : k.chipText)
                            .setImportant(true).build();
                    b.setStyle(Notification.CallStyle.forOngoingCall(who, k.stop));
                    addStop = false; // CallStyle draws its own hang up button
                } else {
                    k.notes.add("CallStyle needs Android 12; posted without a style");
                }
                break;
            default:
                break;
        }

        switch (r.chip) {
            case ChipRecipe.CHIP_SHORT_TEXT:
                b.setShowWhen(false);
                if (!setShortCriticalText(b, k.chipText)) k.notes.add("setShortCriticalText isn't on this phone; put it in extras");
                break;
            case ChipRecipe.CHIP_CHRONO_UP:
                b.setWhen(k.start).setShowWhen(true).setUsesChronometer(true);
                break;
            case ChipRecipe.CHIP_CHRONO_DOWN:
                b.setWhen(k.end).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true);
                break;
            case ChipRecipe.CHIP_WHEN:
                b.setWhen(k.end).setShowWhen(true);
                break;
            default:
                b.setShowWhen(false);
                break;
        }

        if (addStop) {
            b.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(c, R.drawable.ic_close), k.stopLabel, k.stop).build());
        }
        if (r.promote && !requestPromoted(b)) k.notes.add("setRequestPromotedOngoing isn't on this phone; put it in extras");

        Bundle x = new Bundle();
        if (r.samsungAutomation) {
            // Read by One UI 8.5+ SystemUI (NotificationEntry.isAutomation). Must not be combined with
            // ongoingActivityNoti.style, which sends the notification down the allowlisted lane instead.
            x.putBoolean(SAMSUNG + "automation", true);
            x.putString(SAMSUNG + "automationPackage", c.getPackageName());
        }
        if (r.samsungLegacy || r.samsungInfo) {
            // One UI 7 "Live notifications". With style=1 Samsung shows these only for apps on its
            // allowlist; without it, the fields may still feed the chip's "ongoing activity" data.
            if (r.samsungLegacy) x.putInt(SAMSUNG + "style", 1);
            x.putString(SAMSUNG + "primaryInfo", k.title);
            if (k.body != null) x.putString(SAMSUNG + "secondaryInfo", k.body);
            x.putString(SAMSUNG + "chipExpandedText", k.chipText == null ? k.title : k.chipText);
            x.putInt(SAMSUNG + "chipBgColor", c.getColor(R.color.md_primary));
            x.putParcelable(SAMSUNG + "chipIcon", Icon.createWithResource(c, R.drawable.ic_stat));
            x.putString(SAMSUNG + "nowbarPrimaryInfo", k.chipText == null ? k.title : k.chipText);
            if (k.body != null) x.putString(SAMSUNG + "nowbarSecondaryInfo", k.body);
            if (r.tick) {
                x.putInt(SAMSUNG + "progress", percent(k));
                x.putInt(SAMSUNG + "progressMax", 100);
            }
        }
        if (!x.isEmpty()) b.addExtras(x);
        return b.build();
    }

    private static int percent(Content k) {
        long total = Math.max(1, k.end - k.start);
        long done = System.currentTimeMillis() - k.start;
        return (int) Math.max(0, Math.min(100, done * 100 / total));
    }

    /** Android 16's Notification.ProgressStyle. progress < 0: indeterminate. Null below Android 16. */
    private static Notification.Style progressStyle(int progress) {
        if (Build.VERSION.SDK_INT < 36) return null;
        try {
            Class<?> cls = Class.forName("android.app.Notification$ProgressStyle");
            Object s = cls.getConstructor().newInstance();
            if (progress < 0) {
                cls.getMethod("setProgressIndeterminate", boolean.class).invoke(s, true);
            } else {
                try {
                    Class<?> seg = Class.forName("android.app.Notification$ProgressStyle$Segment");
                    Object one = seg.getConstructor(int.class).newInstance(100);
                    List<Object> list = new ArrayList<Object>();
                    list.add(one);
                    cls.getMethod("setProgressSegments", List.class).invoke(s, list);
                } catch (Throwable ignored) { }
                cls.getMethod("setProgress", int.class).invoke(s, progress);
            }
            return (Notification.Style) s;
        } catch (Throwable t) {
            return null;
        }
    }

    /** setRequestPromotedOngoing(true), or the extra it sets on phones without the method. */
    static boolean requestPromoted(Notification.Builder b) {
        if (Build.VERSION.SDK_INT >= 36) {
            try {
                Notification.Builder.class.getMethod("setRequestPromotedOngoing", boolean.class).invoke(b, true);
                return true;
            } catch (Throwable ignored) { }
        }
        Bundle x = new Bundle();
        x.putBoolean(EXTRA_PROMOTED, true);
        b.addExtras(x);
        return Build.VERSION.SDK_INT < 36; // below 16 there is nothing to call, so it's not a problem
    }

    static boolean setShortCriticalText(Notification.Builder b, String text) {
        if (text == null) return true;
        if (Build.VERSION.SDK_INT >= 36) {
            for (Class<?> type : new Class<?>[]{String.class, CharSequence.class}) {
                try {
                    Notification.Builder.class.getMethod("setShortCriticalText", type).invoke(b, text);
                    return true;
                } catch (Throwable ignored) { }
            }
        }
        Bundle x = new Bundle();
        x.putString(EXTRA_SHORT_TEXT, text);
        b.addExtras(x);
        return Build.VERSION.SDK_INT < 36;
    }

    // ------------------------------------------------------------------ media session and silent audio

    /** The Chip lab's media session, kept apart from the real Logging in one so they don't stop each other. */
    static final Media LAB_MEDIA = new Media();
    static final Media REAL_MEDIA = new Media();

    /** A media session that says "now playing", plus optional silent audio. Use on the main thread. */
    static final class Media {
        private MediaSession session;
        private AudioTrack track;
        private AudioFocusRequest focus;

        MediaSession.Token start(Context c, ChipRecipe r, String title, String artist,
                                 long durationMs, long positionMs, final Runnable onStop) {
            if (session == null) {
                session = new MediaSession(c.getApplicationContext(), "WiFiAutologinChip");
                session.setCallback(new MediaSession.Callback() {
                    @Override public void onPause() { if (onStop != null) onStop.run(); }
                    @Override public void onStop() { if (onStop != null) onStop.run(); }
                });
            }
            update(r, title, artist, durationMs, positionMs);
            session.setActive(true);
            if (r.silentAudio) startSilence(c, r.audioFocus);
            return session.getSessionToken();
        }

        void update(ChipRecipe r, String title, String artist, long durationMs, long positionMs) {
            if (session == null) return;
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, artist)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                    .build());
            float speed = r.mediaState == PlaybackState.STATE_PLAYING ? 1f : 0f;
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_STOP)
                    .setState(r.mediaState, Math.max(0, Math.min(durationMs, positionMs)), speed,
                            SystemClock.elapsedRealtime())
                    .build());
        }

        void stop(Context c) {
            stopSilence(c);
            if (session != null) {
                try {
                    session.setPlaybackState(new PlaybackState.Builder()
                            .setState(PlaybackState.STATE_STOPPED, 0, 0f).build());
                    session.setActive(false);
                    session.release();
                } catch (Throwable ignored) { }
                session = null;
            }
        }

        /** Loops one second of silence, so the phone sees audio really playing. */
        private void startSilence(Context c, boolean takeFocus) {
            if (track != null) return;
            try {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
                if (takeFocus) {
                    AudioManager am = c.getSystemService(AudioManager.class);
                    focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                            .setAudioAttributes(attrs).build();
                    if (am != null) am.requestAudioFocus(focus);
                }
                int rate = 22050;
                byte[] silence = new byte[rate * 2]; // one second of 16-bit mono
                track = new AudioTrack.Builder()
                        .setAudioAttributes(attrs)
                        .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .setBufferSizeInBytes(silence.length)
                        .build();
                track.write(silence, 0, silence.length);
                track.setLoopPoints(0, rate, -1);
                track.play();
            } catch (Throwable t) {
                stopSilence(c);
            }
        }

        private void stopSilence(Context c) {
            if (track != null) {
                try { track.stop(); } catch (Throwable ignored) { }
                try { track.release(); } catch (Throwable ignored) { }
                track = null;
            }
            if (focus != null) {
                AudioManager am = c.getSystemService(AudioManager.class);
                if (am != null) am.abandonAudioFocusRequest(focus);
                focus = null;
            }
        }
    }

    // ------------------------------------------------------------------ what Android did

    /**
     * Looks at a notification after posting: did Android find it promotable, may the app post
     * Live Updates, was it promoted, did it end up in a group, and so on. Short "key=value" pairs.
     */
    static JSONObject inspect(Context c, int id, Notification built) {
        JSONObject o = new JSONObject();
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (Build.VERSION.SDK_INT >= 36 && built != null) {
                try { o.put("promotable", Notification.class.getMethod("hasPromotableCharacteristics").invoke(built)); }
                catch (Throwable t) { o.put("promotable", "?"); }
            }
            Boolean allowed = Notifier.canPostChip(c);
            if (allowed != null) o.put("liveUpdatesAllowed", allowed);
            StatusBarNotification found = null;
            if (nm != null) {
                for (StatusBarNotification sbn : nm.getActiveNotifications()) {
                    if (sbn.getId() == id) found = sbn;
                }
            }
            o.put("shown", found != null);
            if (found != null) {
                Notification n = found.getNotification();
                if (Build.VERSION.SDK_INT >= 36) {
                    try {
                        int flag = Notification.class.getField("FLAG_PROMOTED_ONGOING").getInt(null);
                        o.put("promoted", (n.flags & flag) != 0);
                    } catch (Throwable t) { o.put("promoted", "?"); }
                }
                o.put("foregroundService", (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0);
                o.put("ongoingFlag", (n.flags & Notification.FLAG_ONGOING_EVENT) != 0);
                String override = found.getOverrideGroupKey();
                if (override != null) o.put("autoGrouped", override);
                if (nm != null) {
                    NotificationChannel ch = nm.getNotificationChannel(n.getChannelId());
                    if (ch != null) o.put("channelImportance", ChipRecipe.importanceName(ch.getImportance()));
                }
            }
            if (nm != null) o.put("notificationsOn", nm.areNotificationsEnabled());
        } catch (JSONException ignored) { }
        return o;
    }

    /** Turns an inspect() result into one readable line. */
    static String describe(JSONObject o) {
        StringBuilder sb = new StringBuilder();
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (sb.length() > 0) sb.append(", ");
            sb.append(k).append('=').append(o.opt(k));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ the phone

    /** Samsung's One UI version as "9.0", or "" on other phones. */
    static String oneUiVersion() {
        String v = systemProperty("ro.build.version.oneui");
        if (v.isEmpty()) return "";
        try {
            int n = Integer.parseInt(v.trim());
            return (n / 10000) + "." + (n % 10000) / 100 + (n % 100 != 0 ? "." + (n % 100) : "");
        } catch (NumberFormatException e) {
            return v;
        }
    }

    static boolean isSamsung() {
        return "samsung".equalsIgnoreCase(Build.MANUFACTURER) || !systemProperty("ro.build.version.oneui").isEmpty();
    }

    static String systemProperty(String key) {
        try {
            Method get = Class.forName("android.os.SystemProperties").getMethod("get", String.class);
            Object v = get.invoke(null, key);
            return v == null ? "" : v.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** API level with the minor release when the phone has one (Android 16 QPR2 is 36.1). */
    static String apiLevel() {
        try {
            int full = Build.VERSION.class.getField("SDK_INT_FULL").getInt(null);
            return (full / 100000) + "." + (full % 100000);
        } catch (Throwable t) {
            return String.valueOf(Build.VERSION.SDK_INT);
        }
    }

    static String deviceInfo(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" · Android ").append(Build.VERSION.RELEASE).append(" (API ").append(apiLevel()).append(')');
        String oneUi = oneUiVersion();
        if (!oneUi.isEmpty()) sb.append(" · One UI ").append(oneUi);
        sb.append("\nBuild ").append(Build.DISPLAY);
        if (!BASE_PACKAGE.equals(c.getPackageName())) sb.append("\nTest build ").append(c.getPackageName());
        String version = "";
        try { version = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException ignored) { }
        sb.append(" · app ").append(version);
        return sb.toString();
    }

    /** The settings that decide whether a chip can show, as lines of "name: value". */
    static List<String[]> checks(Context c) {
        List<String[]> out = new ArrayList<String[]>();
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        out.add(new String[]{c.getString(R.string.lab_check_notifications),
                yesNo(c, nm == null || nm.areNotificationsEnabled())});
        if (Build.VERSION.SDK_INT >= 36) {
            Boolean allowed = Notifier.canPostChip(c);
            out.add(new String[]{c.getString(R.string.lab_check_live_updates),
                    allowed == null ? "?" : yesNo(c, allowed)});
            out.add(new String[]{c.getString(R.string.lab_check_permission),
                    yesNo(c, c.checkSelfPermission("android.permission.POST_PROMOTED_NOTIFICATIONS")
                            == PackageManager.PERMISSION_GRANTED)});
        } else {
            out.add(new String[]{c.getString(R.string.lab_check_live_updates), c.getString(R.string.lab_needs_16)});
        }
        if (Build.VERSION.SDK_INT >= 29) {
            out.add(new String[]{c.getString(R.string.lab_check_appop), promotedAppOp(c)});
        }
        out.add(new String[]{c.getString(R.string.lab_check_target),
                String.valueOf(c.getApplicationInfo().targetSdkVersion)});
        PowerManager pm = c.getSystemService(PowerManager.class);
        out.add(new String[]{c.getString(R.string.lab_check_battery),
                yesNo(c, pm == null || pm.isIgnoringBatteryOptimizations(c.getPackageName()))});
        if (isSamsung()) {
            Boolean all = Notifier.liveNotificationsForAllApps(c);
            out.add(new String[]{c.getString(R.string.row_live), all == null ? "?" : yesNo(c, all)});
            List<String> found = samsungSettings(c);
            out.add(new String[]{c.getString(R.string.lab_check_samsung_settings),
                    found.isEmpty() ? c.getString(R.string.lab_none_found) : android.text.TextUtils.join("\n", found)});
        }
        return out;
    }

    /**
     * The app op behind Live Updates for this app: "allowed", "ignored", "default" ... On Samsung,
     * "default" seems to mean "only if Samsung approved the app or the developer option is on".
     * adb shell appops set <package> POST_PROMOTED_NOTIFICATIONS allow changes it.
     */
    static String promotedAppOp(Context c) {
        if (Build.VERSION.SDK_INT < 29) return "?";
        try {
            String op = android.app.AppOpsManager.permissionToOp("android.permission.POST_PROMOTED_NOTIFICATIONS");
            if (op == null) return c.getString(R.string.lab_none);
            android.app.AppOpsManager ops = c.getSystemService(android.app.AppOpsManager.class);
            int mode = ops.unsafeCheckOpNoThrow(op, android.os.Process.myUid(), c.getPackageName());
            switch (mode) {
                case android.app.AppOpsManager.MODE_ALLOWED: return "allowed (" + op + ")";
                case android.app.AppOpsManager.MODE_IGNORED: return "ignored (" + op + ")";
                case android.app.AppOpsManager.MODE_ERRORED: return "errored (" + op + ")";
                case android.app.AppOpsManager.MODE_DEFAULT: return "default (" + op + ")";
                case android.app.AppOpsManager.MODE_FOREGROUND: return "foreground (" + op + ")";
                default: return mode + " (" + op + ")";
            }
        } catch (Throwable t) {
            return "? " + t.getClass().getSimpleName();
        }
    }

    private static final java.util.regex.Pattern SAMSUNG_KEYS = java.util.regex.Pattern.compile(
            "(?i)((^|_)ron(_|$)|live_?noti|ongoing_?activ|promot|now_?bar|rich_?ongoing|live_?update)");

    /**
     * System settings whose names look like they belong to One UI's live notifications, such as the
     * developer option "Live notifications for all apps". Android may refuse to list them; then it says so.
     */
    static List<String> samsungSettings(Context c) {
        List<String> out = new ArrayList<String>();
        android.net.Uri[] uris = {android.provider.Settings.Global.CONTENT_URI,
                android.provider.Settings.Secure.CONTENT_URI, android.provider.Settings.System.CONTENT_URI};
        String[] tables = {"global", "secure", "system"};
        for (int i = 0; i < uris.length && out.size() < 30; i++) {
            android.database.Cursor cur = null;
            try {
                cur = c.getContentResolver().query(uris[i], new String[]{"name", "value"}, null, null, null);
                if (cur == null) continue;
                while (cur.moveToNext() && out.size() < 30) {
                    String name = cur.getString(0);
                    if (name != null && SAMSUNG_KEYS.matcher(name).find()) out.add(tables[i] + " " + name + "=" + cur.getString(1));
                }
            } catch (Throwable t) {
                out.add(tables[i] + ": " + c.getString(R.string.lab_settings_refused, t.getClass().getSimpleName()));
            } finally {
                if (cur != null) cur.close();
            }
        }
        return out;
    }

    private static String yesNo(Context c, boolean v) {
        return c.getString(v ? R.string.lab_yes : R.string.lab_no);
    }

    // ------------------------------------------------------------------ results

    /** Saves one test's result. Returns its key, used to record what the user saw. */
    static synchronized long addResult(Context c, ChipRecipe r, String chipText, String error,
                                        List<String> notes, JSONObject inspect) {
        long key = System.currentTimeMillis();
        try {
            JSONArray a = results(c);
            JSONObject o = new JSONObject()
                    .put("key", key)
                    .put("id", r.id)
                    .put("label", r.label)
                    .put("recipe", r.summary())
                    .put("recipeJson", r.toJson())
                    .put("chipText", chipText == null ? "" : chipText);
            if (error != null) o.put("error", error);
            if (notes != null && !notes.isEmpty()) o.put("notes", new JSONArray(notes));
            if (inspect != null) o.put("checks", inspect);
            a.put(o);
            JSONArray trimmed = new JSONArray();
            for (int i = Math.max(0, a.length() - MAX_RESULTS); i < a.length(); i++) trimmed.put(a.get(i));
            prefs(c).edit().putString("results", trimmed.toString()).apply();
        } catch (JSONException ignored) { }
        return key;
    }

    static synchronized void updateChecks(Context c, long key, JSONObject inspect) {
        try {
            JSONArray a = results(c);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (o.optLong("key") == key) o.put("checks", inspect);
            }
            prefs(c).edit().putString("results", a.toString()).apply();
        } catch (JSONException ignored) { }
    }

    static synchronized void setVerdict(Context c, long key, String verdict) {
        try {
            JSONArray a = results(c);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (o.optLong("key") == key) o.put("verdict", verdict);
            }
            prefs(c).edit().putString("results", a.toString()).apply();
        } catch (JSONException ignored) { }
    }

    /** Oldest first. */
    static synchronized JSONArray results(Context c) {
        try { return new JSONArray(prefs(c).getString("results", "[]")); }
        catch (JSONException e) { return new JSONArray(); }
    }

    static synchronized void clearResults(Context c) {
        prefs(c).edit().remove("results").apply();
    }

    /** Plain text report of the phone, its settings and every result, to copy or share. */
    static String report(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append("WiFi Autologin chip lab report\n");
        sb.append(deviceInfo(c)).append('\n');
        for (String[] check : checks(c)) sb.append(check[0]).append(": ").append(check[1]).append('\n');
        ChipRecipe inUse = new Store(c).chipRecipe();
        sb.append("Logging in chip uses: ").append(inUse == null ? "app default" : inUse.id + " " + inUse.summary()).append('\n');
        sb.append('\n');
        SimpleDateFormat df = new SimpleDateFormat("dd/MM HH:mm:ss", Locale.ROOT);
        JSONArray a = results(c);
        for (int i = a.length() - 1; i >= 0; i--) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            sb.append(df.format(new Date(o.optLong("key")))).append("  ").append(o.optString("id"))
                    .append(" · ").append(o.optString("label")).append('\n');
            sb.append("  saw: ").append(o.optString("verdict", "(not marked)")).append('\n');
            sb.append("  recipe: ").append(o.optString("recipe")).append('\n');
            if (o.has("error")) sb.append("  error: ").append(o.optString("error")).append('\n');
            JSONArray notes = o.optJSONArray("notes");
            if (notes != null) for (int j = 0; j < notes.length(); j++) sb.append("  note: ").append(notes.optString(j)).append('\n');
            JSONObject checks = o.optJSONObject("checks");
            if (checks != null) sb.append("  android: ").append(describe(checks)).append('\n');
        }
        if (a.length() == 0) sb.append("(no tests run yet)\n");
        return sb.toString();
    }

    private static android.content.SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS_RESULTS, Context.MODE_PRIVATE);
    }
}

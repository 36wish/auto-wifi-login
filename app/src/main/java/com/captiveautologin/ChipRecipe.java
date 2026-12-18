package com.captiveautologin;

import android.app.Notification;
import android.app.NotificationManager;
import android.media.session.PlaybackState;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * One way of asking Android (and Samsung's One UI on top of it) for a status bar chip.
 * The Chip lab in debug mode posts these one at a time, so you can see which ones a phone shows,
 * and the one that works can then be used for the real "Logging in" notification.
 */
final class ChipRecipe {

    // Notification style.
    static final int STYLE_NONE = 0, STYLE_BIGTEXT = 1, STYLE_PROGRESS_BAR = 2, STYLE_PROGRESS = 3,
            STYLE_MEDIA = 4, STYLE_CALL = 5;
    // What the chip itself is asked to show.
    static final int CHIP_SHORT_TEXT = 0, CHIP_CHRONO_UP = 1, CHIP_CHRONO_DOWN = 2, CHIP_WHEN = 3, CHIP_NONE = 4;
    // Whether the notification is the foreground service's own notification, and which service type.
    static final int FGS_NONE = 0, FGS_SPECIAL_USE = 1, FGS_MEDIA = 2;

    static final String[] CATEGORIES = {
            Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE, Notification.CATEGORY_TRANSPORT,
            Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_STATUS, "stopwatch",
            Notification.CATEGORY_ALARM, Notification.CATEGORY_CALL, ""
    };
    static final int[] IMPORTANCES = {
            NotificationManager.IMPORTANCE_MIN, NotificationManager.IMPORTANCE_LOW,
            NotificationManager.IMPORTANCE_DEFAULT, NotificationManager.IMPORTANCE_HIGH
    };
    static final int[] SECONDS = {30, 60, 120, 300, 600};

    String id = "custom";
    String label = "Custom";
    String text = "Logging in";
    int importance = NotificationManager.IMPORTANCE_DEFAULT;
    int style = STYLE_PROGRESS_BAR;
    int chip = CHIP_SHORT_TEXT;
    boolean promote = true;
    boolean ongoing = true;
    boolean ownGroup = true;
    boolean colorized = false;
    boolean textIcon = true;
    String category = Notification.CATEGORY_PROGRESS;
    /** One UI 8.5+: android.ongoingActivityNoti.automation, reported to get past Samsung's allowlist. */
    boolean samsungAutomation = false;
    /** One UI 7 style android.ongoingActivityNoti.* extras (style=1). Reported to work only for allowlisted apps. */
    boolean samsungLegacy = false;
    /** The text and icon fields of those extras (primaryInfo, chipExpandedText, chipIcon ...) without style=1. */
    boolean samsungInfo = false;
    int fgs = FGS_NONE;
    /** Media only: play silence through an AudioTrack, so the session is really playing. */
    boolean silentAudio = false;
    /** Media only: take audio focus too (this pauses or ducks other apps' music). */
    boolean audioFocus = false;
    /** Post the notification again every second with a countdown in it. */
    boolean tick = false;
    int mediaState = PlaybackState.STATE_PLAYING;
    int seconds = 120;

    ChipRecipe copy() {
        ChipRecipe r = fromJson(toJson());
        return r == null ? new ChipRecipe() : r;
    }

    JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id).put("label", label).put("text", text).put("importance", importance)
                    .put("style", style).put("chip", chip).put("promote", promote).put("ongoing", ongoing)
                    .put("ownGroup", ownGroup).put("colorized", colorized).put("textIcon", textIcon)
                    .put("category", category).put("samsungAutomation", samsungAutomation)
                    .put("samsungLegacy", samsungLegacy).put("samsungInfo", samsungInfo).put("fgs", fgs).put("silentAudio", silentAudio)
                    .put("audioFocus", audioFocus).put("tick", tick).put("mediaState", mediaState)
                    .put("seconds", seconds);
        } catch (JSONException ignored) { }
        return o;
    }

    static ChipRecipe fromJson(JSONObject o) {
        if (o == null) return null;
        ChipRecipe r = new ChipRecipe();
        r.id = o.optString("id", r.id);
        r.label = o.optString("label", r.label);
        r.text = o.optString("text", r.text);
        r.importance = o.optInt("importance", r.importance);
        r.style = o.optInt("style", r.style);
        r.chip = o.optInt("chip", r.chip);
        r.promote = o.optBoolean("promote", r.promote);
        r.ongoing = o.optBoolean("ongoing", r.ongoing);
        r.ownGroup = o.optBoolean("ownGroup", r.ownGroup);
        r.colorized = o.optBoolean("colorized", r.colorized);
        r.textIcon = o.optBoolean("textIcon", r.textIcon);
        r.category = o.optString("category", r.category);
        r.samsungAutomation = o.optBoolean("samsungAutomation", r.samsungAutomation);
        r.samsungLegacy = o.optBoolean("samsungLegacy", r.samsungLegacy);
        r.samsungInfo = o.optBoolean("samsungInfo", r.samsungInfo);
        r.fgs = o.optInt("fgs", r.fgs);
        r.silentAudio = o.optBoolean("silentAudio", r.silentAudio);
        r.audioFocus = o.optBoolean("audioFocus", r.audioFocus);
        r.tick = o.optBoolean("tick", r.tick);
        r.mediaState = o.optInt("mediaState", r.mediaState);
        r.seconds = Math.max(10, o.optInt("seconds", r.seconds));
        return r;
    }

    static ChipRecipe fromJson(String s) {
        if (s == null || s.isEmpty()) return null;
        try { return fromJson(new JSONObject(s)); } catch (JSONException e) { return null; }
    }

    static String styleName(int s) {
        switch (s) {
            case STYLE_NONE: return "plain";
            case STYLE_BIGTEXT: return "BigText";
            case STYLE_PROGRESS_BAR: return "progress bar";
            case STYLE_PROGRESS: return "ProgressStyle";
            case STYLE_MEDIA: return "MediaStyle + MediaSession";
            case STYLE_CALL: return "CallStyle";
            default: return "?";
        }
    }

    static String chipName(int c) {
        switch (c) {
            case CHIP_SHORT_TEXT: return "short text";
            case CHIP_CHRONO_UP: return "count-up timer";
            case CHIP_CHRONO_DOWN: return "countdown timer";
            case CHIP_WHEN: return "when (future time)";
            case CHIP_NONE: return "nothing";
            default: return "?";
        }
    }

    static String importanceName(int i) {
        switch (i) {
            case NotificationManager.IMPORTANCE_MIN: return "min";
            case NotificationManager.IMPORTANCE_LOW: return "low";
            case NotificationManager.IMPORTANCE_DEFAULT: return "default";
            case NotificationManager.IMPORTANCE_HIGH: return "high";
            default: return String.valueOf(i);
        }
    }

    static String fgsName(int f) {
        switch (f) {
            case FGS_SPECIAL_USE: return "foreground service (specialUse)";
            case FGS_MEDIA: return "foreground service (mediaPlayback)";
            default: return "plain notify";
        }
    }

    /** One line that says everything about the recipe, for the results list and the report. */
    String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append(styleName(style)).append(", chip ").append(chipName(chip));
        if (chip == CHIP_SHORT_TEXT) sb.append(" \"").append(text).append('"');
        sb.append(", importance ").append(importanceName(importance));
        sb.append(", ").append(category.isEmpty() ? "no category" : "category " + category);
        sb.append(", ").append(fgsName(fgs));
        if (promote) sb.append(", promote");
        if (!ongoing) sb.append(", NOT ongoing");
        if (ownGroup) sb.append(", own group");
        if (colorized) sb.append(", colorized");
        sb.append(textIcon ? ", text icon" : ", app icon");
        if (samsungAutomation) sb.append(", Samsung automation extra");
        if (samsungLegacy) sb.append(", Samsung One UI 7 extras");
        else if (samsungInfo) sb.append(", Samsung chip info extras (no style)");
        if (style == STYLE_MEDIA) {
            sb.append(", media state ").append(mediaState == PlaybackState.STATE_PLAYING ? "playing"
                    : mediaState == PlaybackState.STATE_PAUSED ? "paused" : "buffering");
            if (silentAudio) sb.append(", silent audio");
            if (audioFocus) sb.append(", audio focus");
        }
        if (tick) sb.append(", re-post every second");
        sb.append(", ").append(seconds).append(" s");
        return sb.toString();
    }

    /** The ready-made tests, from what the app does today to the tricks reported to work on One UI. */
    static List<ChipRecipe> presets() {
        List<ChipRecipe> out = new ArrayList<ChipRecipe>();

        ChipRecipe a = new ChipRecipe();
        a.id = "A";
        a.label = "Live Update with the LOG IN text icon (1.14 to 1.19)";
        out.add(a);

        ChipRecipe b = a.copy();
        b.id = "B";
        b.label = "Live Update + Samsung automation extra";
        b.samsungAutomation = true;
        out.add(b);

        ChipRecipe c = b.copy();
        c.id = "C";
        c.label = "Countdown timer + Samsung extra";
        c.style = STYLE_NONE;
        c.chip = CHIP_CHRONO_DOWN;
        out.add(c);

        ChipRecipe d = b.copy();
        d.id = "D";
        d.label = "ProgressStyle + Samsung extra";
        d.style = STYLE_PROGRESS;
        out.add(d);

        ChipRecipe e = new ChipRecipe();
        e.id = "E";
        e.label = "Now playing (media session)";
        e.style = STYLE_MEDIA;
        e.chip = CHIP_NONE;
        e.promote = false;
        e.importance = NotificationManager.IMPORTANCE_LOW;
        e.category = Notification.CATEGORY_TRANSPORT;
        e.textIcon = false;
        e.fgs = FGS_SPECIAL_USE;
        out.add(e);

        ChipRecipe f = e.copy();
        f.id = "F";
        f.label = "Now playing, title ticks every second";
        f.tick = true;
        out.add(f);

        ChipRecipe g = e.copy();
        g.id = "G";
        g.label = "Now playing + silent audio";
        g.silentAudio = true;
        g.fgs = FGS_MEDIA;
        out.add(g);

        ChipRecipe h = a.copy();
        h.id = "H";
        h.label = "Samsung One UI 7 live notification extras";
        h.style = STYLE_NONE;
        h.samsungLegacy = true;
        out.add(h);

        ChipRecipe i = a.copy();
        i.id = "I";
        i.label = "Ongoing call chip (CallStyle)";
        i.style = STYLE_CALL;
        i.chip = CHIP_CHRONO_UP;
        i.category = Notification.CATEGORY_CALL;
        i.fgs = FGS_SPECIAL_USE;
        out.add(i);

        ChipRecipe j = a.copy();
        j.id = "J";
        j.label = "Plain notification, no promotion (control)";
        j.style = STYLE_NONE;
        j.chip = CHIP_NONE;
        j.promote = false;
        out.add(j);

        // On a Galaxy S25 with One UI 9, A to D were promoted by Android but drew no chip and no icon.
        // They all use the LOG IN text drawn as a bitmap for the small icon; these use the app's icon.
        ChipRecipe k = a.copy();
        k.id = "K";
        k.label = "Live Update with the app icon (the app's default)";
        k.textIcon = false;
        out.add(k);

        ChipRecipe l = b.copy();
        l.id = "L";
        l.label = "App icon + Samsung automation extra";
        l.textIcon = false;
        out.add(l);

        ChipRecipe m = c.copy();
        m.id = "M";
        m.label = "Countdown, app icon + Samsung extra";
        m.textIcon = false;
        out.add(m);

        ChipRecipe n = l.copy();
        n.id = "N";
        n.label = "App icon + Samsung extra + chip info";
        n.samsungInfo = true;
        out.add(n);

        return out;
    }

    static ChipRecipe preset(String id) {
        for (ChipRecipe r : presets()) if (r.id.equals(id)) return r;
        return null;
    }
}

package com.captiveautologin;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.android.controller.ServiceController;

import android.app.NotificationManager;
import android.service.notification.StatusBarNotification;
import android.os.Looper;
import java.time.Duration;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import java.io.File;
import java.io.FileOutputStream;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "w400dp-h860dp-xhdpi")
public class ShotsTest {

    static final File OUT = new File(System.getProperty("shots.dir", "/tmp/uiprev/shots"));

    void seed(boolean data) throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Store s = new Store(c);
        if (!data) return;
        s.setEnabled(true);
        s.setProfile("firstName", "Felix");
        s.setEmailDomain("mydomain.com");
        s.saveRecipe("wifi.hiltonhotels.com", "Hilton Guest", null, "automatically");
        s.saveRecipe("portal.airport.co.nz", "", null, "from you");
        s.freshEmail("wifi.hiltonhotels.com");
        s.freshEmail("portal.airport.co.nz");
        s.log("Hilton Guest has a login page, signing in");
        s.log("Signed in to Hilton Guest");
        s.log("WiFi is online");
        File d = new File(c.getFilesDir(), "failures/20261216-101010_login.cafe.com");
        d.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(d, "report.json"))) {
            o.write(("{\"time\":" + System.currentTimeMillis() + ",\"portal\":\"login.cafe.com\",\"ssid\":\"Cafe Free WiFi\",\"reason\":\"asks for a code sent by text\"}").getBytes());
        }
        new File(d, "manual-steps.json").createNewFile();
    }

    void shot(Activity a, String name) throws Exception {
        ShadowLooper.idleMainLooper();
        View root = a.getWindow().getDecorView();
        int w = 800, h = 1720;
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, w, h);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(b));
        OUT.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(OUT, name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        }
    }

    void tabs(String prefix) throws Exception {
        ActivityController<MainActivity> ac = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity a = ac.get();
        LinearLayout nav = a.findViewById(R.id.nav);
        String[] names = {"home", "networks", "details", "settings"};
        for (int i = 0; i < 4; i++) {
            nav.getChildAt(i).performClick();
            shot(a, prefix + "-" + (i + 1) + "-" + names[i]);
        }
        ac.pause().stop().destroy();
    }

    @Test public void lightEmpty() throws Exception { seed(false); tabs("light-empty"); }

    @Test public void lightData() throws Exception {
        seed(true);
        tabs("light");
        ActivityController<HelpActivity> h = Robolectric.buildActivity(HelpActivity.class).setup();
        shot(h.get(), "light-5-help");
        ActivityController<HelpActivity> hs = Robolectric.buildActivity(HelpActivity.class,
                new android.content.Intent().putExtra(HelpActivity.EXTRA_SECTION, R.id.help_reports)).setup();
        shot(hs.get(), "light-5b-help-section");
        ActivityController<LogActivity> l = Robolectric.buildActivity(LogActivity.class).setup();
        shot(l.get(), "light-6-log");
        ActivityController<PortalActivity> p = Robolectric.buildActivity(PortalActivity.class).setup();
        shot(p.get(), "light-7-portal");
        p.pause().stop().destroy();
    }

    /** Draws a view at its full height, for long scrolling pages. */
    void shotFull(View v, String name) throws Exception {
        ShadowLooper.idleMainLooper();
        int w = 800 - 64;
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int h = v.getMeasuredHeight();
        v.layout(0, 0, w, h);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.eraseColor(v.getContext().getColor(R.color.md_surface));
        v.draw(new Canvas(b));
        OUT.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(OUT, name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        }
    }

    // Chip lab tests, switched off with the lab:
//     /** Every Chip lab test posts without an error, then the lab screen and Settings with debug mode on. */
//     @Test public void chipLab() throws Exception {
//         seed(true);
//         Context c = RuntimeEnvironment.getApplication();
//         new Store(c).setDebugMode(true);
//         List<ChipRecipe> presets = ChipRecipe.presets();
//         ServiceController<ChipLabService> sc = Robolectric.buildService(ChipLabService.class,
//                 ChipLabService.intent(c, presets, true, 5, 0)).create().startCommand(0, 1);
//         NotificationManager nm = c.getSystemService(NotificationManager.class);
//         for (int i = 0; i < presets.size(); i++) {
//             shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(i == 0 ? 1600 : 7000));
//             boolean posted = false;
//             for (StatusBarNotification sbn : nm.getActiveNotifications()) if (sbn.getId() == ChipLabService.ID_TEST) posted = true;
//             assertTrue("test " + presets.get(i).id + " posted", posted);
//         }
//         shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10));
//         JSONArray results = ChipLab.results(c);
//         assertEquals(presets.size(), results.length());
//         for (int i = 0; i < results.length(); i++) {
//             JSONObject o = results.getJSONObject(i);
//             assertFalse(o.optString("id") + ": " + o.optString("error"), o.has("error"));
//             System.out.println(o.optString("id") + " notes=" + o.optJSONArray("notes") + " checks=" + o.optJSONObject("checks"));
//         }
//         ChipLab.setVerdict(c, results.getJSONObject(results.length() - 1).getLong("key"), "chip in status bar");
//         sc.destroy();
//         System.out.println(ChipLab.report(c));

//         ActivityController<ChipLabActivity> lab = Robolectric.buildActivity(ChipLabActivity.class).setup();
//         shot(lab.get(), "light-8-chiplab");
//         shotFull(lab.get().findViewById(R.id.lab_content), "light-9-chiplab-full");
//         lab.pause().stop().destroy();

//         ActivityController<MainActivity> ac = Robolectric.buildActivity(MainActivity.class).setup();
//         LinearLayout nav = ac.get().findViewById(R.id.nav);
//         nav.getChildAt(3).performClick();
//         shot(ac.get(), "light-10-settings-debug");
//         ac.pause().stop().destroy();
//     }

//     /** The real Logging in notification follows the recipe picked in the Chip lab, and goes away again. */
//     @Test public void loggingInRecipe() throws Exception {
//         Context c = RuntimeEnvironment.getApplication();
//         Notifier.createChannels(c);
//         NotificationManager nm = c.getSystemService(NotificationManager.class);
//         for (String id : new String[]{"B", "E", "F"}) {
//             new Store(c).setChipRecipe(ChipRecipe.preset(id));
//             Notifier.signingIn(c, "Test WiFi");
//             shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2500));
//             StatusBarNotification found = null;
//             for (StatusBarNotification sbn : nm.getActiveNotifications()) if (sbn.getId() == Notifier.ID_ACTIVITY) found = sbn;
//             assertTrue(id + " posted", found != null);
//             System.out.println(id + ": " + found.getNotification().extras.getString("android.title") + " / " + Notifier.chipState);
//             Notifier.cancelSigningIn(c);
//             for (StatusBarNotification sbn : nm.getActiveNotifications()) assertFalse(id + " cancelled", sbn.getId() == Notifier.ID_ACTIVITY);
//         }
//         new Store(c).setChipRecipe(null);
//     }

    @Config(qualifiers = "+night")
    @Test public void dark() throws Exception { seed(true); tabs("dark"); }
}

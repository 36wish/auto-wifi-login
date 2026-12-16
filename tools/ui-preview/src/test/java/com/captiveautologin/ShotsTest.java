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
        ActivityController<LogActivity> l = Robolectric.buildActivity(LogActivity.class).setup();
        shot(l.get(), "light-6-log");
        ActivityController<PortalActivity> p = Robolectric.buildActivity(PortalActivity.class).setup();
        shot(p.get(), "light-7-portal");
        p.pause().stop().destroy();
    }

    @Config(qualifiers = "+night")
    @Test public void dark() throws Exception { seed(true); tabs("dark"); }
}

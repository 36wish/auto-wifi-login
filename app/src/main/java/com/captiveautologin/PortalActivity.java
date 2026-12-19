package com.captiveautologin;

import android.app.Activity;
import android.content.Intent;
import android.net.CaptivePortal;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Shows the login page so the user can finish it by hand. Everything they tap or type (except passwords)
 * is recorded, and once the network opens up the steps are saved so next time it happens automatically.
 */
public final class PortalActivity extends Activity {

    public static final String EXTRA_NETWORK = "network";
    public static final String EXTRA_URL = "url";
    // System "Sign in to network" intent extras (string values so this compiles against any SDK).
    private static final String SYS_EXTRA_PORTAL = "android.net.extra.CAPTIVE_PORTAL";
    private static final String SYS_EXTRA_PORTAL_URL = "android.net.extra.CAPTIVE_PORTAL_URL";

    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private TextView status;
    private TextView title;
    private PortalSolver solver;
    private CaptivePortal systemPortal;
    private String recorder;
    private boolean finished;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_portal);
        web = findViewById(R.id.web);
        status = findViewById(R.id.status);
        Ui.systemBars(this);
        title = findViewById(R.id.top_title);
        View auto = findViewById(R.id.btn_auto);
        View close = findViewById(R.id.btn_back);
        auto.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (solver != null) { status.setText(R.string.portal_trying); solver.solveOnce(); }
            }
        });
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        recorder = PortalSolver.readAsset(this, "recorder.js");
        Notifier.cancelNeedsYou(this);
        begin(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (solver != null) solver.stop(PortalSolver.Outcome.ABORTED, "reopened");
        solver = null;
        begin(intent);
    }

    private void begin(Intent intent) {
        Network network = intent.getParcelableExtra(EXTRA_NETWORK);
        if (network == null) network = intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK);
        Object cp = intent.getParcelableExtra(SYS_EXTRA_PORTAL);
        systemPortal = cp instanceof CaptivePortal ? (CaptivePortal) cp : null;
        String url = intent.getStringExtra(EXTRA_URL);
        if (url == null) url = intent.getStringExtra(SYS_EXTRA_PORTAL_URL);
        if (network == null) network = PortalDetector.findWifi(this);
        if (network == null) {
            status.setText(R.string.portal_no_wifi);
            return;
        }
        String ssid = PortalDetector.currentSsid(this);
        title.setText(ssid.isEmpty() ? getString(R.string.portal_title) : ssid);
        status.setText(R.string.portal_hint);
        solver = new PortalSolver(this, network, ssid, url, false, web, new PortalSolver.Listener() {
            @Override public void onStep(String step) { }
            @Override public void onStatus(String msg) { status.setText(msg); }

            @Override public void onPageFinished(WebView view, String u) { pollRecorder(); }

            @Override public void onDone(PortalSolver.Outcome outcome, String detail) {
                if (outcome != PortalSolver.Outcome.SUCCESS) return;
                status.setText(R.string.portal_connected);
                new Store(PortalActivity.this).log("Connected on the visible login page; steps saved");
                if (systemPortal != null) {
                    try { systemPortal.reportCaptivePortalDismissed(); } catch (RuntimeException ignored) { }
                }
                finished = true;
                main.postDelayed(new Runnable() { @Override public void run() { finish(); } }, 2000);
            }
        });
        solver.start();
        main.postDelayed(recorderLoop, 1000);
    }

    // Pull what the user did out of the page about once a second.
    private final Runnable recorderLoop = new Runnable() {
        @Override public void run() {
            if (finished || isDestroyed()) return;
            pollRecorder();
            main.postDelayed(this, 1000);
        }
    };

    private void pollRecorder() {
        if (web == null || solver == null) return;
        final PortalSolver s = solver;
        String profile = s.profileFor(s.portalKey()).toString();
        web.evaluateJavascript(recorder + "(" + profile + ")", new ValueCallback<String>() {
            @Override public void onReceiveValue(String value) {
                try {
                    Object o = new JSONTokener(value == null ? "null" : value).nextValue();
                    if (o instanceof JSONObject) {
                        JSONObject r = (JSONObject) o;
                        s.addLearned(r.optString("pageKey"), r.optJSONArray("actions"));
                    }
                } catch (JSONException ignored) { }
            }
        });
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (solver != null) solver.stop(PortalSolver.Outcome.ABORTED, "closed");
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }
}

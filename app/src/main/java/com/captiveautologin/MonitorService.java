package com.captiveautologin;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground service that watches WiFi. When a WiFi network turns out to be behind a login page
 * (Android flags it, or our own probe sees a redirect), it runs a {@link PortalSolver} in the background.
 * It costs no battery while idle: it only reacts to network callbacks.
 */
public final class MonitorService extends Service {

    public static final String ACTION_CHECK_NOW = "com.captiveautologin.CHECK_NOW";
    private static final long RETRY_COOLDOWN_MS = 10 * 60_000;
    private static final long UNVALIDATED_GRACE_MS = 8_000;
    // After signing in, look again now and then: many portals end the session after a while
    // (30 minutes, an hour, a day) and Android doesn't always notice.
    private static final long[] RECHECK_MS = {60_000, 3 * 60_000, 10 * 60_000, 30 * 60_000};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Map<Network, Long> lastAttempt = new HashMap<>();
    private final Map<Network, Runnable> pendingChecks = new HashMap<>();
    private final Map<Network, Runnable> rechecks = new HashMap<>();
    private ConnectivityManager cm;
    private Store store;
    private PortalSolver solver;
    private Network solving;

    public static void start(Context c) {
        c.startForegroundService(new Intent(c, MonitorService.class));
    }

    public static void checkNow(Context c) {
        c.startForegroundService(new Intent(c, MonitorService.class).setAction(ACTION_CHECK_NOW));
    }

    public static void stop(Context c) {
        c.stopService(new Intent(c, MonitorService.class));
    }

    @Override public void onCreate() {
        super.onCreate();
        store = new Store(this);
        Notifier.createChannels(this);
        startForeground(Notifier.ID_WATCH, Notifier.watching(this, getString(R.string.watching_idle)));
        cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        NetworkRequest req = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
        cm.registerNetworkCallback(req, callback);
        store.log("Watching WiFi");
        warmUpWebView();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!store.isEnabled()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_CHECK_NOW.equals(intent.getAction())) {
            Network n = PortalDetector.findWifi(this);
            if (n == null) store.log("Check now: not connected to WiFi");
            else { lastAttempt.remove(n); checkByProbe(n, true); }
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        try { cm.unregisterNetworkCallback(callback); } catch (RuntimeException ignored) { }
        if (solver != null) solver.stop(PortalSolver.Outcome.ABORTED, "service stopped");
        main.removeCallbacksAndMessages(null);
        bg.shutdownNow();
        Notifier.cancelSigningIn(this, false);
        store.log("Stopped watching WiFi");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    /**
     * Loading the WebView engine the first time can take seconds on a slow phone. Done when a login
     * page turns up, it blocks the main thread and Android shows "isn't responding". Load it now on a
     * spare thread instead (getDefaultUserAgent may be called from any thread and loads the engine).
     */
    private void warmUpWebView() {
        final Context app = getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try { android.webkit.WebSettings.getDefaultUserAgent(app); } catch (Throwable ignored) { }
            }
        }, "webview-warmup");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** Check the network again after a sign-in, at growing intervals, to catch a session that ran out. */
    private void scheduleRecheck(final Network network, final int step) {
        cancelRecheck(network);
        Runnable r = new Runnable() {
            @Override public void run() {
                rechecks.remove(network);
                if (cm.getNetworkCapabilities(network) == null) return; // gone
                lastAttempt.remove(network);
                recheckStep.put(network, step + 1);
                checkByProbe(network, false);
            }
        };
        rechecks.put(network, r);
        main.postDelayed(r, RECHECK_MS[Math.min(step, RECHECK_MS.length - 1)]);
    }

    private final Map<Network, Integer> recheckStep = new HashMap<>();

    private void cancelRecheck(Network network) {
        Runnable r = rechecks.remove(network);
        if (r != null) main.removeCallbacks(r);
    }

    // ------------------------------------------------------------------ network events (main thread)

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(final Network network, final NetworkCapabilities nc) {
            main.post(new Runnable() { @Override public void run() { onCaps(network, nc); } });
        }

        @Override public void onLost(final Network network) {
            main.post(new Runnable() {
                @Override public void run() {
                    Runnable r = pendingChecks.remove(network);
                    if (r != null) main.removeCallbacks(r);
                    cancelRecheck(network);
                    recheckStep.remove(network);
                    lastAttempt.remove(network);
                    if (network.equals(solving) && solver != null) {
                        solver.stop(PortalSolver.Outcome.ABORTED, "WiFi disconnected");
                    }
                    Notifier.update(MonitorService.this, getString(R.string.watching_idle));
                }
            });
        }
    };

    private void onCaps(final Network network, NetworkCapabilities nc) {
        if (nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            Runnable r = pendingChecks.remove(network);
            if (r != null) main.removeCallbacks(r);
            // Online without a login page: leave the watching line as it is. "WiFi is online" shows
            // only after the app signed in (see onDone), and goes back to waiting when WiFi drops.
            return;
        }
        if (nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) {
            // Android itself found a login page. Probe to learn where it points, then solve.
            checkByProbe(network, false);
            return;
        }
        // Not validated and not flagged: some phones/ROMs don't detect portals. Check ourselves after a moment.
        if (!pendingChecks.containsKey(network)) {
            Runnable r = new Runnable() {
                @Override public void run() {
                    pendingChecks.remove(network);
                    NetworkCapabilities now = cm.getNetworkCapabilities(network);
                    if (now != null && !now.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        checkByProbe(network, false);
                    }
                }
            };
            pendingChecks.put(network, r);
            main.postDelayed(r, UNVALIDATED_GRACE_MS);
        }
    }

    private void checkByProbe(final Network network, final boolean userAsked) {
        if (network.equals(solving)) return;
        Long last = lastAttempt.get(network);
        if (!userAsked && last != null && SystemClock.elapsedRealtime() - last < RETRY_COOLDOWN_MS) return;
        lastAttempt.put(network, SystemClock.elapsedRealtime());
        try {
            bg.execute(new Runnable() {
                @Override public void run() {
                    final PortalDetector.Result r = PortalDetector.probe(MonitorService.this, network);
                    main.post(new Runnable() { @Override public void run() { onProbe(network, r, userAsked); } });
                }
            });
        } catch (RuntimeException ignored) { }
    }

    private void onProbe(Network network, PortalDetector.Result r, boolean userAsked) {
        String ssid = PortalDetector.currentSsid(this);
        String name = ssid.isEmpty() ? "WiFi" : ssid;
        store.log("Probe " + name + ": " + r);
        if (r.state == PortalDetector.State.ONLINE) {
            // Still online after an earlier sign-in: look again later.
            Integer step = recheckStep.get(network);
            if (step != null) scheduleRecheck(network, step);
            return;
        }
        if (recheckStep.containsKey(network)) store.log("The session on " + name + " ended; signing in again");
        if (r.state == PortalDetector.State.NO_NETWORK) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(network);
            if (nc == null || !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) {
                Notifier.update(this, getString(R.string.watching_no_internet, name));
                return;
            }
            // Android says there is a login page even though our probes got nowhere; open it anyway.
            store.log("Android reports a login page on " + name + " that the probes couldn't reach; opening it anyway");
        }
        startSolver(network, r.portalUrl, ssid);
    }

    private void startSolver(final Network network, final String url, final String ssid) {
        if (solver != null) return;
        if (PortalSolver.isBusy()) { store.log("Login page already open on screen; not starting a background attempt"); return; }
        final String name = ssid.isEmpty() ? "WiFi" : ssid;
        Notifier.signingIn(this, name);
        solving = network;
        solver = new PortalSolver(this, network, ssid, url, true, null, new PortalSolver.Listener() {
            @Override public void onStatus(String msg) { }
            @Override public void onStep(String step) { if (solving == network) Notifier.signingIn(MonitorService.this, name, step); }
            @Override public void onPageFinished(android.webkit.WebView view, String u) { }

            @Override public void onDone(PortalSolver.Outcome outcome, String detail) {
                solver = null;
                solving = null;
                Notifier.cancelSigningIn(MonitorService.this);
                switch (outcome) {
                    case SUCCESS:
                        store.log("Signed in to " + name);
                        recheckStep.put(network, 0);
                        scheduleRecheck(network, 0);
                        Notifier.success(MonitorService.this, name); // turned off with the Signed in channel
                        if (ReportSender.queued(MonitorService.this) > 0) ReportSender.schedule(MonitorService.this);
                        Notifier.update(MonitorService.this, getString(R.string.watching_online));
                        break;
                    case NEEDS_USER:
                        store.log("Needs you on " + name + ": " + detail);
                        Notifier.needsYou(MonitorService.this, network, url, name, detail);
                        Notifier.update(MonitorService.this, getString(R.string.watching_idle));
                        break;
                    default:
                        store.log("Stopped on " + name + ": " + detail);
                        Notifier.update(MonitorService.this, getString(R.string.watching_idle));
                }
            }
        });
        store.log("Login page detected on " + name + ", solving");
        solver.start();
    }
}

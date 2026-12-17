package com.captiveautologin;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Checks a specific network the same way Android does: fetch a URL that normally returns
 * "204 No Content". A redirect or an HTML page instead means a captive portal is in the way.
 * Several probe servers are tried so one blocked server (for example in China) doesn't fool us.
 */
public final class PortalDetector {

    public enum State { ONLINE, PORTAL, NO_NETWORK }

    public static final class Result {
        public final State state;
        public final String portalUrl; // where the portal wants us to go, if known

        Result(State s, String url) { state = s; portalUrl = url; }

        @Override public String toString() {
            return state + (portalUrl != null ? " " + portalUrl : "");
        }
    }

    private static final class Probe {
        final String url; final int okCode; final String okBody;
        Probe(String url, int okCode, String okBody) { this.url = url; this.okCode = okCode; this.okBody = okBody; }
    }

    private static final Probe[] PROBES = {
            new Probe("http://connectivitycheck.gstatic.com/generate_204", 204, null),
            new Probe("http://www.google.com/gen_204", 204, null),
            new Probe("http://captive.apple.com/hotspot-detect.html", 200, "Success"),
            new Probe("http://www.msftconnecttest.com/connecttest.txt", 200, "Microsoft Connect Test"),
            new Probe("http://connect.rom.miui.com/generate_204", 204, null),
    };

    public static final String PROBE_HOST = "connectivitycheck.gstatic.com";
    public static final String DEFAULT_PORTAL_TRIGGER = "http://connectivitycheck.gstatic.com/generate_204";

    private PortalDetector() { }

    /** One probe's raw result. */
    private static final class Hit {
        int code; String location; String body = "";
    }

    /** Blocking. Call off the main thread. */
    public static Result probe(Network network) { return probe(null, network); }

    /**
     * Blocking. Call off the main thread. If Android's normal name lookup fails on this network (as it does
     * with Private DNS on a WiFi that has a login page), the probe is repeated through the WiFi's own DNS.
     */
    public static Result probe(Context ctx, Network network) {
        String portal = null;
        boolean sawPortal = false;
        boolean triedWifiDns = false;
        for (Probe pr : PROBES) {
            Hit h;
            URL u;
            try {
                u = new URL(pr.url);
            } catch (IOException e) {
                continue;
            }
            try {
                h = viaUrlConnection(network, u);
            } catch (IOException e) {
                // A failed lookup, or a slow one that ran into the time limit, can both come from the phone's
                // lookups being blocked on this WiFi. Try once through the WiFi's own DNS before giving up on it.
                boolean lookupFailed = e instanceof java.net.UnknownHostException;
                if (ctx == null || network == null || (!lookupFailed && triedWifiDns)) continue;
                if (!lookupFailed) triedWifiDns = true;
                try {
                    h = viaWifiDns(ctx, network, u);
                } catch (IOException e2) {
                    continue; // try the next probe server
                }
            }
            if (h.code == pr.okCode && (pr.okBody == null || h.body.contains(pr.okBody))
                    && !(pr.okCode == 204 && h.body.length() > 0)) {
                return new Result(State.ONLINE, null);
            }
            // Anything else means something intercepted the request.
            sawPortal = true;
            try {
                if (h.code >= 300 && h.code < 400 && h.location != null && !h.location.isEmpty()) {
                    portal = new URL(u, h.location).toString();
                    break;
                }
                String meta = metaRefresh(h.body);
                if (meta != null) {
                    portal = new URL(u, meta).toString();
                    break;
                }
            } catch (IOException ignored) { }
            if (portal == null) portal = pr.url; // portal injected its page; load the probe URL itself
            break;
        }
        if (sawPortal) return new Result(State.PORTAL, portal);
        return new Result(State.NO_NETWORK, null);
    }

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";

    private static Hit viaUrlConnection(Network network, URL u) throws IOException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) (network != null ? network.openConnection(u) : u.openConnection());
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setUseCaches(false);
            c.setRequestProperty("Cache-Control", "no-cache");
            c.setRequestProperty("User-Agent", UA);
            Hit h = new Hit();
            h.code = c.getResponseCode();
            h.location = c.getHeaderField("Location");
            h.body = readSome(c);
            return h;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static Hit viaWifiDns(Context ctx, Network network, URL u) throws IOException {
        java.util.Map<String, String> hd = new java.util.HashMap<>();
        hd.put("Cache-Control", "no-cache");
        hd.put("User-Agent", UA);
        Net.Response r = Net.fetch(ctx, network, "GET", u, hd, null, 0, false);
        Hit h = new Hit();
        h.code = r.code;
        h.location = r.header("location");
        int n = Math.min(r.body.length, 16384);
        h.body = new String(r.body, 0, n, "UTF-8");
        return h;
    }

    private static String readSome(HttpURLConnection c) {
        try {
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return "";
            byte[] buf = new byte[16384];
            int total = 0, n;
            while (total < buf.length && (n = in.read(buf, total, buf.length - total)) > 0) total += n;
            in.close();
            return new String(buf, 0, total, "UTF-8");
        } catch (IOException e) {
            return "";
        }
    }

    private static String metaRefresh(String html) {
        if (html == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?is)<meta[^>]+http-equiv=[\"']?refresh[\"']?[^>]*content=[\"'][^\"']*url=([^\"'>\\s]+)")
                .matcher(html);
        if (m.find()) return m.group(1);
        m = java.util.regex.Pattern.compile("(?is)(?:window\\.)?location(?:\\.href)?\\s*=\\s*[\"']([^\"']+)[\"']").matcher(html);
        if (m.find()) return m.group(1);
        return null;
    }

    /** First connected WiFi network, or null. */
    public static Network findWifi(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
        }
        return null;
    }

    /** WiFi name if the app is allowed to read it (needs location permission and location on), else "". */
    @SuppressWarnings("deprecation")
    public static String currentSsid(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return "";
            WifiInfo wi = wm.getConnectionInfo();
            if (wi == null) return "";
            String s = wi.getSSID();
            if (s == null || s.contains("unknown ssid")) return "";
            if (s.length() > 1 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
            return s;
        } catch (RuntimeException e) {
            return "";
        }
    }

    public static String hostOf(String url) {
        try {
            String h = new URL(url).getHost();
            return h == null ? null : h.toLowerCase(java.util.Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }

    /** Hosts that are only probe servers, never a portal identity. */
    public static boolean isProbeHost(String host) {
        if (host == null) return true;
        for (Probe p : PROBES) if (host.equals(hostOf(p.url))) return true;
        return false;
    }
}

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

    public static final String DEFAULT_PORTAL_TRIGGER = "http://connectivitycheck.gstatic.com/generate_204";

    private PortalDetector() { }

    /** Blocking. Call off the main thread. */
    public static Result probe(Network network) {
        String portal = null;
        boolean sawPortal = false;
        for (Probe pr : PROBES) {
            HttpURLConnection c = null;
            try {
                URL u = new URL(pr.url);
                c = (HttpURLConnection) (network != null ? network.openConnection(u) : u.openConnection());
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(6000);
                c.setReadTimeout(6000);
                c.setUseCaches(false);
                c.setRequestProperty("Cache-Control", "no-cache");
                c.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
                int code = c.getResponseCode();
                String body = readSome(c);
                if (code == pr.okCode && (pr.okBody == null || body.contains(pr.okBody))
                        && !(pr.okCode == 204 && body.length() > 0)) {
                    return new Result(State.ONLINE, null);
                }
                // Anything else means something intercepted the request.
                sawPortal = true;
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc != null && !loc.isEmpty()) {
                        portal = new URL(u, loc).toString();
                        break;
                    }
                }
                String meta = metaRefresh(body);
                if (meta != null) {
                    portal = new URL(u, meta).toString();
                    break;
                }
                if (portal == null) portal = pr.url; // portal injected its page; load the probe URL itself
                break;
            } catch (IOException e) {
                // try the next probe server
            } finally {
                if (c != null) c.disconnect();
            }
        }
        if (sawPortal) return new Result(State.PORTAL, portal);
        return new Result(State.NO_NETWORK, null);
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

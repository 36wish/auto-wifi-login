package com.captiveautologin;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.webkit.CookieManager;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.UnknownHostException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * A small HTTP/1.1 client that talks to the WiFi network directly.
 *
 * Why it exists: with Private DNS set to a provider hostname (Settings > Network > Private DNS), Android
 * sends every name lookup to that provider. A WiFi with a login page blocks that, so pages fail with
 * "name not resolved". Android's own login screen gets around this with a system-only copy of the network
 * that skips Private DNS. Apps can't use that, so this class asks the WiFi's own DNS servers (the ones the
 * hotspot handed out) itself, then connects to the address it got back, over the WiFi only.
 *
 * Certificates are checked exactly like a normal HTTPS connection; nothing here skips them.
 */
public final class Net {

    public static final class Response {
        public int code;
        public String reason = "";
        /** Header names in lower case. */
        public final LinkedHashMap<String, List<String>> headers = new LinkedHashMap<>();
        public byte[] body = new byte[0];
        public URL url;

        public String header(String name) {
            List<String> v = headers.get(name.toLowerCase(Locale.ROOT));
            return v == null || v.isEmpty() ? null : v.get(0);
        }
    }

    private static final int CONNECT_MS = 10_000;
    private static final int READ_MS = 20_000;
    private static final int MAX_BODY = 20 * 1024 * 1024;
    private static final long CACHE_MS = 30_000; // short: before login a hotspot may answer every name with its own address
    private static final SecureRandom RNG = new SecureRandom();

    private static final class Cached { InetAddress[] addrs; long at; }
    private static final Map<String, Cached> cache = Collections.synchronizedMap(new HashMap<String, Cached>());

    private Net() { }

    // ------------------------------------------------------------------ name lookups

    /**
     * Addresses for host on this network. With preferWifiDns, ask the WiFi's own DNS servers first
     * (skipping Private DNS), then Android's normal lookup; otherwise the other way round.
     */
    public static InetAddress[] resolve(Context ctx, Network network, String host, boolean preferWifiDns)
            throws UnknownHostException {
        if (host == null || host.isEmpty()) throw new UnknownHostException("no host");
        if (isIpLiteral(host)) return new InetAddress[]{InetAddress.getByName(host)};
        String key = (network == null ? "default" : network.toString()) + "|" + host.toLowerCase(Locale.ROOT);
        Cached c = cache.get(key);
        if (c != null && System.currentTimeMillis() - c.at < CACHE_MS) return c.addrs;
        InetAddress[] out = null;
        if (preferWifiDns) out = wifiDns(ctx, network, host);
        if (out == null) {
            try {
                out = network != null ? network.getAllByName(host) : InetAddress.getAllByName(host);
            } catch (UnknownHostException e) {
                if (!preferWifiDns) out = wifiDns(ctx, network, host);
            }
        }
        if (out == null || out.length == 0) throw new UnknownHostException(host);
        Cached n = new Cached();
        n.addrs = out;
        n.at = System.currentTimeMillis();
        cache.put(key, n);
        return out;
    }

    /** True if Android's normal lookup can't find host on this network (for example because of Private DNS). */
    public static boolean systemLookupFails(Network network, String host) {
        if (network == null || host == null || isIpLiteral(host)) return false;
        try {
            network.getAllByName(host);
            return false;
        } catch (UnknownHostException e) {
            return true;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** Like systemLookupFails, but a lookup that hasn't answered within waitMs also counts as failing. */
    public static boolean systemLookupFailsWithin(final Network network, final String host, long waitMs) {
        if (network == null || host == null || isIpLiteral(host)) return false;
        final boolean[] res = {false};
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                res[0] = systemLookupFails(network, host);
                latch.countDown();
            }
        }, "lookup-check");
        t.setDaemon(true);
        t.start();
        try {
            if (!latch.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)) return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return res[0];
    }

    /** True when Private DNS is set to a named provider, which hotspots usually block before you log in. */
    public static boolean privateDnsStrict(Context ctx, Network network) {
        if (ctx == null || network == null || android.os.Build.VERSION.SDK_INT < 28) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            LinkProperties lp = cm == null ? null : cm.getLinkProperties(network);
            return lp != null && lp.getPrivateDnsServerName() != null;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    static boolean isIpLiteral(String host) {
        return host.indexOf(':') >= 0 || host.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    }

    /** Plain DNS to the servers the hotspot handed out, sent over the WiFi only. Null if nothing came back. */
    static InetAddress[] wifiDns(Context ctx, Network network, String host) {
        if (ctx == null || network == null) return null;
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        LinkProperties lp = cm.getLinkProperties(network);
        if (lp == null) return null;
        List<InetAddress> servers = new ArrayList<>(lp.getDnsServers());
        // Many hotspots also answer lookups on the router itself, even when the servers they hand out don't reply.
        try {
            for (android.net.RouteInfo ri : lp.getRoutes()) {
                if (ri.isDefaultRoute() && ri.hasGateway() && ri.getGateway() != null && !servers.contains(ri.getGateway())) {
                    servers.add(ri.getGateway());
                }
            }
        } catch (RuntimeException | LinkageError ignored) { }
        if (servers.isEmpty()) return null;
        // Try IPv4 servers first: hotspots usually only answer there.
        Collections.sort(servers, new java.util.Comparator<InetAddress>() {
            @Override public int compare(InetAddress a, InetAddress b) {
                return (a instanceof Inet4Address ? 0 : 1) - (b instanceof Inet4Address ? 0 : 1);
            }
        });
        for (int qtype : new int[]{1, 28}) { // A, then AAAA
            for (InetAddress server : servers) {
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        List<InetAddress> got = queryOnce(network, server, host, qtype);
                        if (got != null && !got.isEmpty()) return got.toArray(new InetAddress[0]);
                        if (got != null) break; // a real "no such name" answer: don't retry this server
                    } catch (IOException ignored) { }
                }
            }
        }
        return null;
    }

    /** Null on timeout, empty list on an answer without addresses. */
    private static List<InetAddress> queryOnce(Network network, InetAddress server, String host, int qtype)
            throws IOException {
        DatagramSocket ds = new DatagramSocket();
        try {
            network.bindSocket(ds);
            ds.setSoTimeout(2500);
            int id = RNG.nextInt(0x10000);
            byte[] q = buildQuery(id, host, qtype);
            ds.send(new DatagramPacket(q, q.length, server, 53));
            byte[] buf = new byte[4096];
            long until = System.currentTimeMillis() + 2500;
            while (System.currentTimeMillis() < until) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                ds.receive(p);
                // Some hotspots answer from another address than the one asked (the router answers for the
                // server it handed out), so match the reply by its id and question, not by who sent it.
                if (p.getLength() < 12) continue;
                List<InetAddress> r = parseAnswer(buf, p.getLength(), id, qtype, host);
                if (r != null) return r;
            }
            return null;
        } catch (java.net.SocketTimeoutException e) {
            return null;
        } finally {
            ds.close();
        }
    }

    static byte[] buildQuery(int id, String host, int qtype) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(id >> 8); b.write(id & 0xff);
        b.write(0x01); b.write(0x00); // recursion desired
        b.write(0); b.write(1);       // one question
        for (int i = 0; i < 6; i++) b.write(0);
        String h = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        for (String label : h.split("\\.")) {
            byte[] l = java.net.IDN.toASCII(label).getBytes("US-ASCII");
            if (l.length == 0 || l.length > 63) throw new IOException("bad name");
            b.write(l.length);
            b.write(l);
        }
        b.write(0);
        b.write(qtype >> 8); b.write(qtype & 0xff);
        b.write(0); b.write(1); // class IN
        return b.toByteArray();
    }

    /** Addresses of the wanted type from a DNS reply; null if the reply isn't ours or is malformed. */
    static List<InetAddress> parseAnswer(byte[] m, int len, int id, int qtype) {
        return parseAnswer(m, len, id, qtype, null);
    }

    /** As above; with host, the reply must also repeat our question for that name. */
    static List<InetAddress> parseAnswer(byte[] m, int len, int id, int qtype, String host) {
        try {
            if (((m[0] & 0xff) << 8 | (m[1] & 0xff)) != id) return null;
            if ((m[2] & 0x80) == 0) return null; // not a response
            int rcode = m[3] & 0x0f;
            int qd = (m[4] & 0xff) << 8 | (m[5] & 0xff);
            int an = (m[6] & 0xff) << 8 | (m[7] & 0xff);
            List<InetAddress> out = new ArrayList<>();
            if (rcode != 0) return out;
            int pos = 12;
            if (host != null) {
                if (qd < 1) return null;
                String asked = readName(m, pos, len);
                String want = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
                if (asked == null || !asked.equalsIgnoreCase(java.net.IDN.toASCII(want))) return null;
            }
            for (int i = 0; i < qd; i++) { pos = skipName(m, pos, len); pos += 4; }
            for (int i = 0; i < an && pos < len; i++) {
                pos = skipName(m, pos, len);
                int type = (m[pos] & 0xff) << 8 | (m[pos + 1] & 0xff);
                int rdlen = (m[pos + 8] & 0xff) << 8 | (m[pos + 9] & 0xff);
                pos += 10;
                if (pos + rdlen > len) break;
                if (type == qtype && ((type == 1 && rdlen == 4) || (type == 28 && rdlen == 16))) {
                    byte[] a = new byte[rdlen];
                    System.arraycopy(m, pos, a, 0, rdlen);
                    out.add(InetAddress.getByAddress(a));
                }
                pos += rdlen;
            }
            return out;
        } catch (RuntimeException | UnknownHostException e) {
            return null;
        }
    }

    /** The name at pos, without following compression pointers (a question name is never compressed). */
    private static String readName(byte[] m, int pos, int len) {
        StringBuilder sb = new StringBuilder();
        while (pos < len) {
            int l = m[pos] & 0xff;
            if (l == 0) return sb.toString();
            if ((l & 0xc0) != 0) return null;
            if (pos + 1 + l > len) return null;
            if (sb.length() > 0) sb.append('.');
            for (int i = 0; i < l; i++) sb.append((char) (m[pos + 1 + i] & 0xff));
            pos += l + 1;
        }
        return null;
    }

    private static int skipName(byte[] m, int pos, int len) {
        while (pos < len) {
            int l = m[pos] & 0xff;
            if (l == 0) return pos + 1;
            if ((l & 0xc0) == 0xc0) return pos + 2;
            pos += l + 1;
        }
        throw new IndexOutOfBoundsException();
    }

    // ------------------------------------------------------------------ HTTP

    /**
     * One request, following up to maxRedirects redirects. With webCookies, cookies are read from and
     * written to the WebView's cookie store, so the page and these requests share one session.
     */
    public static Response fetch(Context ctx, Network network, String method, URL url, Map<String, String> headers,
                                 byte[] body, int maxRedirects, boolean webCookies) throws IOException {
        String m = method.toUpperCase(Locale.ROOT);
        for (int hop = 0; ; hop++) {
            Response r = once(ctx, network, m, url, headers, body, webCookies);
            String loc = r.header("location");
            if (r.code >= 300 && r.code < 400 && r.code != 304 && loc != null && hop < maxRedirects) {
                url = new URL(url, loc);
                if (r.code == 303 || ((r.code == 301 || r.code == 302) && !m.equals("HEAD"))) {
                    m = m.equals("HEAD") ? "HEAD" : "GET";
                    body = null;
                }
                continue;
            }
            return r;
        }
    }

    private static Response once(Context ctx, Network network, String method, URL url, Map<String, String> headers,
                                 byte[] body, boolean webCookies) throws IOException {
        String scheme = url.getProtocol().toLowerCase(Locale.ROOT);
        boolean https = scheme.equals("https");
        if (!https && !scheme.equals("http")) throw new IOException("unsupported scheme " + scheme);
        String host = url.getHost();
        int port = url.getPort() > 0 ? url.getPort() : (https ? 443 : 80);
        InetAddress[] addrs = resolve(ctx, network, host, true);

        Socket sock = null;
        IOException last = null;
        for (InetAddress a : addrs) {
            try {
                Socket s = network != null ? network.getSocketFactory().createSocket() : new Socket();
                s.connect(new InetSocketAddress(a, port), CONNECT_MS);
                sock = s;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (sock == null) throw last != null ? last : new IOException("couldn't connect to " + host);
        try {
            sock.setSoTimeout(READ_MS);
            if (https) sock = tls(sock, host, port);

            StringBuilder req = new StringBuilder();
            String path = url.getFile();
            if (path == null || path.isEmpty()) path = "/";
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(host).append(url.getPort() > 0 ? ":" + url.getPort() : "").append("\r\n");
            boolean hasAccept = false;
            if (headers != null) for (Map.Entry<String, String> h : headers.entrySet()) {
                String k = h.getKey(), v = h.getValue();
                if (k == null || v == null || k.isEmpty()) continue;
                if (k.indexOf('\r') >= 0 || k.indexOf('\n') >= 0 || v.indexOf('\r') >= 0 || v.indexOf('\n') >= 0) continue;
                String lk = k.toLowerCase(Locale.ROOT);
                if (lk.equals("host") || lk.equals("connection") || lk.equals("content-length")
                        || lk.equals("transfer-encoding") || lk.equals("accept-encoding") || lk.equals("keep-alive")
                        || lk.equals("proxy-connection") || lk.equals("upgrade") || lk.equals("te")
                        || (webCookies && lk.equals("cookie"))) continue;
                if (lk.equals("accept")) hasAccept = true;
                req.append(k).append(": ").append(v).append("\r\n");
            }
            if (!hasAccept) req.append("Accept: */*\r\n");
            if (webCookies) {
                String ck = CookieManager.getInstance().getCookie(url.toString());
                if (ck != null && !ck.isEmpty() && ck.indexOf('\r') < 0 && ck.indexOf('\n') < 0) {
                    req.append("Cookie: ").append(ck).append("\r\n");
                }
            }
            req.append("Accept-Encoding: gzip\r\n");
            if (body != null || method.equals("POST") || method.equals("PUT") || method.equals("PATCH")) {
                req.append("Content-Length: ").append(body == null ? 0 : body.length).append("\r\n");
            }
            req.append("Connection: close\r\n\r\n");
            OutputStream out = sock.getOutputStream();
            out.write(req.toString().getBytes("ISO-8859-1"));
            if (body != null) out.write(body);
            out.flush();

            InputStream in = new BufferedInputStream(sock.getInputStream());
            Response r = new Response();
            r.url = url;
            byte[] headless = null; // a reply with no status line at all: the whole reply is the page
            do {
                r.headers.clear();
                String status = readLine(in);
                // Some hotspots put blank lines before the status line.
                for (int blank = 0; status != null && status.trim().isEmpty() && blank < 8; blank++) status = readLine(in);
                if (status == null) throw new IOException("empty reply from " + host);
                String st = status.trim();
                if (!st.regionMatches(true, 0, "HTTP/", 0, 5)) {
                    // No headers, just a page (old-style reply some hotspot software still sends).
                    ByteArrayOutputStream rest = new ByteArrayOutputStream();
                    rest.write(status.getBytes("ISO-8859-1"));
                    rest.write('\n');
                    try { rest.write(readAll(in)); } catch (java.net.SocketTimeoutException ignored) { }
                    headless = rest.toByteArray();
                    r.code = 200;
                    r.reason = "OK";
                    break;
                }
                String[] parts = st.split("\\s+", 3);
                int code = -1;
                if (parts.length >= 2) {
                    String digits = parts[1].replaceAll("[^0-9].*$", "");
                    try { code = Integer.parseInt(digits); } catch (NumberFormatException ignored) { }
                }
                if (code < 100 || code > 999) throw new IOException("odd reply from " + host + ": " + st);
                r.code = code;
                r.reason = parts.length > 2 ? parts[2].trim() : "";
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    int c = line.indexOf(':');
                    if (c <= 0) continue;
                    String k = line.substring(0, c).trim().toLowerCase(Locale.ROOT);
                    String v = utf8IfValid(line.substring(c + 1).trim());
                    List<String> l = r.headers.get(k);
                    if (l == null) { l = new ArrayList<>(); r.headers.put(k, l); }
                    l.add(v);
                }
            } while (r.code >= 100 && r.code < 200);
            if (headless != null) {
                r.body = headless;
                return r;
            }

            if (webCookies) {
                List<String> sc = r.headers.get("set-cookie");
                if (sc != null) for (String v : sc) CookieManager.getInstance().setCookie(url.toString(), v);
            }

            boolean noBody = method.equals("HEAD") || r.code == 204 || r.code == 304;
            byte[] raw;
            if (noBody) raw = new byte[0];
            else if (isChunked(r.header("transfer-encoding"))) raw = readChunked(in);
            else if (r.header("content-length") != null) {
                long n;
                try { n = Long.parseLong(r.header("content-length").trim()); } catch (NumberFormatException e) { n = -1; }
                raw = n >= 0 ? readExactly(in, n) : readAll(in);
            } else raw = readAll(in);

            // Packing can be named in Transfer-Encoding too ("gzip, chunked"), and a few servers do that.
            String te = r.header("transfer-encoding");
            if (te != null && te.toLowerCase(Locale.ROOT).replace("chunked", "").matches(".*\\b(x-)?(gzip|deflate)\\b.*")) {
                raw = decode(te.toLowerCase(Locale.ROOT).contains("deflate") ? "deflate" : "gzip", raw);
            }
            String enc = r.header("content-encoding");
            if (enc != null) {
                raw = decode(enc, raw);
                r.headers.remove("content-encoding");
            }
            r.body = raw;
            return r;
        } finally {
            try { sock.close(); } catch (IOException ignored) { }
        }
    }

    /**
     * Unpack a body sent with Content-Encoding. Hotspots often get this wrong: "deflate" without the
     * zlib header, or a label on a body that isn't packed at all. Anything that won't unpack is kept as it came.
     */
    static byte[] decode(String enc, byte[] raw) {
        if (enc == null || raw == null || raw.length == 0) return raw;
        enc = enc.trim().toLowerCase(Locale.ROOT);
        boolean gzipMagic = raw.length >= 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b;
        if (gzipMagic) {
            try { return nonEmpty(readAll(new GZIPInputStream(new java.io.ByteArrayInputStream(raw))), raw); } catch (IOException ignored) { }
        }
        if (enc.equals("deflate") || enc.equals("gzip") || enc.equals("x-gzip")) {
            try { return nonEmpty(readAll(new InflaterInputStream(new java.io.ByteArrayInputStream(raw))), raw); } catch (IOException ignored) { }
            try {
                return nonEmpty(readAll(new InflaterInputStream(new java.io.ByteArrayInputStream(raw), new java.util.zip.Inflater(true))), raw);
            } catch (IOException ignored) { }
        }
        return raw;
    }

    private static byte[] nonEmpty(byte[] unpacked, byte[] raw) {
        return unpacked.length > 0 ? unpacked : raw;
    }

    private static Socket tls(Socket plain, String host, int port) throws IOException {
        SSLSocketFactory f = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket s = (SSLSocket) f.createSocket(plain, host, port, true);
        if (!isIpLiteral(host)) {
            SSLParameters p = s.getSSLParameters();
            List<SNIServerName> names = new ArrayList<>();
            names.add(new SNIHostName(host));
            p.setServerNames(names);
            s.setSSLParameters(p);
        }
        s.startHandshake();
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.getSession())) {
            s.close();
            throw new SSLPeerUnverifiedException("certificate doesn't match " + host);
        }
        return s;
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 65536) throw new IOException("header line too long");
        }
        if (c == -1 && sb.length() == 0) return null;
        return sb.toString();
    }

    static boolean isChunked(String te) {
        if (te == null) return false;
        for (String part : te.split(",")) if (part.trim().equalsIgnoreCase("chunked")) return true;
        return false;
    }

    /** Header bytes arrive as ISO-8859-1 characters; turn them back into UTF-8 text when they are valid UTF-8. */
    static String utf8IfValid(String v) {
        boolean high = false;
        for (int i = 0; i < v.length(); i++) if (v.charAt(i) >= 0x80) { high = true; break; }
        if (!high) return v;
        try {
            byte[] b = v.getBytes("ISO-8859-1");
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(b)).toString();
        } catch (IOException e) {
            return v;
        }
    }

    static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String line;
            try {
                line = readLine(in);
            } catch (java.net.SocketTimeoutException e) {
                if (out.size() > 0) break; // keep what came
                throw e;
            }
            if (line == null) break;
            int semi = line.indexOf(';');
            String hex = (semi >= 0 ? line.substring(0, semi) : line).trim();
            if (hex.isEmpty()) continue;
            int n;
            try {
                n = Integer.parseInt(hex, 16);
                if (n < 0) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                // Says chunked but isn't: keep this line and everything after it as the page.
                out.write(line.getBytes("ISO-8859-1"));
                out.write('\n');
                try { out.write(readAll(in)); } catch (java.net.SocketTimeoutException ignored) { }
                break;
            }
            if (n == 0) {
                String t;
                while ((t = readLine(in)) != null && !t.isEmpty()) { /* trailers */ }
                break;
            }
            if (out.size() + n > MAX_BODY) throw new IOException("page too large");
            out.write(readExactly(in, n));
            readLine(in);
        }
        return out.toByteArray();
    }

    private static byte[] readExactly(InputStream in, long n) throws IOException {
        if (n > MAX_BODY) throw new IOException("page too large");
        byte[] b = new byte[(int) n];
        int off = 0;
        while (off < n) {
            int r;
            try {
                r = in.read(b, off, (int) n - off);
            } catch (java.net.SocketTimeoutException e) {
                if (off > 0) break; // a wrong Content-Length: keep what came
                throw e;
            }
            if (r < 0) break;
            off += r;
        }
        if (off < n) {
            byte[] t = new byte[off];
            System.arraycopy(b, 0, t, 0, off);
            return t;
        }
        return b;
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while (true) {
            try {
                n = in.read(buf);
            } catch (java.net.SocketTimeoutException e) {
                if (out.size() > 0) break; // the server kept the line open after the page: keep what came
                throw e;
            }
            if (n <= 0) break;
            out.write(buf, 0, n);
            if (out.size() > MAX_BODY) throw new IOException("page too large");
        }
        return out.toByteArray();
    }
}

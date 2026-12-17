package com.captiveautologin;
import java.io.*; import java.net.*; import java.util.*; import java.util.zip.*;
public class NetTest {
  static int fails = 0;
  static void check(String name, boolean ok, String info) { System.out.println((ok ? "ok   " : "FAIL ") + name + (ok ? "" : "  -> " + info)); if (!ok) fails++; }
  /** Serve one raw reply, optionally keeping the connection open afterwards. */
  static int serve(final byte[] reply, final boolean holdOpen) throws Exception {
    final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
    new Thread(new Runnable() { public void run() { try {
      Socket s = ss.accept(); BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream()));
      String l; while ((l = r.readLine()) != null && !l.isEmpty()) {}
      s.getOutputStream().write(reply); s.getOutputStream().flush();
      if (holdOpen) Thread.sleep(30000); s.close(); ss.close();
    } catch (Exception e) {} } }).start();
    return ss.getLocalPort();
  }
  static Net.Response get(byte[] reply, boolean hold) throws Exception {
    int port = serve(reply, hold);
    return Net.fetch(null, null, "GET", new URL("http://127.0.0.1:" + port + "/x"), new HashMap<String,String>(), null, 0, false);
  }
  static byte[] b(String s) throws Exception { return s.getBytes("ISO-8859-1"); }
  static byte[] cat(byte[] a, byte[] c) { byte[] o = Arrays.copyOf(a, a.length + c.length); System.arraycopy(c, 0, o, a.length, c.length); return o; }
  static String body(Net.Response r) throws Exception { return new String(r.body, "UTF-8"); }
  public static void main(String[] a) throws Exception {
    String html = "<html><body>Login</body></html>";
    Net.Response r;
    r = get(b("HTTP/1.1 200 OK\r\nContent-Length: " + html.length() + "\r\n\r\n" + html), false);
    check("normal reply", r.code == 200 && body(r).equals(html), body(r));
    r = get(b("\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: " + html.length() + "\r\n\r\n" + html), false);
    check("blank lines before status", r.code == 200 && body(r).equals(html), body(r));
    r = get(b(html), false);
    check("no status line at all", r.code == 200 && body(r).trim().equals(html), body(r));
    r = get(b("HTTP/1.0 302Found\r\nLocation: /login\r\n\r\n"), false);
    check("status without space", r.code == 302 && "/login".equals(r.header("location")), r.code + "");
    r = get(b("HTTP/1.1 200 OK\r\nTransfer-Encoding: Chunked\r\n\r\n" + Integer.toHexString(html.length()) + "\r\n" + html + "\r\n0\r\n\r\n"), false);
    check("Chunked in other case", body(r).equals(html), body(r));
    r = get(b("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" + html), false);
    check("says chunked but isn't", body(r).trim().equals(html), body(r));
    ByteArrayOutputStream g = new ByteArrayOutputStream(); GZIPOutputStream gz = new GZIPOutputStream(g); gz.write(b(html)); gz.close();
    byte[] gzb = g.toByteArray();
    r = get(cat(b("HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip, chunked\r\n\r\n" + Integer.toHexString(gzb.length) + "\r\n"), cat(gzb, b("\r\n0\r\n\r\n"))), false);
    check("gzip named in Transfer-Encoding", body(r).equals(html), body(r));
    r = get(b("HTTP/1.1 200 OK\r\nContent-Length: 5000\r\n\r\n" + html), true);
    check("Content-Length too big, line kept open", body(r).equals(html), body(r));
    r = get(b("HTTP/1.1 200 OK\r\n\r\n" + html), true);
    check("no length, line kept open", body(r).equals(html), body(r));
    r = get(cat(b("HTTP/1.1 302 Found\r\nLocation: /caf"), cat("\u00e9".getBytes("UTF-8"), b("\r\nContent-Length: 0\r\n\r\n"))), false);
    check("UTF-8 in a header", "/caf\u00e9".equals(r.header("location")), r.header("location"));
    // DNS: reply must repeat our question
    byte[] q = Net.buildQuery(0x1234, "example.com", 1);
    byte[] reply = Arrays.copyOf(q, q.length + 16);
    reply[2] = (byte) 0x81; reply[3] = (byte) 0x80; reply[7] = 1;
    int p = q.length; byte[] ans = {(byte)0xc0, 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 10, 0, 0, 1};
    System.arraycopy(ans, 0, reply, p, 16);
    List<InetAddress> got = Net.parseAnswer(reply, reply.length, 0x1234, 1, "example.com");
    check("DNS reply for our name", got != null && got.size() == 1 && got.get(0).getHostAddress().equals("10.0.0.1"), String.valueOf(got));
    check("DNS reply for our name, other case", Net.parseAnswer(reply, reply.length, 0x1234, 1, "EXAMPLE.com.") != null, "");
    check("DNS reply for another name is ignored", Net.parseAnswer(reply, reply.length, 0x1234, 1, "other.com") == null, "");
    // Labels
    check("HTML sent as text/plain", "text/html".equals(PortalSolver.fixMime("text/plain", b("\n<!DOCTYPE html><html>"), "http://p/x", true)), "");
    check("HTML with BOM and comment", "text/html".equals(PortalSolver.fixMime(null, b("\u00ef\u00bb\u00bf<!-- hi --><html>"), "http://p/", true)), "");
    check("script with no type", "application/javascript".equals(PortalSolver.fixMime(null, b("var a=1"), "http://p/a.js?v=2", false)), "");
    check("real text/plain stays", "text/plain".equals(PortalSolver.fixMime("text/plain", b("hello"), "http://p/t", false)), "");
    check("labelled css stays", "text/css".equals(PortalSolver.fixMime("text/css", b("<html>"), "http://p/a.css", false)), "");
    check("status text tidied", "OK".equals(PortalSolver.asciiReason("\u00e9\u00e9")) && "Moved".equals(PortalSolver.asciiReason("Moved\u00e9")), "");
    System.out.println(fails == 0 ? "ALL PASSED" : fails + " FAILED");
    System.exit(fails == 0 ? 0 : 1);
  }
}

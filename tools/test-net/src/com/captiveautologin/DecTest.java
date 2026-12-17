package com.captiveautologin;
import java.io.*; import java.util.zip.*;
public class DecTest {
  static void check(String name, String enc, byte[] in, String want) throws Exception {
    String got = new String(Net.decode(enc, in), "UTF-8");
    System.out.println((got.equals(want) ? "ok   " : "FAIL ") + name);
    if (!got.equals(want)) System.exit(1);
  }
  public static void main(String[] a) throws Exception {
    String html = "<html><body>Login to KiwiWiFi</body></html>";
    byte[] plain = html.getBytes("UTF-8");
    ByteArrayOutputStream g = new ByteArrayOutputStream(); GZIPOutputStream gz = new GZIPOutputStream(g); gz.write(plain); gz.close();
    ByteArrayOutputStream z = new ByteArrayOutputStream(); DeflaterOutputStream zo = new DeflaterOutputStream(z); zo.write(plain); zo.close();
    ByteArrayOutputStream r = new ByteArrayOutputStream(); DeflaterOutputStream ro = new DeflaterOutputStream(r, new Deflater(9, true)); ro.write(plain); ro.close();
    check("gzip", "gzip", g.toByteArray(), html);
    check("zlib deflate", "deflate", z.toByteArray(), html);
    check("raw deflate", "deflate", r.toByteArray(), html);
    check("plain labelled deflate", "deflate", plain, html);
    check("plain labelled gzip", "gzip", plain, html);
    check("gzip labelled deflate", "deflate", g.toByteArray(), html);
    check("unknown encoding", "br", plain, html);
  }
}

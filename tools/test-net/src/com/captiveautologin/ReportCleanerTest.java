package com.captiveautologin;

import org.json.JSONObject;

import java.io.File;
import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * Checks the report cleaner. Synthetic cases always run. Set FAILURES_DIR to a folder of unzipped
 * failure reports (as exported from the app) to also check that none of their personal details
 * survive. Those reports are never committed: they hold real MAC addresses and emails.
 */
public class ReportCleanerTest {
    static int fail = 0;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "ok   " : "FAIL ") + name);
        if (!ok) fail++;
    }

    public static void main(String[] a) throws Exception {
        check("email blanked", ReportCleaner.scrub("mail wifi.7wkce2@gmail.com now").equals("mail [email] now"));
        check("mac blanked", ReportCleaner.scrub("mac=c6:0c:5d:08:f5:c6;").equals("mac=[mac];"));
        check("dashed mac blanked", ReportCleaner.scrub("48-A9-8A-68-50-B9").equals("[mac]"));
        check("ip blanked", ReportCleaner.scrub("ip 10.96.141.79.").equals("ip [ip]."));
        check("token blanked", ReportCleaner.scrub("csrf ImYwMzE5YmQ5ZjRhYmI2ZDEyMTM5MGQ2MDA5YTYxMzNh end").equals("csrf [token] end"));
        check("host name kept", ReportCleaner.scrub("ap1.cloudguest.central.arubanetworks.com").equals("ap1.cloudguest.central.arubanetworks.com"));
        check("phone blanked", ReportCleaner.scrub("call +64 21 555 0199 today").contains("[number]"));
        check("short numbers kept", ReportCleaner.scrub("width 1920 and 360").equals("width 1920 and 360"));
        check("url keeps host and path", ReportCleaner.cleanUrl("https://portal.example.com/login?mac=aa:bb:cc:dd:ee:ff&ip=1.2.3.4").equals("https://portal.example.com/login"));
        check("ampersand parameters cut", ReportCleaner.cleanUrl("https://wifi.asb.co.nz/login.html&ap_mac=a4:88").equals("https://wifi.asb.co.nz/login.html"));
        String html = "<!-- https://x/?a=1 --><html><head><style>.a{}</style><script>var t='secret'</script></head>"
                + "<body><form action=\"/login?sid=abc\"><input type=hidden name=client_mac value=\"c6:0c:5d:08:f5:c6\">"
                + "<input name=email value='me@example.com'><button onclick=\"go()\">Connect</button></form></body></html>";
        String c = ReportCleaner.cleanHtml(html, 30000);
        check("html: no script, style or comment", !c.contains("secret") && !c.contains(".a{}") && !c.contains("<!--"));
        check("html: field values blanked", !c.contains("c6:0c") && !c.contains("me@example.com") && c.contains("value=\"\""));
        check("html: form address without its query", c.contains("action=\"/login\""));
        check("html: button text kept", c.contains("Connect"));
        check("html: long page cut", ReportCleaner.cleanHtml(new String(new char[50000]).replace('\0', 'x'), 1000).length() < 1100);
        String code = ReportCleaner.newCode(new SecureRandom());
        check("code looks right", code.matches("[A-HJ-NP-Z2-9]{5}-[A-HJ-NP-Z2-9]{5}"));

        String dir = System.getenv("FAILURES_DIR");
        if (dir != null && new File(dir).isDirectory()) {
            Pattern leak = Pattern.compile("@[A-Za-z0-9.-]+\\.[a-z]{2,}|(?i)\\b[0-9a-f]{2}([:-])[0-9a-f]{2}(\\1[0-9a-f]{2}){4}\\b|\\b(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\b|7wkce2|csrf_token\" value=\"[^\"]");
            File[] fs = new File(dir).listFiles();
            int n = 0;
            for (File f : fs == null ? new File[0] : fs) {
                if (!new File(f, "report.json").exists()) continue;
                JSONObject r = ReportCleaner.build(f, "ABCDE-FGHJK");
                String s = r.toString();
                java.util.regex.Matcher m = leak.matcher(s);
                boolean clean = !m.find();
                check("real report " + f.getName() + ": " + ReportCleaner.bytes(r) + " bytes, "
                        + r.getJSONArray("pages").length() + " pages" + (clean ? "" : ", leaked: " + m.group()), clean && ReportCleaner.bytes(r) <= ReportCleaner.MAX_BYTES);
                n++;
            }
            check("found real reports", n > 0);
        }
        System.out.println(fail == 0 ? "ALL PASSED (cleaner)" : fail + " FAILED (cleaner)");
        if (fail > 0) System.exit(1);
    }
}

package com.captiveautologin;

/** Checks how Check for updates reads GitHub's answer for the newest release. */
public class UpdaterTest {
    static int fail = 0;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "ok   " : "FAIL ") + name);
        if (!ok) fail++;
    }

    public static void main(String[] a) {
        check("code from tag", Updater.codeFromTag("v1.27-128") == 128);
        check("name from tag", "1.27".equals(Updater.nameFromTag("v1.27-128")));
        check("tag without a code", Updater.codeFromTag("v1.27") == -1);
        String json = "{\"tag_name\":\"v1.27-128\",\"assets\":[{\"name\":\"notes.txt\",\"browser_download_url\":\"https://github.com/"
                + Updater.REPO + "/releases/download/v1.27-128/notes.txt\"},{\"name\":\"WiFiAutologin-1.27.apk\",\"size\":190000,"
                + "\"browser_download_url\":\"https://github.com/" + Updater.REPO + "/releases/download/v1.27-128/WiFiAutologin-1.27.apk\"}]}";
        Updater.Release r = Updater.parse(json);
        check("finds the apk", r != null && r.code == 128 && r.apkUrl.endsWith("/WiFiAutologin-1.27.apk"));
        String elsewhere = json.replace("https://github.com/" + Updater.REPO, "https://example.com/x");
        check("ignores an apk hosted anywhere else", Updater.parse(elsewhere) == null);
        check("no assets means no update", Updater.parse("{\"tag_name\":\"v1.27-128\",\"assets\":[]}") == null);
        check("bad json means no update", Updater.parse("not json") == null);
        System.out.println(fail == 0 ? "ALL PASSED (updater)" : fail + " FAILED (updater)");
        if (fail > 0) System.exit(1);
    }
}

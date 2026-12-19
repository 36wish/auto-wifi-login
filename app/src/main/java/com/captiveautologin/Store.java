package com.captiveautologin;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;

/**
 * All persistent state: settings, the user's form profile, learned "recipes" per portal, and a small log.
 * Everything stays on the phone in private SharedPreferences.
 */
public final class Store {
    private static final String PREFS = "cpa";
    private static final int MAX_LOG = 300;

    public static final String[] PROFILE_KEYS = {
            "firstName", "lastName", "email", "phone", "room", "zip", "company"
    };

    private final SharedPreferences p;
    private final boolean testBuild;

    public Store(Context c) {
        p = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        testBuild = !ChipLab.BASE_PACKAGE.equals(c.getPackageName());
    }

    // ---- settings ----
    public boolean isEnabled() { return p.getBoolean("enabled", false); }
    public void setEnabled(boolean v) { p.edit().putBoolean("enabled", v).apply(); }

    /** Accepting each network's terms is built in and can't be turned off. */
    public boolean acceptTerms() { return true; }


    // ---- profile ----
    public String profile(String key) { return p.getString("profile_" + key, ""); }

    public void setProfile(String key, String value) {
        p.edit().putString("profile_" + key, value == null ? "" : value.trim()).apply();
    }

    private static final String[] MADE_UP_FIRST = {
            "Alex", "Sam", "Jordan", "Chris", "Taylor", "Jamie", "Casey", "Morgan", "Riley", "Drew", "Robin", "Kim" };
    private static final String[] MADE_UP_LAST = {
            "Smith", "Brown", "Wilson", "Taylor", "Walker", "Hall", "Young", "King", "Wright", "Clarke", "Scott", "Green" };

    /** Profile without a network in mind (generated email not included). */
    public JSONObject profileJson() { return profileJson(null); }

    /**
     * Profile as given to login pages on one portal. If an email domain is set, the email is a
     * made-up address on that domain, the same one every time for the same network.
     */
    public JSONObject profileJson(String portalKey) { return profileJson(portalKey, null); }

    /** emailOverride: an address already chosen for this connection (see {@link #freshEmail}). */
    public JSONObject profileJson(String portalKey, String emailOverride) {
        JSONObject o = new JSONObject();
        try {
            for (String k : PROFILE_KEYS) o.put(k, profile(k));
            String gen = emailOverride != null ? emailOverride : generatedEmail(portalKey);
            if (gen != null) o.put("email", gen);
            // The app no longer asks for a name, but many portals require one: make one up, the same
            // one for the same email address, so a page asked twice gets the same answer.
            String seedText = o.optString("email", "") + "|" + (portalKey == null ? "" : portalKey);
            int seed = seedText.hashCode() & 0x7fffffff;
            if (o.optString("firstName", "").isEmpty()) o.put("firstName", MADE_UP_FIRST[seed % MADE_UP_FIRST.length]);
            if (o.optString("lastName", "").isEmpty()) o.put("lastName", MADE_UP_LAST[(seed / 31) % MADE_UP_LAST.length]);
            o.put("fullName", (o.optString("firstName") + " " + o.optString("lastName")).trim());
        } catch (JSONException ignored) { }
        return o;
    }

    // ---- email domain: invent the part before the @ ----
    /** The domain to make up addresses on, or "" when Fixed email is chosen or no domain is set. */
    public String emailDomain() { return emailRandom() ? savedEmailDomain() : ""; }

    /** The domain typed on the Details page, kept even while Fixed email is chosen. */
    public String savedEmailDomain() { return cleanDomain(p.getString("emailDomain", "")); }

    /**
     * Email type on the Details page. True: Random email (made-up addresses on a domain).
     * False: Fixed email (the address typed in the Email box). Before 1.9 there was no choice,
     * so a phone with a domain already set starts on Random.
     */
    public boolean emailRandom() {
        if (p.contains("emailRandom")) return p.getBoolean("emailRandom", true);
        return !savedEmailDomain().isEmpty();
    }
    public void setEmailRandom(boolean v) { p.edit().putBoolean("emailRandom", v).apply(); }

    public void setEmailDomain(String d) { p.edit().putString("emailDomain", cleanDomain(d)).apply(); }

    public static String cleanDomain(String d) {
        if (d == null) return "";
        d = d.trim().toLowerCase(Locale.ROOT);
        int at = d.lastIndexOf('@');
        if (at >= 0) d = d.substring(at + 1);
        d = d.replaceAll("[^a-z0-9.-]", "");
        return d.contains(".") && !d.startsWith(".") && !d.endsWith(".") ? d : "";
    }

    /** True: a brand-new address on every connection. False: one fixed address per network. */
    public boolean emailPerConnection() { return p.getBoolean("emailPerConnection", true); }
    public void setEmailPerConnection(boolean v) { p.edit().putBoolean("emailPerConnection", v).apply(); }

    /** A never-used address for one connection attempt, logged so you can see what was given out. */
    public synchronized String freshEmail(String portalKey) {
        String domain = emailDomain();
        if (domain.isEmpty()) return null;
        String addr = makeLocalPart(portalKey) + "@" + domain;
        try {
            JSONArray h = new JSONArray(p.getString("emailHistory", "[]"));
            String when = new SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(new Date());
            h.put(addr + "  (" + (portalKey == null ? "unknown network" : portalKey) + ", " + when + ")");
            JSONArray trimmed = new JSONArray();
            for (int i = Math.max(0, h.length() - 20); i < h.length(); i++) trimmed.put(h.get(i));
            p.edit().putString("emailHistory", trimmed.toString()).apply();
        } catch (JSONException ignored) { }
        return addr;
    }

    /** Stable per network: e.g. "hilton.k3x9qa@yourdomain.com". Null when no domain is set. */
    public synchronized String generatedEmail(String portalKey) {
        String domain = emailDomain();
        if (domain.isEmpty()) return null;
        String key = portalKey == null || portalKey.isEmpty() ? "_default" : portalKey;
        try {
            JSONObject map = new JSONObject(p.getString("genEmails", "{}"));
            String local = map.optString(key, "");
            if (local.isEmpty()) {
                local = makeLocalPart(portalKey);
                map.put(key, local);
                p.edit().putString("genEmails", map.toString()).apply();
            }
            return local + "@" + domain;
        } catch (JSONException e) {
            return makeLocalPart(portalKey) + "@" + domain;
        }
    }

    /** Short tag from the network's site name plus random letters, so each address is unique. */
    static String makeLocalPart(String portalKey) {
        String tag = "wifi";
        if (portalKey != null && !portalKey.startsWith("ssid:")) {
            String[] parts = portalKey.split("\\.");
            String best = parts.length >= 2 ? parts[parts.length - 2] : parts[0];
            // skip generic second-level labels like co.nz / com.au
            if (parts.length >= 3 && best.matches("co|com|net|org|ac|gov|edu|ne|or")) best = parts[parts.length - 3];
            best = best.replaceAll("[^a-z0-9]", "");
            if (best.length() >= 2 && !best.matches("\\d+")) tag = best.length() > 12 ? best.substring(0, 12) : best;
        } else if (portalKey != null) {
            String s = portalKey.substring(5).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
            if (s.length() >= 2) tag = s.length() > 12 ? s.substring(0, 12) : s;
        }
        String chars = "abcdefghjkmnpqrstuvwxyz23456789";
        java.security.SecureRandom r = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder(tag).append('.');
        for (int i = 0; i < 6; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        return sb.toString();
    }

    public synchronized String describeGeneratedEmails() {
        String domain = emailDomain();
        if (domain.isEmpty()) return "";
        try {
            StringBuilder sb = new StringBuilder();
            if (emailPerConnection()) {
                JSONArray h = new JSONArray(p.getString("emailHistory", "[]"));
                if (h.length() == 0) return "";
                sb.append("Last addresses given out:");
                for (int i = h.length() - 1; i >= 0; i--) sb.append("\n• ").append(h.getString(i));
            } else {
                JSONObject map = new JSONObject(p.getString("genEmails", "{}"));
                if (map.length() == 0) return "";
                sb.append("Address used for each network:");
                Iterator<String> it = map.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    sb.append("\n• ").append(map.optString(k)).append('@').append(domain)
                            .append("  (").append(k.equals("_default") ? "unknown network" : k).append(')');
                }
            }
            return sb.toString();
        } catch (JSONException e) {
            return "";
        }
    }

    // ---- recipes: what worked on each portal, keyed by portal host ----
    private JSONObject recipesRoot() {
        try {
            return new JSONObject(p.getString("recipes", "{}"));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    public synchronized JSONObject recipe(String portalKey) {
        if (portalKey == null) return null;
        return recipesRoot().optJSONObject(portalKey);
    }

    /** pages: {"host/path": [actions...]} */
    public synchronized void saveRecipe(String portalKey, String ssid, JSONObject pages, String source) {
        if (portalKey == null) return;
        try {
            JSONObject root = recipesRoot();
            JSONObject r = root.optJSONObject(portalKey);
            if (r == null) r = new JSONObject();
            if (pages != null && pages.length() > 0) r.put("pages", pages);
            if (ssid != null && !ssid.isEmpty()) r.put("ssid", ssid);
            r.put("source", source);
            r.put("successes", r.optInt("successes", 0) + 1);
            r.put("lastUsed", System.currentTimeMillis());
            root.put(portalKey, r);
            p.edit().putString("recipes", root.toString()).apply();
        } catch (JSONException ignored) { }
    }

    public synchronized void forgetAll() { p.edit().remove("recipes").remove("genEmails").remove("emailHistory").apply(); }

    public synchronized String describeRecipes() {
        JSONObject root = recipesRoot();
        if (root.length() == 0) return "None yet. Networks appear here after the first successful sign-in.";
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat f = new SimpleDateFormat("d MMM HH:mm", Locale.getDefault());
        Iterator<String> it = root.keys();
        while (it.hasNext()) {
            String k = it.next();
            JSONObject r = root.optJSONObject(k);
            if (r == null) continue;
            String ssid = r.optString("ssid", "");
            sb.append("• ").append(ssid.isEmpty() ? k : ssid + "  (" + k + ")")
                    .append("\n   ").append(r.optInt("successes", 0)).append(" sign-ins, last ")
                    .append(f.format(new Date(r.optLong("lastUsed", 0))))
                    .append(", learned ").append(r.optString("source", "auto")).append('\n');
        }
        return sb.toString().trim();
    }

    /** All learned networks: {portalKey: {ssid, successes, lastUsed, source, pages}}. */
    public synchronized JSONObject allRecipes() { return recipesRoot(); }

    public synchronized int recipeCount() { return recipesRoot().length(); }

    /** Addresses to show the user: recent ones when a new address is used each time, else one per network. */
    public synchronized java.util.List<String> generatedEmailList() {
        java.util.List<String> out = new java.util.ArrayList<String>();
        String domain = emailDomain();
        if (domain.isEmpty()) return out;
        try {
            if (emailPerConnection()) {
                JSONArray h = new JSONArray(p.getString("emailHistory", "[]"));
                for (int i = h.length() - 1; i >= 0 && out.size() < 5; i--) out.add(h.getString(i));
            } else {
                JSONObject map = new JSONObject(p.getString("genEmails", "{}"));
                Iterator<String> it = map.keys();
                while (it.hasNext()) out.add(map.optString(it.next()) + "@" + domain);
            }
        } catch (JSONException ignored) { }
        return out;
    }

    /** Log lines, newest first, as {time, message}. */
    public synchronized java.util.List<String[]> logEntries(int max) {
        java.util.List<String[]> out = new java.util.ArrayList<String[]>();
        try {
            JSONArray a = new JSONArray(p.getString("log", "[]"));
            for (int i = a.length() - 1; i >= 0 && out.size() < max; i--) {
                String line = a.getString(i);
                int cut = line.indexOf("  ");
                out.add(cut > 0 ? new String[]{line.substring(0, cut), line.substring(cut + 2)}
                        : new String[]{"", line});
            }
        } catch (JSONException ignored) { }
        return out;
    }

    public boolean hasAnyDetails() {
        if (!emailDomain().isEmpty()) return true;
        for (String k : PROFILE_KEYS) if (!profile(k).isEmpty()) return true;
        return false;
    }

    public boolean flag(String name) { return p.getBoolean("flag_" + name, false); }
    public void setFlag(String name) { p.edit().putBoolean("flag_" + name, true).apply(); }

    // ---- debug mode and the status bar chip lab ----
    /** Turned on by tapping Version seven times in Settings. Shows the Chip lab. */
    public boolean debugMode() { return p.getBoolean("debugMode", testBuild); }
    public void setDebugMode(boolean v) { p.edit().putBoolean("debugMode", v).apply(); }

    /** The recipe the real "Logging in" notification uses, or null for the app's default. */
    ChipRecipe chipRecipe() { return ChipRecipe.fromJson(p.getString("chipRecipe", "")); }

    void setChipRecipe(ChipRecipe r) {
        if (r == null) p.edit().remove("chipRecipe").apply();
        else p.edit().putString("chipRecipe", r.toJson().toString()).apply();
    }

    /** The Chip lab's own options (custom recipe, delivery switches). */
    boolean labBool(String key, boolean def) { return p.getBoolean("lab_" + key, def); }
    void setLabBool(String key, boolean v) { p.edit().putBoolean("lab_" + key, v).apply(); }
    String labString(String key) { return p.getString("lab_" + key, ""); }
    void setLabString(String key, String v) { p.edit().putString("lab_" + key, v).apply(); }

    // ---- log ----
    public synchronized void log(String msg) {
        android.util.Log.i("CaptiveAutologin", msg);
        try {
            JSONArray a = new JSONArray(p.getString("log", "[]"));
            String ts = new SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(new Date());
            a.put(ts + "  " + msg);
            JSONArray trimmed = new JSONArray();
            for (int i = Math.max(0, a.length() - MAX_LOG); i < a.length(); i++) trimmed.put(a.get(i));
            p.edit().putString("log", trimmed.toString()).apply();
        } catch (JSONException ignored) { }
    }

    public synchronized String logText() {
        try {
            JSONArray a = new JSONArray(p.getString("log", "[]"));
            StringBuilder sb = new StringBuilder();
            for (int i = a.length() - 1; i >= 0; i--) sb.append(a.getString(i)).append('\n');
            return sb.length() == 0 ? "(empty)" : sb.toString();
        } catch (JSONException e) {
            return "(empty)";
        }
    }

    public synchronized void clearLog() { p.edit().remove("log").apply(); }
}

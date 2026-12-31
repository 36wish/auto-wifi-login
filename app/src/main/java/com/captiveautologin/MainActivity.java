package com.captiveautologin;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * The app's main screen: four pages behind a bottom navigation bar.
 * Home shows status and quick actions, Networks shows what it learned and where it got stuck,
 * Details holds what forms may ask for, and Settings holds switches and permissions.
 * Longer explanations live in {@link HelpActivity}.
 */
public final class MainActivity extends Activity {

    private static final int REQ_EXPORT = 10;
    private static final int REQ_NOTIFICATIONS = 1;
    private static final int REQ_LOCATION = 2;
    private static final String STATE_TAB = "tab";

    private static final int TAB_HOME = 0, TAB_NETWORKS = 1, TAB_DETAILS = 2, TAB_SETTINGS = 3;
    private static final int[] PAGES = {R.id.page_home, R.id.page_networks, R.id.page_details, R.id.page_settings};
    private static final int[] TITLES = {R.string.app_name, R.string.title_networks, R.string.title_details, R.string.title_settings};
    private static final int[] LABELS = {R.string.tab_home, R.string.tab_networks, R.string.tab_details, R.string.tab_settings};
    private static final int[] ICONS = {R.drawable.ic_home, R.drawable.ic_wifi, R.drawable.ic_person, R.drawable.ic_settings};

    private static final int[] FIELD_IDS = {
            R.id.f_first, R.id.f_last, R.id.f_email, R.id.f_phone, R.id.f_room, R.id.f_zip, R.id.f_company
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private Store store;
    private LayoutInflater inflater;
    private int tab = TAB_HOME;
    private boolean binding; // true while code sets switches, so listeners ignore it
    private final View[] navIndicators = new View[4];
    private final ImageView[] navIcons = new ImageView[4];
    private final TextView[] navLabels = new TextView[4];

    private Switch swEnabled, swEmailEach;
    private EditText domainField;
    private Spinner emailType;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        Ui.systemBars(this);
        store = new Store(this);
        inflater = getLayoutInflater();
        Notifier.createChannels(this);

        buildNav();
        setUpHome();
        setUpNetworks();
        setUpDetails();
        setUpSettings();
        Ui.click(findViewById(R.id.btn_help), new Runnable() {
            @Override public void run() { HelpActivity.open(MainActivity.this, 0); }
        });

        if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed()) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
        }
        if (store.isEnabled()) MonitorService.start(this);
        select(b == null ? TAB_HOME : b.getInt(STATE_TAB, TAB_HOME));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt(STATE_TAB, tab);
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
        main.postDelayed(ticker, 4000);
    }

    @Override protected void onPause() {
        main.removeCallbacks(ticker);
        saveDomain(false);
        super.onPause();
    }

    @Override public void onBackPressed() {
        if (tab != TAB_HOME) select(TAB_HOME); else super.onBackPressed();
    }

    /** Keeps the status on Home current while the screen is open. */
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (tab == TAB_HOME) refreshHome();
            main.postDelayed(this, 4000);
        }
    };

    // ---------------------------------------------------------------- navigation

    private void buildNav() {
        LinearLayout nav = findViewById(R.id.nav);
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        for (int i = 0; i < 4; i++) {
            final int index = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setBackgroundResource(tv.resourceId);
            item.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

            FrameLayout ind = new FrameLayout(this);
            ind.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 32)));
            ImageView ic = new ImageView(this);
            ic.setImageResource(ICONS[i]);
            ic.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            ind.addView(ic, new FrameLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24), Gravity.CENTER));
            item.addView(ind);

            TextView label = new TextView(this);
            label.setText(LABELS[i]);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            label.setGravity(Gravity.CENTER);
            label.setSingleLine(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(this, 4);
            item.addView(label, lp);

            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { select(index); }
            });
            navIndicators[i] = ind;
            navIcons[i] = ic;
            navLabels[i] = label;
            nav.addView(item);
        }
    }

    private void select(int index) {
        if (tab == TAB_DETAILS && index != TAB_DETAILS) saveDomain(true);
        tab = index;
        for (int i = 0; i < 4; i++) {
            boolean on = i == index;
            findViewById(PAGES[i]).setVisibility(on ? View.VISIBLE : View.GONE);
            navIndicators[i].setBackgroundResource(on ? R.drawable.bg_nav_indicator : 0);
            navIcons[i].setImageTintList(ColorStateList.valueOf(getColor(
                    on ? R.color.md_on_secondary_container : R.color.md_on_surface_variant)));
            navLabels[i].setTextColor(getColor(on ? R.color.md_on_surface : R.color.md_on_surface_variant));
            navLabels[i].setTypeface(Typeface.create(on ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
            ((View) navLabels[i].getParent()).setSelected(on);
        }
        ((TextView) findViewById(R.id.top_title)).setText(TITLES[index]);
        refresh();
    }

    private void refresh() {
        switch (tab) {
            case TAB_HOME: refreshHome(); break;
            case TAB_NETWORKS: refreshNetworks(); break;
            case TAB_DETAILS: refreshDetails(); break;
            default: refreshSettings(); break;
        }
    }

    // ---------------------------------------------------------------- home

    private void setUpHome() {
        swEnabled = findViewById(R.id.sw_enabled);
        swEnabled.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton v, boolean on) {
                if (binding) return;
                store.setEnabled(on);
                if (on) MonitorService.start(MainActivity.this); else MonitorService.stop(MainActivity.this);
                refreshHome();
                refreshSoon();
            }
        });
        Ui.click(findViewById(R.id.btn_check), new Runnable() {
            @Override public void run() {
                if (!store.isEnabled()) { toast(R.string.turn_on_first); return; }
                MonitorService.checkNow(MainActivity.this);
                toast(R.string.checking);
                refreshSoon();
            }
        });
        Ui.click(findViewById(R.id.btn_open), new Runnable() {
            @Override public void run() { startActivity(new Intent(MainActivity.this, PortalActivity.class)); }
        });
        Ui.click(findViewById(R.id.stat_networks), new Runnable() {
            @Override public void run() { select(TAB_NETWORKS); }
        });
        Ui.click(findViewById(R.id.stat_failures), new Runnable() {
            @Override public void run() { select(TAB_NETWORKS); }
        });
        Ui.click(findViewById(R.id.btn_see_all), new Runnable() {
            @Override public void run() { startActivity(new Intent(MainActivity.this, LogActivity.class)); }
        });
    }

    private void refreshHome() {
        boolean on = store.isEnabled();
        binding = true;
        swEnabled.setChecked(on);
        binding = false;

        View hero = findViewById(R.id.hero);
        hero.setBackgroundResource(on ? R.drawable.bg_card_hero_on : R.drawable.bg_card_hero_off);
        int fg = getColor(on ? R.color.md_on_primary_container : R.color.md_on_surface);
        ImageView icon = findViewById(R.id.hero_icon);
        icon.setImageResource(on ? R.drawable.ic_check_circle : R.drawable.ic_pause_circle);
        icon.setImageTintList(ColorStateList.valueOf(on ? getColor(R.color.md_primary) : getColor(R.color.md_on_surface_variant)));
        TextView title = findViewById(R.id.hero_title);
        TextView sub = findViewById(R.id.hero_sub);
        title.setText(on ? R.string.hero_on : R.string.hero_off);
        title.setTextColor(fg);
        sub.setTextColor(fg);
        swEnabled.setTextColor(fg);
        if (!on) {
            sub.setText(R.string.hero_sub_off);
        } else if (PortalSolver.isBusy()) {
            sub.setText(R.string.hero_sub_busy);
        } else if (PortalDetector.findWifi(this) == null) {
            sub.setText(R.string.hero_sub_waiting);
        } else {
            String ssid = PortalDetector.currentSsid(this);
            sub.setText(ssid.isEmpty() ? getString(R.string.hero_sub_wifi) : getString(R.string.ssid_shown, ssid));
        }

        ((TextView) findViewById(R.id.stat_networks_n)).setText(String.valueOf(store.recipeCount()));
        ((TextView) findViewById(R.id.stat_failures_n)).setText(String.valueOf(FailureLog.count(this)));

        // Setup steps that are still open.
        LinearLayout rows = findViewById(R.id.setup_rows);
        rows.removeAllViews();
        if (!store.hasAnyDetails()) {
            addSetupRow(rows, R.drawable.ic_person, R.string.setup_details, new Runnable() {
                @Override public void run() { select(TAB_DETAILS); }
            });
        }
        if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed()) {
            addSetupRow(rows, R.drawable.ic_bell, R.string.setup_notifications, new Runnable() {
                @Override public void run() { askNotifications(); }
            });
        }
        if (!batteryUnrestricted()) {
            addSetupRow(rows, R.drawable.ic_battery, R.string.setup_battery, new Runnable() {
                @Override public void run() { openBatterySettings(); }
            });
        }
        findViewById(R.id.setup_card).setVisibility(rows.getChildCount() == 0 ? View.GONE : View.VISIBLE);

        LinearLayout recent = findViewById(R.id.recent);
        recent.removeAllViews();
        List<String[]> entries = store.logEntries(3);
        if (entries.isEmpty()) {
            TextView t = new TextView(this);
            t.setTextAppearance(R.style.Text_Body);
            t.setText(R.string.recent_empty);
            recent.addView(t);
        }
        for (String[] e : entries) recent.addView(LogActivity.logRow(inflater, recent, e));
        findViewById(R.id.btn_see_all).setVisibility(entries.isEmpty() ? View.INVISIBLE : View.VISIBLE);
    }

    private void addSetupRow(LinearLayout parent, int icon, int text, Runnable action) {
        View v = inflater.inflate(R.layout.item_setup, parent, false);
        ((ImageView) v.findViewById(R.id.item_icon)).setImageResource(icon);
        ((TextView) v.findViewById(R.id.item_title)).setText(text);
        Ui.click(v, action);
        parent.addView(v);
    }

    // ---------------------------------------------------------------- networks

    private void setUpNetworks() {
        Ui.click(findViewById(R.id.btn_forget), new Runnable() {
            @Override public void run() {
                Ui.confirm(MainActivity.this, R.string.forget_title, R.string.forget_body, R.string.btn_forget_confirm,
                        new Runnable() { @Override public void run() { store.forgetAll(); refresh(); } });
            }
        });
        Ui.click(findViewById(R.id.btn_delete_failures), new Runnable() {
            @Override public void run() {
                Ui.confirm(MainActivity.this, R.string.delete_failures_title, R.string.delete_failures_body,
                        R.string.btn_delete_confirm,
                        new Runnable() { @Override public void run() { FailureLog.deleteAll(MainActivity.this); refresh(); } });
            }
        });
        Ui.click(findViewById(R.id.btn_failures_help), new Runnable() {
            @Override public void run() { HelpActivity.open(MainActivity.this, R.id.help_failures); }
        });
        Ui.click(findViewById(R.id.btn_export), new Runnable() {
            @Override public void run() {
                if (FailureLog.count(MainActivity.this) == 0) { toast(R.string.export_empty); return; }
                String name = "wifi-autologin-failures-"
                        + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new Date()) + ".zip";
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/zip")
                        .putExtra(Intent.EXTRA_TITLE, name);
                startActivityForResult(i, REQ_EXPORT);
            }
        });
    }

    private void refreshNetworks() {
        SimpleDateFormat df = new SimpleDateFormat("d MMM", Locale.getDefault());

        LinearLayout nets = findViewById(R.id.list_networks);
        nets.removeAllViews();
        JSONObject all = store.allRecipes();
        Iterator<String> it = all.keys();
        while (it.hasNext()) {
            String host = it.next();
            JSONObject r = all.optJSONObject(host);
            if (r == null) continue;
            String ssid = r.optString("ssid", "");
            StringBuilder sub = new StringBuilder();
            if (!ssid.isEmpty()) sub.append(host).append(" · ");
            int n = r.optInt("successes", 0);
            sub.append(getResources().getQuantityString(R.plurals.net_signins, n, n));
            long last = r.optLong("lastUsed", 0);
            if (last > 0) sub.append(" · ").append(getString(R.string.net_last, df.format(new Date(last))));
            String chip = "from you".equals(r.optString("source")) ? getString(R.string.net_from_you) : null;
            nets.addView(Ui.listItem(inflater, nets, R.drawable.ic_wifi, false,
                    ssid.isEmpty() ? host : ssid, sub, chip));
        }
        findViewById(R.id.btn_forget).setVisibility(nets.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        if (nets.getChildCount() == 0) {
            nets.addView(Ui.emptyItem(inflater, nets, R.drawable.ic_wifi, getString(R.string.networks_empty)));
        }

        LinearLayout fails = findViewById(R.id.list_failures);
        fails.removeAllViews();
        SimpleDateFormat tf = new SimpleDateFormat("d MMM HH:mm", Locale.getDefault());
        for (JSONObject r : FailureLog.reports(this)) {
            String ssid = r.optString("ssid"), portal = r.optString("portal");
            String sub = tf.format(new Date(r.optLong("time"))) + " · " + r.optString("reason");
            String chip = r.optBoolean("manual") ? getString(R.string.chip_your_steps) : null;
            View item = Ui.listItem(inflater, fails, R.drawable.ic_warning, true,
                    ssid.isEmpty() ? portal : ssid, sub, chip);
            final String folder = r.optString("folder");
            if (ReportSender.available(this)) {
                // Tap a failure to see exactly what would be sent, then send it.
                Ui.click(item, new Runnable() {
                    @Override public void run() {
                        ReportUi.offerSend(MainActivity.this, folder, new Runnable() {
                            @Override public void run() { refreshSettings(); }
                        });
                    }
                });
            }
            fails.addView(item);
        }
        boolean none = fails.getChildCount() == 0;
        findViewById(R.id.failure_actions).setVisibility(none ? View.GONE : View.VISIBLE);
        if (none) fails.addView(Ui.emptyItem(inflater, fails, R.drawable.ic_check_circle, getString(R.string.failures_none)));
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_EXPORT || result != RESULT_OK || data == null || data.getData() == null) return;
        try (java.io.OutputStream os = getContentResolver().openOutputStream(data.getData())) {
            int n = FailureLog.exportZip(this, os);
            Toast.makeText(this, getString(R.string.export_done, n), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.export_failed, e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    // ---------------------------------------------------------------- details

    private void setUpDetails() {
        for (int i = 0; i < FIELD_IDS.length; i++) {
            final String key = Store.PROFILE_KEYS[i];
            EditText f = findViewById(FIELD_IDS[i]);
            f.setText(store.profile(key));
            f.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(Editable s) { store.setProfile(key, s.toString()); }
            });
        }
        emailType = findViewById(R.id.sp_email_type);
        ArrayAdapter<String> types = new ArrayAdapter<String>(this, R.layout.item_spinner,
                new String[]{getString(R.string.email_type_fixed), getString(R.string.email_type_random)});
        types.setDropDownViewResource(R.layout.item_spinner_dropdown);
        emailType.setAdapter(types);
        emailType.setSelection(store.emailRandom() ? 1 : 0, false);
        emailType.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View v, int pos, long id) {
                if (binding) return;
                boolean random = pos == 1;
                if (random == store.emailRandom()) { showEmailType(); return; }
                saveDomain(false);
                store.setEmailRandom(random);
                refreshDetails();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        domainField = findViewById(R.id.f_domain);
        domainField.setText(store.savedEmailDomain());
        domainField.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) { if (!has) saveDomain(true); }
        });
        swEmailEach = findViewById(R.id.sw_email_each);
        swEmailEach.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton v, boolean on) {
                if (binding) return;
                store.setEmailPerConnection(on);
                refreshDetails();
            }
        });
        Ui.click(findViewById(R.id.btn_email_help), new Runnable() {
            @Override public void run() { HelpActivity.open(MainActivity.this, R.id.help_email); }
        });
    }

    /** Saves the email domain. showResult: rewrite the field to the cleaned value or flag it as wrong. */
    private void saveDomain(boolean showResult) {
        if (domainField == null) return;
        String raw = domainField.getText().toString().trim();
        String clean = Store.cleanDomain(raw);
        store.setEmailDomain(clean);
        if (!showResult) return;
        if (!raw.isEmpty() && clean.isEmpty()) {
            domainField.setError(getString(R.string.domain_invalid));
        } else {
            domainField.setError(null);
            if (!clean.equals(raw)) domainField.setText(clean);
        }
        refreshDetails();
    }

    /** Shows the Email box for Fixed email, or the domain, switch and addresses for Random email. */
    private void showEmailType() {
        boolean random = store.emailRandom();
        findViewById(R.id.email_fixed_group).setVisibility(random ? View.GONE : View.VISIBLE);
        findViewById(R.id.email_random_group).setVisibility(random ? View.VISIBLE : View.GONE);
    }

    private void refreshDetails() {
        binding = true;
        swEmailEach.setChecked(store.emailPerConnection());
        if (emailType.getSelectedItemPosition() != (store.emailRandom() ? 1 : 0)) {
            emailType.setSelection(store.emailRandom() ? 1 : 0, false);
        }
        binding = false;
        showEmailType();
        boolean hasDomain = !store.emailDomain().isEmpty();
        swEmailEach.setEnabled(hasDomain);
        swEmailEach.setAlpha(hasDomain ? 1f : 0.5f);
        List<String> addrs = store.generatedEmailList();
        TextView title = findViewById(R.id.gen_title);
        TextView list = findViewById(R.id.gen_list);
        title.setText(store.emailPerConnection() ? R.string.gen_recent : R.string.gen_per_network);
        StringBuilder sb = new StringBuilder();
        for (String a : addrs) { if (sb.length() > 0) sb.append('\n'); sb.append(a); }
        list.setText(sb);
        int vis = addrs.isEmpty() ? View.GONE : View.VISIBLE;
        title.setVisibility(vis);
        list.setVisibility(vis);
    }

    // ---------------------------------------------------------------- settings

    private void setUpSettings() {
        Ui.click(findViewById(R.id.row_notifications), new Runnable() {
            @Override public void run() {
                if (notificationsAllowed()) openNotificationSettings(); else askNotifications();
            }
        });
        Ui.click(findViewById(R.id.row_battery), new Runnable() {
            @Override public void run() { openBatterySettings(); }
        });
        Ui.click(findViewById(R.id.row_location), new Runnable() {
            @Override public void run() {
                if (!fineLocationAllowed()) {
                    askPermission(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION}, "askedLocation", REQ_LOCATION);
                } else if (!locationOn()) {
                    try { startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); }
                    catch (RuntimeException e) { openAppSettings(); }
                } else {
                    openAppSettings();
                }
            }
        });
        Ui.click(findViewById(R.id.row_live), new Runnable() {
            @Override public void run() {
                if (!Notifier.devOptionsOn(MainActivity.this)) {
                    toast(R.string.hint_dev_options);
                    try { startActivity(Ui.highlight(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), "build_number")); }
                    catch (RuntimeException ignored) { }
                    return;
                }
                toast(R.string.row_live_hint);
                // Flash the switch: One UI names the option after the setting it writes (a guess; harmless if wrong).
                try { startActivity(Ui.highlight(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), Notifier.LIVE_ALL_KEY)); }
                catch (RuntimeException e) { toast(R.string.row_live_no_dev); }
            }
        });
        Ui.click(findViewById(R.id.row_log), new Runnable() {
            @Override public void run() { startActivity(new Intent(MainActivity.this, LogActivity.class)); }
        });
        Ui.click(findViewById(R.id.row_help), new Runnable() {
            @Override public void run() { HelpActivity.open(MainActivity.this, 0); }
        });
        String version = "";
        try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException ignored) { }
        ((TextView) findViewById(R.id.sub_version)).setText(version);
        Ui.click(findViewById(R.id.row_reports), new Runnable() {
            @Override public void run() {
                ReportUi.choose(MainActivity.this, new Runnable() {
                    @Override public void run() { refreshSettings(); }
                });
            }
        });
        Ui.click(findViewById(R.id.row_update), new Runnable() {
            @Override public void run() {
                Updater.check(MainActivity.this, (TextView) findViewById(R.id.sub_update));
            }
        });
        // Chip lab: tapping Version seven times turned on debug mode, which showed the chip lab. Switched off.
        findViewById(R.id.row_version).setClickable(false);
        findViewById(R.id.row_version).setBackground(null);
//         // Tapping Version seven times turns on debug mode, which shows the status bar chip lab.
//         Ui.click(findViewById(R.id.row_version), new Runnable() {
//             private int taps;
//             private long last;
//             @Override public void run() {
//                 long now = android.os.SystemClock.uptimeMillis();
//                 if (now - last > 1500) taps = 0;
//                 last = now;
//                 if (store.debugMode()) { toast(R.string.debug_on); return; }
//                 taps++;
//                 if (taps >= 7) {
//                     taps = 0;
//                     store.setDebugMode(true);
//                     toast(R.string.debug_on);
//                     refreshSettings();
//                 } else if (taps >= 4) {
//                     Toast.makeText(MainActivity.this, getString(R.string.debug_taps, 7 - taps), Toast.LENGTH_SHORT).show();
//                 }
//             }
//         });
//         Ui.click(findViewById(R.id.row_lab), new Runnable() {
//             @Override public void run() { openLab(); }
//         });
    }

//     private void openLab() { startActivity(new Intent(this, ChipLabActivity.class)); }

    private void refreshSettings() {
        // Chip lab: findViewById(R.id.debug_section).setVisibility(store.debugMode() ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.sub_reports)).setText(ReportUi.subtitle(this));
        boolean notes = notificationsAllowed();
        status(R.id.sub_notifications, R.id.row_notifications_state, notes,
                notes ? R.string.row_notifications_ok : R.string.row_notifications_off);
        boolean battery = batteryUnrestricted();
        status(R.id.sub_battery, R.id.row_battery_state, battery, battery ? R.string.row_battery_ok : R.string.row_battery_no);
        int loc;
        if (!locationAllowed()) loc = R.string.row_location_no;
        else if (!fineLocationAllowed()) loc = R.string.row_location_precise;
        else if (!locationOn()) loc = R.string.row_location_off;
        else loc = R.string.row_location_ok;
        status(R.id.sub_location, R.id.row_location_state, loc == R.string.row_location_ok, loc);
        if (loc != R.string.row_location_ok) {
            // Optional, so no warning: a neutral info mark.
            ImageView st = findViewById(R.id.row_location_state);
            st.setImageResource(R.drawable.ic_info);
            st.setImageTintList(ColorStateList.valueOf(getColor(R.color.md_on_surface_variant)));
            st.setContentDescription(getString(R.string.state_optional));
        }
        // Samsung only: One UI shows the Logging in chip for this app only with this developer option on.
        View live = findViewById(R.id.row_live);
        if (ChipLab.isSamsung() && Build.VERSION.SDK_INT >= 36) {
            live.setVisibility(View.VISIBLE);
            Boolean on = Notifier.liveNotificationsForAllApps(this);
            int text = Boolean.TRUE.equals(on) ? R.string.row_live_on
                    : !Notifier.devOptionsOn(this) ? R.string.row_live_no_dev
                    : on == null ? R.string.row_live_unknown : R.string.row_live_off;
            status(R.id.sub_live, R.id.row_live_state, Boolean.TRUE.equals(on), text);
        } else {
            live.setVisibility(View.GONE);
        }
    }

    /** A row's subtitle, with a tick when it's set right and a warning when it needs a tap. */
    private void status(int sub, int stateId, boolean ok, int text) {
        ((TextView) findViewById(sub)).setText(text);
        ImageView state = findViewById(stateId);
        state.setImageResource(ok ? R.drawable.ic_check_circle : R.drawable.ic_warning);
        state.setImageTintList(ColorStateList.valueOf(getColor(ok ? R.color.md_primary : R.color.md_error)));
        state.setContentDescription(getString(ok ? R.string.state_ok : R.string.state_needs_attention));
        state.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    // ---------------------------------------------------------------- permissions and system settings

    private boolean notificationsAllowed() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean locationAllowed() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Android 10+ needs precise location to read WiFi names. */
    private boolean fineLocationAllowed() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** The phone's Location switch: off hides WiFi names even with the permission. */
    private boolean locationOn() {
        if (Build.VERSION.SDK_INT < 28) return true;
        android.location.LocationManager lm = getSystemService(android.location.LocationManager.class);
        return lm == null || lm.isLocationEnabled();
    }

    private boolean batteryUnrestricted() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT < 33) return;
        askPermission(new String[]{Manifest.permission.POST_NOTIFICATIONS}, "askedNotifications", REQ_NOTIFICATIONS);
    }

    /** Asks for a permission, or opens the app's settings once Android won't show the prompt any more. */
    private void askPermission(String[] perms, String flag, int req) {
        if (store.flag(flag) && !shouldShowRequestPermissionRationale(perms[0])) {
            boolean location = Manifest.permission.ACCESS_FINE_LOCATION.equals(perms[0]);
            toast(location ? R.string.hint_location : R.string.permission_in_settings);
            openAppSettings("permission_settings");
            return;
        }
        store.setFlag(flag);
        requestPermissions(perms, req);
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == REQ_NOTIFICATIONS) store.setFlag("askedNotifications");
        refresh();
    }

    /**
     * Battery: Android's own "Let app always run in the background?" prompt, where Allow is the one
     * button to press. Without it, the app's info page with its Battery option flashed.
     */
    @android.annotation.SuppressLint("BatteryLife")
    private void openBatterySettings() {
        if (!batteryUnrestricted()) {
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.fromParts("package", getPackageName(), null)));
                toast(R.string.hint_battery);
                return;
            } catch (RuntimeException ignored) { }
        }
        if (openAppSettings("battery")) { toast(R.string.hint_battery_page); return; }
        try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
        catch (RuntimeException e) { Toast.makeText(this, R.string.battery_fallback, Toast.LENGTH_LONG).show(); }
    }

    private void openAppSettings() { openAppSettings(null); }

    /** The app's info page; key: the option to flash, such as "permission_settings" or "battery". */
    private boolean openAppSettings(String key) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null));
            startActivity(key == null ? i : Ui.highlight(i, key));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void openNotificationSettings() {
        Notifier.createChannels(this);
        try {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        } catch (RuntimeException e) {
            openAppSettings();
        }
    }

    private void refreshSoon() {
        main.postDelayed(new Runnable() { @Override public void run() { refresh(); } }, 3000);
    }

    private void toast(int res) { Toast.makeText(this, res, Toast.LENGTH_SHORT).show(); }
}

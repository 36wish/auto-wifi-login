package com.captiveautologin;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public final class MainActivity extends Activity {

    private static final int REQ_EXPORT = 10;
    private Store store;
    private Switch swEnabled, swTerms, swNotify;
    private TextView networks, log;
    private final int[] fieldIds = {
            R.id.f_first, R.id.f_last, R.id.f_email, R.id.f_phone, R.id.f_room, R.id.f_zip, R.id.f_company
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        store = new Store(this);
        Notifier.createChannels(this);

        swEnabled = findViewById(R.id.sw_enabled);
        swTerms = findViewById(R.id.sw_terms);
        swNotify = findViewById(R.id.sw_notify);
        networks = findViewById(R.id.networks);
        log = findViewById(R.id.log);

        for (int i = 0; i < fieldIds.length; i++) {
            ((EditText) findViewById(fieldIds[i])).setText(store.profile(Store.PROFILE_KEYS[i]));
        }

        ((EditText) findViewById(R.id.f_domain)).setText(store.emailDomain());

        swEnabled.setChecked(store.isEnabled());
        swTerms.setChecked(store.acceptTerms());
        swNotify.setChecked(store.notifySuccess());

        Switch swEach = findViewById(R.id.sw_email_each);
        swEach.setChecked(store.emailPerConnection());
        swEach.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton v, boolean on) { store.setEmailPerConnection(on); refresh(); }
        });

        swEnabled.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton v, boolean on) {
                if (on && !store.acceptTerms() && !store.isEnabled()) askAboutTerms();
                setEnabled(on);
            }
        });
        swTerms.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton v, boolean on) { store.setAcceptTerms(on); }
        });
        swNotify.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton v, boolean on) { store.setNotifySuccess(on); }
        });

        click(R.id.btn_save, new Runnable() { @Override public void run() { saveProfile(); } });
        click(R.id.btn_check, new Runnable() {
            @Override public void run() {
                if (!store.isEnabled()) { toast(R.string.turn_on_first); return; }
                MonitorService.checkNow(MainActivity.this);
                toast(R.string.checking);
                refreshSoon();
            }
        });
        click(R.id.btn_open, new Runnable() {
            @Override public void run() { startActivity(new Intent(MainActivity.this, PortalActivity.class)); }
        });
        click(R.id.btn_forget, new Runnable() {
            @Override public void run() { store.forgetAll(); refresh(); }
        });
        click(R.id.btn_export, new Runnable() {
            @Override public void run() {
                if (FailureLog.count(MainActivity.this) == 0) { toast(R.string.export_empty); return; }
                String name = "wifi-autologin-failures-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmm",
                        java.util.Locale.ROOT).format(new java.util.Date()) + ".zip";
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/zip")
                        .putExtra(Intent.EXTRA_TITLE, name);
                startActivityForResult(i, REQ_EXPORT);
            }
        });
        click(R.id.btn_delete_failures, new Runnable() {
            @Override public void run() { FailureLog.deleteAll(MainActivity.this); refresh(); }
        });
        click(R.id.btn_clear_log, new Runnable() {
            @Override public void run() { store.clearLog(); refresh(); }
        });
        click(R.id.btn_location, new Runnable() {
            @Override public void run() {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION}, 2);
            }
        });
        click(R.id.btn_battery, new Runnable() {
            @Override public void run() {
                try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
                catch (RuntimeException e) { toast(R.string.battery_fallback); }
            }
        });

        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        if (store.isEnabled()) MonitorService.start(this);
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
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

    private void setEnabled(boolean on) {
        store.setEnabled(on);
        if (on) MonitorService.start(this); else MonitorService.stop(this);
        refreshSoon();
    }

    private void askAboutTerms() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.terms_dialog_title)
                .setMessage(R.string.terms_dialog_body)
                .setPositiveButton(R.string.terms_dialog_yes, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { swTerms.setChecked(true); }
                })
                .setNegativeButton(R.string.terms_dialog_no, null)
                .show();
    }

    private void saveProfile() {
        for (int i = 0; i < fieldIds.length; i++) {
            store.setProfile(Store.PROFILE_KEYS[i], ((EditText) findViewById(fieldIds[i])).getText().toString());
        }
        String rawDomain = ((EditText) findViewById(R.id.f_domain)).getText().toString().trim();
        String domain = Store.cleanDomain(rawDomain);
        store.setEmailDomain(domain);
        ((EditText) findViewById(R.id.f_domain)).setText(domain);
        toast(!rawDomain.isEmpty() && domain.isEmpty() ? R.string.domain_invalid : R.string.saved);
        refresh();
    }

    private void refresh() {
        String gen = store.describeGeneratedEmails();
        networks.setText(gen.isEmpty() ? store.describeRecipes() : store.describeRecipes() + "\n\n" + gen);
        log.setText(store.logText());
        ((TextView) findViewById(R.id.failures)).setText(FailureLog.describe(this));
        String ssid = PortalDetector.currentSsid(this);
        ((TextView) findViewById(R.id.ssid_hint)).setText(ssid.isEmpty()
                ? getString(R.string.ssid_hidden) : getString(R.string.ssid_shown, ssid));
    }

    private void refreshSoon() {
        log.postDelayed(new Runnable() { @Override public void run() { refresh(); } }, 3000);
    }

    private void click(int id, final Runnable r) {
        findViewById(id).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { r.run(); }
        });
    }

    private void toast(int res) { Toast.makeText(this, res, Toast.LENGTH_SHORT).show(); }
}

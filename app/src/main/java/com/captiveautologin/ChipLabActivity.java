// Chip lab (debug mode) is switched off: this file is commented out. To bring it back, remove the
// leading "// " from each line, and restore the lines marked "Chip lab" in AndroidManifest.xml,
// page_settings.xml, MainActivity.java, Notifier.java and tools/ui-preview ShotsTest.java.
//
// package com.captiveautologin;
//
// import android.app.Activity;
// import android.app.AlertDialog;
// import android.content.ClipData;
// import android.content.ClipboardManager;
// import android.content.DialogInterface;
// import android.content.Intent;
// import android.media.session.PlaybackState;
// import android.os.Build;
// import android.os.Bundle;
// import android.os.Handler;
// import android.os.Looper;
// import android.provider.Settings;
// import android.text.Editable;
// import android.text.TextWatcher;
// import android.view.Gravity;
// import android.view.View;
// import android.widget.AdapterView;
// import android.widget.ArrayAdapter;
// import android.widget.Button;
// import android.widget.CompoundButton;
// import android.widget.EditText;
// import android.widget.FrameLayout;
// import android.widget.ImageView;
// import android.widget.LinearLayout;
// import android.widget.Spinner;
// import android.widget.Switch;
// import android.widget.TextView;
// import android.widget.Toast;
//
// import org.json.JSONArray;
// import org.json.JSONObject;
//
// import java.text.SimpleDateFormat;
// import java.util.Date;
// import java.util.List;
// import java.util.Locale;
//
// /**
//  * Debug mode's status bar chip lab: posts test notifications made in different ways (Live Update,
//  * Samsung's extras, a "now playing" media session, a call, ...) so you can see which ones this phone
//  * shows as a chip, records what you saw, and lets the one that works drive the real Logging in chip.
//  */
// public final class ChipLabActivity extends Activity {
//
//     private static final String[] VERDICTS = {
//             "chip in status bar", "Now Bar only", "card in shade, no chip", "icon only", "nothing"};
//     private static final int[] VERDICT_LABELS = {
//             R.string.lab_saw_chip, R.string.lab_saw_nowbar, R.string.lab_saw_card, R.string.lab_saw_icon,
//             R.string.lab_saw_nothing
//     };
//
//     private final Handler main = new Handler(Looper.getMainLooper());
//     private Store store;
//     private LinearLayout content;
//     private LinearLayout phoneBox, askBox, resultsBox, editorBox;
//     private TextView runningText, inUseText;
//     private Button stopButton;
//     private ChipRecipe custom;
//     private String shownRunning = "";
//     private int shownResults = -1;
//
//     @Override protected void onCreate(Bundle b) {
//         super.onCreate(b);
//         setContentView(R.layout.activity_chip_lab);
//         Ui.systemBars(this);
//         Ui.backButton(this);
//         store = new Store(this);
//         Notifier.createChannels(this);
//         content = findViewById(R.id.lab_content);
//         stopButton = findViewById(R.id.btn_lab_stop);
//         Ui.click(stopButton, new Runnable() {
//             @Override public void run() { ChipLabService.stop(ChipLabActivity.this); refreshSoon(); }
//         });
//         custom = ChipRecipe.fromJson(store.labString("custom"));
//         if (custom == null) { custom = ChipRecipe.presets().get(0); custom.id = "X"; custom.label = getString(R.string.lab_custom_label); }
//         build();
//     }
//
//     @Override protected void onResume() {
//         super.onResume();
//         shownResults = -1;
//         refresh();
//         main.postDelayed(ticker, 1500);
//     }
//
//     @Override protected void onPause() {
//         main.removeCallbacks(ticker);
//         super.onPause();
//     }
//
//     private final Runnable ticker = new Runnable() {
//         @Override public void run() { refresh(); main.postDelayed(this, 1500); }
//     };
//
//     private void refreshSoon() {
//         main.postDelayed(new Runnable() { @Override public void run() { shownResults = -1; refresh(); } }, 600);
//     }
//
//     // ------------------------------------------------------------------ layout
//
//     private void build() {
//         content.removeAllViews();
//         body(content, getString(R.string.lab_intro));
//
//         // This phone and the settings that matter.
//         LinearLayout phone = card(content);
//         title(phone, getString(R.string.lab_h_phone));
//         phoneBox = vertical(phone);
//         if (Build.VERSION.SDK_INT >= 36) {
//             linkRow(phone, R.string.lab_open_live, new Runnable() {
//                 @Override public void run() { if (!Notifier.openChipSettings(ChipLabActivity.this)) toast(getString(R.string.chip_no_settings)); }
//             });
//         }
//         linkRow(phone, R.string.lab_open_app_notifs, new Runnable() {
//             @Override public void run() {
//                 open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
//                         .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()), null);
//             }
//         });
//         linkRow(phone, R.string.lab_open_dev, new Runnable() {
//             @Override public void run() {
//                 open(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), getString(R.string.lab_dev_hint));
//             }
//         });
//         linkRow(phone, R.string.lab_open_nowbar, new Runnable() {
//             @Override public void run() {
//                 toast(getString(R.string.lab_nowbar_hint));
//                 if (!open(new Intent("android.settings.LOCK_SCREEN_SETTINGS"), "")) open(new Intent(Settings.ACTION_SETTINGS), null);
//             }
//         });
//
//         // Running test, and what you saw last time.
//         runningText = body(content, "");
//         runningText.setPadding(0, Ui.dp(this, 12), 0, 0);
//         askBox = vertical(content);
//
//         section(getString(R.string.lab_h_quick));
//         body(content, getString(R.string.lab_quick_help));
//         LinearLayout quick = card(content);
//         quick.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
//         for (final ChipRecipe r : ChipRecipe.presets()) {
//             View row = row(quick, r.id + " · " + r.label, r.summary());
//             Ui.click(row, new Runnable() { @Override public void run() { startTest(r); } });
//             row.setOnLongClickListener(new View.OnLongClickListener() {
//                 @Override public boolean onLongClick(View v) { loadIntoEditor(r); return true; }
//             });
//         }
//         Button all = button(content, getString(R.string.lab_run_all, ChipRecipe.presets().size(), 12), R.style.Btn_Tonal);
//         Ui.click(all, new Runnable() {
//             @Override public void run() {
//                 if (!start(new Runnable() { @Override public void run() { ChipLabService.runAll(ChipLabActivity.this, 12, delay()); } })) return;
//                 afterStart();
//             }
//         });
//
//         final List<ChipRecipe> appIcon = new java.util.ArrayList<ChipRecipe>();
//         for (ChipRecipe r : ChipRecipe.presets()) if ("KLMN".contains(r.id)) appIcon.add(r);
//         Button some = button(content, getString(R.string.lab_run_some, "K", "N", 12), R.style.Btn_Text);
//         Ui.click(some, new Runnable() {
//             @Override public void run() {
//                 if (!start(new Runnable() { @Override public void run() { ChipLabService.runSome(ChipLabActivity.this, appIcon, 12, delay()); } })) return;
//                 afterStart();
//             }
//         });
//
//         section(getString(R.string.lab_h_delivery));
//         LinearLayout delivery = card(content);
//         switchRow(delivery, getString(R.string.lab_go_home), store.labBool("home", true), new Bool() {
//             @Override public void set(boolean v) { store.setLabBool("home", v); }
//         });
//         switchRow(delivery, getString(R.string.lab_wait), store.labBool("delay", true), new Bool() {
//             @Override public void set(boolean v) { store.setLabBool("delay", v); }
//         });
//
//         section(getString(R.string.lab_h_custom));
//         body(content, getString(R.string.lab_custom_help));
//         LinearLayout editorCard = card(content);
//         editorBox = vertical(editorCard);
//         buildEditor();
//
//         section(getString(R.string.lab_h_in_use));
//         LinearLayout use = card(content);
//         inUseText = body(use, "");
//         LinearLayout useButtons = horizontal(use);
//         Button tryIt = button(useButtons, getString(R.string.lab_try_in_use), R.style.Btn_Tonal);
//         Ui.click(tryIt, new Runnable() {
//             @Override public void run() {
//                 ChipRecipe r = store.chipRecipe();
//                 if (r == null) r = ChipRecipe.presets().get(0);
//                 startTest(r);
//             }
//         });
//         Button reset = button(useButtons, getString(R.string.lab_reset), R.style.Btn_Text);
//         Ui.click(reset, new Runnable() {
//             @Override public void run() { store.setChipRecipe(null); toast(getString(R.string.lab_reset_done)); refreshInUse(); }
//         });
//
//         section(getString(R.string.lab_h_results));
//         LinearLayout resultButtons = horizontal(content);
//         Ui.click(button(resultButtons, getString(R.string.lab_copy), R.style.Btn_Tonal), new Runnable() {
//             @Override public void run() { copyReport(); }
//         });
//         Ui.click(button(resultButtons, getString(R.string.lab_share), R.style.Btn_Text), new Runnable() {
//             @Override public void run() { shareReport(); }
//         });
//         Ui.click(button(resultButtons, getString(R.string.lab_clear), R.style.Btn_Text), new Runnable() {
//             @Override public void run() { ChipLab.clearResults(ChipLabActivity.this); shownResults = -1; refresh(); }
//         });
//         resultsBox = vertical(content);
//
//         section(getString(R.string.lab_h_checklist));
//         LinearLayout check = card(content);
//         TextView list = body(check, getString(R.string.lab_checklist, getPackageName()));
//         list.setTextColor(getColor(R.color.md_on_surface));
//         list.setTextIsSelectable(true);
//
//         Button off = button(content, getString(R.string.lab_debug_off), R.style.Btn_Text);
//         ((LinearLayout.LayoutParams) off.getLayoutParams()).topMargin = Ui.dp(this, 24);
//         Ui.click(off, new Runnable() {
//             @Override public void run() {
//                 ChipLabService.stop(ChipLabActivity.this);
//                 store.setDebugMode(false);
//                 toast(getString(R.string.debug_off));
//                 finish();
//             }
//         });
//     }
//
//     /** The custom test's controls, rebuilt when it starts again from a ready-made test. */
//     private void buildEditor() {
//         editorBox.removeAllViews();
//         List<ChipRecipe> presets = ChipRecipe.presets();
//         String[] from = new String[presets.size() + 1];
//         from[0] = getString(R.string.lab_from_pick);
//         for (int i = 0; i < presets.size(); i++) from[i + 1] = presets.get(i).id + " · " + presets.get(i).label;
//         spinner(editorBox, getString(R.string.lab_from), from, 0, new Pick() {
//             @Override public void set(int pos) {
//                 if (pos > 0) loadIntoEditor(ChipRecipe.presets().get(pos - 1));
//             }
//         });
//
//         label(editorBox, getString(R.string.lab_text));
//         EditText text = new EditText(this, null, 0, R.style.Field);
//         text.setText(custom.text);
//         text.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
//         text.addTextChangedListener(new TextWatcher() {
//             @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
//             @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
//             @Override public void afterTextChanged(Editable s) { custom.text = s.toString(); saveCustom(); }
//         });
//         editorBox.addView(text);
//
//         spinner(editorBox, getString(R.string.lab_style), new String[]{
//                 getString(R.string.lab_style_none), getString(R.string.lab_style_bigtext),
//                 getString(R.string.lab_style_bar), getString(R.string.lab_style_progress),
//                 getString(R.string.lab_style_media), getString(R.string.lab_style_call)}, custom.style, new Pick() {
//             @Override public void set(int pos) { custom.style = pos; saveCustom(); }
//         });
//         spinner(editorBox, getString(R.string.lab_chip), new String[]{
//                 getString(R.string.lab_chip_text), getString(R.string.lab_chip_up), getString(R.string.lab_chip_down),
//                 getString(R.string.lab_chip_when), getString(R.string.lab_chip_none)}, custom.chip, new Pick() {
//             @Override public void set(int pos) { custom.chip = pos; saveCustom(); }
//         });
//         String[] imps = new String[ChipRecipe.IMPORTANCES.length];
//         int impSel = 2;
//         for (int i = 0; i < imps.length; i++) {
//             imps[i] = ChipRecipe.importanceName(ChipRecipe.IMPORTANCES[i]);
//             if (ChipRecipe.IMPORTANCES[i] == custom.importance) impSel = i;
//         }
//         spinner(editorBox, getString(R.string.lab_importance), imps, impSel, new Pick() {
//             @Override public void set(int pos) { custom.importance = ChipRecipe.IMPORTANCES[pos]; saveCustom(); }
//         });
//         String[] cats = new String[ChipRecipe.CATEGORIES.length];
//         int catSel = 0;
//         for (int i = 0; i < cats.length; i++) {
//             cats[i] = ChipRecipe.CATEGORIES[i].isEmpty() ? getString(R.string.lab_none) : ChipRecipe.CATEGORIES[i];
//             if (ChipRecipe.CATEGORIES[i].equals(custom.category)) catSel = i;
//         }
//         spinner(editorBox, getString(R.string.lab_category), cats, catSel, new Pick() {
//             @Override public void set(int pos) { custom.category = ChipRecipe.CATEGORIES[pos]; saveCustom(); }
//         });
//         spinner(editorBox, getString(R.string.lab_fgs), new String[]{
//                 getString(R.string.lab_fgs_none), getString(R.string.lab_fgs_special), getString(R.string.lab_fgs_media)},
//                 custom.fgs, new Pick() {
//             @Override public void set(int pos) { custom.fgs = pos; saveCustom(); }
//         });
//         String[] secs = new String[ChipRecipe.SECONDS.length];
//         int secSel = 2;
//         for (int i = 0; i < secs.length; i++) {
//             secs[i] = getString(R.string.lab_seconds, ChipRecipe.SECONDS[i]);
//             if (ChipRecipe.SECONDS[i] == custom.seconds) secSel = i;
//         }
//         spinner(editorBox, getString(R.string.lab_length), secs, secSel, new Pick() {
//             @Override public void set(int pos) { custom.seconds = ChipRecipe.SECONDS[pos]; saveCustom(); }
//         });
//
//         label(editorBox, getString(R.string.lab_h_flags));
//         switchRow(editorBox, getString(R.string.lab_promote), custom.promote, new Bool() {
//             @Override public void set(boolean v) { custom.promote = v; saveCustom(); }
//         });
//         switchRow(editorBox, getString(R.string.lab_samsung_auto), custom.samsungAutomation, new Bool() {
//             @Override public void set(boolean v) { custom.samsungAutomation = v; saveCustom(); }
//         });
//         switchRow(editorBox, getString(R.string.lab_samsung_legacy), custom.samsungLegacy, new Bool() {
//             @Override public void set(boolean v) { custom.samsungLegacy = v; saveCustom(); }
//         });
//         switchRow(editorBox, getString(R.string.lab_samsung_info), custom.samsungInfo, new Bool() {
//             @Override public void set(boolean v) { custom.samsungInfo = v; saveCustom(); }
//         });
//         switchRow(editorBox, getString(R.string.lab_ongoing), custom.ongoing, new Bool() {
//             @Override public void set(boolean v) { custom.ongoing = v; saveCustom(); }
//         });
//         switchRow(editorBox, getString(R.string.lab_group), custom.ownGroup, new Bool() {
//             @Override public void set(boolean v) { custom.ownGroup = v; saveCustom(); }
//         });
//         switchRow(editorBox, getString(R.string.lab_text_icon), custom.textIcon, new Bool() {
//             @Override public void set(boolean v) { custom.textIcon = v; saveCustom(); }
//         });
//         switchRow(editorBox, getString(R.string.lab_colorized), custom.colorized, new Bool() {
//             @Override public void set(boolean v) { custom.colorized = v; saveCustom(); }
//         });
//         switchRow(editorBox, getString(R.string.lab_tick), custom.tick, new Bool() {
//             @Override public void set(boolean v) { custom.tick = v; saveCustom(); }
//         });
//
//         label(editorBox, getString(R.string.lab_h_media));
//         int[] states = {PlaybackState.STATE_PLAYING, PlaybackState.STATE_PAUSED, PlaybackState.STATE_BUFFERING};
//         int stateSel = 0;
//         for (int i = 0; i < states.length; i++) if (states[i] == custom.mediaState) stateSel = i;
//         final int[] stateValues = states;
//         spinner(editorBox, getString(R.string.lab_media_state), new String[]{
//                 getString(R.string.lab_state_playing), getString(R.string.lab_state_paused),
//                 getString(R.string.lab_state_buffering)}, stateSel, new Pick() {
//             @Override public void set(int pos) { custom.mediaState = stateValues[pos]; saveCustom(); }
//         });
//         switchRow(editorBox, getString(R.string.lab_silent_audio), custom.silentAudio, new Bool() {
//             @Override public void set(boolean v) { custom.silentAudio = v; saveCustom(); }
//         });
//         switchRow(editorBox, getString(R.string.lab_focus), custom.audioFocus, new Bool() {
//             @Override public void set(boolean v) { custom.audioFocus = v; saveCustom(); }
//         });
//
//         LinearLayout buttons = horizontal(editorBox);
//         ((LinearLayout.LayoutParams) buttons.getLayoutParams()).topMargin = Ui.dp(this, 16);
//         Ui.click(button(buttons, getString(R.string.lab_run_custom), R.style.Btn_Filled), new Runnable() {
//             @Override public void run() { startTest(custom.copy()); }
//         });
//         Ui.click(button(buttons, getString(R.string.lab_use_custom), R.style.Btn_Text), new Runnable() {
//             @Override public void run() { useForLoggingIn(custom.copy()); }
//         });
//     }
//
//     private void loadIntoEditor(ChipRecipe r) {
//         custom = r.copy();
//         custom.label = getString(R.string.lab_custom_from, r.id);
//         custom.id = "X";
//         saveCustom();
//         main.post(new Runnable() { @Override public void run() { buildEditor(); } });
//         toast(getString(R.string.lab_loaded, r.id));
//     }
//
//     private void saveCustom() { store.setLabString("custom", custom.toJson().toString()); }
//
//     // ------------------------------------------------------------------ live parts
//
//     private void refresh() {
//         if (phoneBox == null) return;
//         phoneBox.removeAllViews();
//         TextView dev = body(phoneBox, ChipLab.deviceInfo(this));
//         dev.setTextColor(getColor(R.color.md_on_surface));
//         StringBuilder sb = new StringBuilder();
//         for (String[] c : ChipLab.checks(this)) {
//             if (sb.length() > 0) sb.append('\n');
//             sb.append(c[0]).append(": ").append(c[1]);
//         }
//         TextView checks = body(phoneBox, sb.toString());
//         checks.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
//
//         String running = ChipLabService.running;
//         stopButton.setVisibility(running == null ? View.GONE : View.VISIBLE);
//         runningText.setVisibility(running == null ? View.GONE : View.VISIBLE);
//         if (running != null) runningText.setText(getString(R.string.lab_running, running));
//
//         JSONArray results = ChipLab.results(this);
//         if (results.length() != shownResults || !String.valueOf(running).equals(shownRunning)) {
//             shownResults = results.length();
//             shownRunning = String.valueOf(running);
//             renderAsk(results);
//             renderResults(results);
//         }
//         refreshInUse();
//     }
//
//     private void refreshInUse() {
//         if (inUseText == null) return;
//         ChipRecipe r = store.chipRecipe();
//         inUseText.setText(r == null ? getString(R.string.lab_in_use_default)
//                 : getString(R.string.lab_in_use, r.id + " · " + r.label, r.summary()));
//     }
//
//     /** Asks what the newest test showed, until you answer. */
//     private void renderAsk(JSONArray results) {
//         askBox.removeAllViews();
//         if (results.length() == 0) return;
//         final JSONObject last = results.optJSONObject(results.length() - 1);
//         if (last == null) return;
//         LinearLayout box = card(askBox);
//         ((LinearLayout.LayoutParams) box.getLayoutParams()).topMargin = Ui.dp(this, 12);
//         box.setBackgroundResource(R.drawable.bg_card_tonal);
//         final String verdict = last.optString("verdict", "");
//         if (verdict.isEmpty()) {
//             title(box, getString(R.string.lab_ask, last.optString("id"), last.optString("label")));
//             LinearLayout line = null;
//             for (int i = 0; i < VERDICTS.length; i++) {
//                 final String v = VERDICTS[i];
//                 if (i % 2 == 0) line = horizontal(box);
//                 Ui.click(button(line, getString(VERDICT_LABELS[i]), i == 0 ? R.style.Btn_Filled : R.style.Btn_Tonal),
//                         new Runnable() {
//                             @Override public void run() { mark(last.optLong("key"), v); }
//                         });
//             }
//         } else {
//             title(box, getString(R.string.lab_marked, last.optString("id"), verdict));
//             if (VERDICTS[0].equals(verdict) || VERDICTS[1].equals(verdict)) {
//                 final ChipRecipe r = ChipRecipe.fromJson(last.optJSONObject("recipeJson"));
//                 if (r != null) {
//                     Ui.click(button(box, getString(R.string.lab_use_this, r.id), R.style.Btn_Filled), new Runnable() {
//                         @Override public void run() { useForLoggingIn(r); }
//                     });
//                 }
//             }
//         }
//     }
//
//     private void renderResults(JSONArray results) {
//         resultsBox.removeAllViews();
//         if (results.length() == 0) {
//             body(resultsBox, getString(R.string.lab_no_results));
//             return;
//         }
//         SimpleDateFormat df = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
//         LinearLayout list = card(resultsBox);
//         list.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
//         for (int i = results.length() - 1; i >= 0; i--) {
//             final JSONObject o = results.optJSONObject(i);
//             if (o == null) continue;
//             StringBuilder sub = new StringBuilder();
//             String verdict = o.optString("verdict", "");
//             sub.append(verdict.isEmpty() ? getString(R.string.lab_not_marked) : getString(R.string.lab_saw, verdict));
//             if (o.has("error")) sub.append('\n').append(getString(R.string.lab_error, o.optString("error")));
//             JSONArray notes = o.optJSONArray("notes");
//             if (notes != null) for (int j = 0; j < notes.length(); j++) sub.append('\n').append(notes.optString(j));
//             JSONObject checks = o.optJSONObject("checks");
//             if (checks != null) sub.append('\n').append(ChipLab.describe(checks));
//             sub.append('\n').append(o.optString("recipe"));
//             View row = row(list, df.format(new Date(o.optLong("key"))) + "  " + o.optString("id") + " · " + o.optString("label"), sub);
//             Ui.click(row, new Runnable() { @Override public void run() { resultMenu(o); } });
//         }
//     }
//
//     private void resultMenu(final JSONObject o) {
//         final ChipRecipe r = ChipRecipe.fromJson(o.optJSONObject("recipeJson"));
//         String[] items = new String[VERDICTS.length + (r == null ? 0 : 2)];
//         for (int i = 0; i < VERDICTS.length; i++) items[i] = getString(R.string.lab_mark_as, getString(VERDICT_LABELS[i]));
//         if (r != null) {
//             items[VERDICTS.length] = getString(R.string.lab_run_again);
//             items[VERDICTS.length + 1] = getString(R.string.lab_use_this, r.id);
//         }
//         new AlertDialog.Builder(this)
//                 .setTitle(o.optString("id") + " · " + o.optString("label"))
//                 .setItems(items, new DialogInterface.OnClickListener() {
//                     @Override public void onClick(DialogInterface d, int which) {
//                         if (which < VERDICTS.length) mark(o.optLong("key"), VERDICTS[which]);
//                         else if (which == VERDICTS.length) startTest(r);
//                         else useForLoggingIn(r);
//                     }
//                 })
//                 .show();
//     }
//
//     private void mark(long key, String verdict) {
//         ChipLab.setVerdict(this, key, verdict);
//         shownResults = -1;
//         refresh();
//     }
//
//     private void useForLoggingIn(ChipRecipe r) {
//         store.setChipRecipe(r);
//         store.log("Logging in chip now uses Chip lab recipe " + r.id + ": " + r.summary());
//         toast(getString(R.string.lab_use_done, r.id));
//         refreshInUse();
//     }
//
//     // ------------------------------------------------------------------ running tests
//
//     private long delay() { return store.labBool("delay", true) ? 3000 : 0; }
//
//     private void startTest(final ChipRecipe r) {
//         if (!start(new Runnable() { @Override public void run() { ChipLabService.run(ChipLabActivity.this, r, delay()); } })) return;
//         afterStart();
//     }
//
//     private boolean start(Runnable r) {
//         try {
//             r.run();
//             return true;
//         } catch (RuntimeException e) {
//             toast(getString(R.string.lab_error, e.toString()));
//             return false;
//         }
//     }
//
//     private void afterStart() {
//         if (store.labBool("home", true)) {
//             toast(getString(R.string.lab_started_home));
//             try {
//                 startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
//                         .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
//             } catch (RuntimeException ignored) { }
//         } else {
//             toast(getString(R.string.lab_started));
//         }
//         refreshSoon();
//     }
//
//     private void copyReport() {
//         ClipboardManager cm = getSystemService(ClipboardManager.class);
//         if (cm == null) return;
//         cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.lab_report_name), ChipLab.report(this)));
//         toast(getString(R.string.lab_copied));
//     }
//
//     private void shareReport() {
//         Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
//                 .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.lab_report_name))
//                 .putExtra(Intent.EXTRA_TEXT, ChipLab.report(this));
//         try { startActivity(Intent.createChooser(send, getString(R.string.lab_share))); }
//         catch (RuntimeException e) { copyReport(); }
//     }
//
//     private boolean open(Intent i, String failHint) {
//         try {
//             startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
//             return true;
//         } catch (RuntimeException e) {
//             if (failHint != null && !failHint.isEmpty()) toast(failHint);
//             return false;
//         }
//     }
//
//     private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
//
//     // ------------------------------------------------------------------ small view builders
//
//     private interface Bool { void set(boolean v); }
//     private interface Pick { void set(int pos); }
//
//     private LinearLayout.LayoutParams fullWidth() {
//         return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
//     }
//
//     private LinearLayout vertical(LinearLayout parent) {
//         LinearLayout l = new LinearLayout(this);
//         l.setOrientation(LinearLayout.VERTICAL);
//         parent.addView(l, fullWidth());
//         return l;
//     }
//
//     private LinearLayout horizontal(LinearLayout parent) {
//         LinearLayout l = new LinearLayout(this);
//         l.setOrientation(LinearLayout.HORIZONTAL);
//         l.setGravity(Gravity.CENTER_VERTICAL);
//         LinearLayout.LayoutParams lp = fullWidth();
//         lp.topMargin = Ui.dp(this, 8);
//         parent.addView(l, lp);
//         return l;
//     }
//
//     private LinearLayout card(LinearLayout parent) {
//         LinearLayout l = new LinearLayout(this);
//         l.setOrientation(LinearLayout.VERTICAL);
//         l.setBackgroundResource(R.drawable.bg_card);
//         int p = Ui.dp(this, 16);
//         l.setPadding(p, p, p, p);
//         LinearLayout.LayoutParams lp = fullWidth();
//         lp.topMargin = Ui.dp(this, 8);
//         parent.addView(l, lp);
//         return l;
//     }
//
//     private void section(String text) {
//         TextView t = new TextView(this, null, 0, R.style.Text_Section);
//         t.setText(text);
//         if (Build.VERSION.SDK_INT >= 28) t.setAccessibilityHeading(true);
//         content.addView(t, fullWidth());
//     }
//
//     private void title(LinearLayout parent, String text) {
//         TextView t = new TextView(this, null, 0, R.style.Text_TitleMedium);
//         t.setText(text);
//         LinearLayout.LayoutParams lp = fullWidth();
//         lp.bottomMargin = Ui.dp(this, 4);
//         parent.addView(t, lp);
//     }
//
//     private TextView body(LinearLayout parent, CharSequence text) {
//         TextView t = new TextView(this, null, 0, R.style.Text_Body);
//         t.setText(text);
//         t.setTextIsSelectable(false);
//         parent.addView(t, fullWidth());
//         return t;
//     }
//
//     private void label(LinearLayout parent, String text) {
//         TextView t = new TextView(this, null, 0, R.style.Text_Label);
//         t.setText(text);
//         LinearLayout.LayoutParams lp = fullWidth();
//         lp.topMargin = Ui.dp(this, 14);
//         lp.bottomMargin = Ui.dp(this, 6);
//         parent.addView(t, lp);
//     }
//
//     private Button button(LinearLayout parent, String text, int style) {
//         Button b = new Button(this, null, 0, style);
//         b.setText(text);
//         LinearLayout.LayoutParams lp;
//         if (parent.getOrientation() == LinearLayout.HORIZONTAL) {
//             lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
//             if (parent.getChildCount() > 0) lp.setMarginStart(Ui.dp(this, 8));
//         } else {
//             lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
//             lp.topMargin = Ui.dp(this, 8);
//         }
//         parent.addView(b, lp);
//         return b;
//     }
//
//     /** A tappable list row: title over a smaller line. */
//     private View row(LinearLayout parent, CharSequence title, CharSequence sub) {
//         LinearLayout r = new LinearLayout(this);
//         r.setOrientation(LinearLayout.VERTICAL);
//         int h = Ui.dp(this, 16), v = Ui.dp(this, 10);
//         r.setPadding(h, v, h, v);
//         android.util.TypedValue tv = new android.util.TypedValue();
//         getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
//         r.setBackgroundResource(tv.resourceId);
//         TextView t = new TextView(this, null, 0, R.style.Text_BodyLarge);
//         t.setText(title);
//         r.addView(t, fullWidth());
//         if (sub != null && sub.length() > 0) {
//             TextView s = new TextView(this, null, 0, R.style.Text_Body);
//             s.setText(sub);
//             s.setTextSize(12);
//             r.addView(s, fullWidth());
//         }
//         parent.addView(r, fullWidth());
//         return r;
//     }
//
//     /** A settings shortcut: text and a chevron. */
//     private void linkRow(LinearLayout parent, int text, Runnable action) {
//         LinearLayout r = new LinearLayout(this);
//         r.setOrientation(LinearLayout.HORIZONTAL);
//         r.setGravity(Gravity.CENTER_VERTICAL);
//         r.setMinimumHeight(Ui.dp(this, 48));
//         android.util.TypedValue tv = new android.util.TypedValue();
//         getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
//         r.setBackgroundResource(tv.resourceId);
//         TextView t = new TextView(this, null, 0, R.style.Text_BodyLarge);
//         t.setText(text);
//         t.setTextColor(getColor(R.color.md_primary_text));
//         r.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
//         ImageView chev = new ImageView(this);
//         chev.setImageResource(R.drawable.ic_chevron);
//         chev.setImageTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.md_on_surface_variant)));
//         chev.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
//         r.addView(chev, new LinearLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24)));
//         Ui.click(r, action);
//         parent.addView(r, fullWidth());
//     }
//
//     private void switchRow(LinearLayout parent, String text, boolean on, final Bool onChange) {
//         Switch s = new Switch(this);
//         s.setText(text);
//         s.setTextAppearance(R.style.Text_BodyLarge);
//         s.setMinHeight(Ui.dp(this, 48));
//         s.setChecked(on);
//         s.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
//             @Override public void onCheckedChanged(CompoundButton b, boolean v) { onChange.set(v); }
//         });
//         parent.addView(s, fullWidth());
//     }
//
//     private void spinner(LinearLayout parent, String text, String[] items, int selected, final Pick onPick) {
//         label(parent, text);
//         FrameLayout frame = new FrameLayout(this);
//         Spinner sp = new Spinner(this, Spinner.MODE_DROPDOWN);
//         sp.setBackgroundResource(R.drawable.bg_field);
//         sp.setPopupBackgroundResource(R.drawable.bg_card);
//         sp.setMinimumHeight(Ui.dp(this, 52));
//         ArrayAdapter<String> ad = new ArrayAdapter<String>(this, R.layout.item_spinner, items);
//         ad.setDropDownViewResource(R.layout.item_spinner_dropdown);
//         sp.setAdapter(ad);
//         sp.setSelection(Math.max(0, Math.min(items.length - 1, selected)), false);
//         final int[] last = {sp.getSelectedItemPosition()};
//         sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
//             @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
//                 if (pos == last[0]) return;
//                 last[0] = pos;
//                 onPick.set(pos);
//             }
//             @Override public void onNothingSelected(AdapterView<?> p) { }
//         });
//         frame.addView(sp, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
//         ImageView arrow = new ImageView(this);
//         arrow.setImageResource(R.drawable.ic_chevron);
//         arrow.setRotation(90);
//         arrow.setImageTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.md_on_surface_variant)));
//         arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
//         FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24), Gravity.END | Gravity.CENTER_VERTICAL);
//         alp.setMarginEnd(Ui.dp(this, 14));
//         frame.addView(arrow, alp);
//         parent.addView(frame, fullWidth());
//     }
// }

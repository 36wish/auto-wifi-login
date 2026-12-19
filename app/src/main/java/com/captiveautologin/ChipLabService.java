// Chip lab (debug mode) is switched off: this file is commented out. To bring it back, remove the
// leading "// " from each line, and restore the lines marked "Chip lab" in AndroidManifest.xml,
// page_settings.xml, MainActivity.java, Notifier.java and tools/ui-preview ShotsTest.java.
//
// package com.captiveautologin;
//
// import android.app.Notification;
// import android.app.NotificationManager;
// import android.app.PendingIntent;
// import android.app.Service;
// import android.content.Context;
// import android.content.Intent;
// import android.content.pm.ServiceInfo;
// import android.os.Build;
// import android.os.Handler;
// import android.os.IBinder;
// import android.os.Looper;
//
// import org.json.JSONObject;
//
// import java.util.ArrayList;
// import java.util.List;
// import java.util.Locale;
//
// /**
//  * Runs Chip lab tests (debug mode). A foreground service, so a test keeps going and keeps ticking
//  * after you leave the app, which you have to do: phones may hide an app's chip while the app is open.
//  *
//  * Each test is posted fresh. Recipes that ask for it become this service's own notification;
//  * the others are posted beside a quiet holder notification, the way the real watcher works.
//  */
// public final class ChipLabService extends Service {
//
//     static final int ID_TEST = 40;
//     static final int ID_HOLD = 41;
//     private static final String ACTION_STOP = "com.captiveautologin.CHIPLAB_STOP";
//     private static final String EXTRA_RECIPES = "recipes";
//     private static final String EXTRA_DELAY = "delay";
//     private static final String EXTRA_STEP = "step";
//     private static final String EXTRA_CYCLE = "cycle";
//     private static final long GAP_MS = 2000;
//
//     /** What is running, for the Chip lab screen. Null when idle. */
//     static volatile String running;
//     /** Key of the newest result, so the screen can ask what you saw. */
//     static volatile long lastResultKey;
//
//     private final Handler main = new Handler(Looper.getMainLooper());
//     private NotificationManager nm;
//     private final List<ChipRecipe> queue = new ArrayList<ChipRecipe>();
//     private boolean cycle;
//     private int stepSeconds;
//     private int index;
//     private boolean holding;
//     private ChipRecipe current;
//     private ChipLab.Content content;
//     private String baseTitle;
//     /** Foreground service type while the test is the service's own notification, else -1. */
//     private int testFgsType = -1;
//
//     static void run(Context c, ChipRecipe r, long delayMs) {
//         List<ChipRecipe> one = new ArrayList<ChipRecipe>();
//         one.add(r);
//         start(c, one, false, 0, delayMs);
//     }
//
//     static void runAll(Context c, int stepSeconds, long delayMs) {
//         start(c, ChipRecipe.presets(), true, stepSeconds, delayMs);
//     }
//
//     /** Runs several tests in turn, like runAll. */
//     static void runSome(Context c, List<ChipRecipe> recipes, int stepSeconds, long delayMs) {
//         start(c, recipes, true, stepSeconds, delayMs);
//     }
//
//     private static void start(Context c, List<ChipRecipe> recipes, boolean cycle, int stepSeconds, long delayMs) {
//         c.startForegroundService(intent(c, recipes, cycle, stepSeconds, delayMs));
//     }
//
//     static Intent intent(Context c, List<ChipRecipe> recipes, boolean cycle, int stepSeconds, long delayMs) {
//         org.json.JSONArray a = new org.json.JSONArray();
//         for (ChipRecipe r : recipes) a.put(r.toJson());
//         return new Intent(c, ChipLabService.class)
//                 .putExtra(EXTRA_RECIPES, a.toString())
//                 .putExtra(EXTRA_CYCLE, cycle)
//                 .putExtra(EXTRA_STEP, stepSeconds)
//                 .putExtra(EXTRA_DELAY, delayMs);
//     }
//
//     static void stop(Context c) {
//         c.startService(new Intent(c, ChipLabService.class).setAction(ACTION_STOP));
//     }
//
//     @Override public void onCreate() {
//         super.onCreate();
//         nm = getSystemService(NotificationManager.class);
//         Notifier.createChannels(this);
//     }
//
//     @Override public int onStartCommand(Intent intent, int flags, int startId) {
//         if (intent == null || ACTION_STOP.equals(intent.getAction())) {
//             finish();
//             return START_NOT_STICKY;
//         }
//         main.removeCallbacksAndMessages(null);
//         hold(); // first, so a test that was the service's own notification is let go and can be cancelled
//         clearTest();
//         queue.clear();
//         try {
//             org.json.JSONArray a = new org.json.JSONArray(intent.getStringExtra(EXTRA_RECIPES));
//             for (int i = 0; i < a.length(); i++) {
//                 ChipRecipe r = ChipRecipe.fromJson(a.getJSONObject(i));
//                 if (r != null) queue.add(r);
//             }
//         } catch (Exception ignored) { }
//         if (queue.isEmpty()) { finish(); return START_NOT_STICKY; }
//         cycle = intent.getBooleanExtra(EXTRA_CYCLE, false);
//         stepSeconds = intent.getIntExtra(EXTRA_STEP, 10);
//         index = 0;
//         running = cycle ? getString(R.string.lab_running_all) : queue.get(0).id + " · " + queue.get(0).label;
//         main.postDelayed(new Runnable() { @Override public void run() { runStep(); } },
//                 Math.max(0, intent.getLongExtra(EXTRA_DELAY, 0)));
//         return START_NOT_STICKY;
//     }
//
//     @Override public void onDestroy() {
//         main.removeCallbacksAndMessages(null);
//         clearTest();
//         running = null;
//         super.onDestroy();
//     }
//
//     @Override public IBinder onBind(Intent intent) { return null; }
//
//     // ------------------------------------------------------------------ steps
//
//     private void runStep() {
//         if (index >= queue.size()) { finish(); return; }
//         final ChipRecipe r = queue.get(index);
//         hold();
//         clearTest();
//         current = r;
//         int seconds = cycle ? stepSeconds : r.seconds;
//         String chip = cycle ? getString(R.string.lab_cycle_chip, r.id) : r.text;
//         running = (cycle ? getString(R.string.lab_cycle_step, index + 1, queue.size()) + " " : "") + r.id + " · " + r.label;
//
//         final ChipLab.Content k = new ChipLab.Content();
//         content = k;
//         k.channel = ChipLab.channel(this, r.importance);
//         k.chipText = chip;
//         k.iconText = getString(R.string.signing_in_icon);
//         k.group = ChipLab.GROUP_TEST;
//         k.start = System.currentTimeMillis();
//         k.end = k.start + seconds * 1000L;
//         k.open = PendingIntent.getActivity(this, 40, new Intent(this, ChipLabActivity.class)
//                         .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
//                 PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
//         k.stop = PendingIntent.getService(this, 41, new Intent(this, ChipLabService.class).setAction(ACTION_STOP),
//                 PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
//         k.stopLabel = getString(R.string.lab_stop);
//         boolean media = r.style == ChipRecipe.STYLE_MEDIA;
//         baseTitle = media ? chip : getString(R.string.lab_test_title, r.id, r.label);
//         k.title = r.tick ? tickTitle(k) : baseTitle;
//         k.body = media ? getString(R.string.lab_media_artist, r.id) : r.summary();
//
//         String error = null;
//         Notification n = null;
//         try {
//             if (media) {
//                 k.media = ChipLab.LAB_MEDIA.start(this, r, k.title, k.body, k.end - k.start, 0, new Runnable() {
//                     @Override public void run() { main.post(new Runnable() { @Override public void run() { finish(); } }); }
//                 });
//             }
//             n = ChipLab.build(this, r, k);
//             int fgs = r.fgs;
//             if (r.style == ChipRecipe.STYLE_CALL && fgs == ChipRecipe.FGS_NONE) {
//                 fgs = ChipRecipe.FGS_SPECIAL_USE;
//                 k.notes.add("CallStyle must belong to a foreground service, so posted as one");
//             }
//             if (fgs != ChipRecipe.FGS_NONE) {
//                 try {
//                     int type = fgs == ChipRecipe.FGS_MEDIA
//                             ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK : specialUseType();
//                     foreground(ID_TEST, n, type);
//                     testFgsType = type;
//                     holding = false;
//                 } catch (RuntimeException e) {
//                     k.notes.add("as foreground service: " + e);
//                     hold();
//                     nm.notify(ID_TEST, n);
//                 }
//             } else {
//                 hold();
//                 nm.notify(ID_TEST, n);
//             }
//         } catch (RuntimeException e) {
//             error = e.toString();
//         }
//
//         final Notification posted = n;
//         final long key = ChipLab.addResult(this, r, chip, error, new ArrayList<String>(k.notes), null);
//         lastResultKey = key;
//         main.postDelayed(new Runnable() {
//             @Override public void run() {
//                 JSONObject checks = ChipLab.inspect(ChipLabService.this, ID_TEST, posted);
//                 ChipLab.updateChecks(ChipLabService.this, key, checks);
//                 new Store(ChipLabService.this).log("Chip lab " + r.id + ": " + ChipLab.describe(checks));
//             }
//         }, 1500);
//
//         if (r.tick && error == null) main.postDelayed(tick, 1000);
//         main.postDelayed(new Runnable() {
//             @Override public void run() {
//                 index++;
//                 if (index >= queue.size()) { finish(); return; }
//                 hold();
//                 clearTest();
//                 main.postDelayed(new Runnable() { @Override public void run() { runStep(); } }, GAP_MS);
//             }
//         }, seconds * 1000L);
//     }
//
//     /** Posts the test again every second with the time left in it. */
//     private final Runnable tick = new Runnable() {
//         @Override public void run() {
//             ChipRecipe r = current;
//             ChipLab.Content k = content;
//             if (r == null || k == null) return;
//             long now = System.currentTimeMillis();
//             if (now >= k.end) return;
//             k.title = tickTitle(k);
//             if (r.style == ChipRecipe.STYLE_MEDIA) {
//                 ChipLab.LAB_MEDIA.update(r, k.title, k.body, k.end - k.start, now - k.start);
//             }
//             if (r.chip == ChipRecipe.CHIP_SHORT_TEXT && !cycle) k.chipText = left(k);
//             k.notes.clear();
//             try {
//                 Notification n = ChipLab.build(ChipLabService.this, r, k);
//                 if (testFgsType >= 0 && !holding) foreground(ID_TEST, n, testFgsType);
//                 else nm.notify(ID_TEST, n);
//             } catch (RuntimeException ignored) { }
//             main.postDelayed(this, 1000 - (now - k.start) % 1000);
//         }
//     };
//
//     private String tickTitle(ChipLab.Content k) {
//         return baseTitle + " " + left(k);
//     }
//
//     private static String left(ChipLab.Content k) {
//         long ms = Math.max(0, k.end - System.currentTimeMillis());
//         long s = (ms + 999) / 1000;
//         return (s / 60) + ":" + String.format(Locale.ROOT, "%02d", s % 60);
//     }
//
//     // ------------------------------------------------------------------ foreground handling
//
//     /** A quiet notification that keeps the service in the foreground while a test isn't its notification. */
//     private void hold() {
//         if (holding) return;
//         PendingIntent stop = PendingIntent.getService(this, 41, new Intent(this, ChipLabService.class).setAction(ACTION_STOP),
//                 PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
//         PendingIntent open = PendingIntent.getActivity(this, 40, new Intent(this, ChipLabActivity.class)
//                         .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
//                 PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
//         Notification n = new Notification.Builder(this, Notifier.CH_WATCH)
//                 .setSmallIcon(R.drawable.ic_stat)
//                 .setContentTitle(getString(R.string.lab_hold_title))
//                 .setContentIntent(open)
//                 .addAction(new Notification.Action.Builder(
//                         android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_close),
//                         getString(R.string.lab_stop), stop).build())
//                 .setOngoing(true)
//                 .setShowWhen(false)
//                 .setGroup("chiplab_hold")
//                 .setCategory(Notification.CATEGORY_SERVICE)
//                 .build();
//         try {
//             foreground(ID_HOLD, n, specialUseType());
//             holding = true;
//             testFgsType = -1;
//         } catch (RuntimeException e) {
//             new Store(this).log("Chip lab couldn't start: " + e);
//         }
//     }
//
//     private void foreground(int id, Notification n, int type) {
//         if (Build.VERSION.SDK_INT >= 29 && type != 0) startForeground(id, n, type);
//         else startForeground(id, n);
//     }
//
//     private static int specialUseType() {
//         return Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
//     }
//
//     private void clearTest() {
//         main.removeCallbacks(tick);
//         if (nm != null) nm.cancel(ID_TEST);
//         ChipLab.LAB_MEDIA.stop(this);
//         current = null;
//         content = null;
//     }
//
//     private void finish() {
//         main.removeCallbacksAndMessages(null);
//         clearTest();
//         running = null;
//         try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (RuntimeException ignored) { }
//         if (nm != null) { nm.cancel(ID_HOLD); nm.cancel(ID_TEST); }
//         holding = false;
//         stopSelf();
//     }
// }

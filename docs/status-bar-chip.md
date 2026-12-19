# The "Logging in" status bar chip on a Galaxy S25

While the app works on a login page it posts a "Signing in" notification and asks Android to show it
as a small chip in the status bar. On a Pixel with Android 16 that is enough. On Samsung phones
it usually isn't: One UI adds its own rules on top of Android's. This page collects what is known
(December 2026) and how to find out what works on your phone with the Chip lab in debug mode.

## Turn on debug mode and open the Chip lab

1. Open the app, go to **Settings**, and tap **Version** seven times.
2. A **Debug** section appears with **Status bar chip lab**. Open it.
3. Tap a quick test (A to J). The app goes to the home screen and posts the test 3 seconds later.
   Look at the status bar, then come back: the lab asks what you saw.
4. **Run all** posts every quick test in turn, 12 seconds each, with "Test A", "Test B" ... as the chip text,
   so you can tell them apart. Tap each result afterwards to mark what it showed.
5. When one shows a chip, press **Use … for the Logging in chip**. The real notification then uses that recipe.
   **Back to default** undoes it.
6. **Copy** at the top of Results puts a text report on the clipboard (phone, One UI version,
   each setting below, every test with what Android did and what you saw).

To hide the lab again, use **Turn off debug mode** at the bottom of the lab.

### The quick tests

| Test | What it posts | Why |
|---|---|---|
| A | Android 16 Live Update: ongoing, progress bar, `setRequestPromotedOngoing`, `setShortCriticalText("Logging in")` | What the app did up to 1.16 |
| B | A plus Samsung's `android.ongoingActivityNoti.automation` extra | Reported to get past Samsung's allowlist on One UI 8.5 and 9 |
| C | B with a countdown timer instead of chip text | One report says One UI only draws a chip for a timer |
| D | B with Android 16's `ProgressStyle` | The style Google recommends for Live Updates |
| E | "Now playing": a `MediaSession` that is playing, with a `MediaStyle` notification | Samsung treats media as its own ongoing activity and gives it a chip |
| F | E, with the title posted again every second | The exact recipe reported working on an S25 Ultra on One UI 9 |
| G | E, plus silent audio really playing | In case One UI wants real playback |
| H | Samsung's One UI 7 `ongoingActivityNoti` extras (`style=1`) | Old private API; reported to work only for apps Samsung approved |
| I | An ongoing call (`CallStyle`) from a foreground service | The green call chip; for comparison only |
| J | Plain notification, nothing promoted | Control: what the "LOG IN" text icon looks like |
| K | A with the app's icon instead of the LOG IN text | A to D drew no chip on an S25; their icon is a bitmap |
| L | K plus the Samsung automation extra | |
| M | L with a countdown timer | |
| N | L plus Samsung's chip text and icon extras, without `style` | Samsung may build its chip from these |

The custom test lets you change one thing at a time: style, what the chip shows, channel importance,
category, whether it is the foreground service's notification, Samsung extras, ticking, and the media options.

## First results on a Galaxy S25 (One UI 9)

Only test I, the ongoing call, showed a chip. The Live Updates (A to D) and "now playing" (E to G) did not.
Samsung's **Live notifications** list (Settings > Notifications > Live notifications) shows Audio broadcast,
Bixby, Clock, Emergency sharing, Google Finance and so on, but not WiFi Autologin. That list is Samsung's
allowlist: only apps Samsung approved appear there, and there is no way to add one. An app outside it
needs one of these ways through, which the lab now helps to tell apart:

1. **Developer options > Live notifications for all apps.** Reported by several apps as what makes
   non-approved apps' Live Updates show on One UI 8.5 and 9. With it on, Android sets `PROMOTED_ONGOING`
   on the notification ([vlr-gg issue #418](https://github.com/static-var/vlr-gg/issues/418)).
2. **The app op, set over adb.** On Samsung, `canPostPromotedNotifications()` stays false for apps outside the
   allowlist even though the app holds the permission; one report shows the app op as `default` with recent
   rejections ([chimer issue #29](https://github.com/kimptoc/chimer/issues/29)). Forcing it:
   `adb shell appops set com.captiveautologin POST_PROMOTED_NOTIFICATIONS allow`
   (undo with `... default`). Not yet confirmed to work on One UI. The lab shows the op as
   "Live Updates app op".
3. **Target API 36.** One project says promotion is ignored for apps targeting less than 36
   ([GymApp PR #22](https://github.com/baschek/GymApp/pull/22)); others ship Live Updates targeting 35.
   WiFi Autologin targets 34. CI built **WiFi Autologin SDK 36 test** for a while (1.18 to 1.21)
   (`com.captiveautologin.sdk36`, artifact `WiFiAutologin-SDK36-test-apk`): the same app targeting 36,
   which installs beside the real one and opens in debug mode. If tests A to D work there and not in the
   real app, the app needs to target 36.

### Second round (S25, One UI 9.0, build S931BXXSEDZL1)

Neither the developer option nor the adb app op changed anything, and the SDK 36 test build behaved
exactly like the real app. The reports show why those were never the problem on this phone:

- Tests A to D and H came back `promotable=true, liveUpdatesAllowed=true, promoted=true` in both builds:
  Android 17 accepted them as Live Updates. The app op read `allowed`, and the target API made no difference.
- `secure enable_notification_nowbar_test=1` was listed among the One UI settings: very likely the developer
  option, and it was on.
- For A to D the status bar showed **nothing**, not even the LOG IN icon that the plain notification (J) shows.
  So One UI's status bar takes them as live notifications (and removes the normal icon) but then draws no chip.
- Only the call (I) drew a chip; the media tests (E to G) drew nothing.

So the decision happens inside Samsung's SystemUI, after Android has promoted the notification. Everything
A to D share and the working reports don't is the small icon: the LOG IN text drawn as a bitmap. Samsung code
that expects a drawable resource there would have nothing to draw. Tests K to N (1.19) repeat A to C with
the app's own icon, and N adds Samsung's chip text and icon extras without `style`. If those also fail,
SystemUI's reason has to come from the phone's log:

```
adb logcat -c
# run one test, wait until it has posted, then:
adb logcat -d | grep -iE "ongoing|promot|nowbar|chip|captiveautologin"
adb shell dumpsys activity service com.android.systemui | grep -iE "ongoing|allowlist|nowbar" | head -100
```

Other One UI settings seen on this phone: `system key_now_bar_<package>=1` for three apps (Google, Smart
suggestions, Naver), which look like per-app Now bar switches. An experiment over adb (undo with
`settings delete system ...`): `adb shell settings put system key_now_bar_com_captiveautologin 1`.

The lab's "This phone" card also lists One UI settings whose names look related (for example the developer
option's own setting), if Android lets the app read them, so the report shows whether the option is on.

## Phone settings (One UI 8.5 and 9)

Menu names move between One UI versions; use the search in Settings if a path doesn't match.

1. **Live notifications for this app.** On a Pixel this is a per-app *Live updates* switch. On Samsung,
   Settings > Notifications > Live notifications lists only apps Samsung approved (see above), so for
   WiFi Autologin use 2 below instead. The lab shows the result as "Live Updates allowed for this app".
2. **Developer options > Live notifications for all apps: on.** One UI only shows Live Updates from apps
   on Samsung's allowlist unless this is on. To show Developer options: Settings > About phone >
   Software information, tap **Build number** seven times.
3. **Lock screen and AOD > Now bar: on**, with **Media player** on for the "now playing" tests (E to G).
   Under *View more*, switch on WiFi Autologin if it is listed. The Now bar needs a screen lock (PIN, pattern or password).
4. **Notifications > Lock screen notifications: on**, and the app's notifications allowed.
5. **Apps > WiFi Autologin > Battery: Unrestricted**, so the watcher and the lab aren't paused.
6. **Notifications > Status bar > Show notification icons: All**, so the "LOG IN" text icon has room
   even when no chip shows.
7. Look with the phone **unlocked** and the app **closed**: a chip can be hidden while its app is on screen.

### Optional checks with adb

```
adb shell getprop ro.build.version.oneui          # 90000 = One UI 9.0, 80500 = 8.5
adb shell dumpsys notification --noredact | grep -A30 "pkg=com.captiveautologin"
                                                  # flags=...PROMOTED_ONGOING means Android promoted it
adb shell appops get com.captiveautologin POST_PROMOTED_NOTIFICATIONS
adb shell appops set com.captiveautologin POST_PROMOTED_NOTIFICATIONS allow   # force it on (undo: default)
adb shell settings list global | grep -iE "ron|live|promot|nowbar"            # find the developer option's setting
adb logcat | grep -iE "promot|ongoing|nowbar"     # SystemUI's reasons, e.g. "OA data is empty"
```

## What is known

- **Android's own rules** ([developer.android.com](https://developer.android.com/develop/ui/views/notifications/live-update)):
  the app needs `POST_PROMOTED_NOTIFICATIONS`; the notification must request promotion, be ongoing, have a title,
  use no style or BigText, Call, Progress or Metric style (not MediaStyle), have no custom views, not be a group summary,
  not be colorized, and not be on a channel with minimum importance. The chip shows the short critical text or a timer,
  up to 96 dp wide. Google notes that phone makers can add their own criteria.
- **One UI 8.0** linked the Now bar to Android 16 Live Updates, but showed them only for Samsung's own and a few
  partner apps. The "Live notifications for all apps" developer option first appeared in the One UI 8 beta
  ([Android Authority](https://www.androidauthority.com/one-ui-8-live-updates-support-3573794/)).
- **One UI 8.5 and 9**: a developer who read the decompiled SystemUI found that a notification is promoted when
  it passes Android's checks *and* one of these is true: the developer option is on, the notification carries
  `android.ongoingActivityNoti.automation = true`, or Samsung's allowlist is off. They report it working on an
  A26 and S26 Ultra (8.5) and an A07 (9.0), and not on a Z Flip 6 (8.0)
  ([tigerduck-app PR #126](https://github.com/tigerduck-app/tigerduck-app-android/pull/126)). Setting
  `ongoingActivityNoti.style` sends it down the allowlist-only path instead, so the lab never mixes the two.
- **S25 Ultra on One UI 9**: another developer saw a promoted notification (flag `PROMOTED_ONGOING` set) appear as
  a card in the shade with no chip, while a `MediaStyle` notification with a playing media session got a chip at once,
  showing the notification title. One UI drops it once the media position passes the duration
  ([chimer PR #31](https://github.com/kimptoc/chimer/pull/31), [issue #29](https://github.com/kimptoc/chimer/issues/29)).
  They didn't try the automation extra.
- [LiveIsland](https://github.com/hphbryan/liveisland), tested on One UI 9, says Live Updates from apps outside
  Samsung's allowlist only appear with Developer options > Live notifications for all apps on.
  [BambuNowBar](https://github.com/EBTEAM3/Bambu-Progress-Notification) says the per-app Live Updates switch controls it on One UI 8 and 8.5.
- Samsung's own support pages say the Now bar needs a screen lock and that live notifications appear on the lock screen,
  the status bar and the top of the notification panel
  ([Samsung](https://www.samsung.com/us/support/answer/ANS10004605/)).

## Choosing a recipe for real use

- **B or C (automation extra)**: closest to a normal Live Update and does nothing on other phones, but the extra is
  undocumented and a One UI update could ignore it.
- **A with the developer option on**: no tricks, but only works on phones where you switched that option on.
- **E or F (now playing)**: works without the developer option on the S25 report above, but while it shows, the Now bar
  and the media controls show "Logging in" instead of whatever you are listening to. Silent audio with audio focus (G)
  also makes other music quieter, so leave focus off.
- **I (call)**: the only one that worked on the S25 so far. It shows a call chip for something that isn't a call,
  so it is a stopgap rather than the answer.

## Outcome (1.20)

After a reboot of the S25 (One UI 9.0), test K showed the chip. Until then One UI made room for the chip
but drew it empty, for every test. The Logging in notification now uses K by default: a Live Update with
the app's own icon, without the Samsung extra. The developer option "Live notifications for all apps"
was on during the working test.

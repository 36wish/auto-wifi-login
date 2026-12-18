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
4. **Run all 10** posts every quick test in turn, 12 seconds each, with "Test A", "Test B" ... as the chip text,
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

The custom test lets you change one thing at a time: style, what the chip shows, channel importance,
category, whether it is the foreground service's notification, Samsung extras, ticking, and the media options.

## Phone settings (One UI 8.5 and 9)

Menu names move between One UI versions; use the search in Settings if a path doesn't match.

1. **Live notifications for this app: on.** Settings > Notifications > App notifications > WiFi Autologin >
   Live notifications (Android calls it *Live updates*). The app opens it from Settings > Status bar chip,
   or from the lab's "Live notifications for this app". The lab shows its state as
   "Live Updates allowed for this app". A One UI update can switch it off again.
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
- **I (call)**: shows a call chip for something that isn't a call. Fine for a test, not for everyday use.

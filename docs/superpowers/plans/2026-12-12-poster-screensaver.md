# Poster Screensaver Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `DreamService` inside the tvhome APK that shows a fixed clock, date
and weather over a slowly drifting, dimmed mosaic of recent indie-film posters
fetched from Wikipedia. It replaces the black screen left by disabling
`com.google.android.backdrop`.

**Architecture:** The pure decision logic (which categories, what to exclude,
staleness, random pick, tile wrapping, API URL) lives in `PosterRules`, plain
Java with no Android imports, so it runs under a JVM test harness. `PosterStore`
does the network work, parsing (`org.json`) and the on-disk cache. `PosterWallView`
draws the mosaic on a `Choreographer` callback. `PosterDream` puts the wall,
the colour-wash fallback and the clock block together. Clock and weather text
formatting moves out of `HomeActivity` into `ClockText` so the two share it.
The shared HTTP code moves out of `WeatherService` into `Net`.

**Tech Stack:** Java 8 language level, Android framework API 28 only (no
AndroidX, no third-party code), built by `tools/build-install.ps1`
(aapt2 → javac → R8/D8). PowerShell 7 for tools. JVM tests via plain `javac`
plus a `main()` harness (no JUnit, keeping "no third-party code").

**Spec:** `docs/superpowers/specs/2026-12-12-poster-screensaver-design.md`

## Global Constraints

- `minSdk`/`targetSdk` 28. Framework APIs only, no new dependencies, no Gradle.
- Permissions stay exactly `ACCESS_NETWORK_STATE`, `INTERNET`, `QUERY_ALL_PACKAGES`. `BIND_DREAM_SERVICE` goes on the `<service android:permission>`, never in `<uses-permission>`.
- APK stays under ~110 KB (today 95 KB).
- Every knob goes in `launcher/res/values/config.xml`, commented in place like the existing entries, and in `docs/LAUNCHER.md`.
- New user-visible strings go in both `values/strings.xml` and `values-es/strings.xml`.
- **No watermark, credit, logo or attribution text on screen. Ever.**
- **The clock block is fixed in place.** No burn-in shifting.
- With `posters_enabled=false` and `weather_enabled=false`, the screensaver makes **zero** network requests.
- A failed or partial refresh never replaces the previous poster set.
- Network only while the dream is running. No alarms, jobs or services beyond the dream.
- Tools scripts: dot-source `_env.ps1`, call `Connect-Tv`, and run **one** command per `Sh` call.
- `User-Agent` for all requests (weather included): `tvhome/1.1 (+https://github.com/gabamnml/tvhome)`.
- Decoded poster bitmaps are `RGB_565` at tile size. *Plan deviation from the spec's "only on-screen tiles plus one row":* all of the at-most-40 posters are decoded (~9 MB). About 28 are visible at once anyway, so an LRU would save little and add risk.

## Review Focus

1. **The new year's category is nearly empty, or the filter removes most films** (for example in January): the mosaic still fills the screen by repeating whatever exists, even a single poster. With zero posters it shows the colour wash, never a black screen. *Tests: `tileIndexWrapsWithOnePoster`, `pickRandomFewerThanMax` (Task 1); device check in Task 4.*
2. **Wikipedia returns an error JSON, HTTP 429/5xx, a timeout, or pages without a `categories` field:** nothing crashes, the old set stays, and pages without categories are skipped. *Tests: `missingCategoriesIsExcluded` (Task 1); fault-injection check in Task 2.*
3. **A cache file is corrupt or truncated** (power cut mid-refresh): undecodable files are skipped silently, and the rest show. *Device check in Task 4 (drop a garbage `.jpg` into the cache).*
4. **The dream starts and stops in quick succession while a fetch is in flight:** no crash, no leaked receiver or `FrameCallback`, and no half-written set promoted. The staging directory is only renamed on full success. *Device check in Task 4 (`test`, BACK, `test` within seconds; logcat clean).*
5. **Time zone or 12/24 h format changes while dreaming:** the clock updates on `TIME_CHANGED`/`TIMEZONE_CHANGED`, like `HomeActivity`. *Device check in Task 4.*

---

## File Structure

| File | Responsibility |
|---|---|
| Create `launcher/java/com/binario/tvhome/PosterRules.java` | Pure logic, no `android.*` imports. |
| Create `launcher/test/com/binario/tvhome/PosterRulesTest.java` | JVM test harness (`main`, throws on failure). Outside `launcher/java`, so the APK build ignores it. |
| Create `tools/test.ps1` | Compiles `PosterRules` + test with `javac` into `build/_test`, runs it. |
| Create `launcher/java/com/binario/tvhome/Net.java` | `get(url)` and `online(ctx)`, moved out of `WeatherService`. |
| Modify `launcher/java/com/binario/tvhome/WeatherService.java` | Use `Net`. |
| Create `launcher/java/com/binario/tvhome/PosterStore.java` | Fetch, filter, download, re-encode, staged cache swap. |
| Create `launcher/java/com/binario/tvhome/ClockText.java` | Time, date and weather strings, shared. |
| Modify `launcher/java/com/binario/tvhome/HomeActivity.java:558-592` | Use `ClockText`. |
| Create `launcher/java/com/binario/tvhome/PosterWallView.java` | Mosaic drawing, drift, dim and gradient, set swap. |
| Create `launcher/java/com/binario/tvhome/PosterDream.java` | The `DreamService`. |
| Modify `launcher/AndroidManifest.xml`, `res/values/config.xml`, `res/values/strings.xml`, `res/values-es/strings.xml` | Registration, knobs, labels. |
| Create `tools/screensaver.ps1` | `on` / `off` / `test`. |
| Modify `docs/LAUNCHER.md`, `docs/DEBLOAT.md`, `README.md`, `README.es.md`, `CHANGELOG.md`; add `docs/img/screensaver.png` | Docs. |

---

### Task 1: `PosterRules` and the JVM test harness

**Files:**
- Create: `launcher/java/com/binario/tvhome/PosterRules.java`
- Create: `launcher/test/com/binario/tvhome/PosterRulesTest.java`
- Create: `tools/test.ps1`

**Interfaces:**
- Produces (all `static`, in `final class PosterRules`):
  - `List<String> categoriesFor(int year, int yearsBack, String[] extra)`: returns `"Category:<y> independent films"` for `y = year … year-yearsBack`, then each `extra`, with `"Category:"` prepended if it isn't already there. Blank extras are dropped.
  - `boolean isExcluded(List<String> categoryTitles, String[] keywords)`: returns `false` if `keywords` is empty. Returns `true` if `categoryTitles` is `null` (fail-safe). Otherwise `true` when any title contains any keyword, case-insensitive (`Locale.ROOT`).
  - `boolean isStale(long fetchedAtMs, long nowMs)`: `true` when `nowMs - fetchedAtMs >= 24 h` or `fetchedAtMs <= 0`.
  - `<T> List<T> pickRandom(List<T> items, int max, Random rnd)`: a shuffled copy, truncated to `max`. The input is not mutated.
  - `int tileIndex(long absoluteRow, int col, int cols, int size)`: `floorMod(absoluteRow * cols + col, size)`, staggered so the same poster doesn't line up vertically. Returns `-1` when `size == 0`.
  - `String apiUrl(String category, String continueParams)`: the query from the spec, with `gcmlimit=20`, `pilicense=any`, `prop=pageimages|categories`, `piprop=thumbnail`, `pithumbsize=300`, `cllimit=max`, `clshow=!hidden`, `gcmtype=page`, `formatversion=2`. The category is URL-encoded (UTF-8). `continueParams` is a raw `&k=v…` string appended verbatim, or `null`.
  - Constants: `int MAX_POSTERS = 40`, `int YEARS_BACK = 2`, `long TTL_MS = 24h`.

- [ ] **Step 1: Write `PosterRulesTest.java`** with a tiny `check(boolean, String)` that throws `AssertionError`, and these cases:

```java
categoriesFor(2026, 2, new String[0])
  -> ["Category:2026 independent films","Category:2025 independent films","Category:2024 independent films"]
categoriesFor(2026, 0, new String[]{"A24 (company) films","Category:Neon films",""})
  -> ["Category:2026 independent films","Category:A24 (company) films","Category:Neon films"]
isExcluded(asList("Category:2024 horror films"), {"horror"}) == true
isExcluded(asList("Category:2024 HORROR films"), {"horror"}) == true      // case
isExcluded(asList("Category:2024 drama films"), {"horror"}) == false
isExcluded(null, {"horror"}) == true                                       // missingCategoriesIsExcluded
isExcluded(null, new String[0]) == false                                   // filter off
isStale(0, 1000) == true;  isStale(now - 23h, now) == false;  isStale(now - 24h, now) == true
pickRandom(list of 3, 40, new Random(1)).size() == 3                       // pickRandomFewerThanMax
pickRandom(list of 100, 40, new Random(1)).size() == 40, input unchanged
tileIndex(5, 3, 7, 1) == 0                                                 // tileIndexWrapsWithOnePoster
tileIndex(-1, 0, 7, 10) in [0,10);  tileIndex(0, 0, 7, 0) == -1
apiUrl("Category:2024 independent films", null) contains
  "gcmtitle=Category%3A2024+independent+films", "gcmlimit=20", "pilicense=any",
  "clshow=%21hidden", "prop=pageimages%7Ccategories"
apiUrl(c, "&gcmcontinue=abc&continue=gcmcontinue||") ends with that suffix
```

Print `PASS (n checks)` at the end.

- [ ] **Step 2: Write `tools/test.ps1`**: `javac -d build/_test` over `launcher/java/com/binario/tvhome/PosterRules.java` and `launcher/test/**/*.java`, then `java -cp build/_test com.binario.tvhome.PosterRulesTest`. Exit non-zero on failure. It needs no device, so it does **not** dot-source `_env.ps1` (that throws with no TV configured). Resolve `$ROOT` from `$PSScriptRoot`.

- [ ] **Step 3: Run it and watch it fail**

Run: `pwsh tools/test.ps1`
Expected: javac error, `cannot find symbol ... PosterRules`.

- [ ] **Step 4: Implement `PosterRules`** per the Interfaces block. `java.net.URLEncoder` for the category; `|` and `!` in fixed params are written pre-encoded (`%7C`, `%21`) so the test strings match.

- [ ] **Step 5: Run it and watch it pass**

Run: `pwsh tools/test.ps1`
Expected: `PASS (…)`, exit 0.

- [ ] **Step 6: Make sure the APK still builds**

Run: `pwsh tools/build-install.ps1 -NoInstall`
Expected: builds; `launcher/test` is not compiled into it.

- [ ] **Step 7: Commit**: `feat(screensaver): poster rules + JVM test harness`

---

### Task 2: `Net` and `PosterStore`

**Files:**
- Create: `launcher/java/com/binario/tvhome/Net.java`
- Modify: `launcher/java/com/binario/tvhome/WeatherService.java` (remove `get`/`online`, call `Net`)
- Create: `launcher/java/com/binario/tvhome/PosterStore.java`
- Modify: `launcher/res/values/config.xml` (add the poster knobs)

**Interfaces:**
- Consumes: everything in `PosterRules` (Task 1).
- Produces:
  - `final class Net { static final String USER_AGENT; static String get(String url) throws Exception; static byte[] getBytes(String url) throws Exception; static boolean online(Context ctx); }`. 8 s timeouts, non-200 throws. Body copied from today's `WeatherService.get`/`online`.
  - `final class PosterStore`:
    - `PosterStore(Context ctx)`
    - `List<File> cached()`: the `.jpg` files in `getCacheDir()/posters/`, possibly empty, never null.
    - `void refreshIfStale(Runnable onNewSet)`: returns immediately unless `posters_enabled` is true, the store isn't already fetching, `PosterRules.isStale(prefs "at", now)` holds, and `Net.online` is true. Otherwise it runs on thread `"tvhome-posters"`. `onNewSet` is posted to the main looper **only** after a successful swap.
    - `void cancel()`: sets a volatile flag the worker checks between downloads. A cancelled run discards its staging dir and never swaps.
- Config (`config.xml`, commented like the weather block):
  - `<bool name="posters_enabled">true</bool>`
  - `<string-array name="poster_extra_categories"/>` (empty)
  - `<string-array name="poster_excluded_keywords">` horror, erotic, pornographic, exploitation, slasher, splatter
  - `<integer name="poster_dim">60</integer>`

Worker algorithm (the part the signatures don't determine):

```
cats = PosterRules.categoriesFor(currentYear, YEARS_BACK, extra)
candidates = []                       // thumbnail URLs
for cat in cats:
    cont = null
    repeat up to 5 pages:             // 5 × 20 = 100 films per category, max
        root = JSONObject(Net.get(apiUrl(cat, cont)))
        for page in root.query.pages (may be absent):
            if no thumbnail.source: skip
            titles = page.categories?.map(title) or null
            if isExcluded(titles, keywords): log.d dropped title; skip
            candidates += thumbnail.source
        cont = root.continue → "&k=v" for every key, URL-encoded values; stop if absent
picks = pickRandom(dedupe(candidates), MAX_POSTERS, new Random())
staging = cacheDir/posters.new (wiped first)
for url in picks (check cancel before each):
    bytes = Net.getBytes(url); bmp = decode with inSampleSize so width ≥ 270 px
    if bmp == null: continue
    write JPEG q=85 to staging/<i>.jpg
if cancelled or staging has < 1 file: delete staging; return    // keep old set
delete cacheDir/posters.old; rename posters → posters.old; rename posters.new → posters; delete posters.old
prefs.at = now; post onNewSet
```

Any `Throwable` aborts the run, deletes staging and keeps the old set. A
category that throws, for example a nonexistent one in early January, only
skips that category.

- [ ] **Step 1: Create `Net`, switch `WeatherService` to it.** Build: `pwsh tools/build-install.ps1 -Restart`. Expected: the launcher shows weather exactly as before.
- [ ] **Step 2: Add the config knobs, implement `PosterStore`.** Build with `-NoInstall`. Expected: compiles.
- [ ] **Step 3: Fault-injection check.** Temporarily point `apiUrl` at an invalid host (one-line local edit, not committed), trigger a refresh from the dream once Task 4 exists, or call `refreshIfStale` from a throwaway debug path. Expected: no crash in `adb logcat -s tvhome-posters AndroidRuntime`, and the `posters/` dir is unchanged. Revert the edit. *(If no harness exists yet, run this check in Task 4 Step 6 instead.)*
- [ ] **Step 4: Run Task 1's tests again**: `pwsh tools/test.ps1`. Expected: PASS.
- [ ] **Step 5: Commit**: `feat(screensaver): Net helper and Wikipedia poster store`

---

### Task 3: `ClockText`, shared with the launcher

**Files:**
- Create: `launcher/java/com/binario/tvhome/ClockText.java`
- Modify: `launcher/java/com/binario/tvhome/HomeActivity.java:558-592` (`updateClock`, `applyWeather`)

**Interfaces:**
- Produces, `final class ClockText` (all `static`):
  - `String time(Context ctx, Date now)`: `"HH:mm"` or `"h:mm a"` per `DateFormat.is24HourFormat`, with `SimpleDateFormat`. Keep the existing comment about the dropped AM/PM.
  - `String date(Date now)`: `getBestDateTimePattern(locale, "EEEEdMMMM")`.
  - `String weatherNow(Context ctx, Weather w)`: the `wx_now` / `wx_temp_only` logic.
  - `String weatherRange(Context ctx, Weather w)`: `wx_max_min`.
  - The greeting stays in `HomeActivity`; the dream doesn't show one.

- [ ] **Step 1: Extract, and have `HomeActivity` call `ClockText`.** Behaviour must not change.
- [ ] **Step 2: Verify on the TV**: `pwsh tools/build-install.ps1 -Restart`, then `pwsh tools/shot.ps1 clock-refactor`. Expected: the clock, date and weather text match `docs/img/home-dock.png` in format.
- [ ] **Step 3: Commit**: `refactor: share clock and weather formatting via ClockText`

---

### Task 4: `PosterWallView` + `PosterDream`

**Files:**
- Create: `launcher/java/com/binario/tvhome/PosterWallView.java`
- Create: `launcher/java/com/binario/tvhome/PosterDream.java`
- Modify: `launcher/AndroidManifest.xml`, `launcher/res/values/strings.xml`, `launcher/res/values-es/strings.xml`

**Interfaces:**
- Consumes: `PosterStore` (Task 2), `ClockText` + `WeatherService.cached()/refresh()` (Task 3), `PosterRules.tileIndex` (Task 1), `Fonts`, `BackdropView(Context, int)` + `moveTo(int color, float fx, float fy)`.
- Produces:
  - `final class PosterWallView extends View`: `PosterWallView(Context c, int dimPercent)`, `void setPosters(List<File> files)` (decodes off the UI thread, then applies to rows entering from now on; rows already on screen keep their bitmaps), `boolean hasPosters()`, `void start()`, `void stop()` (Choreographer callback on/off).
  - `public final class PosterDream extends DreamService`.
- Manifest, inside `<application>`:

```xml
<service android:name=".PosterDream"
    android:exported="true"
    android:label="@string/screensaver_name"
    android:permission="android.permission.BIND_DREAM_SERVICE">
    <intent-filter>
        <action android:name="android.service.dreams.DreamService" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</service>
```

- Strings: `screensaver_name` = `TV Home posters` / es `Carátulas de TV Home`. This label appears only in Android's Settings list, never on screen.

Fixed values (the builder may tune them on the TV, but starts here):
- Mosaic: 7 columns over the view width with a 14 dp gap, tiles at 2:3. Odd columns are offset by half a tile height. The mosaic drifts **upward** at `viewHeight / 240 s` and wraps by absolute row number. The bitmap for `(row, col)` is `tileIndex(row, col, 7, size)`.
- Dim: a full-screen black fill at `poster_dim`% alpha, then a gradient from transparent (top 40 %) to black 85 % alpha at the bottom, behind the clock.
- Clock block, **fixed** at bottom-left with 64 dp side and bottom margins: time in `Fonts.thin` at 96 sp, white; date in `Fonts.regular` at 20 sp, `0x8CFFFFFF`; weather in `Fonts.light` at 22 sp, `0xE6FFFFFF`, with the range at 16 sp, `0x8CFFFFFF`. The weather row is hidden until there is a reading. Nothing else is drawn on screen.
- Fallback with no posters: a `BackdropView` at intensity 35 underneath, whose colour eases to the next of four muted hues (`0x3A5BA0`, `0x7A3E8E`, `0x2E7D6B`, `0x9A5B2E`) every 20 s, at centre `(0.3, 0.7)`. Hide it once `hasPosters()`.

`PosterDream` lifecycle:
- `onAttachedToWindow`: `setInteractive(false)`, `setFullscreen(true)`, `setScreenBright(true)`, `Fonts.init`. Build a `FrameLayout` with `BackdropView`, `PosterWallView` and the clock block. Call `wall.setPosters(store.cached())`.
- `onDreamingStarted`: `wall.start()`, update the clock and weather, then `weather.refresh(...)` and `store.refreshIfStale(() -> wall.setPosters(store.cached()))`. Register `TIME_TICK`, `TIME_CHANGED` and `TIMEZONE_CHANGED`. On each tick, update the clock and run both refreshes (both self-throttle).
- `onDreamingStopped`: `wall.stop()`, unregister the receiver (try/catch like `HomeActivity`), `store.cancel()`.

Steps:
- [ ] **Step 1: Implement `PosterWallView`.** Use one `Paint` and `drawBitmap(src, null, dstRect, paint)`, with no allocations in `onDraw`. Decode with `BitmapFactory.Options.inPreferredConfig = RGB_565` and `inSampleSize` toward the tile width; a file that fails to decode is skipped.
- [ ] **Step 2: Implement `PosterDream`, the manifest entry and the strings.**
- [ ] **Step 3: Build and install**: `pwsh tools/build-install.ps1`. Then select it by hand once: `Sh "settings put secure screensaver_components com.binario.tvhome/.PosterDream"` and start it with `Sh "am start -n com.android.systemui/.Somnambulator"`. If that component doesn't exist on this box, find what does (`dumpsys package com.android.systemui | grep -i somnambul`) and record it for Task 5.
- [ ] **Step 4: First-run check**: `pwsh tools/shot.ps1 dream-first`. Expected: the clock and the colour wash show immediately. Within ~1 min (`adb logcat -s tvhome-posters` shows the run), posters fade in on the rows that enter afterwards. `pwsh tools/shot.ps1 dream-posters`. Expected: no text besides time, date and weather.
- [ ] **Step 5: Exit check**: `pwsh tools/key.ps1 DPAD_CENTER`. Expected: back to the previous screen.
- [ ] **Step 6: Review Focus checks**:
  - Corrupt file: `Sh "run-as com.binario.tvhome sh -c 'echo junk > cache/posters/zz.jpg'"`, then restart the dream. Expected: shows normally, no crash.
  - Rapid start/stop: start, BACK and start within 3 s, three times, during a fetch (clear `at` first with `run-as … rm shared_prefs/tvhome_posters.xml`). Expected: `adb logcat -s AndroidRuntime` is empty, and `cache/posters.new` doesn't linger after a cancelled run completes.
  - Zone change while dreaming: `Sh "settings put global auto_time_zone 0"` then `Sh "setprop persist.sys.timezone America/New_York"` (restore afterwards). Expected: the clock jumps on the next tick or broadcast.
  - Offline + empty cache (Wi-Fi off, cache cleared): only the clock and wash, no crash.
  - Fault injection from Task 2 Step 3, if it was deferred.
- [ ] **Step 7: Memory check**: dream running for 30 min, `Sh "dumpsys meminfo com.binario.tvhome"` at 1 min and at 30 min. Expected: TOTAL PSS within ±10 %. Also check `pwsh tools/build-install.ps1 -NoInstall` reports an APK under ~110 KB.
- [ ] **Step 8: Network-off check**: set `posters_enabled` and `weather_enabled` to `false`, rebuild, clear both prefs, run the dream for 2 min. Expected: logcat shows no `tvhome-posters` or `tvhome-weather` thread activity, and `dumpsys netstats detail` shows no new bytes for the app's UID. Revert the config.
- [ ] **Step 9: Commit**: `feat(screensaver): poster wall and dream service`

---

### Task 5: `screensaver.ps1` and the docs

**Files:**
- Create: `tools/screensaver.ps1`
- Modify: `docs/LAUNCHER.md`, `docs/DEBLOAT.md`, `README.md`, `README.es.md`, `CHANGELOG.md`
- Create: `docs/img/screensaver.png`

**Interfaces:**
- Consumes: the dream component `com.binario.tvhome/.PosterDream` and the start command found in Task 4 Step 3.
- Produces: `.\screensaver.ps1 on|off|test` (`[ValidateSet]`, mandatory positional parameter).

Behaviour (exact, from the spec):
- `on`: for each of `screensaver_components`, `screensaver_enabled`, `screensaver_activate_on_sleep` and `screensaver_activate_on_dock`, run `Sh "settings get secure <key>"` (one call each) and write `key<TAB>value` lines to `backup/screensaver.prev`. **Do not overwrite** an existing `.prev`, so running `on` twice keeps the true original. Then set `screensaver_components com.binario.tvhome/.PosterDream`, `screensaver_enabled 1` and `screensaver_activate_on_sleep 1`, one `Sh` each, and read each back to confirm. Print a table of before → after.
- `off`: if `.prev` exists, write each saved value back. A saved `null` becomes `settings delete secure <key>`. Then delete `.prev`. If there's no `.prev`, only `settings delete secure screensaver_components`. Print what changed.
- `test`: run the start command from Task 4.
- Leaves the idle timeout alone.

- [ ] **Step 1: Write `screensaver.ps1`.**
- [ ] **Step 2: Round-trip check on the TV.** Save the four values by hand first (`settings get` ×4), then run `on` → `test` → `off`, and `settings get` ×4 again. Expected: identical to the hand-saved values. Run `on` twice, then `off`. Expected: still identical.
- [ ] **Step 3: Idle check**: `on`, then leave the box untouched past its screensaver delay. Expected: the poster dream starts on its own, not a black screen.
- [ ] **Step 4: Docs.**
  - `docs/LAUNCHER.md`: a "Screensaver" section (what it shows, where posters come from, the genre filter, refresh behaviour, `screensaver.ps1`) and four rows in the "Every other knob" table (`posters_enabled`, `poster_extra_categories`, `poster_excluded_keywords`, `poster_dim`). In the `weather_enabled` row, replace "The only thing in the launcher that uses the network" with wording that covers both.
  - `docs/DEBLOAT.md`, "Launcher and screensaver" batch: one paragraph saying the black screen is replaced by running `tools\screensaver.ps1 on`.
  - `README.md` and `README.es.md`: one line in "What this is" or near the screenshots, plus `docs/img/screensaver.png`, copied from `pwsh tools/shot.ps1 screensaver`. In the permissions paragraph, add the daily Wikipedia request next to the weather one, and say both `false` means no network at all.
  - `CHANGELOG.md`: under `[Unreleased]`, add an `### Added` entry for the poster screensaver and `screensaver.ps1`, and remove "Clock-only screensaver" from `### Planned`.
- [ ] **Step 5: Final check**: `pwsh tools/test.ps1` (PASS) and `pwsh tools/build-install.ps1` (installs, APK < ~110 KB).
- [ ] **Step 6: Commit**: `feat(screensaver): activation script and docs`

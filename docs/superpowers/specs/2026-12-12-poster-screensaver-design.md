# Poster screensaver — design

Date: 2026-12-12 · Status: draft, awaiting approval

## Why

The debloat kit disables `com.google.android.backdrop` (Google's ambient photo
screensaver, batch "Launcher and screensaver" in `docs/DEBLOAT.md`). With it
gone, Android has no dream to run and the screen goes black when idle, so the
box looks switched off. The owner wants a screensaver that makes it obvious the
box is on and is useful at a glance: **the time, the weather, and a slow mosaic
of indie film posters behind them.**

The posters are ambience, not a discovery feature (option A, chosen over a
one-poster-with-title "what to watch" mode). No titles, no text over them.

## Goals

- Replace the black screen with a screensaver that lives in the tvhome APK.
- Foreground: clock (time + date) and the weather line, same look and font
  (Outfit) as the launcher's top bar.
- Background: a dimmed mosaic of indie film posters drifting slowly.
- Posters refresh themselves, with no list to maintain and no API key.
- Activate and deactivate with one reversible script in `tools/`, like the rest
  of the kit.

## Non-goals

- Showing film titles, info, or anything you can select. Any key wakes the
  screensaver, as the system dream already does.
- Picking apps, remote control, or any interaction.
- Bundling posters in the APK or repo (copyright, and size).
- Supporting Google's other screensaver features (photo albums and so on).

## Anti-goals (it fails even if it "works")

- It burns in an OLED panel: nothing may sit still for hours.
- It makes the box stutter or run out of memory (~1 GB free RAM). No video, no
  real blur, no full-resolution bitmaps.
- It breaks the project's promises: dependencies, Gradle, new permissions, or a
  network request when the user turned the network off.
- It's a black screen on first run with no sign of life. The clock must show
  even before any poster has downloaded.

## Constraints (from the project)

- No third-party code, no AndroidX. Framework APIs only, built by
  `tools/build-install.ps1` (picks up every `.java` under `launcher/java`).
- `minSdk`/`targetSdk` 28, tested on a Xiaomi Mi Box S, 1920×1080 @ 320 dpi.
- Permissions stay at the current three. `INTERNET` and `ACCESS_NETWORK_STATE`
  are already there.
- Every knob goes in `launcher/res/values/config.xml`, documented in place and
  in `docs/LAUNCHER.md`.
- Strings in `values/strings.xml` and `values-es/strings.xml`.
- APK growth should stay small (target: under ~15 KB).

## Approaches considered

1. **The box downloads posters itself from Wikipedia (chosen).** A
   `DreamService` in the APK. Once a day it queries the English Wikipedia
   categories of recent independent films, downloads ~40 small posters into the
   app cache, and draws them as a drifting mosaic. Self-refreshing, no key.
   Cost: one more network job a day, and the first run shows no posters until
   they arrive.
2. **The PC downloads posters and pushes them over ADB.** The box makes no new
   requests, but posters never refresh unless the script is re-run. Rejected:
   the self-refreshing mosaic is the point.
3. **An idle overlay drawn by `HomeActivity`.** Rejected: only works while the
   home screen is showing. With Spotify or a paused app in front, the screen
   would go black again.

Source within approach 1: **Wikipedia rather than TMDB**, because TMDB needs
registration and an API key, which breaks the "nothing to register" pattern
the weather already set.

## How it works

### Component

- `PosterDream extends android.service.dreams.DreamService`, declared in the
  manifest with `android.permission.BIND_DREAM_SERVICE` (a protection on the
  service, not a permission the app requests) and the
  `android.service.dreams.DreamService` intent filter.
- In `onAttachedToWindow`: fullscreen, `setInteractive(false)`,
  `setScreenBright(true)`, content view = one custom `PosterWallView` plus the
  clock/weather overlay.

### Poster source (verified 2026-12-12)

One MediaWiki API request per category:

```
https://en.wikipedia.org/w/api.php?action=query&format=json&formatversion=2
  &generator=categorymembers&gcmtitle=Category:<YEAR>_independent_films
  &gcmtype=page&gcmlimit=50&gcmsort=timestamp&gcmdir=desc
  &prop=pageimages&piprop=thumbnail&pithumbsize=300&pilicense=any
```

- `pilicense=any` is required. Without it the API returns free images only,
  and film posters are non-free (verified: 0/50 with thumbnails vs 39–41/50
  with it).
- Categories: the current year and the two before it (for example 2026, 2025
  and 2024 `independent films`), computed at run time so the list never goes
  stale. Optional extra categories in config.
- Thumbnails come back about 220–282 px wide, from `upload.wikimedia.org`.
  Non-free images are capped small on enwiki. That is enough for a dimmed
  tile.
- **Content filter (owner's decision: exclude by genre).** It's a living-room
  background, so it must stay calm without anyone policing it. The same request
  also asks for each film's visible categories:
  `prop=pageimages|categories&cllimit=max&clshow=!hidden`. A film is dropped
  when any of its category titles contains (case-insensitive) one of the
  words in `poster_excluded_keywords`. Default: `horror`, `erotic`,
  `pornographic`, `exploitation`, `slasher`, `splatter`.
  - Use `gcmlimit=20`, not 50. `cllimit` is shared across all pages in the
    response, and at 50 films the categories get truncated (verified: only
    20/50 pages carried categories). At 20 every page had them. Page through
    with the returned `continue` values until there are enough candidates or
    the category runs out.
  - Fail-safe: a page that comes back without a `categories` field is treated
    as unknown and **skipped**, never shown.
  - Verified 2026-12-12 on `2024 independent films`: the default keywords
    dropped *Azrael* and *Babygirl*.
- Requests carry a descriptive `User-Agent` per Wikimedia's policy:
  `tvhome/1.x (+https://github.com/gabamnml/tvhome)`.

### Fetch and cache

- Runs on a background thread, never on the dream's UI thread. Same style as
  `WeatherService`: `HttpURLConnection`, 8 s timeouts, a hand-rolled thread.
- Checked when the dream starts and again on the dream's own minute tick
  (the one that updates the clock). It only fetches if the cache is older
  than 24 h and the network is up (the same check `WeatherService` uses). This
  way a TV left in the screensaver for days still gets new posters. When a new
  set finishes downloading while the mosaic is on screen, tiles swap to the
  new set as they scroll back in from off-screen. Nothing on screen jumps.
  No alarms or background jobs: if the dream isn't running, nothing is
  fetched. *(Builder-check call.)*
- Picks up to 40 posters at random across the categories. Each is decoded with
  `inSampleSize`/`RGB_565` to tile size and saved as JPEG in
  `getCacheDir()/posters/`. Old files are replaced only after the new set has
  finished downloading, so a failed refresh keeps yesterday's mosaic.
- Cache cap: ~40 files × ~30 KB ≈ 1.5 MB on disk. In memory, only the decoded
  tiles on screen plus one row of margin.

### Drawing

- `PosterWallView`: a grid of posters at 2:3 aspect, ~7 columns across 1920 px
  (about 270 px per tile with gaps), tilted slightly or straight (builder's
  call, see below), drifting continuously upward or diagonally at a very slow
  speed (a full screen height takes several minutes). It wraps seamlessly by
  reusing the tile list.
- Driven by a `Choreographer.FrameCallback` (the pattern in `Spring.java`).
  If frame cost is a problem, it drops to 30 fps.
- Dim layer: a black overlay at ~55–65 % alpha, plus a vertical gradient that
  is darker behind the clock, so the text always reads.
- With no posters yet (first run, offline, or `posters_enabled=false`): the
  same black background with the launcher's slow `BackdropView`-style colour
  wash, so the screen still visibly lives.

### Foreground

- Large clock (time), date below it, weather line below that. It reuses the
  formatting from `HomeActivity.updateClock()` (including the `SimpleDateFormat`
  workaround for the missing AM/PM) and `WeatherService.cached()`. The
  formatting should move into a small shared helper rather than being copied.
- Weather: shows `WeatherService.cached()`. It calls `refresh()` at start and on
  every minute tick, like `HomeActivity` does. `refresh()` already throttles
  itself to one request per 30 min and respects `weather_enabled`, so a dream
  running for hours keeps current weather. *(Builder-check call.)*
- Burn-in protection: the clock block moves to a new random position inside a
  safe area every ~60 s, with a crossfade. The posters are always moving.

### Config (`config.xml`)

| Key | Default | Does |
|---|---|---|
| `posters_enabled` | `true` | Poster mosaic. `false` = no Wikipedia requests at all; the clock and colour wash still show. |
| `poster_extra_categories` | empty array | Extra Wikipedia categories to mix in (for example `A24 (company) films`). |
| `poster_excluded_keywords` | `horror`, `erotic`, `pornographic`, `exploitation`, `slasher`, `splatter` | A film whose Wikipedia categories contain any of these words is never shown. Empty array = no filter. |
| `poster_dim` | `60` | Darkness of the overlay, 0–100. |

The existing `weather_enabled=false` keeps meaning "no weather requests". With
both `false` the screensaver makes no network requests at all, keeping the
README's promise.

### Activation script: `tools/screensaver.ps1`

```
.\screensaver.ps1 on      # saves current values, sets tvhome's dream
.\screensaver.ps1 off     # restores the saved values
.\screensaver.ps1 test    # starts the dream now, to see it without waiting
```

- `on` reads and saves `settings get secure screensaver_components`,
  `screensaver_enabled`, `screensaver_activate_on_sleep` and
  `screensaver_activate_on_dock` to `backup/screensaver.prev`, then sets
  `screensaver_components com.binario.tvhome/.PosterDream`,
  `screensaver_enabled 1` and `screensaver_activate_on_sleep 1`. Without the
  last one, Android 9 never starts the dream on idle and the screen still goes
  black. `screensaver_activate_on_dock` is saved and left as is. *(Builder-check
  call.)*
- `off` writes the saved values back. If no backup exists, it only clears
  tvhome's component.
- `test` starts the dream immediately (`am start` on
  `com.android.systemui/.Somnambulator` or the equivalent on this box; the
  builder verifies which works).
- One `settings` command per `adb shell` call (the kit's existing rule).
- It does not change the idle timeout. That stays in Android's own Settings.
- Once installed, the dream can also be picked by hand under Settings →
  Device Preferences → Screen saver. The script is a convenience, not the
  only way.

### Docs

- `docs/LAUNCHER.md`: new "Screensaver" section and the new config rows.
- `docs/DEBLOAT.md`: in the "Launcher and screensaver" batch, note that the
  black screen is replaced by tvhome's screensaver via `screensaver.ps1 on`.
- `README.md` / `README.es.md`: a short mention and a screenshot (`shot.ps1`).
  Mention the Wikipedia network request next to the weather one in the
  permissions paragraph.
- `CHANGELOG.md`: replace the "Clock-only screensaver" planned item.

## Left to the builder

- Exact mosaic geometry (columns, gaps, tilt angle or none, drift direction
  and speed), within the constraints above. Judge it on the TV, not in theory.
- Exact dim and gradient values.
- How to share the clock formatting between `HomeActivity` and the dream.
- Which `am start` command actually starts the dream on Android 9 on this box.
- Whether to show a tiny "Posters: Wikipedia" credit in a corner (leaning
  towards a very small, low-contrast line, since the images are non-free and
  served by Wikimedia).

## Verification

- Build with `tools/build-install.ps1`. APK stays under ~110 KB.
- `screensaver.ps1 on` then `test`: the clock and weather show immediately,
  and posters appear after the first fetch. A key press exits back to where
  you were.
- Log (debug only) the titles the filter dropped on one fetch, and spot-check
  that none of the kept posters is horror or adult.
- With Wi-Fi off and an empty cache: clock and colour wash, no crash.
- With `posters_enabled=false` and `weather_enabled=false`: no network traffic
  (check with `dumpsys netstats` or logcat, no `HttpURLConnection` calls).
- Leave it running 30+ minutes and check memory with `dumpsys meminfo
  com.binario.tvhome`. It stays flat, with no growth.
- `screensaver.ps1 off` restores the previous values exactly.

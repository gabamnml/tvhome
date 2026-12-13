package com.binario.tvhome;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Every decision the poster screensaver makes that doesn't need Android:
 * which Wikipedia categories to ask, which films to drop, when to refresh,
 * which poster goes in which tile. Deliberately free of android.* imports so
 * tools\test.ps1 can run it on a plain JVM.
 */
final class PosterRules {

    static final int MAX_POSTERS = 40;
    static final int YEARS_BACK = 2;
    static final long TTL_MS = 24L * 60L * 60L * 1000L;
    static final long RETRY_MS = 2L * 60L * 60L * 1000L;
    static final double SCREEN_SECONDS = 240.0;          // one screen height of drift
    static final long PACE_MS = 400L;                    // between thumbnail downloads
    private static final int THROTTLE_RETRIES = 3;

    private static final AtomicBoolean FETCHING = new AtomicBoolean();

    /**
     * How long to wait after the attempt-th HTTP 429 in a row from Wikimedia
     * (0-based): 2 s, 4 s, 8 s, then -1 to stop downloading for this refresh.
     */
    static long throttleWaitMs(int attempt) {
        if (attempt < 0 || attempt >= THROTTLE_RETRIES) return -1L;
        return 2000L << attempt;
    }

    private static final String CATEGORY = "Category:";

    private PosterRules() { }

    /** "Category:<y> independent films" for year..year-yearsBack, then the extras. */
    static List<String> categoriesFor(int year, int yearsBack, String[] extra) {
        List<String> out = new ArrayList<String>();
        for (int y = year; y >= year - yearsBack; y--) {
            out.add(CATEGORY + y + " independent films");
        }
        if (extra != null) {
            for (String e : extra) {
                if (e == null) continue;
                String t = e.trim();
                if (t.isEmpty()) continue;
                out.add(t.startsWith(CATEGORY) ? t : CATEGORY + t);
            }
        }
        return out;
    }

    /**
     * True when the film must not be shown. No categories at all (Wikipedia
     * truncated them, or the page has none) counts as excluded: a film we
     * can't check doesn't go on a living-room screen. An empty keyword list
     * turns the filter off entirely.
     */
    static boolean isExcluded(List<String> categoryTitles, String[] keywords) {
        if (keywords == null || keywords.length == 0) return false;
        if (categoryTitles == null) return true;
        for (String title : categoryTitles) {
            String t = title.toLowerCase(Locale.ROOT);
            for (String k : keywords) {
                if (k != null && !k.isEmpty() && t.contains(k.toLowerCase(Locale.ROOT))) return true;
            }
        }
        return false;
    }

    static boolean isStale(long fetchedAtMs, long nowMs) {
        return fetchedAtMs <= 0 || nowMs - fetchedAtMs >= TTL_MS;
    }

    /**
     * A failed refresh doesn't update the 24 h timestamp, and the screensaver
     * asks every minute. This keeps a failing Wikipedia (429, 5xx, everything
     * filtered out) from being hit 60 times an hour.
     */
    static boolean mayAttempt(long lastAttemptMs, long nowMs) {
        return lastAttemptMs <= 0 || nowMs - lastAttemptMs >= RETRY_MS;
    }

    /**
     * One fetch per process. Each dream gets a fresh PosterStore, but they
     * all share the same cache directories: a quick stop/start must not let
     * two fetches write into one staging folder.
     */
    static boolean tryBeginFetch() {
        return FETCHING.compareAndSet(false, true);
    }

    static void endFetch() {
        FETCHING.set(false);
    }

    /**
     * Mosaic scroll position after dtNanos: one view height every
     * SCREEN_SECONDS. A double, because a float offset stops advancing after
     * a few days of drifting at a few pixels a second.
     */
    static double drift(double offsetPx, long dtNanos, int viewHeight) {
        return offsetPx + dtNanos / 1e9 * viewHeight / SCREEN_SECONDS;
    }

    static <T> List<T> pickRandom(List<T> items, int max, Random rnd) {
        List<T> copy = new ArrayList<T>(items);
        Collections.shuffle(copy, rnd);
        return copy.size() > max ? new ArrayList<T>(copy.subList(0, max)) : copy;
    }

    /**
     * Which poster goes in tile (row, col). Rows are absolute (they keep
     * counting as the wall scrolls), so the pattern repeats seamlessly. The
     * stride of 3 per row keeps one poster from stacking in a column.
     * -1 when there are no posters.
     */
    static int tileIndex(long absoluteRow, int col, int cols, int size) {
        if (size <= 0) return -1;
        long i = absoluteRow * (cols + 3) + col;
        return (int) (((i % size) + size) % size);
    }

    /** One MediaWiki query: 20 films of a category, with poster and visible categories. */
    static String apiUrl(String category, String continueParams) {
        String url = "https://en.wikipedia.org/w/api.php?action=query&format=json&formatversion=2"
                + "&generator=categorymembers&gcmtype=page&gcmlimit=20"
                + "&gcmsort=timestamp&gcmdir=desc"
                + "&gcmtitle=" + encode(category)
                + "&prop=pageimages%7Ccategories"
                + "&piprop=thumbnail&pithumbsize=330&pilicense=any"
                + "&cllimit=max&clshow=%21hidden";
        return continueParams == null ? url : url + continueParams;
    }

    static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);   // UTF-8 is always there
        }
    }
}

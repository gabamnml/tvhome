package com.binario.tvhome;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * JVM tests for PosterRules. No JUnit, because the project carries no
 * third-party code: run with tools\test.ps1, which compiles this and
 * PosterRules with plain javac. Throws on the first failure.
 */
public final class PosterRulesTest {

    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError("FAIL: " + what);
    }

    private static void eq(Object expected, Object actual, String what) {
        check(expected.equals(actual), what + "\n  expected: " + expected + "\n  actual:   " + actual);
    }

    public static void main(String[] args) {
        categoriesForLastThreeYears();
        categoriesForAddsExtrasWithPrefix();
        excludedByKeyword();
        excludedIgnoresCase();
        keptWhenNoKeywordMatches();
        missingCategoriesIsExcluded();
        missingCategoriesKeptWhenFilterOff();
        staleness();
        pickRandomFewerThanMax();
        pickRandomTruncatesAndKeepsInput();
        tileIndexWrapsWithOnePoster();
        tileIndexNegativeRowStaysInRange();
        tileIndexEmpty();
        apiUrlHasRequiredParams();
        apiUrlAppendsContinue();
        apiUrlSortsNewestFirst();
        failedAttemptBacksOff();
        fetchGateIsProcessWide();
        driftKeepsMovingAfterDays();
        throttledDownloadWaitsLongerEachTime();
        System.out.println("PASS (" + checks + " checks)");
    }

    // Wikimedia answers HTTP 429 when thumbnails are fetched too fast: wait
    // 2 s, 4 s, 8 s, then give up (-1) and keep what was already saved.
    static void throttledDownloadWaitsLongerEachTime() {
        eq(2000L, PosterRules.throttleWaitMs(0), "first 429 waits 2 s");
        eq(4000L, PosterRules.throttleWaitMs(1), "second 429 waits 4 s");
        eq(8000L, PosterRules.throttleWaitMs(2), "third 429 waits 8 s");
        eq(-1L, PosterRules.throttleWaitMs(3), "fourth 429 gives up");
        check(PosterRules.PACE_MS > 0, "downloads are paced");
    }

    static void categoriesForLastThreeYears() {
        eq(Arrays.asList("Category:2026 independent films",
                        "Category:2025 independent films",
                        "Category:2024 independent films"),
                PosterRules.categoriesFor(2026, 2, new String[0]), "categoriesFor 3 years");
    }

    static void categoriesForAddsExtrasWithPrefix() {
        eq(Arrays.asList("Category:2026 independent films",
                        "Category:A24 (company) films",
                        "Category:Neon films"),
                PosterRules.categoriesFor(2026, 0,
                        new String[] { "A24 (company) films", "Category:Neon films", " " }),
                "categoriesFor extras");
    }

    static void excludedByKeyword() {
        check(PosterRules.isExcluded(Arrays.asList("Category:2024 horror films"),
                new String[] { "horror" }), "horror excluded");
    }

    static void excludedIgnoresCase() {
        check(PosterRules.isExcluded(Arrays.asList("Category:2024 HORROR films"),
                new String[] { "horror" }), "case-insensitive");
    }

    static void keptWhenNoKeywordMatches() {
        check(!PosterRules.isExcluded(Arrays.asList("Category:2024 drama films"),
                new String[] { "horror" }), "drama kept");
    }

    static void missingCategoriesIsExcluded() {
        check(PosterRules.isExcluded(null, new String[] { "horror" }), "null categories fail-safe");
    }

    static void missingCategoriesKeptWhenFilterOff() {
        check(!PosterRules.isExcluded(null, new String[0]), "filter off keeps everything");
    }

    static void staleness() {
        long now = 10L * 24 * 3600 * 1000;
        long h = 3600L * 1000;
        check(PosterRules.isStale(0, 1000), "never fetched is stale");
        check(!PosterRules.isStale(now - 23 * h, now), "23h is fresh");
        check(PosterRules.isStale(now - 24 * h, now), "24h is stale");
    }

    static void pickRandomFewerThanMax() {
        List<String> three = Arrays.asList("a", "b", "c");
        eq(3, PosterRules.pickRandom(three, 40, new Random(1)).size(), "pick 3 of 3");
    }

    static void pickRandomTruncatesAndKeepsInput() {
        List<Integer> hundred = new ArrayList<Integer>();
        for (int i = 0; i < 100; i++) hundred.add(i);
        List<Integer> copy = new ArrayList<Integer>(hundred);
        List<Integer> picked = PosterRules.pickRandom(hundred, 40, new Random(1));
        eq(40, picked.size(), "pick 40 of 100");
        eq(copy, hundred, "input not mutated");
        eq(40, new java.util.HashSet<Integer>(picked).size(), "no duplicates");
    }

    static void tileIndexWrapsWithOnePoster() {
        eq(0, PosterRules.tileIndex(5, 3, 7, 1), "one poster always index 0");
    }

    static void tileIndexNegativeRowStaysInRange() {
        int i = PosterRules.tileIndex(-1, 0, 7, 10);
        check(i >= 0 && i < 10, "negative row in range, got " + i);
    }

    static void tileIndexEmpty() {
        eq(-1, PosterRules.tileIndex(0, 0, 7, 0), "no posters = -1");
    }

    static void apiUrlHasRequiredParams() {
        String u = PosterRules.apiUrl("Category:2024 independent films", null);
        for (String part : new String[] {
                "https://en.wikipedia.org/w/api.php?",
                "gcmtitle=Category%3A2024+independent+films", "gcmlimit=20",
                "pilicense=any", "clshow=%21hidden", "prop=pageimages%7Ccategories",
                "piprop=thumbnail", "pithumbsize=330", "cllimit=max",
                "gcmtype=page", "formatversion=2", "generator=categorymembers" }) {
            check(u.contains(part), "apiUrl contains " + part + " in " + u);
        }
    }

    static void apiUrlAppendsContinue() {
        String suffix = "&gcmcontinue=abc&continue=gcmcontinue%7C%7C";
        check(PosterRules.apiUrl("Category:X", suffix).endsWith(suffix), "continue appended");
    }

    /** Spec: gcmsort=timestamp&gcmdir=desc, so each day draws from recent additions, not A-Z. */
    static void apiUrlSortsNewestFirst() {
        String u = PosterRules.apiUrl("Category:X", null);
        check(u.contains("gcmsort=timestamp") && u.contains("gcmdir=desc"), "sorted newest first: " + u);
    }

    /** A failed refresh must not be retried every minute. */
    static void failedAttemptBacksOff() {
        long now = 100L * 3600 * 1000;
        long min = 60L * 1000;
        check(PosterRules.mayAttempt(0, now), "never attempted may attempt");
        check(!PosterRules.mayAttempt(now - 5 * min, now), "5 min after an attempt: wait");
        check(PosterRules.mayAttempt(now - PosterRules.RETRY_MS, now), "after RETRY_MS: try again");
    }

    /** Two dream instances in one process must never fetch at the same time. */
    static void fetchGateIsProcessWide() {
        check(PosterRules.tryBeginFetch(), "first fetch begins");
        check(!PosterRules.tryBeginFetch(), "second fetch refused while first runs");
        PosterRules.endFetch();
        check(PosterRules.tryBeginFetch(), "fetch begins again after the first ended");
        PosterRules.endFetch();
    }

    /** A float offset stops advancing after ~5 days at a few px/s. */
    static void driftKeepsMovingAfterDays() {
        double sixDays = 1080.0 / 240.0 * 6 * 24 * 3600;   // px after 6 days
        double next = PosterRules.drift(sixDays, 16_666_667L, 1080);
        check(next > sixDays, "drift still advances after 6 days");
    }

    private PosterRulesTest() { }
}

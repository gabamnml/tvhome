package com.binario.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * The screensaver's posters: fetched from Wikipedia at most once a day, kept
 * as small JPEGs in the app cache.
 *
 * Same rules as WeatherService: never a poller (it's only asked while the
 * screensaver runs), fails silently, and a failed refresh never touches what
 * we already have. A new set is built in posters.new and only swapped in
 * once it's complete.
 */
final class PosterStore {

    private static final String TAG = "tvhome-posters";
    private static final int PAGES_PER_CATEGORY = 5;   // 5 x 20 films
    private static final int TILE_WIDTH_PX = 270;

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final File dir, staging, old;
    private volatile boolean cancelled;   // this store's run only

    PosterStore(Context context) {
        this.ctx = context.getApplicationContext();
        this.prefs = ctx.getSharedPreferences("tvhome_posters", Context.MODE_PRIVATE);
        File cache = ctx.getCacheDir();
        this.dir = new File(cache, "posters");
        this.staging = new File(cache, "posters.new");
        this.old = new File(cache, "posters.old");
    }

    /** The current set, possibly empty, never null. */
    List<File> cached() {
        List<File> out = new ArrayList<File>();
        File[] files = dir.listFiles();
        if (files == null) return out;
        Arrays.sort(files);
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(".jpg")) out.add(f);
        }
        return out;
    }

    /** Fetches a new set if the current one is a day old. Safe to call every minute. */
    void refreshIfStale(final Runnable onNewSet) {
        if (!ctx.getResources().getBoolean(R.bool.posters_enabled)) return;
        long now = System.currentTimeMillis();
        if (!PosterRules.isStale(prefs.getLong("at", 0L), now)) return;
        if (!PosterRules.mayAttempt(prefs.getLong("attempt_at", 0L), now)) return;
        if (!Net.online(ctx)) return;
        // Process-wide: a previous dream's fetch may still be finishing.
        if (!PosterRules.tryBeginFetch()) return;

        prefs.edit().putLong("attempt_at", now).apply();
        cancelled = false;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean swapped = false;
                try {
                    swapped = fetch();
                } catch (Throwable t) {
                    Log.d(TAG, "refresh failed, keeping the old set: " + t);
                } finally {
                    deleteTree(staging);
                    PosterRules.endFetch();
                }
                if (swapped) ui.post(onNewSet);
            }
        }, TAG).start();
    }

    /** The screensaver stopped: abandon any refresh in flight. */
    void cancel() {
        cancelled = true;
    }

    private boolean fetch() throws Exception {
        Resources res = ctx.getResources();
        String[] keywords = res.getStringArray(R.array.poster_excluded_keywords);
        List<String> categories = PosterRules.categoriesFor(
                Calendar.getInstance().get(Calendar.YEAR), PosterRules.YEARS_BACK,
                res.getStringArray(R.array.poster_extra_categories));

        Set<String> candidates = new LinkedHashSet<String>();
        for (String category : categories) {
            if (cancelled) return false;
            try {
                collect(category, keywords, candidates);
            } catch (Throwable t) {
                // A category that doesn't exist yet (early January) or one bad
                // page only costs that category.
                Log.d(TAG, "skipping " + category + ": " + t);
            }
        }
        Log.d(TAG, candidates.size() + " candidate posters");
        if (candidates.isEmpty()) return false;

        deleteTree(staging);
        if (!staging.mkdirs()) return false;

        // Shuffle every candidate, not just 40: a poster that fails is replaced
        // by the next one until 40 are saved or the list runs out.
        List<String> picks = PosterRules.pickRandom(
                new ArrayList<String>(candidates), candidates.size(), new Random());
        int saved = 0;
        int throttled = 0;
        downloads:
        for (int i = 0; i < picks.size() && saved < PosterRules.MAX_POSTERS; i++) {
            if (cancelled) return false;
            try {
                if (i > 0) Thread.sleep(PosterRules.PACE_MS);
                if (save(Net.getBytes(picks.get(i)),
                        new File(staging, String.format("%02d.jpg", saved)))) saved++;
                throttled = 0;
            } catch (Net.HttpError e) {
                if (e.code != 429) {
                    Log.d(TAG, "poster failed: " + e);
                    continue;
                }
                long wait = PosterRules.throttleWaitMs(throttled++);
                if (wait < 0) {
                    Log.d(TAG, "Wikimedia keeps throttling; keeping " + saved);
                    break downloads;
                }
                Thread.sleep(wait);
                i--;   // same poster again
            } catch (InterruptedException e) {
                return false;
            } catch (Throwable t) {
                Log.d(TAG, "poster failed: " + t);
            }
        }
        if (cancelled || saved == 0) return false;

        // Swap: posters -> posters.old, posters.new -> posters. Only now is
        // the old set given up.
        deleteTree(old);
        if (dir.exists() && !dir.renameTo(old)) return false;
        if (!staging.renameTo(dir)) {
            old.renameTo(dir);   // put yesterday's set back
            return false;
        }
        deleteTree(old);
        prefs.edit().putLong("at", System.currentTimeMillis()).apply();
        Log.d(TAG, "new set: " + saved + " posters");
        return true;
    }

    private void collect(String category, String[] keywords, Set<String> into) throws Exception {
        String cont = null;
        for (int page = 0; page < PAGES_PER_CATEGORY; page++) {
            JSONObject root = new JSONObject(Net.get(PosterRules.apiUrl(category, cont)));
            JSONObject next = root.optJSONObject("continue");
            if (next != null && next.has("clcontinue")) {
                // Wikipedia cut the category lists short: some film in this
                // batch may be missing exactly the "horror" category that
                // would have excluded it. Don't trust any of the batch, and
                // stop here - carrying on would mean following that chain.
                Log.d(TAG, "categories truncated in " + category + ", batch dropped");
                return;
            }
            JSONObject query = root.optJSONObject("query");
            JSONArray pages = query != null ? query.optJSONArray("pages") : null;
            if (pages != null) {
                for (int i = 0; i < pages.length(); i++) {
                    JSONObject p = pages.getJSONObject(i);
                    JSONObject thumb = p.optJSONObject("thumbnail");
                    String src = thumb != null ? thumb.optString("source", null) : null;
                    if (src == null) continue;
                    if (PosterRules.isExcluded(categoryTitles(p), keywords)) {
                        Log.d(TAG, "dropped: " + p.optString("title"));
                        continue;
                    }
                    into.add(src);
                }
            }
            if (next == null) return;
            StringBuilder sb = new StringBuilder();
            for (Iterator<String> it = next.keys(); it.hasNext(); ) {
                String k = it.next();
                sb.append('&').append(k).append('=').append(PosterRules.encode(next.getString(k)));
            }
            cont = sb.toString();
        }
    }

    private static List<String> categoryTitles(JSONObject page) throws Exception {
        JSONArray cats = page.optJSONArray("categories");
        if (cats == null) return null;
        List<String> out = new ArrayList<String>(cats.length());
        for (int i = 0; i < cats.length(); i++) out.add(cats.getJSONObject(i).optString("title"));
        return out;
    }

    /** Downscale to tile width and store as JPEG. False if it isn't an image. */
    private static boolean save(byte[] bytes, File to) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0) return false;

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        while (bounds.outWidth / (opts.inSampleSize * 2) >= TILE_WIDTH_PX) opts.inSampleSize *= 2;
        Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        if (bmp == null) return false;
        FileOutputStream out = new FileOutputStream(to);
        try {
            return bmp.compress(Bitmap.CompressFormat.JPEG, 85, out);
        } finally {
            out.close();
            bmp.recycle();
        }
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}

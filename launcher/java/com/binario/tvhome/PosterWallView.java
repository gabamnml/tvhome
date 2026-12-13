package com.binario.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.View;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * The screensaver's background: a dimmed mosaic of posters drifting slowly
 * upward, forever. One view, one Choreographer callback, no per-frame
 * allocations. Rows are numbered absolutely as they scroll past, and each row
 * keeps the bitmaps it was given when it came on screen. A new poster set
 * only shows up in rows that enter after it arrives, so nothing on screen
 * ever jumps.
 */
final class PosterWallView extends View {

    private static final int COLS = 7;
    private static final int GAP_DP = 14;
    private static final float ASPECT = 1.5f;            // posters are 2:3
    private static final int DECODE_WIDTH_PX = 270;

    private final Paint tilePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint dimPaint = new Paint();
    private final Paint fadePaint = new Paint();
    private final Paint cornerPaint = new Paint();
    private final RectF dst = new RectF();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<Long, Bitmap[]> rows = new HashMap<Long, Bitmap[]>();

    private List<Bitmap> active = new ArrayList<Bitmap>();
    private float gap, tileW, tileH, pitch;
    private double offset;                // px scrolled so far; double, see PosterRules.drift
    private long lastFrameNanos;
    private boolean running, oddFrame;
    private int decodeGeneration;

    private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
        @Override public void doFrame(long now) {
            if (!running) return;
            if (lastFrameNanos != 0) offset = PosterRules.drift(offset, now - lastFrameNanos, getHeight());
            lastFrameNanos = now;
            // 30 fps is plenty at a few pixels a second, and halves the cost.
            oddFrame = !oddFrame;
            if (oddFrame && !active.isEmpty()) invalidate();
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    /** @param dimPercent 0-100, from config.xml */
    PosterWallView(Context c, int dimPercent) {
        super(c);
        setWillNotDraw(false);
        int d = Math.max(0, Math.min(100, dimPercent));
        dimPaint.setColor(Math.round(255f * d / 100f) << 24);
        gap = GAP_DP * c.getResources().getDisplayMetrics().density;
    }

    /**
     * Decodes the files off the UI thread, then uses them for every row that
     * comes on screen from now on. Files that won't decode are skipped.
     * onApplied runs on the UI thread once the set is in use.
     */
    void setPosters(final List<File> files, final Runnable onApplied) {
        final int generation = ++decodeGeneration;
        new Thread(new Runnable() {
            @Override public void run() {
                final List<Bitmap> decoded = new ArrayList<Bitmap>();
                for (File f : files) {
                    Bitmap b = decode(f);
                    if (b != null) decoded.add(b);
                }
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (generation != decodeGeneration) return;   // a newer set won
                        active = decoded;
                        if (rows.isEmpty() || decoded.isEmpty()) rows.clear();
                        invalidate();
                        if (onApplied != null) onApplied.run();
                    }
                });
            }
        }, "tvhome-poster-decode").start();
    }

    boolean hasPosters() {
        return !active.isEmpty();
    }

    void start() {
        if (running) return;
        running = true;
        lastFrameNanos = 0;
        Choreographer.getInstance().postFrameCallback(frame);
    }

    void stop() {
        running = false;
        Choreographer.getInstance().removeFrameCallback(frame);
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stop();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        tileW = (w - gap * (COLS + 1)) / COLS;
        tileH = tileW * ASPECT;
        pitch = tileH + gap;
        // Darker towards the bottom, where the clock sits.
        fadePaint.setShader(new LinearGradient(0, h * 0.4f, 0, h,
                0x00000000, 0xD9000000, Shader.TileMode.CLAMP));
        // Posters are bright and busy; a shadow pooled in the bottom-left
        // corner keeps the clock readable over any of them.
        cornerPaint.setShader(new RadialGradient(0, h, w * 0.6f,
                new int[] { 0xD0000000, 0x99000000, 0x00000000 },
                new float[] { 0f, 0.5f, 1f }, Shader.TileMode.CLAMP));
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;

        if (!active.isEmpty() && pitch > 0) {
            // Odd columns sit half a row lower, so cover one extra row each side.
            long first = (long) Math.floor(offset / pitch) - 1;
            long last = (long) Math.floor((offset + h) / pitch) + 1;

            for (Iterator<Long> it = rows.keySet().iterator(); it.hasNext(); ) {
                long r = it.next();
                if (r < first || r > last) it.remove();
            }

            for (long r = first; r <= last; r++) {
                Bitmap[] row = rows.get(r);
                if (row == null) {
                    row = new Bitmap[COLS];
                    for (int c = 0; c < COLS; c++) {
                        row[c] = active.get(PosterRules.tileIndex(r, c, COLS, active.size()));
                    }
                    rows.put(r, row);
                }
                for (int c = 0; c < COLS; c++) {
                    float left = gap + c * (tileW + gap);
                    float top = (float) (r * (double) pitch - offset) + ((c & 1) == 1 ? pitch / 2f : 0f);
                    if (top > h || top + tileH < 0) continue;
                    dst.set(left, top, left + tileW, top + tileH);
                    canvas.drawBitmap(row[c], null, dst, tilePaint);
                }
            }
            canvas.drawRect(0, 0, w, h, dimPaint);
            canvas.drawRect(0, 0, w, h, cornerPaint);
        }
        canvas.drawRect(0, 0, w, h, fadePaint);
    }

    private static Bitmap decode(File f) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), bounds);
            if (bounds.outWidth <= 0) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            opts.inSampleSize = 1;
            while (bounds.outWidth / (opts.inSampleSize * 2) >= DECODE_WIDTH_PX) opts.inSampleSize *= 2;
            return BitmapFactory.decodeFile(f.getPath(), opts);
        } catch (Throwable t) {
            return null;    // corrupt or half-written file: just leave it out
        }
    }
}

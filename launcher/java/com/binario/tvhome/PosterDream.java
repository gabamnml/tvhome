package com.binario.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.service.dreams.DreamService;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Date;

/**
 * The screensaver. It replaces the black screen left behind when the debloat
 * kit disables Google's com.google.android.backdrop.
 *
 * A fixed clock, the date and the weather in the bottom-left corner, over a
 * slowly drifting mosaic of indie-film posters. Nothing else is on screen:
 * no credits, no logos. Any key ends it (the system handles that, because
 * the dream is not interactive).
 */
public final class PosterDream extends DreamService {

    private static final long WASH_STEP_MS = 20_000L;
    private static final int[] WASH = { 0xFF3A5BA0, 0xFF7A3E8E, 0xFF2E7D6B, 0xFF9A5B2E };

    private final Handler ui = new Handler(Looper.getMainLooper());
    private PosterStore store;
    private WeatherService weather;
    private BackdropView backdrop;
    private PosterWallView wall;
    private TextView timeView, dateView, wxNow, wxRange;
    private View wxRow;
    private BroadcastReceiver clockReceiver;
    private int washIndex;

    private final Runnable washStep = new Runnable() {
        @Override public void run() {
            washIndex = (washIndex + 1) % WASH.length;
            backdrop.moveTo(WASH[washIndex], 0.3f, 0.7f);
            ui.postDelayed(this, WASH_STEP_MS);
        }
    };

    private final Runnable onPostersApplied = new Runnable() {
        @Override public void run() {
            backdrop.setVisibility(wall.hasPosters() ? View.GONE : View.VISIBLE);
        }
    };

    private final Runnable onNewSet = new Runnable() {
        @Override public void run() { wall.setPosters(store.cached(), onPostersApplied); }
    };

    @Override public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false);
        setFullscreen(true);
        setScreenBright(true);
        Fonts.init(this);
        store = new PosterStore(this);
        weather = new WeatherService(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        backdrop = new BackdropView(this, 35);
        root.addView(backdrop, match());
        backdrop.moveTo(WASH[0], 0.3f, 0.7f);

        wall = new PosterWallView(this, getResources().getInteger(R.integer.poster_dim));
        root.addView(wall, match());

        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);

        timeView = text(Fonts.thin, 96f, 0xFFFFFFFF);
        timeView.setLetterSpacing(-0.02f);
        timeView.setIncludeFontPadding(false);
        block.addView(timeView, wrap());

        dateView = text(Fonts.regular, 20f, 0x8CFFFFFF);
        LinearLayout.LayoutParams dlp = wrap();
        dlp.topMargin = dp(4);
        block.addView(dateView, dlp);

        LinearLayout wx = new LinearLayout(this);
        wx.setOrientation(LinearLayout.HORIZONTAL);
        wx.setBaselineAligned(true);
        wx.setVisibility(View.GONE);             // nothing until there's a reading
        wxNow = text(Fonts.light, 22f, 0xE6FFFFFF);
        wx.addView(wxNow, wrap());
        wxRange = text(Fonts.regular, 16f, 0x8CFFFFFF);
        LinearLayout.LayoutParams rlp = wrap();
        rlp.leftMargin = dp(18);
        wx.addView(wxRange, rlp);
        LinearLayout.LayoutParams wlp = wrap();
        wlp.topMargin = dp(14);
        block.addView(wx, wlp);
        wxRow = wx;

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        blp.leftMargin = dp(64);
        blp.bottomMargin = dp(64);
        root.addView(block, blp);

        setContentView(root);
        wall.setPosters(store.cached(), onPostersApplied);
    }

    @Override public void onDreamingStarted() {
        super.onDreamingStarted();
        wall.start();
        tick();
        ui.postDelayed(washStep, WASH_STEP_MS);

        clockReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { tick(); }
        };
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(clockReceiver, f);
    }

    @Override public void onDreamingStopped() {
        super.onDreamingStopped();
        wall.stop();
        ui.removeCallbacks(washStep);
        if (clockReceiver != null) {
            try { unregisterReceiver(clockReceiver); } catch (Throwable ignored) { }
            clockReceiver = null;
        }
        store.cancel();
    }

    /** Every minute: the clock, plus both refreshes (each throttles itself). */
    private void tick() {
        Date now = new Date();
        timeView.setText(ClockText.time(this, now));
        dateView.setText(ClockText.date(now));
        applyWeather(weather.cached());
        weather.refresh(new WeatherService.Listener() {
            @Override public void onWeather(Weather w) { applyWeather(w); }
        });
        store.refreshIfStale(onNewSet);
    }

    private void applyWeather(Weather w) {
        if (w == null || !getResources().getBoolean(R.bool.weather_enabled)) {
            wxRow.setVisibility(View.GONE);
            return;
        }
        wxNow.setText(ClockText.weatherNow(this, w));
        wxRange.setText(ClockText.weatherRange(this, w));
        wxRow.setVisibility(View.VISIBLE);
    }

    private TextView text(android.graphics.Typeface face, float sp, int color) {
        TextView t = new TextView(this);
        t.setTypeface(face);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setShadowLayer(dp(8), 0, 0, 0xB3000000);   // lifts it off bright posters
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }
}

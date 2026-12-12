package com.binario.tvhome;

import android.content.Context;
import android.text.format.DateFormat;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Clock and weather text, shared by the home screen and the screensaver. */
final class ClockText {

    private ClockText() { }

    static String time(Context ctx, Date now) {
        // SimpleDateFormat, not android.text.format.DateFormat.format(): the
        // latter silently dropped the AM/PM marker from "h:mm a" on this box,
        // leaving an ambiguous "7:38" at half past seven in the evening.
        String pattern = DateFormat.is24HourFormat(ctx) ? "HH:mm" : "h:mm a";
        return new SimpleDateFormat(pattern, Locale.getDefault()).format(now);
    }

    static String date(Date now) {
        Locale locale = Locale.getDefault();
        return new SimpleDateFormat(
                DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale).format(now);
    }

    static String weatherNow(Context ctx, Weather w) {
        int desc = Weather.describe(w.code);
        return desc == 0
                ? ctx.getString(R.string.wx_temp_only, Math.round(w.temp))
                : ctx.getString(R.string.wx_now, Math.round(w.temp), ctx.getString(desc));
    }

    static String weatherRange(Context ctx, Weather w) {
        return ctx.getString(R.string.wx_max_min, Math.round(w.max), Math.round(w.min));
    }
}

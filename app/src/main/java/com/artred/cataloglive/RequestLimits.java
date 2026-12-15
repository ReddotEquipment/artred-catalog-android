package com.artred.cataloglive;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import java.io.IOException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** The foreground browser, media workers and update job share these deadlines. */
final class RequestLimits {
    enum Scope { PRODUCTS, NEWS, MEDIA }
    private static SharedPreferences prefs;
    private static final String VERIFY = "verifyUntil";
    private static final String MEDIA_VERIFY = "mediaVerifyUntil";
    private static final long FALLBACK = 60_000L;

    private RequestLimits() {}

    static synchronized void init(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("website-limits", 0);
        if (!prefs.contains("pausedUntil") && !prefs.contains("challenge")) return;
        // Legacy deadlines were hard-coded by the app and have no Retry-After or scope.
        long legacy = prefs.getLong("pausedUntil", 0);
        boolean verify = prefs.getBoolean("challenge", false) && legacy > System.currentTimeMillis();
        SharedPreferences.Editor edit = prefs.edit().remove("pausedUntil").remove("challenge");
        if (verify) edit.putLong(VERIFY, legacy);
        edit.apply();
        Log.i(PublicSite.LOG, "Migrated legacy pause, verification=" + verify);
    }

    static Scope page(String url) {
        return url.equals(CatalogRepository.NEWS_URL) || url.startsWith(CatalogRepository.NEWS_URL + "&")
                || SiteParser.isNews(url) ? Scope.NEWS : Scope.PRODUCTS;
    }

    static final class Paused extends IOException {
        Paused(String message) { super(message); }
    }

    private static String verificationKey(Scope scope) {
        return scope == Scope.MEDIA ? MEDIA_VERIFY : VERIFY;
    }

    static synchronized void check(Scope scope) throws Paused {
        long now = System.currentTimeMillis();
        long until = prefs.getLong(scope.name(), 0);
        if (until > now) throw limit(until);
        if (prefs.getLong(verificationKey(scope), 0) > now)
            throw new Paused("Website verification required.");
    }

    static synchronized boolean needsVerification() {
        return Math.max(prefs.getLong(VERIFY, 0), prefs.getLong(MEDIA_VERIFY, 0)) > System.currentTimeMillis();
    }

    static synchronized void verified() {
        prefs.edit().remove(VERIFY).remove(MEDIA_VERIFY).apply();
    }

    static synchronized Paused verificationRequired(Scope scope) {
        prefs.edit().putLong(verificationKey(scope), System.currentTimeMillis() + 60 * 60_000L).apply();
        return new Paused("Website verification required.");
    }

    private static Paused limit(long until) {
        String time = new SimpleDateFormat("MMM d, HH:mm:ss", Locale.US).format(new Date(until));
        return new Paused("Request limit reached. Please try after " + time + ".");
    }

    static synchronized Paused rateLimited(Scope scope, String retryAfter) {
        long now = System.currentTimeMillis();
        long until = Math.max(prefs.getLong(scope.name(), 0), deadline(retryAfter, now));
        prefs.edit().putLong(scope.name(), until).apply();
        Log.w(PublicSite.LOG, "HTTP 429 " + scope + " retry in " + (until - now) + " ms");
        return limit(until);
    }

    // Retry-After can contain delay-seconds or an HTTP date. Avoid an immediate retry loop.
    static long deadline(String value, long now) {
        String header = value == null ? "" : value.trim();
        if (header.matches("[0-9]+")) {
            try {
                long seconds = Long.parseLong(header);
                if (seconds <= (Long.MAX_VALUE - now) / 1000)
                    return now + Math.max(1, seconds) * 1000;
            } catch (NumberFormatException ignored) { /* overflow */ }
        } else if (!header.isEmpty()) {
            SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
            format.setLenient(false);
            format.setTimeZone(TimeZone.getTimeZone("GMT"));
            ParsePosition pos = new ParsePosition(0);
            Date date = format.parse(header, pos);
            if (date != null && pos.getIndex() == header.length())
                return Math.max(now + 1000, date.getTime());
        }
        return now + FALLBACK;
    }
}

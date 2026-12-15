package com.artred.cataloglive;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class ContentNotifications {
    private static final String CHANNEL = "website-updates";
    private static final String ACTION_OPEN = "com.artred.cataloglive.OPEN_WEBSITE_UPDATE";
    private static final String EXTRA_ITEM = "website-update-item";
    private static final String PREFS = "website-updates";
    private static final String EXTRA_DAY = "website-update-day";
    private static final String BATCH_PREFIX = "digest:";
    private static final String LAST_BATCH = "lastDigest";
    private static final String PREVIOUS_BATCH = "previousDigest";
    private static final String ALERTED_DAY = "alertedDay";
    private static final int NOTIFICATION_ID = 1;
    private static final Object DELIVERY_LOCK = new Object();
    private final Context context;
    private final SharedPreferences preferences;
    private final MediaCache media;

    interface PictureSource {
        String url(JSONObject item) throws IOException, JSONException;
    }

    ContentNotifications(Context context, Network network) {
        this.context = context.getApplicationContext();
        preferences = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        media = new MediaCache(context.getCacheDir(), network);
    }

    static void requestPermission(Activity activity) {
        if (Build.VERSION.SDK_INT < 33
                || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences preferences = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (preferences.getBoolean("askedForPermission", false)) return;
        preferences.edit().putBoolean("askedForPermission", true).apply();
        activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 812);
    }

    Map<String, JSONObject> record(String key, JSONObject data) throws JSONException {
        boolean news = CatalogRepository.NEWS.equals(key);
        Map<String, JSONObject> items = new LinkedHashMap<>();
        if (news) {
            collect(items, data.getJSONArray("items"), null);
            JSONArray more = data.optJSONArray("additionalNews");
            if (more!=null) collect(items,more,null);
        } else {
            JSONArray groups = data.getJSONArray("groups");
            for (int i = 0; i < groups.length(); i++) {
                JSONObject group = groups.getJSONObject(i);
                collect(items, group.getJSONArray("items"), group.getString("title"));
            }
        }
        if (items.isEmpty()) return Collections.emptyMap();

        // Keep known IDs when a listing is reordered or an older record leaves the catalog.
        Set<String> old = preferences.getStringSet(key, null);
        Set<String> seen = old == null ? new HashSet<>() : new HashSet<>(old);
        Map<String, JSONObject> additions = new LinkedHashMap<>();
        for (Map.Entry<String, JSONObject> entry : items.entrySet()) {
            boolean unseenId = seen.add(entry.getKey());
            boolean unseenUrl = news || seen.add(entry.getValue().getString("url"));
            if (old != null && unseenId && unseenUrl) additions.put(entry.getKey(), entry.getValue());
        }
        if (seen.equals(old)) return Collections.emptyMap();
        if (!preferences.edit().putStringSet(key, seen).commit()) {
            Log.w(PublicSite.LOG, "Could not store known website entries for " + key);
            return Collections.emptyMap();
        }
        return additions;
    }

    void show(List<JSONObject> additions, PictureSource pictures) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()
                || (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)) return;

        synchronized (DELIVERY_LOCK) {
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Website updates",
                        NotificationManager.IMPORTANCE_DEFAULT));
                if (manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) return;
            }
            String day = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
            String tag = BATCH_PREFIX + day;
            String alertedDay = preferences.getString(ALERTED_DAY, "");
            boolean alreadyAlerted = day.equals(alertedDay);
            try {
                JSONArray items = mergeDay(day, additions);
                if (items == null || (alreadyAlerted && !active(manager, tag))) return;

                JSONObject featured = items.getJSONObject(0);
                for (int i = 1; i < items.length() && !"news".equals(featured.getString("page")); i++) {
                    JSONObject candidate = items.getJSONObject(i);
                    if ("news".equals(candidate.getString("page"))) featured = candidate;
                }
                Bitmap picture = null;
                try {
                    if (!Thread.currentThread().isInterrupted()) picture = picture(pictures.url(featured));
                } catch (IOException | JSONException | SecurityException failed) {
                    Log.w(PublicSite.LOG, "Website update image unavailable", failed);
                }

                Notification notice = build(day, items, picture);
                if (notice == null || (alreadyAlerted && !active(manager, tag))) return;
                manager.notify(tag, NOTIFICATION_ID, notice);
                if (!alreadyAlerted) {
                    preferences.edit().putString(ALERTED_DAY, day).commit();
                    if (!alertedDay.isEmpty()) manager.cancel(BATCH_PREFIX + alertedDay, NOTIFICATION_ID);
                }
                Log.i(PublicSite.LOG, (alreadyAlerted ? "Updated" : "Posted") + " daily website notification: "
                        + items.length() + " entries");
            } catch (JSONException | SecurityException failed) {
                Log.w(PublicSite.LOG, "Could not show the website update summary", failed);
            }
        }
    }

    private JSONArray mergeDay(String day, List<JSONObject> additions) throws JSONException {
        JSONArray items = new JSONArray(preferences.getString(BATCH_PREFIX + day, "[]"));
        Set<String> existing = new HashSet<>();
        for (int i = 0; i < items.length(); i++) existing.add(itemIdentity(items.getJSONObject(i)));
        boolean changed = false;
        for (JSONObject item : additions) {
            if (existing.add(itemIdentity(item))) {
                items.put(item);
                changed = true;
            }
        }
        if (!changed) return null;
        SharedPreferences.Editor write = preferences.edit().putString(BATCH_PREFIX + day, items.toString());
        String last = preferences.getString(LAST_BATCH, "");
        if (!day.equals(last)) {
            String older = preferences.getString(PREVIOUS_BATCH, "");
            if (!older.isEmpty() && !day.equals(older)) write.remove(BATCH_PREFIX + older);
            write.putString(LAST_BATCH, day).putString(PREVIOUS_BATCH, last);
        }
        if (write.commit()) return items;
        Log.w(PublicSite.LOG, "Could not save the website update summary");
        return null;
    }

    private static String itemIdentity(JSONObject item) throws JSONException {
        return item.getString("page") + ":" + item.getString("id");
    }

    private static boolean active(NotificationManager manager, String tag) {
        for (StatusBarNotification notification : manager.getActiveNotifications()) {
            if (notification.getId() == NOTIFICATION_ID && tag.equals(notification.getTag())) return true;
        }
        return false;
    }

    private static void collect(Map<String, JSONObject> target, JSONArray items, String category) throws JSONException {
        boolean news = category == null;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            String id = item.getString("id");
            String url = item.getString("url");
            String identity = id;
            if (target.containsKey(identity)) continue;
            JSONObject destination = new JSONObject().put("id", id).put("url", url);
            if (news) {
                destination.put("page", "news").put("title", item.getString("title"))
                        .put("date", item.optString("date")).put("image", item.optString("image"));
            } else {
                destination.put("page", "product").put("model", item.getString("model")).put("category", category)
                        .put("image", item.optString("image")).put("subtitle", item.optString("subtitle"));
            }
            target.put(identity, destination);
        }
    }

    private Bitmap picture(String url) throws IOException {
        if (url.isEmpty()) return null;
        File file = media.get(url, false);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        int largestSide = Math.max(options.outWidth, options.outHeight);
        if (largestSide <= 0) return null;
        options.inSampleSize = 1;
        while (largestSide / options.inSampleSize > 1024) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(file.getPath(), options);
    }

    @SuppressWarnings("deprecation")
    private Notification build(String day, JSONArray items, Bitmap picture) throws JSONException {
        Intent open = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (open == null) return null;
        open.setAction(ACTION_OPEN)
                .setData(new Uri.Builder().scheme("artred").authority("website-update").appendPath(day).build())
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_DAY, day);
        PendingIntent content = PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        builder.setSmallIcon(R.drawable.artred_notification)
                .setColor(0xFF095EC7)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(content);

        if (items.length() == 1) {
            JSONObject item = items.getJSONObject(0);
            String title = title(item);
            builder.setContentTitle("news".equals(item.getString("page")) ? "New ARTRED news" : "New ARTRED product")
                    .setContentText(title);
            if (picture == null) {
                builder.setStyle(new Notification.BigTextStyle().bigText(title));
            } else {
                Notification.BigPictureStyle style = new Notification.BigPictureStyle().bigPicture(picture)
                        .bigLargeIcon((Bitmap) null)
                        .setSummaryText(title);
                if (Build.VERSION.SDK_INT >= 31) {
                    style.showBigPictureWhenCollapsed(true);
                    style.setContentDescription(title);
                } else {
                    builder.setLargeIcon(picture);
                }
                builder.setStyle(style);
            }
        } else {
            int news = 0;
            Notification.InboxStyle style = new Notification.InboxStyle();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                boolean article = "news".equals(item.getString("page"));
                if (article) news++;
                if (i < 5) style.addLine((article ? "News: " : "Product: ") + title(item));
            }
            int products = items.length() - news;
            String productCount = products + (products == 1 ? " new product" : " new products");
            String newsCount = news + (news == 1 ? " news article" : " news articles");
            String summary = products == 0 ? newsCount : news == 0 ? productCount : productCount + " · " + newsCount;
            if (items.length() > 5) style.setSummaryText("+" + (items.length() - 5) + " more");
            builder.setContentTitle("ARTRED website updates").setContentText(summary).setStyle(style);
            if (picture != null) builder.setLargeIcon(picture);
        }
        return builder.build();
    }

    private static String title(JSONObject item) {
        return item.optString("news".equals(item.optString("page")) ? "title" : "model");
    }

    static String target(Context context, Intent intent) {
        if (intent == null || !ACTION_OPEN.equals(intent.getAction())) return "";
        try {
            String day = intent.getStringExtra(EXTRA_DAY);
            if (day != null && day.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                JSONArray items = new JSONArray(prefs.getString(BATCH_PREFIX + day, "[]"));
                if (items.length() == 1) return items.getJSONObject(0).toString();
                if (items.length() > 1) return new JSONObject().put("page", "updates").put("items", items).toString();
                return "";
            }
            String payload = intent.getStringExtra(EXTRA_ITEM);
            if (payload == null || payload.length() > 4000) return "";
            JSONObject item = new JSONObject(payload);
            String page = item.getString("page");
            String id = item.getString("id");
            String url = item.getString("url");
            if (!url.equals(PublicSite.contentUrl(PublicSite.ORIGIN, url))) return "";
            switch (page) {
                case "news":
                    if (id.equals(url) && CatalogRepository.validKey(CatalogRepository.ARTICLE_PREFIX + url)) {
                        return item.toString();
                    }
                    break;
                case "product":
                    if ((id.matches("p\\d+") || id.equals(url))
                            && CatalogRepository.validKey(CatalogRepository.PRODUCT_PREFIX + url)) {
                        return item.toString();
                    }
                    break;
            }
        } catch (JSONException | RuntimeException ignored) {
            // The launcher can also be invoked by other apps.
        }
        return "";
    }
}

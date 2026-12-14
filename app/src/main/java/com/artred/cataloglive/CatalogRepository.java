package com.artred.cataloglive;

import android.content.Context;
import android.net.Network;
import android.util.AtomicFile;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class CatalogRepository {
    static final String CATALOG = "catalog";
    static final String NEWS = "news";
    static final String PRODUCT_PREFIX = "product|";
    static final String ARTICLE_PREFIX = "article|";
    private static final Object[] CACHE_LOCKS = new Object[16];
    static {
        for (int i = 0; i < CACHE_LOCKS.length; i++) CACHE_LOCKS[i] = new Object();
    }
    private final SiteParser.Pages pages;
    private final MediaCache media;
    private final File folder;
    private final ContentNotifications notifications;

    CatalogRepository(Context context, SiteParser.Pages pages) {
        this(context, pages, null);
    }

    CatalogRepository(Context context, SiteParser.Pages pages, Network network) {
        folder = new File(context.getFilesDir(), "web-content-v1");
        this.pages = pages;
        media = new MediaCache(context.getCacheDir(),network);
        notifications = new ContentNotifications(context, network);
    }

    static final class Update {
        final JSONObject data;
        final String warning;
        final Map<String, JSONObject> newItems;

        Update(JSONObject data, String warning) {
            this(data, warning, Collections.emptyMap());
        }

        Update(JSONObject data, String warning, Map<String, JSONObject> newItems) {
            this.data = data;
            this.warning = warning;
            this.newItems = newItems;
        }
    }

    static boolean validKey(String key) {
        if (key == null || key.length() > 500) return false;
        if (key.equals(CATALOG) || key.equals(NEWS)) return true;
        if (key.startsWith(PRODUCT_PREFIX)) return SiteParser.isProduct(key.substring(PRODUCT_PREFIX.length()));
        return key.startsWith(ARTICLE_PREFIX) && SiteParser.isNews(key.substring(ARTICLE_PREFIX.length()));
    }

    Update load(String key, Consumer<JSONObject> fromCache) {
        synchronized (cacheLock(key)) {
            JSONObject previous = cached(key);
            if (fromCache != null) fromCache.accept(previous);
            try {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Website check interrupted.");
                Update update = refresh(key, previous,fromCache);
                if (update.warning.isEmpty() && (CATALOG.equals(key) || NEWS.equals(key))) {
                    try {
                        return new Update(update.data, update.warning, notifications.record(key, update.data));
                    } catch (JSONException | SecurityException failed) {
                        Log.w(PublicSite.LOG, "Could not record website updates for " + key, failed);
                    }
                }
                return update;
            } catch (IOException | JSONException | IllegalArgumentException failed) {
                String message = failed.getMessage();
                Log.w(PublicSite.LOG, key + " refresh failed: " + message);
                return new Update(previous == null ? cached(key) : previous, message == null ? "The refresh failed." : message);
            }
        }
    }

    void notifyNewItems(Update... updates) {
        List<JSONObject> additions = new ArrayList<>();
        for (Update update : updates) {
            if (update != null) additions.addAll(update.newItems.values());
        }
        if (!additions.isEmpty()) notifications.show(additions, this::notificationImage);
    }

    private String notificationImage(JSONObject item) throws IOException, JSONException {
        boolean news = "news".equals(item.getString("page"));
        String cardImage = item.optString("image");
        if (!news && !cardImage.isEmpty()) return cardImage;

        String key = (news ? ARTICLE_PREFIX : PRODUCT_PREFIX) + item.getString("url");
        synchronized (cacheLock(key)) {
            JSONObject details = cached(key);
            if (details == null) details = refresh(key, null,null).data;
            if (!news) {
                JSONArray photos = details.getJSONArray("photos");
                return photos.optString(0);
            }
            JSONArray cover = details.optJSONArray("cover");
            if (cover != null) return cover.optString(1);
            // Older cached articles stored every image alongside the text.
            JSONArray body = details.getJSONArray("body");
            for (int i = 0; i < body.length(); i++) {
                JSONArray block = body.getJSONArray(i);
                if ("image".equals(block.optString(0))) return block.optString(1);
            }
            return "";
        }
    }

    private static Object cacheLock(String key) {
        return CACHE_LOCKS[(key.hashCode() & Integer.MAX_VALUE) % CACHE_LOCKS.length];
    }

    JSONObject cached(String key) {
        try {
            return new JSONObject(new String(cache(key).readFully(), StandardCharsets.UTF_8));
        } catch (IOException | JSONException missing) {
            return null;
        }
    }

    private Update refresh(String key, JSONObject previous, Consumer<JSONObject> progress) throws IOException, JSONException {
        JSONObject data;
        String warning = "";
        switch (key) {
            case CATALOG:
                Update result = catalog(previous);
                data = result.data;
                warning = result.warning;
                break;
            case NEWS:
                SiteParser.Listing news = SiteParser.listing(pages, PublicSite.ORIGIN + "/?page_id=15729", true, partial -> {
                    if (progress != null && previous == null) {
                        JSONObject snapshot = new JSONObject().put("items",partial.items).put("pages",partial.pages);
                        progress.accept(snapshot);
                        try { write(NEWS,snapshot); } catch (IOException ignored) {}
                    }
                });
                Log.i(PublicSite.LOG, "News pages=" + news.pages + " articles=" + news.items.length());
                data = new JSONObject().put("items", news.items).put("pages", news.pages);
                break;
            default:
                if (key.startsWith(PRODUCT_PREFIX)) {
                    String url = key.substring(PRODUCT_PREFIX.length());
                    data = SiteParser.product(pages.read(url));
                    JSONArray candidates = data.getJSONArray("pdfs"), valid = new JSONArray();
                    for (int i=0;i<candidates.length();i++) {
                        String src = candidates.getString(i);
                        try (android.os.ParcelFileDescriptor fd = android.os.ParcelFileDescriptor.open(
                                media.get(src,true),android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                             android.graphics.pdf.PdfRenderer reader = new android.graphics.pdf.PdfRenderer(fd)) {
                            if (reader.getPageCount()>0) valid.put(src);
                        } catch (IOException | RuntimeException unavailable) {
                            Log.w(PublicSite.LOG,"PDF unavailable: "+src);
                        }
                    }
                    data.put("pdfs",valid);
                    Log.i(PublicSite.LOG, "Product " + data.getString("model") + " specs=" + data.getJSONArray("specs").length()
                            + " photos=" + data.getJSONArray("photos").length() + " pdfs=" + data.getJSONArray("pdfs").length());
                } else {
                    data = SiteParser.article(pages.read(key.substring(ARTICLE_PREFIX.length())));
                    Log.i(PublicSite.LOG, "Article loaded: " + data.getString("title"));
                }
        }
        try {
            write(key, data);
        } catch (IOException failed) {
            Log.w(PublicSite.LOG, "Could not write cached data: " + key, failed);
            warning = warning.isEmpty() ? "Could not save this update for offline use." : warning;
        }
        return new Update(data, warning);
    }

    private Update catalog(JSONObject previous) throws IOException, JSONException {
        LinkedHashMap<String,String> categories = SiteParser.categories(pages.read(PublicSite.ORIGIN + "/"));
        Map<String, JSONObject> old = new HashMap<>();
        JSONArray oldGroups = previous == null ? null : previous.optJSONArray("groups");
        if (oldGroups != null) {
            for (int i = 0; i < oldGroups.length(); i++) {
                JSONObject group = oldGroups.getJSONObject(i);
                old.put(group.getString("id"), group);
            }
        }
        JSONArray groups = new JSONArray();
        String firstFailure = "";
        int successful = 0;
        for (Map.Entry<String, String> category : categories.entrySet()) {
            String key = category.getKey();
            String url = PublicSite.ORIGIN + key;
            JSONObject group = new JSONObject().put("id", key).put("title", category.getValue());
            try {
                SiteParser.Listing list = SiteParser.listing(pages, url, false);
                if (list.items.length()==0 && old.containsKey(key) && old.get(key).getJSONArray("items").length()>0)
                    throw PublicSite.invalid(url,"Previously populated category is empty");
                group.put("items", list.items);
                successful++;
                Log.i(PublicSite.LOG, "Category " + key + " pages=" + list.pages + " products=" + list.items.length());
            } catch (IOException failed) {
                Log.w(PublicSite.LOG, failed.getMessage());
                if (firstFailure.isEmpty()) firstFailure = failed.getMessage();
                JSONObject prior = old.get(key);
                group.put("items", prior == null ? new JSONArray() : prior.getJSONArray("items"));
                group.put("unavailable", prior == null);
            }
            groups.put(group);
        }
        if (previous != null && categories.size()<old.size() && !categories.keySet().containsAll(old.keySet()))
            throw new IOException("Incomplete category navigation");
        if (successful == 0) throw new IOException(firstFailure);
        return new Update(new JSONObject().put("groups", groups), firstFailure);
    }

    private AtomicFile cache(String key) {
        return new AtomicFile(new File(folder, digest(key) + ".json"));
    }

    private void write(String key, JSONObject data) throws IOException {
        AtomicFile file = cache(key);
        FileOutputStream output = file.startWrite();
        try {
            output.write(data.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (IOException failed) {
            file.failWrite(output);
            throw failed;
        }
    }

    static String digest(String key) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) hex.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}

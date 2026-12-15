package com.artred.cataloglive;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String HOME = "https://" + HOST + "/assets/index.html";
    private static final ExecutorService CONTENT_IO = Executors.newFixedThreadPool(2);
    private static final ExecutorService NOTIFICATION_IO = Executors.newSingleThreadExecutor();
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private final AtomicReference<String> pendingNotification = new AtomicReference<>("");
    private WebView web;
    private SiteBrowser site;
    private CatalogRepository repository;
    private MediaCache media;
    private long lastStart;
    private boolean internalViewer;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state == null) pendingNotification.set(ContentNotifications.target(this, getIntent()));
        repository = createRepository();
        media = new MediaCache(getCacheDir());
        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(244, 248, 255));
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.addJavascriptInterface(new Bridge(), "ArtredAndroid");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String path = uri.getPath();
                if (!"https".equals(uri.getScheme()) || !HOST.equals(uri.getHost()) || path == null) {
                    return unavailable();
                }
                if ("/media".equals(path) && !request.isForMainFrame()) return imageResponse(uri);
                if (!path.startsWith("/assets/")) return unavailable();
                String relative = path.substring("/assets/".length());
                switch (relative) {
                    case "index.html": return asset(relative, "text/html", "UTF-8");
                    case "app.js": return asset(relative, "application/javascript", "UTF-8");
                    case "styles.css": return asset(relative, "text/css", "UTF-8");
                    case "media/artred-factory.jpg": return asset(relative, "image/jpeg", null);
                    case "media/artred-logo.png": return asset(relative, "image/png", null);
                    default: return unavailable();
                }
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return true;
                Uri uri = request.getUrl();
                if ("https".equals(uri.getScheme()) && HOST.equals(uri.getHost())
                        && "/assets/index.html".equals(uri.getPath())) return false;
                if (request.hasGesture()) openLink(uri);
                return true;
            }
        });
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(244, 248, 255));
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        applyInsets(root);
        setContentView(root);
        if (state == null || web.restoreState(state) == null) web.loadUrl(HOME);
        scheduleUpdates();
        ContentNotifications.requestPermission(this);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String target = ContentNotifications.target(this, intent);
        if (!target.isEmpty()) {
            pendingNotification.set(target);
            web.evaluateJavascript("window.openCatalogNotification && window.openCatalogNotification()", null);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        if (lastStart!=0 && !internalViewer && android.os.SystemClock.elapsedRealtime()-lastStart>60000) web.evaluateJavascript("window.catalogReopen && window.catalogReopen()", null);
        if (!internalViewer) lastStart = android.os.SystemClock.elapsedRealtime();
        internalViewer=false;
    }

    void scheduleUpdates() {
        ContentRefreshJob.schedule(this, ContentRefreshJob.class);
    }

    CatalogRepository createRepository() {
        site = new SiteBrowser(this);
        return new CatalogRepository(this, site);
    }

    private WebResourceResponse asset(String path, String mime, String charset) {
        try {
            return new WebResourceResponse(mime, charset, getAssets().open(path));
        } catch (IOException missing) {
            return unavailable();
        }
    }

    private WebResourceResponse imageResponse(Uri uri) {
        String source = uri.getQueryParameter("source");
        if (source == null || source.length() > 2000) return unavailable();
        try {
            String bundled = "catalog/"+CatalogRepository.digest(source.replaceFirst("[?]auth_key=[^&]+$", ""))+".jpg";
            try {
                return new WebResourceResponse("image/jpeg",null,getAssets().open(bundled));
            } catch (java.io.FileNotFoundException absent) {
                // Unbundled or updated photos use the normal media cache.
            }
            File image = media.get(source, false);
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(image.getPath(),bounds);
            if (bounds.outWidth<=0 || bounds.outHeight<=0) return unavailable();
            int limit = 3072;
            if (Math.max(bounds.outWidth,bounds.outHeight)>limit) {
                bounds.inSampleSize=1;
                while (Math.max(bounds.outWidth,bounds.outHeight)/bounds.inSampleSize>limit)
                    bounds.inSampleSize*=2;
                bounds.inJustDecodeBounds=false;
                android.graphics.Bitmap small = android.graphics.BitmapFactory.decodeFile(image.getPath(),bounds);
                if (small==null) return unavailable();
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                small.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,bytes);
                small.recycle();
                return new WebResourceResponse("image/jpeg",null,new ByteArrayInputStream(bytes.toByteArray()));
            }
            return new WebResourceResponse(MediaCache.imageType(image.getName()), null, 200, "OK",
                    Collections.singletonMap("Cache-Control", "no-store"), new FileInputStream(image));
        } catch (IOException | SecurityException failed) {
            Log.d(PublicSite.LOG, "Image unavailable " + source + ": " + failed.getMessage());
            return unavailable();
        }
    }

    private static WebResourceResponse unavailable() {
        return new WebResourceResponse("text/plain", "UTF-8", 503, "Unavailable",
                Collections.singletonMap("Cache-Control", "no-store"), new ByteArrayInputStream(new byte[0]));
    }

    public final class Bridge {
        @JavascriptInterface public String takeNotification() {
            return pendingNotification.getAndSet("");
        }

        @JavascriptInterface public String saved() {
            return getSharedPreferences("catalog-favorites", MODE_PRIVATE).getString("records", "[]");
        }

        @JavascriptInterface public boolean save(String records) {
            return getSharedPreferences("catalog-favorites", MODE_PRIVATE).edit()
                    .putString("records", records).commit();
        }

        @JavascriptInterface public boolean canVerify() {
            return RequestLimits.needsVerification();
        }

        @JavascriptInterface public void verifyWebsite() {
            runOnUiThread(() -> {
                if (site == null || isDestroyed() || isFinishing()) return;
                Runnable refresh = () -> web.evaluateJavascript("window.websiteVerified()", null);
                if (RequestLimits.needsVerification()) site.verify(MainActivity.this, refresh);
                else refresh.run();
            });
        }

        @JavascriptInterface public void read(String key) {
            if (!CatalogRepository.validKey(key)) return;
            readAsync(key, true).thenAccept(update -> notifyUpdates(update));
        }

        @JavascriptInterface public void checkUpdates(boolean products, boolean articles) {
            readAsync(CatalogRepository.CATALOG, products)
                    .thenAcceptBoth(readAsync(CatalogRepository.NEWS, articles), (catalog, news) -> notifyUpdates(catalog, news));
        }

        @JavascriptInterface public void zoom(String source) {
            if (source == null || !PublicSite.mediaHost(PublicSite.resolve(PublicSite.ORIGIN,source))) return;
            runOnUiThread(() -> {
                internalViewer=true;
                startActivity(new Intent(MainActivity.this,PhotoActivity.class).putExtra("source",source));
            });
        }

        @JavascriptInterface public void brochure(String url) {
            if (url == null || url.length() > 2000 || !PublicSite.mediaHost(PublicSite.resolve(PublicSite.ORIGIN, url))) return;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    startActivity(new Intent(MainActivity.this, BrochureActivity.class).putExtra("brochure", url));
                }
            });
        }
    }

    private CompletableFuture<CatalogRepository.Update> readAsync(String key, boolean requested) {
        if (!requested || !active.add(key)) return CompletableFuture.completedFuture(null);
        return CompletableFuture.supplyAsync(() -> readAndPublish(key), CONTENT_IO);
    }

    private CatalogRepository.Update readAndPublish(String key) {
        CatalogRepository.Update update;
        try {
            update = repository.load(key, previous -> publish(key, previous, true, ""));
        } finally {
            active.remove(key);
        }
        publish(key, update.data, false, update.warning);
        return update;
    }

    private void notifyUpdates(CatalogRepository.Update... updates) {
        for (CatalogRepository.Update update : updates) {
            if (update != null && !update.newItems.isEmpty()) {
                NOTIFICATION_IO.execute(() -> repository.notifyNewItems(updates));
                return;
            }
        }
    }

    private void publish(String key, JSONObject data, boolean loading, String error) {
        String script = "window.catalogUpdate && window.catalogUpdate(" + js(key) + ",JSON.parse("
                + js(data == null ? "null" : data.toString()) + ")," + loading + "," + js(error) + ")";
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) web.evaluateJavascript(script, null);
        });
    }

    private static String js(String value) {
        return JSONObject.quote(value).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
    }

    private void openLink(Uri uri) {
        boolean email = "mailto".equals(uri.getScheme());
        if (!email && !"https".equals(uri.getScheme())) return;
        try {
            Log.i(PublicSite.LOG,"Contact or website: "+uri);
            startActivity(new Intent(email ? Intent.ACTION_SENDTO : Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException unavailable) {
            String value = email ? "info@artredclean.com" : uri.toString();
            new android.app.AlertDialog.Builder(this).setTitle(email ? "Email address" : "Open in your browser")
                    .setMessage(value).setPositiveButton("Copy",(d,i) ->
                        getSystemService(android.content.ClipboardManager.class)
                            .setPrimaryClip(android.content.ClipData.newPlainText("ARTRED",value)))
                    .setNegativeButton("Close",null).show();
        }
    }

    static void applyInsets(View view) {
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                int keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
                v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard));
                return WindowInsets.CONSUMED;
            }
            android.graphics.Rect legacy = new android.graphics.Rect(
                    insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            v.setPadding(legacy.left, legacy.top, legacy.right, legacy.bottom);
            return insets.consumeSystemWindowInsets();
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        web.saveState(out);
        super.onSaveInstanceState(out);
    }

    @Override @SuppressWarnings("deprecation") public void onBackPressed() {
        web.evaluateJavascript("window.catalogBack && window.catalogBack()", handled -> {
            if (!"true".equals(handled)) finish();
        });
    }

    @Override protected void onDestroy() {
        ((FrameLayout) web.getParent()).removeView(web);
        if (site!=null) site.destroy();
        web.destroy();
        super.onDestroy();
    }
}

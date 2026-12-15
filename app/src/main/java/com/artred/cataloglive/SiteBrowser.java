package com.artred.cataloglive;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.ViewGroup;
import android.webkit.*;
import android.widget.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.util.concurrent.*;
import org.json.JSONTokener;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

/** Main-thread, unprivileged browser. Only parsed website data reaches the app UI. */
final class SiteBrowser implements SiteParser.Pages {
    private static final java.util.concurrent.locks.Lock SERIAL =
            new java.util.concurrent.locks.ReentrantLock(true);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WebView browser;
    private CompletableFuture<String> pending;
    private boolean closed, challenge;
    private Dialog dialog;
    private String expected;
    private Runnable resume;
    private TextView status;
    private String started;
    private int generation;

    @SuppressWarnings("SetJavaScriptEnabled")
    SiteBrowser(Context context) {
        browser = new WebView(context);
        WebSettings settings = browser.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setLoadsImagesAutomatically(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(browser,false);
        browser.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !allowed(r);
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                if (allowed(r)) return null;
                return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));
            }
            @Override public void onPageStarted(WebView v,String url,Bitmap icon) {
                started=url;
                generation++;
            }
            @Override public void onReceivedError(WebView v,WebResourceRequest r,WebResourceError e) {
                if (r.isForMainFrame()) fail(new IOException("Website unavailable ("+e.getErrorCode()+")"));
            }
            @Override public void onReceivedHttpError(WebView v,WebResourceRequest r,WebResourceResponse response) {
                if (!r.isForMainFrame()) return;
                if (response.getStatusCode()==429) {
                    String delay = null;
                    java.util.Map<String,String> headers = response.getResponseHeaders();
                    if (headers != null) {
                        for (java.util.Map.Entry<String,String> h : headers.entrySet()) {
                            if ("Retry-After".equalsIgnoreCase(h.getKey())) delay = h.getValue();
                        }
                    }
                    fail(RequestLimits.rateLimited(RequestLimits.page(expected != null ? expected : r.getUrl().toString()), delay));
                } else fail(new IOException("Website HTTP "+response.getStatusCode()));
            }
            @Override public void onPageFinished(WebView v,String url) {
                if (url.equals(started) && url.equals(v.getUrl()) && official(url)) inspect();
            }
        });
    }

    private static boolean official(String url) {
        return url!=null && url.startsWith("https://") && PublicSite.official(PublicSite.resolve(PublicSite.ORIGIN,url));
    }

    private static boolean allowed(WebResourceRequest r) {
        Uri uri=r.getUrl();
        if (!"https".equals(uri.getScheme())) return false;
        URI target=PublicSite.resolve(PublicSite.ORIGIN,uri.toString());
        return PublicSite.official(target) || (!r.isForMainFrame() && target!=null &&
                (PublicSite.mediaHost(target) || "f.goodq.top".equals(target.getHost())));
    }

    @Override public Document read(String url) throws IOException {
        if (!official(url)) throw new IOException("Invalid website URL");
        CompletableFuture<String> result = new CompletableFuture<>();
        try {
            SERIAL.lockInterruptibly();
            try {
                RequestLimits.check(RequestLimits.page(url));
                PublicSite.pace();
                RequestLimits.check(RequestLimits.page(url));
                main.post(() -> {
                    if (closed || result.isDone() || dialog!=null) {
                        result.completeExceptionally(new IOException("Browser unavailable"));
                        return;
                    }
                    pending=result;
                    challenge=false;
                    navigate(url);
                });
                String html=result.get(35,TimeUnit.SECONDS);
                return Jsoup.parse(html,url);
            } finally {
                result.cancel(false);
                main.post(() -> {
                    if (pending==result) {
                        pending=null;
                        if (!closed && !challenge) browser.stopLoading();
                    }
                });
                SERIAL.unlock();
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Website check cancelled");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof IOException) throw (IOException)failed.getCause();
            throw new IOException(failed.getCause());
        } catch (TimeoutException | CancellationException timeout) {
            throw new IOException("Website timed out "+url);
        }
    }

    private void navigate(String url) {
        expected=url;
        started=null;
        generation++;
        Log.i(PublicSite.LOG,"WebView GET "+url);
        browser.loadUrl(url);
    }

    private void fail(IOException e) {
        if (pending!=null) pending.completeExceptionally(e);
        if (dialog!=null) status.setText("Unable to continue. Close and try later.");
    }

    // Never export form values, cookies, script source or challenge HTML.
    private static final String SNAPSHOT =
            "(()=>{if(document.title.trim().toLowerCase()==='security check')return 'VERIFY';"+
            "if(!document.body)return '';"+
            "let copy=document.body.cloneNode(true);"+
            "copy.querySelectorAll('script,style,iframe,noscript,input,textarea,select,button').forEach(n=>n.remove());"+
            "let html=copy.outerHTML;return html.length<2000000?html:''})()";

    private void inspect() {
        if (closed || (dialog==null && (pending==null || pending.isDone()))) return;
        int serial=generation;
        browser.evaluateJavascript(SNAPSHOT, encoded -> {
            if (closed || generation!=serial || !official(browser.getUrl())) return;
            try {
                Object raw=new JSONTokener(encoded==null?"null":encoded).nextValue();
                if (!(raw instanceof String) || ((String)raw).isEmpty()) throw new IOException("Empty website response");
                String html=(String)raw;
                if ("VERIFY".equals(html)) {
                    challenge=true;
                    if (dialog!=null) {
                        status.setText("Complete the website check below.");
                        return;
                    }
                    if (pending!=null && !pending.isDone()) {
                        Log.w(PublicSite.LOG,"Security Check "+expected);
                        fail(RequestLimits.verificationRequired(RequestLimits.page(expected)));
                    }
                    return;
                }
                if (dialog!=null) {
                    if (!html.contains("sub-nav") && !html.contains("qfy_item_post")
                            && !html.contains("product_title") && !html.contains("qfy_title")) {
                        status.setText("Waiting for the website to confirm.");
                        return;
                    }
                    CookieManager.getInstance().flush();
                    RequestLimits.verified();
                    challenge=false;
                    Runnable action=resume;
                    dismiss();
                    action.run();
                } else if (pending!=null && !pending.isDone()) {
                    if (!PublicSite.pageUrl(expected,browser.getUrl()).equals(expected))
                        throw new IOException("Unexpected website redirect");
                    Log.i(PublicSite.LOG,"WebView DOM "+expected);
                    pending.complete(html);
                }
            } catch (Exception e) { fail(new IOException("Cannot read website page",e)); }
        });
    }

    void verify(Activity host,Runnable after) {
        if (closed || dialog!=null || !RequestLimits.needsVerification()) return;
        resume=after;
        dialog=new Dialog(host,android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout panel=new LinearLayout(host);
        panel.setOrientation(LinearLayout.VERTICAL);
        MainActivity.applyInsets(panel);
        LinearLayout bar=new LinearLayout(host);
        Button close=new Button(host);
        close.setText("Close");
        close.setOnClickListener(v -> dismiss());
        Button check=new Button(host);
        check.setText("Check again");
        check.setOnClickListener(v -> inspect());
        TextView name=new TextView(host);
        name.setText(PublicSite.HOST);
        name.setGravity(android.view.Gravity.CENTER);
        bar.addView(close);
        bar.addView(name,new LinearLayout.LayoutParams(0,-1,1));
        bar.addView(check);
        panel.addView(bar);
        status=new TextView(host);
        status.setPadding(24,20,24,20);
        status.setText("Complete the website check below.");
        panel.addView(status);
        panel.addView(browser,new LinearLayout.LayoutParams(-1,0,1));
        dialog.setContentView(panel);
        dialog.setOnCancelListener(d -> dismiss());
        dialog.show();
        browser.getSettings().setLoadsImagesAutomatically(true);
        if (!challenge || !official(browser.getUrl())) navigate(PublicSite.ORIGIN+"/");
    }

    private void dismiss() {
        if (dialog==null) return;
        generation++;
        ((ViewGroup)browser.getParent()).removeView(browser);
        browser.getSettings().setLoadsImagesAutomatically(false);
        dialog.dismiss();
        dialog=null;
        resume=null;
        status=null;
    }

    void destroy() {
        closed=true;
        dismiss();
        fail(new IOException("Website browser closed"));
        browser.stopLoading();
        browser.destroy();
    }
}

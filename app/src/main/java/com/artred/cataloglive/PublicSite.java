package com.artred.cataloglive;

import android.net.Network;
import android.util.Log;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

final class PublicSite {
    static final String HOST = "www.artredclean.com";
    static final String ORIGIN = "https://" + HOST;
    static final String LOG = "ArtredLive";
    private static final int HTML_LIMIT = 2 * 1024 * 1024;

    private PublicSite() {}

    static URI resolve(String base, String ref) {
        if (ref == null || ref.trim().isEmpty()) return null;
        try {
            String target = ref.trim().replace(" ", "%20");
            // URI.resolve treats a query-only reference like a sibling path on a slashless URL.
            URI uri = (target.startsWith("?")
                    ? URI.create(base.split("[?#]", 2)[0] + target)
                    : URI.create(base).resolve(target)).normalize();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)) return null;
            if (uri.getRawFragment() == null) return uri;
            return URI.create(uri.toASCIIString().split("#", 2)[0]);
        } catch (IllegalArgumentException badUrl) {
            return null;
        }
    }

    static boolean official(URI uri) {
        return uri != null && (HOST.equalsIgnoreCase(uri.getHost())
                || "artredclean.com".equalsIgnoreCase(uri.getHost()));
    }

    static boolean mediaHost(URI uri) {
        if (uri == null) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return official(uri) || host.equals("cdn-s.goodq.top") || host.equals("fcdn.goodq.top");
    }

    static String contentUrl(String base, String href) {
        URI uri = resolve(base, href);
        if (!official(uri)) return "";
        return pageUrl(base,href);
    }

    static String pageUrl(String base, String href) {
        URI uri = resolve(base, href);
        if (!official(uri)) return "";
        return ORIGIN + uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
    }

    static String mediaUrl(String base, String ref) {
        URI uri = resolve(base, ref);
        return mediaHost(uri) ? uri.toASCIIString() : "";
    }

    static Document html(String url) throws IOException {
        return html(url, null);
    }

    // The activity, image loader and JobService share this per-install cooldown.
    private static volatile android.content.SharedPreferences limits;
    static void init(android.content.Context context) {
        limits = context.getApplicationContext().getSharedPreferences("website-limits",0);
    }
    static final class Paused extends IOException {
        Paused(long until) {
            super("Website verification required or request limit reached. Requests paused until " +
                    new java.text.SimpleDateFormat("HH:mm", Locale.US).format(new java.util.Date(until)) + ".");
        }
    }
    static void checkPause() throws Paused {
        if (limits == null) return;
        long until = limits.getLong("pausedUntil",0);
        if (until > System.currentTimeMillis()) throw new Paused(until);
    }
    static void pause() throws Paused {
        long until = System.currentTimeMillis() + 60 * 60_000L;
        if (limits != null) limits.edit().putLong("pausedUntil",until).commit();
        Log.w(LOG, "Verification detected. Pausing website requests for one hour.");
        throw new Paused(until);
    }

    // Serialize HTML reads, including the response check, so queued reads can stop.

    private static long nextRequest;
    private static synchronized void pace() throws InterruptedIOException {
        long wait = nextRequest - android.os.SystemClock.elapsedRealtime();
        if (wait>0) try { Thread.sleep(wait); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Request cancelled");
        }
        nextRequest = android.os.SystemClock.elapsedRealtime() + 2500;
    }

    static synchronized Document html(String url, Network network) throws IOException {
        checkPause();
        pace();
        HttpsURLConnection connection = open(url, "text/html,application/xhtml+xml", false, network);
        try {
            String type = mime(connection);
            if (!"text/html".equals(type) && !"application/xhtml+xml".equals(type)) {
                throw invalid(url, "Expected HTML");
            }
            try (java.io.InputStream input = connection.getInputStream();
                 java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1;) {
                    checkInterrupted();
                    if (output.size() + count > HTML_LIMIT) throw invalid(url, "HTML size limit exceeded");
                    output.write(buffer, 0, count);
                }
                Document doc = Jsoup.parse(new String(output.toByteArray(), StandardCharsets.UTF_8),
                        connection.getURL().toExternalForm());
                if ("Security Check".equalsIgnoreCase(doc.title()))
                    pause();
                return doc;
            }
        } catch (java.net.SocketTimeoutException timeout) {
            throw new IOException("Read timed out " + url, timeout);
        } finally {
            connection.disconnect();
        }
    }

    static HttpsURLConnection open(String url, String accept, boolean media, Network network) throws IOException {
        URI uri = resolve(ORIGIN, url);
        for (int redirects = 0; redirects <= 5; redirects++) {
            checkInterrupted();
            checkPause();
            if (!(media ? mediaHost(uri) : official(uri))) throw new IOException("Unsupported HTTPS URL " + url);
            HttpsURLConnection connection = (HttpsURLConnection) (network == null
                    ? uri.toURL().openConnection() : network.openConnection(uri.toURL()));
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(8000);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", accept);
            boolean handedOff = false;
            try {
                int status = connection.getResponseCode();
                if (!media || status != 200) Log.i(LOG, "HTTP " + status + " " + uri);
                if (status == 429) pause();
                if (status == 200) {
                    handedOff = true;
                    return connection;
                }
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    uri = resolve(uri.toASCIIString(), connection.getHeaderField("Location"));
                    continue;
                }
                throw new IOException("HTTP " + status + " " + uri);
            } catch (java.net.SocketTimeoutException timeout) {
                throw new IOException("Request timed out " + uri, timeout);
            } finally {
                if (!handedOff) connection.disconnect();
            }
        }
        throw new IOException("Too many redirects " + url);
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Website check interrupted.");
    }

    static String mime(HttpsURLConnection connection) {
        String type = connection.getContentType();
        return type == null ? "" : type.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    static IOException invalid(String url, String reason) {
        return new IOException(reason + " (HTTP 200) " + url);
    }
}

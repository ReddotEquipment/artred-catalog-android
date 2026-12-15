package com.artred.cataloglive;

import android.net.Network;
import android.util.AtomicFile;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;

final class MediaCache {
    private static final Object[] LOCKS = new Object[32];
    static {
        for (int i = 0; i < LOCKS.length; i++) LOCKS[i] = new Object();
    }

    private final File folder;
    private final Network network;

    MediaCache(File cacheDirectory) {
        this(cacheDirectory, null);
    }

    MediaCache(File cacheDirectory, Network network) {
        folder = new File(cacheDirectory, "public-media-v1");
        this.network = network;
    }

    File get(String target, boolean pdf) throws IOException {
        URI uri = PublicSite.resolve(PublicSite.ORIGIN, target);
        if (!PublicSite.mediaHost(uri)) throw new IOException("Unsupported media URL");
        String path = uri.getPath().toLowerCase(Locale.ROOT);
        if (pdf && !path.endsWith(".pdf")) throw new IOException("Invalid PDF link");
        String fallbackType = imageType(path);
        if (!pdf && fallbackType.isEmpty()) throw new IOException("Unsupported image format");
        String sourceKey = uri.toASCIIString().replaceFirst("[?]auth_key=[^&]+$", "");
        String key = CatalogRepository.digest(sourceKey);
        String extension = path.substring(path.lastIndexOf('.'));
        File file = new File(folder, key + extension);
        synchronized (LOCKS[(key.hashCode() & Integer.MAX_VALUE) % LOCKS.length]) {
            if (file.isFile() && file.length() > 0) return file;
            download(uri.toASCIIString(), file, pdf);
        }
        return file;
    }

    private void download(String url, File file, boolean pdf) throws IOException {
        String accept = pdf ? "application/pdf" : "image/avif,image/webp,image/png,image/jpeg,image/gif,image/*";
        int limit = pdf ? 48 * 1024 * 1024 : 16 * 1024 * 1024;
        HttpsURLConnection connection = PublicSite.open(url, accept, network);
        AtomicFile atomic = new AtomicFile(file);
        try {
            String type = PublicSite.mime(connection);
            if ("text/html".equals(type)) {
                try (InputStream in = connection.getInputStream()) {
                    byte[] header = new byte[8192];
                    int n=0, count;
                    while (n<header.length && (count=in.read(header,n,header.length-n))>0) n+=count;
                    if (new String(header,0,n,java.nio.charset.StandardCharsets.UTF_8)
                            .toLowerCase(Locale.US).contains("<title>security check</title>"))
                        throw RequestLimits.verificationRequired(RequestLimits.Scope.MEDIA);
                }
                throw PublicSite.invalid(url,"Unexpected HTML response");
            }
            if (!pdf && !type.matches("image/(jpeg|jpg|png|webp|gif|avif|bmp)") && !"application/octet-stream".equals(type)) {
                throw PublicSite.invalid(url, "Unexpected image response");
            }
            try (BufferedInputStream input = new BufferedInputStream(connection.getInputStream())) {
                input.mark(16);
                if (pdf && (input.read() != '%' || input.read() != 'P' || input.read() != 'D'
                        || input.read() != 'F' || input.read() != '-')) {
                    throw PublicSite.invalid(url, "Invalid PDF response");
                }
                input.reset();
                FileOutputStream output = atomic.startWrite();
                try {
                    byte[] buffer = new byte[16384];
                    int size = 0;
                    for (int count; (count = input.read(buffer)) != -1;) {
                        if ((size += count) > limit) throw new IOException("Media size limit exceeded " + url);
                        output.write(buffer, 0, count);
                    }
                    if (size == 0) throw new IOException("Empty media response " + url);
                    atomic.finishWrite(output);
                    if (pdf) Log.i(PublicSite.LOG, "PDF HTTP 200 bytes=" + size + " " + url);
                } catch (IOException failed) {
                    atomic.failWrite(output);
                    throw failed;
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    static String imageType(String path) {
        if (path.endsWith(".jpg") || path.endsWith(".jpeg")) return "image/jpeg";
        if (path.endsWith(".png")) return "image/png";
        if (path.endsWith(".webp")) return "image/webp";
        if (path.endsWith(".gif")) return "image/gif";
        if (path.endsWith(".avif")) return "image/avif";
        if (path.endsWith(".bmp")) return "image/bmp";
        return "";
    }
}

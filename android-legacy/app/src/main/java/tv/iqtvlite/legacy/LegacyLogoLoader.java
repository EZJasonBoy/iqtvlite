package tv.iqtvlite.legacy;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 低内存台标加载器（Android 4.2+ 友好：2MB LRU 内存缓存 + 磁盘缓存 + 96px 二次采样）。
 */
public final class LegacyLogoLoader {
    public static final String DEFAULT_LOGO_BASE_URL = "https://logo.laobaitv.net/";
    private static final int MAX_DIM_PX = 96;
    private static final int MAX_LOGO_BYTES = 2 * 1024 * 1024;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final File diskDir;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Set<String> inFlight = Collections.synchronizedSet(new HashSet<String>());
    private final Set<String> failedUrls = Collections.synchronizedSet(new HashSet<String>());
    private final LruCache<String, Bitmap> memCache = new LruCache<String, Bitmap>(2 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    public LegacyLogoLoader(Context ctx) {
        diskDir = new File(ctx.getApplicationContext().getCacheDir(), "logos");
        if (!diskDir.exists()) {
            diskDir.mkdirs();
        }
    }

    public static String defaultLogoUrlForTitle(String channelTitle) {
        if (channelTitle == null) return "";
        String cleaned = channelTitle
            .replaceAll("\\[[^\\]]*\\]", "")
            .replaceAll("\\((?:\\d+[pP]|4[Kk]|HD|SD|FHD|UHD|蓝光|超清|高清|标清)\\)", "")
            .replace('/', ' ')
            .replaceAll("\\s+", " ")
            .trim();
        if (cleaned.isEmpty()) return "";
        try {
            return DEFAULT_LOGO_BASE_URL + java.net.URLEncoder.encode(cleaned, "UTF-8").replace("+", "%20");
        } catch (Exception ignored) {
            return "";
        }
    }

    public void load(final ImageView target, final String url) {
        load(target, url, null, null);
    }

    public void load(final ImageView target, final String url, final View fallback) {
        load(target, url, fallback, null);
    }

    public void load(final ImageView target, final String url, final View fallback, final String channelTitle) {
        if (target == null) return;
        String explicit = url == null ? "" : url.trim();
        final String fallbackUrl = defaultLogoUrlForTitle(channelTitle);
        final String clean = !explicit.isEmpty() ? explicit : fallbackUrl;
        if (clean.isEmpty()) {
            target.setTag(null);
            target.setImageDrawable(null);
            target.setVisibility(View.GONE);
            if (fallback != null) fallback.setVisibility(View.VISIBLE);
            return;
        }
        target.setTag(clean);
        Bitmap cached = memCache.get(clean);
        if (cached == null && !fallbackUrl.isEmpty() && !fallbackUrl.equals(clean)) {
            cached = memCache.get(fallbackUrl);
        }
        if (cached != null) {
            target.setImageBitmap(cached);
            target.setVisibility(View.VISIBLE);
            if (fallback != null) fallback.setVisibility(View.GONE);
            return;
        }
        target.setImageDrawable(null);
        target.setVisibility(View.INVISIBLE);
        if (fallback != null) fallback.setVisibility(View.VISIBLE);

        if (!inFlight.add(clean)) {
            executor.submit(new Runnable() {
                @Override
                public void run() {
                    final Bitmap retry = loadFromDisk(clean);
                    if (retry != null) {
                        memCache.put(clean, retry);
                        postIfMatching(target, clean, retry, fallback);
                    }
                }
            });
            return;
        }

        executor.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    Bitmap bmp = loadFromDisk(clean);
                    if (bmp == null && !failedUrls.contains(clean) && (clean.startsWith("http://") || clean.startsWith("https://"))) {
                        bmp = fetchAndCache(clean);
                        if (bmp == null) failedUrls.add(clean);
                    }
                    if (bmp == null && !fallbackUrl.isEmpty() && !fallbackUrl.equals(clean)) {
                        bmp = loadFromDisk(fallbackUrl);
                        if (bmp == null && !failedUrls.contains(fallbackUrl)) {
                            bmp = fetchAndCache(fallbackUrl);
                            if (bmp == null) failedUrls.add(fallbackUrl);
                        }
                        if (bmp != null) memCache.put(fallbackUrl, bmp);
                    }
                    if (bmp != null) {
                        memCache.put(clean, bmp);
                        postIfMatching(target, clean, bmp, fallback);
                    } else {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (clean.equals(target.getTag())) {
                                    target.setVisibility(View.GONE);
                                    if (fallback != null) fallback.setVisibility(View.VISIBLE);
                                }
                            }
                        });
                    }
                } finally {
                    inFlight.remove(clean);
                }
            }
        });
    }

    private void postIfMatching(final ImageView target, final String url, final Bitmap bmp, final View fallback) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (url.equals(target.getTag())) {
                    target.setImageBitmap(bmp);
                    target.setVisibility(View.VISIBLE);
                    if (fallback != null) fallback.setVisibility(View.GONE);
                }
            }
        });
    }

    private Bitmap loadFromDisk(String url) {
        File file = cacheFileFor(url);
        if (!file.isFile() || file.length() <= 0 || file.length() > 2 * 1024 * 1024) return null;
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(file);
            byte[] data = readBytes(fis);
            return decodeSampled(data);
        } catch (Exception ignored) {
            return null;
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignored) {}
        }
    }

    private Bitmap fetchAndCache(String url) {
        Response resp = null;
        try {
            Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", "IQTVLiteLegacy/1.0")
                .build();
            resp = LegacyHttpClient.get().newCall(req).execute();
            if (!resp.isSuccessful() || resp.body() == null) return null;
            if (resp.body().contentLength() > MAX_LOGO_BYTES) return null;
            byte[] data = readBytes(resp.body().byteStream());
            if (data.length == 0) return null;
            Bitmap bmp = decodeSampled(data);
            if (bmp == null) return null;
            File out = cacheFileFor(url);
            FileOutputStream fos = null;
            try {
                fos = new FileOutputStream(out);
                fos.write(data);
            } catch (Exception ignored) {
            } finally {
                if (fos != null) try { fos.close(); } catch (Exception ignored) {}
            }
            return bmp;
        } catch (Exception ignored) {
            return null;
        } finally {
            if (resp != null) resp.close();
        }
    }

    private static Bitmap decodeSampled(byte[] data) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sample = 1;
        while ((bounds.outWidth / sample) > MAX_DIM_PX * 2 || (bounds.outHeight / sample) > MAX_DIM_PX * 2) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    private File cacheFileFor(String url) {
        return new File(diskDir, sha1(url) + ".img");
    }

    private static String sha1(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(input.getBytes(UTF8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    static byte[] readBytes(InputStream is) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) {
            if (n > MAX_LOGO_BYTES - baos.size()) throw new IOException("Logo exceeds 2 MiB");
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    public void clearCache() {
        memCache.evictAll();
        executor.submit(new Runnable() {
            @Override
            public void run() {
                File[] files = diskDir.listFiles();
                if (files == null) return;
                for (File f : files) {
                    if (f != null) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
        });
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}

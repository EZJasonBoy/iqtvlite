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
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 低内存台标加载器（Android 4.2+ 友好：2MB LRU 内存缓存 + 16MB 有界原子磁盘缓存 + 96px 二次采样 + OOM 防护）。
 */
public final class LegacyLogoLoader {
    public static final String DEFAULT_LOGO_BASE_URL = "https://logo.laobaitv.net/";
    private static final int MAX_DIM_PX = 96;
    private static final int MAX_LOGO_BYTES = 2 * 1024 * 1024;
    private static final long MAX_DISK_BYTES = 16L * 1024L * 1024L;
    private static final long NEGATIVE_CACHE_TTL_NS = 10L * 60L * 1_000_000_000L;
    private static final int MAX_FAILED_URLS = 512;
    private static final int PRUNE_EVERY_WRITES = 20;
    private static final long STALE_TMP_AGE_MS = 120_000L;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static final class PendingTarget {
        final WeakReference<ImageView> imageRef;
        final WeakReference<View> fallbackRef;

        PendingTarget(ImageView image, View fallback) {
            this.imageRef = new WeakReference<ImageView>(image);
            this.fallbackRef = new WeakReference<View>(fallback);
        }
    }

    private final File diskDir;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Object inFlightLock = new Object();
    private final Map<String, List<PendingTarget>> inFlight = new HashMap<String, List<PendingTarget>>();
    private final Object failedLock = new Object();
    private final Map<String, Long> failedUrls = new LinkedHashMap<String, Long>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > MAX_FAILED_URLS;
        }
    };
    private final AtomicLong tmpSeq = new AtomicLong(0L);
    private final AtomicInteger writeCount = new AtomicInteger(0);
    private final AtomicBoolean pruning = new AtomicBoolean(false);
    private volatile boolean shutDown = false;

    private final LruCache<String, Bitmap> memCache = new LruCache<String, Bitmap>(2 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    public LegacyLogoLoader(Context ctx) {
        diskDir = new File(ctx.getApplicationContext().getCacheDir(), "logos");
        if (!diskDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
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
        if (target == null || shutDown) return;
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

        // 等待队列合并同 URL 并发加载：避免丢回调与并发读半截磁盘文件
        boolean leader;
        synchronized (inFlightLock) {
            List<PendingTarget> waiters = inFlight.get(clean);
            if (waiters != null) {
                waiters.add(new PendingTarget(target, fallback));
                leader = false;
            } else {
                waiters = new ArrayList<PendingTarget>(2);
                waiters.add(new PendingTarget(target, fallback));
                inFlight.put(clean, waiters);
                leader = true;
            }
        }
        if (!leader) return;

        try {
            executor.submit(new Runnable() {
                @Override
                public void run() {
                    Bitmap result = null;
                    try {
                        if (shutDown) return;
                        Bitmap bmp = loadFromDisk(clean);
                        if (bmp == null && !isRecentlyFailed(clean)
                            && (clean.startsWith("http://") || clean.startsWith("https://"))) {
                            bmp = fetchAndCache(clean);
                            if (bmp == null) markFailed(clean);
                        }
                        if (bmp == null && !fallbackUrl.isEmpty() && !fallbackUrl.equals(clean)) {
                            bmp = loadFromDisk(fallbackUrl);
                            if (bmp == null && !isRecentlyFailed(fallbackUrl)) {
                                bmp = fetchAndCache(fallbackUrl);
                                if (bmp == null) markFailed(fallbackUrl);
                            }
                            if (bmp != null) memCache.put(fallbackUrl, bmp);
                        }
                        if (bmp != null) {
                            memCache.put(clean, bmp);
                            result = bmp;
                        }
                    } catch (OutOfMemoryError oom) {
                        memCache.evictAll();
                        result = null;
                    } finally {
                        List<PendingTarget> waiters;
                        synchronized (inFlightLock) {
                            waiters = inFlight.remove(clean);
                        }
                        if (!shutDown && waiters != null) {
                            deliverToWaiters(waiters, clean, result);
                        }
                    }
                }
            });
        } catch (Exception ignored) {
            synchronized (inFlightLock) {
                inFlight.remove(clean);
            }
        }
    }

    private void deliverToWaiters(final List<PendingTarget> waiters, final String url, final Bitmap bmp) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (shutDown) return;
                for (int i = 0; i < waiters.size(); i++) {
                    PendingTarget pt = waiters.get(i);
                    ImageView target = pt.imageRef.get();
                    View fallback = pt.fallbackRef.get();
                    if (target == null || !url.equals(target.getTag())) continue;
                    if (bmp != null && !bmp.isRecycled()) {
                        target.setImageBitmap(bmp);
                        target.setVisibility(View.VISIBLE);
                        if (fallback != null) fallback.setVisibility(View.GONE);
                    } else {
                        target.setVisibility(View.GONE);
                        if (fallback != null) fallback.setVisibility(View.VISIBLE);
                    }
                }
            }
        });
    }

    private boolean isRecentlyFailed(String url) {
        synchronized (failedLock) {
            Long ts = failedUrls.get(url);
            if (ts == null) return false;
            if ((System.nanoTime() - ts) < NEGATIVE_CACHE_TTL_NS) return true;
            failedUrls.remove(url);
            return false;
        }
    }

    private void markFailed(String url) {
        synchronized (failedLock) {
            failedUrls.put(url, System.nanoTime());
        }
    }

    private Bitmap loadFromDisk(String url) {
        File file = cacheFileFor(url);
        if (!file.isFile() || file.length() <= 0 || file.length() > MAX_LOGO_BYTES) return null;
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(file);
            byte[] data = readBytes(fis);
            return decodeSampled(data);
        } catch (OutOfMemoryError oom) {
            memCache.evictAll();
            return null;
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
            writeAtomically(cacheFileFor(url), data, tmpSeq.incrementAndGet());
            maybePruneDisk();
            return bmp;
        } catch (OutOfMemoryError oom) {
            memCache.evictAll();
            return null;
        } catch (Exception ignored) {
            return null;
        } finally {
            if (resp != null) resp.close();
        }
    }

    static boolean writeAtomically(File target, byte[] data, long seq) {
        if (target == null || data == null) return false;
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        File tmp = new File(parent, target.getName() + "." + seq + ".tmp");
        FileOutputStream fos = null;
        boolean ok = false;
        try {
            fos = new FileOutputStream(tmp);
            fos.write(data);
            fos.flush();
            fos.close();
            fos = null;
            if (tmp.renameTo(target)) {
                ok = true;
            } else {
                if (target.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                }
                ok = tmp.renameTo(target);
            }
        } catch (Exception ignored) {
            ok = false;
        } finally {
            if (fos != null) try { fos.close(); } catch (Exception ignored) {}
            if (!ok && tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
        return ok;
    }

    private void maybePruneDisk() {
        if (writeCount.incrementAndGet() % PRUNE_EVERY_WRITES != 0) return;
        if (!pruning.compareAndSet(false, true)) return;
        try {
            pruneDiskDir(diskDir, MAX_DISK_BYTES, STALE_TMP_AGE_MS, System.currentTimeMillis());
        } finally {
            pruning.set(false);
        }
    }

    static long pruneDiskDir(File dir, long maxBytes, long staleTmpAgeMs, long nowMs) {
        if (dir == null || !dir.isDirectory()) return 0L;
        File[] all = dir.listFiles();
        if (all == null || all.length == 0) return 0L;
        List<File> images = new ArrayList<File>(all.length);
        long total = 0L;
        for (File f : all) {
            if (f == null || !f.isFile()) continue;
            String name = f.getName();
            if (name.endsWith(".tmp")) {
                long mod = f.lastModified();
                if (staleTmpAgeMs <= 0L || (mod > 0L && (nowMs - mod) >= staleTmpAgeMs)) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
                continue;
            }
            images.add(f);
            total += f.length();
        }
        if (total <= maxBytes) return 0L;
        File[] sorted = images.toArray(new File[0]);
        Arrays.sort(sorted, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long la = a.lastModified();
                long lb = b.lastModified();
                return la < lb ? -1 : (la == lb ? 0 : 1);
            }
        });
        long reclaimed = 0L;
        for (File f : sorted) {
            if (total <= maxBytes) break;
            long len = f.length();
            if (f.delete()) {
                total -= len;
                reclaimed += len;
            }
        }
        return reclaimed;
    }

    private Bitmap decodeSampled(byte[] data) {
        try {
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
        } catch (OutOfMemoryError oom) {
            memCache.evictAll();
            return null;
        }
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
        synchronized (failedLock) {
            failedUrls.clear();
        }
        if (shutDown) return;
        try {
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
        } catch (Exception ignored) {
        }
    }

    public void shutdown() {
        shutDown = true;
        mainHandler.removeCallbacksAndMessages(null);
        synchronized (inFlightLock) {
            inFlight.clear();
        }
        synchronized (failedLock) {
            failedUrls.clear();
        }
        memCache.evictAll();
        executor.shutdownNow();
    }
}

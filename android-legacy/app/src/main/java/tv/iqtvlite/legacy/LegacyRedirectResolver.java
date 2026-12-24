package tv.iqtvlite.legacy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 极简版链式 301/302/303/307/308 重定向解析器（兼容 API 17 / Android 4.2+）。
 *
 * 老安卓系统原生 MediaPlayer 在面对 HTTP↔HTTPS 跨协议 302、多跳链式跳转、或依赖自定义 UA/Referer/Cookie 的
 * `.php` 代理地址时经常丢头或直接报错。本类使用共享 OkHttpClient 逐跳显式携带全部请求头并合并 Set-Cookie，
 * 优先使用 HEAD 探测（避免白耗单连接直播源的一次性 token），仅在服务端拒绝 HEAD 时回退带 Range 的 GET，
 * 追到最终真实播放地址（含 rtsp:// 等非 HTTP 跳转）后交由 MediaPlayer 播放。
 */
public final class LegacyRedirectResolver {
    public static final int MAX_HOPS = 8;

    private static final AtomicReference<Call> ACTIVE_CALL = new AtomicReference<Call>(null);

    private static final class SharedRedirectClient {
        static final OkHttpClient CLIENT = LegacyHttpClient.get().newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build();
    }

    public static final class Result {
        public final String url;
        public final Map<String, String> headers;
        public final int hops;

        public Result(String url, Map<String, String> headers, int hops) {
            this.url = url;
            this.headers = Collections.unmodifiableMap(new LinkedHashMap<String, String>(headers));
            this.hops = hops;
        }
    }

    private LegacyRedirectResolver() {}

    /** 切台时立即取消前一次尚未返回的重定向探测，避免旧请求堆积与晚到回调。 */
    public static void cancelPending() {
        Call prev = ACTIVE_CALL.getAndSet(null);
        if (prev != null) {
            try { prev.cancel(); } catch (Exception ignored) {}
        }
    }

    /** 对非标准媒体后缀的 HTTP/HTTPS 地址（如 `.php`、无后缀跳转代理）提前解析链式 302。 */
    public static boolean shouldPreResolve(String url) {
        if (url == null) return false;
        String low = url.trim().toLowerCase(Locale.US);
        if (!low.startsWith("http://") && !low.startsWith("https://")) {
            return false;
        }
        int q = low.indexOf('?');
        int h = low.indexOf('#');
        int end = low.length();
        if (q >= 0 && q < end) end = q;
        if (h >= 0 && h < end) end = h;
        String path = low.substring(0, end);
        return !(path.endsWith(".m3u8")
            || path.endsWith(".ts")
            || path.endsWith(".mp4")
            || path.endsWith(".flv")
            || path.endsWith(".mkv")
            || path.endsWith(".mp3")
            || path.endsWith(".aac"));
    }

    public static Result resolve(String initialUrl, Map<String, String> initialHeaders) {
        return resolveWithClient(SharedRedirectClient.CLIENT, initialUrl, initialHeaders, MAX_HOPS);
    }

    /** 供单测注入自定义 OkHttpClient 验证链式 302、HEAD→GET 回退、非 HTTP 跳转与 Cookie 传递。 */
    static Result resolveWithClient(
        OkHttpClient client,
        String initialUrl,
        Map<String, String> initialHeaders,
        int maxHops
    ) {
        Map<String, String> workingHeaders = new LinkedHashMap<String, String>();
        if (initialHeaders != null) {
            for (Map.Entry<String, String> e : initialHeaders.entrySet()) {
                String k = LegacyHeaders.sanitizeHeaderName(e.getKey());
                String v = LegacyHeaders.sanitizeHeaderValue(e.getValue());
                if (!k.isEmpty() && !v.isEmpty()) {
                    workingHeaders.put(k, v);
                }
            }
        }
        if (initialUrl == null || initialUrl.trim().isEmpty()) {
            return new Result("", workingHeaders, 0);
        }
        String currentUrl = initialUrl.trim();
        int hops = 0;
        int limit = Math.max(1, maxHops);

        for (int i = 0; i < limit; i++) {
            HttpUrl parsed = HttpUrl.parse(currentUrl);
            if (parsed == null) break;
            String nextLocation = probeSingleHop(client, parsed, workingHeaders);
            if (nextLocation == null || nextLocation.isEmpty()) {
                break;
            }
            if (isDirectNonHttpStream(nextLocation)) {
                currentUrl = nextLocation;
                hops++;
                break;
            }
            HttpUrl next = parsed.resolve(nextLocation);
            if (next == null) {
                break;
            }
            String nextStr = next.toString();
            if (nextStr.equals(currentUrl)) {
                break;
            }
            currentUrl = nextStr;
            hops++;
        }
        return new Result(currentUrl, workingHeaders, hops);
    }

    private static String probeSingleHop(
        OkHttpClient client,
        HttpUrl url,
        Map<String, String> workingHeaders
    ) {
        // 优先 HEAD：若为 302 直接拿到 Location；若为 200 直链不拉流也不白耗单连接 token。
        HopOutcome headOutcome = executeHop(client, url, workingHeaders, true);
        if (headOutcome.redirectLocation != null) {
            return headOutcome.redirectLocation;
        }
        if (headOutcome.shouldFallbackToGet) {
            HopOutcome getOutcome = executeHop(client, url, workingHeaders, false);
            return getOutcome.redirectLocation;
        }
        return null;
    }

    private static final class HopOutcome {
        final String redirectLocation;
        final boolean shouldFallbackToGet;

        HopOutcome(String redirectLocation, boolean shouldFallbackToGet) {
            this.redirectLocation = redirectLocation;
            this.shouldFallbackToGet = shouldFallbackToGet;
        }
    }

    private static HopOutcome executeHop(
        OkHttpClient client,
        HttpUrl url,
        Map<String, String> workingHeaders,
        boolean useHead
    ) {
        Request.Builder rb = new Request.Builder().url(url);
        if (useHead) {
            rb.head();
        } else {
            rb.get().header("Range", "bytes=0-0");
        }
        for (Map.Entry<String, String> e : workingHeaders.entrySet()) {
            String k = LegacyHeaders.sanitizeHeaderName(e.getKey());
            String v = LegacyHeaders.sanitizeHeaderValue(e.getValue());
            if (!k.isEmpty() && !v.isEmpty()) {
                rb.header(k, v);
            }
        }
        Call call = client.newCall(rb.build());
        Call prev = ACTIVE_CALL.getAndSet(call);
        if (prev != null && prev != call) {
            try { prev.cancel(); } catch (Exception ignored) {}
        }
        Response resp = null;
        try {
            resp = call.execute();
            mergeSetCookies(resp.headers("Set-Cookie"), workingHeaders);
            int code = resp.code();
            if (isRedirectCode(code)) {
                String loc = resp.header("Location");
                return new HopOutcome(loc == null ? null : loc.trim(), false);
            }
            boolean fallback = useHead && (code == 400 || code == 403 || code == 405 || code == 501);
            return new HopOutcome(null, fallback);
        } catch (Exception ignored) {
            return new HopOutcome(null, useHead && !call.isCanceled());
        } finally {
            ACTIVE_CALL.compareAndSet(call, null);
            if (resp != null) {
                try { resp.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static boolean isDirectNonHttpStream(String location) {
        String low = location.toLowerCase(Locale.US);
        return low.startsWith("rtsp://")
            || low.startsWith("rtsps://")
            || low.startsWith("rtp://")
            || low.startsWith("udp://")
            || low.startsWith("mms://")
            || low.startsWith("rtmp://");
    }

    private static boolean isRedirectCode(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    static void mergeSetCookies(List<String> setCookies, Map<String, String> headers) {
        if (setCookies == null || setCookies.isEmpty()) return;
        Map<String, String> cookieMap = new LinkedHashMap<String, String>();
        String existing = headers.get("Cookie");
        if (existing != null && !existing.trim().isEmpty()) {
            for (String part : existing.split(";")) {
                int eq = part.indexOf('=');
                if (eq > 0) {
                    String k = part.substring(0, eq).trim();
                    String v = part.substring(eq + 1).trim();
                    if (!k.isEmpty()) cookieMap.put(k, v);
                }
            }
        }
        for (String sc : setCookies) {
            if (sc == null) continue;
            int semi = sc.indexOf(';');
            String pair = (semi >= 0 ? sc.substring(0, semi) : sc).trim();
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = pair.substring(0, eq).trim();
                String v = pair.substring(eq + 1).trim();
                if (!k.isEmpty()) cookieMap.put(k, v);
            }
        }
        if (!cookieMap.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : cookieMap.entrySet()) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            String sanitized = LegacyHeaders.sanitizeHeaderValue(sb.toString());
            if (!sanitized.isEmpty()) {
                headers.put("Cookie", sanitized);
            }
        }
    }
}

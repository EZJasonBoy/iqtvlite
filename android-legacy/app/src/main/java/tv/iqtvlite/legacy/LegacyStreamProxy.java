package tv.iqtvlite.legacy;

import fi.iki.elonen.NanoHTTPD;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 本地回环 HTTPS/HLS → HTTP 透明流式代理（兼容 Android 4.2+）。
 *
 * 老安卓系统原生 MediaPlayer 底层 C++ OpenSSL 不支持 TLS 1.3/现代套件/SNI，
 * 通过本代理将 `https://` 视频流（及需透传自定义头/HTTPS 跳转的 HLS 清单与分片）经由
 * `LegacyHttpClient`（Conscrypt TLS 1.3）拉取后以本地 HTTP 流喂给 MediaPlayer：
 * - 分离「清单池 (256)」与「分片池 (1024)」并按 `(url, headers)` 去重，杜绝长 HLS/DVR 驱逐根清单 404；
 * - 严格 2 MiB 流式清单上限，消除 `Content-Length == -1` chunked 响应 OOM；
 * - 支持 `.php` 等无后缀响应前段 `#EXTM3U` 嗅探、大小写/单引号 `URI=` 重写与上游 `Set-Cookie` 透传；
 * - 代理链接带 `.m3u8`/`.ts` 路径后缀提示，并支持切台取消上游请求与退出 `stop()` 释放端口。
 */
public final class LegacyStreamProxy {
    static final int MAX_PLAYLIST_ENTRIES = 256;
    static final int MAX_SEGMENT_ENTRIES = 1024;
    static final int MAX_PLAYLIST_BYTES = 2 * 1024 * 1024;
    private static final int SNIFF_BYTES = 64;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Pattern URI_ATTR_PATTERN = Pattern.compile("URI\\s*=\\s*([\"'])([^\"']+)\\1", Pattern.CASE_INSENSITIVE);
    private static final LegacyStreamProxy INSTANCE = new LegacyStreamProxy(null);

    private static final class Target {
        final String url;
        final Map<String, String> headers;
        final String dedupKey;

        Target(String url, Map<String, String> headers, String dedupKey) {
            this.url = url;
            this.headers = headers == null || headers.isEmpty()
                ? Collections.<String, String>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, String>(headers));
            this.dedupKey = dedupKey;
        }
    }

    private final OkHttpClient clientOverride;
    private final AtomicLong seq = new AtomicLong(1L);
    private final Object mapLock = new Object();
    private final Map<String, String> playlistDedup = new HashMap<String, String>();
    private final Map<String, String> segmentDedup = new HashMap<String, String>();
    private final Map<String, Target> playlistTargets = new LinkedHashMap<String, Target>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Target> eldest) {
            if (size() > MAX_PLAYLIST_ENTRIES) {
                playlistDedup.remove(eldest.getValue().dedupKey);
                return true;
            }
            return false;
        }
    };
    private final Map<String, Target> segmentTargets = new LinkedHashMap<String, Target>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Target> eldest) {
            if (size() > MAX_SEGMENT_ENTRIES) {
                segmentDedup.remove(eldest.getValue().dedupKey);
                return true;
            }
            return false;
        }
    };
    private final Set<Call> activeCalls = Collections.synchronizedSet(new HashSet<Call>());

    private ProxyServer server;
    private volatile int boundPort = -1;

    /** 单测可注入自定义 OkHttpClient 并创建独立实例（端口从指定范围自动绑定）。 */
    LegacyStreamProxy(OkHttpClient clientOverride) {
        this.clientOverride = clientOverride;
    }

    public static LegacyStreamProxy getInstance() {
        return INSTANCE;
    }

    public static boolean isHttpsUrl(String url) {
        return url != null && url.regionMatches(true, 0, "https://", 0, 8);
    }

    public static boolean isHttpUrl(String url) {
        return url != null && url.regionMatches(true, 0, "http://", 0, 7);
    }

    private static boolean hasHlsExtension(String url) {
        if (url == null) return false;
        String low = stripQueryAndFragment(url).toLowerCase(Locale.US);
        return low.endsWith(".m3u8") || low.endsWith(".m3u");
    }

    private static String stripQueryAndFragment(String url) {
        int end = url.length();
        int q = url.indexOf('?');
        if (q >= 0 && q < end) end = q;
        int h = url.indexOf('#');
        if (h >= 0 && h < end) end = h;
        return url.substring(0, end);
    }

    private static String hintSuffixFor(String url, boolean explicitPlaylistHint) {
        if (explicitPlaylistHint || hasHlsExtension(url)) return "/playlist.m3u8";
        String low = stripQueryAndFragment(url == null ? "" : url).toLowerCase(Locale.US);
        if (low.endsWith(".m4s")) return "/seg.m4s";
        if (low.endsWith(".mp4")) return "/seg.mp4";
        if (low.endsWith(".aac")) return "/seg.aac";
        if (low.endsWith(".key")) return "/seg.key";
        if (low.endsWith(".ts")) return "/seg.ts";
        // 无后缀或 .php 直播流不附加假后缀，避免 Android 4.2-6.0 Stagefright 误判裸 TS/FLV 为 HLS。
        return "";
    }

    /**
     * 若为 HTTPS 地址或含自定义头的 HLS 播放列表，则启动本地代理并返回本地回环 URL；
     * 否则返回原 URL。
     */
    public synchronized String wrapIfHttps(String url, Map<String, String> headers) {
        boolean needProxy = isHttpsUrl(url)
            || (isHttpUrl(url) && hasHlsExtension(url) && headers != null && !headers.isEmpty());
        if (!needProxy) return url;
        if (!ensureStarted()) return url;
        boolean usePlaylistPool = hasHlsExtension(url) || !looksLikeMediaSegment(url);
        boolean explicitPlaylistHint = hasHlsExtension(url);
        return buildProxyUrl(register(url, headers, usePlaylistPool), url, explicitPlaylistHint);
    }

    /** 供单测/显式代理路径使用：无条件包装指定 HTTP/HTTPS URL。 */
    synchronized String wrapUrlForTest(String url, Map<String, String> headers, boolean isPlaylist) {
        if (!ensureStarted()) return url;
        return buildProxyUrl(register(url, headers, isPlaylist), url, isPlaylist && hasHlsExtension(url));
    }

    int getBoundPort() {
        return boundPort;
    }

    /** 切台时立即中断废弃的上游 OkHttp 连接，防止慢流阻塞线程池与带宽。 */
    public void cancelActiveCalls() {
        Call[] snapshot;
        synchronized (activeCalls) {
            snapshot = activeCalls.toArray(new Call[0]);
            activeCalls.clear();
        }
        for (Call c : snapshot) {
            try { c.cancel(); } catch (Exception ignored) {}
        }
    }

    /** Activity 销毁时停止本地代理并释放监听端口。 */
    public synchronized void stop() {
        cancelActiveCalls();
        if (server != null) {
            try { server.stop(); } catch (Exception ignored) {}
            server = null;
        }
        boundPort = -1;
        synchronized (mapLock) {
            playlistTargets.clear();
            segmentTargets.clear();
            playlistDedup.clear();
            segmentDedup.clear();
        }
    }

    private String buildProxyUrl(String token, String targetUrl, boolean explicitPlaylistHint) {
        return "http://127.0.0.1:" + boundPort + "/s" + hintSuffixFor(targetUrl, explicitPlaylistHint) + "?k=" + token;
    }

    private String register(String url, Map<String, String> headers, boolean isPlaylist) {
        Map<String, String> cleanHeaders = sanitizeHeaders(headers);
        String key = buildDedupKey(url, cleanHeaders);
        synchronized (mapLock) {
            Map<String, String> dedup = isPlaylist ? playlistDedup : segmentDedup;
            Map<String, Target> store = isPlaylist ? playlistTargets : segmentTargets;
            String existingToken = dedup.get(key);
            if (existingToken != null && store.containsKey(existingToken)) {
                // Touch LRU entry
                store.get(existingToken);
                return existingToken;
            }
            String token = (isPlaylist ? "p" : "m") + Long.toHexString(seq.getAndIncrement());
            store.put(token, new Target(url, cleanHeaders, key));
            dedup.put(key, token);
            return token;
        }
    }

    private Target lookup(String token) {
        if (token == null || token.isEmpty()) return null;
        synchronized (mapLock) {
            if (token.startsWith("p")) {
                return playlistTargets.get(token);
            }
            Target seg = segmentTargets.get(token);
            return seg != null ? seg : playlistTargets.get(token);
        }
    }

    private static Map<String, String> sanitizeHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return Collections.emptyMap();
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            String k = LegacyHeaders.sanitizeHeaderName(e.getKey());
            String v = LegacyHeaders.sanitizeHeaderValue(e.getValue());
            if (!k.isEmpty() && !v.isEmpty()) {
                out.put(k, v);
            }
        }
        return out;
    }

    private static String buildDedupKey(String url, Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return url;
        TreeMap<String, String> sorted = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        sorted.putAll(headers);
        StringBuilder sb = new StringBuilder(url.length() + 64);
        sb.append(url);
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            sb.append('\u0001').append(e.getKey().toLowerCase(Locale.US)).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static boolean looksLikeMediaSegment(String url) {
        if (url == null) return false;
        String low = stripQueryAndFragment(url).toLowerCase(Locale.US);
        return low.endsWith(".ts")
            || low.endsWith(".m4s")
            || low.endsWith(".mp4")
            || low.endsWith(".aac")
            || low.endsWith(".key")
            || low.endsWith(".flv");
    }

    private OkHttpClient httpClient() {
        return clientOverride != null ? clientOverride : LegacyHttpClient.get();
    }

    private boolean ensureStarted() {
        if (server != null && boundPort > 0) return true;
        int startPort = clientOverride != null ? 18288 : 18188;
        for (int port = startPort; port <= startPort + 20; port++) {
            ProxyServer candidate = new ProxyServer(port);
            try {
                candidate.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
                server = candidate;
                boundPort = port;
                return true;
            } catch (Exception e) {
                try { candidate.stop(); } catch (Exception ignored) {}
            }
        }
        return false;
    }

    private final class ProxyServer extends NanoHTTPD {
        ProxyServer(int port) {
            super("127.0.0.1", port);
        }

        @Override
        public Response serve(IHTTPSession session) {
            String uri = session.getUri();
            if (uri == null || (!"/s".equals(uri) && !uri.startsWith("/s/"))) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not Found");
            }
            Map<String, String> parms = session.getParms();
            String token = parms == null ? null : parms.get("k");
            Target target = lookup(token);
            if (target == null) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Expired");
            }
            Call call = null;
            try {
                Request.Builder reqBuilder = new Request.Builder().url(target.url);
                for (Map.Entry<String, String> h : target.headers.entrySet()) {
                    if (h.getKey() != null && h.getValue() != null) {
                        reqBuilder.header(h.getKey(), h.getValue());
                    }
                }
                Map<String, String> clientHeaders = session.getHeaders();
                if (clientHeaders != null) {
                    String range = clientHeaders.get("range");
                    if (range != null && !range.trim().isEmpty()) {
                        String safeRange = LegacyHeaders.sanitizeHeaderValue(range);
                        if (!safeRange.isEmpty()) reqBuilder.header("Range", safeRange);
                    }
                }
                call = httpClient().newCall(reqBuilder.build());
                activeCalls.add(call);
                okhttp3.Response upstream = call.execute();
                ResponseBody body = upstream.body();
                if (!upstream.isSuccessful() || body == null) {
                    int code = upstream.code();
                    upstream.close();
                    activeCalls.remove(call);
                    Response.IStatus st = Response.Status.lookup(code);
                    return newFixedLengthResponse(st != null ? st : Response.Status.INTERNAL_ERROR, "text/plain", "Upstream HTTP " + code);
                }

                String contentType = upstream.header("Content-Type", "application/octet-stream");
                HttpUrl finalUrl = upstream.request().url();
                long contentLen = body.contentLength();

                // 合并上游 Set-Cookie 透传给子清单和分片请求（解决签名 Cookie CDN 403）
                Map<String, String> childHeaders = new LinkedHashMap<String, String>(target.headers);
                List<String> setCookies = upstream.headers("Set-Cookie");
                if (setCookies != null && !setCookies.isEmpty()) {
                    LegacyRedirectResolver.mergeSetCookies(setCookies, childHeaders);
                }

                InputStream rawIn = body.byteStream();
                boolean definitePlaylist = isHlsPlaylistByHeader(finalUrl.toString(), contentType, contentLen);
                PushbackInputStream pushback = null;
                boolean sniffedPlaylist = false;
                if (!definitePlaylist && contentLen <= MAX_PLAYLIST_BYTES && canSniffForExtM3u(contentType)) {
                    pushback = new PushbackInputStream(rawIn, SNIFF_BYTES);
                    byte[] peek = new byte[SNIFF_BYTES];
                    int peekLen = readUpTo(pushback, peek, SNIFF_BYTES);
                    if (peekLen > 0) {
                        pushback.unread(peek, 0, peekLen);
                        sniffedPlaylist = startsWithExtM3u(peek, peekLen);
                    }
                    rawIn = pushback;
                }

                if (definitePlaylist || sniffedPlaylist) {
                    String rawM3u8;
                    try {
                        byte[] bounded = readBoundedBytes(rawIn, MAX_PLAYLIST_BYTES);
                        if (bounded == null) {
                            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "Playlist too large");
                        }
                        rawM3u8 = new String(bounded, UTF8);
                    } finally {
                        upstream.close();
                        activeCalls.remove(call);
                    }
                    String rewritten = rewriteM3u8(rawM3u8, finalUrl, childHeaders);
                    return newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", rewritten);
                }

                final okhttp3.Response closingResp = upstream;
                final Call closingCall = call;
                InputStream wrappedStream = new FilterInputStream(rawIn) {
                    @Override
                    public void close() throws IOException {
                        try {
                            super.close();
                        } finally {
                            closingResp.close();
                            activeCalls.remove(closingCall);
                        }
                    }
                };
                Response.IStatus status = upstream.code() == 206 ? Response.Status.PARTIAL_CONTENT : Response.Status.OK;
                Response proxyResp = contentLen >= 0
                    ? newFixedLengthResponse(status, contentType, wrappedStream, contentLen)
                    : newChunkedResponse(status, contentType, wrappedStream);
                String contentRange = upstream.header("Content-Range");
                if (contentRange != null) proxyResp.addHeader("Content-Range", contentRange);
                String acceptRanges = upstream.header("Accept-Ranges");
                if (acceptRanges != null) proxyResp.addHeader("Accept-Ranges", acceptRanges);
                return proxyResp;
            } catch (Exception e) {
                if (call != null) activeCalls.remove(call);
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "Proxy error: " + e.getMessage());
            }
        }
    }

    private static boolean isHlsPlaylistByHeader(String url, String contentType, long contentLength) {
        if (contentLength > MAX_PLAYLIST_BYTES) return false;
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.US);
        if (ct.contains("mpegurl")) return true;
        return hasHlsExtension(url);
    }

    private static boolean canSniffForExtM3u(String contentType) {
        if (contentType == null || contentType.trim().isEmpty()) return true;
        String ct = contentType.toLowerCase(Locale.US);
        if (ct.startsWith("video/") || ct.startsWith("audio/") || ct.startsWith("image/")) {
            return false;
        }
        return ct.startsWith("text/")
            || ct.contains("octet-stream")
            || ct.contains("mpegurl")
            || ct.contains("x-ms-asf")
            || ct.contains("application/binary");
    }

    private static int readUpTo(InputStream is, byte[] dst, int max) throws IOException {
        int total = 0;
        while (total < max) {
            int n = is.read(dst, total, max - total);
            if (n < 0) break;
            total += n;
            // 有足够字节判别 "#EXTM3U"（含 3 字节 BOM + 少量空白）即可尽早返回，不阻塞慢流
            if (total >= 16) break;
        }
        return total;
    }

    static boolean startsWithExtM3u(byte[] bytes, int len) {
        int i = 0;
        if (len >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            i = 3;
        }
        while (i < len && (bytes[i] == ' ' || bytes[i] == '\t' || bytes[i] == '\r' || bytes[i] == '\n')) {
            i++;
        }
        if (len - i < 7) return false;
        return bytes[i] == '#'
            && (bytes[i + 1] == 'E' || bytes[i + 1] == 'e')
            && (bytes[i + 2] == 'X' || bytes[i + 2] == 'x')
            && (bytes[i + 3] == 'T' || bytes[i + 3] == 't')
            && (bytes[i + 4] == 'M' || bytes[i + 4] == 'm')
            && bytes[i + 5] == '3'
            && (bytes[i + 6] == 'U' || bytes[i + 6] == 'u');
    }

    /** 严格上限流式读取清单字节（超过 [maxBytes] 返回 null 防止 chunked OOM）。 */
    static byte[] readBoundedBytes(InputStream is, int maxBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) {
            if (baos.size() + n > maxBytes) {
                return null;
            }
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private String rewriteM3u8(String content, HttpUrl baseUrl, Map<String, String> headers) {
        StringBuilder out = new StringBuilder(content.length() + 512);
        BufferedReader reader = new BufferedReader(new StringReader(content));
        String line;
        boolean nextLineIsVariantPlaylist = false;
        try {
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    out.append('\n');
                    continue;
                }
                if (trimmed.startsWith("#")) {
                    if (trimmed.regionMatches(true, 0, "#EXT-X-STREAM-INF", 0, 17)) {
                        nextLineIsVariantPlaylist = true;
                    }
                    if (trimmed.toUpperCase(Locale.US).contains("URI=")) {
                        boolean attrIsPlaylist = trimmed.regionMatches(true, 0, "#EXT-X-MEDIA", 0, 12)
                            || trimmed.regionMatches(true, 0, "#EXT-X-I-FRAME-STREAM-INF", 0, 25);
                        Matcher m = URI_ATTR_PATTERN.matcher(line);
                        StringBuffer sb = new StringBuffer();
                        while (m.find()) {
                            String quote = m.group(1);
                            String rawUri = m.group(2);
                            String proxied = resolveAndProxy(baseUrl, rawUri, headers, attrIsPlaylist || hasHlsExtension(rawUri));
                            m.appendReplacement(sb, Matcher.quoteReplacement("URI=" + quote + proxied + quote));
                        }
                        m.appendTail(sb);
                        out.append(sb).append('\n');
                    } else {
                        out.append(line).append('\n');
                    }
                    continue;
                }
                boolean isChildPlaylist = nextLineIsVariantPlaylist || hasHlsExtension(trimmed);
                nextLineIsVariantPlaylist = false;
                out.append(resolveAndProxy(baseUrl, trimmed, headers, isChildPlaylist)).append('\n');
            }
        } catch (IOException ignored) {
        }
        return out.toString();
    }

    private String resolveAndProxy(HttpUrl baseUrl, String rawRef, Map<String, String> headers, boolean isPlaylist) {
        HttpUrl resolved = baseUrl.resolve(rawRef);
        if (resolved == null) return rawRef;
        String abs = resolved.toString();
        if (isHttpsUrl(abs) || isPlaylist || (headers != null && !headers.isEmpty())) {
            String token = register(abs, headers, isPlaylist);
            return buildProxyUrl(token, abs, isPlaylist);
        }
        return abs;
    }
}

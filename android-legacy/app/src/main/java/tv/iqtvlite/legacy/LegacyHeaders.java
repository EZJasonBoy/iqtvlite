package tv.iqtvlite.legacy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 播放地址与自定义 HTTP 请求头统一解析工具（1:1 对齐主线 HttpStreamAddress / PlaylistSources）：
 * 1. 支持 Key: Value / Key=Value 多行解析与大小写规范化（Referer / Origin / Cookie / User-Agent 等）；
 * 2. 优先级：`URL | 参数 > #EXTINF / #EXTVLCOPT / #KODIPROP > 全局 User-Agent / 全局 Header > 默认 UA`。
 */
public final class LegacyHeaders {
    public static final String DEFAULT_USER_AGENT = "VLC/3.0.20 LibVLC/3.0.20";

    private LegacyHeaders() {}

    public static String stripOuterQuotes(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return s.substring(1, s.length() - 1).trim();
            }
        }
        return s;
    }

    public static String normalizeUserAgent(String raw) {
        String s = stripOuterQuotes(raw);
        if (s.isEmpty()) return "";
        if ("vlc".equalsIgnoreCase(s)) return DEFAULT_USER_AGENT;
        return s;
    }

    /** 清洗 HTTP 头值，剔除 CR/LF/控制字符与非 ASCII 字符，防止 OkHttp 3.12 抛 IllegalArgumentException。 */
    public static String sanitizeHeaderValue(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String trimmed = raw.trim();
        StringBuilder sb = null;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean ok = (c == '\t') || (c >= 0x20 && c <= 0x7E);
            if (!ok) {
                if (sb == null) {
                    sb = new StringBuilder(trimmed.length());
                    sb.append(trimmed, 0, i);
                }
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? trimmed : sb.toString().trim();
    }

    /** 清洗 HTTP 头名，仅保留 RFC 7230 可见 ASCII token 字符。 */
    public static String sanitizeHeaderName(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String trimmed = raw.trim();
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c > 0x20 && c < 0x7F && c != ':' && c != ';') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String canonicalHeaderName(String raw) {
        if (raw == null) return "";
        String trimmed = sanitizeHeaderName(raw);
        if (trimmed.isEmpty()) return "";
        String low = trimmed.toLowerCase(Locale.US);
        if ("user-agent".equals(low) || "http-user-agent".equals(low)) return "User-Agent";
        if ("referer".equals(low) || "referrer".equals(low) || "http-referer".equals(low) || "http-referrer".equals(low)) {
            return "Referer";
        }
        if ("origin".equals(low) || "http-origin".equals(low)) return "Origin";
        if ("cookie".equals(low) || "http-cookie".equals(low)) return "Cookie";
        return trimmed;
    }

    public static Map<String, String> parseCustomHeaders(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new LinkedHashMap<String, String>();
        String[] lines = raw.split("\\r?\\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int colon = line.indexOf(':');
            int eq = line.indexOf('=');
            int sep;
            if (colon > 0 && (eq < 0 || colon < eq)) {
                sep = colon;
            } else {
                sep = eq;
            }
            if (sep <= 0 || sep >= line.length() - 1) continue;
            String key = canonicalHeaderName(line.substring(0, sep));
            String val = sanitizeHeaderValue(stripOuterQuotes(line.substring(sep + 1)));
            if (key.isEmpty() || val.isEmpty()) continue;
            if ("User-Agent".equals(key)) {
                val = sanitizeHeaderValue(normalizeUserAgent(val));
            }
            if (!val.isEmpty()) {
                out.put(key, val);
            }
        }
        return out.isEmpty() ? Collections.<String, String>emptyMap() : Collections.unmodifiableMap(out);
    }

    public static String formatCustomHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String k = entry.getKey() == null ? "" : entry.getKey().trim();
            String v = entry.getValue() == null ? "" : entry.getValue().trim();
            if (k.isEmpty() || v.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(k).append(": ").append(v);
        }
        return sb.toString();
    }

    /**
     * 按主线一致优先级合并最终播放请求头：
     * 全局自定义 Header → 全局 UA → 频道 M3U/#EXTINF/#EXTVLCOPT/KODIPROP + URL| 参数 → 默认 VLC UA。
     */
    public static Map<String, String> resolvePlaybackHeaders(
        LegacyChannel channel,
        String globalUserAgent,
        String globalCustomHeaders
    ) {
        Map<String, String> merged = new LinkedHashMap<String, String>(parseCustomHeaders(globalCustomHeaders));
        String normGlobalUa = sanitizeHeaderValue(normalizeUserAgent(globalUserAgent));
        if (!normGlobalUa.isEmpty()) {
            merged.put("User-Agent", normGlobalUa);
        }
        if (channel != null) {
            if (channel.headers != null) {
                for (Map.Entry<String, String> entry : channel.headers.entrySet()) {
                    String k = canonicalHeaderName(entry.getKey());
                    String v = sanitizeHeaderValue(entry.getValue());
                    if (!k.isEmpty() && !v.isEmpty()) {
                        merged.put(k, "User-Agent".equals(k) ? sanitizeHeaderValue(normalizeUserAgent(v)) : v);
                    }
                }
            }
            String chUa = sanitizeHeaderValue(normalizeUserAgent(channel.userAgent));
            if (!chUa.isEmpty()) {
                merged.put("User-Agent", chUa);
            }
            String chRef = sanitizeHeaderValue(channel.referer);
            if (!chRef.isEmpty()) {
                merged.put("Referer", chRef);
            }
        }
        if (!merged.containsKey("User-Agent") || merged.get("User-Agent").isEmpty()) {
            merged.put("User-Agent", DEFAULT_USER_AGENT);
        }
        return merged;
    }
}

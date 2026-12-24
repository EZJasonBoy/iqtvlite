package tv.iqtvlite.legacy;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PushbackInputStream;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.zip.GZIPInputStream;
import javax.xml.parsers.SAXParserFactory;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

/**
 * 轻量流式 XMLTV EPG 解析与内存查询存储（SAX + 自动识别 GZIP，兼容 Android 4.2+ 与纯 JVM 单测）。
 * - 零 SimpleDateFormat 分配的纯整数时间解析（支持 +0800 / +08:00 / Z / UTC / 本地时区）；
 * - 支持传入当前播放列表频道白名单，512MB 老盒子解析 25 万条大源时仅保留列表内匹配频道；
 * - 仅保留 [now - 4h, now + 24h] 窗口节目，严格控制 Dalvik 堆占用。
 */
public final class LegacyEpgStore {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final long WINDOW_PAST_MS = 4L * 3600L * 1000L;
    private static final long WINDOW_FUTURE_MS = 24L * 3600L * 1000L;

    public static final class Program {
        public final long startMs;
        public final long stopMs;
        public final String title;

        public Program(long startMs, long stopMs, String title) {
            this.startMs = startMs;
            this.stopMs = stopMs;
            this.title = title;
        }
    }

    public static final class NowNext {
        public final Program current;
        public final Program next;

        public NowNext(Program current, Program next) {
            this.current = current;
            this.next = next;
        }
    }

    private final Map<String, List<Program>> programsByKey;
    private final Map<String, String> aliasToChannelId;

    public LegacyEpgStore(
        Map<String, List<Program>> programsByKey,
        Map<String, String> aliasToChannelId
    ) {
        this.programsByKey = programsByKey;
        this.aliasToChannelId = aliasToChannelId;
    }

    public static LegacyEpgStore empty() {
        return new LegacyEpgStore(
            Collections.<String, List<Program>>emptyMap(),
            Collections.<String, String>emptyMap()
        );
    }

    public int channelCount() {
        return programsByKey.size();
    }

    public NowNext lookup(String tvgId, String tvgName, String title, long nowMs) {
        List<Program> list = findPrograms(tvgId, tvgName, title);
        if (list == null || list.isEmpty()) return null;
        Program cur = null;
        Program nxt = null;
        for (int i = 0; i < list.size(); i++) {
            Program p = list.get(i);
            if (p.startMs <= nowMs && p.stopMs > nowMs) {
                cur = p;
                if (i + 1 < list.size()) nxt = list.get(i + 1);
                break;
            }
            if (p.startMs > nowMs) {
                nxt = p;
                break;
            }
        }
        if (cur == null && nxt == null) return null;
        return new NowNext(cur, nxt);
    }

    public List<Program> programsFor(String tvgId, String tvgName, String title) {
        List<Program> list = findPrograms(tvgId, tvgName, title);
        return list == null ? Collections.<Program>emptyList() : Collections.unmodifiableList(list);
    }

    private List<Program> findPrograms(String tvgId, String tvgName, String title) {
        String k1 = normalize(tvgId);
        if (!k1.isEmpty()) {
            List<Program> direct = programsByKey.get(k1);
            if (direct != null) return direct;
            String mapped = aliasToChannelId.get(k1);
            if (mapped != null && programsByKey.containsKey(mapped)) return programsByKey.get(mapped);
        }
        String k2 = normalize(tvgName);
        if (!k2.isEmpty()) {
            List<Program> direct = programsByKey.get(k2);
            if (direct != null) return direct;
            String mapped = aliasToChannelId.get(k2);
            if (mapped != null && programsByKey.containsKey(mapped)) return programsByKey.get(mapped);
        }
        String k3 = normalize(title);
        if (!k3.isEmpty()) {
            List<Program> direct = programsByKey.get(k3);
            if (direct != null) return direct;
            String mapped = aliasToChannelId.get(k3);
            if (mapped != null && programsByKey.containsKey(mapped)) return programsByKey.get(mapped);
        }
        return null;
    }

    public static String formatTimeRange(Program p) {
        if (p == null) return "";
        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        return fmt.format(new Date(p.startMs)) + "-" + fmt.format(new Date(p.stopMs));
    }

    /** 根据当前播放列表提取所有已规范化的匹配键集合（tvgId / tvgName / title），供流式 EPG 预过滤。 */
    public static Set<String> buildChannelKeyFilter(List<LegacyChannelGroup.Entry> entries) {
        if (entries == null || entries.isEmpty()) return Collections.emptySet();
        Set<String> keys = new HashSet<String>(entries.size() * 2);
        for (int i = 0; i < entries.size(); i++) {
            LegacyChannelGroup.Entry entry = entries.get(i);
            if (entry == null) continue;
            addNormalizedKey(keys, entry.title);
            if (entry.sources != null) {
                for (int j = 0; j < entry.sources.size(); j++) {
                    LegacyChannel ch = entry.sources.get(j);
                    if (ch == null) continue;
                    addNormalizedKey(keys, ch.tvgId);
                    addNormalizedKey(keys, ch.tvgName);
                    addNormalizedKey(keys, ch.title);
                }
            }
        }
        return keys;
    }

    private static void addNormalizedKey(Set<String> keys, String raw) {
        String norm = normalize(raw);
        if (!norm.isEmpty()) keys.add(norm);
    }

    public static LegacyEpgStore fetchFromUrl(String url, long nowMs, File cacheFile) throws Exception {
        return fetchFromUrl(url, nowMs, cacheFile, null);
    }

    public static LegacyEpgStore fetchFromUrl(
        String url,
        long nowMs,
        File cacheFile,
        Set<String> allowedChannelKeys
    ) throws Exception {
        OkHttpClient client = LegacyHttpClient.get();
        Request req = new Request.Builder()
            .url(url)
            .header("User-Agent", "IQTVLiteLegacy/1.0")
            .build();
        Response resp = client.newCall(req).execute();
        try {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new RuntimeException("HTTP " + resp.code());
            }
            LegacyEpgStore store = parseStream(resp.body().byteStream(), nowMs, allowedChannelKeys);
            if (cacheFile != null && store.channelCount() > 0) {
                saveCache(store, cacheFile);
            }
            return store;
        } finally {
            resp.close();
        }
    }

    public static LegacyEpgStore parseStream(InputStream rawStream, final long nowMs) throws Exception {
        return parseStream(rawStream, nowMs, null);
    }

    public static LegacyEpgStore parseStream(
        InputStream rawStream,
        final long nowMs,
        final Set<String> allowedChannelKeys
    ) throws Exception {
        PushbackInputStream pbis = new PushbackInputStream(rawStream, 2);
        byte[] sig = new byte[2];
        int n = readUpTo2(pbis, sig);
        if (n > 0) pbis.unread(sig, 0, n);
        InputStream effective = (n == 2 && (sig[0] & 0xFF) == 0x1F && (sig[1] & 0xFF) == 0x8B)
            ? new GZIPInputStream(pbis)
            : pbis;

        final boolean useFilter = allowedChannelKeys != null && !allowedChannelKeys.isEmpty();
        final Set<String> matchedChannelIds = useFilter ? new HashSet<String>(allowedChannelKeys.size()) : null;
        final long winStart = nowMs - WINDOW_PAST_MS;
        final long winEnd = nowMs + WINDOW_FUTURE_MS;
        final Map<String, List<Program>> programs = new HashMap<String, List<Program>>();
        final Map<String, String> aliases = new HashMap<String, String>();

        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(false);
        // 传入原始字节流 InputSource，让 Android 4.2+ SAX 解析器自行识别 UTF-8 BOM 与 XML encoding 声明。
        factory.newSAXParser().parse(new InputSource(effective), new DefaultHandler() {
            private String currentChannelId = "";
            private String progChannelId = "";
            private long progStart = -1L;
            private long progStop = -1L;
            private boolean inDisplayName = false;
            private boolean inTitle = false;
            private final StringBuilder textBuf = new StringBuilder();

            @Override
            public void startElement(String uri, String localName, String qName, Attributes attrs) {
                String tag = qName == null ? "" : qName.toLowerCase(Locale.US);
                if ("channel".equals(tag)) {
                    currentChannelId = normalize(attrs.getValue("id"));
                    if (useFilter && !currentChannelId.isEmpty() && allowedChannelKeys.contains(currentChannelId)) {
                        matchedChannelIds.add(currentChannelId);
                    }
                } else if ("display-name".equals(tag) && !currentChannelId.isEmpty()) {
                    inDisplayName = true;
                    textBuf.setLength(0);
                } else if ("programme".equals(tag)) {
                    progChannelId = normalize(attrs.getValue("channel"));
                    if (useFilter && !progChannelId.isEmpty()
                        && !matchedChannelIds.contains(progChannelId)
                        && !allowedChannelKeys.contains(progChannelId)) {
                        progChannelId = "";
                        progStart = -1L;
                        progStop = -1L;
                        return;
                    }
                    progStart = parseXmltvTime(attrs.getValue("start"));
                    progStop = parseXmltvTime(attrs.getValue("stop"));
                    if (progStop <= progStart && progStart > 0) {
                        progStop = progStart + 30L * 60L * 1000L;
                    }
                } else if ("title".equals(tag) && !progChannelId.isEmpty() && progStart > 0 && progStop >= winStart && progStart <= winEnd) {
                    inTitle = true;
                    textBuf.setLength(0);
                }
            }

            @Override
            public void characters(char[] ch, int start, int length) {
                if (inDisplayName || inTitle) {
                    textBuf.append(ch, start, length);
                }
            }

            @Override
            public void endElement(String uri, String localName, String qName) {
                String tag = qName == null ? "" : qName.toLowerCase(Locale.US);
                if ("display-name".equals(tag) && inDisplayName) {
                    String alias = normalize(textBuf.toString());
                    if (!alias.isEmpty() && !currentChannelId.isEmpty()) {
                        if (!useFilter || allowedChannelKeys.contains(alias) || matchedChannelIds.contains(currentChannelId)) {
                            aliases.put(alias, currentChannelId);
                            if (useFilter && allowedChannelKeys.contains(alias)) {
                                matchedChannelIds.add(currentChannelId);
                            }
                        }
                    }
                    inDisplayName = false;
                } else if ("channel".equals(tag)) {
                    currentChannelId = "";
                } else if ("title".equals(tag) && inTitle) {
                    String title = sanitizeTsvField(textBuf.toString());
                    if (!title.isEmpty() && !progChannelId.isEmpty() && progStart > 0 && progStop >= winStart && progStart <= winEnd) {
                        List<Program> bucket = programs.get(progChannelId);
                        if (bucket == null) {
                            bucket = new ArrayList<Program>();
                            programs.put(progChannelId, bucket);
                        }
                        bucket.add(new Program(progStart, progStop, title));
                    }
                    inTitle = false;
                } else if ("programme".equals(tag)) {
                    progChannelId = "";
                    progStart = -1L;
                    progStop = -1L;
                    inTitle = false;
                }
            }
        });

        for (List<Program> list : programs.values()) {
            Collections.sort(list, new Comparator<Program>() {
                @Override
                public int compare(Program a, Program b) {
                    return a.startMs < b.startMs ? -1 : (a.startMs == b.startMs ? 0 : 1);
                }
            });
        }
        return new LegacyEpgStore(programs, aliases);
    }

    private static int readUpTo2(InputStream is, byte[] buf) throws IOException {
        int total = 0;
        while (total < 2) {
            int n = is.read(buf, total, 2 - total);
            if (n < 0) break;
            total += n;
        }
        return total;
    }

    private static String sanitizeTsvField(String raw) {
        if (raw == null) return "";
        return raw.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ').trim();
    }

    public static void saveCache(LegacyEpgStore store, File cacheFile) {
        if (store == null || cacheFile == null) return;
        File tmp = new File(cacheFile.getParentFile(), cacheFile.getName() + ".tmp");
        BufferedWriter bw = null;
        boolean renamed = false;
        try {
            bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), UTF8));
            for (Map.Entry<String, String> a : store.aliasToChannelId.entrySet()) {
                String k = sanitizeTsvField(a.getKey());
                String v = sanitizeTsvField(a.getValue());
                if (k.isEmpty() || v.isEmpty()) continue;
                bw.write("A\t");
                bw.write(k);
                bw.write('\t');
                bw.write(v);
                bw.newLine();
            }
            for (Map.Entry<String, List<Program>> entry : store.programsByKey.entrySet()) {
                String chKey = sanitizeTsvField(entry.getKey());
                if (chKey.isEmpty()) continue;
                for (Program p : entry.getValue()) {
                    String t = sanitizeTsvField(p.title);
                    if (t.isEmpty()) continue;
                    bw.write("P\t");
                    bw.write(chKey);
                    bw.write('\t');
                    bw.write(Long.toString(p.startMs));
                    bw.write('\t');
                    bw.write(Long.toString(p.stopMs));
                    bw.write('\t');
                    bw.write(t);
                    bw.newLine();
                }
            }
            bw.close();
            bw = null;
            if (tmp.renameTo(cacheFile)) {
                renamed = true;
            } else {
                if (cacheFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    cacheFile.delete();
                }
                renamed = tmp.renameTo(cacheFile);
            }
        } catch (Exception ignored) {
        } finally {
            if (bw != null) try { bw.close(); } catch (Exception ignored) {}
            if (!renamed && tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    public static LegacyEpgStore loadCache(File cacheFile, long nowMs) {
        if (cacheFile == null || !cacheFile.isFile()) return empty();
        long winStart = nowMs - WINDOW_PAST_MS;
        long winEnd = nowMs + WINDOW_FUTURE_MS;
        Map<String, List<Program>> programs = new HashMap<String, List<Program>>();
        Map<String, String> aliases = new HashMap<String, String>();
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(cacheFile), UTF8));
            String line;
            while ((line = br.readLine()) != null) {
                String[] parts = line.split("\t", 5);
                if (parts.length == 3 && "A".equals(parts[0])) {
                    aliases.put(parts[1], parts[2]);
                } else if (parts.length == 5 && "P".equals(parts[0])) {
                    long start = Long.parseLong(parts[2]);
                    long stop = Long.parseLong(parts[3]);
                    if (stop < winStart || start > winEnd) continue;
                    List<Program> bucket = programs.get(parts[1]);
                    if (bucket == null) {
                        bucket = new ArrayList<Program>();
                        programs.put(parts[1], bucket);
                    }
                    bucket.add(new Program(start, stop, parts[4]));
                }
            }
            return new LegacyEpgStore(programs, aliases);
        } catch (Exception ignored) {
            return empty();
        } finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
    }

    /**
     * 零分配纯整数 XMLTV 时间解析：支持 `yyyyMMddHHmmss` + 可选 `+0800` / `+08:00` / `-0500` / `Z` / `UTC` / 本地默认时区。
     */
    static long parseXmltvTime(String raw) {
        if (raw == null) return -1L;
        String s = raw.trim();
        if (s.length() < 14) return -1L;
        int year = parseDigits(s, 0, 4);
        int month = parseDigits(s, 4, 2);
        int day = parseDigits(s, 6, 2);
        int hour = parseDigits(s, 8, 2);
        int minute = parseDigits(s, 10, 2);
        int second = parseDigits(s, 12, 2);
        if (year < 1970 || month < 1 || month > 12 || day < 1 || day > 31
            || hour < 0 || hour > 23 || minute < 0 || minute > 59 || second < 0 || second > 60) {
            return -1L;
        }
        long epochDays = daysFromCivil(year, month, day);
        long localEpochSec = epochDays * 86400L + hour * 3600L + minute * 60L + Math.min(second, 59);
        long localEpochMs = localEpochSec * 1000L;

        int tzStart = 14;
        while (tzStart < s.length() && s.charAt(tzStart) == ' ') tzStart++;
        if (tzStart >= s.length()) {
            // 无时区后缀 → 视为设备本地时区
            TimeZone tz = TimeZone.getDefault();
            int offset = tz.getOffset(localEpochMs);
            int refined = tz.getOffset(localEpochMs - offset);
            return localEpochMs - refined;
        }
        char c0 = s.charAt(tzStart);
        if (c0 == 'Z' || c0 == 'z'
            || (tzStart + 3 <= s.length() && s.regionMatches(true, tzStart, "UTC", 0, 3))) {
            return localEpochMs;
        }
        if (c0 == '+' || c0 == '-') {
            int sign = c0 == '+' ? 1 : -1;
            int pos = tzStart + 1;
            int tzH = parseDigits(s, pos, 2);
            if (tzH < 0 || tzH > 18) return -1L;
            pos += 2;
            if (pos < s.length() && s.charAt(pos) == ':') pos++;
            int tzM = (pos + 2 <= s.length()) ? parseDigits(s, pos, 2) : 0;
            if (tzM < 0 || tzM > 59) return -1L;
            long offsetMs = sign * (tzH * 3600L + tzM * 60L) * 1000L;
            return localEpochMs - offsetMs;
        }
        TimeZone tz = TimeZone.getDefault();
        int offset = tz.getOffset(localEpochMs);
        int refined = tz.getOffset(localEpochMs - offset);
        return localEpochMs - refined;
    }

    private static int parseDigits(String s, int offset, int count) {
        if (offset + count > s.length()) return -1;
        int val = 0;
        for (int i = 0; i < count; i++) {
            int d = s.charAt(offset + i) - '0';
            if (d < 0 || d > 9) return -1;
            val = val * 10 + d;
        }
        return val;
    }

    /** Howard Hinnant civil-from/to-days algorithm: days since 1970-01-01. */
    private static long daysFromCivil(int year, int month, int day) {
        long y = year - (month <= 2 ? 1L : 0L);
        long era = (y >= 0 ? y : y - 399L) / 400L;
        long yoe = y - era * 400L;
        long m = month + (month > 2 ? -3L : 9L);
        long doy = (153L * m + 2L) / 5L + day - 1L;
        long doe = yoe * 365L + yoe / 4L - yoe / 100L + doy;
        return era * 146097L + doe - 719468L;
    }

    static String normalize(String s) {
        if (s == null) return "";
        return s.trim()
            .toLowerCase(Locale.US)
            .replace("-", "")
            .replace("_", "")
            .replace(" ", "")
            .replace("\t", "")
            .replace("\r", "")
            .replace("\n", "");
    }
}

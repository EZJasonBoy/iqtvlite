package tv.iqtvlite.legacy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.GZIPOutputStream;
import org.junit.Assert;
import org.junit.Test;

public class LegacyEpgStoreTest {

    @Test
    public void parsesXmltvTimesWithCompactColonAndUtcZonesWithoutSimpleDateFormat() {
        // 2026-12-23 20:00:00 +0800 == 2026-12-23 12:00:00 UTC
        long tCompact = LegacyEpgStore.parseXmltvTime("20261223200000 +0800");
        long tColon = LegacyEpgStore.parseXmltvTime("20261223200000 +08:00");
        long tUtc = LegacyEpgStore.parseXmltvTime("20261223120000 Z");
        long tUtcWord = LegacyEpgStore.parseXmltvTime("20261223120000 UTC");
        Assert.assertTrue(tCompact > 0L);
        Assert.assertEquals(tCompact, tColon);
        Assert.assertEquals(tCompact, tUtc);
        Assert.assertEquals(tCompact, tUtcWord);
        Assert.assertEquals(-1L, LegacyEpgStore.parseXmltvTime("invalid"));
    }

    @Test
    public void parsesGzipStreamWithOneByteChunkReadsBomAndPlaylistChannelFilter() throws Exception {
        long nowMs = LegacyEpgStore.parseXmltvTime("20261223123000 Z");
        String xml = "\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<tv>"
            + "<channel id=\"cctv1\"><display-name>CCTV-1</display-name></channel>"
            + "<channel id=\"other\"><display-name>Other</display-name></channel>"
            + "<programme start=\"20261223200000 +08:00\" stop=\"20261223210000 +08:00\" channel=\"cctv1\">"
            + "<title>新闻\t联播\r\nLive</title></programme>"
            + "<programme start=\"20261223200000 +08:00\" stop=\"20261223210000 +08:00\" channel=\"other\">"
            + "<title>Dropped</title></programme>"
            + "</tv>";
        ByteArrayOutputStream gzOut = new ByteArrayOutputStream();
        GZIPOutputStream gz = new GZIPOutputStream(gzOut);
        gz.write(xml.getBytes("UTF-8"));
        gz.close();

        // Simulate 1-byte-at-a-time network stream so readUpTo2 is exercised!
        FilterInputStream oneByteAtATime = new FilterInputStream(new ByteArrayInputStream(gzOut.toByteArray())) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return super.read(b, off, Math.min(len, 1));
            }
        };

        Set<String> filter = new HashSet<String>(Collections.singletonList(LegacyEpgStore.normalize("CCTV-1")));
        LegacyEpgStore store = LegacyEpgStore.parseStream(oneByteAtATime, nowMs, filter);

        Assert.assertEquals("only playlist-matched channel should stay in Dalvik heap", 1, store.channelCount());
        LegacyEpgStore.NowNext nn = store.lookup("", "CCTV-1", "CCTV-1", nowMs);
        Assert.assertNotNull(nn);
        Assert.assertNotNull(nn.current);
        Assert.assertEquals("新闻 联播 Live", nn.current.title);

        // Cache TSV roundtrip with sanitized tabs/CR/LF
        File tmp = File.createTempFile("legacy-epg-cache", ".txt");
        try {
            LegacyEpgStore.saveCache(store, tmp);
            LegacyEpgStore reloaded = LegacyEpgStore.loadCache(tmp, nowMs);
            Assert.assertEquals(1, reloaded.channelCount());
            Assert.assertEquals("新闻 联播 Live", reloaded.lookup("", "CCTV-1", "", nowMs).current.title);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }
}

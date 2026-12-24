package tv.iqtvlite.legacy;

import fi.iki.elonen.NanoHTTPD;
import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

public class LegacyStreamProxyTest {

    private MockUpstream upstream;
    private int upstreamPort;
    private LegacyStreamProxy proxy;
    private OkHttpClient client;

    private static final class MockUpstream extends NanoHTTPD {
        final AtomicReference<String> lastSegmentCookie = new AtomicReference<String>("");
        final AtomicInteger segmentHits = new AtomicInteger(0);

        MockUpstream(int port) {
            super("127.0.0.1", port);
        }

        @Override
        public Response serve(IHTTPSession session) {
            String uri = session.getUri();
            if ("/live.php".equals(uri)) {
                StringBuilder m3u8 = new StringBuilder();
                m3u8.append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n");
                m3u8.append("#EXT-X-KEY:METHOD=AES-128,uri='key.bin'\n");
                for (int i = 0; i < 320; i++) {
                    m3u8.append("#EXTINF:4.0,\nseg_").append(i).append(".ts\n");
                }
                Response r = newFixedLengthResponse(Response.Status.OK, "text/plain", m3u8.toString());
                r.addHeader("Set-Cookie", "cdn_tok=abc123; Path=/; HttpOnly");
                return r;
            }
            if (uri != null && uri.startsWith("/seg_")) {
                segmentHits.incrementAndGet();
                Map<String, String> hdrs = session.getHeaders();
                if (hdrs != null && hdrs.get("cookie") != null) {
                    lastSegmentCookie.set(hdrs.get("cookie"));
                }
                return newFixedLengthResponse(Response.Status.OK, "video/MP2T", "TS_DATA_" + uri);
            }
            if ("/key.bin".equals(uri)) {
                return newFixedLengthResponse(Response.Status.OK, "application/octet-stream", "0123456789ABCDEF");
            }
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "404");
        }
    }

    @Before
    public void setUp() throws Exception {
        client = new OkHttpClient();
        for (int p = 18388; p <= 18420; p++) {
            MockUpstream candidate = new MockUpstream(p);
            try {
                candidate.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
                upstream = candidate;
                upstreamPort = p;
                break;
            } catch (Exception e) {
                try { candidate.stop(); } catch (Exception ignored) {}
            }
        }
        Assert.assertNotNull("mock upstream must start", upstream);
        proxy = new LegacyStreamProxy(client);
    }

    @After
    public void tearDown() {
        if (proxy != null) proxy.stop();
        if (upstream != null) upstream.stop();
    }

    @Test
    public void sniffsPhpExtM3uForwardsSetCookieRewritesSingleQuotedUriAndSurvivesOver300Segments() throws Exception {
        String upstreamUrl = "http://127.0.0.1:" + upstreamPort + "/live.php?id=1";
        Map<String, String> initHeaders = new LinkedHashMap<String, String>();
        initHeaders.put("Referer", "https://example.test/");

        String rootProxyUrl = proxy.wrapUrlForTest(upstreamUrl, initHeaders, true);
        Assert.assertTrue("extensionless/.php URL must not force fake .m3u8 suffix", rootProxyUrl.contains("/s?k="));
        String explicitHlsUrl = proxy.wrapIfHttps("https://example.test/live/index.m3u8", initHeaders);
        Assert.assertTrue("explicit .m3u8 URL should carry .m3u8 hint", explicitHlsUrl.contains("/s/playlist.m3u8?k="));
        String rawHttpsTs = proxy.wrapIfHttps("https://example.test/live/12345", Collections.<String, String>emptyMap());
        Assert.assertTrue("extensionless raw HTTPS stream must stay /s?k= without misleading .m3u8", rawHttpsTs.contains("/s?k="));

        String rewritten;
        Response resp = client.newCall(new Request.Builder().url(rootProxyUrl).build()).execute();
        try {
            Assert.assertEquals(200, resp.code());
            Assert.assertTrue(resp.header("Content-Type", "").contains("mpegurl"));
            rewritten = resp.body().string();
        } finally {
            resp.close();
        }

        String[] lines = rewritten.split("\\r?\\n");
        String firstSegUrl = null;
        String lastSegUrl = null;
        String keyLine = null;
        for (String line : lines) {
            if (line.startsWith("#EXT-X-KEY:")) {
                keyLine = line;
            } else if (line.startsWith("http://127.0.0.1:")) {
                if (firstSegUrl == null) firstSegUrl = line;
                lastSegUrl = line;
            }
        }
        Assert.assertNotNull("case-insensitive single-quoted URI must be rewritten", keyLine);
        Assert.assertTrue(keyLine.contains("http://127.0.0.1:"));
        Assert.assertNotNull(firstSegUrl);
        Assert.assertNotNull(lastSegUrl);
        Assert.assertTrue("segment URL should carry .ts hint", firstSegUrl.contains("/s/seg.ts?k="));

        // 320 个分片全部注册后，首个分片 (seg_0.ts) 与根清单 token 绝不能被逐出 404！
        Response seg0 = client.newCall(new Request.Builder().url(firstSegUrl).build()).execute();
        try {
            Assert.assertEquals("seg_0 must not be evicted on >300 segment playlist", 200, seg0.code());
            Assert.assertEquals("TS_DATA_/seg_0.ts", seg0.body().string());
        } finally {
            seg0.close();
        }
        Assert.assertTrue("Set-Cookie from playlist must be forwarded to segments",
            upstream.lastSegmentCookie.get().contains("cdn_tok=abc123"));

        // 根清单再次刷新依然有效
        Response refresh = client.newCall(new Request.Builder().url(rootProxyUrl).build()).execute();
        try {
            Assert.assertEquals("root playlist must not be evicted by segments", 200, refresh.code());
        } finally {
            refresh.close();
        }

        // stop() 释放端口并清空 boundPort
        proxy.stop();
        Assert.assertEquals(-1, proxy.getBoundPort());
    }

    @Test
    public void readBoundedBytesEnforcesLimitAndPreventsChunkedOom() throws Exception {
        byte[] okData = new byte[1024];
        byte[] got = LegacyStreamProxy.readBoundedBytes(new ByteArrayInputStream(okData), 1024);
        Assert.assertNotNull(got);
        Assert.assertEquals(1024, got.length);

        byte[] tooBig = new byte[1025];
        Assert.assertNull(LegacyStreamProxy.readBoundedBytes(new ByteArrayInputStream(tooBig), 1024));
    }

    @Test
    public void detectsExtM3uWithOptionalUtf8BomAndWhitespace() throws Exception {
        byte[] withBom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, '\n', ' ', '#', 'E', 'X', 'T', 'M', '3', 'U', '\n'};
        Assert.assertTrue(LegacyStreamProxy.startsWithExtM3u(withBom, withBom.length));
        byte[] tsPacket = new byte[]{0x47, 0x40, 0x00, 0x10, 0x00, 0x00, 0x00, 0x00};
        Assert.assertFalse(LegacyStreamProxy.startsWithExtM3u(tsPacket, tsPacket.length));
    }

    @Test
    public void tlsSpecsAndPermissiveSslCompatibilityArePreserved() throws Exception {
        okhttp3.ConnectionSpec conscrypt = LegacyHttpClient.buildTlsSpec(true);
        Assert.assertTrue(conscrypt.tlsVersions().contains(okhttp3.TlsVersion.TLS_1_3));
        Assert.assertTrue(conscrypt.tlsVersions().contains(okhttp3.TlsVersion.TLS_1_2));
        Assert.assertTrue(conscrypt.tlsVersions().contains(okhttp3.TlsVersion.TLS_1_1));
        Assert.assertTrue(conscrypt.tlsVersions().contains(okhttp3.TlsVersion.TLS_1_0));

        okhttp3.ConnectionSpec fallback = LegacyHttpClient.buildTlsSpec(false);
        Assert.assertTrue(fallback.tlsVersions().contains(okhttp3.TlsVersion.TLS_1_2));
        Assert.assertTrue(fallback.tlsVersions().contains(okhttp3.TlsVersion.TLS_1_1));
        Assert.assertTrue(fallback.tlsVersions().contains(okhttp3.TlsVersion.TLS_1_0));

        // RED-02：老设备必须保留全信任 X509TrustManager 与宽松 HostnameVerifier（不因自签/过期/域名不匹配证书阻断播放与更新）
        LegacyHttpClient.permissiveTrustManager().checkServerTrusted(new java.security.cert.X509Certificate[0], "RSA");
        Assert.assertTrue(LegacyHttpClient.get().hostnameVerifier().verify("self-signed.invalid", null));
    }
}

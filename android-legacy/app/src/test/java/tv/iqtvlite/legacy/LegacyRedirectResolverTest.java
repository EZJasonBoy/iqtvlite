package tv.iqtvlite.legacy;

import fi.iki.elonen.NanoHTTPD;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

public class LegacyRedirectResolverTest {

    private RedirectMockServer server;
    private int port;
    private OkHttpClient client;

    private static final class RedirectMockServer extends NanoHTTPD {
        final AtomicInteger directGetHits = new AtomicInteger(0);
        final AtomicInteger directHeadHits = new AtomicInteger(0);

        RedirectMockServer(int port) {
            super("127.0.0.1", port);
        }

        @Override
        public Response serve(IHTTPSession session) {
            String uri = session.getUri();
            if ("/hop1.php".equals(uri)) {
                Response r = newFixedLengthResponse(Response.Status.REDIRECT, "text/plain", "");
                r.addHeader("Location", "/hop2.php");
                r.addHeader("Set-Cookie", "sid=xyz789; Path=/");
                return r;
            }
            if ("/hop2.php".equals(uri)) {
                if (Method.HEAD.equals(session.getMethod())) {
                    return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, "text/plain", "");
                }
                Response r = newFixedLengthResponse(Response.Status.REDIRECT, "text/plain", "");
                r.addHeader("Location", "/final/stream.m3u8");
                return r;
            }
            if ("/to-rtsp.php".equals(uri)) {
                Response r = newFixedLengthResponse(Response.Status.REDIRECT, "text/plain", "");
                r.addHeader("Location", "rtsp://10.0.0.1:554/live/ch1");
                return r;
            }
            if ("/direct".equals(uri)) {
                if (Method.HEAD.equals(session.getMethod())) {
                    directHeadHits.incrementAndGet();
                } else {
                    directGetHits.incrementAndGet();
                }
                return newFixedLengthResponse(Response.Status.OK, "video/MP2T", "OK");
            }
            return newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", "#EXTM3U\n");
        }
    }

    @Before
    public void setUp() throws Exception {
        client = new OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build();
        for (int p = 18430; p <= 18460; p++) {
            RedirectMockServer candidate = new RedirectMockServer(p);
            try {
                candidate.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
                server = candidate;
                port = p;
                break;
            } catch (Exception e) {
                try { candidate.stop(); } catch (Exception ignored) {}
            }
        }
        Assert.assertNotNull(server);
    }

    @After
    public void tearDown() {
        if (server != null) server.stop();
    }

    @Test
    public void followsChainedRedirectsWithHeadFallbackToGetAndMergesCookies() {
        Map<String, String> init = new LinkedHashMap<String, String>();
        init.put("User-Agent", "VLC/3.0.20\r\nEvil: injected");
        LegacyRedirectResolver.Result res = LegacyRedirectResolver.resolveWithClient(
            client,
            "http://127.0.0.1:" + port + "/hop1.php",
            init,
            LegacyRedirectResolver.MAX_HOPS
        );
        Assert.assertEquals("http://127.0.0.1:" + port + "/final/stream.m3u8", res.url);
        Assert.assertEquals(2, res.hops);
        Assert.assertEquals("sid=xyz789", res.headers.get("Cookie"));
        Assert.assertFalse(res.headers.get("User-Agent").contains("\n"));
    }

    @Test
    public void followsRedirectToRtspSchemeCleanly() {
        LegacyRedirectResolver.Result res = LegacyRedirectResolver.resolveWithClient(
            client,
            "http://127.0.0.1:" + port + "/to-rtsp.php",
            Collections.<String, String>emptyMap(),
            LegacyRedirectResolver.MAX_HOPS
        );
        Assert.assertEquals("rtsp://10.0.0.1:554/live/ch1", res.url);
        Assert.assertEquals(1, res.hops);
    }

    @Test
    public void doesNotIssueGetOnDirect200StreamAfterHeadSucceeds() {
        LegacyRedirectResolver.Result res = LegacyRedirectResolver.resolveWithClient(
            client,
            "http://127.0.0.1:" + port + "/direct",
            Collections.<String, String>emptyMap(),
            LegacyRedirectResolver.MAX_HOPS
        );
        Assert.assertEquals(0, res.hops);
        Assert.assertEquals(1, server.directHeadHits.get());
        Assert.assertEquals("must not consume single-connection GET on 200 OK direct stream", 0, server.directGetHits.get());
    }
}

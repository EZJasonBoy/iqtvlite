package tv.iqtvlite.legacy;

import org.json.JSONArray;
import org.junit.Assert;
import org.junit.Test;

public class LegacyUpdaterTest {
    @Test
    public void updateClientUsesDefaultHostnameVerificationAndTlsOnly() throws Exception {
        okhttp3.OkHttpClient client = LegacyHttpClient.buildUpdateClient(
            javax.net.ssl.SSLContext.getInstance("TLS"));
        Assert.assertSame(new okhttp3.OkHttpClient().hostnameVerifier(), client.hostnameVerifier());
        Assert.assertFalse(client.followSslRedirects());
        Assert.assertTrue(client.followRedirects());
        for (okhttp3.ConnectionSpec spec : client.connectionSpecs()) Assert.assertTrue(spec.isTls());
    }

    private static JSONArray releases() throws Exception {
        return new JSONArray("["
            + "{\"tag_name\":\"v0.3.4\",\"draft\":false,\"prerelease\":false,\"assets\":["
            + "{\"name\":\"IQTV-Lite-v0.3.4.apk\",\"browser_download_url\":\"https://x/main.apk\"},"
            + "{\"name\":\"IQTV-Lite-android4-legacy-latest.apk\",\"browser_download_url\":\"https://x/polluted.apk\"}]},"
            + "{\"tag_name\":\"v0.3.4-legacy\",\"draft\":false,\"prerelease\":false,\"assets\":["
            + "{\"name\":\"IQTV-Lite-android4-legacy-v0.3.4-legacy.apk\",\"browser_download_url\":\"https://x/ver.apk\"},"
            + "{\"name\":\"IQTV-Lite-android4-legacy-latest.apk\",\"browser_download_url\":\"https://x/latest.apk\"}]},"
            + "{\"tag_name\":\"latest\",\"draft\":false,\"prerelease\":false,\"assets\":["
            + "{\"name\":\"IQTV-Lite-android4-legacy-latest.apk\",\"browser_download_url\":\"https://x/rolling.apk\"}]}"
            + "]");
    }

    @Test
    public void selectsOnlyLegacyChannelReleases() throws Exception {
        LegacyUpdater.ReleaseInfo info = LegacyUpdater.selectLegacyRelease(releases(), "0.3.3-legacy");
        Assert.assertNotNull(info);
        Assert.assertEquals("v0.3.4-legacy", info.tag);
        Assert.assertEquals("https://x/latest.apk", info.downloadUrl);
    }

    @Test
    public void reportsNoUpdateWhenLocalIsCurrent() throws Exception {
        Assert.assertNull(LegacyUpdater.selectLegacyRelease(releases(), "0.3.4-legacy"));
        Assert.assertNull(LegacyUpdater.selectLegacyRelease(releases(), "0.5.0-legacy"));
    }

    @Test
    public void ignoresMainlineOnlyReleaseSets() throws Exception {
        JSONArray mainlineOnly = new JSONArray("["
            + "{\"tag_name\":\"v0.3.4\",\"draft\":false,\"prerelease\":false,\"assets\":["
            + "{\"name\":\"IQTV-Lite-android4-legacy-latest.apk\",\"browser_download_url\":\"https://x/buried.apk\"}]}"
            + "]");
        Assert.assertNull(LegacyUpdater.selectLegacyRelease(mainlineOnly, "0.3.3-legacy"));
    }

    @Test
    public void skipsDraftAndPrereleaseLegacyReleases() throws Exception {
        JSONArray data = new JSONArray("["
            + "{\"tag_name\":\"v0.4.0-legacy\",\"draft\":true,\"prerelease\":false,\"assets\":[]},"
            + "{\"tag_name\":\"v0.3.9-legacy\",\"draft\":false,\"prerelease\":true,\"assets\":[]},"
            + "{\"tag_name\":\"v0.3.4-legacy\",\"draft\":false,\"prerelease\":false,\"assets\":[]}"
            + "]");
        LegacyUpdater.ReleaseInfo info = LegacyUpdater.selectLegacyRelease(data, "0.3.3-legacy");
        Assert.assertNotNull(info);
        Assert.assertEquals("v0.3.4-legacy", info.tag);
        Assert.assertEquals(
            "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.4-legacy/IQTV-Lite-android4-legacy-latest.apk",
            info.downloadUrl);
    }

    @Test
    public void comparesVersionsIgnoringLegacySuffix() {
        Assert.assertTrue(LegacyUpdater.isNewer("v0.3.5-legacy", "0.3.4-legacy"));
        Assert.assertFalse(LegacyUpdater.isNewer("v0.3.4-legacy", "0.3.4-legacy"));
        Assert.assertFalse(LegacyUpdater.isNewer("v0.3.4-legacy", "0.3.5-legacy"));
    }

    @Test
    public void legacyWebFallbackParsesOnlyLegacyChannelAndIgnoresMainlineAssets() {
        String mixedHtml = "<title>Release IQTV Lite Legacy Latest (0.3.5-legacy)</title>"
            + "<a href=\"/zqs1qiwan/iqtvlite/releases/download/v0.9.0/IQTV-Lite-v0.9.0.apk\">main</a>"
            + "<a href=\"/zqs1qiwan/iqtvlite/releases/download/legacy-latest/IQTV-Lite-android4-legacy-v0.3.5-legacy.apk\">leg</a>";
        LegacyUpdater.ReleaseInfo info = LegacyUpdater.parseLegacyLatestHtml(mixedHtml, "0.3.4-legacy");
        Assert.assertNotNull(info);
        Assert.assertEquals("v0.3.5-legacy", info.tag);
        Assert.assertEquals(
            "https://github.com/zqs1qiwan/iqtvlite/releases/download/legacy-latest/IQTV-Lite-android4-legacy-latest.apk",
            info.downloadUrl
        );

        Assert.assertNull(LegacyUpdater.parseLegacyLatestHtml(mixedHtml, "0.3.5-legacy"));
        String mainlineOnlyHtml = "<a href=\"/zqs1qiwan/iqtvlite/releases/download/v0.9.0/IQTV-Lite-v0.9.0.apk\">main</a>";
        Assert.assertNull(LegacyUpdater.parseLegacyLatestHtml(mainlineOnlyHtml, "0.3.4-legacy"));

        // legacy-latest 页含历史残留旧包时，必须选出最高版本
        String multiVersionHtml =
            "<a href=\"/zqs1qiwan/iqtvlite/releases/download/legacy-latest/IQTV-Lite-android4-legacy-v0.3.4-legacy.apk\">old</a>"
            + "<a href=\"/zqs1qiwan/iqtvlite/releases/download/legacy-latest/IQTV-Lite-android4-legacy-v0.3.5-legacy.apk\">new</a>";
        LegacyUpdater.ReleaseInfo highest = LegacyUpdater.parseLegacyLatestHtml(multiVersionHtml, "0.3.4-legacy");
        Assert.assertNotNull(highest);
        Assert.assertEquals("v0.3.5-legacy", highest.tag);
    }
}

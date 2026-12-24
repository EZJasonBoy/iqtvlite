package tv.iqtvlite.legacy;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * GitHub Releases 自更新检查与 APK 下载安装器。
 *
 * 老安卓（Android 4.2~6.0）是独立通道：`applicationId=tv.iqtvlite.legacy`、
 * versionName 带 `-legacy` 后缀、release tag 也是独立的（`v0.3.4-legacy`，
 * 滚动 tag `legacy-latest`，`make_latest=false` 不抢主线的 latest 指针）。
 * 因此这里只扫 legacy 通道自己的 release，绝不去主线 release 里挑 APK；
 * 反过来主线 UpdateChecker 也拒绝 legacy 资产，两个通道互不越界。
 */
public final class LegacyUpdater {
    private static final String REPO_RELEASES_API = "https://api.github.com/repos/zqs1qiwan/iqtvlite/releases?per_page=30";
    private static final String LEGACY_LATEST_WEB = "https://github.com/zqs1qiwan/iqtvlite/releases/tag/legacy-latest";
    private static final String LEGACY_LATEST_DOWNLOAD =
        "https://github.com/zqs1qiwan/iqtvlite/releases/download/legacy-latest/IQTV-Lite-android4-legacy-latest.apk";
    private static final String LEGACY_TAG_SUFFIX = "-legacy";
    private static final String LEGACY_APK_LATEST_NAME = "IQTV-Lite-android4-legacy-latest.apk";
    private static final String LEGACY_APK_PREFIX = "IQTV-Lite-android4-legacy-";
    private static final Pattern TAG_IN_HTML = Pattern.compile("/releases/tag/([^\\s\"'/?#]+)");
    private static final Pattern LEGACY_APK_VER_IN_HTML = Pattern.compile(
        "IQTV-Lite-android4-legacy-(v[0-9]+(?:\\.[0-9]+)*-legacy)\\.apk",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern LEGACY_TITLE_VER_IN_HTML = Pattern.compile(
        "Legacy Latest \\((v?[0-9]+(?:\\.[0-9]+)*-legacy)\\)",
        Pattern.CASE_INSENSITIVE
    );

    public static final class ReleaseInfo {
        public final String tag;
        public final String downloadUrl;

        public ReleaseInfo(String tag, String downloadUrl) {
            this.tag = tag;
            this.downloadUrl = downloadUrl;
        }
    }

    public interface DownloadCallback {
        void onProgress(int percent);
    }

    private LegacyUpdater() {}

    public static ReleaseInfo checkLatest(String localVersion) throws Exception {
        OkHttpClient client = LegacyHttpClient.get();
        String ua = "IQTV-Lite-Legacy/" + (localVersion == null ? "0.3.4-legacy" : localVersion) + " (Android)";

        Exception apiError = null;
        try {
            Request listReq = new Request.Builder()
                .url(REPO_RELEASES_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", ua)
                .build();
            Response listResp = client.newCall(listReq).execute();
            try {
                if (listResp.isSuccessful() && listResp.body() != null) {
                    JSONArray releases = new JSONArray(listResp.body().string());
                    ReleaseInfo latest = selectLegacyRelease(releases, null);
                    if (latest != null) return isNewer(latest.tag, localVersion) ? latest : null;
                } else {
                    apiError = new RuntimeException("GitHub API HTTP " + listResp.code());
                }
            } finally {
                listResp.close();
            }
        } catch (Exception e) {
            apiError = e;
        }

        // 回退：仅访问 Legacy 独立滚动页 releases/tag/legacy-latest（绝不触碰主线 /releases/latest）
        Request webReq = new Request.Builder()
            .url(LEGACY_LATEST_WEB)
            .header("User-Agent", ua)
            .build();
        Response webResp = client.newCall(webReq).execute();
        try {
            if (!webResp.isSuccessful() || webResp.body() == null) {
                throw apiError != null ? apiError : new RuntimeException("HTTP " + webResp.code());
            }
            return parseLegacyLatestHtml(webResp.body().string(), localVersion);
        } finally {
            webResp.close();
        }
    }

    /** 从 `releases/tag/legacy-latest` 页面提取仅限 legacy 通道的最高版本号（忽略一切主线资产与旧残留版本）。 */
    static ReleaseInfo parseLegacyLatestHtml(String html, String localVersion) {
        if (html == null || html.isEmpty()) return null;
        String bestTag = "";
        Matcher apkMatcher = LEGACY_APK_VER_IN_HTML.matcher(html);
        while (apkMatcher.find()) {
            String candidate = normalizeLegacyTag(apkMatcher.group(1));
            if (!candidate.isEmpty() && (bestTag.isEmpty() || isNewer(candidate, bestTag))) {
                bestTag = candidate;
            }
        }
        Matcher titleMatcher = LEGACY_TITLE_VER_IN_HTML.matcher(html);
        while (titleMatcher.find()) {
            String candidate = normalizeLegacyTag(titleMatcher.group(1));
            if (!candidate.isEmpty() && (bestTag.isEmpty() || isNewer(candidate, bestTag))) {
                bestTag = candidate;
            }
        }
        if (bestTag.isEmpty() || !isNewer(bestTag, localVersion)) return null;
        return new ReleaseInfo(bestTag, LEGACY_LATEST_DOWNLOAD);
    }

    private static String normalizeLegacyTag(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.isEmpty()) return "";
        if (!t.startsWith("v") && !t.startsWith("V")) {
            t = "v" + t;
        }
        return t;
    }

    /**
     * 从 release 列表里挑出最新的 legacy 通道版本；没更新时返回 null。
     * 只接受 tag 以 `-legacy` 结尾、非 draft / 非 prerelease 的 release。
     */
    static ReleaseInfo selectLegacyRelease(JSONArray releases, String localVersion) {
        if (releases == null) return null;
        String bestTag = "";
        String bestUrl = "";
        for (int i = 0; i < releases.length(); i++) {
            JSONObject rel = releases.optJSONObject(i);
            if (rel == null) continue;
            if (rel.optBoolean("draft", false) || rel.optBoolean("prerelease", false)) continue;
            String tag = rel.optString("tag_name", "").trim();
            if (!tag.toLowerCase(Locale.US).endsWith(LEGACY_TAG_SUFFIX)) continue;
            if (!bestTag.isEmpty() && !isNewer(tag, bestTag)) continue;
            String url = pickLegacyApkUrl(rel.optJSONArray("assets"));
            if (url.isEmpty()) url = defaultLegacyUrlForTag(tag);
            bestTag = tag;
            bestUrl = url;
        }
        if (bestTag.isEmpty()) return null;
        if (!isNewer(bestTag, localVersion)) return null;
        return new ReleaseInfo(bestTag, bestUrl);
    }

    private static String pickLegacyApkUrl(JSONArray assets) {
        if (assets == null) return "";
        String fallbackUrl = "";
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null) continue;
            String name = a.optString("name", "");
            String url = a.optString("browser_download_url", "");
            if (LEGACY_APK_LATEST_NAME.equals(name) && !url.isEmpty()) {
                return url;
            }
            if (name.startsWith(LEGACY_APK_PREFIX) && name.endsWith(".apk") && fallbackUrl.isEmpty()) {
                fallbackUrl = url;
            }
        }
        return fallbackUrl;
    }

    static String defaultLegacyUrlForTag(String tag) {
        return "https://github.com/zqs1qiwan/iqtvlite/releases/download/" + tag + "/" + LEGACY_APK_LATEST_NAME;
    }

    static String extractTagFromRedirectOrHtml(String finalUrl, String html) {
        if (finalUrl != null) {
            String marker = "/releases/tag/";
            int idx = finalUrl.indexOf(marker);
            if (idx >= 0) {
                String tag = finalUrl.substring(idx + marker.length());
                int q = tag.indexOf('?');
                if (q >= 0) tag = tag.substring(0, q);
                int h = tag.indexOf('#');
                if (h >= 0) tag = tag.substring(0, h);
                tag = tag.trim();
                if (!tag.isEmpty()) return tag;
            }
        }
        if (html != null && !html.isEmpty()) {
            Matcher m = TAG_IN_HTML.matcher(html);
            if (m.find()) {
                String tag = m.group(1);
                if (tag != null && !tag.trim().isEmpty()) return tag.trim();
            }
        }
        return null;
    }

    public static File downloadApk(Context ctx, String downloadUrl, DownloadCallback callback) throws Exception {
        File cacheDir = ctx.getApplicationContext().getCacheDir();
        // API 17-23 系统 PackageInstaller 通过 file:// 访问 cache/updates/ 时，父目录必须具备 o+x 穿越权限。
        //noinspection ResultOfMethodCallIgnored
        cacheDir.setExecutable(true, false);
        File dir = new File(cacheDir, "updates");
        if (!dir.exists()) dir.mkdirs();
        //noinspection ResultOfMethodCallIgnored
        dir.setExecutable(true, false);
        //noinspection ResultOfMethodCallIgnored
        dir.setReadable(true, false);
        File target = new File(dir, "iqtvlite-legacy-update.apk");
        File tmp = new File(dir, "iqtvlite-legacy-update.apk.tmp");

        Request req = new Request.Builder()
            .url(downloadUrl)
            .header("User-Agent", "IQTV-Lite-Legacy/1.0")
            .build();
        Response resp = LegacyHttpClient.get().newCall(req).execute();
        boolean committed = false;
        try {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new RuntimeException("HTTP " + resp.code());
            }
            long total = resp.body().contentLength();
            InputStream is = resp.body().byteStream();
            FileOutputStream fos = new FileOutputStream(tmp);
            long downloaded = 0L;
            try {
                byte[] buf = new byte[16384];
                int lastPct = -1;
                int n;
                while ((n = is.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    downloaded += n;
                    if (total > 0 && callback != null) {
                        int pct = (int) Math.min(100L, (downloaded * 100L) / total);
                        if (pct != lastPct) {
                            lastPct = pct;
                            callback.onProgress(pct);
                        }
                    }
                }
                fos.getFD().sync();
            } finally {
                fos.close();
            }
            if (downloaded <= 0L || (total > 0L && downloaded != total)) {
                throw new RuntimeException("安装包下载不完整");
            }
            if (!isValidApkZip(tmp)) {
                throw new RuntimeException("安装包校验失败（非有效 APK）");
            }
            if (target.exists()) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
            if (!tmp.renameTo(target)) {
                throw new RuntimeException("保存安装包失败");
            }
            //noinspection ResultOfMethodCallIgnored
            target.setReadable(true, false);
            committed = true;
            return target;
        } finally {
            resp.close();
            if (!committed && tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    /** 校验下载文件非空且以 ZIP 魔数 `PK`（0x50 0x4B）开头，避免把 HTML 错误页或断流半截包交给系统安装器。 */
    static boolean isValidApkZip(File file) {
        if (file == null || !file.isFile() || file.length() < 4L) return false;
        java.io.FileInputStream fis = null;
        try {
            fis = new java.io.FileInputStream(file);
            int b0 = fis.read();
            int b1 = fis.read();
            return b0 == 0x50 && b1 == 0x4B;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (fis != null) {
                try { fis.close(); } catch (Exception ignored) {}
            }
        }
    }

    /** 清理 `cache/updates/` 与根目录遗留的历史更新 `.apk` / `.tmp`，避免挤占老盒子有限存储空间。 */
    public static int cleanOldUpdateFiles(File cacheDir) {
        if (cacheDir == null || !cacheDir.isDirectory()) return 0;
        int removed = 0;
        try {
            File updatesDir = new File(cacheDir, "updates");
            File[] updateFiles = updatesDir.listFiles();
            if (updateFiles != null) {
                for (File f : updateFiles) {
                    if (f != null && f.isFile()
                        && (f.getName().endsWith(".apk") || f.getName().endsWith(".tmp"))) {
                        if (f.delete()) removed++;
                    }
                }
            }
            File[] rootFiles = cacheDir.listFiles();
            if (rootFiles != null) {
                for (File f : rootFiles) {
                    if (f != null && f.isFile()
                        && f.getName().startsWith("update_")
                        && (f.getName().endsWith(".apk") || f.getName().endsWith(".tmp"))) {
                        if (f.delete()) removed++;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return removed;
    }

    public static Intent buildInstallIntent(Context ctx, File apkFile) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 24) {
            Uri contentUri = LegacyApkProvider.uriForApk(apkFile);
            intent.setDataAndType(contentUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            intent.setDataAndType(Uri.fromFile(apkFile), "application/vnd.android.package-archive");
        }
        return intent;
    }

    public static boolean isNewer(String remoteTag, String localVersion) {
        int[] r = parseParts(remoteTag);
        int[] l = parseParts(localVersion);
        int len = Math.max(r.length, l.length);
        for (int i = 0; i < len; i++) {
            int rv = i < r.length ? r[i] : 0;
            int lv = i < l.length ? l[i] : 0;
            if (rv != lv) return rv > lv;
        }
        return false;
    }

    private static int[] parseParts(String raw) {
        if (raw == null) return new int[]{0};
        String s = raw.trim().toLowerCase(Locale.US);
        if (s.startsWith("v")) s = s.substring(1);
        int dash = s.indexOf('-');
        if (dash >= 0) s = s.substring(0, dash);
        String[] segs = s.split("\\.");
        int[] nums = new int[segs.length];
        for (int i = 0; i < segs.length; i++) {
            try {
                nums[i] = Integer.parseInt(segs[i].replaceAll("[^0-9]", ""));
            } catch (Exception ignored) {
                nums[i] = 0;
            }
        }
        return nums;
    }
}

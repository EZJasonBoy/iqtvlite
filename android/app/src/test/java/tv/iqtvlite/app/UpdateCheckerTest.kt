package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun parsesOfficialGithubReleaseAndSelectsVersionedApk() {
        val json = """
            {
              "tag_name": "v0.2.0",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "app-debug-androidTest.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.2.0/app-debug-androidTest.apk"
                },
                {
                  "name": "IQTV-Lite-latest.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.2.0/IQTV-Lite-latest.apk"
                },
                {
                  "name": "IQTV-Lite-v0.2.0.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.2.0/IQTV-Lite-v0.2.0.apk"
                }
              ]
            }
        """.trimIndent()

        val info = UpdateChecker.parseReleaseJson(json, "0.1.0")!!
        assertEquals("v0.2.0", info.latestTag)
        assertTrue(info.hasUpdate)
        assertEquals(
            "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.2.0/IQTV-Lite-v0.2.0.apk",
            info.downloadUrl,
        )

        val same = UpdateChecker.parseReleaseJson(json, "0.2.0")!!
        assertFalse(same.hasUpdate)
    }

    @Test
    fun ignoresNonNumericTagsPrereleasesAndValidationSuffix() {
        assertEquals(0, UpdateChecker.compareVersions("0.1.0", "latest"))
        assertEquals(0, UpdateChecker.compareVersions("0.1.0-validation", "v0.1.0"))
        assertTrue(UpdateChecker.compareVersions("0.1.0-validation", "v0.1.1") < 0)
        assertTrue(UpdateChecker.compareVersions("0.2.0", "v0.1.9") > 0)

        val rollingLatest = """{"tag_name":"latest","draft":false,"prerelease":false,"assets":[]}"""
        assertNull(UpdateChecker.parseReleaseJson(rollingLatest, "0.1.0"))

        val pre = """{"tag_name":"v0.2.0-rc1","draft":false,"prerelease":true,"assets":[]}"""
        assertNull(UpdateChecker.parseReleaseJson(pre, "0.1.0"))
    }

    @Test
    fun neverSelectsLegacyOrAbiSplitAssetsForMainlineUpdate() {
        // 真实回归：legacy 资产被挂到主线 release 上且排在 assets 首位时，
        // 旧逻辑会把手机构建当成更新包（tv.iqtvlite.legacy 装不上主线设备）。
        val json = """
            {
              "tag_name": "v0.3.4",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "IQTV-Lite-android4-legacy-latest.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.4/IQTV-Lite-android4-legacy-latest.apk"
                },
                {
                  "name": "IQTV-Lite-android4-legacy-v0.3.4-legacy.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.4/IQTV-Lite-android4-legacy-v0.3.4-legacy.apk"
                },
                {
                  "name": "IQTV-Lite-arm64-v8a-latest.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.4/IQTV-Lite-arm64-v8a-latest.apk"
                },
                {
                  "name": "IQTV-Lite-latest.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.4/IQTV-Lite-latest.apk"
                },
                {
                  "name": "IQTV-Lite-v0.3.4.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.4/IQTV-Lite-v0.3.4.apk"
                }
              ]
            }
        """.trimIndent()

        val info = UpdateChecker.parseReleaseJson(json, "0.3.3")!!
        assertEquals(
            "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.4/IQTV-Lite-v0.3.4.apk",
            info.downloadUrl,
        )
    }

    @Test
    fun fallsBackToUniversalUrlWhenOnlySplitOrLegacyAssetsExist() {
        val json = """
            {
              "tag_name": "v0.3.5",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "IQTV-Lite-android4-legacy-latest.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.5/IQTV-Lite-android4-legacy-latest.apk"
                },
                {
                  "name": "IQTV-Lite-arm64-v8a-latest.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.5/IQTV-Lite-arm64-v8a-latest.apk"
                }
              ]
            }
        """.trimIndent()

        val info = UpdateChecker.parseReleaseJson(json, "0.3.4")!!
        assertEquals(
            "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.5/IQTV-Lite-v0.3.5.apk",
            info.downloadUrl,
        )
    }

    @Test
    fun extractsVersionTagFromWebRedirectUrl() {
        assertEquals(
            "v0.2.1",
            UpdateChecker.extractTagFromRedirectOrHtml(
                "https://github.com/zqs1qiwan/iqtvlite/releases/tag/v0.2.1",
                "",
            ),
        )
        assertNull(
            UpdateChecker.extractTagFromRedirectOrHtml(
                "https://github.com/zqs1qiwan/iqtvlite/releases/tag/latest",
                "",
            ),
        )
        assertNull(
            UpdateChecker.extractTagFromRedirectOrHtml(
                "https://github.com/zqs1qiwan/iqtvlite/releases/tag/v0.3.5-legacy",
                "",
            ),
        )
    }

    @Test
    fun ignoresLegacyTaggedReleaseForMainlineUpdate() {
        val json = """
            {
              "tag_name": "v0.3.5-legacy",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "IQTV-Lite-android4-legacy-v0.3.5-legacy.apk",
                  "browser_download_url": "https://github.com/zqs1qiwan/iqtvlite/releases/download/v0.3.5-legacy/IQTV-Lite-android4-legacy-v0.3.5-legacy.apk"
                }
              ]
            }
        """.trimIndent()

        assertNull(UpdateChecker.parseReleaseJson(json, "0.3.4"))
    }
}

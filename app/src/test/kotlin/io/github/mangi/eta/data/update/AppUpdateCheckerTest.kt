package io.github.mangi.eta.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    @Test
    fun newerPatchVersionIsNewer() {
        assertTrue(AppUpdateChecker.isNewer("3.0.7", "3.0.6"))
    }

    @Test
    fun sameVersionIsNotNewer() {
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6"))
    }

    @Test
    fun olderVersionIsNotNewer() {
        assertFalse(AppUpdateChecker.isNewer("3.0.5", "3.0.6"))
    }

    @Test
    fun missingSegmentsCountAsZero() {
        assertTrue(AppUpdateChecker.isNewer("3.1", "3.0.9"))
        assertFalse(AppUpdateChecker.isNewer("3.0", "3.0.1"))
    }

    @Test
    fun vPrefixIsIgnored() {
        assertTrue(AppUpdateChecker.isNewer("v3.1.0", "3.0.6"))
        assertFalse(AppUpdateChecker.isNewer("v3.0.6", "3.0.6"))
    }

    @Test
    fun debugSuffixIsIgnored() {
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6-debug"))
        assertTrue(AppUpdateChecker.isNewer("3.0.10", "3.0.9-debug"))
    }

    @Test
    fun buildMetadataIsIgnored() {
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6+a1b2c3d"))
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6-debug+a1b2c3d"))
        assertTrue(AppUpdateChecker.isNewer("3.0.7", "3.0.6+a1b2c3d"))
    }

    @Test
    fun githubReleasePrefersArm64ApkAndKeepsBody() {
        val release = AppUpdateChecker.parseLatestRelease(
            """
            {
              "tag_name": "v3.1.0",
              "html_url": "https://github.com/Mangi-11/Eta/releases/tag/v3.1.0",
              "body": "修复若干问题\n新增应用内更新",
              "published_at": "2026-12-14T12:00:00Z",
              "assets": [
                {"name": "eta-3.1.0-x86_64.apk", "size": 100, "browser_download_url": "https://example.test/eta-x86_64.apk"},
                {"name": "eta-3.1.0-arm64-v8a.apk", "size": 16588838, "browser_download_url": "https://example.test/eta-arm64-v8a.apk"},
                {"name": "eta-3.1.0.zip", "size": 50, "browser_download_url": "https://example.test/eta.zip"}
              ]
            }
            """.trimIndent(),
        )
        assertEquals("3.1.0", release.version)
        assertEquals("https://github.com/Mangi-11/Eta/releases/tag/v3.1.0", release.url)
        assertEquals("https://example.test/eta-arm64-v8a.apk", release.apkUrl)
        assertEquals("修复若干问题\n新增应用内更新", release.releaseNotes)
        assertEquals("2026-12-14", release.publishedAt)
        assertEquals(16588838L, release.apkSizeBytes)
    }

    @Test
    fun githubReleaseWithoutApkAssetKeepsHtmlUrl() {
        val release = AppUpdateChecker.parseLatestRelease(
            """
            {
              "tag_name": "3.2.0",
              "html_url": "https://github.com/Mangi-11/Eta/releases/tag/3.2.0",
              "assets": [
                {"name": "eta-3.2.0.zip", "browser_download_url": "https://example.test/eta.zip"}
              ]
            }
            """.trimIndent(),
        )
        assertEquals("3.2.0", release.version)
        assertNull(release.apkUrl)
        assertNull(release.releaseNotes)
        assertNull(release.publishedAt)
        assertNull(release.apkSizeBytes)
        assertEquals("https://github.com/Mangi-11/Eta/releases/tag/3.2.0", release.url)
    }

    @Test
    fun customFeedJsonIsParsed() {
        val release = AppUpdateChecker.parseLatestRelease(
            """
            {
              "version": "v3.3.0",
              "apkUrl": "https://mirror.test/eta-3.3.0.apk",
              "notes": "自定义更新源说明",
              "publishedAt": "2026-12-14T12:00:00Z",
              "apkSize": 16588838
            }
            """.trimIndent(),
        )
        assertEquals("3.3.0", release.version)
        assertEquals("https://mirror.test/eta-3.3.0.apk", release.url)
        assertEquals("https://mirror.test/eta-3.3.0.apk", release.apkUrl)
        assertEquals("自定义更新源说明", release.releaseNotes)
        assertEquals("2026-12-14", release.publishedAt)
        assertEquals(16588838L, release.apkSizeBytes)
    }

    @Test
    fun customFeedSizeAndPlainPublishedDateAreParsed() {
        val release = AppUpdateChecker.parseLatestRelease(
            """
            {
              "version": "v3.4.0",
              "url": "https://mirror.test/releases/3.4.0",
              "apk_url": "https://mirror.test/eta-3.4.0.apk",
              "published_at": "2026-12-14",
              "size": 16588838
            }
            """.trimIndent(),
        )
        assertEquals("3.4.0", release.version)
        assertEquals("https://mirror.test/releases/3.4.0", release.url)
        assertEquals("https://mirror.test/eta-3.4.0.apk", release.apkUrl)
        assertEquals("2026-12-14", release.publishedAt)
        assertEquals(16588838L, release.apkSizeBytes)
    }
}

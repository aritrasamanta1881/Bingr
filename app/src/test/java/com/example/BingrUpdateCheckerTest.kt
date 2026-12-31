package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ui.BingrUpdateChecker
import com.example.ui.BingrUpdateParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BingrUpdateCheckerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(BingrUpdateChecker.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun isValidRepoSlug_validatesOwnerSlashRepo() {
        assertTrue(BingrUpdateParser.isValidRepoSlug("octocat/bingr-android"))
        assertTrue(BingrUpdateParser.isValidRepoSlug("my.org/bingr_app"))
        assertFalse(BingrUpdateParser.isValidRepoSlug(""))
        assertFalse(BingrUpdateParser.isValidRepoSlug("invalid"))
        assertFalse(BingrUpdateParser.isValidRepoSlug("https://github.com/owner/repo"))
    }

    @Test
    fun formatVersionLabel_avoidsDoubleVPrefix() {
        assertEquals("v1.2.3", BingrUpdateParser.formatVersionLabel("v1.2.3"))
        assertEquals("v1.2.3", BingrUpdateParser.formatVersionLabel("V1.2.3"))
        assertEquals("v1.2.3", BingrUpdateParser.formatVersionLabel("1.2.3"))
        assertEquals("v5", BingrUpdateParser.formatVersionLabel("5"))
        assertEquals("debug-apk-build-7-1", BingrUpdateParser.formatVersionLabel("debug-apk-build-7-1"))
    }

    @Test
    fun isRemoteNewer_handlesSemverTags() {
        assertTrue(BingrUpdateParser.isRemoteNewer("v1.1.0", 3, "1.0"))
        assertTrue(BingrUpdateParser.isRemoteNewer("1.0.1", 3, "1.0"))
        assertTrue(BingrUpdateParser.isRemoteNewer("v2.0", 3, "1.9.9"))
        assertFalse(BingrUpdateParser.isRemoteNewer("v1.0.0", 3, "1.0"))
        assertFalse(BingrUpdateParser.isRemoteNewer("v0.9.5", 3, "1.0"))
    }

    @Test
    fun isRemoteNewer_handlesWorkflowBuildTags() {
        assertTrue(BingrUpdateParser.isRemoteNewer("debug-apk-build-4-1", 3, "1.0"))
        assertTrue(BingrUpdateParser.isRemoteNewer("debug-apk-build-12-2", 3, "1.0"))
        assertFalse(BingrUpdateParser.isRemoteNewer("debug-apk-build-3-1", 3, "1.0"))
        assertFalse(BingrUpdateParser.isRemoteNewer("debug-apk-build-2-1", 3, "1.0"))
        assertTrue(BingrUpdateParser.isRemoteNewer("build-5", 3, "1.0"))
        assertTrue(BingrUpdateParser.isRemoteNewer("v4", 3, "1.0"))
        assertFalse(BingrUpdateParser.isRemoteNewer("v3", 3, "1.0"))
    }

    @Test
    fun parseLatestRelease_prefersApkAssetAndSkipsDrafts() {
        val json = """
            {
              "tag_name": "debug-apk-build-5-1",
              "name": "Debug APK Build #5",
              "draft": false,
              "html_url": "https://github.com/owner/repo/releases/tag/debug-apk-build-5-1",
              "body": "Bug fixes and faster playback.",
              "assets": [
                {
                  "name": "bingr-debug-build-5.apk",
                  "browser_download_url": "https://github.com/owner/repo/releases/download/debug-apk-build-5-1/bingr-debug-build-5.apk"
                }
              ]
            }
        """.trimIndent()

        val update = BingrUpdateParser.parseLatestRelease(
            jsonBody = json,
            installedVersionCode = 3,
            installedVersionName = "1.0",
        )
        assertNotNull(update)
        assertEquals("debug-apk-build-5-1", update?.tagName)
        assertEquals("Debug APK Build #5", update?.displayTitle)
        assertEquals("Bug fixes and faster playback.", update?.releaseNotes)
        assertTrue(update?.isDirectApkAsset == true)
        assertTrue(update?.downloadUrl?.endsWith(".apk") == true)

        val draftJson = json.replace("\"draft\": false", "\"draft\": true")
        assertNull(BingrUpdateParser.parseLatestRelease(draftJson, 3, "1.0"))
    }

    @Test
    fun parseLatestRelease_fallsBackToHtmlUrlAndRejectsNonHttps() {
        val noAssetJson = """
            {
              "tag_name": "v1.2.0",
              "name": "Bingr 1.2.0",
              "html_url": "https://github.com/owner/repo/releases/tag/v1.2.0",
              "body": "",
              "assets": []
            }
        """.trimIndent()
        val update = BingrUpdateParser.parseLatestRelease(noAssetJson, 3, "1.0")
        assertNotNull(update)
        assertFalse(update?.isDirectApkAsset == true)
        assertEquals("https://github.com/owner/repo/releases/tag/v1.2.0", update?.downloadUrl)

        val httpJson = noAssetJson.replace("https://", "http://")
        assertNull(BingrUpdateParser.parseLatestRelease(httpJson, 3, "1.0"))
    }

    @Test
    fun checkForUpdate_isUnthrottledAndCachesForOfflineFallback() = runTest {
        var fetchCalls = 0
        val releaseJson = """
            {
              "tag_name": "v1.2.0",
              "name": "Bingr v1.2.0",
              "draft": false,
              "html_url": "https://github.com/owner/repo/releases/tag/v1.2.0",
              "body": "Performance improvements.",
              "assets": [
                {
                  "name": "bingr-1.2.0.apk",
                  "browser_download_url": "https://github.com/owner/repo/releases/download/v1.2.0/bingr-1.2.0.apk"
                }
              ]
            }
        """.trimIndent()

        val checker = BingrUpdateChecker(
            context = context,
            repoSlug = "aritrasamanta1881/Bingr",
            installedVersionCode = 7,
            installedVersionName = "1.1.3",
            releaseJsonFetcher = { _, _ ->
                fetchCalls++
                releaseJson
            },
        )

        val first = checker.checkForUpdate(isOnline = true, nowMs = 1_000L)
        val second = checker.checkForUpdate(isOnline = true, nowMs = 1_500L)

        assertEquals(2, fetchCalls)
        assertNotNull(first)
        assertNotNull(second)
        assertEquals("v1.2.0", first?.versionLabel)
        assertEquals("v1.2.0", checker.getCachedUpdate()?.tagName)

        // Offline check should still return the cached update for the banner.
        val offlineResult = checker.checkForUpdate(isOnline = false, nowMs = 2_000L)
        assertEquals(2, fetchCalls)
        assertNotNull(offlineResult)
        assertEquals("v1.2.0", offlineResult?.tagName)
        assertEquals("Performance improvements.", offlineResult?.releaseNotes)
    }

    @Test
    fun checkForUpdate_doesNotSaveTimestampOrClearCacheOnError() = runTest {
        val prefs = context.getSharedPreferences(BingrUpdateChecker.PREFS_NAME, Context.MODE_PRIVATE)
        val newerJson = """
            {
              "tag_name": "v1.3.0",
              "name": "Bingr v1.3.0",
              "draft": false,
              "html_url": "https://github.com/owner/repo/releases/tag/v1.3.0",
              "body": "New update.",
              "assets": []
            }
        """.trimIndent()

        val initialChecker = BingrUpdateChecker(
            context = context,
            repoSlug = "aritrasamanta1881/Bingr",
            installedVersionCode = 7,
            installedVersionName = "1.1.3",
            releaseJsonFetcher = { _, _ -> newerJson },
        )
        assertNotNull(initialChecker.checkForUpdate(isOnline = true, nowMs = 10_000L))
        assertEquals(10_000L, prefs.getLong(BingrUpdateChecker.KEY_LAST_CHECK_MS, 0L))

        val failingChecker = BingrUpdateChecker(
            context = context,
            repoSlug = "aritrasamanta1881/Bingr",
            installedVersionCode = 7,
            installedVersionName = "1.1.3",
            releaseJsonFetcher = { _, _ -> null },
        )
        val afterError = failingChecker.checkForUpdate(isOnline = true, nowMs = 20_000L)
        assertEquals(10_000L, prefs.getLong(BingrUpdateChecker.KEY_LAST_CHECK_MS, 0L))
        assertEquals("v1.3.0", afterError?.tagName)

        val invalidJsonChecker = BingrUpdateChecker(
            context = context,
            repoSlug = "aritrasamanta1881/Bingr",
            installedVersionCode = 7,
            installedVersionName = "1.1.3",
            releaseJsonFetcher = { _, _ -> "{not-json" },
        )
        val afterInvalidJson = invalidJsonChecker.checkForUpdate(isOnline = true, nowMs = 30_000L)
        assertEquals(10_000L, prefs.getLong(BingrUpdateChecker.KEY_LAST_CHECK_MS, 0L))
        assertEquals("v1.3.0", afterInvalidJson?.tagName)
    }

    @Test
    fun checkForUpdate_clearsCacheWhenUpToDateOrUpgraded() = runTest {
        val newerJson = """
            {
              "tag_name": "v1.2.0",
              "name": "Bingr v1.2.0",
              "draft": false,
              "html_url": "https://github.com/owner/repo/releases/tag/v1.2.0",
              "body": "Update notes.",
              "assets": []
            }
        """.trimIndent()
        val sameVersionJson = """
            {
              "tag_name": "v1.1.3",
              "name": "Bingr v1.1.3",
              "draft": false,
              "html_url": "https://github.com/owner/repo/releases/tag/v1.1.3",
              "body": "Current release.",
              "assets": []
            }
        """.trimIndent()

        val oldChecker = BingrUpdateChecker(
            context = context,
            repoSlug = "aritrasamanta1881/Bingr",
            installedVersionCode = 7,
            installedVersionName = "1.1.3",
            releaseJsonFetcher = { _, _ -> newerJson },
        )
        assertNotNull(oldChecker.checkForUpdate(isOnline = true, nowMs = 1_000L))
        assertNotNull(oldChecker.getCachedUpdate())

        // Once the installed version catches up, getCachedUpdate() clears the stale cache offline.
        val upgradedChecker = BingrUpdateChecker(
            context = context,
            repoSlug = "aritrasamanta1881/Bingr",
            installedVersionCode = 8,
            installedVersionName = "1.2.0",
            releaseJsonFetcher = { _, _ -> null },
        )
        assertNull(upgradedChecker.getCachedUpdate())

        // Populate again and verify HTTP 200 with a non-newer release clears the cache too.
        assertNotNull(oldChecker.checkForUpdate(isOnline = true, nowMs = 2_000L))
        val upToDateChecker = BingrUpdateChecker(
            context = context,
            repoSlug = "aritrasamanta1881/Bingr",
            installedVersionCode = 7,
            installedVersionName = "1.1.3",
            releaseJsonFetcher = { _, _ -> sameVersionJson },
        )
        assertNull(upToDateChecker.checkForUpdate(isOnline = true, nowMs = 3_000L))
        assertNull(upToDateChecker.getCachedUpdate())
    }
}

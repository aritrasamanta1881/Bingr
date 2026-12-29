package com.example

import com.example.ui.BingrUpdateParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BingrUpdateCheckerTest {

    @Test
    fun isValidRepoSlug_validatesOwnerSlashRepo() {
        assertTrue(BingrUpdateParser.isValidRepoSlug("octocat/bingr-android"))
        assertTrue(BingrUpdateParser.isValidRepoSlug("my.org/bingr_app"))
        assertFalse(BingrUpdateParser.isValidRepoSlug(""))
        assertFalse(BingrUpdateParser.isValidRepoSlug("invalid"))
        assertFalse(BingrUpdateParser.isValidRepoSlug("https://github.com/owner/repo"))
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
}

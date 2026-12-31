package com.example.ui

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class GitHubReleaseUpdate(
    val tagName: String,
    val displayTitle: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val isDirectApkAsset: Boolean,
) {
    /**
     * Compact version label for banners (e.g. "v1.1.4" instead of "vv1.1.4").
     */
    val versionLabel: String
        get() = BingrUpdateParser.formatVersionLabel(tagName)
}

/**
 * Pure-Kotlin parser and version comparator for GitHub Releases latest endpoint payloads.
 */
object BingrUpdateParser {

    private val REPO_SLUG_REGEX = Regex("""^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$""")
    private val SEMVER_TAG_REGEX = Regex("""^[vV]?(\d+(?:\.\d+){1,3})(?:[-+].*)?$""")
    private val BUILD_NUMBER_TAG_REGEX = Regex("""^(?:debug-apk-build-|build-)(\d+)(?:-\d+)?$""", RegexOption.IGNORE_CASE)
    private val SINGLE_NUMBER_TAG_REGEX = Regex("""^[vV]?(\d+)$""")
    private const val MAX_NOTES_LENGTH = 1_200

    fun isValidRepoSlug(repoSlug: String): Boolean =
        REPO_SLUG_REGEX.matches(repoSlug.trim())

    fun formatVersionLabel(tagName: String): String {
        val clean = tagName.trim()
        if (clean.isEmpty()) return ""
        return when {
            SEMVER_TAG_REGEX.matches(clean) || SINGLE_NUMBER_TAG_REGEX.matches(clean) -> {
                if (clean.startsWith("v", ignoreCase = true)) "v${clean.drop(1)}" else "v$clean"
            }
            else -> clean
        }
    }

    fun parseLatestRelease(
        jsonBody: String,
        installedVersionCode: Int,
        installedVersionName: String,
    ): GitHubReleaseUpdate? {
        val json = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return null
        if (json.optBoolean("draft", false)) return null

        val tagName = json.optString("tag_name").trim()
        if (tagName.isEmpty()) return null

        if (!isRemoteNewer(tagName, installedVersionCode, installedVersionName)) {
            return null
        }

        val apkUrl = findFirstApkAssetUrl(json)
        val htmlUrl = json.optString("html_url").trim().takeIf(::isSafeHttpsUrl)
        val resolvedDownloadUrl = apkUrl ?: htmlUrl ?: return null

        val releaseName = json.optString("name").trim()
        val displayTitle = releaseName.ifBlank { tagName }
        val notes = sanitizeReleaseNotes(json.optString("body"))

        return GitHubReleaseUpdate(
            tagName = tagName,
            displayTitle = displayTitle,
            releaseNotes = notes,
            downloadUrl = resolvedDownloadUrl,
            isDirectApkAsset = apkUrl != null,
        )
    }

    internal fun isRemoteNewer(
        remoteTag: String,
        installedVersionCode: Int,
        installedVersionName: String,
    ): Boolean {
        val cleanTag = remoteTag.trim()
        if (cleanTag.isEmpty()) return false

        // 1. Semantic version tags (e.g. v1.2.0, 1.1, v2.0.1-beta)
        val remoteSemverMatch = SEMVER_TAG_REGEX.matchEntire(cleanTag)
        val localSemverMatch = SEMVER_TAG_REGEX.matchEntire(installedVersionName.trim())
        if (remoteSemverMatch != null && localSemverMatch != null) {
            return compareNumericSegments(
                remoteSemverMatch.groupValues[1],
                localSemverMatch.groupValues[1],
            ) > 0
        }

        // 2. CI workflow build tags (e.g. debug-apk-build-12-1, build-12)
        val buildMatch = BUILD_NUMBER_TAG_REGEX.matchEntire(cleanTag)
        if (buildMatch != null) {
            val remoteBuild = buildMatch.groupValues[1].toLongOrNull() ?: return false
            return remoteBuild > installedVersionCode.toLong()
        }

        // 3. Single integer release tags (e.g. v4, 5)
        val singleMatch = SINGLE_NUMBER_TAG_REGEX.matchEntire(cleanTag)
        if (singleMatch != null) {
            val remoteNumber = singleMatch.groupValues[1].toLongOrNull() ?: return false
            return remoteNumber > installedVersionCode.toLong()
        }

        return false
    }

    private fun compareNumericSegments(remote: String, local: String): Int {
        val remoteParts = remote.split('.').map { it.toLongOrNull() ?: 0L }
        val localParts = local.split('.').map { it.toLongOrNull() ?: 0L }
        val maxSize = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxSize) {
            val r = remoteParts.getOrElse(i) { 0L }
            val l = localParts.getOrElse(i) { 0L }
            if (r != l) return r.compareTo(l)
        }
        return 0
    }

    private fun findFirstApkAssetUrl(json: JSONObject): String? {
        val assets = json.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name").trim().lowercase()
            val url = asset.optString("browser_download_url").trim()
            if (name.endsWith(".apk") && isSafeHttpsUrl(url)) {
                return url
            }
        }
        return null
    }

    internal fun isSafeHttpsUrl(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true)

    private fun sanitizeReleaseNotes(rawBody: String): String {
        val normalized = rawBody
            .replace("\r\n", "\n")
            .lines()
            .map { it.trimEnd() }
            .joinToString("\n")
            .trim()
        if (normalized.length <= MAX_NOTES_LENGTH) return normalized
        return normalized.take(MAX_NOTES_LENGTH - 1).trimEnd() + "…"
    }
}

/**
 * Unthrottled GitHub Releases update checker that runs off the main thread on every cold launch.
 *
 * State persistence guarantees:
 * - Saves check metadata and updates cached release info only when GitHub returns HTTP 200 with valid JSON.
 * - Keeps the last discovered update cached in SharedPreferences so the top banner stays visible
 *   immediately on launch and during temporary offline periods.
 * - Automatically clears stale cache once the user installs the update or GitHub confirms no newer release.
 */
class BingrUpdateChecker(
    context: Context,
    private val repoSlug: String,
    private val installedVersionCode: Int,
    private val installedVersionName: String,
    private val releaseJsonFetcher: (urlString: String, versionName: String) -> String? = ::defaultFetchLatestReleaseJson,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Returns the cached update if it is still newer than the installed app version.
     * Clears any stale cached entry automatically after an in-place upgrade.
     */
    fun getCachedUpdate(): GitHubReleaseUpdate? {
        val cachedTag = prefs.getString(KEY_CACHED_TAG_NAME, null)?.trim().orEmpty()
        val cachedUrl = prefs.getString(KEY_CACHED_DOWNLOAD_URL, null)?.trim().orEmpty()
        if (cachedTag.isEmpty() || !BingrUpdateParser.isSafeHttpsUrl(cachedUrl)) {
            return null
        }

        if (!BingrUpdateParser.isRemoteNewer(cachedTag, installedVersionCode, installedVersionName)) {
            clearCachedUpdate()
            return null
        }

        val cachedTitle = prefs.getString(KEY_CACHED_DISPLAY_TITLE, null)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: cachedTag
        val cachedNotes = prefs.getString(KEY_CACHED_RELEASE_NOTES, null).orEmpty()
        val isDirectApk = prefs.getBoolean(KEY_CACHED_IS_DIRECT_APK, false)

        return GitHubReleaseUpdate(
            tagName = cachedTag,
            displayTitle = cachedTitle,
            releaseNotes = cachedNotes,
            downloadUrl = cachedUrl,
            isDirectApkAsset = isDirectApk,
        )
    }

    /**
     * Checks GitHub Releases without throttling.
     *
     * Returns:
     * - The fresh [GitHubReleaseUpdate] on HTTP 200 when a newer release exists (and caches it).
     * - `null` on HTTP 200 when the installed app is already up to date (and clears any cached entry).
     * - The cached [GitHubReleaseUpdate] (if still newer) when offline or on HTTP/network/parse errors,
     *   without updating [KEY_LAST_CHECK_MS].
     */
    suspend fun checkForUpdate(
        isOnline: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): GitHubReleaseUpdate? {
        if (!isOnline) return getCachedUpdate()

        val cleanSlug = repoSlug.trim()
        if (!BingrUpdateParser.isValidRepoSlug(cleanSlug)) return getCachedUpdate()

        return withContext(Dispatchers.IO) {
            try {
                val apiUrl = "https://api.github.com/repos/$cleanSlug/releases/latest"
                val body = releaseJsonFetcher(apiUrl, installedVersionName)
                if (body.isNullOrBlank()) return@withContext getCachedUpdate()

                val json = runCatching { JSONObject(body) }.getOrNull()
                    ?: return@withContext getCachedUpdate()

                // Persist last successful check timestamp only on HTTP 200 with valid JSON.
                prefs.edit().putLong(KEY_LAST_CHECK_MS, nowMs).apply()

                val parsed = BingrUpdateParser.parseLatestRelease(
                    jsonBody = body,
                    installedVersionCode = installedVersionCode,
                    installedVersionName = installedVersionName,
                )
                if (parsed != null) {
                    saveCachedUpdate(parsed)
                    return@withContext parsed
                }

                // Clear cached update only when HTTP 200 confirms the latest published release is not newer.
                val tagName = json.optString("tag_name").trim()
                val isDraft = json.optBoolean("draft", false)
                if (!isDraft && tagName.isNotEmpty() &&
                    !BingrUpdateParser.isRemoteNewer(tagName, installedVersionCode, installedVersionName)
                ) {
                    clearCachedUpdate()
                    return@withContext null
                }

                getCachedUpdate()
            } catch (_: Exception) {
                getCachedUpdate()
            }
        }
    }

    private fun saveCachedUpdate(update: GitHubReleaseUpdate) {
        prefs.edit()
            .putString(KEY_CACHED_TAG_NAME, update.tagName)
            .putString(KEY_CACHED_DISPLAY_TITLE, update.displayTitle)
            .putString(KEY_CACHED_RELEASE_NOTES, update.releaseNotes)
            .putString(KEY_CACHED_DOWNLOAD_URL, update.downloadUrl)
            .putBoolean(KEY_CACHED_IS_DIRECT_APK, update.isDirectApkAsset)
            .apply()
    }

    private fun clearCachedUpdate() {
        prefs.edit()
            .remove(KEY_CACHED_TAG_NAME)
            .remove(KEY_CACHED_DISPLAY_TITLE)
            .remove(KEY_CACHED_RELEASE_NOTES)
            .remove(KEY_CACHED_DOWNLOAD_URL)
            .remove(KEY_CACHED_IS_DIRECT_APK)
            .apply()
    }

    companion object {
        internal const val PREFS_NAME = "bingr_update_checker"
        internal const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_CACHED_TAG_NAME = "cached_tag_name"
        private const val KEY_CACHED_DISPLAY_TITLE = "cached_display_title"
        private const val KEY_CACHED_RELEASE_NOTES = "cached_release_notes"
        private const val KEY_CACHED_DOWNLOAD_URL = "cached_download_url"
        private const val KEY_CACHED_IS_DIRECT_APK = "cached_is_direct_apk"
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val READ_TIMEOUT_MS = 6_000

        private fun defaultFetchLatestReleaseJson(urlString: String, versionName: String): String? {
            var connection: HttpURLConnection? = null
            return try {
                connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = true
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    setRequestProperty("User-Agent", "Bingr-Android/$versionName")
                }
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    null
                } else {
                    connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        reader.readText()
                    }
                }
            } finally {
                connection?.disconnect()
            }
        }
    }
}

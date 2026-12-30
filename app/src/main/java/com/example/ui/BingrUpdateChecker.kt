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
)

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

    private fun isSafeHttpsUrl(url: String): Boolean =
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
 * Lightweight, throttled GitHub Releases update checker that runs off the main thread
 * and fails silently on network, rate-limit, or parsing errors.
 */
class BingrUpdateChecker(
    private val context: Context,
    private val repoSlug: String,
    private val installedVersionCode: Int,
    private val installedVersionName: String,
    private val throttleIntervalMs: Long = DEFAULT_THROTTLE_INTERVAL_MS,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    suspend fun checkForUpdateIfDue(
        isOnline: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): GitHubReleaseUpdate? {
        if (!isOnline) return null

        val cleanSlug = repoSlug.trim()
        if (!BingrUpdateParser.isValidRepoSlug(cleanSlug)) return null

        val lastCheckMs = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (lastCheckMs > 0L && nowMs - lastCheckMs < throttleIntervalMs) {
            return null
        }

        return withContext(Dispatchers.IO) {
            try {
                val apiUrl = "https://api.github.com/repos/$cleanSlug/releases/latest"
                val body = fetchLatestReleaseJson(apiUrl, installedVersionName)
                if (body.isNullOrBlank()) return@withContext null
                if (runCatching { JSONObject(body) }.isFailure) return@withContext null

                prefs.edit().putLong(KEY_LAST_CHECK_MS, nowMs).apply()

                BingrUpdateParser.parseLatestRelease(
                    jsonBody = body,
                    installedVersionCode = installedVersionCode,
                    installedVersionName = installedVersionName,
                )
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun fetchLatestReleaseJson(urlString: String, versionName: String): String? {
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

    companion object {
        private const val PREFS_NAME = "bingr_update_checker"
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val READ_TIMEOUT_MS = 6_000
        const val DEFAULT_THROTTLE_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 hours
    }
}

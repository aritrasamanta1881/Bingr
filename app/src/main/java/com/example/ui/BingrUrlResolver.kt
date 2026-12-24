package com.example.ui

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

const val BINGR_DIRECTORY_URL = "https://bingr.fans/"
private const val PREFS_NAME = "bingr_resolver_prefs"
private const val KEY_LAST_WORKING_URL = "last_working_url"
private const val KEY_CACHED_CANDIDATES = "cached_candidates"
private const val MAX_HTML_BYTES = 256 * 1024

private const val MOBILE_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

private val BLOCKED_HOSTS = setOf(
    "bingr.fans",
    "www.bingr.fans",
    "discord.gg",
    "discord.com",
    "t.me",
    "telegram.me",
    "image.tmdb.org",
    "static.cloudflareinsights.com",
    "challenges.cloudflare.com",
    "fonts.googleapis.com",
    "fonts.gstatic.com",
)

data class BingrEndpoint(
    val url: String,
    val host: String,
    val label: String = "",
)

data class ResolvedBingrResult(
    val activeUrl: String,
    val activeHost: String,
    val candidates: List<BingrEndpoint>,
    val fromDirectory: Boolean,
)

enum class BingrResolutionPhase {
    RESOLVING_DIRECTORY,
    PROBING_LIVE,
    OPENING_SITE,
}

/**
 * Pure HTML/JS parser and reachability classifier for https://bingr.fans/.
 * Kept free of Android framework calls so it can be unit-tested directly on the JVM.
 */
object BingrUrlParser {

    // Matches `var DOMAINS = [ ... ];` in bingr.fans inline script
    // Closing `]` and `}` must be escaped for Android's ICU regex engine.
    private val domainsArrayRegex = Regex(
        pattern = """(?:var|let|const)\s+DOMAINS\s*=\s*\[(.*?)\]""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    // Matches individual JS objects inside DOMAINS: { host: 'bingr.ac', label: 'Main' }
    private val objectBlockRegex = Regex(
        pattern = """\{(.*?)\}""",
        options = setOf(RegexOption.DOT_MATCHES_ALL),
    )
    private val hostPropRegex = Regex(
        pattern = """\b(?:host|url|href|domain)\s*:\s*['"]([^'"]+)['"]""",
        options = setOf(RegexOption.IGNORE_CASE),
    )
    private val labelPropRegex = Regex(
        pattern = """\blabel\s*:\s*['"]([^'"]*)['"]""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

    // Fallback: matches static <a ... class="...item..." href="https://...">
    private val itemAnchorRegex = Regex(
        pattern = """<a\b[^>]*\bclass\s*=\s*['"][^'"]*\bitem\b[^'"]*['"][^>]*\bhref\s*=\s*['"](https://[^'"]+)['"]""",
        options = setOf(RegexOption.IGNORE_CASE),
    )
    private val genericAnchorHrefRegex = Regex(
        pattern = """<a\b[^>]*\bhref\s*=\s*['"](https://[^'"]+)['"]""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

    private val validHostnameRegex = Regex(
        """^(?=.{4,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$""",
    )

    fun parseCandidates(html: String): List<BingrEndpoint> {
        if (html.isBlank()) return emptyList()

        val seenHosts = LinkedHashSet<String>()
        val results = mutableListOf<BingrEndpoint>()

        fun addCandidate(rawHostOrUrl: String, label: String = "") {
            val endpoint = normalizeEndpoint(rawHostOrUrl, label) ?: return
            if (seenHosts.add(endpoint.host)) {
                results.add(endpoint)
            }
        }

        // 1. Primary: Official `DOMAINS` array inside bingr.fans inline script (best-first order)
        val arrayMatch = domainsArrayRegex.find(html)
        if (arrayMatch != null) {
            val body = arrayMatch.groupValues[1]
            objectBlockRegex.findAll(body).forEach { objMatch ->
                val obj = objMatch.groupValues[1]
                val hostOrUrl = hostPropRegex.find(obj)?.groupValues?.getOrNull(1).orEmpty()
                val label = labelPropRegex.find(obj)?.groupValues?.getOrNull(1).orEmpty().trim()
                if (hostOrUrl.isNotBlank()) {
                    addCandidate(hostOrUrl, label)
                }
            }
        }

        // 2. Fallback: Static `<a class="item" href="https://...">` links if the site switches markup
        if (results.isEmpty()) {
            itemAnchorRegex.findAll(html).forEach { match ->
                addCandidate(match.groupValues[1])
            }
        }

        // 3. Last-resort fallback: Any non-blocked `https://...bingr...` anchor link
        if (results.isEmpty()) {
            genericAnchorHrefRegex.findAll(html).forEach { match ->
                val href = match.groupValues[1]
                val endpoint = normalizeEndpoint(href)
                if (endpoint != null && endpoint.host.contains("bingr")) {
                    addCandidate(endpoint.url)
                }
            }
        }

        return results
    }

    fun normalizeEndpoint(rawHostOrUrl: String, label: String = ""): BingrEndpoint? {
        val trimmed = rawHostOrUrl.trim()
        if (trimmed.isEmpty()) return null

        val candidateString = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> return null
            trimmed.contains("://") || trimmed.contains(":") -> return null
            else -> "https://$trimmed"
        }

        val parsed = runCatching { URL(candidateString) }.getOrNull() ?: return null
        if (!parsed.protocol.equals("https", ignoreCase = true)) return null
        if (!parsed.userInfo.isNullOrEmpty()) return null

        val host = parsed.host.lowercase(Locale.ROOT).trimEnd('.')
        if (host.isEmpty() || !validHostnameRegex.matches(host)) return null
        if (host in BLOCKED_HOSTS || host.endsWith(".bingr.fans")) return null

        val path = parsed.path?.takeIf { it.isNotEmpty() && it != "/" }.orEmpty()
        val normalizedUrl = "https://$host$path"
        return BingrEndpoint(url = normalizedUrl, host = host, label = label)
    }

    /**
     * Determines whether an HTTP response indicates a live Bingr host.
     * Cloudflare-protected hosts routinely return 403/503 with a JS challenge to non-browser
     * probes while loading normally in Android WebView; origin-down codes (520–530, 404, 410)
     * and connection/DNS failures are treated as unreachable.
     */
    fun isLiveHttpResponse(
        statusCode: Int,
        serverHeader: String?,
        cfMitigatedHeader: String?,
        hasCfRay: Boolean,
    ): Boolean {
        if (statusCode in 200..399) return true

        val isCloudflare = serverHeader?.contains("cloudflare", ignoreCase = true) == true || hasCfRay
        val isCfChallenge = cfMitigatedHeader?.contains("challenge", ignoreCase = true) == true

        if (isCfChallenge) return true
        if ((statusCode == 403 || statusCode == 503 || statusCode == 429) && isCloudflare) {
            return true
        }
        return false
    }

    fun extractHostDisplay(url: String): String {
        return runCatching {
            URL(url).host.lowercase(Locale.ROOT).removePrefix("www.")
        }.getOrElse {
            runCatching {
                Uri.parse(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
            }.getOrDefault(url)
        }.ifBlank { url }
    }
}

class BingrUrlResolver(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    suspend fun resolveLiveUrl(
        onPhaseChanged: (BingrResolutionPhase) -> Unit = {},
    ): ResolvedBingrResult? = withContext(Dispatchers.IO) {
        onPhaseChanged(BingrResolutionPhase.RESOLVING_DIRECTORY)

        val directoryHtml = fetchDirectoryHtml()
        val parsedCandidates = if (directoryHtml != null) {
            BingrUrlParser.parseCandidates(directoryHtml)
        } else {
            emptyList()
        }

        val fromDirectory = parsedCandidates.isNotEmpty()
        val candidateList = buildOrderedCandidates(parsedCandidates)
        if (fromDirectory) {
            saveCachedCandidates(parsedCandidates)
        }

        if (candidateList.isEmpty()) {
            return@withContext null
        }

        onPhaseChanged(BingrResolutionPhase.PROBING_LIVE)

        for (endpoint in candidateList) {
            if (isCandidateLive(endpoint.url)) {
                saveLastWorkingUrl(endpoint.url)
                return@withContext ResolvedBingrResult(
                    activeUrl = endpoint.url,
                    activeHost = endpoint.host,
                    candidates = candidateList,
                    fromDirectory = fromDirectory,
                )
            }
        }

        // If every probe failed (e.g. restrictive network/firewall), still return the top
        // freshly-fetched directory candidate or cached URL so WebView can attempt loading it.
        val fallback = candidateList.first()
        ResolvedBingrResult(
            activeUrl = fallback.url,
            activeHost = fallback.host,
            candidates = candidateList,
            fromDirectory = fromDirectory,
        )
    }

    private fun buildOrderedCandidates(directoryCandidates: List<BingrEndpoint>): List<BingrEndpoint> {
        if (directoryCandidates.isNotEmpty()) {
            // Preserve the exact best-first order declared by bingr.fans
            return directoryCandidates
        }

        val seen = LinkedHashSet<String>()
        val fallbackList = mutableListOf<BingrEndpoint>()

        fun add(rawUrl: String) {
            val endpoint = BingrUrlParser.normalizeEndpoint(rawUrl) ?: return
            if (seen.add(endpoint.host)) fallbackList.add(endpoint)
        }

        getLastWorkingUrl()?.let(::add)
        getCachedCandidates().forEach { add(it) }
        return fallbackList
    }

    private fun fetchDirectoryHtml(): String? {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(BINGR_DIRECTORY_URL)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 5_000
                readTimeout = 6_000
                useCaches = false
                setRequestProperty("User-Agent", MOBILE_USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                setRequestProperty("Cache-Control", "no-cache")
            }

            val status = connection.responseCode
            if (status !in 200..299) {
                return null
            }

            val contentBuilder = StringBuilder()
            BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                val buffer = CharArray(4096)
                var totalRead = 0
                while (totalRead < MAX_HTML_BYTES) {
                    val read = reader.read(buffer)
                    if (read == -1) break
                    contentBuilder.append(buffer, 0, read)
                    totalRead += read
                }
            }
            contentBuilder.toString()
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun isCandidateLive(targetUrl: String): Boolean {
        val headResult = probeUrl(targetUrl, method = "HEAD")
        if (headResult == ProbeOutcome.LIVE) return true
        if (headResult == ProbeOutcome.METHOD_NOT_ALLOWED) {
            return probeUrl(targetUrl, method = "GET") == ProbeOutcome.LIVE
        }
        return false
    }

    private enum class ProbeOutcome { LIVE, DEAD, METHOD_NOT_ALLOWED }

    private fun probeUrl(targetUrl: String, method: String): ProbeOutcome {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(targetUrl)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = true
                connectTimeout = 4_000
                readTimeout = 4_000
                useCaches = false
                setRequestProperty("User-Agent", MOBILE_USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
            }

            val code = connection.responseCode
            if (code == 405 || code == 501) {
                return ProbeOutcome.METHOD_NOT_ALLOWED
            }

            val isLive = BingrUrlParser.isLiveHttpResponse(
                statusCode = code,
                serverHeader = connection.getHeaderField("Server"),
                cfMitigatedHeader = connection.getHeaderField("cf-mitigated"),
                hasCfRay = !connection.getHeaderField("cf-ray").isNullOrBlank(),
            )
            if (isLive) ProbeOutcome.LIVE else ProbeOutcome.DEAD
        } catch (_: Exception) {
            ProbeOutcome.DEAD
        } finally {
            connection?.disconnect()
        }
    }

    private fun getLastWorkingUrl(): String? = prefs.getString(KEY_LAST_WORKING_URL, null)

    private fun saveLastWorkingUrl(url: String) {
        prefs.edit().putString(KEY_LAST_WORKING_URL, url).apply()
    }

    private fun getCachedCandidates(): List<String> {
        val raw = prefs.getString(KEY_CACHED_CANDIDATES, null).orEmpty()
        return raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun saveCachedCandidates(candidates: List<BingrEndpoint>) {
        val serialized = candidates.joinToString("\n") { it.url }
        prefs.edit().putString(KEY_CACHED_CANDIDATES, serialized).apply()
    }
}

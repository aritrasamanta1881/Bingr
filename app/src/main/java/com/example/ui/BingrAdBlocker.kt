package com.example.ui

import android.content.Context
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private const val ADBLOCK_PREFS_NAME = "bingr_adblock_prefs"
private const val KEY_ADBLOCK_ENABLED = "adblock_enabled"
private const val ADBLOCK_ASSET_FILE = "adblock_hosts.txt"

enum class NavigationDecision {
    ALLOW,
    BLOCK,
    ALLOW_EXTERNAL,
}

/**
 * Lightweight, zero-regex-hot-path ad and pop-up blocker tuned specifically for Bingr
 * (bingr.st and mirrors resolved from bingr.fans).
 *
 * Thread-safe: `shouldBlockSubresource` may be invoked concurrently from Chromium's IO thread.
 */
class BingrAdBlocker(
    initialBlockedHosts: Set<String> = DEFAULT_BLOCKED_HOSTS,
    initialEnabled: Boolean = true,
) {
    private val enabledRef = AtomicBoolean(initialEnabled)
    private val blockedCountRef = AtomicInteger(0)

    @Volatile
    private var blockedHosts: Set<String> = normalizeHostSet(initialBlockedHosts)

    @Volatile
    private var allowedBingrHosts: Set<String> = CORE_BINGR_HOSTS

    var onBlockedCountChanged: ((Int) -> Unit)? = null

    fun isEnabled(): Boolean = enabledRef.get()

    fun setEnabled(enabled: Boolean) {
        enabledRef.set(enabled)
    }

    fun getBlockedCount(): Int = blockedCountRef.get()

    fun resetBlockedCount() {
        blockedCountRef.set(0)
        onBlockedCountChanged?.invoke(0)
    }

    /**
     * Dynamically allow the live Bingr host(s) fetched from https://bingr.fans/
     * in addition to bingr.st and its subdomains.
     */
    fun updateAllowedBingrHosts(dynamicHosts: Collection<String>) {
        val updated = LinkedHashSet<String>(CORE_BINGR_HOSTS)
        dynamicHosts.forEach { raw ->
            val clean = cleanHost(raw)
            if (clean.isNotEmpty()) {
                updated.add(clean)
            }
        }
        allowedBingrHosts = updated
    }

    fun loadHostsFromAssets(context: Context) {
        val loaded = runCatching {
            context.assets.open(ADBLOCK_ASSET_FILE).bufferedReader(Charsets.UTF_8).use { reader ->
                parseHostList(reader.readText())
            }
        }.getOrNull()

        if (!loaded.isNullOrEmpty()) {
            blockedHosts = normalizeHostSet(loaded + DEFAULT_BLOCKED_HOSTS)
        }
    }

    /**
     * Called from WebViewClient.shouldInterceptRequest for subresources (scripts, images, XHRs, iframes).
     * Never blocks Bingr hosts, Cloudflare challenges, video streams (.m3u8, .mp4, .ts),
     * subtitles (.vtt, .srt), or core player assets.
     */
    fun shouldBlockSubresource(url: String?, isMainFrame: Boolean): Boolean {
        if (!enabledRef.get() || url.isNullOrBlank()) return false

        val parsed = parseSafeUri(url) ?: return false
        val scheme = parsed.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (scheme != "http" && scheme != "https") return false

        val host = cleanHost(parsed.host.orEmpty())
        if (host.isEmpty()) return false

        // Always allow Bingr domains and core infrastructure
        if (isBingrOrCoreHost(host)) return false

        // Never block video streams, segments, encryption keys, subtitles, or fonts
        val path = parsed.path?.lowercase(Locale.ROOT).orEmpty()
        if (!isMainFrame && isProtectedMediaPath(path)) return false

        // Block known ad, pop-under, and tracker domains (exact + parent subdomain match)
        if (isHostBlocked(host)) {
            recordBlocked()
            return true
        }

        // For subresources only, block unmistakable pop-under/ad-injection script paths
        if (!isMainFrame && isObviousAdScriptPath(path)) {
            recordBlocked()
            return true
        }

        return false
    }

    /**
     * Called from WebViewClient.shouldOverrideUrlLoading to stop unwanted off-site redirects,
     * pop-up hijack URLs, and external app-launch intents.
     */
    fun evaluateNavigation(
        url: String?,
        isMainFrame: Boolean,
        hasUserGesture: Boolean,
    ): NavigationDecision {
        if (url.isNullOrBlank()) return NavigationDecision.BLOCK

        val parsed = parseSafeUri(url) ?: return NavigationDecision.BLOCK
        val scheme = parsed.scheme?.lowercase(Locale.ROOT).orEmpty()

        // Allow inline about:blank only for non-top-level player iframe bootstrapping
        if (scheme == "about") {
            return if (!isMainFrame && url.equals("about:blank", ignoreCase = true)) {
                NavigationDecision.ALLOW
            } else {
                NavigationDecision.BLOCK
            }
        }

        // When ad blocker is disabled, keep normal web navigation and safe external intents
        if (!enabledRef.get()) {
            return if (scheme == "http" || scheme == "https") {
                NavigationDecision.ALLOW
            } else {
                NavigationDecision.ALLOW_EXTERNAL
            }
        }

        // Handle non-HTTP(S) schemes when ad blocker is enabled
        if (scheme != "http" && scheme != "https") {
            return when (scheme) {
                "mailto", "tel" -> if (hasUserGesture) {
                    NavigationDecision.ALLOW_EXTERNAL
                } else {
                    recordBlocked()
                    NavigationDecision.BLOCK
                }
                // Block intent://, market://, and other forced external app hijacks
                else -> {
                    recordBlocked()
                    NavigationDecision.BLOCK
                }
            }
        }

        val host = cleanHost(parsed.host.orEmpty())
        if (host.isEmpty()) {
            recordBlocked()
            return NavigationDecision.BLOCK
        }

        // Always allow bingr.st (and subdomains) plus active resolved Bingr mirrors
        if (isBingrOrCoreHost(host)) return NavigationDecision.ALLOW

        // Block any known ad, pop-under, or tracker domain immediately
        if (isHostBlocked(host)) {
            recordBlocked()
            return NavigationDecision.BLOCK
        }

        // Block suspicious ad-redirect query/path signatures
        val pathAndQuery = buildString {
            append(parsed.path?.lowercase(Locale.ROOT).orEmpty())
            val query = parsed.rawQuery?.lowercase(Locale.ROOT).orEmpty()
            if (query.isNotEmpty()) {
                append('?')
                append(query)
            }
        }
        if (isSuspiciousRedirectUrl(pathAndQuery)) {
            recordBlocked()
            return NavigationDecision.BLOCK
        }

        // Allow embedded player iframes (unless blocked above) so rotating video embeds keep playing
        if (!isMainFrame) {
            return NavigationDecision.ALLOW
        }

        // Main-frame navigation: allow only legitimate video embed/player domains in addition to Bingr
        if (isAllowedPlayerDomain(host)) {
            return NavigationDecision.ALLOW
        }

        // Block unexpected off-site main-frame redirects / pop-ups
        recordBlocked()
        return NavigationDecision.BLOCK
    }

    /**
     * Called from WebChromeClient.onJsConfirm / onJsAlert to silently cancel fake
     * "human verification" / "not a robot" / scam verification-code pop-ups.
     * Respects the ad blocker toggle and allows legitimate verification-code dialogs
     * on real Bingr login/account/settings pages.
     */
    fun shouldBlockVerificationDialog(message: String?, pageUrl: String?): Boolean {
        if (!enabledRef.get()) return false
        val normalized = normalizeDialogMessage(message) ?: return false

        if (ALWAYS_SCAM_DIALOG_PHRASES.any { normalized.contains(it) }) {
            recordBlocked()
            return true
        }

        if (ACCOUNT_SENSITIVE_DIALOG_PHRASES.any { normalized.contains(it) }) {
            if (!isBingrAccountPageUrl(pageUrl)) {
                recordBlocked()
                return true
            }
        }

        return false
    }

    private fun isBingrAccountPageUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val parsed = parseSafeUri(rawUrl) ?: return false
        val host = cleanHost(parsed.host.orEmpty())
        if (host.isEmpty() || !matchesAnyDomain(host, allowedBingrHosts)) return false
        val path = parsed.path?.lowercase(Locale.ROOT).orEmpty()
        return ACCOUNT_PAGE_PATH_REGEX.containsMatchIn(path)
    }

    private fun recordBlocked() {
        val count = blockedCountRef.incrementAndGet()
        onBlockedCountChanged?.invoke(count)
    }

    private fun isBingrOrCoreHost(host: String): Boolean {
        if (matchesAnyDomain(host, allowedBingrHosts)) return true
        if (matchesAnyDomain(host, CORE_INFRA_HOSTS)) return true
        return false
    }

    private fun isAllowedPlayerDomain(host: String): Boolean {
        if (matchesAnyDomain(host, ALLOWED_PLAYER_DOMAINS)) return true
        // Support rotating video player prefixes like player1.*, embed.*, stream.*
        return host.startsWith("player.") ||
            host.startsWith("embed.") ||
            host.startsWith("vidsrc.") ||
            host.startsWith("vidplay.") ||
            host.startsWith("vidsrcto.") ||
            host.startsWith("vidsrcme.") ||
            host.startsWith("vidfast.") ||
            host.startsWith("vidlink.") ||
            host.startsWith("vidnest.") ||
            host.startsWith("vidjoy.") ||
            host.startsWith("2embed.") ||
            host.startsWith("autoembed.") ||
            host.startsWith("multiembed.") ||
            host.startsWith("superembed.") ||
            host.startsWith("filemoon.") ||
            host.startsWith("streamtape.") ||
            host.startsWith("doodstream.") ||
            host.startsWith("mixdrop.") ||
            host.startsWith("rabbitstream.") ||
            host.startsWith("megacloud.") ||
            host.startsWith("dokicloud.") ||
            host.startsWith("upcloud.")
    }

    private fun isHostBlocked(host: String): Boolean {
        return matchesAnyDomain(host, blockedHosts)
    }

    private fun isProtectedMediaPath(path: String): Boolean {
        return PROTECTED_MEDIA_EXTENSIONS.any { ext -> path.endsWith(ext) }
    }

    private fun isObviousAdScriptPath(path: String): Boolean {
        return OBVIOUS_AD_SCRIPT_MARKERS.any { marker -> path.contains(marker) }
    }

    private fun isSuspiciousRedirectUrl(pathAndQuery: String): Boolean {
        return SUSPICIOUS_REDIRECT_MARKERS.any { marker -> pathAndQuery.contains(marker) }
    }

    private fun matchesAnyDomain(host: String, domainSet: Set<String>): Boolean {
        if (host in domainSet) return true
        var dotIndex = host.indexOf('.')
        while (dotIndex != -1 && dotIndex < host.lastIndex) {
            val parent = host.substring(dotIndex + 1)
            if (parent in domainSet) return true
            dotIndex = host.indexOf('.', dotIndex + 1)
        }
        return false
    }

    private fun parseSafeUri(rawUrl: String): URI? {
        return runCatching { URI(rawUrl.trim()) }.getOrNull()
    }

    companion object {
        val CORE_BINGR_HOSTS = setOf(
            "bingr.st",
            "bingr.ac",
            "bingr.one",
            "bingr.fans",
        )

        private val CORE_INFRA_HOSTS = setOf(
            "challenges.cloudflare.com",
            "image.tmdb.org",
            "api.themoviedb.org",
            "fonts.googleapis.com",
            "fonts.gstatic.com",
            "cdnjs.cloudflare.com",
            "cdn.jsdelivr.net",
            "unpkg.com",
            "gstatic.com",
            "google.com",
            "accounts.google.com",
        )

        private val ALLOWED_PLAYER_DOMAINS = setOf(
            "vidsrc.to",
            "vidsrc.me",
            "vidsrc.in",
            "vidsrc.pm",
            "vidsrc.xyz",
            "vidsrc.cc",
            "vidsrc.net",
            "vidsrc.icu",
            "vidlink.pro",
            "vidplay.online",
            "vidplay.site",
            "vidplay.lol",
            "videasy.net",
            "vidbinge.com",
            "vidbinge.dev",
            "vidfast.pro",
            "vidnest.fun",
            "vidjoy.pro",
            "embed.su",
            "2embed.cc",
            "2embed.org",
            "autoembed.cc",
            "autoembed.co",
            "multiembed.mov",
            "superembed.stream",
            "moviesapi.club",
            "rivestream.org",
            "filemoon.sx",
            "filemoon.to",
            "streamtape.com",
            "streamtape.to",
            "dood.to",
            "dood.ws",
            "dood.li",
            "doodstream.com",
            "mixdrop.co",
            "mixdrop.ag",
            "voe.sx",
            "rabbitstream.net",
            "megacloud.tv",
            "megacloud.blog",
            "dokicloud.one",
            "upcloud.tv",
            "vizcloud.co",
            "mycloud.to",
            "cloudflarestream.com",
            "youtube.com",
            "youtu.be",
            "youtube-nocookie.com",
            "vimeo.com",
            "player.vimeo.com",
            "jwpcdn.com",
            "jwplayer.com",
            "vimeocdn.com",
        )

        private val PROTECTED_MEDIA_EXTENSIONS = listOf(
            ".m3u8",
            ".mp4",
            ".m4v",
            ".m4s",
            ".m4a",
            ".ts",
            ".webm",
            ".mkv",
            ".mpd",
            ".vtt",
            ".srt",
            ".ass",
            ".ssa",
            ".aac",
            ".key",
            ".woff2",
            ".woff",
            ".ttf",
        )

        private val OBVIOUS_AD_SCRIPT_MARKERS = listOf(
            "/popunder",
            "/pop-under",
            "/clickunder",
            "/pop.js",
            "/pu.js",
            "/adtag.js",
            "/adblock-detector",
            "/anti-adblock",
            "/inpagepush",
            "/interstitial.js",
        )

        private val SUSPICIOUS_REDIRECT_MARKERS = listOf(
            "/afu.php",
            "/popunder",
            "/pop-under",
            "/clickunder",
            "zoneid=",
            "popunder=",
            "adserver",
            "utm_medium=pop",
            "subid=",
        )

        private val WHITESPACE_REGEX = Regex("""\s+""")

        private val ACCOUNT_PAGE_PATH_REGEX = Regex(
            """/(login|signin|sign-in|signup|sign-up|register|account|profile|settings|auth|reset-password|forgot-password|verify-email|my-space|myspace)(/|$)""",
        )

        private val ALWAYS_SCAM_DIALOG_PHRASES = listOf(
            "confirm you're human",
            "confirm you are human",
            "confirm you're not a robot",
            "confirm you are not a robot",
            "verify you're human",
            "verify you are human",
            "quick verification",
            "human verification",
            "not a robot",
            "are you a robot",
            "prove you're human",
            "prove you are human",
            "click ok to verify",
            "press ok to verify",
            "tap ok to verify",
        )

        private val ACCOUNT_SENSITIVE_DIALOG_PHRASES = listOf(
            "verification code",
            "enter the verification code",
            "resend code",
        )

        internal fun normalizeDialogMessage(message: String?): String? {
            if (message.isNullOrBlank()) return null
            return message
                .lowercase(Locale.ROOT)
                .replace('\u2019', '\'')
                .replace('\u2018', '\'')
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .takeIf { it.isNotEmpty() }
        }

        val DEFAULT_BLOCKED_HOSTS = setOf(
            "popads.net",
            "popcash.net",
            "propellerads.com",
            "propellerclick.com",
            "propu.sh",
            "monetag.com",
            "adsterra.com",
            "highperformanceformat.com",
            "highcpmgate.com",
            "highcpmrevenuegate.com",
            "effectivecpmrate.com",
            "profitabledisplaynetwork.com",
            "profitablecpmrate.com",
            "profitableratecpm.com",
            "exoclick.com",
            "exosrv.com",
            "realsrv.com",
            "trafficjunky.net",
            "trafficjunky.com",
            "trafficstars.com",
            "juicyads.com",
            "hilltopads.com",
            "hilltopads.net",
            "clickadu.com",
            "clickaine.com",
            "adcash.com",
            "acscdn.com",
            "aclib.net",
            "galaksion.com",
            "onclicka.com",
            "admaven.com",
            "ad-maven.com",
            "bidvertiser.com",
            "zeropark.com",
            "pushground.com",
            "richads.com",
            "evadav.com",
            "mgid.com",
            "taboola.com",
            "outbrain.com",
            "revcontent.com",
            "adskeeper.com",
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "googletagservices.com",
            "googletagmanager.com",
            "google-analytics.com",
            "adservice.google.com",
            "pubmatic.com",
            "rubiconproject.com",
            "openx.net",
            "casalemedia.com",
            "criteo.com",
            "criteo.net",
            "adnxs.com",
            "adsrvr.org",
            "amazon-adsystem.com",
            "media.net",
            "histats.com",
            "whos.amung.us",
            "shorte.st",
            "adf.ly",
            "ouo.io",
            "linkvertise.com",
            "work.ink",
            "loot-link.com",
            "lootdest.com",
            "lootlinks.co",
        )

        fun parseHostList(content: String): Set<String> {
            val result = LinkedHashSet<String>()
            content.lineSequence().forEach { line ->
                val cleaned = line.substringBefore('#').trim().lowercase(Locale.ROOT).trimEnd('.')
                if (cleaned.isNotEmpty() && cleaned.contains('.') && !cleaned.contains(' ')) {
                    result.add(cleaned)
                }
            }
            return result
        }

        private fun normalizeHostSet(hosts: Set<String>): Set<String> {
            return hosts.mapNotNull { raw ->
                val c = cleanHost(raw)
                c.takeIf { it.isNotEmpty() }
            }.toSet()
        }

        fun cleanHost(raw: String): String {
            return raw.trim().lowercase(Locale.ROOT).trimEnd('.').removePrefix("www.")
        }

        fun emptyWebResourceResponse(): WebResourceResponse {
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                200,
                "OK",
                emptyMap(),
                ByteArrayInputStream(ByteArray(0)),
            )
        }
    }
}

class BingrAdBlockPreferences(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences(ADBLOCK_PREFS_NAME, Context.MODE_PRIVATE)

    fun isAdBlockEnabled(): Boolean = prefs.getBoolean(KEY_ADBLOCK_ENABLED, true)

    fun setAdBlockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ADBLOCK_ENABLED, enabled).apply()
    }

    /**
     * Returns normalized (x, y) coordinates in 0f..1f within the safe screen bounds.
     * Defaults to bottom-right corner (1f, 1f).
     */
    fun getShieldPosition(): Pair<Float, Float> {
        val x = prefs.getFloat(KEY_SHIELD_POS_X, 1f).coerceIn(0f, 1f)
        val y = prefs.getFloat(KEY_SHIELD_POS_Y, 1f).coerceIn(0f, 1f)
        return x to y
    }

    fun saveShieldPosition(xFraction: Float, yFraction: Float) {
        prefs.edit()
            .putFloat(KEY_SHIELD_POS_X, xFraction.coerceIn(0f, 1f))
            .putFloat(KEY_SHIELD_POS_Y, yFraction.coerceIn(0f, 1f))
            .apply()
    }

    companion object {
        private const val KEY_SHIELD_POS_X = "shield_pos_x"
        private const val KEY_SHIELD_POS_Y = "shield_pos_y"
    }
}

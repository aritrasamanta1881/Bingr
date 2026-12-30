package com.example.ui

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class WebLoadError(
    val errorCode: Int,
    val description: String,
    val failingUrl: String,
)

data class BingrUiState(
    val targetUrl: String? = null,
    val activeHost: String? = null,
    val currentUrl: String = BINGR_DIRECTORY_URL,
    val pageTitle: String = "Bingr",
    val candidates: List<BingrEndpoint> = emptyList(),
    val failedHosts: Set<String> = emptySet(),
    val resolutionPhase: BingrResolutionPhase = BingrResolutionPhase.RESOLVING_DIRECTORY,
    val hasCompletedInitialLoad: Boolean = false,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isInitialSplashVisible: Boolean = true,
    val isRetryLoading: Boolean = false,
    val isWebViewHidden: Boolean = false,
    val lastFailedUrl: String? = null,
    val canGoBack: Boolean = false,
    val isOffline: Boolean = false,
    val loadError: WebLoadError? = null,
    val isInFullscreenVideo: Boolean = false,
    val siteFavicon: Bitmap? = null,
    val isAdBlockEnabled: Boolean = true,
    val blockedCount: Int = 0,
)

const val BINGR_FALLBACK_URL = "https://bingr.st/"

class BingrViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(BingrUiState())
    val uiState: StateFlow<BingrUiState> = _uiState.asStateFlow()

    // Dedicated high-frequency progress flow so progress ticks never recompose the WebView container
    private val _loadingProgress = MutableStateFlow(10)
    val loadingProgress: StateFlow<Int> = _loadingProgress.asStateFlow()

    // Dedicated high-frequency pull-to-refresh drag fraction flow
    private val _pullFraction = MutableStateFlow(0f)
    val pullFraction: StateFlow<Float> = _pullFraction.asStateFlow()

    private var hadMainFrameErrorForCurrentLoad: Boolean = false

    fun onResolutionStarted() {
        _loadingProgress.value = 12
        _uiState.update { state ->
            state.copy(
                resolutionPhase = BingrResolutionPhase.RESOLVING_DIRECTORY,
                isLoading = true,
                loadError = null,
                failedHosts = emptySet(),
                hasCompletedInitialLoad = false,
            )
        }
    }

    fun onResolutionPhaseChanged(phase: BingrResolutionPhase) {
        when (phase) {
            BingrResolutionPhase.RESOLVING_DIRECTORY -> {
                if (_loadingProgress.value < 16) _loadingProgress.value = 16
            }
            BingrResolutionPhase.PROBING_LIVE -> {
                if (_loadingProgress.value < 32) _loadingProgress.value = 32
            }
            BingrResolutionPhase.OPENING_SITE -> {
                if (_loadingProgress.value < 45) _loadingProgress.value = 45
            }
        }
        if (_uiState.value.resolutionPhase != phase) {
            _uiState.update { it.copy(resolutionPhase = phase) }
        }
    }

    fun onUrlResolved(result: ResolvedBingrResult) {
        if (_loadingProgress.value < 45) _loadingProgress.value = 45
        _uiState.update { state ->
            state.copy(
                targetUrl = result.activeUrl,
                activeHost = result.activeHost,
                currentUrl = result.activeUrl,
                candidates = result.candidates,
                failedHosts = emptySet(),
                resolutionPhase = BingrResolutionPhase.OPENING_SITE,
                hasCompletedInitialLoad = false,
                isLoading = true,
                loadError = null,
            )
        }
    }

    fun onResolutionUnavailable(errorMessage: String) {
        _loadingProgress.value = 100
        _pullFraction.value = 0f
        _uiState.update { state ->
            state.copy(
                isLoading = false,
                isRefreshing = false,
                isInitialSplashVisible = false,
                isRetryLoading = false,
                isWebViewHidden = true,
                loadError = WebLoadError(
                    errorCode = -1,
                    description = errorMessage,
                    failingUrl = BINGR_DIRECTORY_URL,
                ),
            )
        }
    }

    fun onPageStarted(url: String?, canGoBack: Boolean) {
        hadMainFrameErrorForCurrentLoad = false
        if (_loadingProgress.value < 48 || _loadingProgress.value >= 100) {
            _loadingProgress.value = 48
        }
        _uiState.update { state ->
            state.copy(
                currentUrl = url?.takeIf { it.isNotBlank() } ?: state.currentUrl,
                isLoading = true,
                loadError = null,
                canGoBack = canGoBack,
            )
        }
    }

    fun onProgressChanged(newProgress: Int) {
        val clamped = newProgress.coerceIn(0, 100)
        // Map WebView progress cleanly into 45..100 when splash is still showing
        _loadingProgress.value = if (_uiState.value.isInitialSplashVisible) {
            (45 + (clamped * 0.55f).toInt()).coerceIn(45, 100)
        } else {
            clamped
        }

        val current = _uiState.value
        val shouldBeLoading = clamped < 100
        val shouldDismissSplash =
            current.isInitialSplashVisible &&
                !current.isRetryLoading &&
                !current.isWebViewHidden &&
                current.targetUrl != null &&
                clamped >= 40
        if (current.isLoading != shouldBeLoading || shouldDismissSplash) {
            _uiState.update { state ->
                state.copy(
                    isLoading = shouldBeLoading,
                    isInitialSplashVisible = if (shouldDismissSplash) false else state.isInitialSplashVisible,
                )
            }
        }
    }

    fun onPageCommitVisible(url: String?, canGoBack: Boolean) {
        val isRealPage = isValidWebPageUrl(url)
        _uiState.update { state ->
            state.copy(
                currentUrl = url?.takeIf { it.isNotBlank() } ?: state.currentUrl,
                canGoBack = canGoBack,
                hasCompletedInitialLoad = if (!hadMainFrameErrorForCurrentLoad && isRealPage) true else state.hasCompletedInitialLoad,
                isInitialSplashVisible = if (!state.isWebViewHidden) false else state.isInitialSplashVisible,
                loadError = if (!hadMainFrameErrorForCurrentLoad && isRealPage && !state.isWebViewHidden) null else state.loadError,
            )
        }
    }

    fun onPageFinished(url: String?, canGoBack: Boolean): Boolean {
        _loadingProgress.value = 100
        _pullFraction.value = 0f
        val isRealPage = isValidWebPageUrl(url)
        val loadSucceeded = !hadMainFrameErrorForCurrentLoad && isRealPage
        _uiState.update { state ->
            state.copy(
                currentUrl = url?.takeIf { it.isNotBlank() } ?: state.currentUrl,
                isLoading = false,
                isRefreshing = false,
                hasCompletedInitialLoad = if (loadSucceeded) true else state.hasCompletedInitialLoad,
                isInitialSplashVisible = false,
                isRetryLoading = false,
                isWebViewHidden = if (loadSucceeded) false else state.isWebViewHidden,
                lastFailedUrl = if (loadSucceeded) null else state.lastFailedUrl,
                canGoBack = canGoBack,
                loadError = if (loadSucceeded) null else state.loadError,
            )
        }
        return loadSucceeded
    }

    private fun isValidWebPageUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    fun onHistoryUpdated(canGoBack: Boolean, url: String?) {
        val resolvedUrl = url?.takeIf { it.isNotBlank() }
        _uiState.update { state ->
            val nextUrl = resolvedUrl ?: state.currentUrl
            if (state.canGoBack == canGoBack && state.currentUrl == nextUrl) {
                state
            } else {
                state.copy(currentUrl = nextUrl, canGoBack = canGoBack)
            }
        }
    }

    fun onTitleReceived(title: String?) {
        val clean = title?.trim().orEmpty()
        if (clean.isNotEmpty() && !clean.startsWith("http") && clean != _uiState.value.pageTitle) {
            _uiState.update { it.copy(pageTitle = clean) }
        }
    }

    fun onFaviconReceived(icon: Bitmap?) {
        if (icon != null && icon.width >= 32 && icon.height >= 32) {
            _uiState.update { it.copy(siteFavicon = icon) }
        }
    }

    /**
     * Handles a main-frame WebView error. If it happens while opening the initial target
     * host and another mirror from bingr.fans hasn't been tried yet, returns that fallback
     * endpoint so BingrScreen can transparently fail over.
     */
    fun onMainFrameError(errorCode: Int, description: String, failingUrl: String): BingrEndpoint? {
        hadMainFrameErrorForCurrentLoad = true
        _pullFraction.value = 0f
        val state = _uiState.value

        if (!state.hasCompletedInitialLoad && !state.isOffline && state.candidates.isNotEmpty()) {
            val failingHost = BingrUrlParser.extractHostDisplay(failingUrl)
            val updatedFailed = state.failedHosts + failingHost
            val nextCandidate = state.candidates.firstOrNull { it.host !in updatedFailed }
            if (nextCandidate != null) {
                hadMainFrameErrorForCurrentLoad = false
                _loadingProgress.value = 38
                _uiState.update { current ->
                    current.copy(
                        targetUrl = nextCandidate.url,
                        activeHost = nextCandidate.host,
                        currentUrl = nextCandidate.url,
                        failedHosts = updatedFailed,
                        resolutionPhase = BingrResolutionPhase.OPENING_SITE,
                        isLoading = true,
                        isRefreshing = false,
                        loadError = null,
                    )
                }
                return nextCandidate
            }
        }

        val savedFailedUrl = failingUrl.takeIf(::isValidWebPageUrl)
        _loadingProgress.value = 100
        _uiState.update { current ->
            current.copy(
                isLoading = false,
                isRefreshing = false,
                isInitialSplashVisible = false,
                isRetryLoading = false,
                isWebViewHidden = true,
                lastFailedUrl = savedFailedUrl ?: current.lastFailedUrl,
                loadError = WebLoadError(
                    errorCode = errorCode,
                    description = description,
                    failingUrl = failingUrl,
                ),
            )
        }
        return null
    }

    fun onPullFractionChanged(fraction: Float) {
        _pullFraction.value = fraction
    }

    fun onRefreshStarted() {
        hadMainFrameErrorForCurrentLoad = false
        _uiState.update { it.copy(isRefreshing = true, isLoading = true, loadError = null) }
    }

    fun onRefreshFinished() {
        _pullFraction.value = 0f
        _uiState.update { it.copy(isRefreshing = false) }
    }

    fun clearErrorForRetry() {
        hadMainFrameErrorForCurrentLoad = false
        _loadingProgress.value = 18
        _uiState.update {
            it.copy(
                loadError = null,
                isLoading = true,
                isRetryLoading = true,
                isWebViewHidden = true,
                isInitialSplashVisible = false,
            )
        }
    }

    fun onNetworkStatusChanged(isOnline: Boolean) {
        val offline = !isOnline
        _uiState.update { state ->
            val nextSplash = if (offline && state.targetUrl == null) false else state.isInitialSplashVisible
            if (state.isOffline == offline && state.isInitialSplashVisible == nextSplash) {
                state
            } else {
                state.copy(
                    isOffline = offline,
                    isInitialSplashVisible = nextSplash,
                )
            }
        }
    }

    fun onFullscreenVideoChanged(inFullscreen: Boolean) {
        if (_uiState.value.isInFullscreenVideo != inFullscreen) {
            _uiState.update { it.copy(isInFullscreenVideo = inFullscreen) }
        }
    }

    fun setAdBlockEnabled(enabled: Boolean) {
        if (_uiState.value.isAdBlockEnabled != enabled) {
            _uiState.update { it.copy(isAdBlockEnabled = enabled) }
        }
    }

    fun onBlockedCountChanged(count: Int) {
        if (_uiState.value.blockedCount != count) {
            _uiState.update { it.copy(blockedCount = count) }
        }
    }
}

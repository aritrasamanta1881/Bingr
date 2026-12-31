package com.example.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BingrScreen(
    viewModel: BingrViewModel,
    onFullscreenModeChanged: (Boolean) -> Unit,
    onOpenFileChooser: (ValueCallback<Array<Uri>>, WebChromeClient.FileChooserParams?) -> Boolean,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val downloadStartedMsg = stringResource(R.string.toast_download_started)
    val unavailableErrorMsg = stringResource(R.string.error_no_live_url)
    val adBlockEnabledMsg = stringResource(R.string.adblock_toast_enabled)
    val adBlockDisabledMsg = stringResource(R.string.adblock_toast_disabled)
    val cacheClearedMsg = stringResource(R.string.toast_cache_cleared_keep_login)
    val pressBackAgainMsg = stringResource(R.string.toast_press_back_to_exit)
    val stillOfflineMsg = stringResource(R.string.toast_still_offline)
    val githubRepoSlug = stringResource(R.string.github_repo_slug)

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webViewInstanceKey by remember { mutableIntStateOf(0) }
    var pendingRecoveryUrl by remember { mutableStateOf<String?>(null) }
    var swipeRefreshRef by remember { mutableStateOf<BingrSwipeRefreshLayout?>(null) }
    var lastLoadedTargetUrl by remember { mutableStateOf<String?>(null) }
    var fullscreenView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    var showAdBlockSheet by remember { mutableStateOf(false) }
    var gestureState by remember { mutableStateOf(FullscreenGestureState()) }
    var lastBackPressAtMs by remember { mutableLongStateOf(0L) }
    var exitToast by remember { mutableStateOf<Toast?>(null) }
    val latestOnFullscreenModeChanged by rememberUpdatedState(onFullscreenModeChanged)

    val networkMonitor = remember(context) { NetworkMonitor(context) }
    val urlResolver = remember(context) { BingrUrlResolver(context) }
    val adBlockPrefs = remember(context) { BingrAdBlockPreferences(context) }
    val updateChecker = remember(context, githubRepoSlug) {
        BingrUpdateChecker(
            context = context,
            repoSlug = githubRepoSlug,
            installedVersionCode = BuildConfig.VERSION_CODE,
            installedVersionName = BuildConfig.VERSION_NAME,
        )
    }
    var availableUpdate by remember(updateChecker) {
        mutableStateOf(updateChecker.getCachedUpdate())
    }
    var showUpdateDialog by rememberSaveable { mutableStateOf(true) }
    val initialShieldPosition = remember(adBlockPrefs) { adBlockPrefs.getShieldPosition() }
    var shieldXFraction by remember { mutableStateOf(initialShieldPosition.first) }
    var shieldYFraction by remember { mutableStateOf(initialShieldPosition.second) }
    val adBlocker = remember {
        val initialEnabled = adBlockPrefs.isAdBlockEnabled()
        BingrAdBlocker(initialEnabled = initialEnabled).also { blocker ->
            blocker.onBlockedCountChanged = { count ->
                scope.launch(Dispatchers.Main.immediate) {
                    viewModel.onBlockedCountChanged(count)
                }
            }
        }
    }

    // Load persisted toggle state and assets/adblock_hosts.txt off the main thread
    LaunchedEffect(adBlocker) {
        val savedEnabled = adBlockPrefs.isAdBlockEnabled()
        adBlocker.setEnabled(savedEnabled)
        viewModel.setAdBlockEnabled(savedEnabled)
        withContext(Dispatchers.IO) {
            adBlocker.loadHostsFromAssets(context)
        }
    }

    // Keep dynamically resolved Bingr hosts allowed inside the ad blocker
    LaunchedEffect(uiState.candidates, uiState.activeHost) {
        val hosts = buildList {
            uiState.activeHost?.let(::add)
            uiState.candidates.forEach { add(it.host) }
        }
        adBlocker.updateAllowedBingrHosts(hosts)
    }

    fun flushCookiesAsync() {
        scope.launch(Dispatchers.IO) {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    fun resolveAndOpenLiveBingr() {
        scope.launch {
            viewModel.onResolutionStarted()
            val resolved = urlResolver.resolveLiveUrl(
                onPhaseChanged = viewModel::onResolutionPhaseChanged,
            )
            if (resolved != null) {
                adBlocker.updateAllowedBingrHosts(
                    listOf(resolved.activeHost) + resolved.candidates.map { it.host },
                )
                lastLoadedTargetUrl = null
                viewModel.onUrlResolved(resolved)
            } else {
                viewModel.onResolutionUnavailable(unavailableErrorMsg)
            }
        }
    }

    // Fetch live Bingr URL from https://bingr.fans/ once on startup
    LaunchedEffect(Unit) {
        if (viewModel.uiState.value.targetUrl == null) {
            resolveAndOpenLiveBingr()
        }
    }

    // Check GitHub Releases on every cold launch (no 6-hour throttle) and keep cached update on offline/error
    LaunchedEffect(updateChecker) {
        val previousTag = availableUpdate?.tagName
        val checkedUpdate = updateChecker.checkForUpdate(isOnline = networkMonitor.isCurrentlyOnline())
        availableUpdate = checkedUpdate
        if (checkedUpdate != null && checkedUpdate.tagName != previousTag) {
            showUpdateDialog = true
        }
    }

    // Load the resolved live URL (or recovered URL after a renderer restart) into the WebView
    LaunchedEffect(uiState.targetUrl, webViewRef, pendingRecoveryUrl) {
        val wv = webViewRef ?: return@LaunchedEffect
        val recoveryTarget = pendingRecoveryUrl
        val target = recoveryTarget ?: uiState.targetUrl ?: return@LaunchedEffect
        if (recoveryTarget != null || target != lastLoadedTargetUrl) {
            pendingRecoveryUrl = null
            lastLoadedTargetUrl = target
            runCatching { wv.loadUrl(target) }
        }
    }

    // Properly pause/resume Chromium engine when app moves to background/foreground
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        webViewRef?.onResume()
        webViewRef?.resumeTimers()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        webViewRef?.onPause()
        flushCookiesAsync()
    }

    // Observe live network status, tune WebView cache mode, and auto-recover after offline errors
    LaunchedEffect(networkMonitor) {
        var wasOffline = false
        networkMonitor.isOnlineFlow.collect { isOnline ->
            viewModel.onNetworkStatusChanged(isOnline)
            webViewRef?.let { updateWebViewCacheMode(it, isOnline) }
            if (isOnline && wasOffline && viewModel.uiState.value.loadError != null) {
                resolveAndOpenLiveBingr()
            }
            wasOffline = !isOnline
        }
    }

    // Sync immersive system bars, wake lock & orientation whenever HTML5 fullscreen video toggles
    LaunchedEffect(uiState.isInFullscreenVideo) {
        latestOnFullscreenModeChanged(uiState.isInFullscreenVideo)
    }

    // Auto-hide the brightness/volume pill ~800ms after the user lifts their finger
    LaunchedEffect(gestureState.isVisible, gestureState.isActive) {
        if (gestureState.isVisible && !gestureState.isActive) {
            delay(FullscreenGestureMath.INDICATOR_AUTO_HIDE_DELAY_MS)
            gestureState = gestureState.copy(isVisible = false)
        }
    }

    fun exitFullscreenVideo() {
        val callbackToNotify = fullscreenCallback
        val wasInFullscreen =
            fullscreenView != null || callbackToNotify != null || viewModel.uiState.value.isInFullscreenVideo
        fullscreenCallback = null
        fullscreenView = null
        gestureState = FullscreenGestureState()
        resetWindowBrightness(context)
        if (wasInFullscreen) {
            viewModel.onFullscreenVideoChanged(false)
            latestOnFullscreenModeChanged(false)
        }
        runCatching { callbackToNotify?.onCustomViewHidden() }
    }

    fun launchExternalIntent(intent: Intent) {
        runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun openCurrentInBrowser() {
        val targetUrl = uiState.targetUrl?.takeIf { it.isNotBlank() } ?: BINGR_DIRECTORY_URL
        launchExternalIntent(Intent(Intent.ACTION_VIEW, targetUrl.toUri()))
    }

    fun handlePullToRefresh() {
        val online = networkMonitor.isCurrentlyOnline()
        viewModel.onNetworkStatusChanged(online)
        if (!online) {
            swipeRefreshRef?.isRefreshing = false
            viewModel.onRefreshFinished()
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(
                    message = stillOfflineMsg,
                    duration = SnackbarDuration.Short,
                )
            }
            return
        }

        viewModel.onRefreshStarted()
        val wv = webViewRef
        if (wv != null) {
            updateWebViewCacheMode(wv, true)
            val currentUrl = wv.url
            val targetUrl = viewModel.uiState.value.targetUrl
            when {
                !currentUrl.isNullOrBlank() &&
                    (currentUrl.startsWith("http://") || currentUrl.startsWith("https://")) -> {
                    wv.reload()
                }
                !targetUrl.isNullOrBlank() -> {
                    wv.loadUrl(targetUrl)
                }
                else -> {
                    resolveAndOpenLiveBingr()
                }
            }
        } else {
            resolveAndOpenLiveBingr()
        }
    }

    fun handleRetry() {
        val online = networkMonitor.isCurrentlyOnline()
        viewModel.onNetworkStatusChanged(online)
        if (!online) {
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(
                    message = stillOfflineMsg,
                    duration = SnackbarDuration.Short,
                )
            }
            return
        }

        val currentState = viewModel.uiState.value
        val failedUrl = (currentState.loadError?.failingUrl ?: currentState.lastFailedUrl)
            ?.takeIf { it.isNotBlank() && (it.startsWith("http://") || it.startsWith("https://")) }

        // Keep WebView hidden while showing the app's loading screen during retry.
        webViewRef?.visibility = View.INVISIBLE

        if (failedUrl == null || failedUrl == BINGR_DIRECTORY_URL) {
            viewModel.clearErrorForRetry()
            resolveAndOpenLiveBingr()
            return
        }

        viewModel.clearErrorForRetry()
        val retryUrl = failedUrl.ifBlank { currentState.targetUrl ?: BINGR_FALLBACK_URL }
        val wv = webViewRef
        if (wv != null) {
            updateWebViewCacheMode(wv, true)
            lastLoadedTargetUrl = retryUrl
            wv.loadUrl(retryUrl)
        } else {
            lastLoadedTargetUrl = null
            resolveAndOpenLiveBingr()
        }
    }

    val callbacks = remember(viewModel) {
        BingrWebViewCallbacks(
            onPageStarted = { url, canGoBack ->
                lastBackPressAtMs = 0L
                viewModel.onPageStarted(url, canGoBack)
            },
            onPageCommitVisible = viewModel::onPageCommitVisible,
            onPageFinished = { url, canGoBack ->
                swipeRefreshRef?.isRefreshing = false
                val loadSucceeded = viewModel.onPageFinished(url, canGoBack)
                if (loadSucceeded) {
                    webViewRef?.visibility = View.VISIBLE
                }
            },
            onHistoryUpdated = viewModel::onHistoryUpdated,
            onProgressChanged = viewModel::onProgressChanged,
            onTitleReceived = viewModel::onTitleReceived,
            onFaviconReceived = viewModel::onFaviconReceived,
            onMainFrameError = { errorCode, description, failingUrl ->
                swipeRefreshRef?.isRefreshing = false
                webViewRef?.visibility = View.INVISIBLE
                val fallback = viewModel.onMainFrameError(errorCode, description, failingUrl)
                if (fallback != null) {
                    lastLoadedTargetUrl = fallback.url
                    webViewRef?.loadUrl(fallback.url)
                }
            },
            onRenderProcessGone = { crashedView, _ ->
                // Ignore callbacks from an already replaced WebView instance.
                if (crashedView != null && webViewRef != null && crashedView !== webViewRef) {
                    runCatching {
                        (crashedView.parent as? ViewGroup)?.removeView(crashedView)
                        crashedView.stopLoading()
                        crashedView.destroy()
                    }
                } else {
                    val recoverUrl = runCatching { crashedView?.url }.getOrNull()
                        ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                        ?: viewModel.uiState.value.targetUrl
                        ?: BINGR_FALLBACK_URL
                    swipeRefreshRef?.isRefreshing = false
                    showAdBlockSheet = false
                    exitFullscreenVideo()
                    runCatching {
                        (crashedView?.parent as? ViewGroup)?.removeView(crashedView)
                        crashedView?.stopLoading()
                        crashedView?.destroy()
                    }
                    if (webViewRef != null && webViewRef !== crashedView) {
                        runCatching {
                            (webViewRef?.parent as? ViewGroup)?.removeView(webViewRef)
                            webViewRef?.stopLoading()
                            webViewRef?.destroy()
                        }
                    }
                    webViewRef = null
                    swipeRefreshRef = null
                    lastLoadedTargetUrl = null
                    pendingRecoveryUrl = recoverUrl
                    webViewInstanceKey++
                }
            },
            onRefreshStopped = {
                swipeRefreshRef?.isRefreshing = false
                viewModel.onRefreshFinished()
            },
            onEnterFullscreen = { view, callback ->
                // If WebView replaces an active custom view, release the previous callback first
                if (fullscreenView === view) {
                    fullscreenCallback = callback
                } else {
                    val previousCallback = fullscreenCallback
                    fullscreenCallback = null
                    runCatching { previousCallback?.onCustomViewHidden() }

                    runCatching {
                        (view.parent as? ViewGroup)?.removeView(view)
                    }
                    showAdBlockSheet = false
                    fullscreenView = view
                    fullscreenCallback = callback
                    viewModel.onFullscreenVideoChanged(true)
                    latestOnFullscreenModeChanged(true)
                }
            },
            onExitFullscreen = {
                exitFullscreenVideo()
            },
            onOpenFileChooser = onOpenFileChooser,
            onDownloadRequested = { url ->
                scope.launch {
                    snackbarHostState.showSnackbar(
                        message = downloadStartedMsg,
                        duration = SnackbarDuration.Short,
                    )
                }
                launchExternalIntent(Intent(Intent.ACTION_VIEW, url.toUri()))
            },
            onLaunchExternalIntent = ::launchExternalIntent,
            onFlushCookiesAsync = ::flushCookiesAsync,
        )
    }

    // Properly clean up WebView, refresh container, toast, and any active fullscreen state when leaving composition
    DisposableEffect(Unit) {
        onDispose {
            exitToast?.cancel()
            exitToast = null
            exitFullscreenVideo()
            swipeRefreshRef?.onRefreshListener = null
            swipeRefreshRef?.onPullFractionChanged = null
            swipeRefreshRef = null
            adBlocker.onBlockedCountChanged = null
            runCatching {
                webViewRef?.apply {
                    (parent as? ViewGroup)?.removeView(this)
                    stopLoading()
                    destroy()
                }
            }
            webViewRef = null
        }
    }

    // Smart Back Button:
    // 1. Exits fullscreen video cleanly if active
    // 2. Navigates WebView back when history exists
    // 3. Requires double back press within 2 seconds on the root page before closing the app
    BackHandler(enabled = true) {
        when {
            fullscreenView != null -> {
                lastBackPressAtMs = 0L
                exitFullscreenVideo()
            }
            webViewRef?.canGoBack() == true -> {
                lastBackPressAtMs = 0L
                webViewRef?.goBack()
            }
            else -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackPressAtMs <= 2_000L) {
                    exitToast?.cancel()
                    exitToast = null
                    lastBackPressAtMs = 0L
                    (context as? Activity)?.finish()
                } else {
                    lastBackPressAtMs = now
                    exitToast?.cancel()
                    exitToast = Toast.makeText(context, pressBackAgainMsg, Toast.LENGTH_SHORT).also {
                        it.show()
                    }
                }
            }
        }
    }

    val showLoadingOverlay = uiState.isInitialSplashVisible || uiState.isRetryLoading
    val showOfflineOrErrorOverlay =
        uiState.loadError != null ||
            (uiState.isOffline && !uiState.hasCompletedInitialLoad && !showLoadingOverlay)

    val splashStatusText = when (uiState.resolutionPhase) {
        BingrResolutionPhase.RESOLVING_DIRECTORY -> stringResource(R.string.splash_finding_url)
        BingrResolutionPhase.PROBING_LIVE -> stringResource(R.string.splash_checking_mirrors)
        BingrResolutionPhase.OPENING_SITE -> {
            val host = uiState.activeHost
            if (!host.isNullOrBlank()) {
                stringResource(R.string.splash_opening_host, host)
            } else {
                stringResource(R.string.splash_loading_subtitle)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.navigationBarsPadding(),
                )
            },
        ) { _ ->
            // Column pins the persistent non-closable update banner cleanly above the WebView without overlapping page headers
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                val bannerUpdate = availableUpdate
                if (bannerUpdate != null && !showLoadingOverlay && !uiState.isInFullscreenVideo) {
                    BingrUpdateBanner(
                        update = bannerUpdate,
                        onUpdateClick = {
                            showUpdateDialog = false
                            launchExternalIntent(Intent(Intent.ACTION_VIEW, bannerUpdate.downloadUrl.toUri()))
                        },
                        onViewDetailsClick = {
                            showUpdateDialog = true
                        },
                    )
                }

                // Overlay layout ensures progress bar, offline banner & shield pill never cause WebView relayout
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .testTag("bingr_webview_container"),
                ) {
                key(webViewInstanceKey) {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("bingr_webview"),
                        factory = { ctx ->
                            val webView = WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                configureBingrWebView(
                                    webView = this,
                                    isOnline = networkMonitor.isCurrentlyOnline(),
                                    adBlocker = adBlocker,
                                    callbacks = callbacks,
                                )
                                webViewRef = this
                            }
                            BingrSwipeRefreshLayout(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                attachWebView(webView)
                                onPullFractionChanged = viewModel::onPullFractionChanged
                                onRefreshListener = { handlePullToRefresh() }
                                swipeRefreshRef = this
                            }
                        },
                        update = { swipeLayout ->
                            if (swipeRefreshRef == null) {
                                swipeRefreshRef = swipeLayout
                            }
                            val desiredVisibility =
                                if (uiState.isWebViewHidden) View.INVISIBLE else View.VISIBLE
                            if (webViewRef?.visibility != desiredVisibility) {
                                webViewRef?.visibility = desiredVisibility
                            }
                            swipeLayout.isRefreshEnabled =
                                !uiState.isInFullscreenVideo &&
                                    !showOfflineOrErrorOverlay &&
                                    !showLoadingOverlay
                            swipeLayout.isRefreshing = uiState.isRefreshing
                        },
                        onRelease = { swipeLayout ->
                            swipeLayout.onRefreshListener = null
                            swipeLayout.onPullFractionChanged = null
                            runCatching {
                                swipeLayout.removeAllViews()
                            }
                        },
                    )
                }

                // Zero-relayout smooth animated progress bar overlaid at top edge
                BingrTopProgressBar(
                    isVisible = uiState.isLoading && !showLoadingOverlay && !uiState.isRefreshing,
                    progressFlow = viewModel.loadingProgress,
                    modifier = Modifier.align(Alignment.TopCenter),
                )

                // Zero-relayout pull-to-refresh indicator overlaid at top center
                BingrPullToRefreshIndicator(
                    isRefreshing = uiState.isRefreshing,
                    pullFractionFlow = viewModel.pullFraction,
                    modifier = Modifier.align(Alignment.TopCenter),
                )

                // Zero-relayout offline banner overlaid at top edge while browsing a loaded page
                BingrOfflineBanner(
                    visible = uiState.isOffline && !showOfflineOrErrorOverlay && !showLoadingOverlay,
                    modifier = Modifier.align(Alignment.TopCenter),
                )

                // Freely draggable floating ad-blocker toggle button (hidden on splash, error, and fullscreen video)
                androidx.compose.animation.AnimatedVisibility(
                    visible = !showLoadingOverlay &&
                        !showOfflineOrErrorOverlay &&
                        !uiState.isInFullscreenVideo,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(150)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    BingrAdBlockFloatingButton(
                        isEnabled = uiState.isAdBlockEnabled,
                        xFraction = shieldXFraction,
                        yFraction = shieldYFraction,
                        onPositionChanged = { x, y ->
                            shieldXFraction = x
                            shieldYFraction = y
                            adBlockPrefs.saveShieldPosition(x, y)
                        },
                        onClick = { showAdBlockSheet = true },
                    )
                }

                // Smooth crossfade for branded offline / error recovery view
                androidx.compose.animation.AnimatedVisibility(
                    visible = showOfflineOrErrorOverlay,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(180)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    BingrErrorOverlay(
                        isOffline = uiState.isOffline,
                        errorDetail = uiState.loadError?.description,
                        onRetry = { handleRetry() },
                        onOpenInBrowser = ::openCurrentInBrowser,
                    )
                }
            }
            }
        }

        if (showAdBlockSheet) {
            BingrAdBlockSheet(
                isEnabled = uiState.isAdBlockEnabled,
                blockedCount = uiState.blockedCount,
                onToggle = { enabled ->
                    adBlocker.setEnabled(enabled)
                    adBlockPrefs.setAdBlockEnabled(enabled)
                    viewModel.setAdBlockEnabled(enabled)
                    webViewRef?.let { BingrCosmeticFilter.applyTo(it, enabled) }
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(
                            message = if (enabled) adBlockEnabledMsg else adBlockDisabledMsg,
                            duration = SnackbarDuration.Short,
                        )
                    }
                },
                onClearCache = {
                    showAdBlockSheet = false
                    webViewRef?.clearCache(true)
                    webViewRef?.reload()
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(
                            message = cacheClearedMsg,
                            duration = SnackbarDuration.Short,
                        )
                    }
                },
                onReloadPage = {
                    showAdBlockSheet = false
                    webViewRef?.reload()
                },
                onDismiss = { showAdBlockSheet = false },
            )
        }

        // Branded Bingr loading screen while resolving or retrying after an offline/network error
        BingrSplashOverlay(
            visible = showLoadingOverlay,
            statusText = splashStatusText,
            progressFlow = viewModel.loadingProgress,
        )

        // GitHub Releases update prompt (shown on every cold launch when outdated; never interrupts splash or fullscreen video)
        val pendingUpdate = availableUpdate
        if (pendingUpdate != null && showUpdateDialog && !uiState.isInitialSplashVisible && !uiState.isInFullscreenVideo) {
            BingrUpdateDialog(
                update = pendingUpdate,
                installedVersionName = BuildConfig.VERSION_NAME,
                installedVersionCode = BuildConfig.VERSION_CODE,
                onDownload = {
                    showUpdateDialog = false
                    launchExternalIntent(Intent(Intent.ACTION_VIEW, pendingUpdate.downloadUrl.toUri()))
                },
                onLater = { showUpdateDialog = false },
            )
        }

        // Native HTML5 fullscreen video host with fullscreen-only brightness/volume swipe gestures
        fullscreenView?.let { customVideoView ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .testTag("fullscreen_video_container"),
            ) {
                key(customVideoView) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            FullscreenGestureFrameLayout(
                                context = ctx,
                                hostWindow = ctx.findHostActivity()?.window,
                                onGestureUpdate = { type, percent ->
                                    gestureState = FullscreenGestureState(
                                        type = type,
                                        percent = percent,
                                        isActive = true,
                                        isVisible = true,
                                    )
                                },
                                onGestureEnd = {
                                    gestureState = gestureState.copy(isActive = false)
                                },
                            ).apply {
                                setBackgroundColor(android.graphics.Color.BLACK)
                                isClickable = true
                                isFocusable = true
                                isFocusableInTouchMode = true
                                try {
                                    (customVideoView.parent as? ViewGroup)?.removeView(customVideoView)
                                    if (customVideoView.parent == null) {
                                        addView(
                                            customVideoView,
                                            FrameLayout.LayoutParams(
                                                ViewGroup.LayoutParams.MATCH_PARENT,
                                                ViewGroup.LayoutParams.MATCH_PARENT,
                                            ),
                                        )
                                    }
                                    requestFocus()
                                } catch (_: Exception) {
                                    exitFullscreenVideo()
                                }
                            }
                        },
                        onRelease = { container ->
                            gestureState = FullscreenGestureState()
                            resetWindowBrightness(context)
                            runCatching { container.removeAllViews() }
                        },
                    )
                }

                BingrFullscreenGestureIndicator(
                    state = gestureState,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
    }
}

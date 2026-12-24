package com.example.ui

import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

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

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var lastLoadedTargetUrl by remember { mutableStateOf<String?>(null) }
    var fullscreenView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

    val networkMonitor = remember(context) { NetworkMonitor(context) }
    val urlResolver = remember(context) { BingrUrlResolver(context) }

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
                // Force reload even if the resolved URL matches a previously failed URL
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

    // Load the resolved live URL into the WebView whenever it changes (including automatic failover)
    LaunchedEffect(uiState.targetUrl, webViewRef) {
        val target = uiState.targetUrl ?: return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (target != lastLoadedTargetUrl) {
            lastLoadedTargetUrl = target
            wv.loadUrl(target)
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

    // Update immersive system bars whenever HTML5 fullscreen video toggles
    LaunchedEffect(uiState.isInFullscreenVideo) {
        onFullscreenModeChanged(uiState.isInFullscreenVideo)
    }

    fun exitFullscreenVideo() {
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        fullscreenView = null
        viewModel.onFullscreenVideoChanged(false)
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

    val callbacks = remember(viewModel) {
        BingrWebViewCallbacks(
            onPageStarted = viewModel::onPageStarted,
            onPageCommitVisible = viewModel::onPageCommitVisible,
            onPageFinished = viewModel::onPageFinished,
            onHistoryUpdated = viewModel::onHistoryUpdated,
            onProgressChanged = viewModel::onProgressChanged,
            onTitleReceived = viewModel::onTitleReceived,
            onFaviconReceived = viewModel::onFaviconReceived,
            onMainFrameError = { errorCode, description, failingUrl ->
                val fallback = viewModel.onMainFrameError(errorCode, description, failingUrl)
                if (fallback != null) {
                    lastLoadedTargetUrl = fallback.url
                    webViewRef?.loadUrl(fallback.url)
                }
            },
            onEnterFullscreen = { view, callback ->
                fullscreenView = view
                fullscreenCallback = callback
                viewModel.onFullscreenVideoChanged(true)
            },
            onExitFullscreen = {
                fullscreenCallback = null
                fullscreenView = null
                viewModel.onFullscreenVideoChanged(false)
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

    // Properly clean up WebView when leaving composition
    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    // Native OS back button / swipe gesture:
    // - Exits fullscreen video if active
    // - Navigates WebView back when previous pages exist
    // - Disabled on the first page so the default OS back navigation/predictive gesture exits normally
    BackHandler(enabled = fullscreenView != null || uiState.canGoBack) {
        when {
            fullscreenView != null -> exitFullscreenVideo()
            webViewRef?.canGoBack() == true -> webViewRef?.goBack()
        }
    }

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
            // Overlay layout ensures progress bar & offline banner never cause WebView relayout/jumps
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .testTag("bingr_webview_container"),
            ) {
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("bingr_webview"),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            configureBingrWebView(
                                webView = this,
                                isOnline = networkMonitor.isCurrentlyOnline(),
                                callbacks = callbacks,
                            )
                            webViewRef = this
                        }
                    },
                    update = { view ->
                        if (webViewRef == null) {
                            webViewRef = view
                        }
                    },
                )

                // Zero-relayout smooth animated progress bar overlaid at top edge
                BingrTopProgressBar(
                    isVisible = uiState.isLoading && !uiState.isInitialSplashVisible,
                    progressFlow = viewModel.loadingProgress,
                    modifier = Modifier.align(Alignment.TopCenter),
                )

                // Zero-relayout offline banner overlaid at top edge
                BingrOfflineBanner(
                    visible = uiState.isOffline && uiState.loadError == null,
                    modifier = Modifier.align(Alignment.TopCenter),
                )

                // Smooth crossfade for branded offline / error recovery view
                AnimatedVisibility(
                    visible = uiState.loadError != null,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(180)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    BingrErrorOverlay(
                        isOffline = uiState.isOffline,
                        errorDetail = uiState.loadError?.description,
                        onRetry = { resolveAndOpenLiveBingr() },
                        onOpenInBrowser = ::openCurrentInBrowser,
                    )
                }
            }
        }

        // Branded Bingr splash screen while resolving and loading the live Bingr address
        BingrSplashOverlay(
            visible = uiState.isInitialSplashVisible,
            statusText = splashStatusText,
            progressFlow = viewModel.loadingProgress,
        )

        // Native HTML5 fullscreen video host
        fullscreenView?.let { customVideoView ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .testTag("fullscreen_video_container"),
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        FrameLayout(ctx).apply {
                            (customVideoView.parent as? ViewGroup)?.removeView(customVideoView)
                            addView(
                                customVideoView,
                                FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                ),
                            )
                        }
                    },
                )
            }
        }
    }
}

package com.example.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.view.View
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.net.toUri

@SuppressLint("SetJavaScriptEnabled")
fun configureBingrWebView(
    webView: WebView,
    isOnline: Boolean,
    adBlocker: BingrAdBlocker,
    callbacks: BingrWebViewCallbacks,
) {
    val cookieManager = CookieManager.getInstance()
    cookieManager.setAcceptCookie(true)
    cookieManager.setAcceptThirdPartyCookies(webView, true)

    // GPU-composited hardware layer and transparent backdrop prevent white flashes and scroll jank
    webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    webView.setBackgroundColor(AndroidColor.TRANSPARENT)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        // Keep Chromium renderer thread high-priority for smooth 60/120Hz scrolling & video
        webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
    }

    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        loadsImagesAutomatically = true
        useWideViewPort = true
        loadWithOverviewMode = true
        mediaPlaybackRequiresUserGesture = false
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        allowFileAccess = false
        allowContentAccess = true
        builtInZoomControls = false
        displayZoomControls = false
        setSupportZoom(true)
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        cacheMode = if (isOnline) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            safeBrowsingEnabled = true
        }
        userAgentString = resolveMobileUserAgent(webView.context)
    }

    webView.isVerticalScrollBarEnabled = true
    webView.isHorizontalScrollBarEnabled = false
    webView.isScrollbarFadingEnabled = true
    webView.scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
    webView.isNestedScrollingEnabled = true
    webView.overScrollMode = View.OVER_SCROLL_ALWAYS

    webView.webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?,
        ): WebResourceResponse? {
            if (request == null || request.isForMainFrame) {
                return super.shouldInterceptRequest(view, request)
            }
            val url = request.url?.toString()
            if (adBlocker.shouldBlockSubresource(url = url, isMainFrame = false)) {
                return BingrAdBlocker.emptyWebResourceResponse()
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?,
        ): Boolean {
            val uri = request?.url ?: return false
            val decision = adBlocker.evaluateNavigation(
                url = uri.toString(),
                isMainFrame = request.isForMainFrame,
                hasUserGesture = request.hasGesture(),
            )
            return when (decision) {
                NavigationDecision.ALLOW -> false
                NavigationDecision.BLOCK -> true
                NavigationDecision.ALLOW_EXTERNAL -> {
                    launchAllowedExternalUri(view?.context, uri, callbacks.onLaunchExternalIntent)
                    true
                }
            }
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            callbacks.onPageStarted(url, view?.canGoBack() == true)
            if (favicon != null) {
                callbacks.onFaviconReceived(favicon)
            }
        }

        override fun onPageCommitVisible(view: WebView?, url: String?) {
            super.onPageCommitVisible(view, url)
            if (view != null && adBlocker.isEnabled()) {
                BingrCosmeticFilter.applyDialogGuard(view, enabled = true)
            }
            callbacks.onPageCommitVisible(url, view?.canGoBack() == true)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            if (view != null) {
                BingrCosmeticFilter.applyTo(view, adBlocker.isEnabled())
            }
            callbacks.onPageFinished(url, view?.canGoBack() == true)
            callbacks.onFlushCookiesAsync()
        }

        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
            super.doUpdateVisitedHistory(view, url, isReload)
            callbacks.onHistoryUpdated(view?.canGoBack() == true, url)
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?,
        ) {
            super.onReceivedError(view, request, error)
            if (request?.isForMainFrame == true) {
                callbacks.onRefreshStopped()
                if (error != null && error.errorCode != ERROR_UNKNOWN) {
                    view?.visibility = View.INVISIBLE
                    callbacks.onMainFrameError(
                        error.errorCode,
                        error.description?.toString().orEmpty(),
                        request.url?.toString().orEmpty(),
                    )
                }
            }
        }

        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?,
        ): Boolean {
            val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { detail?.didCrash() == true }.getOrDefault(false)
            } else {
                false
            }
            callbacks.onRenderProcessGone(view, didCrash)
            return true
        }
    }

    webView.webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            callbacks.onProgressChanged(newProgress)
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
            super.onReceivedTitle(view, title)
            callbacks.onTitleReceived(title)
        }

        override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
            super.onReceivedIcon(view, icon)
            callbacks.onFaviconReceived(icon)
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view != null && callback != null) {
                callbacks.onEnterFullscreen(view, callback)
            } else {
                callback?.onCustomViewHidden()
                super.onShowCustomView(view, callback)
            }
        }

        override fun onHideCustomView() {
            callbacks.onExitFullscreen()
            super.onHideCustomView()
        }

        override fun onJsConfirm(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult?,
        ): Boolean {
            if (adBlocker.shouldBlockVerificationDialog(message = message, pageUrl = url ?: view?.url)) {
                result?.cancel()
                return true
            }
            return super.onJsConfirm(view, url, message, result)
        }

        override fun onJsAlert(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult?,
        ): Boolean {
            if (adBlocker.shouldBlockVerificationDialog(message = message, pageUrl = url ?: view?.url)) {
                result?.cancel()
                return true
            }
            return super.onJsAlert(view, url, message, result)
        }

        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: android.os.Message?,
        ): Boolean {
            // Prevent pop-up tabs and ad windows from hijacking the WebView
            return false
        }

        override fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: FileChooserParams?,
        ): Boolean {
            if (filePathCallback == null) return false
            return callbacks.onOpenFileChooser(filePathCallback, fileChooserParams)
        }
    }

    webView.setDownloadListener(
        DownloadListener { url, _, _, _, _ ->
            if (!url.isNullOrBlank()) {
                callbacks.onDownloadRequested(url)
            }
        },
    )
}

fun updateWebViewCacheMode(webView: WebView, isOnline: Boolean) {
    val desiredMode =
        if (isOnline) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
    if (webView.settings.cacheMode != desiredMode) {
        webView.settings.cacheMode = desiredMode
    }
}

private fun resolveMobileUserAgent(context: Context): String {
    val defaultUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrDefault("")
    return if (defaultUa.isNotBlank()) {
        defaultUa.replace("; wv)", ")").replace("Version/4.0 ", "")
    } else {
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    }
}

private fun launchAllowedExternalUri(
    context: Context?,
    uri: Uri,
    onLaunchExternalIntent: (Intent) -> Unit,
) {
    if (context == null) return
    val scheme = uri.scheme?.lowercase().orEmpty()
    if (scheme == "intent") {
        runCatching {
            val intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
            val fallbackUrl = intent.getStringExtra("browser_fallback_url")
            if (intent.resolveActivity(context.packageManager) != null) {
                onLaunchExternalIntent(intent)
            } else if (!fallbackUrl.isNullOrBlank()) {
                onLaunchExternalIntent(Intent(Intent.ACTION_VIEW, fallbackUrl.toUri()))
            }
        }
        return
    }
    runCatching {
        onLaunchExternalIntent(Intent(Intent.ACTION_VIEW, uri))
    }
}

data class BingrWebViewCallbacks(
    val onPageStarted: (String?, Boolean) -> Unit,
    val onPageCommitVisible: (String?, Boolean) -> Unit,
    val onPageFinished: (String?, Boolean) -> Unit,
    val onHistoryUpdated: (Boolean, String?) -> Unit,
    val onProgressChanged: (Int) -> Unit,
    val onTitleReceived: (String?) -> Unit,
    val onFaviconReceived: (Bitmap?) -> Unit,
    val onMainFrameError: (Int, String, String) -> Unit,
    val onRenderProcessGone: (WebView?, Boolean) -> Unit = { _, _ -> },
    val onRefreshStopped: () -> Unit = {},
    val onEnterFullscreen: (View, WebChromeClient.CustomViewCallback) -> Unit,
    val onExitFullscreen: () -> Unit,
    val onOpenFileChooser: (ValueCallback<Array<Uri>>, WebChromeClient.FileChooserParams?) -> Boolean,
    val onDownloadRequested: (String) -> Unit,
    val onLaunchExternalIntent: (Intent) -> Unit,
    val onFlushCookiesAsync: () -> Unit,
)

package com.example

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.ui.BingrScreen
import com.example.ui.BingrViewModel
import com.example.ui.theme.BingrTheme

class MainActivity : ComponentActivity() {

    private val viewModel: BingrViewModel by viewModels()

    private var pendingFilePathCallback: ValueCallback<Array<Uri>>? = null
    private var isInFullscreenVideo: Boolean = false
    private var previousRequestedOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = pendingFilePathCallback
            pendingFilePathCallback = null
            if (callback == null) return@registerForActivityResult

            val uris = parseFileChooserResult(result.resultCode, result.data)
            callback.onReceiveValue(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            BingrTheme {
                BingrScreen(
                    viewModel = viewModel,
                    onFullscreenModeChanged = ::updateSystemBarsForFullscreen,
                    onOpenFileChooser = ::openFileChooser,
                )
            }
        }
    }

    private fun updateSystemBarsForFullscreen(inFullscreen: Boolean) {
        if (isFinishing || isDestroyed || isChangingConfigurations) return

        val wasFullscreen = isInFullscreenVideo
        isInFullscreenVideo = inFullscreen

        runCatching {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

            if (inFullscreen) {
                if (!wasFullscreen) {
                    previousRequestedOrientation = requestedOrientation
                }
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                controller.hide(WindowInsetsCompat.Type.systemBars())
                if (!isFinishing && !isDestroyed && !isChangingConfigurations) {
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                resetScreenBrightnessToSystem()
                controller.show(WindowInsetsCompat.Type.systemBars())
                if (wasFullscreen && !isFinishing && !isDestroyed && !isChangingConfigurations) {
                    requestedOrientation = previousRequestedOrientation
                    previousRequestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
        }
    }

    private fun resetScreenBrightnessToSystem() {
        runCatching {
            val attrs = window.attributes ?: return
            if (attrs.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
                attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = attrs
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isInFullscreenVideo && !isFinishing && !isDestroyed && !isChangingConfigurations) {
            runCatching {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    private fun openFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: WebChromeClient.FileChooserParams?,
    ): Boolean {
        // Cancel any lingering callback before assigning a new one
        pendingFilePathCallback?.onReceiveValue(null)
        pendingFilePathCallback = filePathCallback

        val intent = runCatching {
            fileChooserParams?.createIntent()
        }.getOrNull() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }

        return runCatching {
            fileChooserLauncher.launch(intent)
            true
        }.getOrElse {
            pendingFilePathCallback?.onReceiveValue(null)
            pendingFilePathCallback = null
            false
        }
    }

    private fun parseFileChooserResult(resultCode: Int, data: Intent?): Array<Uri>? {
        if (resultCode != Activity.RESULT_OK || data == null) return null

        val clipData = data.clipData
        if (clipData != null && clipData.itemCount > 0) {
            return Array(clipData.itemCount) { index -> clipData.getItemAt(index).uri }
        }

        return data.data?.let { arrayOf(it) }
            ?: WebChromeClient.FileChooserParams.parseResult(resultCode, data)
    }

    override fun onDestroy() {
        runCatching { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        resetScreenBrightnessToSystem()
        pendingFilePathCallback?.onReceiveValue(null)
        pendingFilePathCallback = null
        super.onDestroy()
    }
}

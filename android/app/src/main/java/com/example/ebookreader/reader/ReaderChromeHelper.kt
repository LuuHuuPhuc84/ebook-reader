package com.example.ebookreader.reader

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import com.example.ebookreader.model.ReaderPrefs

/**
 * Shared window chrome helper for both ReaderActivity and PdfReaderActivity:
 * immersive fullscreen bars, screen-on, orientation lock, and per-window brightness.
 */
object ReaderChromeHelper {

    fun applyWindowPrefs(activity: Activity, prefs: ReaderPrefs, overlayVisible: Boolean, dimOverlay: View? = null) {
        val window = activity.window
        if (prefs.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        activity.requestedOrientation = if (prefs.lockOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_LOCKED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val lp = window.attributes
        lp.screenBrightness = if (prefs.brightness in 0.01f..1.0f) {
            prefs.brightness
        } else {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode = if (prefs.useFullScreenCutout) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            }
        }
        window.attributes = lp
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(!prefs.useFullScreenCutout)
        }
        applyDimOverlay(dimOverlay, prefs.brightness)
        applySystemBarsVisibility(activity, overlayVisible)
    }

    fun applySystemBarsVisibility(activity: Activity, show: Boolean) {
        val window = activity.window
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { ctrl ->
                ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (show) {
                    ctrl.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                } else {
                    ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                }
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (show) {
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            } else {
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            }
        }
    }

    fun effectiveBrightness(activity: Activity, prefs: ReaderPrefs): Float {
        val attr = activity.window.attributes.screenBrightness
        return when {
            attr in 0.01f..1.0f -> attr
            prefs.brightness in 0.01f..1.0f -> prefs.brightness
            else -> 0.5f
        }
    }

    fun computeDimAlpha(brightness: Float): Float {
        if (brightness !in 0.01f..1.0f) return 0f
        return if (brightness < 0.30f) {
            ((0.30f - brightness) / 0.29f).coerceIn(0f, 1f) * 0.78f
        } else {
            0f
        }
    }

    fun applyDimOverlay(dimOverlay: View?, brightness: Float) {
        dimOverlay ?: return
        val alpha = computeDimAlpha(brightness)
        dimOverlay.alpha = alpha
        dimOverlay.visibility = if (alpha > 0.005f) View.VISIBLE else View.GONE
    }

    fun applyBrightness(activity: Activity, value: Float, dimOverlay: View? = null): Float {
        val safe = value.coerceIn(0.01f, 1.0f)
        val lp = activity.window.attributes
        lp.screenBrightness = safe
        activity.window.attributes = lp
        applyDimOverlay(dimOverlay, safe)
        return safe
    }
}

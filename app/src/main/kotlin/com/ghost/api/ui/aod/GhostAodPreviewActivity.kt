package com.ghost.api.ui.aod

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import com.ghost.api.Constants

/**
 * Instant full-screen OLED preview launched from Settings -> Σ · AOD & Operator.
 * Tap anywhere to return to Settings.
 */
class GhostAodPreviewActivity : Activity() {

    private var aodView: GhostAodView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        val brightnessPct = prefs.getInt(Constants.PREF_AOD_BRIGHTNESS, 18).coerceIn(5, 30)
        window.attributes = window.attributes.apply {
            screenBrightness = brightnessPct / 100f
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val view = GhostAodView(
            context = this,
            onBatteryGuardTripped = {},
            onPocketCovered = { finish() }
        ).apply {
            setOnClickListener { finish() }
        }
        aodView = view
        setContentView(view)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    override fun onResume() {
        super.onResume()
        aodView?.startLoop()
    }

    override fun onPause() {
        super.onPause()
        aodView?.stopLoop()
    }
}

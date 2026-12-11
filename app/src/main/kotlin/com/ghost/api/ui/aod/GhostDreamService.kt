package com.ghost.api.ui.aod

import android.content.Context
import android.service.dreams.DreamService
import android.view.WindowManager
import com.ghost.api.Constants

/**
 * Native Android Screen Saver (DreamService) for GHOST's Desk Dock mode.
 *
 * Launched and governed natively by Android when charging or docked.
 * Applies the user's configured OLED brightness cap and tap-to-dismiss behavior.
 */
class GhostDreamService : DreamService() {

    private var aodView: GhostAodView? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = true
        isFullscreen = true
        isScreenBright = false

        val prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        val brightnessPct = prefs.getInt(Constants.PREF_AOD_BRIGHTNESS, 25).coerceIn(5, 60)
        window?.attributes = window?.attributes?.apply {
            screenBrightness = brightnessPct / 100f
            flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        }

        val view = GhostAodView(context = this).apply {
            setOnClickListener { finish() }
        }
        aodView = view
        setContentView(view)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        aodView?.startLoop()
    }

    override fun onDreamingStopped() {
        super.onDreamingStopped()
        aodView?.stopLoop()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        aodView?.stopLoop()
        aodView = null
    }
}

package com.ghost.api.ui.aod

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.view.WindowManager
import com.ghost.api.Constants
import timber.log.Timber

/**
 * Native Android Screen Saver (DreamService) for GHOST's Playing-Card OLED AOD.
 *
 * Launched automatically by Android on charge/dock/idle without fighting the OEM lockscreen.
 * Enforces configured timeout (default 15s Recommended), <=20% battery guard, proximity
 * pocket guard, and OLED brightness cap.
 */
class GhostDreamService : DreamService() {

    private var aodView: GhostAodView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val timeoutRunnable = Runnable {
        Timber.i("GhostDreamService: AOD timeout reached, finishing cleanly.")
        finish()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = true
        isFullscreen = true
        isScreenBright = false

        val prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        val timeoutSec = prefs.getInt(Constants.PREF_AOD_TIMEOUT_SEC, 15)
        if (timeoutSec == 0) {
            finish()
            return
        }

        // Apply OLED brightness cap (5%..30%)
        val brightnessPct = prefs.getInt(Constants.PREF_AOD_BRIGHTNESS, 18).coerceIn(5, 30)
        window?.attributes = window?.attributes?.apply {
            screenBrightness = brightnessPct / 100f
            flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        }

        val view = GhostAodView(
            context = this,
            onBatteryGuardTripped = {
                Timber.i("GhostDreamService: Battery guard (<=20% unplugged) tripped, exiting AOD.")
                finish()
            },
            onPocketCovered = {
                Timber.i("GhostDreamService: Proximity pocket guard triggered, exiting AOD.")
                finish()
            }
        ).apply {
            setOnClickListener { finish() }
        }
        aodView = view
        setContentView(view)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        val prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        val timeoutSec = prefs.getInt(Constants.PREF_AOD_TIMEOUT_SEC, 15)
        aodView?.startLoop()

        handler.removeCallbacks(timeoutRunnable)
        if (timeoutSec > 0) {
            handler.postDelayed(timeoutRunnable, timeoutSec * 1000L)
        } else if (timeoutSec == -1) {
            // "Always On (While Charging)" — if unplugged, fall back to 30s safety timeout
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            if (!isCharging) {
                handler.postDelayed(timeoutRunnable, 30_000L)
            }
        }
    }

    override fun onDreamingStopped() {
        super.onDreamingStopped()
        handler.removeCallbacks(timeoutRunnable)
        aodView?.stopLoop()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacks(timeoutRunnable)
        aodView?.stopLoop()
        aodView = null
    }
}

package com.ghost.api.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import com.ghost.api.Constants
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * GhostAodActivity — Minimalist Pitch-Black OLED Always-On Display.
 *
 * Features:
 * - 4 static geometric vector logos mirroring GHOST's 4 live wallpapers
 *   (Orbital Star, Hex Lattice, Prismatic Delta, Cuboid Black Sun) — tap to cycle.
 * - Massive stacked high-contrast clock + weekday/date + battery & callsign rune.
 * - Belt-lanyard upside-down 180° auto-flip via Gravity/Accelerometer with hysteresis.
 * - 60-second ±10px OLED burn-in pixel shift + low brightness power conservation.
 * - Double-tap anywhere to dismiss.
 */
class GhostAodActivity : Activity(), SensorEventListener {

    private lateinit var aodView: AodCanvasView
    private var sensorManager: SensorManager? = null
    private var gravitySensor: Sensor? = null
    private val handler = Handler(Looper.getMainLooper())

    private var isUpsideDown = false
    private var driftStep = 0

    private val minuteTicker = object : Runnable {
        override fun run() {
            driftStep = (driftStep + 1) % 8
            aodView.invalidate()
            val nowMs = System.currentTimeMillis()
            val delayToNextMinute = 60_000L - (nowMs % 60_000L) + 150L
            handler.postDelayed(this, delayToNextMinute)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            screenBrightness = 0.16f
        }

        val prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        val initialPreset = prefs.getString("pref_aod_logo", null)
            ?: prefs.getString(Constants.PREF_VISUALIZER_PRESET, "OPTION_A")
            ?: "OPTION_A"

        aodView = AodCanvasView(this, initialPreset) { nextPreset ->
            prefs.edit().putString("pref_aod_logo", nextPreset).apply()
        }
        setContentView(aodView)
        enterImmersiveMode()

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        gravitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    }

    private fun enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    }

    override fun onResume() {
        super.onResume()
        enterImmersiveMode()
        gravitySensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        handler.removeCallbacks(minuteTicker)
        handler.post(minuteTicker)
    }

    override fun onPause() {
        super.onPause()
        sensorManager?.unregisterListener(this)
        handler.removeCallbacks(minuteTicker)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val values = event?.values ?: return
        if (values.size < 2) return
        val ay = values[1]
        // Hysteresis prevents jittering when phone is near-horizontal:
        // Upright phone has ay ~ +9.8; upside-down on a belt lanyard has ay ~ -9.8.
        val nextInverted = when {
            !isUpsideDown && ay < -5.8f -> true
            isUpsideDown && ay > 3.5f -> false
            else -> isUpsideDown
        }
        if (nextInverted != isUpsideDown) {
            isUpsideDown = nextInverted
            aodView.animate()
                .rotation(if (isUpsideDown) 180f else 0f)
                .setDuration(260L)
                .start()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private inner class AodCanvasView(
        context: Context,
        initialPreset: String,
        private val onPresetChanged: (String) -> Unit
    ) : View(context) {

        private val presets = listOf("OPTION_A", "OPTION_B", "OPTION_C", "OPTION_D")
        private var presetIndex = presets.indexOf(initialPreset).coerceAtLeast(0)
        private val callsign = com.ghost.api.logic.ContextManager.resolveDeviceCallSign(context)

        private val hourFmt = SimpleDateFormat("HH", Locale.getDefault())
        private val minFmt = SimpleDateFormat("mm", Locale.getDefault())
        private val dateFmt = SimpleDateFormat("EEEE · MMM d", Locale.getDefault())

        private val clockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 238, 244, 255)
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        }

        private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(165, 180, 196, 220)
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.14f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }

        private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 148, 163, 184)
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.10f
            typeface = Typeface.MONOSPACE
        }

        private val strokePrimary = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(215, 226, 238, 255)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val strokeSecondary = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(110, 125, 211, 252)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                finish()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                presetIndex = (presetIndex + 1) % presets.size
                onPresetChanged(presets[presetIndex])
                invalidate()
                return true
            }
        })

        override fun onTouchEvent(event: MotionEvent): Boolean {
            return gestureDetector.onTouchEvent(event) || super.onTouchEvent(event)
        }

        private fun readBatteryLabel(): String {
            return try {
                val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
                if (pct >= 0) "${if (charging) "⚡ " else ""}$pct%" else ""
            } catch (_: Exception) {
                ""
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.BLACK)

            val w = width.toFloat()
            val h = height.toFloat()
            val density = resources.displayMetrics.density
            if (w <= 0f || h <= 0f) return

            // Subtle ±8dp pixel-shift burn-in protection
            val driftAngle = (driftStep / 8.0) * (Math.PI * 2.0)
            val dx = (cos(driftAngle) * 6f * density).toFloat()
            val dy = (sin(driftAngle) * 6f * density).toFloat()

            val cx = (w / 2f) + dx
            val now = Date()

            // 1. Massive stacked clock (upper band)
            val clockSize = min(w * 0.36f, h * 0.16f)
            clockPaint.textSize = clockSize
            val hourY = h * 0.24f + dy
            val minY = hourY + clockSize * 0.86f
            canvas.drawText(hourFmt.format(now), cx, hourY, clockPaint)
            canvas.drawText(minFmt.format(now), cx, minY, clockPaint)

            // Date + weekday
            datePaint.textSize = 13f * density
            canvas.drawText(dateFmt.format(now).uppercase(Locale.ROOT), cx, minY + 34f * density, datePaint)

            // 2. Static Geometric Wallpaper Logo (lower-center focal point)
            val logoCy = h * 0.65f + dy
            val logoRadius = min(w, h) * 0.19f
            strokePrimary.strokeWidth = 1.8f * density
            strokeSecondary.strokeWidth = 1.1f * density

            when (presets[presetIndex]) {
                "OPTION_B" -> drawHexLattice(canvas, cx, logoCy, logoRadius)
                "OPTION_C" -> drawPrismaticDelta(canvas, cx, logoCy, logoRadius)
                "OPTION_D" -> drawCuboidBlackSun(canvas, cx, logoCy, logoRadius)
                else -> drawOrbitalStar(canvas, cx, logoCy, logoRadius)
            }

            // 3. Minimal status footer
            val batt = readBatteryLabel()
            val footer = buildString {
                append("✧ ").append(callsign)
                if (batt.isNotBlank()) append("  ·  ").append(batt)
            }
            metaPaint.textSize = 11f * density
            canvas.drawText(footer, cx, h * 0.89f + dy, metaPaint)
            metaPaint.alpha = 70
            canvas.drawText("TAP LOGO TO CYCLE · DOUBLE-TAP TO EXIT", cx, h * 0.93f + dy, metaPaint)
            metaPaint.alpha = 120
        }

        private fun drawOrbitalStar(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            // Outer orbital ring + inner iris
            canvas.drawCircle(cx, cy, r * 0.92f, strokeSecondary)
            canvas.drawCircle(cx, cy, r * 0.28f, strokeSecondary)
            // Classic 4-point Turing star
            val star = Path().apply {
                val inner = r * 0.22f
                moveTo(cx, cy - r)
                quadTo(cx + inner * 0.55f, cy - inner * 0.55f, cx + r, cy)
                quadTo(cx + inner * 0.55f, cy + inner * 0.55f, cx, cy + r)
                quadTo(cx - inner * 0.55f, cy + inner * 0.55f, cx - r, cy)
                quadTo(cx - inner * 0.55f, cy - inner * 0.55f, cx, cy - r)
                close()
            }
            canvas.drawPath(star, strokePrimary)
        }

        private fun drawHexLattice(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            fun hexPath(radius: Float, rotDeg: Float): Path {
                val p = Path()
                for (i in 0 until 6) {
                    val rad = Math.toRadians((rotDeg + i * 60f).toDouble())
                    val px = cx + (cos(rad) * radius).toFloat()
                    val py = cy + (sin(rad) * radius).toFloat()
                    if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
                }
                p.close()
                return p
            }
            canvas.drawPath(hexPath(r, 30f), strokePrimary)
            canvas.drawPath(hexPath(r * 0.64f, 0f), strokeSecondary)
            canvas.drawPath(hexPath(r * 0.32f, 30f), strokePrimary)
        }

        private fun drawPrismaticDelta(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            fun triPath(radius: Float, inverted: Boolean): Path {
                val startDeg = if (inverted) 90f else -90f
                val p = Path()
                for (i in 0 until 3) {
                    val rad = Math.toRadians((startDeg + i * 120f).toDouble())
                    val px = cx + (cos(rad) * radius).toFloat()
                    val py = cy + (sin(rad) * radius).toFloat()
                    if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
                }
                p.close()
                return p
            }
            canvas.drawPath(triPath(r, false), strokePrimary)
            canvas.drawPath(triPath(r * 0.72f, true), strokeSecondary)
            canvas.drawPath(triPath(r * 0.42f, false), strokePrimary)
        }

        private fun drawCuboidBlackSun(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            val s = r * 0.72f
            canvas.drawRect(cx - s, cy - s, cx + s, cy + s, strokePrimary)
            canvas.save()
            canvas.rotate(45f, cx, cy)
            canvas.drawRect(cx - s * 0.78f, cy - s * 0.78f, cx + s * 0.78f, cy + s * 0.78f, strokeSecondary)
            canvas.restore()
            canvas.drawCircle(cx, cy, r * 0.30f, strokePrimary)
        }
    }
}

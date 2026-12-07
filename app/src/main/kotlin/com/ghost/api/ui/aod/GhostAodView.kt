package com.ghost.api.ui.aod

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.view.View
import com.ghost.api.Constants
import com.ghost.api.GemmaNotificationListener
import com.ghost.api.audio.SystemVisualizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

/**
 * Pure-OLED Playing-Card Always-On Display View.
 *
 * Design principles:
 * - True #000000 OLED black with thin-stroke flattened vector variants of the 4 GHOST wallpapers
 *   (Orbital Star, Hex Lattice, Prismatic Delta, Cuboid Black Sun) locked dead-center.
 * - Playing-card symmetric corner indices (top-left + 180-deg mirrored bottom-right) for clock,
 *   date, battery %, and active notification badge.
 * - Raw gravity/accelerometer 360-degree orientation (0 / 90 / 180 / 270 deg) that works even
 *   when Android's system rotation lock is enabled (upside-down lanyard or landscape desk stand).
 * - Centered rounded Album Art + accent halo when music is actively playing.
 * - Gentle +-8dp orbital burn-in pixel shift around true center every 60s.
 */
class GhostAodView(
    context: Context,
    private val onBatteryGuardTripped: () -> Unit = {},
    private val onPocketCovered: () -> Unit = {}
) : View(context), SensorEventListener {

    private val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val density = context.resources.displayMetrics.density

    private var themeKey: String = "ORBITAL_STAR"
    private var showClock: Boolean = true
    private var showBattery: Boolean = true
    private var showNotifs: Boolean = true
    private var showMedia: Boolean = true
    private var autoRotate: Boolean = true
    private var batteryGuard: Boolean = true
    private var pocketGuard: Boolean = true

    // Smooth 360-degree Canvas rotation driven directly by gravity/accelerometer (ignores system lock)
    private var targetRotationDeg: Float = 0f
    private var currentRotationDeg: Float = 0f

    // Breathing animation + subtle OLED burn-in shift
    private var phase: Float = 0f
    private var lastFrameMs: Long = System.currentTimeMillis()
    private var cachedBatteryPct: Int = 100
    private var cachedIsCharging: Boolean = false
    private var cachedNotifCount: Int = 0
    private var lastTelemetryPollMs: Long = 0L

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("EEE, d MMM", Locale.getDefault())

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val clockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 232, 240, 255)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textSize = 26f * density
    }
    private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 148, 176, 218)
        typeface = Typeface.MONOSPACE
        textSize = 11.5f * density
    }
    private val pipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 139, 180, 246)
        textAlign = Paint.Align.CENTER
        textSize = 16f * density
    }
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val tickRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val dt = ((now - lastFrameMs).coerceIn(16L, 250L)) / 1000f
            lastFrameMs = now
            phase += dt * 0.85f

            // Smooth shortest-angle interpolation for 360-degree orientation
            var diff = targetRotationDeg - currentRotationDeg
            while (diff > 180f) diff -= 360f
            while (diff < -180f) diff += 360f
            if (abs(diff) > 0.4f) {
                currentRotationDeg = (currentRotationDeg + diff * (dt * 7f).coerceAtMost(1f) + 360f) % 360f
            } else {
                currentRotationDeg = targetRotationDeg
            }

            if (now - lastTelemetryPollMs >= 2000L) {
                lastTelemetryPollMs = now
                pollTelemetry()
            }

            invalidate()
            // ~15fps is ultra-low-power on OLED while keeping breathing & rotation smooth
            postDelayed(this, 66L)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        reloadPrefs()
    }

    fun reloadPrefs() {
        val rawTheme = prefs.getString(Constants.PREF_AOD_THEME, "AUTO") ?: "AUTO"
        themeKey = if (rawTheme == "AUTO") {
            when ((prefs.getString(Constants.PREF_VISUALIZER_PRESET, "ORBITAL_STAR") ?: "ORBITAL_STAR").uppercase(Locale.ROOT)) {
                "HEX", "HEX_LATTICE", "HONEYCOMB" -> "HEX_LATTICE"
                "DELTA", "PRISMATIC_DELTA", "SEVEN_NATION" -> "PRISMATIC_DELTA"
                "CUBOID", "CUBOID_BLACK_SUN", "BLACK_SUN" -> "CUBOID_BLACK_SUN"
                else -> "ORBITAL_STAR"
            }
        } else rawTheme

        showClock = prefs.getBoolean(Constants.PREF_AOD_SHOW_CLOCK, true)
        showBattery = prefs.getBoolean(Constants.PREF_AOD_SHOW_BATTERY, true)
        showNotifs = prefs.getBoolean(Constants.PREF_AOD_SHOW_NOTIFS, true)
        showMedia = prefs.getBoolean(Constants.PREF_AOD_SHOW_MEDIA, true)
        autoRotate = prefs.getBoolean(Constants.PREF_AOD_AUTO_ROTATE, true)
        batteryGuard = prefs.getBoolean(Constants.PREF_AOD_BATTERY_GUARD, true)
        pocketGuard = prefs.getBoolean(Constants.PREF_AOD_POCKET_GUARD, true)
    }

    fun startLoop() {
        reloadPrefs()
        pollTelemetry()
        registerSensors()
        lastFrameMs = System.currentTimeMillis()
        removeCallbacks(tickRunnable)
        post(tickRunnable)
    }

    fun stopLoop() {
        removeCallbacks(tickRunnable)
        unregisterSensors()
    }

    private fun registerSensors() {
        val sm = sensorManager ?: return
        if (autoRotate) {
            val grav = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
                ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            grav?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        }
        if (pocketGuard) {
            sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let {
                sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
    }

    private fun unregisterSensors() {
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Exception) {}
    }

    private fun pollTelemetry() {
        try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            if (level >= 0 && scale > 0) {
                cachedBatteryPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
            }
            cachedIsCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

            if (batteryGuard && !cachedIsCharging && cachedBatteryPct <= Constants.BATTERY_WORRIED_ENTER_PERCENT) {
                onBatteryGuardTripped()
                return
            }
        } catch (_: Exception) {}

        cachedNotifCount = try {
            GemmaNotificationListener.getActiveNotificationsContext(10).size
        } catch (_: Exception) {
            0
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val ev = event ?: return
        when (ev.sensor.type) {
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                if (!autoRotate) return
                val x = ev.values[0]
                val y = ev.values[1]
                val z = ev.values[2]
                // Ignore orientation jitter when lying flat on a table
                if (abs(z) > 8.2f) return
                val absX = abs(x)
                val absY = abs(y)
                // Require clear dominance (hysteresis) before flipping
                if (absY > absX * 1.45f) {
                    targetRotationDeg = if (y >= 0f) 0f else 180f
                } else if (absX > absY * 1.45f) {
                    targetRotationDeg = if (x >= 0f) 90f else 270f
                }
            }
            Sensor.TYPE_PROXIMITY -> {
                if (!pocketGuard) return
                val maxRange = ev.sensor.maximumRange.coerceAtLeast(1f)
                if (ev.values[0] < min(3f, maxRange)) {
                    onPocketCovered()
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun resolveAccentColor(): Int {
        val colors = SystemVisualizer.currentAlbumColors
        if (colors != null && colors.isNotEmpty()) return colors[0]
        return Color.parseColor("#8BB4F6")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.BLACK)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val accent = resolveAccentColor()
        val breathe = 0.5f + 0.5f * sin(phase)

        // Subtle OLED burn-in pixel shift (+-8dp slow orbital drift around true center)
        val minutes = (System.currentTimeMillis() / 60_000.0)
        val shiftX = (cos(minutes * 0.7) * 8f * density).toFloat()
        val shiftY = (sin(minutes * 0.5) * 8f * density).toFloat()

        // Effective rotated viewport dimensions
        val isLandscape = (abs(currentRotationDeg - 90f) < 45f) || (abs(currentRotationDeg - 270f) < 45f)
        val effW = if (isLandscape) h else w
        val effH = if (isLandscape) w else h

        canvas.save()
        canvas.translate(w / 2f + shiftX, h / 2f + shiftY)
        canvas.rotate(currentRotationDeg)

        // 1. Dead-center hero: Album Art (if music playing) OR flattened thematic OLED geometry
        val albumArt = if (showMedia && SystemVisualizer.isMediaPlaying) SystemVisualizer.activeAlbumArt else null
        val heroRadius = (min(effW, effH) * 0.24f).coerceIn(68f * density, 130f * density)

        if (albumArt != null && !albumArt.isRecycled) {
            drawCenteredAlbumArt(canvas, albumArt, heroRadius, accent, breathe)
        } else {
            when (themeKey) {
                "HEX_LATTICE" -> drawHexLatticeAod(canvas, heroRadius, accent, breathe)
                "PRISMATIC_DELTA" -> drawPrismaticDeltaAod(canvas, heroRadius, accent, breathe)
                "CUBOID_BLACK_SUN" -> drawCuboidBlackSunAod(canvas, heroRadius, accent, breathe)
                else -> drawOrbitalStarAod(canvas, heroRadius, accent, breathe)
            }
        }

        // 2. Playing-card symmetric corner indices (top-left + 180-deg mirrored bottom-right)
        val padX = 24f * density
        val padY = 34f * density
        val halfW = effW / 2f - padX
        val halfH = effH / 2f - padY

        drawPlayingCardCorner(canvas, -halfW, -halfH, accent, mirrored = false)
        canvas.save()
        canvas.rotate(180f)
        drawPlayingCardCorner(canvas, -halfW, -halfH, accent, mirrored = true)
        canvas.restore()

        canvas.restore()
    }

    private fun drawPlayingCardCorner(canvas: Canvas, x: Float, y: Float, accent: Int, mirrored: Boolean) {
        val now = Date()
        var cursorY = y + 20f * density

        if (showClock) {
            clockPaint.color = Color.argb(if (mirrored) 150 else 230, 232, 240, 255)
            clockPaint.textSize = (if (mirrored) 18f else 26f) * density
            canvas.drawText(timeFmt.format(now), x, cursorY, clockPaint)
            cursorY += (if (mirrored) 15f else 18f) * density
            if (!mirrored) {
                metaPaint.color = Color.argb(165, 160, 186, 224)
                canvas.drawText(dateFmt.format(now).uppercase(Locale.getDefault()), x, cursorY, metaPaint)
                cursorY += 15f * density
            }
        }

        val infoParts = mutableListOf<String>()
        if (showBattery) {
            val bolt = if (cachedIsCharging) "⚡" else ""
            infoParts.add("$bolt$cachedBatteryPct%")
        }
        if (showNotifs && cachedNotifCount > 0) {
            infoParts.add("● $cachedNotifCount")
        }
        if (infoParts.isNotEmpty()) {
            metaPaint.color = Color.argb(180, Color.red(accent), Color.green(accent), Color.blue(accent))
            canvas.drawText(infoParts.joinToString("  "), x, cursorY, metaPaint)
            cursorY += 16f * density
        }

        // Playing-card suit pip (✧)
        pipPaint.color = Color.argb(190, Color.red(accent), Color.green(accent), Color.blue(accent))
        pipPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("✧", x, cursorY, pipPaint)
    }

    private fun drawCenteredAlbumArt(canvas: Canvas, bmp: Bitmap, radius: Float, accent: Int, breathe: Float) {
        val rect = RectF(-radius, -radius, radius, radius)
        val corner = 18f * density

        // Subtle OLED accent rim
        strokePaint.color = Color.argb((120 + (breathe * 70).toInt()).coerceIn(0, 255), Color.red(accent), Color.green(accent), Color.blue(accent))
        strokePaint.strokeWidth = 2.2f * density
        val rimRect = RectF(-radius - 4f * density, -radius - 4f * density, radius + 4f * density, radius + 4f * density)
        canvas.drawRoundRect(rimRect, corner + 3f * density, corner + 3f * density, strokePaint)

        // Clipped rounded album art (dimmed slightly for OLED comfort)
        canvas.save()
        val clipPath = Path().apply { addRoundRect(rect, corner, corner, Path.Direction.CW) }
        canvas.clipPath(clipPath)
        artPaint.alpha = 215
        canvas.drawBitmap(bmp, null, rect, artPaint)
        canvas.restore()
    }

    /** Theme 1: Flattened OLED Orbital Star */
    private fun drawOrbitalStarAod(canvas: Canvas, r: Float, accent: Int, breathe: Float) {
        val alphaMain = (145 + (breathe * 65).toInt()).coerceIn(0, 255)
        strokePaint.color = Color.argb(alphaMain, Color.red(accent), Color.green(accent), Color.blue(accent))
        strokePaint.strokeWidth = 1.8f * density

        // Outer breathing iris ring
        canvas.drawCircle(0f, 0f, r * (0.92f + breathe * 0.06f), strokePaint)

        // 4-point GHOST star
        val star = Path().apply {
            val outer = r * 0.72f
            val inner = r * 0.19f
            moveTo(0f, -outer)
            lineTo(inner, -inner)
            lineTo(outer, 0f)
            lineTo(inner, inner)
            lineTo(0f, outer)
            lineTo(-inner, inner)
            lineTo(-outer, 0f)
            lineTo(-inner, -inner)
            close()
        }
        canvas.drawPath(star, strokePaint)

        // 3 subtle orbital satellite dots
        fillPaint.color = Color.argb(alphaMain, Color.red(accent), Color.green(accent), Color.blue(accent))
        for (i in 0 until 3) {
            val a = phase * 0.35f + i * (2f * PI.toFloat() / 3f)
            val ox = cos(a) * r * 1.12f
            val oy = sin(a) * r * 1.12f
            canvas.drawCircle(ox, oy, 2.5f * density, fillPaint)
        }
    }

    /** Theme 2: Flattened OLED Hex Lattice */
    private fun drawHexLatticeAod(canvas: Canvas, r: Float, accent: Int, breathe: Float) {
        val alphaMain = (140 + (breathe * 70).toInt()).coerceIn(0, 255)
        strokePaint.strokeWidth = 1.8f * density
        strokePaint.color = Color.argb(alphaMain, Color.red(accent), Color.green(accent), Color.blue(accent))

        fun drawHex(cx: Float, cy: Float, rad: Float) {
            val p = Path()
            for (i in 0 until 6) {
                val a = Math.toRadians((60.0 * i) - 30.0)
                val px = cx + (cos(a) * rad).toFloat()
                val py = cy + (sin(a) * rad).toFloat()
                if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
            }
            p.close()
            canvas.drawPath(p, strokePaint)
        }

        val cellR = r * 0.44f
        drawHex(0f, 0f, cellR * (0.96f + breathe * 0.06f))
        strokePaint.color = Color.argb((alphaMain * 0.65f).toInt(), Color.red(accent), Color.green(accent), Color.blue(accent))
        val dist = cellR * sqrt(3f)
        for (i in 0 until 6) {
            val a = Math.toRadians(60.0 * i)
            drawHex((cos(a) * dist).toFloat(), (sin(a) * dist).toFloat(), cellR * 0.85f)
        }
    }

    /** Theme 3: Flattened OLED Prismatic Delta */
    private fun drawPrismaticDeltaAod(canvas: Canvas, r: Float, accent: Int, breathe: Float) {
        val alphaMain = (145 + (breathe * 65).toInt()).coerceIn(0, 255)
        strokePaint.strokeWidth = 1.9f * density

        for (i in 0 until 3) {
            val scale = 1.0f - i * 0.28f + breathe * 0.04f
            val rad = r * scale
            strokePaint.color = Color.argb((alphaMain * (1f - i * 0.22f)).toInt().coerceIn(40, 255), Color.red(accent), Color.green(accent), Color.blue(accent))
            val tri = Path().apply {
                moveTo(0f, -rad)
                lineTo(rad * 0.866f, rad * 0.5f)
                lineTo(-rad * 0.866f, rad * 0.5f)
                close()
            }
            canvas.drawPath(tri, strokePaint)
        }
        // Subtle inverted nabla inner accent
        strokePaint.color = Color.argb(120, Color.red(accent), Color.green(accent), Color.blue(accent))
        val inv = r * 0.34f
        val nabla = Path().apply {
            moveTo(0f, inv)
            lineTo(inv * 0.866f, -inv * 0.5f)
            lineTo(-inv * 0.866f, -inv * 0.5f)
            close()
        }
        canvas.drawPath(nabla, strokePaint)
    }

    /** Theme 4: Flattened OLED Cuboid Black Sun */
    private fun drawCuboidBlackSunAod(canvas: Canvas, r: Float, accent: Int, breathe: Float) {
        val alphaMain = (145 + (breathe * 65).toInt()).coerceIn(0, 255)
        strokePaint.strokeWidth = 1.8f * density
        strokePaint.color = Color.argb(alphaMain, Color.red(accent), Color.green(accent), Color.blue(accent))

        // Black-sun outer halo
        canvas.drawCircle(0f, 0f, r * (0.94f + breathe * 0.05f), strokePaint)

        // Minimalist isometric wireframe cube inside
        val s = r * 0.56f
        val dy = s * 0.5f
        val dx = s * 0.866f
        val cube = Path().apply {
            moveTo(0f, -s)
            lineTo(dx, -dy)
            lineTo(dx, dy)
            lineTo(0f, s)
            lineTo(-dx, dy)
            lineTo(-dx, -dy)
            close()
            moveTo(0f, 0f); lineTo(0f, s)
            moveTo(0f, 0f); lineTo(dx, -dy)
            moveTo(0f, 0f); lineTo(-dx, -dy)
        }
        canvas.drawPath(cube, strokePaint)
    }
}

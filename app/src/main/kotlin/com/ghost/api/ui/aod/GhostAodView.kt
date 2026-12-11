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
import android.view.Surface
import android.view.View
import com.ghost.api.Constants
import com.ghost.api.GemmaNotificationListener
import com.ghost.api.audio.SystemVisualizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

/**
 * Docked & Charging Screensaver View (DreamService) aligned with GHOST's live wallpaper aesthetics.
 *
 * Design principles:
 * - True #000000 OLED black backdrop with rich multi-pass bloom sacred geometry matching the
 *   4 GHOST wallpaper presets (Orbital Star, Hex Lattice, Prismatic Delta, Cuboid Black Sun).
 * - Audio-reactive pulse + Chameleon palette colors via [SystemVisualizer.AudioListener].
 * - Circular aperture cutout inside the core for active Music Album Art or installed Cloud AI
 *   app icon (same aperture metaphor as AvatarWallpaperService, no awkward floating square).
 * - Display-rotation-compensated 360-degree orientation so horizontal desk-stand docking stays
 *   rock-solid whether Android's system auto-rotate is enabled or locked.
 * - Minimal docked HUD: clock, date, battery/charging %, notification count, and now-playing track.
 * - Gentle +-8dp orbital burn-in pixel shift around true center.
 */
class GhostAodView(
    context: Context
) : View(context), SensorEventListener, SystemVisualizer.AudioListener {

    private val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val density = context.resources.displayMetrics.density

    private var themeKey: String = "ORBITAL_STAR"
    private var showClock: Boolean = true
    private var showBattery: Boolean = true
    private var showNotifs: Boolean = true
    private var showMedia: Boolean = true
    private var autoRotate: Boolean = true

    // Display-compensated 360-degree orientation (0 / 90 / 180 / 270 deg)
    private var lastRawGravityDeg: Float = 0f
    private var targetRotationDeg: Float = 0f
    private var currentRotationDeg: Float = 0f

    // Smooth animation + audio reactivity
    private var phase: Float = 0f
    private var lastFrameMs: Long = System.currentTimeMillis()
    @Volatile private var rawBass: Float = 0f
    @Volatile private var rawIntensity: Float = 0f
    private var smoothedBass: Float = 0f
    private var smoothedIntensity: Float = 0f
    private var apertureArtAlpha: Float = 0f

    private var cachedBatteryPct: Int = 100
    private var cachedIsCharging: Boolean = false
    private var cachedNotifCount: Int = 0
    private var lastTelemetryPollMs: Long = 0L

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("EEE, d MMM", Locale.getDefault())

    private val defaultPalette = intArrayOf(
        Color.parseColor("#8BB4F6"), // 0: GHOST Cobalt
        Color.parseColor("#4285F4"), // 1: Google Blue
        Color.parseColor("#A78BFA"), // 2: Ethereal Violet
        Color.parseColor("#171D2D"), // 3: Midnight Slate
        Color.parseColor("#00E5FF")  // 4: Electric Cyan
    )

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val clockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(238, 238, 244, 255)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textSize = 32f * density
    }
    private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 168, 194, 232)
        typeface = Typeface.MONOSPACE
        textSize = 12f * density
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 224, 234, 250)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        textSize = 13f * density
        textAlign = Paint.Align.CENTER
    }
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val cachedPath = Path()
    private val cachedClipPath = Path()
    private val artSrcRect = Rect()
    private val artDstRect = RectF()

    private val tickRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val dt = ((now - lastFrameMs).coerceIn(16L, 250L)) / 1000f
            lastFrameMs = now
            phase += dt * 0.9f

            // Smooth audio decay
            smoothedBass += (rawBass - smoothedBass) * 0.18f
            smoothedIntensity += (rawIntensity - smoothedIntensity) * 0.15f
            rawBass *= 0.90f
            rawIntensity *= 0.90f

            // Keep display-compensated rotation synced even if system window rotated
            updateTargetRotationFromDisplay()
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
            // ~30fps for smooth docked/charging wallpaper animation
            postDelayed(this, 33L)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        reloadPrefs()
    }

    fun reloadPrefs() {
        val rawTheme = prefs.getString(Constants.PREF_AOD_THEME, "AUTO") ?: "AUTO"
        themeKey = if (rawTheme == "AUTO") {
            when ((prefs.getString(Constants.PREF_VISUALIZER_PRESET, "OPTION_A") ?: "OPTION_A").uppercase(Locale.ROOT)) {
                "OPTION_B", "HEX", "HEX_LATTICE", "HONEYCOMB" -> "HEX_LATTICE"
                "OPTION_C", "DELTA", "PRISMATIC_DELTA", "SEVEN_NATION" -> "PRISMATIC_DELTA"
                "OPTION_D", "CUBOID", "CUBOID_BLACK_SUN", "BLACK_SUN" -> "CUBOID_BLACK_SUN"
                else -> "ORBITAL_STAR"
            }
        } else rawTheme

        showClock = prefs.getBoolean(Constants.PREF_AOD_SHOW_CLOCK, true)
        showBattery = prefs.getBoolean(Constants.PREF_AOD_SHOW_BATTERY, true)
        showNotifs = prefs.getBoolean(Constants.PREF_AOD_SHOW_NOTIFS, true)
        showMedia = prefs.getBoolean(Constants.PREF_AOD_SHOW_MEDIA, true)
        autoRotate = prefs.getBoolean(Constants.PREF_AOD_AUTO_ROTATE, true)
    }

    fun startLoop() {
        reloadPrefs()
        lastRawGravityDeg = getDisplayRotationDegrees()
        targetRotationDeg = 0f
        currentRotationDeg = 0f
        pollTelemetry()
        registerSensors()
        SystemVisualizer.addListener(this)
        lastFrameMs = System.currentTimeMillis()
        removeCallbacks(tickRunnable)
        post(tickRunnable)
    }

    fun stopLoop() {
        removeCallbacks(tickRunnable)
        unregisterSensors()
        SystemVisualizer.removeListener(this)
    }

    override fun onAudioData(waveform: ByteArray, fft: ByteArray, intensity: Float, bass: Float) {
        rawIntensity = intensity.coerceIn(0f, 100f)
        rawBass = bass.coerceIn(0f, 100f)
    }

    override fun onColorsChanged(colors: IntArray?) {
        postInvalidate()
    }

    private fun registerSensors() {
        val sm = sensorManager ?: return
        if (autoRotate) {
            val grav = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
                ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            grav?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        }
    }

    private fun unregisterSensors() {
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Exception) {}
    }

    private fun getDisplayRotationDegrees(): Float {
        val rot = display?.rotation ?: Surface.ROTATION_0
        return when (rot) {
            Surface.ROTATION_90 -> 90f
            Surface.ROTATION_180 -> 180f
            Surface.ROTATION_270 -> 270f
            else -> 0f
        }
    }

    private fun updateTargetRotationFromDisplay() {
        if (!autoRotate) {
            targetRotationDeg = 0f
            return
        }
        // Subtract Android's current display rotation from hardware gravity orientation so we NEVER
        // double-rotate when the DreamService window itself rotates into landscape on a dock.
        val displayDeg = getDisplayRotationDegrees()
        targetRotationDeg = ((lastRawGravityDeg - displayDeg) % 360f + 360f) % 360f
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
                // Ignore orientation jitter when lying completely flat on a table,
                // while still allowing angled desk charging stands (~25-30 deg tilt).
                if (abs(z) > 8.8f) return
                val absX = abs(x)
                val absY = abs(y)
                if (absY > absX * 1.45f) {
                    lastRawGravityDeg = if (y >= 0f) 0f else 180f
                    updateTargetRotationFromDisplay()
                } else if (absX > absY * 1.45f) {
                    lastRawGravityDeg = if (x >= 0f) 90f else 270f
                    updateTargetRotationFromDisplay()
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun resolvePalette(): IntArray {
        val colors = SystemVisualizer.currentAlbumColors
        return if (colors != null && colors.size >= 4) colors else defaultPalette
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.BLACK)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val palette = resolvePalette()
        val accent = palette[0]
        val secondary = palette[1 % palette.size]
        val tertiary = palette[2 % palette.size]
        val breathe = 0.5f + 0.5f * sin(phase)
        val bassPulse = smoothedBass * 0.28f * density

        // Subtle OLED burn-in pixel shift (+-8dp slow orbital drift around true center)
        val minutes = System.currentTimeMillis() / 60_000.0
        val shiftX = (cos(minutes * 0.7) * 8f * density).toFloat()
        val shiftY = (sin(minutes * 0.5) * 8f * density).toFloat()

        // Effective rotated viewport dimensions
        val canvasRotatedSideways = (abs(currentRotationDeg - 90f) < 45f) || (abs(currentRotationDeg - 270f) < 45f)
        val effW = if (canvasRotatedSideways) h else w
        val effH = if (canvasRotatedSideways) w else h
        val isHorizontalLayout = effW > effH

        // Active aperture artwork: Music Album Art OR installed Cloud AI App Icon
        val isMedia = showMedia && SystemVisualizer.isMediaPlaying && SystemVisualizer.activeAlbumArt != null
        val apertureArt = when {
            isMedia -> SystemVisualizer.activeAlbumArt
            SystemVisualizer.activeAgentIcon != null -> SystemVisualizer.activeAgentIcon
            else -> null
        }?.takeIf { !it.isRecycled }

        val targetArtAlpha = if (apertureArt != null) 235f else 0f
        apertureArtAlpha += (targetArtAlpha - apertureArtAlpha) * 0.12f
        val currentArtAlpha = apertureArtAlpha.toInt().coerceIn(0, 255)

        canvas.save()
        canvas.translate(w / 2f + shiftX, h / 2f + shiftY)
        canvas.rotate(currentRotationDeg)

        val minDim = min(effW, effH)
        val heroRadius = (minDim * if (isHorizontalLayout) 0.36f else 0.34f).coerceIn(92f * density, 180f * density)
        val apertureRadius = (heroRadius * 0.34f + bassPulse * 0.25f).coerceIn(34f * density, 74f * density)

        // 1. Wallpaper-matched sacred geometry core + multi-pass bloom
        when (themeKey) {
            "HEX_LATTICE" -> drawHexLatticeCore(canvas, heroRadius, apertureRadius, palette, breathe, bassPulse, apertureArt, currentArtAlpha)
            "PRISMATIC_DELTA" -> drawPrismaticDeltaCore(canvas, heroRadius, apertureRadius, palette, breathe, bassPulse, apertureArt, currentArtAlpha)
            "CUBOID_BLACK_SUN" -> drawCuboidBlackSunCore(canvas, heroRadius, apertureRadius, palette, breathe, bassPulse, apertureArt, currentArtAlpha)
            else -> drawOrbitalStarCore(canvas, heroRadius, apertureRadius, palette, breathe, bassPulse, apertureArt, currentArtAlpha)
        }

        // 2. Clean docked/charging HUD (landscape desk-stand vs portrait)
        drawDockedHud(canvas, effW, effH, isHorizontalLayout, accent, secondary, tertiary, isMedia)

        canvas.restore()
    }

    /** Draws album art or cloud AI app icon clipped cleanly inside the circular core aperture. */
    private fun drawCircularApertureArt(canvas: Canvas, bmp: Bitmap, apertureRadius: Float, accent: Int, alpha: Int) {
        if (alpha <= 5) return
        val srcW = bmp.width
        val srcH = bmp.height
        val minSide = min(srcW, srcH)
        val srcX = (srcW - minSide) / 2
        val srcY = (srcH - minSide) / 2
        artSrcRect.set(srcX, srcY, srcX + minSide, srcY + minSide)
        val drawR = apertureRadius * 1.04f
        artDstRect.set(-drawR, -drawR, drawR, drawR)

        cachedClipPath.reset()
        cachedClipPath.addCircle(0f, 0f, apertureRadius, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(cachedClipPath)
        artPaint.alpha = alpha
        canvas.drawBitmap(bmp, artSrcRect, artDstRect, artPaint)
        canvas.restore()

        // Cybernetic aperture rim matching AvatarWallpaperService
        strokePaint.color = Color.argb((alpha * 0.72f).toInt().coerceIn(0, 255), Color.red(accent), Color.green(accent), Color.blue(accent))
        strokePaint.strokeWidth = 2.2f * density
        canvas.drawCircle(0f, 0f, apertureRadius, strokePaint)
    }

    private fun buildHollowSacredStarPath(
        path: Path,
        outerRadius: Float,
        waistFactor: Float,
        innerTipRadius: Float,
        innerWaistRadius: Float
    ) {
        path.reset()
        val w = outerRadius * waistFactor
        // Outer 4-point sparkle (CW)
        path.moveTo(0f, -outerRadius)
        path.quadTo(w * 0.45f, -w * 0.45f, outerRadius, 0f)
        path.quadTo(w * 0.45f, w * 0.45f, 0f, outerRadius)
        path.quadTo(-w * 0.45f, w * 0.45f, -outerRadius, 0f)
        path.quadTo(-w * 0.45f, -w * 0.45f, 0f, -outerRadius)
        path.close()

        // Inner aperture cutout (CCW via EVEN_ODD fill)
        path.fillType = Path.FillType.EVEN_ODD
        path.moveTo(0f, -innerTipRadius)
        path.quadTo(innerWaistRadius * 0.55f, -innerWaistRadius * 0.55f, innerTipRadius, 0f)
        path.quadTo(innerWaistRadius * 0.55f, innerWaistRadius * 0.55f, 0f, innerTipRadius)
        path.quadTo(-innerWaistRadius * 0.55f, innerWaistRadius * 0.55f, -innerTipRadius, 0f)
        path.quadTo(-innerWaistRadius * 0.55f, -innerWaistRadius * 0.55f, 0f, -innerTipRadius)
        path.close()
    }

    /** Theme 1: Orbital Star — Wallpaper-matched hollow ✧ star + bloom + circular aperture */
    private fun drawOrbitalStarCore(
        canvas: Canvas,
        heroRadius: Float,
        apertureRadius: Float,
        palette: IntArray,
        breathe: Float,
        bassPulse: Float,
        apertureArt: Bitmap?,
        artAlpha: Int
    ) {
        val coreRadius = heroRadius + bassPulse * 0.45f
        val innerWaist = apertureRadius * 1.02f
        val innerTip = coreRadius * 0.54f

        // Subtle orbital resonance rings
        strokePaint.strokeWidth = 1.3f * density
        strokePaint.color = Color.argb((42 + (breathe * 32).toInt()).coerceIn(0, 255), Color.red(palette[1]), Color.green(palette[1]), Color.blue(palette[1]))
        canvas.drawCircle(0f, 0f, heroRadius * (0.78f + breathe * 0.04f), strokePaint)
        strokePaint.color = Color.argb((26 + (breathe * 24).toInt()).coerceIn(0, 255), Color.red(palette[0]), Color.green(palette[0]), Color.blue(palette[0]))
        canvas.drawCircle(0f, 0f, heroRadius * (1.02f + breathe * 0.05f), strokePaint)

        // Aperture artwork underneath the hollow star frame
        if (apertureArt != null && artAlpha > 5) {
            drawCircularApertureArt(canvas, apertureArt, apertureRadius, palette[0], artAlpha)
        }

        // Multi-pass volumetric bloom
        val bloomAlphas = intArrayOf(24, 42, 68, 105)
        val bloomOffsets = floatArrayOf(heroRadius * 0.62f, heroRadius * 0.40f, heroRadius * 0.22f, heroRadius * 0.09f)
        for (i in 0 until 4) {
            val c = palette[(3 - i) % palette.size]
            fillPaint.color = Color.argb(bloomAlphas[i], Color.red(c), Color.green(c), Color.blue(c))
            buildHollowSacredStarPath(
                path = cachedPath,
                outerRadius = coreRadius + bloomOffsets[i] + breathe * 8f * density,
                waistFactor = 0.36f,
                innerTipRadius = innerTip + bloomOffsets[i] * 0.22f,
                innerWaistRadius = innerWaist
            )
            canvas.drawPath(cachedPath, fillPaint)
        }

        // Crisp luminous star core
        fillPaint.color = Color.argb(242, 248, 251, 255)
        buildHollowSacredStarPath(
            path = cachedPath,
            outerRadius = coreRadius,
            waistFactor = 0.36f,
            innerTipRadius = innerTip,
            innerWaistRadius = innerWaist
        )
        canvas.drawPath(cachedPath, fillPaint)

        // Rotating satellite nodes
        val nodeColor = palette[0]
        fillPaint.color = Color.argb((175 + (breathe * 60).toInt()).coerceIn(0, 255), Color.red(nodeColor), Color.green(nodeColor), Color.blue(nodeColor))
        for (i in 0 until 3) {
            val a = phase * 0.35f + i * (2f * PI.toFloat() / 3f)
            canvas.drawCircle(cos(a) * heroRadius * 0.92f, sin(a) * heroRadius * 0.92f, 2.8f * density, fillPaint)
        }
    }

    /** Theme 2: Hex Lattice — Stage-lit double-bevel honeycomb + radial spokes + circular aperture */
    private fun drawHexLatticeCore(
        canvas: Canvas,
        heroRadius: Float,
        apertureRadius: Float,
        palette: IntArray,
        breathe: Float,
        bassPulse: Float,
        apertureArt: Bitmap?,
        artAlpha: Int
    ) {
        fun buildHexPath(cx: Float, cy: Float, rad: Float, rotDeg: Float = -30f) {
            cachedPath.reset()
            for (i in 0 until 6) {
                val a = Math.toRadians((60.0 * i) + rotDeg)
                val px = cx + (cos(a) * rad).toFloat()
                val py = cy + (sin(a) * rad).toFloat()
                if (i == 0) cachedPath.moveTo(px, py) else cachedPath.lineTo(px, py)
            }
            cachedPath.close()
        }

        val cellR = heroRadius * 0.50f + bassPulse * 0.25f
        val ringDist = cellR * sqrt(3f)
        val slowSpin = phase * 4f

        // 1. Stage-lit outer honeycomb facets (translucent fill + crisp neon bevel + inner echo)
        for (i in 0 until 6) {
            val a = Math.toRadians(60.0 * i + slowSpin)
            val hx = (cos(a) * ringDist).toFloat()
            val hy = (sin(a) * ringDist).toFloat()
            val facetColor = palette[i % 3]

            fillPaint.color = Color.argb((26 + (breathe * 22).toInt()).coerceIn(0, 255), Color.red(facetColor), Color.green(facetColor), Color.blue(facetColor))
            buildHexPath(hx, hy, cellR * 0.86f)
            canvas.drawPath(cachedPath, fillPaint)

            strokePaint.strokeWidth = 2.1f * density
            strokePaint.color = Color.argb((140 + (breathe * 70).toInt()).coerceIn(0, 255), Color.red(facetColor), Color.green(facetColor), Color.blue(facetColor))
            canvas.drawPath(cachedPath, strokePaint)

            strokePaint.strokeWidth = 1.0f * density
            strokePaint.color = Color.argb(95, 235, 244, 255)
            buildHexPath(hx, hy, cellR * 0.68f)
            canvas.drawPath(cachedPath, strokePaint)
        }

        // 2. Volumetric center bloom
        for (i in 3 downTo 1) {
            val c = palette[i % palette.size]
            fillPaint.color = Color.argb(32 + (3 - i) * 24, Color.red(c), Color.green(c), Color.blue(c))
            buildHexPath(0f, 0f, cellR * (1.04f + i * 0.16f + breathe * 0.04f))
            canvas.drawPath(cachedPath, fillPaint)
        }

        // 3. Obsidian mother hex chamber + circular aperture art
        fillPaint.color = Color.argb(245, 6, 8, 14)
        buildHexPath(0f, 0f, cellR)
        canvas.drawPath(cachedPath, fillPaint)

        if (apertureArt != null && artAlpha > 5) {
            drawCircularApertureArt(canvas, apertureArt, apertureRadius * 1.12f, palette[0], artAlpha)
        }

        // 4. Crisp luminous double-rimmed center hex frame
        strokePaint.strokeWidth = 3.2f * density
        strokePaint.color = Color.argb(242, 245, 250, 255)
        buildHexPath(0f, 0f, cellR)
        canvas.drawPath(cachedPath, strokePaint)

        strokePaint.strokeWidth = 1.8f * density
        strokePaint.color = Color.argb(225, Color.red(palette[0]), Color.green(palette[0]), Color.blue(palette[0]))
        buildHexPath(0f, 0f, cellR * 1.09f)
        canvas.drawPath(cachedPath, strokePaint)
    }

    /** Theme 3: Prismatic Delta — Glowing nested delta corridor + circular aperture */
    private fun drawPrismaticDeltaCore(
        canvas: Canvas,
        heroRadius: Float,
        apertureRadius: Float,
        palette: IntArray,
        breathe: Float,
        bassPulse: Float,
        apertureArt: Bitmap?,
        artAlpha: Int
    ) {
        fun buildTri(rad: Float, inverted: Boolean = false) {
            cachedPath.reset()
            val sign = if (inverted) -1f else 1f
            cachedPath.moveTo(0f, -rad * sign)
            cachedPath.lineTo(rad * 0.866f, rad * 0.5f * sign)
            cachedPath.lineTo(-rad * 0.866f, rad * 0.5f * sign)
            cachedPath.close()
        }

        // Layered perspective bloom triangles
        for (i in 0 until 4) {
            val scale = 1.12f - i * 0.18f + breathe * 0.04f + (bassPulse * 0.002f)
            val rad = heroRadius * scale
            val c = palette[i % palette.size]
            fillPaint.color = Color.argb(20 + i * 14, Color.red(c), Color.green(c), Color.blue(c))
            buildTri(rad)
            canvas.drawPath(cachedPath, fillPaint)

            strokePaint.strokeWidth = (2.4f - i * 0.35f).coerceAtLeast(1.2f) * density
            strokePaint.color = Color.argb((195 - i * 28).coerceIn(70, 240), Color.red(c), Color.green(c), Color.blue(c))
            canvas.drawPath(cachedPath, strokePaint)
        }

        // Subtle inverted nabla frame
        strokePaint.strokeWidth = 1.6f * density
        strokePaint.color = Color.argb(145, Color.red(palette[1]), Color.green(palette[1]), Color.blue(palette[1]))
        buildTri(heroRadius * 0.52f, inverted = true)
        canvas.drawPath(cachedPath, strokePaint)

        // Aperture artwork dead-center
        if (apertureArt != null && artAlpha > 5) {
            drawCircularApertureArt(canvas, apertureArt, apertureRadius, palette[0], artAlpha)
        }
    }

    /** Theme 4: Cuboid Black Sun — Eclipse corona + luminous cuboid diamond frame + circular aperture */
    private fun drawCuboidBlackSunCore(
        canvas: Canvas,
        heroRadius: Float,
        apertureRadius: Float,
        palette: IntArray,
        breathe: Float,
        bassPulse: Float,
        apertureArt: Bitmap?,
        artAlpha: Int
    ) {
        val sunR = heroRadius * 0.62f + bassPulse * 0.30f
        val cubeOuter = heroRadius * (1.04f + breathe * 0.04f)

        // 1. Eclipse corona bloom
        for (i in 4 downTo 1) {
            val c = palette[i % palette.size]
            fillPaint.color = Color.argb(20 + (4 - i) * 18, Color.red(c), Color.green(c), Color.blue(c))
            canvas.drawCircle(0f, 0f, sunR * (1.02f + i * 0.16f + breathe * 0.04f), fillPaint)
        }

        // 2. Outer isometric cuboid / diamond frame (ALWAYS visible around the black-sun aperture!)
        val dy = cubeOuter * 0.5f
        val dx = cubeOuter * 0.866f
        cachedPath.reset()
        cachedPath.moveTo(0f, -cubeOuter)
        cachedPath.lineTo(dx, -dy)
        cachedPath.lineTo(dx, dy)
        cachedPath.lineTo(0f, cubeOuter)
        cachedPath.lineTo(-dx, dy)
        cachedPath.lineTo(-dx, -dy)
        cachedPath.close()

        fillPaint.color = Color.argb(34, Color.red(palette[0]), Color.green(palette[0]), Color.blue(palette[0]))
        canvas.drawPath(cachedPath, fillPaint)
        strokePaint.strokeWidth = 2.6f * density
        strokePaint.color = Color.argb(230, Color.red(palette[0]), Color.green(palette[0]), Color.blue(palette[0]))
        canvas.drawPath(cachedPath, strokePaint)

        // Inner rotated diamond echo framing the eclipse disc
        val diaR = cubeOuter * 0.94f
        cachedPath.reset()
        cachedPath.moveTo(0f, -diaR)
        cachedPath.lineTo(diaR * 0.72f, 0f)
        cachedPath.lineTo(0f, diaR)
        cachedPath.lineTo(-diaR * 0.72f, 0f)
        cachedPath.close()
        strokePaint.strokeWidth = 1.6f * density
        strokePaint.color = Color.argb(170, 240, 246, 255)
        canvas.drawPath(cachedPath, strokePaint)

        // 3. Black sun disc + rim
        fillPaint.color = Color.BLACK
        canvas.drawCircle(0f, 0f, sunR, fillPaint)
        strokePaint.strokeWidth = 2.8f * density
        strokePaint.color = Color.argb(242, 248, 251, 255)
        canvas.drawCircle(0f, 0f, sunR, strokePaint)

        // 4. Aperture artwork inside black sun, OR inner isometric cube spokes when idle
        if (apertureArt != null && artAlpha > 5) {
            drawCircularApertureArt(canvas, apertureArt, sunR * 0.84f, palette[0], artAlpha)
        } else {
            val s = sunR * 0.66f
            val sdy = s * 0.5f
            val sdx = s * 0.866f
            cachedPath.reset()
            cachedPath.moveTo(0f, -s)
            cachedPath.lineTo(sdx, -sdy)
            cachedPath.lineTo(sdx, sdy)
            cachedPath.lineTo(0f, s)
            cachedPath.lineTo(-sdx, sdy)
            cachedPath.lineTo(-sdx, -sdy)
            cachedPath.close()
            cachedPath.moveTo(0f, 0f); cachedPath.lineTo(0f, s)
            cachedPath.moveTo(0f, 0f); cachedPath.lineTo(sdx, -sdy)
            cachedPath.moveTo(0f, 0f); cachedPath.lineTo(-sdx, -sdy)
            strokePaint.strokeWidth = 2.2f * density
            strokePaint.color = Color.argb((195 + (breathe * 55).toInt()).coerceIn(0, 255), Color.red(palette[1]), Color.green(palette[1]), Color.blue(palette[1]))
            canvas.drawPath(cachedPath, strokePaint)
        }
    }

    private fun drawDockedHud(
        canvas: Canvas,
        effW: Float,
        effH: Float,
        isHorizontal: Boolean,
        accent: Int,
        secondary: Int,
        tertiary: Int,
        isMedia: Boolean
    ) {
        val now = Date()
        val padX = 28f * density
        val padY = 34f * density
        val halfW = effW / 2f - padX
        val halfH = effH / 2f - padY

        val title = if (isMedia) SystemVisualizer.activeMediaTitle else null
        val artist = if (isMedia) SystemVisualizer.activeMediaArtist else null

        if (isHorizontal) {
            // Landscape desk-stand layout:
            // Left stack: Upscaled Clock + Date + Now Playing (keeps center visualizer 100% unobstructed!)
            var leftY = -18f * density
            if (showClock) {
                clockPaint.textAlign = Paint.Align.LEFT
                clockPaint.textSize = 54f * density
                canvas.drawText(timeFmt.format(now), -halfW, leftY, clockPaint)
                leftY += 26f * density

                metaPaint.textAlign = Paint.Align.LEFT
                metaPaint.textSize = 15f * density
                metaPaint.color = Color.argb(215, 198, 216, 242)
                canvas.drawText(dateFmt.format(now).uppercase(Locale.getDefault()), -halfW, leftY, metaPaint)
                leftY += 28f * density
            }

            if (!title.isNullOrBlank()) {
                val trimTitle = if (title.length > 24) title.take(23) + "…" else title
                trackPaint.textAlign = Paint.Align.LEFT
                trackPaint.textSize = 14.5f * density
                trackPaint.color = Color.argb(235, 240, 246, 255)
                canvas.drawText("♪ $trimTitle", -halfW, leftY, trackPaint)
                if (!artist.isNullOrBlank()) {
                    val trimArtist = if (artist.length > 26) artist.take(25) + "…" else artist
                    metaPaint.textAlign = Paint.Align.LEFT
                    metaPaint.textSize = 12.5f * density
                    metaPaint.color = Color.argb(205, Color.red(accent), Color.green(accent), Color.blue(accent))
                    canvas.drawText(trimArtist, -halfW, leftY + 18f * density, metaPaint)
                }
            }

            // Right stack: High-contrast upscaled Battery % & Notif count
            var rightY = -4f * density
            if (showBattery) {
                val bolt = if (cachedIsCharging) "⚡ " else ""
                clockPaint.textAlign = Paint.Align.RIGHT
                clockPaint.textSize = 26f * density
                clockPaint.color = Color.argb(235, 240, 246, 255)
                canvas.drawText("$bolt$cachedBatteryPct%", halfW, rightY, clockPaint)
                rightY += 28f * density
            }
            if (showNotifs && cachedNotifCount > 0) {
                metaPaint.textAlign = Paint.Align.RIGHT
                metaPaint.textSize = 16f * density
                metaPaint.color = Color.argb(235, Color.red(accent), Color.green(accent), Color.blue(accent))
                val notifWord = if (cachedNotifCount == 1) "notif" else "notifs"
                canvas.drawText("● $cachedNotifCount $notifWord", halfW, rightY, metaPaint)
            }
        } else {
            // Portrait layout: Upscaled Clock/date top-left, Battery/notifs top-right, Now Playing bottom-center
            if (showClock) {
                clockPaint.textAlign = Paint.Align.LEFT
                clockPaint.textSize = 48f * density
                clockPaint.color = Color.argb(240, 240, 246, 255)
                canvas.drawText(timeFmt.format(now), -halfW, -halfH + 40f * density, clockPaint)

                metaPaint.textAlign = Paint.Align.LEFT
                metaPaint.textSize = 14.5f * density
                metaPaint.color = Color.argb(210, 198, 216, 242)
                canvas.drawText(dateFmt.format(now).uppercase(Locale.getDefault()), -halfW, -halfH + 64f * density, metaPaint)
            }

            var rightY = -halfH + 34f * density
            if (showBattery) {
                val bolt = if (cachedIsCharging) "⚡ " else ""
                clockPaint.textAlign = Paint.Align.RIGHT
                clockPaint.textSize = 22f * density
                clockPaint.color = Color.argb(235, 240, 246, 255)
                canvas.drawText("$bolt$cachedBatteryPct%", halfW, rightY, clockPaint)
                rightY += 24f * density
            }
            if (showNotifs && cachedNotifCount > 0) {
                metaPaint.textAlign = Paint.Align.RIGHT
                metaPaint.textSize = 15f * density
                metaPaint.color = Color.argb(235, Color.red(accent), Color.green(accent), Color.blue(accent))
                canvas.drawText("● $cachedNotifCount", halfW, rightY, metaPaint)
            }

            if (!title.isNullOrBlank()) {
                val trimTitle = if (title.length > 34) title.take(33) + "…" else title
                trackPaint.textAlign = Paint.Align.CENTER
                trackPaint.textSize = 15f * density
                trackPaint.color = Color.argb(235, 240, 246, 255)
                val baseBottom = if (!artist.isNullOrBlank()) halfH - 24f * density else halfH - 8f * density
                canvas.drawText("♪ $trimTitle", 0f, baseBottom, trackPaint)
                if (!artist.isNullOrBlank()) {
                    val trimArtist = if (artist.length > 38) artist.take(37) + "…" else artist
                    metaPaint.textAlign = Paint.Align.CENTER
                    metaPaint.textSize = 13f * density
                    metaPaint.color = Color.argb(210, Color.red(accent), Color.green(accent), Color.blue(accent))
                    canvas.drawText(trimArtist, 0f, halfH - 4f * density, metaPaint)
                }
            }
        }
    }
}

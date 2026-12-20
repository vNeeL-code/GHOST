package com.ghost.api.ui

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import androidx.core.graphics.ColorUtils
import com.ghost.api.Constants
import com.ghost.api.GemmaService
import com.ghost.api.audio.SystemVisualizer
import kotlin.math.*

class AvatarWallpaperService : WallpaperService() {

    companion object {
        // Universal maximum parallax shift for gyroscope/accelerometer tilt tracking
        internal const val PARALLAX_MAX = 100f

        // Pre-computed static colors to eliminate runtime String parsing in 60fps render loop
        internal val COLOR_BACKGROUND = Color.parseColor("#0A0A0A")
        internal val COLOR_VOID = Color.parseColor("#060A10")
        internal val COLOR_SINGULARITY = Color.parseColor("#05050A")
        internal val COLOR_STAR_CORE = Color.parseColor("#F8FAFC")
        internal val COLOR_CYAN_ACCENT = Color.parseColor("#38BDF8")
        internal val COLOR_PALE_SLATE = Color.parseColor("#F1F5F9")
        internal val COLOR_SOFT_BLUE = Color.parseColor("#93C5FD")
        internal val COLOR_INDIGO = Color.parseColor("#818CF8")
        internal val COLOR_ORBIT_HALO = Color.parseColor("#E0F2FE")
        internal val COLOR_GOLD_RIM = Color.parseColor("#FBBF24")
        internal val COLOR_ELECTRIC_PURPLE = Color.parseColor("#A78BFA")
        internal val COLOR_COBALT_GLOW = Color.parseColor("#8BB4F6")

        internal val SUN_BLOOM_COLORS = intArrayOf(
            Color.parseColor("#991B1B"), // 0: Deep crimson outer storm
            Color.parseColor("#DC2626"), // 1: Neon red flare
            Color.parseColor("#EA580C"), // 2: Blazing solar orange
            Color.parseColor("#FBBF24")  // 3: Electric gold inner rim
        )
        internal val SUN_BLOOM_MULTIPLIERS = floatArrayOf(2.2f, 1.75f, 1.4f, 1.15f)
        internal val SUN_BLOOM_ALPHAS = intArrayOf(25, 45, 80, 140)

        internal val SATELLITE_COLORS = intArrayOf(
            Color.parseColor("#F97316"), // 0: Orange Apex
            Color.parseColor("#4285F4"), // 1: Google Blue
            Color.parseColor("#FBBC05"), // 2: Google Yellow
            Color.parseColor("#00F0FF"), // 3: Cyan Apex
            Color.parseColor("#34A853"), // 4: Google Green
            Color.parseColor("#EA4335")  // 5: Google Red
        )

        internal val BLOOM_ALPHAS_OPTION_A = intArrayOf(24, 42, 68, 105)

        internal val HEX_HALO_RADII_MULTS = floatArrayOf(1.80f, 2.80f, 4.20f, 6.00f)
        internal val HEX_HALO_BASS_MULTS = floatArrayOf(0.50f, 1.10f, 2.00f, 3.20f)
        internal val HEX_HALO_ALPHAS = intArrayOf(90, 65, 45, 25)
        internal val HEX_HALO_WIDTHS = floatArrayOf(3.5f, 2.8f, 2.2f, 1.8f)

        internal val HEX_BLOOM_CORE_MULTS = floatArrayOf(2.50f, 1.95f, 1.50f, 1.20f)
        internal val HEX_BLOOM_BASS_MULTS = floatArrayOf(2.20f, 1.60f, 1.05f, 0.50f)
        internal val HEX_BLOOM_ALPHAS = intArrayOf(35, 65, 110, 160)
        internal val HEX_BLOOM_WIDTHS = floatArrayOf(5.5f, 4.2f, 3.2f, 2.5f)

        internal val TRI_BLOOM_FOCAL_MULTS = floatArrayOf(2.40f, 1.85f, 1.45f, 1.18f)
        internal val TRI_BLOOM_MELODY_MULTS = floatArrayOf(1.20f, 0.85f, 0.50f, 0.25f)
        internal val TRI_BLOOM_ALPHAS = intArrayOf(35, 65, 110, 160)
        internal val TRI_BLOOM_WIDTHS = floatArrayOf(5.5f, 4.2f, 3.2f, 2.2f)

        internal val CUBE_BLOOM_CORE_MULTS = floatArrayOf(2.40f, 1.85f, 1.45f, 1.18f)
        internal val CUBE_BLOOM_BASS_MULTS = floatArrayOf(1.30f, 0.90f, 0.55f, 0.25f)
        internal val CUBE_BLOOM_ALPHAS = intArrayOf(35, 70, 115, 160)
        internal val CUBE_BLOOM_WIDTHS = floatArrayOf(5.5f, 4.2f, 3.2f, 2.2f)

    }

    override fun onCreateEngine(): Engine {
        return AvatarEngine()
    }

    inner class AvatarEngine : Engine(), SystemVisualizer.AudioListener, SensorEventListener {
        internal val engineResources get() = this@AvatarWallpaperService.resources
        
        internal val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        internal val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Zero-GC cached Path objects for 60fps geometry rendering
        internal val cachedDiamondPath = Path()
        internal val cachedTrianglePath = Path()
        internal val cachedHexPath = Path()
        internal val cachedWallPath = Path()
        internal val cachedChevronPath = Path()
        internal val cachedFlowerPath = Path()
        internal val cachedAperturePath = Path()
        internal val cachedStarPath = Path()
        internal val cachedBackdropStarPath = Path()
        internal val cachedGlyphBounds = Rect()

        // Album Art Persona Mask Drawing Assets
        internal val albumArtPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        internal val albumArtDstRect = RectF()
        internal val albumArtSrcRect = Rect()
        internal var glyphAlpha = 255f
        internal var albumArtAlpha = 0f
        internal var ringsAlpha = 0f

        internal fun drawStationaryAlbumArtThroughAperture(
            canvas: Canvas,
            aperturePath: Path,
            apertureLocalCx: Float,
            apertureLocalCy: Float,
            apertureGlobalCx: Float,
            apertureGlobalCy: Float,
            boardGlobalCx: Float,
            boardGlobalCy: Float,
            alpha: Int,
            localRotationDegrees: Float = 0f,
            customBoardRadius: Float? = null
        ) {
            val art = (if (SystemVisualizer.isMediaPlaying && SystemVisualizer.activeAlbumArt != null) {
                SystemVisualizer.activeAlbumArt
            } else {
                SystemVisualizer.activeAgentIcon
            }) ?: return
            if (alpha <= 5) return

            // Scaled down to match aperture size so more of the album art fits inside
            val boardRadius = customBoardRadius ?: (minOf(canvas.width, canvas.height) * 0.14f)

            canvas.save()
            // 1. Clip to moving aperture cutout in local coordinates
            canvas.clipPath(aperturePath)

            // 2. Undo local rotation so board underneath stays upright (cancels spinning in Hexagon)
            if (localRotationDegrees != 0f) {
                canvas.rotate(-localRotationDegrees, apertureLocalCx, apertureLocalCy)
            }

            // 3. Shift from moving aperture center to stationary board center
            // Constrain slip so the scaled-down album art never breaches the aperture boundary
            val maxSlip = boardRadius * 0.12f
            val dx = (boardGlobalCx - apertureGlobalCx).coerceIn(-maxSlip, maxSlip)
            val dy = (boardGlobalCy - apertureGlobalCy).coerceIn(-maxSlip, maxSlip)
            canvas.translate(apertureLocalCx + dx, apertureLocalCy + dy)

            // 4. Draw fixed-scale, unrotated, unstretched square album art at (0, 0)
            val srcW = art.width
            val srcH = art.height
            val minDim = minOf(srcW, srcH)
            val srcX = (srcW - minDim) / 2
            val srcY = (srcH - minDim) / 2
            albumArtSrcRect.set(srcX, srcY, srcX + minDim, srcY + minDim)
            albumArtDstRect.set(-boardRadius, -boardRadius, boardRadius, boardRadius)

            albumArtPaint.alpha = alpha
            canvas.drawBitmap(art, albumArtSrcRect, albumArtDstRect, albumArtPaint)

            canvas.restore()
        }

        // Cached Preferences - avoid framework disk/mutex hits inside Choreographer loop
        internal var cachedBackend = "AUTO"
        internal var cachedPreset = "OPTION_A"
        internal var cachedSafeMode = false
        internal val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            when (key) {
                Constants.PREF_USER_BACKEND -> cachedBackend = prefs.getString(Constants.PREF_USER_BACKEND, "AUTO") ?: "AUTO"
                Constants.PREF_VISUALIZER_PRESET -> cachedPreset = prefs.getString(Constants.PREF_VISUALIZER_PRESET, "OPTION_A") ?: "OPTION_A"
                "safe_mode" -> cachedSafeMode = prefs.getBoolean("safe_mode", false)
            }
        }

        private fun updateCachedPreferences() {
            val prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
            cachedBackend = prefs.getString(Constants.PREF_USER_BACKEND, "AUTO") ?: "AUTO"
            cachedPreset = prefs.getString(Constants.PREF_VISUALIZER_PRESET, "OPTION_A") ?: "OPTION_A"
            cachedSafeMode = prefs.getBoolean("safe_mode", false)
        }
        
        internal var currentFft = ByteArray(0)
        internal var smoothedIntensity = 0f
        internal var smoothedBass = 0f
        internal var smoothedMelody = 0f
        
        // Default Google Colors + Accent Purple
        internal val defaultColors = intArrayOf(
            COLOR_ELECTRIC_PURPLE,       // 0: Electric Purple (Subconscious Turing Core)
            SATELLITE_COLORS[1],         // 1: Google Blue
            SATELLITE_COLORS[5],         // 2: Google Red
            SATELLITE_COLORS[2],         // 3: Google Yellow
            SATELLITE_COLORS[4]          // 4: Google Green
        )

        // Default neutral star glow matches Ethereal Off-White Cobalt (#8BB4F6) from the App Icon & HUD Sparkle
        internal val colorCobaltGlow = COLOR_COBALT_GLOW
        internal var isCustomPaletteActive = false
        internal var customPaletteWeight = 0f
        internal var targetPaletteWeight = 0f
        
        // Target and Current colors for smooth transitions
        internal var targetColors: IntArray = defaultColors.copyOf()
        internal var currentColors: IntArray = defaultColors.copyOf()
        
        // Parallax offsets
        internal var baselinePitch = 0f
        internal var baselineRoll = 0f
        internal var pitchOffset = 0f
        internal var rollOffset = 0f
        internal var isBaselineSet = false
        internal var launcherSwipeOffset = 0f
        internal var sensorManager: SensorManager? = null
        internal var rotationSensor: Sensor? = null
        internal val cachedRotationMatrix = FloatArray(9)
        
        // Animation loop & kinetic state
        internal var rotationAngle = 0f
        internal var animTime = 0f
        internal var tunnelPhase = 0f
        internal var trackZScroll = 0f
        internal var strobeFlash = 0f // Audio threshold strobe trigger (0f = silent, 1f = blinding beat strobe)
        internal val nodeMagnitudes = FloatArray(30) // Per-hexagon smoothed FFT activation energies
        internal var bugLane = 0 // -1: Left, 0: Center, 1: Right
        internal var bugTargetLane = 0
        internal var bugHopProgress = 1f
        internal var lastBeatHopTime = 0L
        internal var isVisible = false
        internal var frameSkipCounter = 0
        internal val frameCallback = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (isVisible) {
                    val backend = cachedBackend
                    val isInferencing = GemmaService.isInferencing

                    // Dynamic Substrate Throttling: If CPU inference is active on weak devices, cap wallpaper to 30fps
                    if (backend == "CPU" && isInferencing) {
                        frameSkipCounter++
                        if (frameSkipCounter % 2 != 0) {
                            try {
                                android.view.Choreographer.getInstance().postFrameCallback(this)
                            } catch (e: Exception) {}
                            return
                        }
                    }

                    // Kinetic clocks: very gentle idle speed, accelerating on live audio beats
                    animTime += 0.016f
                    val bassImpulse = (smoothedBass / 100f).coerceIn(0f, 1f)
                    tunnelPhase = (tunnelPhase + 0.0022f + (bassImpulse * 0.018f)) % 1.0f
                    trackZScroll = (trackZScroll + 0.008f + (bassImpulse * 0.028f)) % 1.0f

                    // Exponential strobe decay (sharp beat onset, sustained laser trail)
                    strobeFlash = (strobeFlash * 0.90f).coerceAtLeast(0f)

                    // Hexagon node FFT energy decay: quick snap on onset, smooth release so nodes don't get stuck blown up
                    for (i in nodeMagnitudes.indices) {
                        nodeMagnitudes[i] = (nodeMagnitudes[i] * 0.82f).coerceAtLeast(0f)
                    }

                    // Space Bug lane hopping physics (Option D)
                    if (bugHopProgress < 1f) {
                        bugHopProgress = (bugHopProgress + 0.06f).coerceAtMost(1f)
                        if (bugHopProgress >= 1f) {
                            bugLane = bugTargetLane
                        }
                    } else if (smoothedBass > 75f && System.currentTimeMillis() - lastBeatHopTime > 450L) {
                        lastBeatHopTime = System.currentTimeMillis()
                        val nextLane = when (bugLane) {
                            0 -> if (Math.random() > 0.5) 1 else -1
                            1 -> if (Math.random() > 0.6) 0 else -1
                            else -> if (Math.random() > 0.6) 0 else 1
                        }
                        bugTargetLane = nextLane
                        bugHopProgress = 0f
                    }

                    interpolateColors()
                    try {
                        drawFrame()
                    } catch (e: Exception) {
                        // Protect against OS surface invalidation or lockCanvas mode mismatch during backend flips
                    }
                    try {
                        android.view.Choreographer.getInstance().postFrameCallback(this)
                    } catch (e: Exception) {}
                }
            }
        }
        
        internal var isCharging = false
        internal val powerReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    android.content.Intent.ACTION_POWER_CONNECTED -> isCharging = true
                    android.content.Intent.ACTION_POWER_DISCONNECTED -> isCharging = false
                    android.content.Intent.ACTION_BATTERY_CHANGED -> {
                        val status = intent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
                        isCharging = (status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                                      status == android.os.BatteryManager.BATTERY_STATUS_FULL)
                    }
                }
            }
        }

        init {
            sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
            rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            
            logoPaint.color = Color.WHITE
            logoPaint.textSize = 320f
            logoPaint.textAlign = Paint.Align.CENTER
            logoPaint.typeface = Typeface.DEFAULT_BOLD
            logoPaint.clearShadowLayer()

            // Initialize charging status at creation
            try {
                val bIntent = this@AvatarWallpaperService.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
                val status = bIntent?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
                isCharging = (status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                              status == android.os.BatteryManager.BATTERY_STATUS_FULL)
            } catch (e: Exception) {}
        }

        override fun onCreate(surfaceHolder: SurfaceHolder?) {
            super.onCreate(surfaceHolder)
            SystemVisualizer.init(applicationContext)
            val prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
            prefs.registerOnSharedPreferenceChangeListener(prefsListener)
            updateCachedPreferences()

            val filter = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_POWER_CONNECTED)
                addAction(android.content.Intent.ACTION_POWER_DISCONNECTED)
                addAction(android.content.Intent.ACTION_BATTERY_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                this@AvatarWallpaperService.registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                this@AvatarWallpaperService.registerReceiver(powerReceiver, filter)
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.isVisible = visible
            if (visible) {
                updateCachedPreferences()
                SystemVisualizer.addListener(this)
                sensorManager?.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME)
                try {
                    android.view.Choreographer.getInstance().postFrameCallback(frameCallback)
                } catch (e: Exception) {}
            } else {
                SystemVisualizer.removeListener(this)
                sensorManager?.unregisterListener(this)
                try {
                    android.view.Choreographer.getInstance().removeFrameCallback(frameCallback)
                } catch (e: Exception) {}
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            this.isVisible = false
            try {
                android.view.Choreographer.getInstance().removeFrameCallback(frameCallback)
            } catch (e: Exception) {}
        }

        // Snare transient detector (mid-band 1.5kHz - 4.5kHz energy spike tracker)
        internal var rollingSnareEnergy = 15f
        internal var lastSnareTimestamp = 0L

        override fun onAudioData(waveform: ByteArray, fft: ByteArray, intensity: Float, bass: Float) {
            currentFft = fft
            val now = System.currentTimeMillis()

            // 1. CENTRE BOOMING: Dedicated Sub-Bass & Kick tracking
            // Controls the central mother geometry expansion, concentric bloom pulses, and breathing
            smoothedBass = smoothedBass * 0.70f + bass * 0.30f
            smoothedIntensity = smoothedIntensity * 0.70f + intensity * 0.30f

            if (fft.isNotEmpty() && fft.size >= 16) {
                val totalBins = (fft.size / 2) - 1

                // 2. LIGHT FLASHES: Snare & Drum Attack Transient Detector
                // In Android's Visualizer FFT, values in the byte array are signed 8-bit integers (-128..127) or unsigned (0..255).
                // Taking abs() ensures we measure raw amplitude regardless of byte signedness.
                // Snare drums and rimshots peak in the lower-mid / presence spectrum (bins 8..28).
                val snareBinStart = (totalBins * 0.08f).toInt().coerceIn(3, totalBins - 6)
                val snareBinEnd = (totalBins * 0.28f).toInt().coerceIn(snareBinStart + 2, totalBins - 1)
                var currentSnareEnergy = 0f
                var count = 0
                for (b in snareBinStart..snareBinEnd) {
                    val r = Math.abs(fft[b * 2].toInt()).toDouble()
                    val im = Math.abs(fft[b * 2 + 1].toInt()).toDouble()
                    currentSnareEnergy += Math.hypot(r, im).toFloat()
                    count++
                }
                val avgSnare = if (count > 0) currentSnareEnergy / count else 0f

                // Dynamic snare trigger:
                // Compares current hit against rolling energy baseline with 120ms debounce.
                // Also triggers on strong audio intensity beats so lasers never stay dead/dark!
                val snareThreshold = (rollingSnareEnergy * 1.25f).coerceAtLeast(6f)
                val isSnareHit = (avgSnare > snareThreshold && avgSnare > 8f && (now - lastSnareTimestamp > 120L))
                val isIntensitySpike = (intensity > 60f && bass > 60f && (now - lastSnareTimestamp > 180L))

                if (isSnareHit || isIntensitySpike) {
                    strobeFlash = 1f // Trigger theatrical stage spotlight / laser flash!
                    lastSnareTimestamp = now
                } else if (avgSnare > 12f) {
                    // Continuous subtle laser energy proportional to mid-band presence so it never stays 100% dead
                    strobeFlash = maxOf(strobeFlash, (avgSnare / 50f).coerceIn(0f, 0.45f))
                }
                rollingSnareEnergy = rollingSnareEnergy * 0.85f + avgSnare * 0.15f

                // 3. INDIVIDUAL HEXAGONS / NODES POPPING: Highs, Harmonics & Melody (NO Sub-Bass!)
                // Nodes are dedicated strictly to melody lines, synths, vocals, guitars, hi-hats, and cymbals.
                // We start above bass (bin 10+ / ~450Hz) and logarithmically cover up to 14kHz.
                val minMelodyBin = (totalBins * 0.06f).toInt().coerceAtLeast(8)
                val melodySpan = (totalBins - minMelodyBin).coerceAtLeast(1)

                for (n in nodeMagnitudes.indices) {
                    val frac = (n + 1).toFloat() / 30f
                    // Exponent 1.8 gives smooth musical octave distribution across chords, vocal formants, and crisp air
                    val binIndex = minMelodyBin + (Math.pow(frac.toDouble(), 1.8) * (melodySpan - 2)).toInt().coerceIn(0, melodySpan - 1)
                    
                    val real = Math.abs(fft[binIndex * 2].toInt()).toDouble()
                    val imag = Math.abs(fft[binIndex * 2 + 1].toInt()).toDouble()
                    val rawMag = Math.hypot(real, imag).toFloat()

                    // Equalization gain to boost high frequencies so delicate hi-hats/melodies pop as strongly as chords
                    val eqGain = 1.3f + (frac * 3.2f)
                    val normalizedMag = (rawMag * eqGain).coerceIn(0f, 100f)

                    // Fast attack for crisp individual note pops
                    if (normalizedMag > nodeMagnitudes[n]) {
                        nodeMagnitudes[n] = normalizedMag
                    }
                }

                // Melodic activity level (average of mid/high active notes)
                var melodySum = 0f
                for (n in 0 until 18) {
                    melodySum += nodeMagnitudes[n]
                }
                val instantMelody = melodySum / 18f
                smoothedMelody = smoothedMelody * 0.75f + instantMelody * 0.25f
            }
        }

        override fun onColorsChanged(colors: IntArray?) {
            targetPaletteWeight = if (colors != null) 1f else 0f
            targetColors = colors ?: defaultColors.copyOf()
        }

        override fun onOffsetsChanged(
            xOffset: Float,
            yOffset: Float,
            xOffsetStep: Float,
            yOffsetStep: Float,
            xPixelOffset: Int,
            yPixelOffset: Int
        ) {
            super.onOffsetsChanged(xOffset, yOffset, xOffsetStep, yOffsetStep, xPixelOffset, yPixelOffset)
            launcherSwipeOffset = (xOffset - 0.5f) * 2f
        }

        private fun interpolateColors() {
            // Smoothly lerp palette weight at 0.028f per frame (~2s buttery fade)
            customPaletteWeight += (targetPaletteWeight - customPaletteWeight) * 0.028f
            if (customPaletteWeight < 0.001f) customPaletteWeight = 0f
            if (customPaletteWeight > 0.999f) customPaletteWeight = 1f
            isCustomPaletteActive = (customPaletteWeight > 0.001f)

            val limit = minOf(currentColors.size, targetColors.size)
            for (i in 0 until limit) {
                currentColors[i] = ColorUtils.blendARGB(currentColors[i], targetColors[i], 0.028f)
            }
        }

        internal fun resolveColor(defaultColor: Int, customColor: Int): Int {
            return if (customPaletteWeight <= 0.001f) {
                defaultColor
            } else if (customPaletteWeight >= 0.999f) {
                customColor
            } else {
                ColorUtils.blendARGB(defaultColor, customColor, customPaletteWeight)
            }
        }

        private fun drawFrame() {
            val holder = surfaceHolder
            var canvas: Canvas? = null
            try {
                val backend = cachedBackend
                val isSafeMode = cachedSafeMode

                // Substrate Guardrail Inversion:
                // 1. GPU/NPU/AUTO backend -> software CPU canvas (lockCanvas) to preserve 100% GPU VRAM & ALUs for LiteRT-LM.
                // 2. CPU backend or Safe Mode (weak devices) -> hardware GPU canvas (lockHardwareCanvas) to offload
                //    geometry rendering to GPU, freeing CPU cores for INT4 matrix multiplication.
                canvas = if ((backend == "CPU" || isSafeMode) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        holder.lockHardwareCanvas()
                    } catch (e: Exception) {
                        holder.lockCanvas()
                    }
                } else {
                    holder.lockCanvas()
                }

                if (canvas != null) {
                    val width = canvas.width.toFloat()
                    val height = canvas.height.toFloat()
                    
                    // Charging pulsation & breathing aura (GHOST companion state animation)
                    val chargingPulse = if (isCharging) (sin(animTime * 2.5f) * 0.5f + 0.5f) else 0f
                    // Small base so rings start tight to center and explode outward on beats / breathe on charging
                    val dynamicBaseRadius = min(width, height) * (0.08f + if (isCharging) 0.007f * chargingPulse else 0f)
                    
                    val density = resources.displayMetrics.density
                    val isLandscape = width > height
                    val overlayCenterOffsetY = (if (isLandscape) 38f else 0f) * density

                    // Baseline geometric center coordinates: locked to true screen midline & InputOverlay
                    val baseCx = width / 2f
                    val baseCy = height / 2f - overlayCenterOffsetY

                    interpolateColors()

                    // Dynamic Album Art, Cloud AI App Icon & Central Glyph Transitions
                    val isMedia = SystemVisualizer.isMediaPlaying && SystemVisualizer.activeAlbumArt != null
                    val hasAgentIcon = !isMedia && SystemVisualizer.activeAgentIcon != null
                    val hasApertureArt = isMedia || hasAgentIcon
                    val activeGlyph = SystemVisualizer.activeAgentGlyph
                    val isAgentSpeaking = (activeGlyph != "✧" && !isMedia) || (isCustomPaletteActive && !isMedia)

                    val targetGlyphAlpha = when {
                        hasApertureArt && cachedPreset != "OPTION_A" -> 0f   // In B, C, D: album art / app icon takes over central jewel chamber
                        isAgentSpeaking -> 255f
                        else -> 255f    // Solid default glyph (In Option A: star remains visible at 255 as aperture frame!)
                    }

                    val targetAlbumArtAlpha = when {
                        !hasApertureArt -> 0f
                        isMedia && isAgentSpeaking -> 50f  // Dimmed music art while agent speaks
                        else -> 235f                       // Crisp persona mask (music album art or cloud AI app icon)
                    }

                    glyphAlpha += (targetGlyphAlpha - glyphAlpha) * 0.08f
                    albumArtAlpha += (targetAlbumArtAlpha - albumArtAlpha) * 0.08f

                    val hasAudio = isMedia || smoothedIntensity > 3f || smoothedBass > 3f
                    val targetRingsAlpha = when {
                        hasAudio -> 1f
                        isCharging -> 0.35f + 0.35f * chargingPulse
                        else -> 0f
                    }
                    ringsAlpha += (targetRingsAlpha - ringsAlpha) * 0.08f

                    canvas.drawColor(COLOR_BACKGROUND)

                    // Draw soft pulsating electric charging aura around avatar core matching preset geometry
                    if (isCharging) {
                        val chargeAlpha = (28 + (42 * chargingPulse).toInt()).coerceIn(0, 255)
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = 2.4f * density
                        paint.color = ColorUtils.setAlphaComponent(COLOR_CYAN_ACCENT, chargeAlpha)
                        val r1 = dynamicBaseRadius * (1.65f + 0.35f * chargingPulse)
                        val r2 = dynamicBaseRadius * (2.2f + 0.45f * chargingPulse)
                        when (cachedPreset) {
                            "OPTION_B" -> {
                                drawHexagon(canvas, baseCx, baseCy, r1, paint)
                                paint.strokeWidth = 1.2f * density
                                paint.color = ColorUtils.setAlphaComponent(COLOR_COBALT_GLOW, (chargeAlpha * 0.65f).toInt())
                                drawHexagon(canvas, baseCx, baseCy, r2, paint)
                            }
                            "OPTION_C" -> {
                                drawEquilateralTriangle(canvas, baseCx, baseCy, r1, 0f, paint)
                                paint.strokeWidth = 1.2f * density
                                paint.color = ColorUtils.setAlphaComponent(COLOR_COBALT_GLOW, (chargeAlpha * 0.65f).toInt())
                                drawEquilateralTriangle(canvas, baseCx, baseCy, r2, 0f, paint)
                            }
                            else -> {
                                canvas.drawCircle(baseCx, baseCy, r1, paint)
                                paint.strokeWidth = 1.2f * density
                                paint.color = ColorUtils.setAlphaComponent(COLOR_COBALT_GLOW, (chargeAlpha * 0.65f).toInt())
                                canvas.drawCircle(baseCx, baseCy, r2, paint)
                            }
                        }
                    }
                    
                    rotationAngle += 0.2f + (smoothedBass / 100f)
                    
                    val isNoisy = smoothedBass > 100f || smoothedIntensity > 80f
                    
                    val preset = cachedPreset
                    
                    when (preset) {
                        "OPTION_B" -> {
                            drawOptionBHexLattice(canvas, baseCx, baseCy, dynamicBaseRadius, width, height)
                        }
                        "OPTION_C" -> {
                            drawOptionCDeltaTunnel(canvas, baseCx, baseCy, dynamicBaseRadius)
                        }
                        "OPTION_D" -> {
                            drawOptionDCubeLattice(canvas, baseCx, baseCy, dynamicBaseRadius, width, height)
                        }
                        else -> {
                            drawOptionAOrbitalStar(canvas, baseCx, baseCy, dynamicBaseRadius, width, height, isNoisy)
                        }
                    }
                }
            } finally {
                if (canvas != null) {
                    holder.unlockCanvasAndPost(canvas)
                }
            }
        }

        override fun onSensorChanged(event: SensorEvent?) {
            if (event?.sensor?.type == Sensor.TYPE_ROTATION_VECTOR) {
                SensorManager.getRotationMatrixFromVector(cachedRotationMatrix, event.values)

                // Read tilt directly from the rotation matrix instead of getOrientation().
                // R[7] = -sin(pitch_euler), R[6] = -sin(roll)*cos(pitch)
                // Both are naturally bounded to [-1, 1] with zero discontinuities or
                // gimbal lock, so no Euler angle wrap-around can fling the canvas off-screen.
                val tiltX = -cachedRotationMatrix[6]  // left-right tilt
                val tiltY = -cachedRotationMatrix[7]  // forward-back tilt

                if (!isBaselineSet) {
                    baselinePitch = tiltY
                    baselineRoll  = tiltX
                    isBaselineSet = true
                    return
                }

                // Slow leaky integrator: anchors baseline to how the phone is usually held
                baselinePitch = baselinePitch * 0.99f + tiltY * 0.01f
                baselineRoll  = baselineRoll  * 0.99f + tiltX * 0.01f

                // Clamp raw delta so a sudden orientation change can't spike the canvas,
                // then smooth the final offset to kill any remaining jitter
                val rawPitch = (tiltY - baselinePitch).coerceIn(-0.25f, 0.25f)
                val rawRoll  = (tiltX - baselineRoll ).coerceIn(-0.25f, 0.25f)
                pitchOffset = pitchOffset * 0.8f + rawPitch * 0.2f
                rollOffset  = rollOffset  * 0.8f + rawRoll  * 0.2f
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        
        override fun onDestroy() {
            super.onDestroy()
            val prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
            prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
            SystemVisualizer.removeListener(this)
            sensorManager?.unregisterListener(this)
            try {
                android.view.Choreographer.getInstance().removeFrameCallback(frameCallback)
            } catch (e: Exception) {}
            try {
                this@AvatarWallpaperService.unregisterReceiver(powerReceiver)
            } catch (e: Exception) {}
        }
    }
}

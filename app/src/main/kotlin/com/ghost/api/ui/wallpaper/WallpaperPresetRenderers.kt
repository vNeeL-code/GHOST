package com.ghost.api.ui

import android.graphics.*
import androidx.core.graphics.ColorUtils
import com.ghost.api.audio.SystemVisualizer
import com.ghost.api.ui.AvatarWallpaperService.Companion.BLOOM_ALPHAS_OPTION_A
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_BACKGROUND
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_COBALT_GLOW
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_CYAN_ACCENT
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_ELECTRIC_PURPLE
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_GOLD_RIM
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_INDIGO
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_ORBIT_HALO
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_PALE_SLATE
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_SINGULARITY
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_SOFT_BLUE
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_STAR_CORE
import com.ghost.api.ui.AvatarWallpaperService.Companion.COLOR_VOID
import com.ghost.api.ui.AvatarWallpaperService.Companion.CUBE_BLOOM_ALPHAS
import com.ghost.api.ui.AvatarWallpaperService.Companion.CUBE_BLOOM_BASS_MULTS
import com.ghost.api.ui.AvatarWallpaperService.Companion.CUBE_BLOOM_CORE_MULTS
import com.ghost.api.ui.AvatarWallpaperService.Companion.CUBE_BLOOM_WIDTHS
import com.ghost.api.ui.AvatarWallpaperService.Companion.HEX_BLOOM_ALPHAS
import com.ghost.api.ui.AvatarWallpaperService.Companion.HEX_BLOOM_BASS_MULTS
import com.ghost.api.ui.AvatarWallpaperService.Companion.HEX_BLOOM_CORE_MULTS
import com.ghost.api.ui.AvatarWallpaperService.Companion.HEX_BLOOM_WIDTHS
import com.ghost.api.ui.AvatarWallpaperService.Companion.HEX_HALO_ALPHAS
import com.ghost.api.ui.AvatarWallpaperService.Companion.HEX_HALO_BASS_MULTS
import com.ghost.api.ui.AvatarWallpaperService.Companion.HEX_HALO_RADII_MULTS
import com.ghost.api.ui.AvatarWallpaperService.Companion.HEX_HALO_WIDTHS
import com.ghost.api.ui.AvatarWallpaperService.Companion.PARALLAX_MAX
import com.ghost.api.ui.AvatarWallpaperService.Companion.SATELLITE_COLORS
import com.ghost.api.ui.AvatarWallpaperService.Companion.SUN_BLOOM_ALPHAS
import com.ghost.api.ui.AvatarWallpaperService.Companion.SUN_BLOOM_COLORS
import com.ghost.api.ui.AvatarWallpaperService.Companion.SUN_BLOOM_MULTIPLIERS
import com.ghost.api.ui.AvatarWallpaperService.Companion.TRI_BLOOM_ALPHAS
import com.ghost.api.ui.AvatarWallpaperService.Companion.TRI_BLOOM_FOCAL_MULTS
import com.ghost.api.ui.AvatarWallpaperService.Companion.TRI_BLOOM_MELODY_MULTS
import com.ghost.api.ui.AvatarWallpaperService.Companion.TRI_BLOOM_WIDTHS
import kotlin.math.*

internal fun AvatarWallpaperService.AvatarEngine.drawOptionAOrbitalStar(canvas: Canvas, baseCx: Float, baseCy: Float, dynamicBaseRadius: Float, width: Float, height: Float, isNoisy: Boolean) {
    val bassBoost = smoothedBass * 3.2f // Booming expansion on audio beats!
    val idleBreath = sin(rotationAngle * 0.4f) * 25f
    val corridorColor = resolveColor(COLOR_CYAN_ACCENT, currentColors[0])

    val tiltX = rollOffset * PARALLAX_MAX
    val tiltY = pitchOffset * PARALLAX_MAX

    // ─────────────────────────────────────────────────────────────────
    // 1. Giant Monolithic Star Backdrop (0.08x Stereoscopic Depth)
    // Barely visible architectural wireframe & translucent facet backdrop
    // Anchors Option A with deep cybernetic scale on par with Option C
    // ─────────────────────────────────────────────────────────────────
    val corrCx = baseCx + tiltX * 0.08f
    val corrCy = baseCy + tiltY * 0.08f

    val maxDim = maxOf(width, height)
    val backdropMults = floatArrayOf(0.85f, 0.52f, 0.32f)
    val backdropFillAlphas = intArrayOf(4, 7, 10)
    val backdropStrokeAlphas = intArrayOf(12, 18, 26)

    for (b in 0 until 3) {
        val mult = backdropMults[b]
        val bRadius = (maxDim * mult) + (smoothedBass * 0.35f) + (strobeFlash * 35f)
        val strokeColor = resolveColor(
            if (b % 2 == 0) COLOR_CYAN_ACCENT else COLOR_COBALT_GLOW,
            currentColors[b % currentColors.size]
        )
        val fillColor = if (b == 0) Color.parseColor("#F1F5F9") else strokeColor

        buildSacredStarPath(
            path = cachedBackdropStarPath,
            cx = corrCx,
            cy = corrCy,
            outerRadius = bRadius,
            waistFactor = 0.36f
        )

        // Translucent facet fill
        paint.style = Paint.Style.FILL
        paint.color = fillColor
        val fillAlpha = (backdropFillAlphas[b] + (smoothedBass * 0.15f).toInt() + (strobeFlash * 40f).toInt()).coerceIn(3, 90)
        paint.alpha = fillAlpha
        canvas.drawPath(cachedBackdropStarPath, paint)

        // Wireframe stroke
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f + (strobeFlash * 1.6f) + (b * 0.2f)
        paint.color = if (strobeFlash > 0.05f && b == 0) Color.WHITE else strokeColor
        val strokeAlpha = (backdropStrokeAlphas[b] + (smoothedBass * 0.25f).toInt() + (strobeFlash * 65f).toInt()).coerceIn(8, 160)
        paint.alpha = strokeAlpha
        canvas.drawPath(cachedBackdropStarPath, paint)
    }


    val starCx = baseCx + tiltX * 0.96f
    val starCy = baseCy + tiltY * 0.96f

    // 2. Harmonic Oscilloscope Flower / Iris centered inside the star aperture
    // When idle, rings contract behind star and hide completely into pure OLED black
    if (ringsAlpha > 0.01f) {
        canvas.save()
        canvas.translate(starCx, starCy)
        canvas.rotate(rotationAngle)
        
        // Faint celestial resonance ring (contracts and expands with flower rings)
        val ringSpread = 0.30f + (0.70f * ringsAlpha)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f
        paint.color = resolveColor(COLOR_CYAN_ACCENT, currentColors[1 % currentColors.size])
        paint.alpha = (25 * ringsAlpha).toInt().coerceIn(0, 255)
        canvas.drawCircle(0f, 0f, (dynamicBaseRadius * 2.8f + (sin(rotationAngle * 0.3f) * 12f)) * ringSpread, paint)

        if (isNoisy) {
            drawIris(canvas, dynamicBaseRadius, ringsAlpha)
        } else {
            drawOscilloscopeFlower(canvas, dynamicBaseRadius, ringsAlpha)
        }
        
        canvas.restore()
    }

    val baseStarRadius = minOf(width, height) * 0.472f
    val coreRadius = baseStarRadius + (smoothedBass * 0.25f)
    val activeGlyph = SystemVisualizer.activeAgentGlyph
    val currentGlyphAlpha = glyphAlpha.toInt().coerceIn(0, 255)
    val currentAlbumAlpha = albumArtAlpha.toInt().coerceIn(0, 255)
    val apertureRadius = (dynamicBaseRadius * 1.35f + (smoothedBass * 0.25f)).coerceIn(80f, 160f)

    // Inner star cutout dimensions: hugs the circular aperture at the waists,
    // flares outward into the 4 prongs to create the iconic hollow Gemma ✧ geometry
    val innerWaistRadius = apertureRadius * 1.02f
    val coreInnerTip = coreRadius * 0.54f

    // Album Art Persona Mask for Option A (Ouija Board stationary under star aperture)
    if (currentAlbumAlpha > 5) {
        cachedAperturePath.reset()
        val apX = starCx
        val apY = starCy
        cachedAperturePath.addCircle(apX, apY, apertureRadius, Path.Direction.CW)
        val boardRadiusA = apertureRadius * 1.15f
        drawStationaryAlbumArtThroughAperture(
            canvas = canvas,
            aperturePath = cachedAperturePath,
            apertureLocalCx = apX,
            apertureLocalCy = apY,
            apertureGlobalCx = apX,
            apertureGlobalCy = apY,
            boardGlobalCx = baseCx,
            boardGlobalCy = baseCy,
            alpha = currentAlbumAlpha,
            localRotationDegrees = 0f,
            customBoardRadius = boardRadiusA
        )

        // Cybernetic aperture rim
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f
        paint.color = resolveColor(COLOR_CYAN_ACCENT, currentColors[0])
        paint.alpha = (currentAlbumAlpha * 0.7f).toInt().coerceIn(0, 255)
        canvas.drawCircle(apX, apY, apertureRadius, paint)
    }

    // 3. Multi-pass bloom glow:
    // Big volumetric bloom layers expanding far out into space
    if (currentGlyphAlpha > 5) {
        logoPaint.clearShadowLayer()
        logoPaint.style = Paint.Style.FILL
        for (i in 0 until 4) {
            val bloomRadius = when (i) {
                0 -> coreRadius + 440f + (bassBoost * 0.7f) + idleBreath         // 0: Outermost Corona
                1 -> coreRadius + 290f + (bassBoost * 0.5f) + (idleBreath * 0.6f) // 1: Mid-Outer Halo
                2 -> coreRadius + 160f + (bassBoost * 0.35f)                     // 2: Mid-Inner Aura
                else -> coreRadius + 50f + (bassBoost * 0.2f)                    // 3: Inner Halo
            }
            val bloomInnerTip = when (i) {
                0 -> coreInnerTip + 120f
                1 -> coreInnerTip + 70f
                2 -> coreInnerTip + 30f
                else -> coreInnerTip
            }
            val swatchIndex = when (i) {
                3 -> 1 % currentColors.size // Vibrant
                2 -> 0 % currentColors.size // Dominant
                1 -> 2 % currentColors.size // Muted
                else -> 3 % currentColors.size // Dark Vibrant
            }
            val rawColor = resolveColor(COLOR_COBALT_GLOW, currentColors[swatchIndex])
            val layerColor = ensureVisibleBloomColor(rawColor, COLOR_COBALT_GLOW)

            logoPaint.color = layerColor
            logoPaint.alpha = (BLOOM_ALPHAS_OPTION_A[i] * (currentGlyphAlpha / 255f)).toInt().coerceIn(0, 255)
            buildSacredStarPath(
                path = cachedStarPath,
                cx = starCx,
                cy = starCy,
                outerRadius = bloomRadius,
                waistFactor = 0.36f,
                innerTipRadius = bloomInnerTip,
                innerWaistRadius = innerWaistRadius
            )
            canvas.drawPath(cachedStarPath, logoPaint)
        }

        // 4. Crisp Core star (pure solid white sparkle)
        logoPaint.style = Paint.Style.FILL
        logoPaint.color = COLOR_STAR_CORE
        logoPaint.alpha = currentGlyphAlpha
        buildSacredStarPath(
            path = cachedStarPath,
            cx = starCx,
            cy = starCy,
            outerRadius = coreRadius,
            waistFactor = 0.36f,
            innerTipRadius = coreInnerTip,
            innerWaistRadius = innerWaistRadius
        )
        canvas.drawPath(cachedStarPath, logoPaint)

        // 5. Agent Persona Emoji: Slapped directly on top of the sparkle core, sized to match avatar aperture
        // STRICT ALBUM ART PROTECTION: Never render emoji on top of album artwork!
        if (activeGlyph.isNotBlank() && activeGlyph != "✧" && currentAlbumAlpha <= 5 && !SystemVisualizer.isMediaPlaying) {
            val emojiSize = apertureRadius * 1.6f
            logoPaint.style = Paint.Style.FILL
            logoPaint.color = Color.WHITE
            logoPaint.alpha = currentGlyphAlpha
            logoPaint.textSize = emojiSize
            logoPaint.textAlign = Paint.Align.LEFT
            try {
                logoPaint.getTextBounds(activeGlyph, 0, activeGlyph.length, cachedGlyphBounds)
                canvas.drawText(activeGlyph, starCx - cachedGlyphBounds.exactCenterX(), starCy - cachedGlyphBounds.exactCenterY(), logoPaint)
            } finally {
                logoPaint.textAlign = Paint.Align.CENTER
            }
        }
    }
}

/**
 * Option B: Hex Lattice & Stage Lighting (Hexagonal Sacred Geometry)
 * Architectural Roles:
 * 1. Multi-Layer Stereoscopic Parallax Separation:
 *    - Deep Background Corridor (0.08x): Perspective hallway guide rails, corridor facets, and
 *      concentric wireframe hallway halos all locked to (corrCx, corrCy). Ultra-slow, deep, steady!
 *    - Floating Foreground Avatar (1.20x): Obsidian mother hexagon chamber, radiant bloom auras,
 *      and 6-arm logarithmic sacred geometry flower all locked to (avatarCx, avatarCy).
 *      Sweeps over the deep hallway with dramatic 3D stereoscopic depth!
 *    - Central ✧ Sparkle (1.22x): Jewel depth with subtle float, fully contained inside the chamber.
 * 2. Cohesive Sacred Geometry Lattice (No Bloated Individual Pops):
 *    - Arms and nodes expand and scale as a unified, harmonious flower.
 *    - Discrete musical notes add a subtle, elegant accent (+2px to +5px), retaining rich stolen palette colors
 *      without ever ballooning into giant, clunky white shapes!
 * 3. Hallway Illumination:
 *    - Restrained physical spread for corridor halos.
 *    - Reactive lighting intensity: alphas, stroke sheen, and strobe flashes pulse with audio.
 */
internal fun AvatarWallpaperService.AvatarEngine.drawOptionBHexLattice(canvas: Canvas, baseCx: Float, baseCy: Float, baseRadius: Float, width: Float, height: Float) {
    val bassKick = (smoothedBass * 1.5f).coerceAtLeast(0f)
    
    // 1. REFINED REACTOR CORE SCALING (True to original blue proportions)
    val coreRadius = (baseRadius * 1.25f + bassKick * 0.50f).coerceIn(95f, 220f)

    // 2. GENTLE HALLWAY SPREAD (Corridor wireframes remain architecturally stable)
    val hallwayGentleSpread = (bassKick * 0.20f + strobeFlash * 12f).coerceIn(0f, 40f)

    // Multi-Layer Stereoscopic Parallax Offsets
    val tiltX = rollOffset * PARALLAX_MAX
    val tiltY = pitchOffset * PARALLAX_MAX

    // ==========================================
    // LAYER 1: DEEP BACKGROUND CORRIDOR (0.08x)
    // Ultra-slow deep vanishing point anchor
    // ==========================================
    val corrCx = baseCx + tiltX * 0.08f
    val corrCy = baseCy + tiltY * 0.08f

    val ambientIllumination = (smoothedIntensity * 0.40f).coerceIn(0f, 60f)
    val hallwayFlashAlpha = maxOf((strobeFlash * 255f), ambientIllumination).toInt().coerceIn(0, 255)

    val nearR = coreRadius * 1.05f
    val farR = maxOf(width, height) * 0.88f
    val wallColor = resolveColor(COLOR_CYAN_ACCENT, currentColors[0])

    if (hallwayFlashAlpha > 0) {
        canvas.save()
        canvas.translate(corrCx, corrCy)
        paint.clearShadowLayer()

        for (v in 0 until 6) {
            val a1 = (v * Math.PI / 3.0).toFloat()
            val a2 = ((v + 1) * Math.PI / 3.0).toFloat()

            val n1x = nearR * cos(a1)
            val n1y = nearR * sin(a1)
            val n2x = nearR * cos(a2)
            val n2y = nearR * sin(a2)

            val f1x = farR * cos(a1)
            val f1y = farR * sin(a1)
            val f2x = farR * cos(a2)
            val f2y = farR * sin(a2)

            // Perspective wall quad/trapezoid - Zero-GC
            cachedWallPath.reset()
            cachedWallPath.moveTo(n1x, n1y)
            cachedWallPath.lineTo(f1x, f1y)
            cachedWallPath.lineTo(f2x, f2y)
            cachedWallPath.lineTo(n2x, n2y)
            cachedWallPath.close()

            // Alternating subtle wall facet shading
            val facetFactor = if (v % 2 == 0) 1.0f else 0.65f
            paint.style = Paint.Style.FILL
            paint.color = wallColor
            paint.alpha = (hallwayFlashAlpha * 0.22f * facetFactor).toInt().coerceIn(0, 75)
            canvas.drawPath(cachedWallPath, paint)

            // Crisp architectural perspective corner guide lines
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f + (strobeFlash * 2.5f)
            paint.color = wallColor
            paint.alpha = (hallwayFlashAlpha * 0.90f).toInt().coerceIn(0, 240)
            canvas.drawLine(n1x, n1y, f1x, f1y, paint)
        }

        // Distant static outer corridor boundary ring
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.color = wallColor
        paint.alpha = (hallwayFlashAlpha * 0.65f).toInt().coerceIn(0, 180)
        drawHexagon(canvas, 0f, 0f, farR * 0.75f, paint)

        canvas.restore()
    }

    paint.clearShadowLayer()

    // Concentric Vertex-Aligned Hexagonal Halos (Hallway Corridor Rings)
    // Centered on the background corridor vanishing point (corrCx, corrCy) with subtle progressive depth (0.08x - 0.16x)
    // Mults (1.8f, 2.8f, 4.2f, 6.0f) give grand architectural corridor reach across the screen
    paint.style = Paint.Style.STROKE
    for (h in 0 until 4) {
        val haloDepth = 0.08f + (h * 0.025f)
        val haloCx = baseCx + tiltX * haloDepth
        val haloCy = baseCy + tiltY * haloDepth

        val radius = coreRadius * HEX_HALO_RADII_MULTS[h] + hallwayGentleSpread * (0.35f + h * 0.25f)
        paint.strokeWidth = HEX_HALO_WIDTHS[h] + (strobeFlash * 3.0f) + (smoothedIntensity * 0.035f)
        paint.color = resolveColor(COLOR_CYAN_ACCENT, currentColors[h % currentColors.size])
        val surgeAlpha = (HEX_HALO_ALPHAS[h] + (strobeFlash * 120f).toInt() + (smoothedIntensity * 0.60f).toInt()).coerceIn(0, 255)
        paint.alpha = surgeAlpha
        drawHexagon(canvas, haloCx, haloCy, radius, paint)
    }

    // High-energy strobe halo on prominent outer hex during beat flash
    if (strobeFlash > 0.08f) {
        val strobeCx = baseCx + tiltX * 0.12f
        val strobeCy = baseCy + tiltY * 0.12f
        paint.strokeWidth = 4.5f + (strobeFlash * 3.5f)
        paint.color = wallColor
        paint.alpha = (strobeFlash * 255f).toInt().coerceIn(0, 255)
        drawHexagon(canvas, strobeCx, strobeCy, coreRadius * 2.8f + hallwayGentleSpread * 0.6f, paint)
    }

    // ==========================================
    // LAYER 2: FLOATING FOREGROUND AVATAR (1.20x)
    // Strong 3D float over the deep background!
    // ==========================================
    val avatarCx = baseCx + tiltX * 1.20f
    val avatarCy = baseCy + tiltY * 1.20f

    // 1. Stepped Concentric Blooming Hexagons behind Mother Hexagon
    val chargingHexBloom = if (isCharging) (sin(animTime * 2.5f) * 0.5f + 0.5f) * 14f else 0f
    for (hb in 0 until 4) {
        val radius = coreRadius * HEX_BLOOM_CORE_MULTS[hb] + (hallwayGentleSpread * (0.20f + hb * 0.12f)) + (chargingHexBloom * (hb + 1) * 0.5f)
        val swatchIndex = when (hb) {
            3 -> 1 % currentColors.size
            2 -> 0 % currentColors.size
            1 -> 2 % currentColors.size
            else -> 3 % currentColors.size
        }
        val rawColor = resolveColor(COLOR_COBALT_GLOW, currentColors[swatchIndex])
        val hexGlowColor = ensureVisibleBloomColor(rawColor, COLOR_COBALT_GLOW)

        // Translucent aura fill
        paint.style = Paint.Style.FILL
        paint.color = hexGlowColor
        val fillAlphaMult = 0.35f + (smoothedIntensity / 140f) + (strobeFlash * 0.30f) + (if (isCharging) 0.18f * (chargingHexBloom / 14f) else 0f)
        paint.alpha = (HEX_BLOOM_ALPHAS[hb] * fillAlphaMult).toInt().coerceIn(15, 140)
        drawHexagon(canvas, avatarCx, avatarCy, radius, paint)

        // Neon contour
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = HEX_BLOOM_WIDTHS[hb] + (strobeFlash * 2.0f) + (smoothedIntensity * 0.02f)
        paint.color = hexGlowColor
        val strokeAlpha = (HEX_BLOOM_ALPHAS[hb] + (strobeFlash * 70f).toInt() + (smoothedIntensity * 0.45f).toInt()).coerceIn(0, 255)
        paint.alpha = strokeAlpha
        drawHexagon(canvas, avatarCx, avatarCy, radius, paint)
    }

    // 2. Rotating Sacred Geometry Core & Flower Lattice
    canvas.save()
    canvas.translate(avatarCx, avatarCy)
    canvas.rotate(rotationAngle * 0.35f)

    // 2A. Mother Hexagon (Hollow Obsidian Cyber Chamber)
    val currentAlbumAlpha = albumArtAlpha.toInt().coerceIn(0, 255)
    val currentGlyphAlpha = glyphAlpha.toInt().coerceIn(0, 255)
    val activeGlyph = SystemVisualizer.activeAgentGlyph

    paint.style = Paint.Style.FILL
    paint.color = COLOR_VOID
    paint.alpha = 245
    drawHexagon(canvas, 0f, 0f, coreRadius, paint)

    if (currentAlbumAlpha > 5) {
        val boardRadiusB = coreRadius * 1.15f
        drawStationaryAlbumArtThroughAperture(
            canvas = canvas,
            aperturePath = cachedHexPath,
            apertureLocalCx = 0f,
            apertureLocalCy = 0f,
            apertureGlobalCx = avatarCx,
            apertureGlobalCy = avatarCy,
            boardGlobalCx = baseCx,
            boardGlobalCy = baseCy,
            alpha = currentAlbumAlpha,
            localRotationDegrees = rotationAngle * 0.35f,
            customBoardRadius = boardRadiusB
        )
    }

    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 4f
    paint.color = COLOR_STAR_CORE
    paint.alpha = 255
    drawHexagon(canvas, 0f, 0f, coreRadius, paint)

    paint.strokeWidth = 2.5f
    paint.color = resolveColor(COLOR_CYAN_ACCENT, currentColors[0])
    paint.alpha = 200
    drawHexagon(canvas, 0f, 0f, coreRadius * 0.82f, paint)

    // 2B. Six Logarithmic Spiral Hex Arms
    // Decoupled Architecture:
    // 1. Macroscopic Spread: Arms open wide on music energy, creating 70-90px buffer between dots.
    // 2. Base Idle Sizing: Calibrated weight (~13px to ~19px radius) - matching original blue reference.
    // 3. Individual Node Reactivity: When a frequency fires and there is room, that node dynamically
    //    flashes bright white and expands (+0..14px) without colliding with its neighbors!
    val numArms = 6
    val hexesPerArm = 5
    val spiralTwist = 0.22f

    // Dynamic high-energy lattice spread: bass kicks + volume intensity + melodic harmonics
    val latticeSpread = (bassKick * 1.5f + smoothedIntensity * 1.0f + smoothedMelody * 0.8f).coerceIn(0f, 300f)

    for (arm in 0 until numArms) {
        val baseAngle = (arm * Math.PI * 2.0 / numArms).toFloat()

        for (step in 1..hexesPerArm) {
            val progress = step.toFloat() / hexesPerArm.toFloat()

            val nodeIndex = ((step - 1) * numArms + arm).coerceIn(0, nodeMagnitudes.size - 1)
            val nodeMag = nodeMagnitudes[nodeIndex]

            val innerDampener = if (step == 1) 0.65f else 1.0f

            // 1. MACROSCOPIC ARM SPREAD (Buffer creation)
            // Spreads out 38px in idle to 80px+ on beats, providing open room for individual pops
            val stepSpread = step * (38f + latticeSpread * 0.28f)
            val distance = (coreRadius * 1.30f) + stepSpread
            val angle = baseAngle + (step * spiralTwist) + (smoothedIntensity * 0.003f)

            val hx = (cos(angle) * distance).toFloat()
            val hy = (sin(angle) * distance).toFloat()

            // 2. BASE IDLE SIZING (Calibrated baseline thickness: ~19px inner down to ~13px outer)
            val baseHexSize = coreRadius * 0.18f * (1.08f - progress * 0.42f)

            // 3. INDIVIDUAL NODE EXPANSION (Fires into the open space!)
            val cohesiveBreath = 1.0f + (latticeSpread / 250f) * 0.18f
            val individualPop = (nodeMag * 0.22f * innerDampener).coerceIn(0f, 14f)
            val hexSize = baseHexSize * cohesiveBreath + individualPop

            val colorIdx = (arm + step) % currentColors.size
            val defaultArm = when (step) {
                1 -> COLOR_PALE_SLATE
                2 -> COLOR_SOFT_BLUE
                3 -> COLOR_CYAN_ACCENT
                4 -> COLOR_INDIGO
                else -> COLOR_ELECTRIC_PURPLE
            }
            val baseArmColor = resolveColor(defaultArm, currentColors[colorIdx])

            // 4. INDIVIDUAL WHITE FLASH (Crisp electric onset on frequency spikes)
            val whiteFlashRatio = if (nodeMag > 16f) {
                ((nodeMag - 16f) / 38f).coerceIn(0f, 0.95f)
            } else {
                0f
            }
            val armColor = if (whiteFlashRatio > 0f) {
                ColorUtils.blendARGB(baseArmColor, Color.WHITE, whiteFlashRatio)
            } else {
                baseArmColor
            }

            val baseAlpha = ((1f - progress * 0.30f) * 205).toInt()
            val nodeAlpha = (baseAlpha + (nodeMag * 0.8f).toInt()).coerceIn(50, 255)

            // Translucent fill
            paint.style = Paint.Style.FILL
            paint.color = armColor
            paint.alpha = nodeAlpha
            drawHexagon(canvas, hx, hy, hexSize, paint)

            // Crisp contour: flashes pure white border on high frequency notes
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.8f + (nodeMag * 0.025f)
            paint.color = if (whiteFlashRatio > 0.20f) Color.WHITE else armColor
            paint.alpha = (nodeAlpha + 25).coerceIn(60, 255)
            drawHexagon(canvas, hx, hy, hexSize, paint)
        }
    }

    canvas.restore() // Restores unrotated frame

    // 3. Model Unicode Glyph Centered, Crisp White & Contained
    val glyphCx = baseCx + tiltX * 1.22f
    val glyphCy = baseCy + tiltY * 1.22f

    if (currentGlyphAlpha > 5 && currentAlbumAlpha <= 5 && !SystemVisualizer.isMediaPlaying) {
        logoPaint.clearShadowLayer()
        logoPaint.style = Paint.Style.FILL
        logoPaint.color = Color.WHITE
        logoPaint.alpha = currentGlyphAlpha
        logoPaint.textSize = coreRadius * 1.35f
        val off = (logoPaint.descent() + logoPaint.ascent()) / 2f
        canvas.drawText(activeGlyph, glyphCx, glyphCy - off, logoPaint)
    }
}

/**
 * Option C: Delta Tunnel & Prisms (Prismatic Delta Geometry)
 * Audio architecture:
 * 1. Speed: Continuous tunnel zoom and corkscrewing rotation driven non-stop by sub-bass/kicks.
 * 2. Central Expansion & Bloom: Driven by melody and harmonics (vocals, synths, chords).
 *    The glow is a permanent, living, breathing part of the triangle housing that swells and contracts with melody.
 * 3. Kick / Snare: Fires corner perspective lasers and lights up the translucent colored tunnel facets
 *    as triangles corkscrew past, producing an immersive "color wall" corridor in motion.
 * 4. Central Glyph (✧): Clean, centered, crisp white core.
 */
/**
 * Option C: Seven Nation Army (Perspective Corridor & Prismatic Delta)
 * Upgraded with stereoscopic parallax:
 * - Floor: Downward-expanding perspective chevron ripple tiers driven by sub-bass/kicks (like Cuboid's Sun)
 * - Ceiling / Walls: Wireframe perspective lasers (vertical spine + corner rails + contour arches)
 * - Focal triangle housing: 0.90x–1.25x depth (avatar chamber container)
 * - Central ✧ Sparkle: Optically centered in the triangle centroid
 */
internal fun AvatarWallpaperService.AvatarEngine.drawOptionCDeltaTunnel(canvas: Canvas, baseCx: Float, baseCy: Float, baseRadius: Float) {
    val bassKick = (smoothedBass * 1.5f).coerceAtLeast(0f)
    val melodyExpansion = (smoothedMelody * 1.3f).coerceAtLeast(0f)
    val density = engineResources.displayMetrics.density

    val tiltX = rollOffset * PARALLAX_MAX
    val tiltY = pitchOffset * PARALLAX_MAX

    // Anchored vanishing point (0.08x depth)
    val corrCx = baseCx + tiltX * 0.08f
    val corrCy = baseCy + tiltY * 0.08f

    val width = canvas.width.toFloat()
    val height = canvas.height.toFloat()

    // ─────────────────────────────────────────────────────────────────
    // 1. Perspective Horizon
    // Delicate and subtle in neutral state, flashing on transients
    // ─────────────────────────────────────────────────────────────────
    val horizonColor = resolveColor(COLOR_PALE_SLATE, currentColors[1 % currentColors.size])
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.8f + (strobeFlash * 1.5f)
    paint.color = if (strobeFlash > 0.04f) Color.WHITE else horizonColor
    paint.alpha = (18 + (strobeFlash * 140f).toInt()).coerceIn(14, 220)
    canvas.drawLine(0f, corrCy, width, corrCy, paint)

    val horizonDepth = maxOf(corrCy, height - corrCy).coerceAtLeast(100f)
    val flareBoom = (bassKick * 0.70f) + (strobeFlash * 60f)

    // Equilateral scaling constant: tan(30°) = 1 / sqrt(3) ~ 0.57735027f
    // Locks both canopy & floor wireframe triangles to exact 60° equilateral peaks
    // strictly matching the central avatar triangle!
    val TAN_30 = 0.57735027f

    // Multipliers from outer (widest/deepest) to inner (closest to vanishing point)
    // mult = 2.30f guarantees Tier 0 covers 100% of screen wall-to-wall
    val floorMults = floatArrayOf(2.30f, 1.40f, 0.80f, 0.40f)

    // Ultra-translucent resting alphas ("vaguely there" like wireframe, letting wallpaper breathe)
    val floorFillAlphas = intArrayOf(3, 5, 7, 10)
    val floorStrokeAlphas = intArrayOf(10, 15, 22, 34)

    // ─────────────────────────────────────────────────────────────────
    // 2. Perspective Canopy (Upper Half: Concentric Upward Equilateral Chevrons / Waves)
    // Translucent colored facets pointing UP (matching central triangle),
    // flashing in color and wireframe accents on sub-bass kicks & transients
    // ─────────────────────────────────────────────────────────────────
    for (fb in 0 until 4) {
        val mult = floorMults[fb]
        val apexDepth = (horizonDepth * mult) + flareBoom
        val apexY = corrCy - apexDepth
        val spreadW = apexDepth * TAN_30

        val primaryColor = resolveColor(if (fb % 2 == 0) COLOR_CYAN_ACCENT else COLOR_COBALT_GLOW, currentColors[fb % currentColors.size])
        val chevronColor = if (fb == 0) Color.parseColor("#F1F5F9") else primaryColor

        // Closed path for translucent perspective canopy facet fill
        cachedWallPath.reset()
        cachedWallPath.moveTo(corrCx - spreadW, corrCy)
        cachedWallPath.lineTo(corrCx, apexY)
        cachedWallPath.lineTo(corrCx + spreadW, corrCy)
        cachedWallPath.close()

        paint.style = Paint.Style.FILL
        paint.color = chevronColor
        val fillAlpha = (floorFillAlphas[fb] + (bassKick * 0.50f).toInt() + (strobeFlash * 70f).toInt()).coerceIn(3, 190)
        paint.alpha = fillAlpha
        canvas.drawPath(cachedWallPath, paint)

        // Pure inverted V-chevron stroke (^), pointing UP, without horizontal baseline overdraw
        cachedChevronPath.reset()
        cachedChevronPath.moveTo(corrCx - spreadW, corrCy)
        cachedChevronPath.lineTo(corrCx, apexY)
        cachedChevronPath.lineTo(corrCx + spreadW, corrCy)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (2.4f * (1f - fb * 0.10f) + (strobeFlash * 1.8f)).coerceIn(1.2f, 4.8f)
        paint.color = if (strobeFlash > 0.05f && fb == 0) Color.WHITE else chevronColor
        val strokeAlpha = (floorStrokeAlphas[fb] + (bassKick * 1.0f).toInt() + (strobeFlash * 90f).toInt()).coerceIn(8, 255)
        paint.alpha = strokeAlpha
        canvas.drawPath(cachedChevronPath, paint)
    }

    // ─────────────────────────────────────────────────────────────────
    // 3. Lower Wireframe Floor (Bottom Half: Concentric Downward Chevrons - Stroke Only)
    // Exact 60° equilateral peak pointing DOWN, subtle/ghostly wireframe on obsidian black,
    // leaving the lower screen dark under dock/search bar while pulsing with transients
    // ─────────────────────────────────────────────────────────────────
    for (cr in 0 until 4) {
        val mult = floorMults[cr]
        val apexDepth = (horizonDepth * mult) + flareBoom
        val apexY = corrCy + apexDepth
        val spreadW = apexDepth * TAN_30

        val wireColor = resolveColor(if (cr % 2 == 0) COLOR_CYAN_ACCENT else COLOR_PALE_SLATE, currentColors[cr % currentColors.size])

        // Pure downward V-chevron stroke (v), no baseline overdraw
        cachedChevronPath.reset()
        cachedChevronPath.moveTo(corrCx - spreadW, corrCy)
        cachedChevronPath.lineTo(corrCx, apexY)
        cachedChevronPath.lineTo(corrCx + spreadW, corrCy)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (2.0f * (1f - cr * 0.10f) + (strobeFlash * 1.8f)).coerceIn(1.0f, 4.2f)
        paint.color = if (strobeFlash > 0.05f) Color.WHITE else wireColor
        val wireAlpha = (12 + (strobeFlash * 190f).toInt() + (melodyExpansion * 0.85f).toInt()).coerceIn(8, 245)
        paint.alpha = wireAlpha
        canvas.drawPath(cachedChevronPath, paint)
    }

    // ─────────────────────────────────────────────────────────────────
    // 4. Vanishing Point Focal Core & Central Triangle Housing
    // Centered strictly on true mathematical centroid (0, 0) aligned with widget & horizon
    // ─────────────────────────────────────────────────────────────────
    val idleFocalRadius = (44f * density) / 1.5f + (10f * density)
    val focalRadius = (idleFocalRadius + melodyExpansion * 0.70f + bassKick * 0.45f).coerceIn(idleFocalRadius * 0.85f, 195f)
    val focalCx = baseCx + tiltX * 1.25f
    val focalCy = baseCy + tiltY * 1.25f

    canvas.save()
    canvas.translate(focalCx, focalCy)

    val chargingTriPulse = if (isCharging) (sin(animTime * 2.5f) * 0.5f + 0.5f) * 14f else 0f
    for (tb in 0 until 4) {
        val radius = focalRadius * TRI_BLOOM_FOCAL_MULTS[tb] + (melodyExpansion * TRI_BLOOM_MELODY_MULTS[tb]) + (chargingTriPulse * (tb + 1) * 0.5f)
        val swatchIndex = when (tb) {
            3 -> 1 % currentColors.size
            2 -> 0 % currentColors.size
            1 -> 2 % currentColors.size
            else -> 3 % currentColors.size
        }
        val rawColor = resolveColor(COLOR_COBALT_GLOW, currentColors[swatchIndex])
        val bloomColor = ensureVisibleBloomColor(rawColor, COLOR_COBALT_GLOW)

        paint.style = Paint.Style.FILL
        paint.color = bloomColor
        val fillAlpha = ((TRI_BLOOM_ALPHAS[tb] + (chargingTriPulse * 2f).toInt()) * 0.45f).toInt().coerceIn(15, 110)
        paint.alpha = fillAlpha
        drawEquilateralTriangle(canvas, 0f, 0f, radius, 0f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = TRI_BLOOM_WIDTHS[tb]
        paint.color = bloomColor
        paint.alpha = TRI_BLOOM_ALPHAS[tb]
        drawEquilateralTriangle(canvas, 0f, 0f, radius, 0f, paint)
    }

    // Solid Obsidian Cyber Chamber for Central Triangle
    val currentAlbumAlpha = albumArtAlpha.toInt().coerceIn(0, 255)
    val currentGlyphAlpha = glyphAlpha.toInt().coerceIn(0, 255)
    val activeGlyph = SystemVisualizer.activeAgentGlyph

    paint.style = Paint.Style.FILL
    paint.color = COLOR_VOID
    paint.alpha = 240
    drawEquilateralTriangle(canvas, 0f, 0f, focalRadius, 0f, paint)

    val innerColor = resolveColor(COLOR_CYAN_ACCENT, currentColors[0])
    if (currentAlbumAlpha > 5) {
        // Centered strictly at pure (0, 0) matching star, widget, and horizon line
        val boardRadiusC = focalRadius * 0.85f
        drawStationaryAlbumArtThroughAperture(
            canvas = canvas,
            aperturePath = cachedTrianglePath,
            apertureLocalCx = 0f,
            apertureLocalCy = 0f,
            apertureGlobalCx = focalCx,
            apertureGlobalCy = focalCy,
            boardGlobalCx = baseCx,
            boardGlobalCy = baseCy,
            alpha = currentAlbumAlpha,
            localRotationDegrees = 0f,
            customBoardRadius = boardRadiusC
        )
    } else {
        val baseInnerAlpha = (25 + (melodyExpansion * 1.8f).toInt()).coerceIn(20, 90)
        val kickInnerAlpha = if (strobeFlash > 0.04f) (strobeFlash * 70f).toInt() else 0
        paint.style = Paint.Style.FILL
        paint.color = innerColor
        paint.alpha = (baseInnerAlpha + kickInnerAlpha).coerceIn(20, 160)
        drawEquilateralTriangle(canvas, 0f, 0f, focalRadius * 0.85f, 0f, paint)
    }

    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 3.8f + (strobeFlash * 2.5f)
    paint.color = if (strobeFlash > 0.05f) Color.WHITE else COLOR_STAR_CORE
    paint.alpha = 255
    drawEquilateralTriangle(canvas, 0f, 0f, focalRadius, 0f, paint)

    paint.strokeWidth = 2.2f
    paint.color = innerColor
    paint.alpha = 200
    drawEquilateralTriangle(canvas, 0f, 0f, focalRadius * 0.80f, 0f, paint)

    // 4. Center Model Unicode Glyph: Clean, Crisp, Centered Core
    // Centered precisely on mathematical centroid (0, 0) aligned with widget & horizon line
    if (currentGlyphAlpha > 5 && currentAlbumAlpha <= 5 && !SystemVisualizer.isMediaPlaying) {
        val glyphSize = focalRadius * 1.15f
        logoPaint.clearShadowLayer()
        logoPaint.color = COLOR_STAR_CORE
        logoPaint.textSize = glyphSize
        logoPaint.alpha = currentGlyphAlpha
        val off = (logoPaint.descent() + logoPaint.ascent()) / 2f
        val shiftX = tiltX * 0.06f
        val shiftY = tiltY * 0.06f
        canvas.drawText(activeGlyph, shiftX, -off + shiftY, logoPaint)
    }

    canvas.restore()
}

/**
 * Option D: Cyber Matrix / Cube Lattice (Salvation of the Black Sun)
 * Upgraded with stereoscopic parallax:
 * - Deep space Black Sun flares & singularity: 0.15x depth
 * - Orbital halo circle: 0.55x depth
 * - Central Mother Cube & Fake Bloom: 0.90x depth (avatar chamber container)
 * - Central ✧ Sparkle: 0.96x jewel depth (cannot breach container)
 * - Satellites: 0.92x depth
 */
internal fun AvatarWallpaperService.AvatarEngine.drawOptionDCubeLattice(canvas: Canvas, baseCx: Float, baseCy: Float, dynamicBaseRadius: Float, width: Float, height: Float) {
    val bassKick = (smoothedBass * 1.6f).coerceAtLeast(0f)
    val coreCubeRadius = (dynamicBaseRadius * 1.85f + bassKick * 0.45f).coerceIn(40f, 200f)

    val tiltX = rollOffset * PARALLAX_MAX
    val tiltY = pitchOffset * PARALLAX_MAX

    val density = engineResources.displayMetrics.density
    val isLandscape = width > height
    val overlayCenterOffsetY = (if (isLandscape) 38f else 0f) * density
    val cubeBaseX = width / 2f
    val cubeBaseY = height / 2f - overlayCenterOffsetY

    // 1. Center Singularities: Parallax-anchored to screen / widget center (0.15x depth)
    val sunRadius = (min(width, height) * 0.22f + bassKick * 0.25f).coerceIn(60f, 240f)
    val flareBoom = (bassKick * 0.75f) + (strobeFlash * 80f)

    val sunCx = cubeBaseX + tiltX * 0.15f
    val sunCy = cubeBaseY + tiltY * 0.15f

    // Deep Space Black Sun with Hot Concentric Solar Flares (Salvation of the Sun)
    paint.style = Paint.Style.FILL
    paint.shader = null
    for (sb in 0 until 4) {
        val r = (sunRadius * SUN_BLOOM_MULTIPLIERS[sb]) + flareBoom
        val flareColor = resolveColor(SUN_BLOOM_COLORS[sb], currentColors[sb % currentColors.size])
        paint.color = ensureVisibleBloomColor(flareColor, COLOR_COBALT_GLOW)
        paint.alpha = ((SUN_BLOOM_ALPHAS[sb] + (strobeFlash * 75f).toInt())).coerceIn(15, 240)
        canvas.drawCircle(sunCx, sunCy, r, paint)
    }

    // Black Hole Singularity Core (Deep obsidian dark void)
    paint.style = Paint.Style.FILL
    paint.color = COLOR_SINGULARITY
    paint.alpha = 255
    canvas.drawCircle(sunCx, sunCy, sunRadius, paint)

    // Fiery Accretion Rim
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 3f + (strobeFlash * 3f)
    paint.color = if (strobeFlash > 0.05f) Color.WHITE else COLOR_GOLD_RIM
    paint.alpha = 240
    canvas.drawCircle(sunCx, sunCy, sunRadius, paint)

    // 2. Orbital Halo Enclosing Circle (0.55x depth)
    val orbitCircleRadius = sunRadius * 1.08f
    val orbitCx = cubeBaseX + tiltX * 0.55f
    val orbitCy = cubeBaseY + tiltY * 0.55f
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 2.5f + (strobeFlash * 2.0f)
    paint.color = resolveColor(COLOR_ORBIT_HALO, currentColors[1 % currentColors.size])
    paint.alpha = (140 + (strobeFlash * 100f).toInt()).coerceIn(100, 255)
    canvas.drawCircle(orbitCx, orbitCy, orbitCircleRadius, paint)

    // 3. Central Mother Cube / Diamond (45° diamond inside orbital ring, 0.90x depth)
    val cubeCx = cubeBaseX + tiltX * 0.90f
    val cubeCy = cubeBaseY + tiltY * 0.90f

    canvas.save()
    canvas.translate(cubeCx, cubeCy)

    for (cb in 0 until 4) {
        val radius = coreCubeRadius * CUBE_BLOOM_CORE_MULTS[cb] + (bassKick * CUBE_BLOOM_BASS_MULTS[cb])
        val swatchIndex = when (cb) {
            3 -> 1 % currentColors.size
            2 -> 0 % currentColors.size
            1 -> 2 % currentColors.size
            else -> 3 % currentColors.size
        }
        val rawColor = resolveColor(COLOR_COBALT_GLOW, currentColors[swatchIndex])
        val bloomColor = ensureVisibleBloomColor(rawColor, COLOR_COBALT_GLOW)

        paint.style = Paint.Style.FILL
        paint.color = bloomColor
        paint.alpha = (CUBE_BLOOM_ALPHAS[cb] * 0.45f).toInt().coerceIn(15, 95)
        drawDiamond(canvas, 0f, 0f, radius, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = CUBE_BLOOM_WIDTHS[cb]
        paint.color = bloomColor
        paint.alpha = CUBE_BLOOM_ALPHAS[cb]
        drawDiamond(canvas, 0f, 0f, radius, paint)
    }

    val currentAlbumAlpha = albumArtAlpha.toInt().coerceIn(0, 255)
    val currentGlyphAlpha = glyphAlpha.toInt().coerceIn(0, 255)
    val activeGlyph = SystemVisualizer.activeAgentGlyph

    paint.style = Paint.Style.FILL
    paint.color = COLOR_VOID
    paint.alpha = 240
    drawDiamond(canvas, 0f, 0f, coreCubeRadius, paint)

    if (currentAlbumAlpha > 5) {
        val boardRadiusD = coreCubeRadius * 1.15f
        drawStationaryAlbumArtThroughAperture(
            canvas = canvas,
            aperturePath = cachedDiamondPath,
            apertureLocalCx = 0f,
            apertureLocalCy = 0f,
            apertureGlobalCx = cubeCx,
            apertureGlobalCy = cubeCy,
            boardGlobalCx = baseCx,
            boardGlobalCy = baseCy,
            alpha = currentAlbumAlpha,
            localRotationDegrees = 0f,
            customBoardRadius = boardRadiusD
        )
    }

    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 4f + (strobeFlash * 2.5f)
    paint.color = if (strobeFlash > 0.05f) Color.WHITE else COLOR_STAR_CORE
    paint.alpha = 255
    drawDiamond(canvas, 0f, 0f, coreCubeRadius, paint)

    paint.strokeWidth = 2.5f
    paint.color = resolveColor(COLOR_CYAN_ACCENT, currentColors[0])
    paint.alpha = 200
    drawDiamond(canvas, 0f, 0f, coreCubeRadius * 0.82f, paint)

    // Centered crisp white star glyph (0.96x depth, cannot breach cube container)
    if (currentGlyphAlpha > 5 && currentAlbumAlpha <= 5 && !SystemVisualizer.isMediaPlaying) {
        logoPaint.clearShadowLayer()
        logoPaint.color = Color.WHITE
        logoPaint.alpha = currentGlyphAlpha
        logoPaint.textSize = coreCubeRadius * 1.35f
        val cOff = (logoPaint.descent() + logoPaint.ascent()) / 2f
        val shiftX = tiltX * 0.06f
        val shiftY = tiltY * 0.06f
        canvas.drawText(activeGlyph, shiftX, -cOff + shiftY, logoPaint)
    }

    canvas.restore()

    // 4. Six Satellite Diamonds / Cubes (Locked Exactly to Overlay Buttons)
    // Blueprint mapping matching InputOverlay:
    // 0: Top Apex (Orange Tape Reel Launcher) -> (0, -apex)
    // 1: Top-Right (Blue Search)               -> (+dx, -dy)
    // 2: Bottom-Right (Yellow Tools)          -> (+dx, +dy)
    // 3: Bottom Apex (Cyan 4-Way Puck)         -> (0, +apex)
    // 4: Bottom-Left (Green Diary)            -> (-dx, +dy)
    // 5: Top-Left (Red Camera)                -> (-dx, -dy)
    val numSatellites = 6
    val horizontalSpread = if (isLandscape) 1.55f else 1.0f
    val nodeDx = 90f * density * horizontalSpread
    val nodeDy = (if (isLandscape) 56f else 105f) * density
    val nodeApex = (if (isLandscape) 102f else 182f) * density

    val satelliteBaseSize = 24f * density // matches 48dp button radius

    val satBaseX = cubeBaseX
    val satBaseY = cubeBaseY

    for (s in 0 until numSatellites) {
        // Interleaved spectral pooling across all 30 nodeMagnitudes:
        // Each satellite samples 5 interleaved bands across the entire frequency range,
        // taking the peak transient hit so every cube (top, bottom, left, right) responds
        // actively to melody notes, solos, chord hits, and rhythm!
        // s=0 gets [0, 6, 12, 18, 24], s=1 gets [1, 7, 13, 19, 25], etc.
        var peakSatMag = 0f
        for (b in 0 until 5) {
            val idx = (b * numSatellites + s).coerceIn(0, nodeMagnitudes.size - 1)
            if (nodeMagnitudes[idx] > peakSatMag) {
                peakSatMag = nodeMagnitudes[idx]
            }
        }
        val satMag = peakSatMag
        val satPop = (satMag * 0.18f).coerceIn(0f, 12f)

        // Satellite coordinates locked to exact InputOverlay button positions
        val offsetX = when (s) {
            1, 2 -> nodeDx
            4, 5 -> -nodeDx
            else -> 0f
        }
        val offsetY = when (s) {
            0 -> -nodeApex
            3 -> nodeApex
            1, 5 -> -nodeDy
            else -> nodeDy
        }
        val satX = satBaseX + offsetX
        val satY = satBaseY + offsetY

        val satSize = satelliteBaseSize + satPop

        // Distinct stolen palette color per satellite
        val colorIdx = s % currentColors.size
        val rawSatColor = resolveColor(SATELLITE_COLORS[s], currentColors[colorIdx])
        val baseSatColor = ensureVisibleBloomColor(rawSatColor, COLOR_COBALT_GLOW)

        // Layered Colorful Glass Fill:
        // On hit, the translucent glass interior flashes intensely in stolen color / tinted white,
        // not just the outline!
        val satColor = if (satMag > 15f) {
            val ratio = (satMag / 60f).coerceIn(0f, 0.75f)
            ColorUtils.blendARGB(baseSatColor, Color.WHITE, ratio)
        } else {
            baseSatColor
        }

        // Vibrant translucent layered colored glass fill
        val glassFillAlpha = (40 + (satMag * 2.2f).toInt()).coerceIn(35, 230)
        paint.style = Paint.Style.FILL
        paint.color = satColor
        paint.alpha = glassFillAlpha
        drawDiamond(canvas, satX, satY, satSize, paint)

        // Concentric inner glass facet for layered depth
        paint.style = Paint.Style.FILL
        paint.color = baseSatColor
        paint.alpha = (glassFillAlpha * 0.45f).toInt().coerceIn(15, 120)
        drawDiamond(canvas, satX, satY, satSize * 0.62f, paint)

        // Glowing neon contour
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3.2f + (satMag * 0.05f)
        paint.color = if (satMag > 20f) Color.WHITE else satColor
        paint.alpha = (160 + (satMag * 1.4f).toInt()).coerceIn(140, 255)
        drawDiamond(canvas, satX, satY, satSize, paint)
    }
}

/**
 * Regular 4-vertex diamond generator (rotated 45° square) - Zero-GC
 */

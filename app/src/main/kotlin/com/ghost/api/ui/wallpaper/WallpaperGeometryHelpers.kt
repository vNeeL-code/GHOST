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

internal fun AvatarWallpaperService.AvatarEngine.ensureVisibleBloomColor(color: Int, fallback: Int): Int {
    val r = Color.red(color)
    val g = Color.green(color)
    val b = Color.blue(color)
    val luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    return if (luminance < 0.14) {
        ColorUtils.blendARGB(color, fallback, 0.70f)
    } else {
        color
    }
}

internal fun AvatarWallpaperService.AvatarEngine.drawOscilloscopeFlower(canvas: Canvas, baseRadius: Float, alphaMultiplier: Float = 1f) {
    if (alphaMultiplier <= 0.01f) return
    val numPoints = 64
    // Radial contraction factor: expands outward to 1.0f on audio hits,
    // contracts tightly inward behind the star body when idle/quiet
    val spreadScale = 0.20f + (0.80f * alphaMultiplier)
    val currentRadius = (baseRadius * spreadScale) + (smoothedBass * 2.5f)
    
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = (8f * (0.5f + 0.5f * alphaMultiplier)).coerceAtLeast(1.5f)
    paint.clearShadowLayer()
    
    for (c in currentColors.indices) {
        val color = currentColors[c]
        paint.color = color
        paint.alpha = (max(0, 220 - (c * 15)) * alphaMultiplier).toInt().coerceIn(0, 255)
        
        cachedFlowerPath.reset()
        for (i in 0..numPoints) {
            val angle = (i * Math.PI * 2 / numPoints).toFloat()
            
            val binIndex = (i * 2) % (if (currentFft.isEmpty()) 1 else currentFft.size / 2)
            val mag = if (currentFft.isNotEmpty() && (binIndex * 2 + 1) < currentFft.size) {
                val r = Math.abs(currentFft[binIndex * 2].toInt()).toDouble()
                val i_comp = Math.abs(currentFft[binIndex * 2 + 1].toInt()).toDouble()
                Math.hypot(r, i_comp).toFloat()
            } else 0f
            
            val rOffset = (mag * 5f) + (c * 45f * spreadScale)
            val r = currentRadius + rOffset
            
            val x = cos(angle) * r
            val y = sin(angle) * r
            
            if (i == 0) cachedFlowerPath.moveTo(x, y)
            else cachedFlowerPath.lineTo(x, y)
        }
        cachedFlowerPath.close()
        canvas.drawPath(cachedFlowerPath, paint)
    }
}

internal fun AvatarWallpaperService.AvatarEngine.drawIris(canvas: Canvas, baseRadius: Float, alphaMultiplier: Float = 1f) {
    if (alphaMultiplier <= 0.01f) return
    val spreadScale = 0.20f + (0.80f * alphaMultiplier)
    val startRadius = (baseRadius * 0.2f + smoothedBass * 1.5f) * spreadScale
    
    paint.style = Paint.Style.STROKE
    paint.clearShadowLayer()
    
    for (i in 0 until 7) {
        val color = currentColors[i % currentColors.size]
        paint.color = color
        paint.strokeWidth = (20f + (smoothedIntensity / 8f) - (i * 1.5f)) * spreadScale
        paint.alpha = (255 * alphaMultiplier).toInt().coerceIn(0, 255)
        
        val radius = startRadius + ((i * 130f) + (smoothedBass * (i * 0.6f))) * spreadScale
        
        if (i == 0) {
            drawOscilloscopeFlower(canvas, startRadius, alphaMultiplier)
        } else {
            canvas.drawCircle(0f, 0f, radius, paint)
        }
    }
}

/**
 * Builds an analytically symmetric 4-pointed sparkle flare vector path centered at (cx, cy).
 * Constructs a true "✧" (Gemma) hollow star: an outer 4-pointed star with a concentric
 * inner 4-pointed star cutout that hugs the central aperture/album art.
 *
 * @param path The cached Path object to reset and populate.
 * @param cx Horizontal center coordinate.
 * @param cy Vertical center coordinate.
 * @param outerRadius Outer prong reach (from center to tip).
 * @param waistFactor Cubic Bézier control-point factor for outer star (0.36f).
 * @param innerTipRadius Reach of the inner star cutout tips (along Top, Right, Bottom, Left).
 * @param innerWaistRadius Reach of the inner star cutout waists (at 45°), hugging apertureRadius.
 */
internal fun AvatarWallpaperService.AvatarEngine.buildSacredStarPath(
    path: Path,
    cx: Float,
    cy: Float,
    outerRadius: Float,
    waistFactor: Float = 0.36f,
    innerTipRadius: Float = 0f,
    innerWaistRadius: Float = 0f
) {
    path.reset()
    val c = waistFactor

    // 1. Outer 4-pointed sparkle flare contour:
    // Pinned with 100% 4-fold rotational and reflectional symmetry
    path.moveTo(cx, cy - outerRadius) // Top apex
    // Top to Right
    path.cubicTo(
        cx, cy - (outerRadius * c),
        cx + (outerRadius * c), cy,
        cx + outerRadius, cy
    )
    // Right to Bottom
    path.cubicTo(
        cx + (outerRadius * c), cy,
        cx, cy + (outerRadius * c),
        cx, cy + outerRadius
    )
    // Bottom to Left
    path.cubicTo(
        cx, cy + (outerRadius * c),
        cx - (outerRadius * c), cy,
        cx - outerRadius, cy
    )
    // Left to Top
    path.cubicTo(
        cx - (outerRadius * c), cy,
        cx, cy - (outerRadius * c),
        cx, cy - outerRadius
    )
    path.close()

    // 2. Inner 4-pointed star cutout (Gemma "✧" hollow core hugging album art):
    if (innerTipRadius > 10f && innerWaistRadius > 5f) {
        // Compute cInner analytically so the waist at 45° hits innerWaistRadius exactly:
        // r45 = innerTipRadius * (3 * cInner + 1) / 8 * sqrt(2) == innerWaistRadius
        val cInner = ((4.0f * 1.41421356f * innerWaistRadius / innerTipRadius) - 1.0f) / 3.0f
        val clampedCInner = cInner.coerceIn(0.15f, 0.75f)

        path.moveTo(cx, cy - innerTipRadius) // Inner Top apex
        // Top to Right
        path.cubicTo(
            cx, cy - (innerTipRadius * clampedCInner),
            cx + (innerTipRadius * clampedCInner), cy,
            cx + innerTipRadius, cy
        )
        // Right to Bottom
        path.cubicTo(
            cx + (innerTipRadius * clampedCInner), cy,
            cx, cy + (innerTipRadius * clampedCInner),
            cx, cy + innerTipRadius
        )
        // Bottom to Left
        path.cubicTo(
            cx, cy + (innerTipRadius * clampedCInner),
            cx - (innerTipRadius * clampedCInner), cy,
            cx - innerTipRadius, cy
        )
        // Left to Top
        path.cubicTo(
            cx - (innerTipRadius * clampedCInner), cy,
            cx, cy - (innerTipRadius * clampedCInner),
            cx, cy - innerTipRadius
        )
        path.close()

        path.fillType = Path.FillType.EVEN_ODD
    } else {
        path.fillType = Path.FillType.WINDING
    }
}

/**
 * Option A: Orbital Star / Iris (Radial Baseline)
 * Upgraded Architecture:
 * 1. Multi-Layer Stereoscopic Parallax:
 *    - Corridor Background: 0.08x depth (ultra-slow vanishing point)
 *    - Oscilloscope Flower / Iris: 0.55x depth (mid-field harmonics, hides completely when idle)
 *    - Diamond Cage & Bloom Corona: 0.90x depth (avatar chamber container)
 *    - Central Pure Vector Sparkle: 0.96x depth (floating jewel, cannot breach container)
 * 2. Concentric Zero-Offset Alignment:
 *    - Pure mathematical Vector Path eliminates typography font engine drift
 *    - Inner 4-pointed star cutout bridges ✦ Gemini and ✧ Gemma, hugging the circular album art
 */

internal fun AvatarWallpaperService.AvatarEngine.drawDiamond(canvas: Canvas, x: Float, y: Float, radius: Float, paint: Paint) {
    cachedDiamondPath.reset()
    cachedDiamondPath.moveTo(x, y - radius)      // Top
    cachedDiamondPath.lineTo(x + radius, y)      // Right
    cachedDiamondPath.lineTo(x, y + radius)      // Bottom
    cachedDiamondPath.lineTo(x - radius, y)      // Left
    cachedDiamondPath.close()
    canvas.drawPath(cachedDiamondPath, paint)
}

/**
 * Regular 3-vertex equilateral triangle generator (Seven Nation Army / Delta) - Zero-GC
 */
internal fun AvatarWallpaperService.AvatarEngine.drawEquilateralTriangle(canvas: Canvas, x: Float, y: Float, radius: Float, rotation: Float, paint: Paint) {
    cachedTrianglePath.reset()
    for (i in 0 until 3) {
        val angle = (i * Math.PI * 2.0 / 3.0 - Math.PI / 2.0).toFloat() + rotation
        val px = x + (radius * cos(angle))
        val py = y + (radius * sin(angle))
        if (i == 0) cachedTrianglePath.moveTo(px, py) else cachedTrianglePath.lineTo(px, py)
    }
    cachedTrianglePath.close()
    canvas.drawPath(cachedTrianglePath, paint)
}

/**
 * Regular 6-vertex regular polygon generator - Zero-GC
 */
internal fun AvatarWallpaperService.AvatarEngine.drawHexagon(canvas: Canvas, x: Float, y: Float, radius: Float, paint: Paint) {
    cachedHexPath.reset()
    for (i in 0 until 6) {
        val angle = (i * Math.PI / 3.0).toFloat()
        val px = x + (radius * cos(angle))
        val py = y + (radius * sin(angle))
        if (i == 0) cachedHexPath.moveTo(px, py) else cachedHexPath.lineTo(px, py)
    }
    cachedHexPath.close()
    canvas.drawPath(cachedHexPath, paint)
}


package com.ghost.api.ui.screens

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ghost.api.BuildConfig
import com.ghost.api.Constants
import com.ghost.api.ui.EdgeLightsManager
import com.ghost.api.ui.GhostHudDispatcher
import com.ghost.api.ui.aod.GhostAodPreviewActivity

internal fun LazyListScope.settingsSigmaSection(
    context: Context,
    prefs: SharedPreferences,
    cardBg: Color,
    textDim: Color,
    isExpanded: Boolean,
    onToggleSection: () -> Unit,
    isOperatorTier: Boolean,
    onDowngradeToHunter: () -> Unit,
    onShowOperatorUnlockDialog: () -> Unit,
    billingPrice: String
) {
    val passTitle = if (BuildConfig.DISTRIBUTION_FLAVOR == "fdroid") "Screen Saver & Guardian" else "Screen Saver & Operator"
    item {
        SettingsSectionHeader(
            title = "Σ · $passTitle",
            isExpanded = isExpanded,
            onToggle = onToggleSection
        )
    }
    if (!isExpanded) return

    // Docked & Charging Screen Saver (Native Android DreamService)
    item {
        var aodTheme by remember { mutableStateOf(prefs.getString(Constants.PREF_AOD_THEME, "AUTO") ?: "AUTO") }
        var aodAutoRotate by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_AOD_AUTO_ROTATE, true)) }
        var aodShowClock by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_AOD_SHOW_CLOCK, true)) }
        var aodShowBattery by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_AOD_SHOW_BATTERY, true)) }
        var aodShowNotifs by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_AOD_SHOW_NOTIFS, true)) }
        var aodShowMedia by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_AOD_SHOW_MEDIA, true)) }
        var aodBrightness by remember { mutableStateOf(prefs.getInt(Constants.PREF_AOD_BRIGHTNESS, 25).coerceIn(5, 60)) }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, Color(0x448BB4F6), RoundedCornerShape(12.dp)),
            color = cardBg
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp)
            ) {
                Text(
                    text = "Screen Saver (Desk Dock)",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF8BB4F6)
                )
                Text(
                    text = "Audio-reactive wallpaper core, circular media aperture, and 360° desk-stand rotation while charging or docked.",
                    fontSize = 11.sp,
                    color = Color(0x99FFFFFF),
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 2.dp, bottom = 10.dp)
                )

                // 1. Thematic Style (matches 4 wallpapers)
                Text(
                    text = "Theme",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xCCFFFFFF),
                    modifier = Modifier.padding(bottom = 6.dp)
                )
                val aodThemes = listOf(
                    "AUTO" to "Auto",
                    "ORBITAL_STAR" to "Star",
                    "HEX_LATTICE" to "Hex",
                    "PRISMATIC_DELTA" to "Delta",
                    "CUBOID_BLACK_SUN" to "Sun"
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    aodThemes.forEach { (key, label) ->
                        val selected = aodTheme == key
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) Color(0xFF334B77) else Color(0xFF1A1D24))
                                .border(1.dp, if (selected) Color(0xFF8BB4F6) else Color(0x33FFFFFF), RoundedCornerShape(8.dp))
                                .clickable {
                                    aodTheme = key
                                    prefs.edit().putString(Constants.PREF_AOD_THEME, key).apply()
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) Color.White else Color(0xAAFFFFFF)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 2. Display Layers (Clock, Battery, Notifs, Media Art)
                Text(
                    text = "Display Layers",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xCCFFFFFF),
                    modifier = Modifier.padding(bottom = 6.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val layers = listOf(
                        Triple("Clock", aodShowClock) { v: Boolean -> aodShowClock = v; prefs.edit().putBoolean(Constants.PREF_AOD_SHOW_CLOCK, v).apply() },
                        Triple("Battery", aodShowBattery) { v: Boolean -> aodShowBattery = v; prefs.edit().putBoolean(Constants.PREF_AOD_SHOW_BATTERY, v).apply() },
                        Triple("Notifs", aodShowNotifs) { v: Boolean -> aodShowNotifs = v; prefs.edit().putBoolean(Constants.PREF_AOD_SHOW_NOTIFS, v).apply() },
                        Triple("Media", aodShowMedia) { v: Boolean -> aodShowMedia = v; prefs.edit().putBoolean(Constants.PREF_AOD_SHOW_MEDIA, v).apply() }
                    )
                    layers.forEach { (label, active, onToggleLayer) ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) Color(0xFF283C60) else Color(0xFF1A1D24))
                                .border(1.dp, if (active) Color(0xFF8BB4F6) else Color(0x33FFFFFF), RoundedCornerShape(8.dp))
                                .clickable { onToggleLayer(!active) }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                color = if (active) Color.White else Color(0x88FFFFFF)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 3. 360° Auto-Flip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("360° Auto-Flip", fontSize = 13.sp, color = Color.White)
                        Text("Rotates upright, landscape, or upside-down even with rotation lock on", fontSize = 11.sp, color = Color(0x99FFFFFF))
                    }
                    Switch(
                        checked = aodAutoRotate,
                        onCheckedChange = {
                            aodAutoRotate = it
                            prefs.edit().putBoolean(Constants.PREF_AOD_AUTO_ROTATE, it).apply()
                        }
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 4. OLED Brightness Cap
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("OLED Brightness Cap", fontSize = 12.sp, color = Color(0xCCFFFFFF))
                    Text("$aodBrightness%", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF8BB4F6))
                }
                Slider(
                    value = aodBrightness.toFloat(),
                    onValueChange = { aodBrightness = it.toInt().coerceIn(5, 60) },
                    onValueChangeFinished = {
                        prefs.edit().putInt(Constants.PREF_AOD_BRIGHTNESS, aodBrightness).apply()
                    },
                    valueRange = 5f..60f,
                    steps = 10
                )

                // 5. Action Buttons: System Screen Saver + Live Preview
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1.3f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF334B77))
                            .clickable {
                                try {
                                    context.startActivity(
                                        Intent(Settings.ACTION_DREAM_SETTINGS).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    )
                                } catch (_: Exception) {
                                    GhostHudDispatcher.show(context, "Open Android Display -> Screen saver to select GHOST Screen Saver")
                                }
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Set Screen Saver", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1E293B))
                            .border(1.dp, Color(0xFF8BB4F6), RoundedCornerShape(8.dp))
                            .clickable {
                                try {
                                    context.startActivity(
                                        Intent(context, GhostAodPreviewActivity::class.java).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    )
                                } catch (_: Exception) {}
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Preview", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF8BB4F6))
                    }
                }
            }
        }
    }

    if (BuildConfig.SHOW_OPERATOR_PASS_PAYWALL) {
        // Play Store Flavor: Operator Pass (Tree Fiddy 🦕💭💸 Hunter vs Δ 👾 ∇ Operator)
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(
                        width = 1.dp,
                        color = if (isOperatorTier) Color(0xFF22C55E) else Color(0xFF3B82F6),
                        shape = RoundedCornerShape(12.dp)
                    ),
                color = cardBg
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isOperatorTier) "OPERATOR" else "HUNTER",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isOperatorTier) Color(0xFF22C55E) else Color(0xFF8BB4F6)
                        )
                        Box(
                            modifier = Modifier
                                .background(
                                    if (isOperatorTier) Color(0x3322C55E) else Color(0x338BB4F6),
                                    RoundedCornerShape(6.dp)
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (isOperatorTier) "Δ 👾 ∇" else "🦕💭💸",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isOperatorTier) Color(0xFF22C55E) else Color(0xFF8BB4F6)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = if (isOperatorTier) {
                            "Elite status unlocked. At your service, Operator. Δ 👾 ∇ Turing glyph, reactive edge lights II-IV, hexagonal/prismatic/cuboid visualizers, and custom operator avatars active."
                        } else {
                            "\"I need about tree fiddy...\" 🦕💭💸 100% uncrippled local offline AI & privacy. Unlock Operator status ($billingPrice) to get the elite Δ 👾 ∇ glyph, custom avatars, visualizer geometries, and edge light styles."
                        },
                        fontSize = 11.sp,
                        color = textDim,
                        lineHeight = 16.sp
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Free Tier Button: 🦕💭💸 [Hunter]
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (!isOperatorTier) Color(0x333B82F6) else Color(0x14FFFFFF))
                                .border(
                                    1.dp,
                                    if (!isOperatorTier) Color(0xFF3B82F6) else Color(0x22FFFFFF),
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    if (isOperatorTier) {
                                        onDowngradeToHunter()
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(text = "🦕💭💸", fontSize = 16.sp)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Hunter",
                                    fontSize = 11.sp,
                                    color = if (!isOperatorTier) Color(0xFF8BB4F6) else textDim
                                )
                            }
                        }

                        // Operator Tier Button: Δ 👾 ∇ [Operator]
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isOperatorTier) Color(0x3322C55E) else Color(0x14FFFFFF))
                                .border(
                                    1.dp,
                                    if (isOperatorTier) Color(0xFF22C55E) else Color(0x22FFFFFF),
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    if (!isOperatorTier) {
                                        onShowOperatorUnlockDialog()
                                    } else {
                                        GhostHudDispatcher.show(context, "Operator Pass active Δ 👾 ∇")
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "Δ 👾 ∇",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isOperatorTier) Color(0xFF22C55E) else Color.White
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = if (isOperatorTier) "Operator" else "Operator ($billingPrice)",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isOperatorTier) Color(0xFF22C55E) else textDim
                                )
                            }
                        }
                    }
                }
            }
        }
    } else if (BuildConfig.DISTRIBUTION_FLAVOR == "fdroid") {
        // F-Droid Flavor: FOSS Guardian (zero upsells, zero locks)
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(
                        width = 1.dp,
                        color = Color(0x338BB4F6),
                        shape = RoundedCornerShape(12.dp)
                    ),
                color = cardBg
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "GUARDIAN",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF8BB4F6)
                        )
                        Box(
                            modifier = Modifier
                                .background(Color(0x338BB4F6), RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "Δ 🐙 ∇",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF8BB4F6)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = "Eyes up, Guardian: news and updates",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = textDim,
                        lineHeight = 16.sp
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x1F8BB4F6))
                            .border(1.dp, Color(0x338BB4F6), RoundedCornerShape(10.dp))
                            .clickable {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/vNeeL-code/GHOST")).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                                context.startActivity(intent)
                            }
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Δ 🐙 ∇",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF8BB4F6)
                            )
                            Text(
                                text = "Here ↗",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF8BB4F6)
                            )
                        }
                    }
                }
            }
        }
    } else {
        // Patreon / Supporter Flavor: Fully Unlocked Operator
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(
                        width = 1.dp,
                        color = Color(0xFF22C55E),
                        shape = RoundedCornerShape(12.dp)
                    ),
                color = cardBg
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "OPERATOR",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF22C55E)
                        )
                        Box(
                            modifier = Modifier
                                .background(Color(0x3322C55E), RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "Δ 👾 ∇",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF22C55E)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = "Operator, would you like to keep up with the project's updates? I would be delighted to take you there!",
                        fontSize = 11.sp,
                        color = textDim,
                        lineHeight = 16.sp
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x1F22C55E))
                            .border(1.dp, Color(0x3322C55E), RoundedCornerShape(10.dp))
                            .clickable {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/vNeeL-code/GHOST")).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                                context.startActivity(intent)
                            }
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Δ 👾 ∇",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF22C55E)
                            )
                            Text(
                                text = "Here ↗",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF22C55E)
                            )
                        }
                    }
                }
            }
        }
    }
}

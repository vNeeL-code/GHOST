package com.ghost.api.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ghost.api.Constants
import com.ghost.api.GemmaService
import com.ghost.api.billing.BillingManager
import com.ghost.api.database.DiaryEntry
import com.ghost.api.database.MemoryManager
import com.ghost.api.ui.GhostHudDispatcher
import com.ghost.api.ui.OverlayActionRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun OperatorUnlockDialog(
    context: Context,
    billingPrice: String,
    billingManager: BillingManager,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Unlock Operator Pass ($billingPrice)",
                fontWeight = FontWeight.Bold,
                color = Color(0xFF8BB4F6)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Support GHOST development! ($billingPrice one-time purchase)",
                    fontSize = 13.sp,
                    color = Color.White
                )
                Text(
                    text = "Perks unlocked:\n• Δ 👾 ∇ elite Turing header glyph (replaces 🦕💭💸)\n• Custom operator avatars & custom emoji input\n• Hexagonal, Prismatic & Cuboid visualizer geometries\n• Reactive edge light styles II, III, IV\n\nFree tier remains 100% uncrippled with full offline local AI & privacy.",
                    fontSize = 12.sp,
                    color = Color(0xCCFFFFFF),
                    lineHeight = 16.sp
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val activity = context as? Activity
                    if (activity != null) {
                        onDismiss()
                        billingManager.launchPurchaseFlow(activity)
                    } else {
                        GhostHudDispatcher.show(context, "Activity unavailable for store checkout")
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF22C55E))
            ) {
                Text("Purchase ($billingPrice)", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color(0x99FFFFFF))
            }
        },
        containerColor = Color(0xFF141418),
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
internal fun AccessibilityDisclosureDialog(
    context: Context,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Accessibility Service Disclosure",
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "GHOST requires Accessibility Service access to provide contextual assistance and UI automation.",
                    fontSize = 13.sp,
                    color = Color.White
                )
                Text(
                    text = "• How it is used: Inspecting active screen elements and performing clicks, scrolls, or text entry when you explicitly ask the agent to interact with your device.\n• Privacy & Security: All processing occurs entirely on-device with your local AI model. No screen content or personal data is ever collected, stored remotely, or transmitted to any external servers.",
                    fontSize = 12.sp,
                    color = Color(0xCCFFFFFF),
                    lineHeight = 16.sp
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8BB4F6)),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("Continue to Settings", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color(0x99FFFFFF))
            }
        },
        containerColor = Color(0xFF141418),
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
internal fun PassiveCuesSubmenuDialog(
    prefs: SharedPreferences,
    barkPower: Boolean,
    onBarkPowerChange: (Boolean) -> Unit,
    barkBattery: Boolean,
    onBarkBatteryChange: (Boolean) -> Unit,
    barkMotion: Boolean,
    onBarkMotionChange: (Boolean) -> Unit,
    barkPresence: Boolean,
    onBarkPresenceChange: (Boolean) -> Unit,
    barkPeripherals: Boolean,
    onBarkPeripheralsChange: (Boolean) -> Unit,
    barkThermal: Boolean,
    onBarkThermalChange: (Boolean) -> Unit,
    barkNotifs: Boolean,
    onBarkNotifsChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "✧ GPP Voice Cues",
                fontWeight = FontWeight.Bold,
                color = Color(0xFF8BB4F6),
                fontSize = 17.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "Choose which device events GHOST announces aloud:",
                    fontSize = 12.sp,
                    color = Color(0xCCFFFFFF),
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(bottom = 12.dp)
                )

                SettingsSubmenuToggle(
                    icon = "⚡",
                    title = "Power & Charging",
                    subtitle = "Announce when charger is plugged in or unplugged",
                    checked = barkPower,
                    onCheckedChange = { checked ->
                        onBarkPowerChange(checked)
                        prefs.edit().putBoolean(Constants.PREF_BARK_POWER, checked).apply()
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                SettingsSubmenuToggle(
                    icon = "🔋",
                    title = "Battery Alerts",
                    subtitle = "Alerts at 15%, 10%, 5% critical, and 100% full charge",
                    checked = barkBattery,
                    onCheckedChange = { checked ->
                        onBarkBatteryChange(checked)
                        prefs.edit().putBoolean(Constants.PREF_BARK_BATTERY, checked).apply()
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                SettingsSubmenuToggle(
                    icon = "🌀",
                    title = "Physical Reflexes",
                    subtitle = "Reactions to shaking, drops, and bumps",
                    checked = barkMotion,
                    onCheckedChange = { checked ->
                        onBarkMotionChange(checked)
                        prefs.edit().putBoolean(Constants.PREF_BARK_MOTION, checked).apply()
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                SettingsSubmenuToggle(
                    icon = "👁️",
                    title = "Standby & Presence",
                    subtitle = "Greetings on unlock and standby cues on screen lock",
                    checked = barkPresence,
                    onCheckedChange = { checked ->
                        onBarkPresenceChange(checked)
                        prefs.edit().putBoolean(Constants.PREF_BARK_PRESENCE, checked).apply()
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                SettingsSubmenuToggle(
                    icon = "🎧",
                    title = "Peripherals & Connectivity",
                    subtitle = "Bluetooth connect/disconnect and Wi-Fi changes",
                    checked = barkPeripherals,
                    onCheckedChange = { checked ->
                        onBarkPeripheralsChange(checked)
                        prefs.edit().putBoolean(Constants.PREF_BARK_PERIPHERALS, checked).apply()
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                SettingsSubmenuToggle(
                    icon = "🌡️",
                    title = "Hardware Health",
                    subtitle = "Overheating warnings and low storage alerts",
                    checked = barkThermal,
                    onCheckedChange = { checked ->
                        onBarkThermalChange(checked)
                        prefs.edit().putBoolean(Constants.PREF_BARK_THERMAL, checked).apply()
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                SettingsSubmenuToggle(
                    icon = "💬",
                    title = "Spoken Notifications",
                    subtitle = "Short spoken alerts for incoming messages",
                    checked = barkNotifs,
                    onCheckedChange = { checked ->
                        onBarkNotifsChange(checked)
                        prefs.edit().putBoolean(Constants.PREF_BARK_NOTIFS, checked).apply()
                    }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8BB4F6)),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("Done", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        containerColor = Color(0xFF141418),
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
internal fun DiaryHistoryDialog(
    context: Context,
    gemmaService: GemmaService?,
    accentColor: Color,
    textDim: Color,
    onDismiss: () -> Unit
) {
    val memoryManager = remember {
        gemmaService?.memoryManager ?: MemoryManager(context.applicationContext)
    }
    var diaryEntries by remember { mutableStateOf<List<DiaryEntry>?>(null) }

    LaunchedEffect(Unit) {
        diaryEntries = withContext(Dispatchers.IO) {
            memoryManager.getRecentDiaryEntries(50)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "✧ Episodic Diary Reflections",
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        fontSize = 16.sp
                    )
                    Text(
                        text = "Room DB (FIFO 25) • Documents/GHOST/diary_history.jsonl",
                        fontSize = 10.sp,
                        color = textDim
                    )
                }
            }
        },
        text = {
            val entries = diaryEntries
            if (entries == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = accentColor)
                }
            } else if (entries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No diary entries recorded yet.\n\nEnable Autonomous Reflections in Settings to log entries automatically.",
                        fontSize = 13.sp,
                        color = Color(0x99FFFFFF),
                        textAlign = TextAlign.Center,
                        lineHeight = 18.sp
                    )
                }
            } else {
                val sdf = remember { SimpleDateFormat("MMM dd, yyyy · HH:mm", Locale.US) }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 480.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(entries.size) { index ->
                        val entry = entries[index]
                        val dateStr = sdf.format(Date(entry.timestamp))
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF1B1B22)),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, Color(0x228BB4F6))
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "$dateStr • ${entry.eventType}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accentColor
                                    )
                                    IconButton(
                                        onClick = {
                                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            val clip = ClipData.newPlainText("Diary Entry", entry.observation)
                                            clipboard.setPrimaryClip(clip)
                                            GhostHudDispatcher.show(context, "Copied reflection to clipboard")
                                        },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Text("📋", fontSize = 12.sp)
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = entry.observation,
                                    fontSize = 12.sp,
                                    color = Color(0xFFE5E7EB),
                                    lineHeight = 17.sp
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("Close", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            val entries = diaryEntries
            if (!entries.isNullOrEmpty()) {
                TextButton(
                    onClick = {
                        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        val allText = entries.joinToString("\n\n" + "=".repeat(30) + "\n\n") { e ->
                            "[${sdf.format(Date(e.timestamp))} • ${e.eventType} • ${e.contextData}]\n${e.observation}"
                        }
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("All Diary Entries", allText)
                        clipboard.setPrimaryClip(clip)
                        GhostHudDispatcher.show(context, "Copied all reflections to clipboard")
                    }
                ) {
                    Text("Copy All", color = accentColor, fontSize = 12.sp)
                }
            }
        },
        containerColor = Color(0xFF141418),
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
internal fun PuckConfigDialog(
    context: Context,
    prefs: SharedPreferences,
    accentColor: Color,
    dividerColor: Color,
    textDim: Color,
    bindingRefreshTick: Int,
    onBindingRefreshTickIncrement: () -> Unit,
    selectedConfigPuck: OverlayActionRegistry.PuckId,
    onSelectedConfigPuckChange: (OverlayActionRegistry.PuckId) -> Unit,
    puckSpreadScale: Float,
    onPuckSpreadScaleChange: (Float) -> Unit,
    puckVerticalOffsetDp: Int,
    onPuckVerticalOffsetDpChange: (Int) -> Unit,
    onOpenSlotPicker: (Pair<String, String>) -> Unit,
    onDismiss: () -> Unit
) {
    val tick = bindingRefreshTick
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "✧ Pucks & Gestures",
                fontWeight = FontWeight.Bold,
                color = accentColor,
                fontSize = 16.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 580.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Tap a puck to configure swipe directions",
                    fontSize = 11.sp,
                    color = textDim
                )

                // 1. Row of Colored Puck Pills
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val configPucks = listOf(
                        OverlayActionRegistry.PuckId.TL,
                        OverlayActionRegistry.PuckId.TOP,
                        OverlayActionRegistry.PuckId.TR,
                        OverlayActionRegistry.PuckId.CENTER,
                        OverlayActionRegistry.PuckId.BL,
                        OverlayActionRegistry.PuckId.BOTTOM,
                        OverlayActionRegistry.PuckId.BR
                    )
                    for (puck in configPucks) {
                        val isSelected = selectedConfigPuck == puck
                        val puckColor = Color(android.graphics.Color.parseColor(puck.colorHex))
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) puckColor else puckColor.copy(alpha = 0.28f))
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) Color.White else puckColor.copy(alpha = 0.55f),
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable { onSelectedConfigPuckChange(puck) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "✧",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Black,
                                color = if (isSelected) Color.Black else puckColor
                            )
                        }
                    }
                }

                // 2. Selected Puck Header & Enable Toggle
                val currentPuck = selectedConfigPuck
                val puckColor = Color(android.graphics.Color.parseColor(currentPuck.colorHex))
                val isCenter = currentPuck == OverlayActionRegistry.PuckId.CENTER

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF181820))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(puckColor)
                        )
                        Text(
                            text = currentPuck.title,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    if (!isCenter) {
                        var isEnabled by remember(tick, currentPuck) {
                            mutableStateOf(OverlayActionRegistry.isPuckEnabled(prefs, currentPuck))
                        }
                        Switch(
                            checked = isEnabled,
                            onCheckedChange = { checked ->
                                isEnabled = checked
                                prefs.edit().putBoolean(currentPuck.enabledPrefKey, checked).apply()
                                onBindingRefreshTickIncrement()
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = puckColor,
                                checkedTrackColor = Color(0xFF334B77)
                            )
                        )
                    } else {
                        Text(
                            text = "Core ✧",
                            fontSize = 11.sp,
                            color = textDim,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // 3. Direction Slots for selected puck
                val activeSlots = if (isCenter) {
                    listOf(
                        OverlayActionRegistry.DirectionSlot.TAP,
                        OverlayActionRegistry.DirectionSlot.UP,
                        OverlayActionRegistry.DirectionSlot.DOWN
                    )
                } else {
                    OverlayActionRegistry.DirectionSlot.entries
                }

                for (slot in activeSlots) {
                    val slotPrefKey = OverlayActionRegistry.prefKeyForSlot(currentPuck, slot)
                    val actionSpec = remember(tick, currentPuck, slot) {
                        OverlayActionRegistry.getSlotAction(prefs, currentPuck, slot)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF181820))
                            .clickable {
                                onOpenSlotPicker(slotPrefKey to "${currentPuck.title} • ${slot.label}")
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${slot.arrowGlyph} ${slot.label}",
                            fontSize = 12.sp,
                            color = Color.White,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = OverlayActionRegistry.getDisplayLabel(context, actionSpec),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accentColor
                        )
                    }
                }

                HorizontalDivider(color = dividerColor, thickness = 1.dp)

                // 4. Spread & Offset Calibration
                Text(
                    text = "Placement Calibration",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentColor
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val spreads = listOf(0.8f to "Compact", 1.0f to "Standard", 1.2f to "Wide")
                    for ((scaleVal, sLabel) in spreads) {
                        val isSel = kotlin.math.abs(puckSpreadScale - scaleVal) < 0.05f
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) accentColor else Color(0xFF181820))
                                .clickable {
                                    onPuckSpreadScaleChange(scaleVal)
                                    prefs.edit().putFloat(Constants.PREF_PUCK_SPREAD_SCALE, scaleVal).apply()
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = sLabel,
                                fontSize = 11.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSel) Color.Black else Color.White
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val offsets = listOf(65 to "Lower", 0 to "Center", -45 to "Upper")
                    for ((offDp, oLabel) in offsets) {
                        val isSel = puckVerticalOffsetDp == offDp
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) accentColor else Color(0xFF181820))
                                .clickable {
                                    onPuckVerticalOffsetDpChange(offDp)
                                    prefs.edit().putInt(Constants.PREF_PUCK_VERTICAL_OFFSET_DP, offDp).apply()
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = oLabel,
                                fontSize = 11.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSel) Color.Black else Color.White
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("Done", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        containerColor = Color(0xFF141418),
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
internal fun PuckActionPickerDialog(
    context: Context,
    prefs: SharedPreferences,
    targetPrefKey: String,
    slotTitle: String,
    accentColor: Color,
    textDim: Color,
    onBound: () -> Unit,
    onDismiss: () -> Unit
) {
    val installedApps = remember {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        pm.queryIntentActivities(mainIntent, 0)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = try { info.loadLabel(pm).toString() } catch (_: Exception) { pkg }
                label to pkg
            }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Bind Action: $slotTitle",
                fontWeight = FontWeight.Bold,
                color = accentColor,
                fontSize = 15.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "ACTIONS",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentColor
                )
                for (act in OverlayActionRegistry.BUILT_IN_ACTIONS) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1C1C22))
                            .clickable {
                                prefs.edit().putString(targetPrefKey, act.id).apply()
                                onBound()
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${act.shortGlyph}  ${act.label}",
                            fontSize = 12.sp,
                            color = Color.White,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = act.category,
                            fontSize = 10.sp,
                            color = textDim
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "INSTALLED APPS",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentColor
                )
                for ((appLabel, pkg) in installedApps) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1C1C22))
                            .clickable {
                                prefs.edit().putString(targetPrefKey, "${OverlayActionRegistry.APP_PREFIX}$pkg").apply()
                                onBound()
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = appLabel,
                            fontSize = 12.sp,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = textDim)
            }
        },
        containerColor = Color(0xFF141418),
        shape = RoundedCornerShape(16.dp)
    )
}

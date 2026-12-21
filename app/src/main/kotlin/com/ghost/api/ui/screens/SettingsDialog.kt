package com.ghost.api.ui.screens

import android.app.Activity
import android.content.ComponentName
import kotlinx.coroutines.launch
import android.content.Context
import android.content.Intent
import com.ghost.api.billing.BillingManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.ghost.api.BuildConfig
import com.ghost.api.Constants
import com.ghost.api.GemmaAccessibilityService
import com.ghost.api.GemmaNotificationListener
import com.ghost.api.GemmaService
import com.ghost.api.hardware.HardwareToggleReceiver
import com.ghost.api.ui.EdgeLightsManager
import com.ghost.api.ui.OverlayActionRegistry

@Composable
fun SettingsDialog(
    onDismiss: () -> Unit,
    onShowDiaryHistory: () -> Unit = {},
    gemmaService: GemmaService?
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE) }

    var edgeLightsEnabled by remember { mutableStateOf(EdgeLightsManager.isShowing) }
    var edgeLightsStyle by remember { mutableStateOf(prefs.getString(Constants.PREF_EDGE_LIGHT_STYLE, Constants.EDGE_STYLE_BARS) ?: Constants.EDGE_STYLE_BARS) }

    var passiveTtsEnabled by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_PASSIVE_TTS, true)) }
    var barkBattery by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_BARK_BATTERY, true)) }
    var barkPower by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_BARK_POWER, true)) }
    var barkMotion by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_BARK_MOTION, true)) }
    var barkPresence by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_BARK_PRESENCE, true)) }
    var barkPeripherals by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_BARK_PERIPHERALS, true)) }
    var barkThermal by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_BARK_THERMAL, true)) }
    var barkNotifs by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_BARK_NOTIFS, true)) }
    var showPassiveCuesSubmenu by remember { mutableStateOf(false) }
    var showPuckConfigDialog by remember { mutableStateOf(false) }
    var showDiaryHistoryDialog by remember { mutableStateOf(false) }

    var hyperPucksEnabled by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_HYPER_PUCKS_ENABLED, true)) }
    var diaryActive by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_AUTONOMOUS_DIARY, false)) }
    var diarySyncCalendar by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_DIARY_SYNC_CALENDAR, false)) }
    var diaryCadence by remember { mutableStateOf(prefs.getString(Constants.PREF_DIARY_CADENCE, "3") ?: "3") }

    var puckSpreadScale by remember { mutableStateOf(prefs.getFloat(Constants.PREF_PUCK_SPREAD_SCALE, 1.0f)) }
    var puckVerticalOffsetDp by remember { mutableStateOf(prefs.getInt(Constants.PREF_PUCK_VERTICAL_OFFSET_DP, 0)) }
    var selectedConfigPuck by remember { mutableStateOf(OverlayActionRegistry.PuckId.CENTER) }
    var activePickerSlot by remember { mutableStateOf<Pair<String, String>?>(null) } // prefKey to title
    var bindingRefreshTick by remember { mutableStateOf(0) }

    var isOperatorTier by remember { mutableStateOf(Constants.isOperatorTier(prefs)) }
    var ttsEnabled by remember { mutableStateOf(prefs.getBoolean(Constants.PREF_TTS_ENABLED, true)) }
    var backend by remember { mutableStateOf(prefs.getString(Constants.PREF_USER_BACKEND, "AUTO") ?: "AUTO") }
    val isEngineActive = backend != "OFF"
    val hardwareTier = remember { Constants.resolveHardwareModelTier(context) }
    val is8GbDevice = remember { hardwareTier == "E2B" }
    var selectedModel by remember { mutableStateOf(prefs.getString(Constants.PREF_SELECTED_MODEL, hardwareTier) ?: hardwareTier) }
    var visualizerPreset by remember { mutableStateOf(prefs.getString(Constants.PREF_VISUALIZER_PRESET, "OPTION_A") ?: "OPTION_A") }
    var summonMethod by remember { mutableStateOf(prefs.getString(Constants.PREF_SUMMON_METHOD, Constants.SUMMON_METHOD_BOTH) ?: Constants.SUMMON_METHOD_BOTH) }

    val tokenManager = remember { com.ghost.api.logic.HFTokenManager(context) }
    var geminiKey by remember { mutableStateOf(tokenManager.getGeminiKey() ?: "") }
    var showGeminiKey by remember { mutableStateOf(false) }
    var geminiSearchGrounding by remember { mutableStateOf(prefs.getBoolean("gemini_search_grounding", true)) }
    val expandedSections = remember { mutableStateMapOf<String, Boolean>() }
    fun isSectionExpanded(title: String): Boolean = expandedSections[title] == true
    fun toggleSection(title: String) {
        expandedSections[title] = !isSectionExpanded(title)
    }

    val accentColor = Color(0xFF8BB4F6)
    val cardBg = Color(0xFF141418)
    val surfaceBg = Color(0xFF0E0E12)
    val dividerColor = Color(0x1AFFFFFF)
    val textDim = Color(0x99FFFFFF)

    val cn = remember { ComponentName(context, GemmaNotificationListener::class.java) }
    val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
    val isNotifGranted = flat != null && flat.contains(cn.flattenToString())
    val isOverlayGranted = Settings.canDrawOverlays(context)
    val accessCn = remember { ComponentName(context, GemmaAccessibilityService::class.java) }
    val enabledServices = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    val isAccessibilityGranted = enabledServices != null && enabledServices.contains(accessCn.flattenToString())

    var showOperatorUnlockDialog by remember { mutableStateOf(false) }
    var showAccessibilityDisclosureDialog by remember { mutableStateOf(false) }

    val billingManager = remember { BillingManager.create(context) }
    val billingPrice by billingManager.formattedPrice.collectAsState()
    val billingPurchased by billingManager.isOperatorPurchased.collectAsState()

    DisposableEffect(billingManager) {
        billingManager.startConnection()
        onDispose {
            billingManager.destroy()
        }
    }

    LaunchedEffect(billingPurchased) {
        if (billingPurchased) {
            isOperatorTier = true
        }
    }

    if (showOperatorUnlockDialog && BuildConfig.SHOW_OPERATOR_PASS_PAYWALL) {
        OperatorUnlockDialog(
            context = context,
            billingPrice = billingPrice,
            billingManager = billingManager,
            onDismiss = { showOperatorUnlockDialog = false }
        )
    }

    if (showAccessibilityDisclosureDialog) {
        AccessibilityDisclosureDialog(
            context = context,
            onDismiss = { showAccessibilityDisclosureDialog = false }
        )
    }

    if (showPassiveCuesSubmenu) {
        PassiveCuesSubmenuDialog(
            prefs = prefs,
            barkPower = barkPower,
            onBarkPowerChange = { barkPower = it },
            barkBattery = barkBattery,
            onBarkBatteryChange = { barkBattery = it },
            barkMotion = barkMotion,
            onBarkMotionChange = { barkMotion = it },
            barkPresence = barkPresence,
            onBarkPresenceChange = { barkPresence = it },
            barkPeripherals = barkPeripherals,
            onBarkPeripheralsChange = { barkPeripherals = it },
            barkThermal = barkThermal,
            onBarkThermalChange = { barkThermal = it },
            barkNotifs = barkNotifs,
            onBarkNotifsChange = { barkNotifs = it },
            onDismiss = { showPassiveCuesSubmenu = false }
        )
    }

    if (showDiaryHistoryDialog) {
        DiaryHistoryDialog(
            context = context,
            gemmaService = gemmaService,
            accentColor = accentColor,
            textDim = textDim,
            onDismiss = { showDiaryHistoryDialog = false }
        )
    }

    if (showPuckConfigDialog) {
        PuckConfigDialog(
            context = context,
            prefs = prefs,
            accentColor = accentColor,
            dividerColor = dividerColor,
            textDim = textDim,
            bindingRefreshTick = bindingRefreshTick,
            onBindingRefreshTickIncrement = { bindingRefreshTick++ },
            selectedConfigPuck = selectedConfigPuck,
            onSelectedConfigPuckChange = { selectedConfigPuck = it },
            puckSpreadScale = puckSpreadScale,
            onPuckSpreadScaleChange = { puckSpreadScale = it },
            puckVerticalOffsetDp = puckVerticalOffsetDp,
            onPuckVerticalOffsetDpChange = { puckVerticalOffsetDp = it },
            onOpenSlotPicker = { activePickerSlot = it },
            onDismiss = { showPuckConfigDialog = false }
        )
    }

    activePickerSlot?.let { (targetPrefKey, slotTitle) ->
        PuckActionPickerDialog(
            context = context,
            prefs = prefs,
            targetPrefKey = targetPrefKey,
            slotTitle = slotTitle,
            accentColor = accentColor,
            textDim = textDim,
            onBound = {
                bindingRefreshTick++
                activePickerSlot = null
            },
            onDismiss = { activePickerSlot = null }
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xCC000000))
                .padding(horizontal = 16.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 500.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .border(1.dp, Color(0x338BB4F6), RoundedCornerShape(24.dp)),
                color = surfaceBg,
                shadowElevation = 16.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp)
                ) {
                    // Title Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "✧ Settings",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentColor,
                            letterSpacing = 0.5.sp
                        )
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(32.dp)
                                .background(Color(0x1AFFFFFF), CircleShape)
                        ) {
                            Text(text = "✕", color = Color.White, fontSize = 14.sp)
                        }
                    }

                    HorizontalDivider(color = dividerColor, thickness = 1.dp)

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(vertical = 12.dp)
                    ) {
                        // 1. === Α·Ω · Inference Engine (Alpha: Model Core, Omega: Backend) ===
                        item {
                            SettingsSectionHeader(
                                title = "Α·Ω · Inference Engine",
                                isExpanded = isSectionExpanded("Inference Engine"),
                                onToggle = { toggleSection("Inference Engine") }
                            )
                        }
                        if (isSectionExpanded("Inference Engine")) {
                            item {
                            Column(modifier = Modifier.padding(bottom = 14.dp)) {
                                val ramGb = Constants.getDeviceRamGb(context)
                                val isEchoDevice = Constants.isEchoOnlyDevice(context)
                                val coreTitle = when {
                                    selectedModel.equals("ECHO", ignoreCase = true) || isEchoDevice -> "Echo Spine • Zero-LLM Mode"
                                    is8GbDevice -> "Gemma 4 E2B • 8GB Compact"
                                    ramGb >= 20.0 -> "Gemma 4 E4B • 24GB Extreme"
                                    ramGb >= 14.5 -> "Gemma 4 E4B • 16GB Ultra"
                                    else -> "Gemma 4 E4B • 12GB Frontier"
                                }
                                val coreSubtitle = when {
                                    isEchoDevice -> "Spinal cord reflexes & sensors (<=4GB Hardware Locked)"
                                    selectedModel.equals("ECHO", ignoreCase = true) -> "Spinal cord reflexes, clock, sensors & offline QR (0 MB LLM)"
                                    is8GbDevice -> "5,120 token dialogue runway (Hardware Locked)"
                                    ramGb >= 20.0 -> "10,240 token massive runway (MTP Speculative Decoding)"
                                    ramGb >= 14.5 -> "8,192 token extended runway (MTP Speculative Decoding)"
                                    else -> "6,144 token dialogue runway (MTP Speculative Decoding)"
                                }

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(cardBg)
                                        .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 14.dp, vertical = 12.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Text(
                                            text = if (selectedModel.equals("ECHO", ignoreCase = true) || isEchoDevice || is8GbDevice) "⚡" else "🧠",
                                            fontSize = 22.sp
                                        )
                                        Column {
                                            Text(
                                                text = coreTitle,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = Color.White
                                            )
                                            Text(
                                                text = coreSubtitle,
                                                fontSize = 11.sp,
                                                color = textDim
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Column {
                                Text(
                                    text = "Α · Model Architecture & Weights",
                                    fontSize = 12.sp,
                                    color = textDim,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    val isEchoDevice = Constants.isEchoOnlyDevice(context)
                                    val models = listOf(
                                        "E4B" to "E4B (3.4GB)",
                                        "E2B" to "E2B (1.7GB)",
                                        "ECHO" to "ECHO (Spine)"
                                    )
                                    for ((mCore, label) in models) {
                                        val isSelected = selectedModel.equals(mCore, ignoreCase = true)
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (isSelected) accentColor else cardBg)
                                                .clickable {
                                                    if (isEchoDevice && mCore != "ECHO") {
                                                        com.ghost.api.ui.GhostHudDispatcher.show(context, "Requires >=6GB RAM (Hardware locked to ECHO)")
                                                        return@clickable
                                                    }
                                                    if (mCore == "E4B" && is8GbDevice) {
                                                        com.ghost.api.ui.GhostHudDispatcher.show(context, "E4B requires >=12GB RAM (Hardware locked to E2B)")
                                                        return@clickable
                                                    }
                                                    selectedModel = mCore
                                                    prefs.edit().putString(Constants.PREF_SELECTED_MODEL, mCore).apply()
                                                    val svc = gemmaService ?: GemmaService.instance
                                                    if (svc != null) {
                                                        svc.reloadWithModel(mCore)
                                                    } else {
                                                        com.ghost.api.ui.GhostHudDispatcher.show(context, "Active model core: $mCore")
                                                    }
                                                }
                                                .padding(vertical = 10.dp, horizontal = 4.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = label,
                                                fontSize = 11.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isSelected) Color.Black else Color.White,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Column {
                                Text(
                                    text = "Ω · Active Hardware Acceleration",
                                    fontSize = 12.sp,
                                    color = textDim,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    val backends = listOf("AUTO", "CPU", "GPU", "OFF")
                                    for (b in backends) {
                                        val isSelected = backend == b
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (isSelected) accentColor else cardBg)
                                                .clickable {
                                                    backend = b
                                                    prefs.edit().putString(Constants.PREF_USER_BACKEND, b).apply()
                                                    val svc = gemmaService ?: GemmaService.instance
                                                    if (svc != null) {
                                                        svc.reloadWithBackend(b)
                                                    } else {
                                                        com.ghost.api.ui.GhostHudDispatcher.show(context, "Backend set to $b")
                                                    }
                                                }
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = b,
                                                fontSize = 12.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isSelected) Color.Black else Color.White
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            var activeLoraPath by remember {
                                mutableStateOf(prefs.getString(Constants.PREF_ACTIVE_LORA_PATH, null))
                            }
                            var loraScanTick by remember { mutableStateOf(0) }
                            val discoveredLoras = remember(loraScanTick) {
                                com.ghost.api.logic.LoraManager.discoverLocalLoras(context)
                                    .filter { !it.isAudio }
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(cardBg)
                                    .padding(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "LoRA Cartridge (Hot-Swap)",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White
                                    )
                                    Text(
                                        text = "↻ Rescan",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accentColor,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { loraScanTick++ }
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Text(
                                    text = "Drop .tflite / .lora adapters into Documents/GHOST/loras/ to hot-swap without reloading the base model.",
                                    fontSize = 11.sp,
                                    color = textDim,
                                    lineHeight = 14.sp,
                                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
                                )

                                // Base (None) option
                                val isBaseSelected = activeLoraPath.isNullOrBlank()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isBaseSelected) accentColor.copy(alpha = 0.22f) else Color(0xFF1A1D24))
                                        .border(
                                            1.dp,
                                            if (isBaseSelected) accentColor else Color(0x22FFFFFF),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable {
                                            activeLoraPath = null
                                            val svc = gemmaService ?: GemmaService.instance
                                            if (svc != null) {
                                                svc.applyLoraSelection(null)
                                            } else {
                                                prefs.edit().remove(Constants.PREF_ACTIVE_LORA_PATH).apply()
                                                com.ghost.api.ui.GhostHudDispatcher.show(context, "Base model active (No LoRA) 🧠")
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Base Weights (No LoRA)",
                                        fontSize = 12.sp,
                                        fontWeight = if (isBaseSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isBaseSelected) Color.White else Color(0xCCFFFFFF)
                                    )
                                    if (isBaseSelected) {
                                        Text("ACTIVE", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accentColor)
                                    }
                                }

                                for (cartridge in discoveredLoras) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    val isSel = activeLoraPath == cartridge.path
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (isSel) accentColor.copy(alpha = 0.22f) else Color(0xFF1A1D24))
                                            .border(
                                                1.dp,
                                                if (isSel) accentColor else Color(0x22FFFFFF),
                                                RoundedCornerShape(8.dp)
                                            )
                                            .clickable {
                                                activeLoraPath = cartridge.path
                                                val svc = gemmaService ?: GemmaService.instance
                                                if (svc != null) {
                                                    svc.applyLoraSelection(cartridge.path)
                                                } else {
                                                    prefs.edit().putString(Constants.PREF_ACTIVE_LORA_PATH, cartridge.path).apply()
                                                    com.ghost.api.ui.GhostHudDispatcher.show(context, "LoRA queued: ${cartridge.displayName}")
                                                }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = cartridge.displayName,
                                            fontSize = 12.sp,
                                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                            color = if (isSel) Color.White else Color(0xCCFFFFFF),
                                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = com.ghost.api.logic.LoraManager.formatSizeMb(cartridge.sizeBytes),
                                            fontSize = 10.sp,
                                            color = if (isSel) accentColor else textDim
                                        )
                                    }
                                }
                            }
                        }
                        item {
                            val sidecarScope = rememberCoroutineScope()
                            var sidecarActive by remember { mutableStateOf(com.ghost.api.logic.EmbeddingSidecar.isNeuralSidecarActive()) }
                            var sidecarProgress by remember { mutableStateOf<String?>(null) }
                            val sidecarSubtitle = when {
                                sidecarProgress != null -> sidecarProgress!!
                                sidecarActive -> "Active: ${com.ghost.api.logic.EmbeddingSidecar.activeSidecarLabel()}"
                                else -> "Using 0 MB Hash-256 fallback • Tap to download 109 MB Gecko-110M (Apache 2.0)"
                            }
                            SettingsActionCard(
                                title = "Neural Embedding Sidecar",
                                subtitle = sidecarSubtitle,
                                onClick = {
                                    if (sidecarActive) {
                                        com.ghost.api.ui.GhostHudDispatcher.show(
                                            context,
                                            "${com.ghost.api.logic.EmbeddingSidecar.activeSidecarLabel()} active"
                                        )
                                        return@SettingsActionCard
                                    }
                                    if (com.ghost.api.logic.EmbeddingSidecar.isDownloadingSidecar) {
                                        com.ghost.api.ui.GhostHudDispatcher.show(context, sidecarProgress ?: "Download in progress...")
                                        return@SettingsActionCard
                                    }
                                    sidecarScope.launch {
                                        com.ghost.api.ui.GhostHudDispatcher.show(context, "Downloading Gecko-110M sidecar (109 MB)...")
                                        val ok = com.ghost.api.logic.EmbeddingSidecar.downloadAndActivateSidecar(context) { status ->
                                            sidecarProgress = status
                                        }
                                        sidecarActive = ok || com.ghost.api.logic.EmbeddingSidecar.isNeuralSidecarActive()
                                        sidecarProgress = null
                                        val err = com.ghost.api.logic.EmbeddingSidecar.lastErrorMessage
                                        com.ghost.api.ui.GhostHudDispatcher.show(
                                            context,
                                            if (sidecarActive) {
                                                "${com.ghost.api.logic.EmbeddingSidecar.activeSidecarLabel()} mounted 🧠"
                                            } else {
                                                "Sidecar failed${if (err != null) ": $err" else " (hash fallback active)"}"
                                            }
                                        )
                                    }
                                }
                            )
                        }
                        }

                        // 2. === Ξ·Ι · Live Wallpapers & Visualisers (The Twins: Wallpaper & Edge Lights) ===
                        item {
                            SettingsSectionHeader(
                                title = "Ξ·Ι · Live Wallpapers & Visualisers",
                                isExpanded = isSectionExpanded("Live Wallpapers & Visualisers"),
                                onToggle = { toggleSection("Live Wallpapers & Visualisers") }
                            )
                        }
                        if (isSectionExpanded("Live Wallpapers & Visualisers")) {
                        item {
                            Column {
                                Text(
                                    text = "Live Wallpapers",
                                    fontSize = 12.sp,
                                    color = textDim,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    val rows = if (BuildConfig.FEATURE_LOCKED_SKINS) {
                                        listOf(
                                            listOf(
                                                "OPTION_A" to "Radial",
                                                "OPTION_B" to "Hexagonal"
                                            ),
                                            listOf(
                                                "OPTION_C" to "Prismatic",
                                                "OPTION_D" to "Cuboid"
                                            )
                                        )
                                    } else {
                                        listOf(
                                            listOf(
                                                "OPTION_A" to "Radial (Default)"
                                            )
                                        )
                                    }
                                    for (presetRow in rows) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            for ((key, label) in presetRow) {
                                                val isSelected = visualizerPreset == key
                                                val isLocked = key != "OPTION_A" && !isOperatorTier
                                                val displayLabel = if (isLocked) "$label 🔒" else label
                                                Box(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(
                                                            when {
                                                                isSelected -> accentColor
                                                                isLocked -> cardBg.copy(alpha = 0.5f)
                                                                else -> cardBg
                                                            }
                                                        )
                                                        .border(
                                                            width = 1.dp,
                                                            color = if (isLocked) Color(0x15FFFFFF) else Color(0x33FFFFFF),
                                                            shape = RoundedCornerShape(8.dp)
                                                        )
                                                        .clickable {
                                                            if (isLocked) {
                                                                com.ghost.api.ui.GhostHudDispatcher.show(context, "Operator Pass ($billingPrice 🦕💭💸) required to unlock $label geometry")
                                                            } else {
                                                                visualizerPreset = key
                                                                prefs.edit().putString(Constants.PREF_VISUALIZER_PRESET, key).apply()
                                                                com.ghost.api.ui.GhostHudDispatcher.show(context, "Visualizer geometry set to $label")
                                                            }
                                                        }
                                                        .padding(vertical = 10.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = displayLabel,
                                                        fontSize = 12.sp,
                                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                        color = when {
                                                            isSelected -> Color.Black
                                                            isLocked -> textDim.copy(alpha = 0.6f)
                                                            else -> Color.White
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            SettingsActionCard(
                                title = "Set Live Wallpaper",
                                subtitle = "Apply GHOST avatar visualizer to home / lock screen",
                                onClick = {
                                    context.sendBroadcast(
                                        Intent(context, HardwareToggleReceiver::class.java).apply {
                                            action = "com.ghost.api.ACTION_SET_AVATAR_WALLPAPER"
                                        }
                                    )
                                }
                            )
                        }
                        item {
                            SettingsToggleRow(
                                title = "Edge Lights",
                                subtitle = "Ambient audio equaliser",
                                checked = edgeLightsEnabled,
                                onCheckedChange = { checked ->
                                    edgeLightsEnabled = checked
                                    if (checked) {
                                        EdgeLightsManager.show(context)
                                    } else {
                                        EdgeLightsManager.hide(context)
                                    }
                                    val status = if (EdgeLightsManager.isShowing) "ON" else "OFF"
                                    com.ghost.api.ui.GhostHudDispatcher.show(context, "Edge Lights $status")
                                }
                            )
                        }
                        if (edgeLightsEnabled) {
                            item {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp, vertical = 6.dp)
                                        .background(cardBg, RoundedCornerShape(12.dp))
                                        .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(12.dp))
                                        .padding(12.dp)
                                ) {
                                    Text(
                                        text = "Edge Light Style",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        modifier = Modifier.padding(bottom = 8.dp)
                                    )
                                    val styles = if (BuildConfig.FEATURE_LOCKED_SKINS) {
                                        listOf(
                                            Constants.EDGE_STYLE_BARS to "I",
                                            Constants.EDGE_STYLE_BOOM to "II",
                                            Constants.EDGE_STYLE_HEX to "III",
                                            Constants.EDGE_STYLE_WIREFRAME to "IV"
                                        )
                                    } else {
                                        listOf(
                                            Constants.EDGE_STYLE_BARS to "Style I (Default)"
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        for ((key, label) in styles) {
                                            val isSelected = edgeLightsStyle == key
                                            val isLocked = key != Constants.EDGE_STYLE_BARS && !isOperatorTier
                                            val displayLabel = if (isLocked) "$label 🔒" else label
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(
                                                        when {
                                                            isSelected -> accentColor
                                                            isLocked -> Color(0x0DFFFFFF)
                                                            else -> Color(0x1AFFFFFF)
                                                        }
                                                    )
                                                    .border(
                                                        width = 1.dp,
                                                        color = if (isLocked) Color(0x11FFFFFF) else Color(0x22FFFFFF),
                                                        shape = RoundedCornerShape(8.dp)
                                                    )
                                                    .clickable {
                                                        if (isLocked) {
                                                            com.ghost.api.ui.GhostHudDispatcher.show(context, "Operator Pass ($billingPrice 🦕💭💸) required for Edge Style $label")
                                                        } else {
                                                            edgeLightsStyle = key
                                                            prefs.edit().putString(Constants.PREF_EDGE_LIGHT_STYLE, key).apply()
                                                            EdgeLightsManager.invalidate()
                                                        }
                                                    }
                                                    .padding(vertical = 8.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = displayLabel,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                    color = when {
                                                        isSelected -> Color.Black
                                                        isLocked -> textDim.copy(alpha = 0.6f)
                                                        else -> Color.White
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        }

                        // === Summon & Gesture Controls ===
                        item {
                            SettingsSectionHeader(
                                title = "Δ · Summon & Gesture Controls",
                                isExpanded = isSectionExpanded("Summon & Gesture Controls"),
                                onToggle = { toggleSection("Summon & Gesture Controls") }
                            )
                        }
                        if (isSectionExpanded("Summon & Gesture Controls")) {
                            item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 4.dp)
                                    .background(cardBg, RoundedCornerShape(12.dp))
                                    .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(12.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Summon Method",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Text(
                                    text = "Choose how GHOST is summoned onto the screen",
                                    fontSize = 11.sp,
                                    color = textDim
                                )
                                val summonOptions = listOf(
                                    Constants.SUMMON_METHOD_SHAKE to "Shake",
                                    Constants.SUMMON_METHOD_EDGE_NUB to "Edge Nub",
                                    Constants.SUMMON_METHOD_BOTH to "Both",
                                    Constants.SUMMON_METHOD_OFF to "Off"
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    for ((key, label) in summonOptions) {
                                        val isSelected = summonMethod == key
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (isSelected) accentColor else Color(0x1AFFFFFF))
                                                .clickable {
                                                    summonMethod = key
                                                    prefs.edit().putString(Constants.PREF_SUMMON_METHOD, key).apply()
                                                    val svc = gemmaService ?: GemmaService.instance
                                                    svc?.updateSummonControls()
                                                    val desc = when (key) {
                                                        Constants.SUMMON_METHOD_SHAKE -> "Phone shake active 📳"
                                                        Constants.SUMMON_METHOD_EDGE_NUB -> "Edge summon nub active 🎚️"
                                                        Constants.SUMMON_METHOD_BOTH -> "Shake & Edge summon nub active ✨"
                                                        else -> "Overlay summoning disabled 🚫"
                                                    }
                                                    com.ghost.api.ui.GhostHudDispatcher.show(context, desc)
                                                }
                                                .padding(vertical = 10.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = label,
                                                fontSize = 12.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isSelected) Color.Black else Color.White
                                            )
                                        }
                                    }
                                }

                                // Master Hyper Pucks Toggle
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF1C1C22))
                                        .clickable {
                                            val next = !hyperPucksEnabled
                                            hyperPucksEnabled = next
                                            prefs.edit().putBoolean(Constants.PREF_HYPER_PUCKS_ENABLED, next).apply()
                                            com.ghost.api.ui.GhostHudDispatcher.show(context, if (next) "Radial Menu enabled" else "Radial Menu disabled")
                                        }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            text = "Radial Menu",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = Color.White
                                        )
                                        Text(
                                            text = "6 floating directional shortcuts around the input bar",
                                            fontSize = 10.sp,
                                            color = textDim
                                        )
                                    }
                                    Switch(
                                        checked = hyperPucksEnabled,
                                        onCheckedChange = { checked ->
                                            hyperPucksEnabled = checked
                                            prefs.edit().putBoolean(Constants.PREF_HYPER_PUCKS_ENABLED, checked).apply()
                                            com.ghost.api.ui.GhostHudDispatcher.show(context, if (checked) "Radial Menu enabled" else "Radial Menu disabled")
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = accentColor,
                                            checkedTrackColor = Color(0xFF334B77)
                                        )
                                    )
                                }

                                // Radial Menu Configurator Button
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF1C1C22))
                                        .clickable { showPuckConfigDialog = true }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Customize Radial Shortcuts & Position",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accentColor
                                    )
                                    Text(text = "✧", fontSize = 14.sp, color = accentColor)
                                }
                            }
                        }
                        }

                        // 3. === Voice & Speech ===
                        item {
                            SettingsSectionHeader(
                                title = "Θ · Voice & Speech",
                                isExpanded = isSectionExpanded("Voice & Speech"),
                                onToggle = { toggleSection("Voice & Speech") }
                            )
                        }
                        if (isSectionExpanded("Voice & Speech")) {
                            item {
                            SettingsToggleRow(
                                title = "Direct Voice Output",
                                subtitle = "Speaks aloud responses to your direct messages and commands",
                                checked = ttsEnabled,
                                onCheckedChange = { checked ->
                                    ttsEnabled = checked
                                    prefs.edit().putBoolean(Constants.PREF_TTS_ENABLED, checked).apply()
                                    val svc = gemmaService ?: GemmaService.instance
                                    svc?.ttsManager?.isTtsEnabled = checked
                                    if (!checked) svc?.ttsManager?.stop()
                                    com.ghost.api.ui.GhostHudDispatcher.show(context, if (checked) "Direct voice enabled" else "Direct voice muted")
                                }
                            )
                        }
                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF141418))
                                    .padding(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text(
                                            text = "GPP Voice Cues",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = Color.White
                                        )
                                        Text(
                                            text = "Spoken notifications, battery alerts, and device reactions",
                                            fontSize = 11.sp,
                                            color = Color(0x99FFFFFF),
                                            lineHeight = 15.sp
                                        )
                                    }
                                    Switch(
                                        checked = passiveTtsEnabled,
                                        onCheckedChange = { checked ->
                                            passiveTtsEnabled = checked
                                            prefs.edit().putBoolean(Constants.PREF_PASSIVE_TTS, checked).apply()
                                            com.ghost.api.ui.GhostHudDispatcher.show(context, if (checked) "GPP voice cues enabled" else "GPP voice cues disabled")
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color(0xFF8BB4F6),
                                            checkedTrackColor = Color(0xFF334B77),
                                            uncheckedThumbColor = Color(0xFF666666),
                                            uncheckedTrackColor = Color(0xFF222222)
                                        )
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF1C1C22))
                                        .clickable { showPassiveCuesSubmenu = true }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Customize GPP Reflexes",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color(0xFF8BB4F6)
                                    )
                                    Text(
                                        text = "⚙️",
                                        fontSize = 14.sp
                                    )
                                }
                            }
                        }
                        }

                        // 4. === Cloud Reasoning & Search Grounding ===
                        item {
                            SettingsSectionHeader(
                                title = "Γ · Cloud Reasoning & Search Grounding",
                                isExpanded = isSectionExpanded("Cloud Reasoning & Search Grounding"),
                                onToggle = { toggleSection("Cloud Reasoning & Search Grounding") }
                            )
                        }
                        if (isSectionExpanded("Cloud Reasoning & Search Grounding")) {
                            // 5A. Direct Pipe: ✦ Gemini ("Mum")
                            item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 4.dp)
                                    .background(cardBg, RoundedCornerShape(12.dp))
                                    .border(1.dp, if (geminiKey.isNotBlank()) Color(0x664CAF50) else Color(0x338BB4F6), RoundedCornerShape(12.dp))
                                    .padding(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "✦ Gemini (Google)",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                        Text(
                                            text = "Cloud Reasoning & Synthesis • 1M Context",
                                            fontSize = 11.sp,
                                            color = textDim
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (geminiKey.isNotBlank()) Color(0x334CAF50) else Color(0x1AFFFFFF))
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = if (geminiKey.isNotBlank()) "● Direct Pipe" else "○ Key Needed",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (geminiKey.isNotBlank()) Color(0xFF4CAF50) else Color(0x88FFFFFF)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                OutlinedTextField(
                                    value = geminiKey,
                                    onValueChange = { geminiKey = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = { Text("Google AI Studio API Key", fontSize = 12.sp, color = Color(0x66FFFFFF)) },
                                    singleLine = true,
                                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = Color.White),
                                    visualTransformation = if (showGeminiKey) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                                    trailingIcon = {
                                        Text(
                                            text = if (showGeminiKey) "Hide" else "Show",
                                            fontSize = 11.sp,
                                            color = accentColor,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .clickable { showGeminiKey = !showGeminiKey }
                                                .padding(horizontal = 8.dp)
                                        )
                                    },
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = accentColor,
                                        unfocusedBorderColor = Color(0x33FFFFFF),
                                        cursorColor = accentColor
                                    ),
                                    shape = RoundedCornerShape(8.dp)
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Get Free Key ↗",
                                        fontSize = 11.sp,
                                        color = accentColor,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clickable {
                                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))
                                                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                context.startActivity(intent)
                                            }
                                            .padding(vertical = 4.dp)
                                    )
                                    Button(
                                        onClick = {
                                            tokenManager.setGeminiKey(geminiKey)
                                            com.ghost.api.ui.GhostHudDispatcher.show(context, if (geminiKey.isNotBlank()) "Gemini API Key Saved!" else "Key Cleared")
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                    ) {
                                        Text("Save Key", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                // Google Search Grounding toggle
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0x1A8BB4F6))
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Live Google Search Grounding",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
                                        )
                                        Text(
                                            text = "Real-time Google search grounding for live web knowledge",
                                            fontSize = 10.sp,
                                            color = textDim
                                        )
                                    }
                                    Switch(
                                        checked = geminiSearchGrounding,
                                        onCheckedChange = { checked ->
                                            geminiSearchGrounding = checked
                                            prefs.edit().putBoolean("gemini_search_grounding", checked).apply()
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color.Black,
                                            checkedTrackColor = accentColor
                                        )
                                    )
                                }
                            }
                        }
                        }

                        // 6. === Ε · Autonomous Diary & Memory (Epsilon) ===
                        item {
                            SettingsSectionHeader(
                                title = "Ε · Autonomous Diary & Memory",
                                isExpanded = isSectionExpanded("Autonomous Diary"),
                                onToggle = { toggleSection("Autonomous Diary") }
                            )
                        }
                        if (isSectionExpanded("Autonomous Diary")) {
                            item {
                            SettingsToggleRow(
                                title = "Autonomous Reflections",
                                subtitle = if (isEngineActive) {
                                    "Log episodic memory entries via background alarms"
                                } else {
                                    "Log episodic memory entries via background alarms (Engine is currently OFF)"
                                },
                                checked = diaryActive,
                                enabled = isEngineActive,
                                onCheckedChange = { checked ->
                                    diaryActive = checked
                                    prefs.edit().putBoolean(Constants.PREF_AUTONOMOUS_DIARY, checked).apply()
                                    if (checked) {
                                        com.ghost.api.GemmaService.instance?.scheduleNextDiaryAlarm(forceReschedule = true)
                                        com.ghost.api.ui.GhostHudDispatcher.show(context, "Autonomous diary enabled")
                                    } else {
                                        com.ghost.api.GemmaService.instance?.cancelDiaryAlarm()
                                        com.ghost.api.ui.GhostHudDispatcher.show(context, "Autonomous diary paused")
                                    }
                                }
                            )
                        }
                        item {
                            SettingsToggleRow(
                                title = "Device Calendar Integration",
                                subtitle = if (!isEngineActive) {
                                    "Calendar sync paused (Engine is currently OFF)"
                                } else if (diarySyncCalendar) {
                                    "Google Calendar sync ACTIVE: Reflections mirror as Δ 👾 ∇ calendar blocks."
                                } else {
                                    "In-app PRIVATE: Reflections stay strictly in local database with FIFO eviction (last 25 entries)."
                                },
                                checked = diarySyncCalendar,
                                enabled = isEngineActive,
                                onCheckedChange = { checked ->
                                    diarySyncCalendar = checked
                                    prefs.edit().putBoolean(Constants.PREF_DIARY_SYNC_CALENDAR, checked).apply()
                                    val msg = if (checked) "Calendar sync enabled (Δ 👾 ∇)" else "In-app private mode (FIFO 25)"
                                    com.ghost.api.ui.GhostHudDispatcher.show(context, msg)
                                }
                            )
                        }
                        item {
                            AnimatedVisibility(visible = diaryActive && isEngineActive) {
                                Column(modifier = Modifier.padding(top = 4.dp)) {
                                    Text(
                                        text = "Reflection Cadence",
                                        fontSize = 12.sp,
                                        color = textDim,
                                        modifier = Modifier.padding(bottom = 8.dp)
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        val cadences = listOf("1H" to "1", "3H" to "3", "6H" to "6", "12H" to "12", "24H" to "24")
                                        for ((label, value) in cadences) {
                                            val isSelected = diaryCadence == value
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (isSelected) accentColor else cardBg)
                                                    .clickable {
                                                        diaryCadence = value
                                                        prefs.edit().putString(Constants.PREF_DIARY_CADENCE, value).apply()
                                                        if (diaryActive) {
                                                            com.ghost.api.GemmaService.instance?.scheduleNextDiaryAlarm(forceReschedule = true)
                                                        }
                                                        com.ghost.api.ui.GhostHudDispatcher.show(context, "Cadence set to $label")
                                                    }
                                                    .padding(vertical = 8.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = label,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (isSelected) Color.Black else Color.White
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                            item {
                                SettingsActionCard(
                                    title = "View Diary History",
                                    subtitle = "Inspect recent episodic memory logs",
                                    onClick = {
                                        showDiaryHistoryDialog = true
                                        onShowDiaryHistory()
                                    }
                                )
                            }
                        }

                    // === Permissions & Access ===
                    if (!isNotifGranted || !isOverlayGranted || !isAccessibilityGranted) {
                        item {
                            SettingsSectionHeader(
                                title = "Required System Access",
                                isExpanded = isSectionExpanded("Required System Access"),
                                onToggle = { toggleSection("Required System Access") }
                            )
                        }
                        if (isSectionExpanded("Required System Access")) {
                            if (!isAccessibilityGranted) {
                                item {
                                    SettingsActionCard(
                                        title = "Grant Accessibility Service",
                                        subtitle = "Required for active agent app awareness & dynamic avatar reactivity",
                                        isWarning = true,
                                        onClick = {
                                            showAccessibilityDisclosureDialog = true
                                        }
                                    )
                                }
                            }
                            if (!isNotifGranted) {
                                item {
                                    SettingsActionCard(
                                        title = "Grant Notification Listener Access",
                                        subtitle = "Required for reading notifications, auto-replies & context awareness",
                                        isWarning = true,
                                        onClick = {
                                            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            context.startActivity(intent)
                                        }
                                    )
                                }
                            }
                            if (!isOverlayGranted) {
                                item {
                                    SettingsActionCard(
                                        title = "Grant System Overlay Access",
                                        subtitle = "Required for edge lights & ambient HUD",
                                        isWarning = true,
                                        onClick = {
                                            context.startActivity(
                                                Intent(
                                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                    Uri.parse("package:${context.packageName}")
                                                )
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }

                        // === Σ · Screen Saver & Operator / Guardian (Sigma) ===
                        val passTitle = if (BuildConfig.DISTRIBUTION_FLAVOR == "fdroid") "Screen Saver & Guardian" else "Screen Saver & Operator"
                        settingsSigmaSection(
                            context = context,
                            prefs = prefs,
                            cardBg = cardBg,
                            textDim = textDim,
                            isExpanded = isSectionExpanded(passTitle),
                            onToggleSection = { toggleSection(passTitle) },
                            isOperatorTier = isOperatorTier,
                            onDowngradeToHunter = {
                                isOperatorTier = false
                                prefs.edit().putBoolean(Constants.PREF_IS_OPERATOR_TIER, false).apply()
                                if (visualizerPreset != "OPTION_A") {
                                    visualizerPreset = "OPTION_A"
                                    prefs.edit().putString(Constants.PREF_VISUALIZER_PRESET, "OPTION_A").apply()
                                }
                                if (edgeLightsStyle != Constants.EDGE_STYLE_BARS) {
                                    edgeLightsStyle = Constants.EDGE_STYLE_BARS
                                    prefs.edit().putString(Constants.PREF_EDGE_LIGHT_STYLE, Constants.EDGE_STYLE_BARS).apply()
                                    EdgeLightsManager.invalidate()
                                }
                                com.ghost.api.ui.GhostHudDispatcher.show(context, "Hunter Tier active 🦕💭💸")
                            },
                            onShowOperatorUnlockDialog = { showOperatorUnlockDialog = true },
                            billingPrice = billingPrice
                        )
                    }
                }
            }
        }
    }
}


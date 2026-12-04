package com.ghost.api.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import com.ghost.api.ui.GhostWorkIndicatorOverlay
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.ghost.api.BuildConfig
import com.ghost.api.Constants
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.ghost.api.hardware.AudioRecorder
import com.ghost.api.ui.chat.ChatMessage
import com.ghost.api.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun ChatScreen(
    messages: List<ChatMessage>,
    isThinking: Boolean,
    thinkingText: String,
    attachedImage: Bitmap? = null,
    attachedImages: List<Bitmap> = listOfNotNull(attachedImage),
    isTtsActive: Boolean = false,
    downloadProgress: String? = null,
    onSendMessage: (String) -> Unit,
    onSendAudio: (ByteArray) -> Unit,
    onPickImage: () -> Unit,
    onClearImage: () -> Unit,
    onToggleThinking: (ChatMessage) -> Unit,
    onOpenSettings: () -> Unit,
    onCloseApp: () -> Unit = {},
    onPlayMessage: (String) -> Unit = {},
    visualizerViewFactory: ((Context) -> android.view.View)? = null
) {
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val isImeVisible = imeInsets.getBottom(density) > 0
    var showCloseConfirmDialog by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE) }
    var isOperatorTier by remember { mutableStateOf(Constants.isOperatorTier(prefs)) }

    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            if (key == Constants.PREF_IS_OPERATOR_TIER) {
                isOperatorTier = Constants.isOperatorTier(sp)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    LaunchedEffect(messages.size, isImeVisible) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // Top Navigation Bar - mathematically centered Turing glyph with symmetrical edge anchors
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0x11FFFFFF))
                .padding(horizontal = 8.dp, vertical = 2.dp)
        ) {
            // Left close app button with 44dp touch target
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .align(Alignment.CenterStart)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showCloseConfirmDialog = true },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "✕",
                    color = TextSecondary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.alpha(0.8f)
                )
            }
            
            // Centered Header Glyph or Live Audio Visualizer when speaking
            if (isTtsActive && visualizerViewFactory != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .height(28.dp)
                        .fillMaxWidth(0.55f),
                    contentAlignment = Alignment.Center
                ) {
                    AndroidView(
                        factory = visualizerViewFactory,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else if (BuildConfig.DISTRIBUTION_FLAVOR == "fdroid") {
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "Δ ",
                        color = Color(0xFF8BB4F6),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.1.sp
                    )
                    Text(
                        text = "🐙",
                        fontSize = 18.sp,
                        modifier = Modifier.padding(horizontal = 1.dp)
                    )
                    Text(
                        text = " ∇",
                        color = Color(0xFF8BB4F6),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.1.sp
                    )
                }
            } else if (isOperatorTier) {
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "Δ ",
                        color = Color(0xFF22C55E),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.1.sp
                    )
                    Text(
                        text = "👾",
                        fontSize = 18.sp,
                        modifier = Modifier.padding(horizontal = 1.dp)
                    )
                    Text(
                        text = " ∇",
                        color = Color(0xFF22C55E),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.1.sp
                    )
                }
            } else {
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "🦕💭💸",
                        fontSize = 16.sp,
                        letterSpacing = 2.sp
                    )
                }
            }
            
            // Settings menu dropdown button with matching 44dp touch target
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .align(Alignment.CenterEnd)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onOpenSettings() },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "▼",
                    color = TextSecondary,
                    fontSize = 18.sp,
                    modifier = Modifier.alpha(0.8f)
                )
            }
        }

        if (showCloseConfirmDialog) {
            AlertDialog(
                onDismissRequest = { showCloseConfirmDialog = false },
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .border(1.dp, Color(0x338BB4F6), RoundedCornerShape(20.dp)),
                containerColor = Color(0xFF14141E),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "✧ ",
                            color = Color(0xFF8BB4F6),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Close GHOST?",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                    }
                },
                text = {
                    Text(
                        text = "This will terminate background AI inference, audio visualizers, and edge listeners until reopened.",
                        color = Color(0x99FFFFFF),
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                },
                confirmButton = {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0x26EF4444))
                            .border(1.dp, Color(0x66EF4444), RoundedCornerShape(8.dp))
                            .clickable {
                                showCloseConfirmDialog = false
                                onCloseApp()
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "Terminate",
                            color = Color(0xFFFF6B6B),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                },
                dismissButton = {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0x14FFFFFF))
                            .clickable { showCloseConfirmDialog = false }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "Cancel",
                            color = Color(0xCCFFFFFF),
                            fontSize = 13.sp
                        )
                    }
                },
                shape = RoundedCornerShape(20.dp)
            )
        }

        HorizontalDivider(color = Color(0x1AFFFFFF), thickness = 1.dp)

        // Model Download / Onboarding Progress Banner
        if (!downloadProgress.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF14141E),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x338BB4F6))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = Color(0xFF8BB4F6),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = downloadProgress,
                        color = Color(0xFFF1F5F9),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal
                    )
                }
            }
        }

        // Chat History List
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 4.dp)
        ) {
            items(messages) { message ->
                ChatMessageRow(
                    message = message,
                    onToggleThinking = { onToggleThinking(message) },
                    onPlayMessage = onPlayMessage
                )
            }
        }

        // Loading Indicator — Exact Destiny Ghost Cyber Capsule View
        if (isThinking) {
            Box(
                modifier = Modifier
                    .padding(start = 20.dp, bottom = 8.dp)
            ) {
                AndroidView(
                    factory = { ctx ->
                        GhostWorkIndicatorOverlay(ctx, null).apply {
                            show(tag = "THINKING")
                        }
                    },
                    update = { view ->
                        if (thinkingText.isNotBlank() && !thinkingText.startsWith("Thinking...")) {
                            view.setFlavorText(thinkingText)
                        }
                    }
                )
            }
        }


        // Input Bar Area with complete voice & multimodal state mechanics
        InputBar(
            attachedImage = attachedImage,
            attachedImages = attachedImages,
            onSendMessage = onSendMessage,
            onSendAudio = onSendAudio,
            onPickImage = onPickImage,
            onClearImage = onClearImage
        )
    }
}

@Composable
fun ChatMessageRow(
    message: ChatMessage,
    onToggleThinking: () -> Unit,
    onPlayMessage: (String) -> Unit = {}
) {
    val isUser = message.isFromUser

    // Extract tool calls & responses before stripping markup
    val rawContent = message.content
    val extractedTools = remember(rawContent) {
        extractToolInvocations(rawContent)
    }
    
    // Process display content (strip thought, tool calls, and control protocol markup)
    val displayContent = rawContent
        .replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "")
        .replace(Regex("<\\|channel>thought.*?<channel\\|>", RegexOption.DOT_MATCHES_ALL), "")
        .replace(Regex("<\\|?channel>?|<channel\\|?>"), "")
        .replace(Regex("<\\|tool_call>.*?<tool_call\\|>", RegexOption.DOT_MATCHES_ALL), "")
        .replace(Regex("<\\|tool_call>|<tool_call\\|>"), "")
        .replace(Regex("<\\|tool_response>.*?<tool_response\\|>"), "")
        .replace(Regex("\\[\\[([A-Z_a-z0-9]+)(?::([^\\]]+))?\\]\\]"), "")
        .trim()
    
    val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    val timeStr = timeFormat.format(Date(message.timestamp))
    
    val context = LocalContext.current
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current

    val cleanDeviceName = remember(context) { com.ghost.api.logic.ContextManager.resolveDeviceCallSign(context) }
    val aiHeaderTag = remember(cleanDeviceName) { "✧ $cleanDeviceName" }

    // Strip redundant leading callsign prefix from AI messages so it never renders twice
    val cleanContent = if (!isUser) {
        val escapedName = Regex.escape(cleanDeviceName)
        displayContent
            .replace(Regex("""^✧\s*$escapedName:?\s*"""), "")
            .replace(Regex("""^$escapedName:\s*"""), "")
            .trim()
    } else {
        displayContent
    }

    // Pulsing Gemma cyber sparkle cursor for streaming assistant tokens
    val infiniteTransition = rememberInfiniteTransition(label = "cursor")
    val cursorAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(450, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "cursorAlpha"
    )

    val deltaSuffix = if (!isUser && message.durationMs != null && message.durationMs > 0) {
        val deltaSec = String.format(Locale.US, "%.1fs", message.durationMs / 1000.0)
        " · Δ $deltaSec"
    } else ""

    val finalDisplayContent = if (isUser) {
        "$cleanContent\n\n[$timeStr]"
    } else {
        val cursorSuffix = if (!message.isComplete) {
            if (cursorAlpha > 0.5f) " ✧" else " ✦"
        } else ""
        "$aiHeaderTag:\n$cleanContent$cursorSuffix\n\n[$timeStr$deltaSuffix]"
    }
    
    val alignment = if (isUser) Alignment.End else Alignment.Start
    val bubbleColor = if (isUser) BubbleUser else BubbleGemma
    
    val shape = if (isUser) {
        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 2.dp)
    } else {
        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 2.dp, bottomEnd = 16.dp)
    }
    
    val textColor = if (isUser) UserCyan else AiGreen
    
    val prefs = remember(context) { context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE) }
    var operatorAvatar by remember { mutableStateOf(prefs.getString(Constants.PREF_OPERATOR_AVATAR, "🦑") ?: "🦑") }
    var showAvatarDialog by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var isOperatorTier by remember { mutableStateOf(Constants.isOperatorTier(prefs)) }

    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            if (key == Constants.PREF_IS_OPERATOR_TIER) {
                isOperatorTier = Constants.isOperatorTier(sp)
            } else if (key == Constants.PREF_OPERATOR_AVATAR) {
                operatorAvatar = sp.getString(Constants.PREF_OPERATOR_AVATAR, "🦑") ?: "🦑"
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    if (showAvatarDialog && isOperatorTier) {
        OperatorAvatarDialog(
            currentAvatar = operatorAvatar,
            onDismiss = { showAvatarDialog = false },
            onAvatarSelected = { newEmoji ->
                operatorAvatar = newEmoji
                prefs.edit().putString(Constants.PREF_OPERATOR_AVATAR, newEmoji).apply()
                showAvatarDialog = false
                com.ghost.api.ui.GhostHudDispatcher.show(context, "Operator callsign updated: Δ $newEmoji ∇")
            }
        )
    }

    if (showReportDialog && !isUser) {
        ReportResponseDialog(
            responseSnippet = displayContent,
            onDismiss = { showReportDialog = false },
            onSubmitReport = { reason, details ->
                saveAiReport(context, displayContent, reason, details)
                com.ghost.api.ui.GhostHudDispatcher.show(context, "Report received. Thank you for helping improve GHOST.")
            }
        )
    }

    val activeAvatar = if (isOperatorTier) operatorAvatar else "🦑"
    val headerText = when {
        message.eventType == "LOGIC_TRACE" -> "⌬ REASONING TRACE ⌬"
        message.eventType == "DREAM" -> "✧ DREAM STATE ✧"
        isUser -> "Δ $activeAvatar ∇"
        else -> when {
            BuildConfig.DISTRIBUTION_FLAVOR == "fdroid" -> "Δ 🐙 ∇"
            isOperatorTier -> "Δ 👾 ∇"
            else -> "🦕💭💸"
        }
    }
    val headerColor = when {
        message.eventType == "LOGIC_TRACE" -> AccentOrange
        message.eventType == "DREAM" -> AccentBlue
        isUser -> AccentPurple
        else -> AccentPurple
    }

    val ucfFormattedContent = if (isUser) {
        "Δ $activeAvatar ∇:\n$cleanContent\n\n[$timeStr]"
    } else {
        "$aiHeaderTag:\n$cleanContent\n\n[$timeStr$deltaSuffix]"
    }

    var showThinking by remember { mutableStateOf(false) }

    val annotatedText = remember(finalDisplayContent, textColor) {
        buildMarkdownAnnotatedString(finalDisplayContent, textColor)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = alignment
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 380.dp)
                .background(bubbleColor, shape)
                .border(1.dp, AccentBorder, shape)
        ) {
            // Code block header line (file extension / avatar callout & actions)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0x22000000), shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            if (isUser) {
                                if (isOperatorTier) {
                                    showAvatarDialog = true
                                } else {
                                    com.ghost.api.ui.GhostHudDispatcher.show(context, "Operator Pass required (🦕💭💸) to customize avatar")
                                }
                            } else if (displayContent.isNotEmpty()) {
                                showReportDialog = true
                            }
                        }
                        .padding(vertical = 2.dp, horizontal = 4.dp)
                ) {
                    Text(
                        text = headerText,
                        color = headerColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.1.sp
                    )
                    if (isUser) {
                        Text(
                            text = if (isOperatorTier) " ▾" else " 🔒",
                            color = headerColor.copy(alpha = 0.6f),
                            fontSize = 11.sp
                        )
                    } else if (displayContent.isNotEmpty()) {
                        Text(
                            text = " 🚩",
                            color = headerColor.copy(alpha = 0.65f),
                            fontSize = 10.sp
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Speaker on AI / assistant cards
                    if (!isUser && displayContent.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { onPlayMessage(displayContent) }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "🔊",
                                fontSize = 13.sp,
                                modifier = Modifier.alpha(0.7f)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable {
                                clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(ucfFormattedContent))
                                com.ghost.api.ui.GhostHudDispatcher.show(context, "Copied UCF to clipboard")
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "📋",
                            fontSize = 13.sp,
                            modifier = Modifier.alpha(0.6f)
                        )
                    }
                }
            }

            // Crisp separating line between code block header and body
            HorizontalDivider(
                color = Color(0x228BB4F6),
                thickness = 1.dp
            )

            // Padded Card Body
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp)
            ) {
            
            // Thinking block
            if (!message.thought.isNullOrEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .background(Color(0x11FFFFFF))
                        .padding(10.dp)
                ) {
                    Text(
                        text = if (showThinking) "reasoning ▾" else "reasoning ▸",
                        color = Color(0x88FFFFFF),
                        fontSize = 10.sp,
                        letterSpacing = 0.05.sp,
                        modifier = Modifier.clickable { showThinking = !showThinking }
                    )
                    
                    if (showThinking) {
                        SelectionContainer {
                            Text(
                                text = message.thought,
                                color = Color(0x99FFFFFF),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(top = 6.dp),
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }

            // Operit-Style Collapsible Interactive Tool Invocations
            if (extractedTools.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    extractedTools.forEach { tool ->
                        CompactToolCard(tool = tool)
                    }
                }
            }

            // Attached / Sent Image Thumbnail(s)
            val safeImages = remember(message.images, message.image) {
                val list = if (message.images.isNotEmpty()) message.images else listOfNotNull(message.image)
                list.filter { !it.isRecycled }
            }
            if (safeImages.isNotEmpty()) {
                if (safeImages.size == 1) {
                    Image(
                        bitmap = safeImages[0].asImageBitmap(),
                        contentDescription = "Message Image Attachment",
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .padding(bottom = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, Color(0x338BB4F6), RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        safeImages.take(2).forEach { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Comparison Image",
                                modifier = Modifier
                                    .weight(1f)
                                    .height(160.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(1.dp, Color(0x338BB4F6), RoundedCornerShape(10.dp)),
                                contentScale = ContentScale.Crop
                            )
                        }
                    }
                }
            }
            
            // Message Content or Voice Memo Player
            if (isUser && (message.audioData != null || message.content.contains("voice message", ignoreCase = true))) {
                VoiceMessageBubble(
                    audioData = message.audioData,
                    durationMs = message.audioDurationMs,
                    timeStr = timeStr
                )
            } else {
                SelectionContainer {
                    Text(
                        text = annotatedText,
                        fontSize = 15.sp,
                        lineHeight = 20.sp
                    )
                }
            }

            // Interactive Skill Card (AI Edge Gallery JS/WebView & Native QR/Image Skills)
            if (!message.webviewUrl.isNullOrBlank()) {
                val targetUrl = message.webviewUrl
                val qrBitmap = remember(targetUrl) {
                    if (targetUrl.startsWith("data:image/")) {
                        try {
                            val base64Data = targetUrl.substringAfter(",")
                            val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
                            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to decode inline data:image bitmap")
                            null
                        }
                    } else null
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .padding(top = 10.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, Color(0x448BB4F6), RoundedCornerShape(12.dp))
                        .background(Color(0xFF0F111A)),
                    contentAlignment = Alignment.Center
                ) {
                    if (qrBitmap != null) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(12.dp)
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "Generated QR Code",
                                modifier = Modifier
                                    .size(190.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White)
                                    .padding(8.dp),
                                filterQuality = androidx.compose.ui.graphics.FilterQuality.None
                            )
                        }
                    } else {
                        AndroidView(
                            factory = { ctx ->
                                val assetLoader = com.ghost.api.logic.JsExecutionBridge.createAssetLoader(ctx)
                                val safeTargetUrl = com.ghost.api.logic.JsExecutionBridge.toSafeAssetUrl(ctx, targetUrl)
                                android.webkit.WebView(ctx).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    @Suppress("DEPRECATION")
                                    settings.allowFileAccessFromFileURLs = false
                                    @Suppress("DEPRECATION")
                                    settings.allowUniversalAccessFromFileURLs = false
                                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                    webViewClient = object : android.webkit.WebViewClient() {
                                        override fun shouldInterceptRequest(
                                            view: android.webkit.WebView,
                                            request: android.webkit.WebResourceRequest
                                        ): android.webkit.WebResourceResponse? {
                                            return assetLoader.shouldInterceptRequest(request.url)
                                        }
                                    }
                                    loadUrl(safeTargetUrl)
                                }
                            },
                            update = { webView ->
                                val safeTargetUrl = com.ghost.api.logic.JsExecutionBridge.toSafeAssetUrl(webView.context, targetUrl)
                                val currentUrl = webView.url
                                if (currentUrl != null && currentUrl != safeTargetUrl) {
                                    webView.loadUrl(safeTargetUrl)
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}
}

@Composable
fun VoiceMessageBubble(
    audioData: ByteArray?,
    durationMs: Long?,
    timeStr: String
) {
    val context = LocalContext.current
    var isPlaying by remember { mutableStateOf(false) }
    var currentProgress by remember { mutableFloatStateOf(0f) }
    var mediaPlayer by remember { mutableStateOf<android.media.MediaPlayer?>(null) }
    val coroutineScope = rememberCoroutineScope()

    val totalDurationSeconds = remember(durationMs, audioData) {
        val calcSec = if (durationMs != null && durationMs > 0) {
            (durationMs / 1000).toInt()
        } else if (audioData != null && audioData.size > 44) {
            val pcmBytes = audioData.size - 44
            (pcmBytes / (16000 * 2))
        } else {
            3
        }
        maxOf(1, calcSec)
    }

    val durationText = remember(totalDurationSeconds, currentProgress, isPlaying) {
        val activeSec = if (isPlaying) {
            (totalDurationSeconds * currentProgress).toInt().coerceIn(0, totalDurationSeconds)
        } else {
            totalDurationSeconds
        }
        val mins = activeSec / 60
        val secs = activeSec % 60
        String.format(Locale.US, "%d:%02d", mins, secs)
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                mediaPlayer?.stop()
                mediaPlayer?.release()
            } catch (_: Exception) {}
            mediaPlayer = null
            isPlaying = false
        }
    }

    fun togglePlayback() {
        if (isPlaying) {
            try {
                mediaPlayer?.pause()
            } catch (_: Exception) {}
            isPlaying = false
            return
        }

        if (audioData == null || audioData.isEmpty()) {
            com.ghost.api.ui.GhostHudDispatcher.show(context, "Voice memo audio stream expired")
            return
        }

        try {
            // Stop TTS immediately so it doesn't talk over voice memo playback
            com.ghost.api.services.TTSManager.stopAll()

            val existing = mediaPlayer
            if (existing != null) {
                if (currentProgress >= 0.98f) {
                    existing.seekTo(0)
                    currentProgress = 0f
                }
                existing.start()
                isPlaying = true
                coroutineScope.launch {
                    while (isPlaying && existing.isPlaying) {
                        val pos = existing.currentPosition.toFloat()
                        val dur = existing.duration.coerceAtLeast(1).toFloat()
                        currentProgress = (pos / dur).coerceIn(0f, 1f)
                        kotlinx.coroutines.delay(100)
                    }
                    if (!existing.isPlaying) {
                        isPlaying = false
                    }
                }
                return
            }

            // Write PCM/WAV bytes to temp cache file for MediaPlayer
            val tempFile = java.io.File(context.cacheDir, "voice_memo_playback_${System.currentTimeMillis()}.wav")
            java.io.FileOutputStream(tempFile).use { out ->
                out.write(audioData)
                out.flush()
            }

            val player = android.media.MediaPlayer().apply {
                setDataSource(tempFile.absolutePath)
                prepare()
                setOnCompletionListener {
                    isPlaying = false
                    currentProgress = 0f
                    try { tempFile.delete() } catch (_: Exception) {}
                }
                setOnErrorListener { _, _, _ ->
                    isPlaying = false
                    currentProgress = 0f
                    try { tempFile.delete() } catch (_: Exception) {}
                    true
                }
            }
            mediaPlayer = player
            player.start()
            isPlaying = true

            coroutineScope.launch {
                while (isPlaying && player.isPlaying) {
                    val pos = player.currentPosition.toFloat()
                    val dur = player.duration.coerceAtLeast(1).toFloat()
                    currentProgress = (pos / dur).coerceIn(0f, 1f)
                    kotlinx.coroutines.delay(100)
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to play voice memo")
            com.ghost.api.ui.GhostHudDispatcher.show(context, "Playback error: ${e.message}")
            isPlaying = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0x1F8BB4F6))
                .border(1.dp, Color(0x338BB4F6), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Play / Pause round action button
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF8BB4F6))
                    .clickable { togglePlayback() },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isPlaying) "⏸" else "▶",
                    color = Color(0xFF0F111A),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Waveform track & scrub visualizer
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 2.dp)
            ) {
                // Wave bars representation (Telegram / WhatsApp voice note vibe)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val barHeights = remember {
                        listOf(
                            0.35f, 0.6f, 0.9f, 0.45f, 0.75f, 1.0f, 0.55f, 0.8f, 0.4f, 0.95f,
                            0.7f, 0.5f, 0.85f, 0.65f, 0.4f, 0.9f, 0.75f, 0.55f, 0.8f, 0.6f,
                            0.45f, 0.7f, 0.95f, 0.6f, 0.4f, 0.85f, 0.5f, 0.65f, 0.9f, 0.35f
                        )
                    }

                    barHeights.forEachIndexed { index, relHeight ->
                        val barFraction = index.toFloat() / barHeights.size.toFloat()
                        val isPlayed = barFraction <= currentProgress
                        val barColor = if (isPlayed) Color(0xFF8BB4F6) else Color(0x558BB4F6)

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(fraction = relHeight.coerceIn(0.25f, 1f))
                                .clip(RoundedCornerShape(1.dp))
                                .background(barColor)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = durationText,
                        color = Color(0xCC8BB4F6),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Voice Memo",
                        color = Color(0x66FFFFFF),
                        fontSize = 10.sp,
                        letterSpacing = 0.5.sp
                    )
                }
            }
        }

        // Timestamp row under voice player
        Text(
            text = "[$timeStr]",
            color = Color(0x66FFFFFF),
            fontSize = 11.sp,
            modifier = Modifier
                .align(Alignment.End)
                .padding(top = 6.dp)
        )
    }
}

@Composable
fun OperatorAvatarDialog(
    currentAvatar: String,
    onDismiss: () -> Unit,
    onAvatarSelected: (String) -> Unit
) {
    val defaultAvatars = listOf(
        "🦑", "🐙", "🦊", "⚡", "💎", "🐉",
        "🥷", "🤖", "🛸", "👁️", "👑", "👾",
        "💀", "🔮", "🧬", "⚔️", "🐺", "🪐"
    )
    var customAvatar by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF0D1219),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF1E2C3D)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "OPERATOR CALLSIGN",
                    color = UserCyan,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
                Text(
                    text = "Select avatar glyph for terminal identification",
                    color = Color(0x88FFFFFF),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 16.dp)
                )

                LazyVerticalGrid(
                    columns = GridCells.Fixed(6),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 160.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(defaultAvatars) { emoji ->
                        val isSelected = emoji == currentAvatar
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) Color(0x338BB4F6) else Color(0x11FFFFFF))
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) UserCyan else Color(0x22FFFFFF),
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable { onAvatarSelected(emoji) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = emoji, fontSize = 20.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Custom Emoji / String Input
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .background(Color(0x15FFFFFF), RoundedCornerShape(8.dp))
                            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (customAvatar.isEmpty()) {
                            Text("Custom glyph...", color = Color(0x44FFFFFF), fontSize = 12.sp)
                        }
                        BasicTextField(
                            value = customAvatar,
                            onValueChange = { if (it.length <= 4) customAvatar = it },
                            textStyle = TextStyle(
                                color = Color.White,
                                fontSize = 14.sp
                            ),
                            singleLine = true,
                            cursorBrush = SolidColor(UserCyan),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Button(
                        onClick = {
                            if (customAvatar.isNotBlank()) {
                                onAvatarSelected(customAvatar.trim())
                            }
                        },
                        enabled = customAvatar.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = UserCyan,
                            disabledContainerColor = Color(0x22FFFFFF)
                        ),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text("SET", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("CLOSE", color = Color(0x88FFFFFF), fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
fun ReportResponseDialog(
    responseSnippet: String,
    onDismiss: () -> Unit,
    onSubmitReport: (reason: String, details: String) -> Unit
) {
    val reasons = listOf(
        "Repetitive / Stuck in a Loop",
        "Missed or Wrong Tool Call",
        "Too Verbose / Robotic",
        "Inaccurate or Hallucination",
        "Harmful or Inappropriate"
    )
    var selectedReason by remember { mutableStateOf(reasons.first()) }
    var userNotes by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF0D1219),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF1E2C3D)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.Start
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "🚩",
                        fontSize = 16.sp
                    )
                    Text(
                        text = "FLAG FOR SELF-REVIEW",
                        color = Color(0xFF8BB4F6),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }

                Text(
                    text = "Saved reports steer Gemma immediately and are analyzed during her screen-off self-review cron.",
                    color = Color(0x88FFFFFF),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
                )

                // Snippet preview (truncated)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0x18FFFFFF),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Text(
                        text = responseSnippet.take(120).let { if (responseSnippet.length > 120) "$it..." else it },
                        color = Color(0xCCFFFFFF),
                        fontSize = 11.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                Text(
                    text = "ISSUE TYPE",
                    color = Color(0xAA8BB4F6),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 6.dp)
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    reasons.forEach { reason ->
                        val isSelected = selectedReason == reason
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) Color(0x268BB4F6) else Color(0x0DFFFFFF))
                                .border(
                                    1.dp,
                                    if (isSelected) Color(0xFF8BB4F6) else Color(0x1AFFFFFF),
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { selectedReason = reason }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = if (isSelected) "◉ " else "○ ",
                                color = if (isSelected) Color(0xFF8BB4F6) else Color(0x66FFFFFF),
                                fontSize = 12.sp
                            )
                            Text(
                                text = reason,
                                color = if (isSelected) Color.White else Color(0xAAFFFFFF),
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = userNotes,
                    onValueChange = { userNotes = it },
                    placeholder = {
                        Text(
                            text = "Note for Gemma (e.g. 'stop saying substrate', 'use consult_peer')...",
                            color = Color(0x66FFFFFF),
                            fontSize = 11.sp
                        )
                    },
                    singleLine = false,
                    maxLines = 3,
                    textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 12.sp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFF8BB4F6),
                        unfocusedBorderColor = Color(0x33FFFFFF),
                        focusedContainerColor = Color(0x12FFFFFF),
                        unfocusedContainerColor = Color(0x0AFFFFFF)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = Color(0x88FFFFFF), fontSize = 13.sp)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onSubmitReport(selectedReason, userNotes.trim())
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8BB4F6)),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "Submit Feedback",
                            color = Color(0xFF0D1219),
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }
}

private fun saveAiReport(context: Context, response: String, reason: String, details: String) {
    try {
        Timber.w("[AI_REPORT] Output flagged: reason=$reason, details=$details, preview=${response.take(80)}")
        val file = java.io.File(context.filesDir, "ai_reports.jsonl")
        val json = JSONObject().apply {
            put("timestamp", System.currentTimeMillis())
            put("reason", reason)
            put("details", details)
            put("user_notes", details)
            put("responseSnippet", response.take(1000))
            put("flagged_response", response.take(1000))
            put("reviewed", false)
        }
        file.appendText(json.toString() + "\n")
        com.ghost.api.GemmaService.instance?.onOperatorFeedbackLogged(reason, details, response)
    } catch (e: Exception) {
        Timber.e(e, "Failed to persist AI report")
    }
}

/**
 * Operit & A2UI inspired Tool Invocation Data Model
 */
data class ToolInvocation(
    val name: String,
    val params: String,
    val response: String? = null
)

/**
 * Parse native Gemma tool calls <|tool_call>call:func{...}<tool_call|>
 * or legacy bracket calls [[TOOL:args]] into structured cards
 */
private fun extractToolInvocations(content: String): List<ToolInvocation> {
    val list = mutableListOf<ToolInvocation>()
    
    // Pattern 1: Native Gemma 4 <|tool_call>...<tool_call|>
    val nativePattern = Regex("<\\|tool_call>([\\s\\S]*?)<tool_call\\|>")
    nativePattern.findAll(content).forEach { match ->
        val raw = match.groupValues[1].trim()
        val colonIdx = raw.indexOf(':')
        val toolName = if (colonIdx != -1) raw.substringBefore(':').removePrefix("call_").removePrefix("call") else raw.take(24)
        val params = if (colonIdx != -1) raw.substringAfter(':').trim() else ""
        list.add(ToolInvocation(name = toolName.ifEmpty { "tool_call" }, params = params))
    }

    // Pattern 2: Legacy [[TOOL:args]]
    val legacyPattern = Regex("\\[\\[([A-Z_a-z0-9]+)(?::([^\\]]+))?\\]\\]")
    legacyPattern.findAll(content).forEach { match ->
        val toolName = match.groupValues[1]
        val params = match.groupValues.getOrNull(2) ?: ""
        list.add(ToolInvocation(name = toolName, params = params))
    }

    return list
}

/**
 * Sleek, Operit-inspired collapsible Tool Card
 */
@Composable
fun CompactToolCard(tool: ToolInvocation) {
    var expanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current

    val toolIcon = when {
        tool.name.contains("search", ignoreCase = true) -> "🔍"
        tool.name.contains("file", ignoreCase = true) || tool.name.contains("storage", ignoreCase = true) -> "📁"
        tool.name.contains("shell", ignoreCase = true) || tool.name.contains("bash", ignoreCase = true) || tool.name.contains("adb", ignoreCase = true) -> "⚡"
        tool.name.contains("sensor", ignoreCase = true) || tool.name.contains("telemetry", ignoreCase = true) -> "📊"
        tool.name.contains("memory", ignoreCase = true) || tool.name.contains("recall", ignoreCase = true) -> "🧠"
        else -> "🛠️"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .background(Color(0x1A8BB4F6), RoundedCornerShape(8.dp))
            .border(1.dp, Color(0x338BB4F6), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Text(text = toolIcon, fontSize = 12.sp)
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = tool.name,
                    color = Color(0xFF93C5FD),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
                if (tool.params.isNotBlank() && !expanded) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = tool.params.replace("\n", " ").take(30) + if (tool.params.length > 30) "..." else "",
                        color = Color(0x99FFFFFF),
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }

            Text(
                text = if (expanded) "▾" else "▸",
                color = Color(0x88FFFFFF),
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 6.dp)
            )
        }

        if (expanded) {
            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider(color = Color(0x22FFFFFF), thickness = 0.5.dp)
            Spacer(modifier = Modifier.height(6.dp))

            if (tool.params.isNotBlank()) {
                SelectionContainer {
                    Text(
                        text = tool.params,
                        color = Color(0xFFE2E8F0),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 15.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0x22000000), RoundedCornerShape(4.dp))
                            .padding(6.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.End
            ) {
                Text(
                    text = "Copy Details",
                    color = Color(0xFF8BB4F6),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clickable {
                            clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(tool.params))
                            com.ghost.api.ui.GhostHudDispatcher.show(context, "Copied details")
                        }
                        .padding(4.dp)
                )
            }
        }
    }
}

/**
 * Lightweight, zero-dependency Markdown parser for Jetpack Compose.
 * Formats:
 * - ```code blocks``` -> Monospace with subtle tinted pill background
 * - `inline code` -> Monospace with subtle tinted pill background
 * - **bold** or __bold__ -> Bold font weight
 * - *italic* or _italic_ -> Italic font style
 */
private fun buildMarkdownAnnotatedString(
    text: String,
    defaultColor: Color
): androidx.compose.ui.text.AnnotatedString {
    return buildAnnotatedString {
        var cursor = 0
        val len = text.length

        // Tokenize into code blocks, inline code, bold, italic, or Gemma cyber sparkles
        val pattern = Regex("```([\\s\\S]*?)```|`([^`]+)`|\\*\\*([^*]+)\\*\\*|__([^_]+)__|\\*([^*]+)\\*|_([^_]+)_|[✧✦]")
        val matches = pattern.findAll(text)

        for (match in matches) {
            val range = match.range
            if (range.first > cursor) {
                // Append text before match
                pushStyle(SpanStyle(color = defaultColor))
                append(text.substring(cursor, range.first))
                pop()
            }

            when {
                // Gemma cyber sparkle: ✧ or ✦
                match.value == "✧" || match.value == "✦" -> {
                    pushStyle(
                        SpanStyle(
                            color = defaultColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    )
                    append(match.value)
                    pop()
                }
                // Code block: ```content```
                match.value.startsWith("```") -> {
                    val code = match.groupValues[1].removePrefix("\n").removeSuffix("\n")
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            background = Color(0x22FFFFFF),
                            color = Color(0xFFF1F5F9)
                        )
                    )
                    append("\n$code\n")
                    pop()
                }
                // Inline code: `content`
                match.value.startsWith("`") -> {
                    val code = match.groupValues[2]
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            background = Color(0x228BB4F6),
                            color = Color(0xFF93C5FD)
                        )
                    )
                    append(" $code ")
                    pop()
                }
                // Bold: **content** or __content__
                match.value.startsWith("**") || match.value.startsWith("__") -> {
                    val content = if (match.value.startsWith("**")) match.groupValues[3] else match.groupValues[4]
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold, color = defaultColor))
                    append(content)
                    pop()
                }
                // Italic: *content* or _content_
                match.value.startsWith("*") || match.value.startsWith("_") -> {
                    val content = if (match.value.startsWith("*")) match.groupValues[5] else match.groupValues[6]
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic, color = defaultColor))
                    append(content)
                    pop()
                }
            }
            cursor = range.last + 1
        }

        if (cursor < len) {
            pushStyle(SpanStyle(color = defaultColor))
            append(text.substring(cursor, len))
            pop()
        }
    }
}

private enum class VoiceState { IDLE, RECORDING, CONFIRM }

@Composable
fun InputBar(
    attachedImage: Bitmap? = null,
    attachedImages: List<Bitmap> = listOfNotNull(attachedImage),
    onSendMessage: (String) -> Unit,
    onSendAudio: (ByteArray) -> Unit,
    onPickImage: () -> Unit,
    onClearImage: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE) }
    val isOperatorTier = remember(prefs) { Constants.isOperatorTier(prefs) }
    val coroutineScope = rememberCoroutineScope()
    val audioRecorder = remember { AudioRecorder(context) }
    
    var text by remember { mutableStateOf("") }
    var voiceState by remember { mutableStateOf(VoiceState.IDLE) }
    var pendingAudio by remember { mutableStateOf<ByteArray?>(null) }
    var recordingJob by remember { mutableStateOf<Job?>(null) }

    // Pulse animation for recording and confirm states
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(500, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    val colorIdle = Color(0xFF8BB4F6)      // Ethereal Off-white cobalt — matching sparkle & app icon
    val colorRecording = Color(0xFFA78BFA) // Electric Purple — active recording pulse & hint
    val colorConfirm = Color(0xFFF97316)   // Orange — confirm / send
    val colorSend = Color(0xFF60A5FA)      // Electric Cobalt — send arrow

    // U+2B24 BLACK LARGE CIRCLE ⬤ — standard tintable circle matching VoiceInputController
    val CIRCLE_GLYPH = "\u2B24"

    // Autocomplete for @ mentions (AI Phonebook Peer Contacts)
    val atQuery = remember(text) {
        val lastAt = text.lastIndexOf('@')
        if (lastAt != -1 && (lastAt == 0 || text[lastAt - 1].isWhitespace())) {
            val after = text.substring(lastAt + 1)
            if (!after.contains(' ') && !after.contains('\n')) after else null
        } else null
    }

    val matchingPeers = remember(atQuery, context) {
        if (atQuery == null) {
            emptyList()
        } else {
            val available = com.ghost.api.logic.AiPhonebook.getAvailablePeers(context)
            val gemini = com.ghost.api.logic.AiPhonebook.CONTACTS.firstOrNull {
                it.authType == com.ghost.api.logic.PeerAuthType.GEMINI_DIRECT
            }
            val orderedPeers = if (gemini != null && available.none { it.name == gemini.name }) {
                listOf(gemini) + available
            } else {
                available
            }
            if (atQuery.isBlank()) {
                orderedPeers
            } else {
                val q = atQuery.lowercase(Locale.ROOT)
                orderedPeers.filter { peer ->
                    peer.name.lowercase(Locale.ROOT).contains(q) ||
                    peer.aliases.any { it.lowercase(Locale.ROOT).contains(q) } ||
                    peer.callsign.lowercase(Locale.ROOT).contains(q)
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 12.dp)
    ) {
        if (matchingPeers.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(matchingPeers) { peer ->
                    Box(
                        modifier = Modifier
                            .background(BubbleGemma, RoundedCornerShape(16.dp))
                            .border(1.dp, AccentBorder.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
                            .clickable {
                                val lastAt = text.lastIndexOf('@')
                                if (lastAt != -1) {
                                    val prefix = text.substring(0, lastAt)
                                    text = "$prefix@${peer.name} "
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = peer.callsign,
                            color = TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(BubbleUser, RoundedCornerShape(24.dp))
                .border(1.dp, AccentBorder, RoundedCornerShape(24.dp))
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
        // Sparkle / Image Attachment Button(s)
        val currentImages = remember(attachedImages, attachedImage) {
            if (attachedImages.isNotEmpty()) attachedImages else listOfNotNull(attachedImage)
        }
        if (currentImages.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                currentImages.take(2).forEach { bmp ->
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onClearImage() },
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Attached Image",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }
                }
            }
        } else {
            Text(
                text = "✧",
                color = when (voiceState) {
                    VoiceState.RECORDING -> colorRecording
                    VoiceState.CONFIRM -> colorConfirm
                    else -> colorIdle
                },
                fontSize = 26.sp,
                modifier = Modifier
                    .size(44.dp)
                    .alpha(if (voiceState == VoiceState.RECORDING || voiceState == VoiceState.CONFIRM) pulseAlpha else 1f)
                    .clickable { onPickImage() }
                    .padding(4.dp),
                textAlign = TextAlign.Center
            )
        }
        
        // Center Text Input / Voice Status Field
        Box(
            modifier = Modifier
                .weight(1f)
                .clickable {
                    // Tap text area to cancel recording or confirm mode (escape hatch)
                    if (voiceState != VoiceState.IDLE) {
                        audioRecorder.stopRecording()
                        recordingJob?.cancel()
                        pendingAudio = null
                        voiceState = VoiceState.IDLE
                        com.ghost.api.services.TTSManager.stopAll()
                    }
                }
                .padding(12.dp)
        ) {
            BasicTextField(
                value = text,
                onValueChange = { 
                    if (voiceState == VoiceState.IDLE) {
                        text = it 
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(color = TextPrimary, fontSize = 15.sp),
                cursorBrush = SolidColor(TextPrimary),
                enabled = voiceState == VoiceState.IDLE,
                decorationBox = { innerTextField ->
                    if (text.isEmpty()) {
                        val hint = when {
                            currentImages.size > 1 -> "[📎 2 images attached]"
                            currentImages.size == 1 -> "[📎 Image attached]"
                            voiceState == VoiceState.RECORDING -> "Recording..."
                            voiceState == VoiceState.CONFIRM -> "Send or tap here to cancel"
                            else -> Constants.getUserGlyph(prefs)
                        }
                        val hintColor = when (voiceState) {
                            VoiceState.RECORDING -> colorRecording
                            VoiceState.CONFIRM -> colorConfirm
                            else -> Color(0x44FFFFFF)
                        }
                        Text(hint, color = hintColor, fontSize = 15.sp)
                    }
                    innerTextField()
                }
            )
        }
        
        // Right Action Button (Dynamic State Machine: Text Send / Voice Record / Confirm Send)
        if (text.isNotBlank() || currentImages.isNotEmpty()) {
            // Text or image is ready: Electric cobalt send arrow
            Text(
                text = "➤",
                color = colorSend,
                fontSize = 22.sp,
                modifier = Modifier
                    .size(44.dp)
                    .clickable { 
                        onSendMessage(text)
                        text = ""
                    }
                    .padding(10.dp),
                textAlign = TextAlign.Center
            )
        } else {
            // No text: Voice state button
            val (btnGlyph, btnColor, btnAlpha) = when (voiceState) {
                VoiceState.IDLE -> Triple(CIRCLE_GLYPH, colorIdle, 0.85f)
                VoiceState.RECORDING -> Triple(CIRCLE_GLYPH, colorRecording, pulseAlpha)
                VoiceState.CONFIRM -> Triple("➤", colorConfirm, pulseAlpha)
            }

            Text(
                text = btnGlyph,
                color = btnColor,
                fontSize = if (btnGlyph == "➤") 22.sp else 20.sp,
                modifier = Modifier
                    .size(44.dp)
                    .alpha(btnAlpha)
                    .clickable {
                        when (voiceState) {
                            VoiceState.IDLE -> {
                                if (!audioRecorder.hasPermission()) {
                                    com.ghost.api.ui.GhostHudDispatcher.show(context, "Microphone permission required")
                                } else {
                                    // Shut up TTS immediately when user initiates microphone input
                                    com.ghost.api.services.TTSManager.stopAll()
                                    voiceState = VoiceState.RECORDING
                                    pendingAudio = null
                                    recordingJob = coroutineScope.launch {
                                        val audio = withContext(Dispatchers.IO) {
                                            audioRecorder.record(30, false)
                                        }
                                        if (audio != null && audio.isNotEmpty()) {
                                            pendingAudio = audio
                                            voiceState = VoiceState.CONFIRM
                                        } else {
                                            voiceState = VoiceState.IDLE
                                        }
                                    }
                                }
                            }
                            VoiceState.RECORDING -> {
                                audioRecorder.stopRecording()
                                com.ghost.api.services.TTSManager.stopAll()
                            }
                            VoiceState.CONFIRM -> {
                                val audio = pendingAudio
                                if (audio != null && audio.isNotEmpty()) {
                                    onSendAudio(audio)
                                }
                                pendingAudio = null
                                voiceState = VoiceState.IDLE
                            }
                        }
                    }
                    .padding(10.dp),
                textAlign = TextAlign.Center
            )
        }
    }
    }
}

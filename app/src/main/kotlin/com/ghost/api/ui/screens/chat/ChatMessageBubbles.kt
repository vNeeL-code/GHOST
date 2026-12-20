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

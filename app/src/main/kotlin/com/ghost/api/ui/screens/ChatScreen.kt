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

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

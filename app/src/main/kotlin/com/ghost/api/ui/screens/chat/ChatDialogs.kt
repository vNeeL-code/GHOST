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

internal fun saveAiReport(context: Context, response: String, reason: String, details: String) {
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

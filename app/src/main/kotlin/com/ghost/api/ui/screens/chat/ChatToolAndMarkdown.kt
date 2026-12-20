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
internal fun extractToolInvocations(content: String): List<ToolInvocation> {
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
internal fun buildMarkdownAnnotatedString(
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

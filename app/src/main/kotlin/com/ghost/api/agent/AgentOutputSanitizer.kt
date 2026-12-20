package com.ghost.api.agent

import java.util.Locale

/**
 * Pure, stateless output sanitization, telemetry-leak suppression, echo/meltdown detection,
 * emoji grapheme extraction, and TTS cleaning helpers extracted from [GhostAgent].
 */
object AgentOutputSanitizer {

    private val BARE_TELEMETRY_LINE_REGEX = Regex(
        """^(?:Battery:|Thermals:|💡\s*\d|🌐\s*(?:WiFi|Mobile|Offline)|📐\s*(?:flat|upright|tilted|face|portrait|landscape)|⏱️\s*\d|📬\s*Active Notifications:)"""
    )

    fun isToolInvocation(buffer: CharSequence): Boolean {
        val s = buffer.trimStart()
        return s.startsWith("call:") ||
            s.startsWith("<|tool") ||
            s.startsWith("execute_action") ||
            s.startsWith("runMcpTool")
    }

    /**
     * Returns true ONLY while the streaming output is still inside a leading leaked
     * telemetry/context/intent header. Exits cleanly on `[/`, `]`, or a blank line so
     * streaming TTS is never trapped silent for the rest of the turn.
     */
    fun isInsideLeadingMetaBlock(buf: CharSequence): Boolean {
        val trimmed = buf.toString().trimStart()
        if (trimmed.isEmpty()) return false

        // Multi-line [Context / [Live Sensory / [Telemetry / [Perception blocks
        if (trimmed.startsWith("[Context", ignoreCase = true) ||
            trimmed.startsWith("[Live Sensory", ignoreCase = true) ||
            trimmed.startsWith("[Telemetry", ignoreCase = true) ||
            trimmed.startsWith("[Perception", ignoreCase = true)
        ) {
            if (trimmed.contains("[/", ignoreCase = true)) return false
            if (trimmed.contains("\n\n")) return false
            return true
        }

        // Single-line [Sensory: ...] / [Intent Hints: ...] / [Operator action ...] headers
        if (trimmed.startsWith("[Sensory", ignoreCase = true) ||
            trimmed.startsWith("[Intent", ignoreCase = true) ||
            trimmed.startsWith("[Operator action", ignoreCase = true)
        ) {
            if (trimmed.contains(']') || trimmed.contains('\n')) return false
            return true
        }

        // Bare leading telemetry lines (e.g. "Battery: 35%\nThermals: ...") without bracket tags
        val lines = trimmed.lines()
        if (BARE_TELEMETRY_LINE_REGEX.containsMatchIn(lines.first().trim())) {
            val lastLine = lines.last().trim()
            return lastLine.isEmpty() || BARE_TELEMETRY_LINE_REGEX.containsMatchIn(lastLine)
        }

        return false
    }

    /**
     * Detects KV-cache echo loops (e.g. repeated voice-message/timestamp envelopes)
     * or verbatim user-message mirroring so GhostAgent can reset the poisoned conversation
     * and retry cleanly before polluting conversation history.
     */
    fun detectEchoOrMeltdown(response: String, userMessage: String): Boolean {
        val clean = response.trim()
        if (clean.isBlank()) return false

        // 1. Leaked internal voice/envelope directives
        if (clean.contains("operator has sent a voice message", ignoreCase = true) ||
            clean.contains("[Operator action", ignoreCase = true) ||
            clean.contains("I need a tool result to synthesize", ignoreCase = true)
        ) {
            return true
        }

        // 2. Repeated identical lines (3+ occurrences of the same non-trivial line)
        val nonEmptyLines = clean.lines().map { it.trim() }.filter { it.length >= 8 }
        if (nonEmptyLines.size >= 4) {
            val maxRepeat = nonEmptyLines.groupingBy { it.lowercase(Locale.ROOT) }.eachCount().values.maxOrNull() ?: 0
            if (maxRepeat >= 3) return true
        }

        // 3. Verbatim mirror of a non-trivial user message (>75% word overlap, similar length)
        val cleanUser = userMessage.trim()
        if (cleanUser.length >= 30 && clean.length in (cleanUser.length / 2)..((cleanUser.length * 1.45).toInt())) {
            val normResp = clean.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9\s]"""), " ")
            val normUser = cleanUser.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9\s]"""), " ")
            if (SessionMemoryCompactor.wordOverlapRatio(normResp, normUser) >= 0.75) {
                return true
            }
        }

        return false
    }

    fun sanitizeAgentOutput(raw: String, assistantCallSign: String): String {
        var text = raw
        // 1. Strip thought channels (completed or trailing)
        text = text
            .replace(Regex("""<\|channel>thought.*?<channel\|>""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""<think>.*?</think>""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""<\|channel>thought.*""", RegexOption.DOT_MATCHES_ALL), "")

        // 2. Strip any sensory telemetry preamble ending in closing tags
        text = text.replace(
            Regex("""^[\s\S]*?\[/(?:Context|Live Sensory Grounding|Sensory Grounding|Telemetry|Perception|Intent Hints)\]\s*""", RegexOption.IGNORE_CASE),
            ""
        )

        // 3. Strip any full [Context: ...] ... [/Context] blocks anywhere in text
        text = text.replace(
            Regex("""\[(?:Context|Live Sensory Grounding|Sensory Grounding|Telemetry|Perception|Intent Hints):?[\s\S]*?\[/(?:Context|Live Sensory Grounding|Sensory Grounding|Telemetry|Perception|Intent Hints)\]\s*""", RegexOption.IGNORE_CASE),
            ""
        )

        // 4. Strip any standalone opening or closing context/telemetry/perception/sensory/response tags
        text = text.replace(
            Regex("""\[/?(?:Context|Live Sensory Grounding|Sensory Grounding|Sensory|Telemetry|Perception|Intent Hints|Internal hardware perception|Internal perception|Operator action|Response)(?:[:\s—-][^\]]*)?\]\s*""", RegexOption.IGNORE_CASE),
            ""
        )
        // 4a. Strip unclosed leading bracketed meta-lines
        text = text.replace(
            Regex("""^(?:\[(?:Intent Hints|Context|Sensory|Telemetry|Operator action)[^\n]*\n+)+""", RegexOption.IGNORE_CASE),
            ""
        )

        // 4b. Strip raw LiteRT tool-response echoes (e.g. "response:peer{...}") if leaked into reply text
        text = text.replace(Regex("""^response:[a-zA-Z0-9_]+\{[^}]*\}\s*""", RegexOption.IGNORE_CASE), "")

        // 4c. Strip bare leading sensor-telemetry lines if Gemma echoed [Context] body without wrapper tags
        val lines = text.lines()
        val firstNonTelemetryIdx = lines.indexOfFirst { line ->
            val trimmed = line.trim()
            trimmed.isNotEmpty() && !BARE_TELEMETRY_LINE_REGEX.containsMatchIn(trimmed)
        }
        if (firstNonTelemetryIdx > 0) {
            text = lines.drop(firstNonTelemetryIdx).joinToString("\n")
        }

        // 5. Clean callsign prefix and echoed prompt header if model emitted it
        val escapedCallSign = Regex.escape(assistantCallSign)
        text = text
            .replace(Regex("""^(?:\[\d{1,2}:\d{2}(?:\s*[ap]m)?\]|[\w\s:·-]{0,16}\]:?)\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^Δ\s*[^\n]{0,24}?\s*∇:?\s*"""), "")
            .replace(Regex("""^✧\s*$escapedCallSign:?\s*"""), "")
            .replace(Regex("""^$escapedCallSign:\s*"""), "")

        // 6. Clean stuttering time tokens (e.g. "8:0000 PM" -> "8:00 PM", "2:000" -> "2:00")
        text = com.ghost.api.logic.TimePreprocessor.sanitizeTimeTokens(text)

        // 7. Clean degenerate contraction stutters and repeated pronoun/word loops
        text = text
            .replace(Regex("""\bIt's(?:'s)+\b""", RegexOption.IGNORE_CASE), "It's")
            .replace(Regex("""\bI'm(?:'[ms])+\b""", RegexOption.IGNORE_CASE), "I'm")
            .replace(Regex("""\bdon'm\b""", RegexOption.IGNORE_CASE), "don't")
            .replace(Regex("""\bI's\b"""), "I'm")
            .replace(Regex("""(?:\b(?:I'm|I's|It's|I)\s+){2,}(?:I'm|I's|It's|I)\b""", RegexOption.IGNORE_CASE), "I'm")
            .replace(Regex("""\b(\w+)(?:\s+\1\b){2,}""", RegexOption.IGNORE_CASE), "$1")
            .replace(Regex("""\bmuch more eff\.{2,}""", RegexOption.IGNORE_CASE), "much more efficient.")

        return text.trim()
    }

    private fun isEmojiCodePoint(cp: Int): Boolean {
        return (cp in 0x1F300..0x1FAFF) ||
            (cp in 0x2600..0x27BF) ||
            (cp in 0x1F1E6..0x1F1FF) ||
            (cp == 0x231A || cp == 0x231B || cp in 0x23E9..0x23F3 || cp in 0x23F8..0x23FA) ||
            (cp == 0x2B50 || cp == 0x2B55 || cp == 0x3030 || cp == 0x303D || cp == 0x3297 || cp == 0x3299)
    }

    /**
     * Extracts the first full emoji grapheme cluster (preserving variation selectors, skin-tone modifiers,
     * regional indicator flag pairs, and ZWJ sequences). Never matches ASCII/pipe characters.
     */
    fun extractFirstEmoji(text: String): String? {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val charCount = Character.charCount(cp)
            if (isEmojiCodePoint(cp)) {
                var end = i + charCount
                while (end < text.length) {
                    val nextCp = Character.codePointAt(text, end)
                    val nextCount = Character.charCount(nextCp)
                    if (nextCp == 0xFE0F || nextCp in 0x1F3FB..0x1F3FF ||
                        (cp in 0x1F1E6..0x1F1FF && nextCp in 0x1F1E6..0x1F1FF)
                    ) {
                        end += nextCount
                    } else if (nextCp == 0x200D && end + nextCount < text.length) {
                        val afterZwj = Character.codePointAt(text, end + nextCount)
                        end += nextCount + Character.charCount(afterZwj)
                    } else {
                        break
                    }
                }
                return text.substring(i, end)
            }
            i += charCount
        }
        return null
    }

    fun containsEmoji(text: String): Boolean = extractFirstEmoji(text) != null

    fun wrapResponse(raw: String, assistantCallSign: String): String {
        val trimmed = raw.trimStart()
        if (trimmed.startsWith("[Context", ignoreCase = true) ||
            trimmed.startsWith("[Sensory", ignoreCase = true) ||
            trimmed.startsWith("[Telemetry", ignoreCase = true) ||
            trimmed.startsWith("[Perception", ignoreCase = true) ||
            trimmed.startsWith("[Intent Hints", ignoreCase = true)
        ) {
            val hasClosing = trimmed.contains("[/Context]", ignoreCase = true) ||
                trimmed.contains("[/Sensory", ignoreCase = true) ||
                trimmed.contains("[/Telemetry", ignoreCase = true) ||
                trimmed.contains("[/Perception", ignoreCase = true) ||
                trimmed.contains("[/Intent Hints", ignoreCase = true)
            if (!hasClosing) {
                return ""
            }
        }
        return sanitizeAgentOutput(raw, assistantCallSign)
    }

    fun cleanForTTS(text: String, assistantCallSign: String): String {
        return sanitizeAgentOutput(text, assistantCallSign)
            .replace(Regex("""call:[a-z_]+\{.*?\}"""), "")
            .replace(Regex("""[#*`_~]"""), "")
            .replace(Regex("""https?://\S+"""), "link")
            .replace(Regex("""[^\p{L}\p{N}\p{P}\p{Z}]"""), "") // Remove emojis and special symbols
            .trim()
    }
}

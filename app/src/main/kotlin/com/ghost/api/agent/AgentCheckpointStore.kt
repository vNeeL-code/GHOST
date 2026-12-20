package com.ghost.api.agent

import com.google.gson.Gson
import timber.log.Timber
import java.io.File
import java.util.Locale

/**
 * Persists and self-heals [GhostAgent] checkpoints and handles clean turn/word-boundary compaction splits.
 */
class AgentCheckpointStore(
    private val checkpointFile: File,
    private val gson: Gson = Gson()
) {
    fun save(historySnapshot: List<AgentMessage>, turnCount: Int, rollingMemory: String) {
        try {
            val state = GhostAgent.AgentState(
                conversationHistory = historySnapshot,
                turnCount = turnCount,
                rollingMemory = rollingMemory
            )
            checkpointFile.parentFile?.mkdirs()
            checkpointFile.writeText(gson.toJson(state))
            Timber.d("AgentCheckpointStore: Checkpoint saved (${historySnapshot.size} messages)")
        } catch (e: Exception) {
            Timber.w(e, "AgentCheckpointStore: Checkpoint save failed")
        }
    }

    fun restore(sanitizeAssistant: (String) -> String): GhostAgent.AgentState? {
        return try {
            if (!checkpointFile.exists()) return null
            val json = checkpointFile.readText()
            val state = gson.fromJson(json, GhostAgent.AgentState::class.java) ?: return null

            val sanitizedHistory = state.conversationHistory.mapNotNull { msg ->
                val clean = if (msg.role == "assistant") sanitizeAssistant(msg.content) else msg.content.trim()
                if (clean.isBlank()) null else msg.copy(content = clean)
            }

            // Self-heal rollingMemory from any older mid-word "..." truncations or repeated state-attractor bullets
            val seenMem = mutableListOf<String>()
            val cleanedMemLines = sanitizeAssistant(state.rollingMemory)
                .lines()
                .mapNotNull { line ->
                    val trimmed = line.trim().replace(Regex("""\w*\.\.\.$"""), "").trim()
                    if (trimmed.isBlank()) return@mapNotNull null
                    val norm = trimmed.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9\s]"""), "")
                    val isDup = seenMem.any { prev ->
                        prev == norm || SessionMemoryCompactor.wordOverlapRatio(prev, norm) > 0.55
                    }
                    if (isDup) null else {
                        seenMem.add(norm)
                        trimmed
                    }
                }

            val healedRolling = cleanedMemLines.takeLast(8).joinToString("\n")
            Timber.i("AgentCheckpointStore: Restored checkpoint with ${sanitizedHistory.size} messages (Turn: ${state.turnCount})")
            GhostAgent.AgentState(
                conversationHistory = sanitizedHistory,
                turnCount = state.turnCount,
                rollingMemory = healedRolling,
                timestamp = state.timestamp
            )
        } catch (e: Exception) {
            Timber.w(e, "AgentCheckpointStore: Restore checkpoint failed")
            null
        }
    }

    companion object {
        /**
         * Trims text to at most [maxChars] without slicing mid-word (prefers last newline or space).
         */
        fun trimAtWordBoundary(text: String, maxChars: Int): String {
            val trimmed = text.trim()
            if (trimmed.length <= maxChars) return trimmed
            val slice = trimmed.substring(0, maxChars)
            val lastNewline = slice.lastIndexOf('\n')
            if (lastNewline >= (maxChars * 0.65f).toInt()) {
                return slice.substring(0, lastNewline).trimEnd()
            }
            val lastSpace = slice.lastIndexOf(' ')
            return if (lastSpace >= (maxChars * 0.65f).toInt()) {
                slice.substring(0, lastSpace).trimEnd()
            } else {
                slice.trimEnd()
            }
        }

        /**
         * Splits [history] into (toCompact, toKeep) targeting [keepCount] trailing messages while ensuring
         * the kept tail never starts with orphaned `assistant` turns detached from their `user` prompt.
         */
        fun alignKeptHistoryToUserStart(
            history: List<AgentMessage>,
            keepCount: Int
        ): Pair<List<AgentMessage>, List<AgentMessage>> {
            if (history.size <= keepCount) return emptyList<AgentMessage>() to history.toList()
            var splitIdx = history.size - keepCount
            if (history[splitIdx].role != "user") {
                if (splitIdx > 0 && history[splitIdx - 1].role == "user") {
                    splitIdx -= 1
                } else {
                    while (splitIdx < history.size && history[splitIdx].role != "user") {
                        splitIdx++
                    }
                }
            }
            return history.subList(0, splitIdx).toList() to history.subList(splitIdx, history.size).toList()
        }
    }
}

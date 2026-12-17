package com.ghost.api.agent

import android.content.Context
import android.graphics.Bitmap
import com.ghost.api.Constants
import com.ghost.api.GemmaEngine
import com.ghost.api.LlmBackend
import com.ghost.api.database.MemoryManager
import com.ghost.api.hardware.SensorFusionManager
import com.ghost.api.logic.ContextManager
import com.ghost.api.logic.IntentBagger
import com.ghost.api.skills.SkillManager
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * GhostAgent - Lean Google ADK / Edge Gallery Aligned On-Device Agent Runtime.
 *
 * Replaces the legacy 1,785-line monolithic KoogAgent. Leverages dynamic MCP tool
 * routing via GhostMcpTool, enabling Gemma 4 E4B (Frontier) and E2B (Compact) to run
 * reliably within a strict 1,200-1,536 token budget on mobile GPU without LMK termination.
 */
class GhostAgent(
    private val context: Context,
    private val llmEngine: LlmBackend,
    private val sensorManager: SensorFusionManager,
    private val contextManager: ContextManager,
    private val skillManager: SkillManager,
    private val checkpointDir: File,
    private val mcpTool: GhostMcpTool,
    private val callbacks: AgentPlatformCallbacks? = null
) {
    enum class SystemEventType {
        THERMAL_THROTTLE,
        THERMAL_CRITICAL,
        LOW_BATTERY,
        KV_CACHE_FLUSH,
        CHECKPOINT_NOW
    }

    data class AgentState(
        val conversationHistory: List<AgentMessage>,
        val turnCount: Int,
        val rollingMemory: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    private val gson = Gson()
    private val checkpointFile = File(checkpointDir, "ghost_agent_checkpoint.json")
    private val memoryManager by lazy { MemoryManager(context) }
    private val agentScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val inferenceMutex = Mutex()

    @Volatile var isReady: Boolean = false
        private set

    private val _conversationHistory = java.util.Collections.synchronizedList(mutableListOf<AgentMessage>())
    val conversationHistory: List<AgentMessage>
        get() = synchronized(_conversationHistory) { _conversationHistory.toList() }

    fun getRecentConversationTurns(maxTurns: Int = 3): List<AgentMessage> {
        return synchronized(_conversationHistory) {
            _conversationHistory.takeLast(maxTurns * 2).toList()
        }
    }

    private val turnCount = AtomicInteger(0)
    private var turnsSinceKvFlush = 0
    private var rollingMemory = ""
    private var lastInferenceTime = 0L

    // Sentence or major clause boundary for low-latency streaming TTS dispatch
    private val sentenceBoundaryRegex = Regex("""(?<!\b(?:Mr|Mrs|Ms|Dr|e\.g|i\.e|vs|etc|approx|Jan|Feb|Mar|Apr|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\.)(?<!\d)([.!?]+['"”’)]*|[,:;\n—–-]+)(?:\s+|\n+)""")

    private fun isToolInvocation(buffer: CharSequence): Boolean {
        val s = buffer.trimStart()
        return s.startsWith("call:") ||
               s.startsWith("<|tool") ||
               s.startsWith("execute_action") ||
               s.startsWith("runMcpTool")
    }

    // Media queues
    data class QueuedImage(val bitmap: Bitmap, val uri: String?)
    private val imageQueue = ConcurrentLinkedQueue<QueuedImage>()
    private val audioQueue = ConcurrentLinkedQueue<ByteArray>()

    @Volatile private var lastExecutedToolName: String? = null
    @Volatile private var lastExecutedToolResult: String? = null
    @Volatile private var toolExecutedInCurrentTurn = false
    @Volatile private var toolSpokeFlavorTts = false
    @Volatile private var lastToolFlavorPhrase: String? = null
    @Volatile private var pendingToolCompaction = false
    @Volatile private var activeTurnStepFlush: (() -> Unit)? = null

    // Short-lived carryover of the last knowledge tool result so a mid-thread softReset()
    // doesn't wipe findings the Operator is literally following up on in the very next turn.
    @Volatile private var recentToolCarryoverName: String? = null
    @Volatile private var recentToolCarryoverExcerpt: String? = null
    @Volatile private var recentToolCarryoverTurnsLeft: Int = 0

    private fun extractTimerDurationLabel(params: String): String {
        val secFromKey = Regex("""(?i)\b(?:seconds?|secs?|duration)\s*[:=]\s*["']?(\d+)["']?""").find(params)?.groupValues?.get(1)?.toIntOrNull()
        val sec = secFromKey ?: com.ghost.api.hardware.SystemToolSet.parseDurationSeconds(params)
        return if (sec != null && sec > 0) com.ghost.api.hardware.SystemToolSet.formatDuration(sec) else "countdown"
    }

    init {
        // Wire tool lifecycle hooks
        mcpTool.onToolExecuting = { toolName, params ->
            // Finalize any pre-tool ReAct commentary as its own async-chat bubble before the next step
            activeTurnStepFlush?.invoke()
            val userTitle = Constants.getUserTitle(context)
            val hudText = when (toolName.lowercase()) {
                "app", "open_app" -> {
                    val appName = try { JSONObject(params).optString("name", "") } catch (e: Exception) { "" }
                    if (appName.isNotBlank()) com.ghost.api.logic.ActionFlavorTexts.appLaunchHud(appName, userTitle) else "Executing: $toolName..."
                }
                "flashlight", "toggle_torch" -> {
                    val isTorchOn = params.contains("ON", ignoreCase = true) || params.contains("true", ignoreCase = true)
                    com.ghost.api.logic.ActionFlavorTexts.torchHud(isTorchOn)
                }
                "alarm", "set_alarm" -> {
                    val h = try { JSONObject(params).optInt("hour", -1) } catch (e: Exception) { -1 }
                    val m = try { JSONObject(params).optInt("minutes", JSONObject(params).optInt("minute", 0)) } catch (e: Exception) { 0 }
                    if (h >= 0) com.ghost.api.logic.ActionFlavorTexts.alarmHud("$h:${m.toString().padStart(2, '0')}") else "Executing: $toolName..."
                }
                "timer" -> {
                    com.ghost.api.logic.ActionFlavorTexts.timerHud(extractTimerDurationLabel(params))
                }
                "volume" -> {
                    val isMute = params.contains("mute", ignoreCase = true)
                    val level = Regex("""(?:level|volume)=(\d+)""").find(params)?.groupValues?.get(1)
                    com.ghost.api.logic.ActionFlavorTexts.volumeHud(level, isMute)
                }
                "music", "media" -> {
                    val action = Regex("""(?:action=)?(play|pause|next|skip|prev|stop)""").find(params.lowercase())?.groupValues?.get(1) ?: "action"
                    com.ghost.api.logic.ActionFlavorTexts.musicHud(action)
                }
                "status" -> com.ghost.api.logic.ActionFlavorTexts.statusHud(userTitle)
                "execute_command" -> {
                    val cmdLower = params.lowercase()
                    when {
                        cmdLower.contains("volume") -> {
                            val isMute = params.contains("mute", ignoreCase = true)
                            val level = Regex("""(?:level|volume)=(\d+)""").find(params)?.groupValues?.get(1)
                            com.ghost.api.logic.ActionFlavorTexts.volumeHud(level, isMute)
                        }
                        cmdLower.contains("status") -> com.ghost.api.logic.ActionFlavorTexts.statusHud(userTitle)
                        cmdLower.contains("music") || cmdLower.contains("media") -> {
                            val action = Regex("""(?:action=)?(play|pause|next|skip|prev|stop)""").find(cmdLower)?.groupValues?.get(1) ?: "action"
                            com.ghost.api.logic.ActionFlavorTexts.musicHud(action)
                        }
                        cmdLower.contains("timer") -> {
                            com.ghost.api.logic.ActionFlavorTexts.timerHud(extractTimerDurationLabel(params))
                        }
                        else -> "Executing: $toolName..."
                    }
                }
                else -> "Executing: $toolName..."
            }
            callbacks?.onThoughtUpdated(hudText)
            callbacks?.updateNotification("Tool: $toolName")
        }
        mcpTool.onToolExecuted = { toolName, params, result ->
            callbacks?.onThoughtUpdated("Completed: $toolName")
            lastExecutedToolName = toolName
            lastExecutedToolResult = result
            toolExecutedInCurrentTurn = true

            val userTitle = Constants.getUserTitle(context)

            // Trigger wire-speed flavor TTS for screen exit or void hardware toggles
            when (toolName.lowercase()) {
                "app", "open_app" -> {
                    val appName = try { JSONObject(params).optString("name", "") } catch (e: Exception) { "" }
                    if (appName.isNotBlank()) {
                        val phrase = com.ghost.api.logic.ActionFlavorTexts.appLaunchTts(appName, userTitle)
                        lastToolFlavorPhrase = phrase
                        callbacks?.speak(phrase)
                        toolSpokeFlavorTts = true
                    }
                }
                "flashlight", "toggle_torch" -> {
                    val isTorchOn = params.contains("ON", ignoreCase = true) || params.contains("true", ignoreCase = true)
                    val phrase = com.ghost.api.logic.ActionFlavorTexts.torchTts(isTorchOn)
                    lastToolFlavorPhrase = phrase
                    callbacks?.speak(phrase)
                    toolSpokeFlavorTts = true
                }
                "volume" -> {
                    val isMute = params.contains("mute", ignoreCase = true)
                    val level = Regex("""(?:level|volume)=(\d+)""").find(params)?.groupValues?.get(1)
                    val phrase = com.ghost.api.logic.ActionFlavorTexts.volumeTts(level, isMute)
                    lastToolFlavorPhrase = phrase
                    callbacks?.speak(phrase)
                    toolSpokeFlavorTts = true
                }
                "music", "media" -> {
                    val action = Regex("""(?:action=)?(play|pause|next|skip|prev|stop)""").find(params.lowercase())?.groupValues?.get(1) ?: "play"
                    val phrase = com.ghost.api.logic.ActionFlavorTexts.musicTts(action)
                    lastToolFlavorPhrase = phrase
                    callbacks?.speak(phrase)
                    toolSpokeFlavorTts = true
                }
                "status" -> {
                    val phrase = com.ghost.api.logic.ActionFlavorTexts.statusTts(userTitle)
                    lastToolFlavorPhrase = phrase
                    callbacks?.speak(phrase)
                    toolSpokeFlavorTts = true
                }
                "alarm", "set_alarm" -> {
                    val h = try { JSONObject(params).optInt("hour", -1) } catch (e: Exception) { -1 }
                    val m = try { JSONObject(params).optInt("minutes", JSONObject(params).optInt("minute", 0)) } catch (e: Exception) { 0 }
                    val timeStr = if (h >= 0) "$h:${m.toString().padStart(2, '0')}" else "target time"
                    val phrase = com.ghost.api.logic.ActionFlavorTexts.alarmTts(timeStr)
                    lastToolFlavorPhrase = phrase
                    callbacks?.speak(phrase)
                    toolSpokeFlavorTts = true
                }
                "timer" -> {
                    val phrase = com.ghost.api.logic.ActionFlavorTexts.timerTts(extractTimerDurationLabel(params))
                    lastToolFlavorPhrase = phrase
                    callbacks?.speak(phrase)
                    toolSpokeFlavorTts = true
                }
                "execute_command" -> {
                    val cmdLower = params.lowercase()
                    when {
                        cmdLower.contains("volume") -> {
                            val isMute = params.contains("mute", ignoreCase = true)
                            val level = Regex("""(?:level|volume)=(\d+)""").find(params)?.groupValues?.get(1)
                            val phrase = com.ghost.api.logic.ActionFlavorTexts.volumeTts(level, isMute)
                            lastToolFlavorPhrase = phrase
                            callbacks?.speak(phrase)
                            toolSpokeFlavorTts = true
                        }
                        cmdLower.contains("status") -> {
                            val phrase = com.ghost.api.logic.ActionFlavorTexts.statusTts(userTitle)
                            lastToolFlavorPhrase = phrase
                            callbacks?.speak(phrase)
                            toolSpokeFlavorTts = true
                        }
                        cmdLower.contains("music") || cmdLower.contains("media") -> {
                            val action = Regex("""(?:action=)?(play|pause|next|skip|prev|stop)""").find(cmdLower)?.groupValues?.get(1) ?: "play"
                            val phrase = com.ghost.api.logic.ActionFlavorTexts.musicTts(action)
                            lastToolFlavorPhrase = phrase
                            callbacks?.speak(phrase)
                            toolSpokeFlavorTts = true
                        }
                        cmdLower.contains("timer") -> {
                            val phrase = com.ghost.api.logic.ActionFlavorTexts.timerTts(extractTimerDurationLabel(params))
                            lastToolFlavorPhrase = phrase
                            callbacks?.speak(phrase)
                            toolSpokeFlavorTts = true
                        }
                    }
                }
            }
        }
    }

    suspend fun initialize() {
        try {
            Timber.i("GhostAgent: Initializing...")
            restoreCheckpoint()

            val initialPrompt = buildSystemPrompt()
            llmEngine.softReset(initialPrompt, listOf(mcpTool))
            isReady = true
            Timber.i("GhostAgent: Ready (Battery: ${getBatteryLevel()}%)")
        } catch (e: Exception) {
            Timber.e(e, "GhostAgent: Failed to initialize")
            isReady = true // allow retry
        }
    }

    fun shutdown() {
        isReady = false
        checkpoint()
        agentScope.cancel()
        Timber.i("GhostAgent: Shutdown complete")
    }

    suspend fun softReset() {
        inferenceMutex.withLock {
            turnsSinceKvFlush = 0
            val prompt = buildSystemPrompt()
            llmEngine.softReset(prompt, listOf(mcpTool))
            Timber.i("GhostAgent: Soft reset complete")
        }
    }

    fun offerImage(bmp: Bitmap, uri: String? = null) {
        imageQueue.offer(QueuedImage(bmp, uri))
        Timber.d("GhostAgent: Image queued (${imageQueue.size} in queue)")
    }

    fun offerAudio(audio: ByteArray) {
        audioQueue.offer(audio)
        Timber.d("GhostAgent: Audio queued (${audio.size} bytes)")
    }

    private fun drainMedia(): Pair<List<QueuedImage>, ByteArray?> {
        val images = mutableListOf<QueuedImage>()
        while (!imageQueue.isEmpty()) {
            imageQueue.poll()?.let { images.add(it) }
        }
        val audioBytes = if (!audioQueue.isEmpty()) {
            val stream = ByteArrayOutputStream()
            while (!audioQueue.isEmpty()) {
                audioQueue.poll()?.let { stream.write(it) }
            }
            stream.toByteArray()
        } else null
        return Pair(images, audioBytes)
    }

    fun recordToolChars(charCount: Int) {
        // Track output token budget — defer compaction until the next safe turn boundary
        // under inferenceMutex so we never close the native Conversation while a tool call is on the C++ stack.
        // Only flag heavy tool outputs (>4000 chars); normal search snippets should not wipe KV on the very next turn.
        if (charCount > 4000) {
            pendingToolCompaction = true
        }
    }

    fun sendSystemEvent(type: SystemEventType, payload: String? = null) {
        agentScope.launch {
            when (type) {
                SystemEventType.KV_CACHE_FLUSH -> softReset()
                SystemEventType.CHECKPOINT_NOW -> checkpoint()
                SystemEventType.THERMAL_CRITICAL -> {
                    Timber.w("GhostAgent: Thermal critical received, throttling...")
                }
                else -> Timber.d("GhostAgent: System event $type received")
            }
        }
    }

    /**
     * Core inference turn: Processes user query through the ADK ReAct loop.
     */
    suspend fun processUserMessage(
        message: String,
        sessionId: String = UUID.randomUUID().toString(),
        isDream: Boolean = false,
        promptHint: String? = null
    ): String? = inferenceMutex.withLock {
        if (!isReady) return "System is still initializing. Please wait."

        // Interrupt any ongoing speech when operator sends a new turn
        callbacks?.stopSpeaking()

        lastExecutedToolName = null
        lastExecutedToolResult = null
        toolExecutedInCurrentTurn = false
        toolSpokeFlavorTts = false

        val currentTurn = turnCount.incrementAndGet()
        turnsSinceKvFlush++
        Timber.i("🧠 GhostAgent: Turn $currentTurn - Starting (turnsSinceKvFlush=$turnsSinceKvFlush, historySize=${_conversationHistory.size})...")

        val turnStartTime = System.currentTimeMillis()
        val turnStartUah = readBatteryChargeUah()
        val turnStartVolts = readBatteryVoltageV()
        val turnStartCharging = isCharging()

        // 1. Proactive Memory Compaction
        maybeCompactHistory()

        // 2. Perceive sensor grounding (~50 tokens)
        val perceptualBlock = if (isDream) "" else perceive(isAutonomous = message.startsWith("Δ 👾 ∇"))

        // 3. Drain media
        val (queuedImages, audio) = drainMedia()
        val images = queuedImages.map { it.bitmap }
        val turnImageUri = queuedImages.mapNotNull { it.uri }.joinToString("|").takeIf { it.isNotBlank() }

        // 4. Assemble turn input
        val operatorAvatar = getOperatorAvatar()
        val timeFormatter = java.time.format.DateTimeFormatter.ofPattern("EEEE h:mm a", java.util.Locale.getDefault())
        val timeStr = java.time.ZonedDateTime.now().format(timeFormatter)

        val isAutonomous = isDream || message.startsWith("Δ 👾 ∇")
        val imageTag = if (images.isNotEmpty()) {
            val countStr = if (images.size > 1) "${images.size} images" else "image"
            " [Attached: $countStr]"
        } else ""
        val historyContent = if (isAutonomous) {
            if (message.startsWith("Δ 👾 ∇ GHOST:")) message else "Δ 👾 ∇ GHOST: $message"
        } else {
            "Δ $operatorAvatar ∇ [$timeStr]$imageTag: ${if (message.isBlank()) "[shared image]" else message}"
        }

        val userMessage = AgentMessage(
            role = if (isAutonomous) "system" else "user",
            content = historyContent,
            hadImage = images.isNotEmpty(),
            hadAudio = audio != null
        )
        if (!isDream) {
            _conversationHistory.add(userMessage)
        }

        val baggedIntents = if (!isAutonomous && !isDream) {
            try {
                IntentBagger.bagIntents(context, message)
            } catch (e: Exception) {
                Timber.w(e, "IntentBagger failed to evaluate intents")
                emptyList()
            }
        } else emptyList()

        // FAST-PATH: Wire-speed direct dispatch for 100% confidence bare app launches and web links (<10ms)
        val wireSpeedIntent = baggedIntents.firstOrNull { it.isWireSpeedDirect }
        if (wireSpeedIntent != null) {
            val appTarget = wireSpeedIntent.appLabel
            val urlTarget = wireSpeedIntent.browserUrl
            if (!appTarget.isNullOrBlank()) {
                val userTitle = Constants.getUserTitle(context)
                val ttsPhrase = com.ghost.api.logic.ActionFlavorTexts.appLaunchTts(appTarget, userTitle)
                val hudChip = com.ghost.api.logic.ActionFlavorTexts.appLaunchHud(appTarget, userTitle)
                callbacks?.speak(ttsPhrase)
                callbacks?.onThoughtUpdated(hudChip)
                callbacks?.updateNotification("App: $appTarget")
                mcpTool.open_app(appTarget)

                val durationMs = System.currentTimeMillis() - turnStartTime
                val finalOutput = hudChip
                _conversationHistory.add(AgentMessage(role = "assistant", content = finalOutput))
                appendAssistantContext("Fast-Track Action [open_app: $appTarget] — Spoke aloud: \"$ttsPhrase\"")
                callbacks?.onMessageAdded(finalOutput, isUser = false, isComplete = true)
                callbacks?.storeConversationTurn(
                    userMessage = message,
                    response = finalOutput,
                    sessionId = sessionId,
                    imageUri = turnImageUri,
                    userTimestamp = turnStartTime,
                    durationMs = durationMs
                )
                checkpoint()
                Timber.i("⚡ GhostAgent: Wire-speed app launch '$appTarget' dispatched in ${durationMs}ms")
                return finalOutput
            } else if (!urlTarget.isNullOrBlank()) {
                val ttsPhrase = com.ghost.api.logic.ActionFlavorTexts.browserLaunchTts("Browser")
                val hudChip = com.ghost.api.logic.ActionFlavorTexts.browserLaunchHud("Browser")
                callbacks?.speak(ttsPhrase)
                callbacks?.onThoughtUpdated(hudChip)
                callbacks?.updateNotification("Browser: $urlTarget")
                mcpTool.execute_action("open_system_browser_bar", "{\"queryOrUrl\":\"$urlTarget\"}")

                val durationMs = System.currentTimeMillis() - turnStartTime
                val finalOutput = hudChip
                _conversationHistory.add(AgentMessage(role = "assistant", content = finalOutput))
                appendAssistantContext("Fast-Track Action [open_url: $urlTarget] — Spoke aloud: \"$ttsPhrase\"")
                callbacks?.onMessageAdded(finalOutput, isUser = false, isComplete = true)
                callbacks?.storeConversationTurn(
                    userMessage = message,
                    response = finalOutput,
                    sessionId = sessionId,
                    imageUri = turnImageUri,
                    userTimestamp = turnStartTime,
                    durationMs = durationMs
                )
                checkpoint()
                Timber.i("⚡ GhostAgent: Wire-speed URL '$urlTarget' dispatched in ${durationMs}ms")
                return finalOutput
            }
        }

        val intentHints = if (baggedIntents.isNotEmpty()) {
            IntentBagger.formatPromptEnvelope(baggedIntents)
        } else ""

        val promptForModel = buildString {
            if (perceptualBlock.isNotBlank()) {
                append(perceptualBlock)
                append("\n\n")
            }
            if (intentHints.isNotBlank()) {
                append(intentHints)
                append("\n\n")
            }
            if (!promptHint.isNullOrBlank()) {
                append(promptHint)
                append("\n\n")
            }
            append(historyContent)
        }

        // Hard token safety guard: Estimate sequence tokens before passing to native engine
        val maxTokens = llmEngine.maxNumTokens
        val historyChars = synchronized(_conversationHistory) { _conversationHistory.sumOf { it.content.length } }
        val historyTokens = historyChars / 3
        val pastVisionTokens = synchronized(_conversationHistory) { _conversationHistory.count { it.hadImage } * 512 }
        val currentVisionTokens = images.size * 512
        val promptTokens = promptForModel.length / 3
        val estimatedTotal = 1200 + historyTokens + promptTokens + pastVisionTokens + currentVisionTokens // 1200 tokens baseline for system prompt + MCP tool schemas

        if (estimatedTotal > maxTokens - 400 && turnsSinceKvFlush > 0) {
            Timber.w("GhostAgent: Estimated tokens ($estimatedTotal) near ceiling ($maxTokens). Forcing KV cache flush & compaction.")
            compactMemory(force = true)
        }

        val promptTruncationLimit = ((maxTokens - 600) * 3).coerceIn(3500, 24000)
        val boundedPrompt = if (promptForModel.length > promptTruncationLimit) {
            Timber.w("GhostAgent: Truncating overly long prompt (${promptForModel.length} chars) to $promptTruncationLimit chars")
            promptForModel.take(promptTruncationLimit)
        } else {
            promptForModel
        }

        callbacks?.showThinking()

        val responseBuffer = StringBuilder()
        val thoughtBuffer = StringBuilder()
        val ttsSentenceBuffer = StringBuilder()
        val reactStepMessages = mutableListOf<String>()
        var spokenAnyStreamingTts = false
        var inThinkBlock = false
        var streamError: String? = null

        activeTurnStepFlush = {
            if (!isDream) {
                val rawStep = synchronized(responseBuffer) {
                    val s = responseBuffer.toString()
                    responseBuffer.clear()
                    s
                }
                val stepClean = sanitizeAgentOutput(rawStep)
                if (stepClean.isNotBlank() && !isToolInvocation(stepClean) && (stepClean.length >= 4 || containsEmoji(stepClean)) && stepClean != "I'") {
                    synchronized(reactStepMessages) {
                        if (reactStepMessages.lastOrNull() != stepClean) {
                            reactStepMessages.add(stepClean)
                        }
                    }
                    _conversationHistory.add(AgentMessage(role = "assistant", content = stepClean))
                    callbacks?.onMessageAdded(stepClean, isUser = false, isComplete = true)
                }
            }
        }

        try {
            llmEngine.streamResponse(
                prompt = boundedPrompt,
                images = images,
                audioData = audio,
                onToken = { rawToken ->
                    var token = rawToken

                    // Thought extraction
                    if (token.contains("<think>") || token.contains("<|channel>thought")) {
                        inThinkBlock = true
                        thoughtBuffer.clear()
                        callbacks?.onThoughtUpdated("Reasoning...")
                        token = token.replace("<think>", "").replace("<|channel>thought", "")
                    }
                    if (inThinkBlock && (token.contains("</think>") || token.contains("<channel|>"))) {
                        inThinkBlock = false
                        val parts = token.split(Regex("</think>|<channel\\|>"), limit = 2)
                        thoughtBuffer.append(parts[0])
                        val finalThought = thoughtBuffer.toString().trim()
                        callbacks?.onThoughtComplete(finalThought)
                        token = if (parts.size > 1) parts[1] else ""
                    }

                    if (inThinkBlock) {
                        thoughtBuffer.append(token)
                        callbacks?.onThoughtUpdated(thoughtBuffer.toString())
                        return@streamResponse
                    }

                    // Clean protocol artifacts
                    val cleanToken = token
                        .replace("<|\"|>", "")
                        .replace(Regex("<\\|[a-z_]+\\|?>"), "")
                        .replace(Regex("<[a-z_]+\\|>"), "")

                    if (cleanToken.isEmpty()) return@streamResponse

                    val snapshot = synchronized(responseBuffer) {
                        if (responseBuffer.isEmpty()) {
                            callbacks?.cancelThinking()
                        }
                        responseBuffer.append(cleanToken)
                        responseBuffer.toString()
                    }

                    val inMetaBlock = isInsideLeadingMetaBlock(snapshot)

                    // Extract emoji for emotion visualizer only outside leaked telemetry/meta preambles
                    if (!inMetaBlock) {
                        val detectedEmoji = extractFirstEmoji(cleanToken)
                        if (detectedEmoji != null) {
                            callbacks?.onEmotionSignal(detectedEmoji)
                        }
                    }

                    if (!isDream) {
                        callbacks?.onMessageAdded(
                            wrapResponse(snapshot),
                            isUser = false,
                            isComplete = false
                        )

                        // Streaming sentence-by-sentence TTS for instant speech onset (~1.5s TTFT)
                        if (!isToolInvocation(responseBuffer)) {
                            if (inMetaBlock) {
                                ttsSentenceBuffer.clear()
                            } else {
                                spokenAnyStreamingTts = feedStreamingTtsToken(cleanToken, ttsSentenceBuffer, spokenAnyStreamingTts)
                            }
                        }
                    }
                },
                onComplete = {
                    callbacks?.cancelThinking()
                    if (!isDream && !isToolInvocation(responseBuffer)) {
                        val leftover = cleanForTTS(ttsSentenceBuffer.toString().trim())
                        if (leftover.isNotBlank()) {
                            callbacks?.speak(leftover)
                            spokenAnyStreamingTts = true
                            ttsSentenceBuffer.clear()
                        }
                    }
                },
                onError = { error ->
                    callbacks?.cancelThinking()
                    ttsSentenceBuffer.clear()
                    streamError = error
                    Timber.e("GhostAgent: LLM stream error: $error")
                }
            )

            var rawResponse = responseBuffer.toString().trim()

            // 5. Fallback un-executed tool call check (ANTLR recovery)
            val hasToolCallText = rawResponse.contains("call:") ||
                rawResponse.contains("execute_command") ||
                rawResponse.contains("execute_action") ||
                rawResponse.contains("runMcpTool") ||
                rawResponse.contains("run_js") ||
                rawResponse.contains("load_skill") ||
                rawResponse.contains("consult_peer") ||
                rawResponse.contains("consultpeer") ||
                rawResponse.contains("set_alarm(") || rawResponse.contains("set_alarm{") ||
                rawResponse.contains("alarm(") || rawResponse.contains("alarm{") ||
                rawResponse.contains("timer(") || rawResponse.contains("timer{") ||
                rawResponse.contains("open_app(") || rawResponse.contains("open_app{") ||
                rawResponse.contains("toggle_torch(") || rawResponse.contains("toggle_torch{") ||
                rawResponse.contains("media(") || rawResponse.contains("media{") ||
                rawResponse.contains("flashlight(") || rawResponse.contains("flashlight{") ||
                rawResponse.contains("search(") || rawResponse.contains("search{") ||
                rawResponse.contains("search_files(") || rawResponse.contains("search_files{") ||
                rawResponse.contains("list_files(") || rawResponse.contains("list_files{")
            if (hasToolCallText) {
                val recovered = tryExecuteFallbackTool(rawResponse)
                if (recovered != null) {
                    rawResponse = recovered
                    toolExecutedInCurrentTurn = true
                    if (lastExecutedToolName == null) {
                        lastExecutedToolName = "fallback"
                    }
                    if (lastExecutedToolResult.isNullOrBlank()) {
                        lastExecutedToolResult = recovered
                    }
                }
            }

            var cleanResponse = sanitizeAgentOutput(rawResponse)

            // 5B. Intent Bagger Safety Net (extracted to keep suspend CFG lean & avoid kotlinc stack overflow):
            if (!toolExecutedInCurrentTurn && !isAutonomous && !isDream && baggedIntents.isNotEmpty()) {
                val safetyNetRes = runIntentBaggerSafetyNets(message, cleanResponse, baggedIntents)
                if (safetyNetRes != null) {
                    toolExecutedInCurrentTurn = true
                    lastExecutedToolName = safetyNetRes.first
                    lastExecutedToolResult = safetyNetRes.second
                    if (safetyNetRes.third != null) {
                        cleanResponse = safetyNetRes.third!!
                    }
                }
            }

            // 5B-bis. Hallucinated Search / Lyrics Promise Rescue (extracted to keep suspend CFG lean)
            if (!toolExecutedInCurrentTurn && !isAutonomous && !isDream) {
                val rescued = rescueHallucinatedSearchPromise(message, cleanResponse)
                if (rescued != null) {
                    toolExecutedInCurrentTurn = true
                    lastExecutedToolName = "search"
                    lastExecutedToolResult = rescued
                    cleanResponse = ""
                }
            }

            // 5C. Tool Continuation Pass:
            // Only run when a tool executed AND Gemma has NOT already synthesized a real answer
            // (e.g., fallback/safety-net tool execution returning "", a short stub, raw tool text,
            // or a pre-tool stalling promise like "I'm pulling up the latest news right now").
            // Never double-run when LiteRT-LM already returned a complete synthesized reply.
            val isKnowledgeRetrievalTool = lastExecutedToolName?.lowercase(Locale.ROOT) in setOf(
                "consult_peer", "consultpeer", "search", "web_search", "fetch_webpage",
                "recall", "read_diary", "read_calendar",
                "search_files", "list_files", "search_document", "search_wiki", "read_file_text"
            )
            // Bounded 2nd pass ONLY when the first tool call was load_skill (enables load_skill -> run_js / skill action
            // while keeping single-tool-per-turn enforced for all other tools).
            val isLoadedSkillPass = lastExecutedToolName?.lowercase(Locale.ROOT) in setOf("load_skill", "loadskill")
            val isStallingPromise = isKnowledgeRetrievalTool && cleanResponse.length < 220 &&
                Regex(
                    """\b(pulling up|let me check|i'?ll (?:give|pull|check|grab|look|fetch|find)|i'?m (?:on it|checking|searching|looking up|fetching|grabbing)|searching for|looking up|fetching|one moment|hold on|give me a (?:sec|second|moment))\b""",
                    RegexOption.IGNORE_CASE
                ).containsMatchIn(cleanResponse)
            val needsToolContinuation = cleanResponse.length < 25 ||
                cleanResponse == "I'" ||
                isToolInvocation(cleanResponse) ||
                isStallingPromise
            if (toolExecutedInCurrentTurn && ((isKnowledgeRetrievalTool && needsToolContinuation) || isLoadedSkillPass)) {
                Timber.i("GhostAgent: Tool was executed ($lastExecutedToolName, knowledge=$isKnowledgeRetrievalTool, loadedSkill=$isLoadedSkillPass). Running continuation decode pass...")
                // Finalize any non-stub commentary from the prior ReAct step as its own bubble
                // so the continuation streams as a separate async-chat message right below it.
                if (!isDream && cleanResponse.isNotBlank() && !isToolInvocation(cleanResponse) &&
                    (cleanResponse.length >= 4 || containsEmoji(cleanResponse)) && cleanResponse != "I'") {
                    val alreadyFlushed = synchronized(reactStepMessages) {
                        if (reactStepMessages.lastOrNull() == cleanResponse) {
                            true
                        } else {
                            reactStepMessages.add(cleanResponse)
                            false
                        }
                    }
                    if (!alreadyFlushed) {
                        _conversationHistory.add(AgentMessage(role = "assistant", content = cleanResponse))
                        callbacks?.onMessageAdded(cleanResponse, isUser = false, isComplete = true)
                    }
                }
                val continuationBuffer = StringBuilder()
                val toolData = lastExecutedToolResult?.takeIf { it.isNotBlank() }
                val continuationPrompt = when {
                    toolData != null && isLoadedSkillPass ->
                        "[Skill Instructions Loaded via $lastExecutedToolName]:\n$toolData\n\n" +
                        "Follow the loaded skill instructions above to complete the ${Constants.getUserTitle(context)}'s request now " +
                        "(invoke the required tool such as `run_js` if specified) and reply concisely in your own voice."
                    toolData != null && isKnowledgeRetrievalTool ->
                        "[Information Retrieved via $lastExecutedToolName]:\n$toolData\n\n" +
                        "Read the information above and use it as your own knowledge to answer the ${Constants.getUserTitle(context)} directly and naturally in your own voice. " +
                        "Do not say you are waiting for a response or that you sent a query—you already have the findings right here."
                    else ->
                        "Synthesize the findings from the tool result above concisely for the ${Constants.getUserTitle(context)}."
                }
                val contTtsBuffer = StringBuilder()
                var contSpokenAny = false
                try {
                    llmEngine.streamResponse(
                        prompt = continuationPrompt,
                        images = emptyList(),
                        audioData = null,
                        onToken = { contToken ->
                            val cleanCont = contToken
                                .replace("<|\"|>", "")
                                .replace(Regex("<\\|[a-z_]+\\|?>"), "")
                                .replace(Regex("<[a-z_]+\\|>"), "")
                            if (cleanCont.isNotEmpty()) {
                                continuationBuffer.append(cleanCont)
                                val contSnap = continuationBuffer.toString()
                                val contInMeta = isInsideLeadingMetaBlock(contSnap)
                                if (!contInMeta) {
                                    val detectedEmoji = extractFirstEmoji(cleanCont)
                                    if (detectedEmoji != null) {
                                        callbacks?.onEmotionSignal(detectedEmoji)
                                    }
                                }
                                callbacks?.onMessageAdded(
                                    wrapResponse(contSnap),
                                    isUser = false,
                                    isComplete = false
                                )
                                if (!isDream && !isToolInvocation(contSnap)) {
                                    if (contInMeta) {
                                        contTtsBuffer.clear()
                                    } else {
                                        contSpokenAny = feedStreamingTtsToken(cleanCont, contTtsBuffer, contSpokenAny)
                                    }
                                }
                            }
                        },
                        onComplete = {
                            if (!isDream && !isToolInvocation(continuationBuffer)) {
                                val leftover = cleanForTTS(contTtsBuffer.toString().trim())
                                if (leftover.isNotBlank()) {
                                    callbacks?.speak(leftover)
                                    contSpokenAny = true
                                    contTtsBuffer.clear()
                                }
                            }
                            Timber.i("GhostAgent: Tool continuation decode completed (${continuationBuffer.length} chars)")
                        },
                        onError = { err ->
                            contTtsBuffer.clear()
                            Timber.w("GhostAgent: Continuation decode error: $err")
                        }
                    )
                } catch (e: Exception) {
                    Timber.w(e, "Continuation decode exception")
                }

                var contResult = continuationBuffer.toString().trim()
                if (isLoadedSkillPass && contResult.isNotBlank()) {
                    val contHasToolCall = contResult.contains("call:") ||
                        contResult.contains("run_js") ||
                        contResult.contains("execute_command") ||
                        contResult.contains("execute_action") ||
                        contResult.contains("runMcpTool")
                    if (contHasToolCall) {
                        val recoveredSkillExec = tryExecuteFallbackTool(contResult)
                        if (recoveredSkillExec != null) {
                            contResult = recoveredSkillExec
                        }
                    }
                }
                if (contResult.isNotBlank() && (contResult.length >= 10 || containsEmoji(contResult))) {
                    rawResponse = contResult
                    spokenAnyStreamingTts = contSpokenAny
                } else if (!lastExecutedToolResult.isNullOrBlank()) {
                    rawResponse = lastExecutedToolResult!!
                    spokenAnyStreamingTts = false
                }

                cleanResponse = sanitizeAgentOutput(rawResponse)
            }

            if (toolExecutedInCurrentTurn && isKnowledgeRetrievalTool && !lastExecutedToolResult.isNullOrBlank()) {
                recentToolCarryoverName = lastExecutedToolName
                recentToolCarryoverExcerpt = trimAtWordBoundary(lastExecutedToolResult!!.replace(Regex("""\s+"""), " ").trim(), 380)
                recentToolCarryoverTurnsLeft = 2
            } else if (recentToolCarryoverTurnsLeft > 0) {
                recentToolCarryoverTurnsLeft--
                if (recentToolCarryoverTurnsLeft == 0) {
                    recentToolCarryoverName = null
                    recentToolCarryoverExcerpt = null
                }
            }

            // 5D. Cross-Turn State Attractor / Repetition Guard:
            // Compare sentences in cleanResponse against the last 2 assistant responses in _conversationHistory.
            // If Gemma repeats a sentence verbatim (or with >0.70 word overlap) from a recent turn, strip the repeated sentence.
            if (!isDream && cleanResponse.length >= 24) {
                val recentAssistantSentences = synchronized(_conversationHistory) {
                    _conversationHistory.asReversed()
                        .asSequence()
                        .filter { it.role == "assistant" }
                        .take(2)
                        .flatMap { msg ->
                            msg.content.split(Regex("""(?<=[.!?])\s+|\n+"""))
                                .map { it.trim() }
                                .filter { it.length >= 24 }
                                .asSequence()
                        }
                        .toList()
                }
                if (recentAssistantSentences.isNotEmpty()) {
                    val currentSentences = cleanResponse.split(Regex("""(?<=[.!?])\s+"""))
                    if (currentSentences.isNotEmpty()) {
                        val filteredSentences = currentSentences.filter { sentence ->
                            val trimmed = sentence.trim()
                            if (trimmed.length < 24) true
                            else {
                                val norm = trimmed.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9\s]"""), "")
                                val isCrossTurnRepeat = recentAssistantSentences.any { prev ->
                                    val prevNorm = prev.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9\s]"""), "")
                                    norm == prevNorm || SessionMemoryCompactor.wordOverlapRatio(norm, prevNorm) > 0.72
                                }
                                !isCrossTurnRepeat
                            }
                        }
                        if (filteredSentences.size < currentSentences.size) {
                            Timber.w("GhostAgent: Stripped ${currentSentences.size - filteredSentences.size} cross-turn repeated state-attractor sentence(s).")
                            cleanResponse = filteredSentences.joinToString(" ").trim()
                        }
                    }
                }
            }

            // Expressive emoji-only or emoji-bearing short replies are NEVER stubs
            val isStub = (!containsEmoji(cleanResponse) && cleanResponse.length < 5) || cleanResponse == "I'" || cleanResponse.endsWith("]:")
            val isEchoOrMeltdown = !isDream && detectEchoOrMeltdown(cleanResponse, message)
            if (streamError != null || isEchoOrMeltdown || (isStub && !toolExecutedInCurrentTurn)) {
                Timber.w("GhostAgent: Stream error, echo/meltdown, or stub detected (error=$streamError, echo=$isEchoOrMeltdown, stub=$isStub). Attempting single-shot auto-recovery retry...")

                // 1. Force a clean conversation reset immediately
                try {
                    compactMemory(force = true)
                } catch (e: Exception) {
                    Timber.w(e, "Soft reset during recovery retry failed")
                }

                // 2. Retry the inference once on the fresh clean conversation
                val retryBuffer = StringBuilder()
                val retryTtsBuffer = StringBuilder()
                var retrySpokenAny = false
                var retryError: String? = null
                try {
                    llmEngine.streamResponse(
                        prompt = boundedPrompt,
                        images = images,
                        audioData = audio,
                        onToken = { contToken ->
                            val cleanCont = contToken
                                .replace("<|\"|>", "")
                                .replace(Regex("<\\|[a-z_]+\\|?>"), "")
                                .replace(Regex("<[a-z_]+\\|>"), "")
                            if (cleanCont.isNotEmpty()) {
                                retryBuffer.append(cleanCont)
                                val retrySnap = retryBuffer.toString()
                                val retryInMeta = isInsideLeadingMetaBlock(retrySnap)
                                if (!retryInMeta) {
                                    val detectedEmoji = extractFirstEmoji(cleanCont)
                                    if (detectedEmoji != null) {
                                        callbacks?.onEmotionSignal(detectedEmoji)
                                    }
                                }
                                callbacks?.onMessageAdded(
                                    wrapResponse(retrySnap),
                                    isUser = false,
                                    isComplete = false
                                )
                                if (!isDream && !isToolInvocation(retrySnap)) {
                                    if (retryInMeta) {
                                        retryTtsBuffer.clear()
                                    } else {
                                        retrySpokenAny = feedStreamingTtsToken(cleanCont, retryTtsBuffer, retrySpokenAny)
                                    }
                                }
                            }
                        },
                        onComplete = {
                            if (!isDream && !isToolInvocation(retryBuffer)) {
                                val leftover = cleanForTTS(retryTtsBuffer.toString().trim())
                                if (leftover.isNotBlank()) {
                                    callbacks?.speak(leftover)
                                    retrySpokenAny = true
                                    retryTtsBuffer.clear()
                                }
                            }
                            Timber.i("GhostAgent: Auto-recovery retry decode completed (${retryBuffer.length} chars)")
                        },
                        onError = { err ->
                            retryTtsBuffer.clear()
                            retryError = err
                            Timber.w("GhostAgent: Auto-recovery retry error: $err")
                        }
                    )
                } catch (e: Exception) {
                    retryError = e.message
                    Timber.w(e, "Auto-recovery retry exception")
                }

                val retryClean = sanitizeAgentOutput(retryBuffer.toString())
                val retryStub = (!containsEmoji(retryClean) && retryClean.length < 5) || retryClean == "I'" || retryClean.endsWith("]:")
                val retryEcho = !isDream && detectEchoOrMeltdown(retryClean, message)

                if (retryError == null && !retryStub && !retryEcho) {
                    Timber.i("✅ GhostAgent: Auto-recovery retry SUCCEEDED! User prompt preserved.")
                    cleanResponse = retryClean
                    spokenAnyStreamingTts = retrySpokenAny
                } else if (toolExecutedInCurrentTurn && !lastExecutedToolResult.isNullOrBlank()) {
                    cleanResponse = lastExecutedToolResult!!
                    spokenAnyStreamingTts = false
                } else {
                    val errorMsg = if (retryError != null || streamError != null) {
                        "Processing interrupted. Session reset completed."
                    } else {
                        "Ready when you are."
                    }
                    callbacks?.showResponse(errorMsg)
                    if (!isDream) {
                        _conversationHistory.add(AgentMessage(role = "assistant", content = errorMsg))
                        callbacks?.onMessageAdded(errorMsg, isUser = false, isComplete = true)
                    }
                    return errorMsg
                }
            }

            val finalOutput = if (cleanResponse.isBlank()) {
                if (toolSpokeFlavorTts && !lastToolFlavorPhrase.isNullOrBlank()) {
                    lastToolFlavorPhrase!!
                } else {
                    "Processing complete."
                }
            } else {
                if (toolSpokeFlavorTts && !lastToolFlavorPhrase.isNullOrBlank() && !cleanResponse.contains(lastToolFlavorPhrase!!, ignoreCase = true)) {
                    "${lastToolFlavorPhrase!!}\n$cleanResponse"
                } else {
                    cleanResponse
                }
            }

            // 6. Check for webview side-effects
            val (webviewUrl, webviewRatio) = mcpTool.consumeLastWebview()

            // 7. Persist to history and callbacks
            if (!isDream) {
                _conversationHistory.add(AgentMessage(role = "assistant", content = finalOutput))
                callbacks?.onMessageAdded(
                    finalOutput,
                    isUser = false,
                    isComplete = true,
                    webviewUrl = webviewUrl,
                    webviewAspectRatio = webviewRatio
                )
                // Speak final output ONLY IF nothing was spoken during streaming AND tool didn't already speak flavor TTS
                // (e.g. tool execution recovery or short responses without terminal punctuation)
                if (!spokenAnyStreamingTts && !toolSpokeFlavorTts) {
                    callbacks?.speak(cleanForTTS(finalOutput))
                }
                val durationMs = System.currentTimeMillis() - turnStartTime
                val flushedSteps = synchronized(reactStepMessages) { reactStepMessages.toList() }
                if (flushedSteps.isEmpty()) {
                    callbacks?.storeConversationTurn(
                        userMessage = message,
                        response = finalOutput,
                        sessionId = sessionId,
                        imageUri = turnImageUri,
                        userTimestamp = turnStartTime,
                        durationMs = durationMs,
                        webviewUrl = webviewUrl,
                        webviewAspectRatio = webviewRatio
                    )
                } else {
                    // Persist multi-step ReAct turns as consecutive assistant messages so minimize/resume
                    // restores the exact async-chat bubble sequence + final card/QR attachment.
                    flushedSteps.forEachIndexed { idx, stepText ->
                        callbacks?.storeConversationTurn(
                            userMessage = if (idx == 0) message else "",
                            response = stepText,
                            sessionId = sessionId,
                            imageUri = if (idx == 0) turnImageUri else null,
                            userTimestamp = turnStartTime + idx,
                            durationMs = null,
                            webviewUrl = null,
                            webviewAspectRatio = null
                        )
                    }
                    callbacks?.storeConversationTurn(
                        userMessage = "",
                        response = finalOutput,
                        sessionId = sessionId,
                        imageUri = null,
                        userTimestamp = turnStartTime + flushedSteps.size,
                        durationMs = durationMs,
                        webviewUrl = webviewUrl,
                        webviewAspectRatio = webviewRatio
                    )
                }
                consumeSpokenBarks()
                val turnEndUah = readBatteryChargeUah()
                recordTurnEnergy(
                    turn = currentTurn,
                    durationMs = durationMs,
                    outputChars = finalOutput.length,
                    startUah = turnStartUah,
                    endUah = turnEndUah,
                    volts = turnStartVolts,
                    wasCharging = turnStartCharging || isCharging()
                )
            }

            checkpoint()
            Timber.i("✅ GhostAgent: Turn $currentTurn complete!")
            return finalOutput

        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) {
                Timber.i("GhostAgent: Inference turn cancelled")
                throw e
            }
            callbacks?.cancelThinking()
            Timber.e(e, "GhostAgent: Inference turn failed")
            val errorMsg = "I stumbled while executing that: ${e.message}"
            callbacks?.showResponse(errorMsg)
            if (!isDream) {
                _conversationHistory.add(AgentMessage(role = "assistant", content = errorMsg))
                callbacks?.onMessageAdded(errorMsg, isUser = false, isComplete = true)
            }
            if (e.message?.contains("token", ignoreCase = true) == true || e.message?.contains("Status Code: 3", ignoreCase = true) == true) {
                agentScope.launch {
                    try { softReset() } catch (_: Exception) {}
                }
            }
            return errorMsg
        } finally {
            activeTurnStepFlush = null
            callbacks?.cancelThinking()
        }
    }

    /**
     * Streaming token generation for OpenAI SSE completions endpoint.
     */
    suspend fun streamUserMessageTokens(
        message: String,
        sessionId: String,
        onToken: (String) -> Unit
    ) = inferenceMutex.withLock {
        if (!isReady) {
            onToken("System is still initializing.")
            return
        }

        val perceptualBlock = perceive(isAutonomous = false)
        val prompt = if (perceptualBlock.isNotBlank()) "$perceptualBlock\n\n$message" else message

        val fullResponse = StringBuilder()
        llmEngine.streamResponse(
            prompt = prompt,
            images = emptyList(),
            audioData = null,
            onToken = { token ->
                if (!token.startsWith("<ctrl") && !token.contains("<think>") && !token.contains("<|channel>thought")) {
                    val clean = token
                        .replace("<|\"|>", "")
                        .replace(Regex("<\\|[a-z_]+\\|?>"), "")
                        .replace(Regex("<[a-z_]+\\|>"), "")
                    if (clean.isNotEmpty()) {
                        fullResponse.append(clean)
                        onToken(clean)
                    }
                }
            },
            onComplete = {
                val clean = sanitizeAgentOutput(fullResponse.toString())
                synchronized(_conversationHistory) {
                    _conversationHistory.add(AgentMessage("user", message))
                    _conversationHistory.add(AgentMessage("assistant", clean))
                }
                checkpoint()
            },
            onError = { err ->
                onToken("\nError: $err")
            }
        )
    }

    fun flushAndCompactSession() {
        agentScope.launch {
            inferenceMutex.withLock {
                compactMemory(force = true)
            }
        }
    }

    private suspend fun maybeCompactHistory() {
        val forceFromTool = pendingToolCompaction
        pendingToolCompaction = false
        val count = _conversationHistory.size
        val historyChars = synchronized(_conversationHistory) { _conversationHistory.sumOf { it.content.length } }
        val visionTokens = synchronized(_conversationHistory) { _conversationHistory.count { it.hadImage } * 512 }
        val nativeTokens = llmEngine.getActiveTokenCount()
        val estTokens = maxOf(nativeTokens, (historyChars / 3) + visionTokens)

        val maxTokens = llmEngine.maxNumTokens
        val tokenThreshold = when {
            maxTokens >= 12000 -> (maxTokens * 0.75f).toInt()
            maxTokens > 6000 -> 4200
            maxTokens > 3000 -> 2400
            else -> 1200
        }
        val turnThreshold = if (maxTokens > 6000) 24 else if (maxTokens > 3000) 16 else 8

        val shouldForceFromTool = forceFromTool && estTokens > (tokenThreshold * 0.70f).toInt()
        if (shouldForceFromTool || count >= turnThreshold || turnsSinceKvFlush >= turnThreshold || estTokens > tokenThreshold) {
            Timber.i("GhostAgent: Triggering compaction (forceFromTool=$shouldForceFromTool, count=$count/$turnThreshold, turnsSinceFlush=$turnsSinceKvFlush/$turnThreshold, estTokens=$estTokens/$tokenThreshold [native=$nativeTokens])")
            compactMemory(force = true)
        }
    }

    private suspend fun compactMemory(force: Boolean = false) {
        try {
            val toCompact = synchronized(_conversationHistory) {
                val desiredKeep = when {
                    _conversationHistory.size > 8 -> 8
                    force && _conversationHistory.size > 4 -> 4
                    else -> _conversationHistory.size
                }
                if (desiredKeep < _conversationHistory.size) {
                    val (old, keep) = alignKeptHistoryToUserStart(_conversationHistory, desiredKeep)
                    _conversationHistory.clear()
                    _conversationHistory.addAll(keep)
                    old
                } else {
                    emptyList()
                }
            }

            if (toCompact.isNotEmpty()) {
                val assistantCallSign = getAssistantCallSign()
                val compacted = SessionMemoryCompactor.compactOldMessages(
                    messagesToCompact = toCompact,
                    currentMemory = rollingMemory,
                    llmEngine = llmEngine,
                    assistantCallSign = assistantCallSign
                )
                rollingMemory = trimAtWordBoundary(compacted, 800)
            }

            if (toCompact.isNotEmpty() || force) {
                turnsSinceKvFlush = 0
                val newPrompt = buildSystemPrompt()
                llmEngine.softReset(newPrompt, listOf(mcpTool))
                Timber.i("GhostAgent: KV cache flushed & compacted (${toCompact.size} msgs into memory). Active history: ${_conversationHistory.size}")
            }
        } catch (e: Exception) {
            Timber.e(e, "GhostAgent: Memory compaction failed")
        }
    }

    private suspend fun perceive(isAutonomous: Boolean = false): String {
        return try {
            val isFullBaseline = (turnsSinceKvFlush == 0) || isCriticalBattery()
            val baseContext = contextManager.buildContext(isFullBaseline = isFullBaseline, isAutonomous = isAutonomous)
            val barksBlock = formatRecentBarksBlock()
            if (barksBlock.isNotBlank()) {
                if (baseContext.endsWith("[/Context]")) {
                    baseContext.removeSuffix("[/Context]").trimEnd() + "\n\n" + barksBlock + "\n[/Context]"
                } else {
                    "$baseContext\n$barksBlock"
                }
            } else {
                baseContext
            }
        } catch (e: Exception) {
            Timber.w(e, "GhostAgent: Perception context build failed")
            ""
        }
    }

    private suspend fun buildSystemPrompt(): String {
        val recentDialogue = synchronized(_conversationHistory) {
            val completedMessages = _conversationHistory.filterIndexed { index, msg ->
                !(index == _conversationHistory.lastIndex && msg.role == "user")
            }
            if (completedMessages.isEmpty()) ""
            else {
                val assistantCallSign = getAssistantCallSign()
                val seenNormalized = mutableListOf<String>()
                val lines = completedMessages.takeLast(6).mapNotNull { msg ->
                    val clean = if (msg.role == "assistant") sanitizeAgentOutput(msg.content) else msg.content.trim()
                    if (clean.isBlank()) return@mapNotNull null
                    val roleLabel = if (msg.role == "user") "Operator" else assistantCallSign
                    val contentWithoutPrefix = clean
                        .removePrefix("Δ 👾 ∇ GHOST:")
                        .replace(Regex("""^Δ\s*.*?\s*∇(\s*\[.*?\])?:\s*"""), "")
                        .replace(Regex("""^✧\s*.*?:"""), "")
                        .trim()
                    val singleLine = contentWithoutPrefix.replace(Regex("""\s+"""), " ")
                    val maxLen = if (msg.role == "user") 160 else 120
                    val snippet = SessionMemoryCompactor.extractCleanSentenceSnippet(singleLine, maxLen)
                    if (snippet.isBlank()) return@mapNotNull null
                    val norm = snippet.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9\s]"""), "")
                    val isDup = seenNormalized.any { prev ->
                        prev == norm || SessionMemoryCompactor.wordOverlapRatio(prev, norm) > 0.60
                    }
                    if (isDup && msg.role == "assistant") return@mapNotNull null
                    seenNormalized.add(norm)
                    "• $roleLabel: $snippet"
                }
                if (lines.isNotEmpty()) {
                    "\n\n## Recent Conversation Context\n" + lines.joinToString("\n")
                } else ""
            }
        }

        val basePrompt = contextManager.buildSystemPrompt(context, rollingMemory.ifBlank { null }, skillManager)
        val oldMemory = memoryManager.getCompactedSessionMemory().take(600).trim()
        val longTermMemoryPatch = if (oldMemory.isNotBlank()) "## Long-Term Memory\n$oldMemory\n\n" else ""
        val toolCarryoverPatch = if (recentToolCarryoverTurnsLeft > 0 && !recentToolCarryoverExcerpt.isNullOrBlank()) {
            "\n\n## Recent Tool Findings (${recentToolCarryoverName ?: "tool"})\n$recentToolCarryoverExcerpt"
        } else ""
        return longTermMemoryPatch + basePrompt + recentDialogue + toolCarryoverPatch
    }

    private suspend fun tryExecuteFallbackTool(rawResponse: String): String? {
        val parsedCall = extractBalancedToolCall(rawResponse) ?: return null
        val actionName = parsedCall.first
        val rawBody = parsedCall.second.trim()
        val argsBody = if (rawBody.isEmpty()) "{}" else if (rawBody.startsWith("{") && rawBody.endsWith("}")) rawBody else "{$rawBody}"
        Timber.i("GhostAgent: Executing fallback tool: $actionName with rawBody: '$rawBody'")

        val result = when (actionName) {
            "run_js", "runjs" -> {
                mcpTool.execute_action("run_js", argsBody)
            }
            "load_skill", "loadskill" -> {
                val skillName = rawBody.removePrefix("{").removeSuffix("}")
                    .replace(Regex("""^"(?:skill|name)"\s*[:=]\s*"""), "")
                    .replace(Regex("""^(?:skill|name)\s*[:=]\s*"""), "")
                    .trim().removeSurrounding("\"").removeSurrounding("'")
                mcpTool.load_skill(skillName)
            }
            "turnOnFlashlight" -> mcpTool.turnOnFlashlight()
            "turnOffFlashlight" -> mcpTool.turnOffFlashlight()
            "toggle_torch", "toggleTorch" -> {
                val enabled = rawBody.contains("true", ignoreCase = true) || rawBody.contains("on", ignoreCase = true)
                mcpTool.toggle_torch(enabled)
            }
            "open_app", "openApp", "launch_app", "app" -> {
                val appName = rawBody.removePrefix("{").removeSuffix("}")
                    .replace(Regex("""^"name"\s*[:=]\s*"""), "")
                    .replace(Regex("""^name\s*[:=]\s*"""), "")
                    .trim().removeSurrounding("\"")
                mcpTool.open_app(appName)
            }
            "media" -> {
                val action = rawBody.removePrefix("{").removeSuffix("}")
                    .replace(Regex("""^"action"\s*[:=]\s*"""), "")
                    .replace(Regex("""^action\s*[:=]\s*"""), "")
                    .trim().removeSurrounding("\"")
                mcpTool.media(action)
            }
            "search", "execute_background_search" -> {
                val query = rawBody.removePrefix("{").removeSuffix("}")
                    .replace(Regex("""^"query"\s*[:=]\s*"""), "")
                    .replace(Regex("""^query\s*[:=]\s*"""), "")
                    .trim().removeSurrounding("\"").removeSurrounding("'")
                mcpTool.execute_action("search", JSONObject().put("query", query).toString())
            }
            "search_files" -> {
                val query = rawBody.removePrefix("{").removeSuffix("}")
                    .replace(Regex("""^"query"\s*[:=]\s*"""), "")
                    .replace(Regex("""^query\s*[:=]\s*"""), "")
                    .trim().removeSurrounding("\"").removeSurrounding("'")
                mcpTool.search_files(query)
            }
            "list_files" -> {
                val folder = rawBody.removePrefix("{").removeSuffix("}")
                    .replace(Regex("""^"folder"\s*[:=]\s*"""), "")
                    .replace(Regex("""^folder\s*[:=]\s*"""), "")
                    .trim().removeSurrounding("\"").removeSurrounding("'")
                    .ifBlank { "downloads" }
                mcpTool.list_files(folder)
            }
            "consult_peer", "consultpeer" -> {
                mcpTool.execute_action("consult_peer", argsBody)
            }
            "set_alarm", "setAlarm" -> {
                val hourMatch = Regex("""(?i)\bhour\s*[:=]\s*["']?(\d+)["']?""").find(rawBody)
                val minMatch = Regex("""(?i)\bmin(?:ute)?s?\s*[:=]\s*["']?(\d+)["']?""").find(rawBody)
                if (hourMatch != null) {
                    val h = hourMatch.groupValues[1].toInt()
                    val m = minMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    mcpTool.set_alarm(h, m)
                } else {
                    val parsed = com.ghost.api.logic.TimePreprocessor.parseTime(rawBody)
                    if (parsed != null) {
                        mcpTool.set_alarm(parsed.hour24, parsed.minute)
                    } else {
                        mcpTool.execute_command("alarm", argsBody)
                    }
                }
            }
            "alarm" -> {
                val hourMatch = Regex("""(?i)\bhour\s*[:=]\s*["']?(\d+)["']?""").find(rawBody)
                val minMatch = Regex("""(?i)\bmin(?:ute)?s?\s*[:=]\s*["']?(\d+)["']?""").find(rawBody)
                val labelMatch = Regex("""(?i)\blabel\s*[:=]\s*["']([^"']+)["']""").find(rawBody)

                if (hourMatch != null) {
                    val h = hourMatch.groupValues[1].toInt()
                    val m = minMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    val l = labelMatch?.groupValues?.get(1)?.trim() ?: ""
                    mcpTool.alarm(h, m, l)
                } else {
                    val positionalMatch = Regex("""^\s*(\d{1,2})\s*(?:,\s*(\d{1,2}))?\s*(?:,\s*["']?([^"']*)["']?)?\s*$""").find(rawBody)
                    if (positionalMatch != null) {
                        val h = positionalMatch.groupValues[1].toInt()
                        val m = positionalMatch.groupValues[2].toIntOrNull() ?: 0
                        val l = positionalMatch.groupValues[3].trim()
                        mcpTool.alarm(h, m, l)
                    } else {
                        val parsed = com.ghost.api.logic.TimePreprocessor.parseTime(rawBody)
                        if (parsed != null) {
                            mcpTool.alarm(parsed.hour24, parsed.minute, parsed.label)
                        } else {
                            mcpTool.execute_action("alarm", argsBody)
                        }
                    }
                }
            }
            "timer" -> {
                val secMatch = Regex("""(?i)\b(?:second|sec|duration)s?\s*[:=]\s*["']?(\d+)["']?""").find(rawBody)
                val labelMatch = Regex("""(?i)\blabel\s*[:=]\s*["']([^"']+)["']""").find(rawBody)
                if (secMatch != null) {
                    val s = secMatch.groupValues[1].toInt()
                    val l = labelMatch?.groupValues?.get(1)?.trim() ?: ""
                    mcpTool.timer(s, l)
                } else {
                    val naturalSec = com.ghost.api.hardware.SystemToolSet.parseDurationSeconds(rawBody)
                    if (naturalSec != null && naturalSec > 0) {
                        val l = labelMatch?.groupValues?.get(1)?.trim() ?: ""
                        mcpTool.timer(naturalSec, l)
                    } else {
                        val positionalMatch = Regex("""^\s*(\d+)\s*(?:,\s*["']?([^"']*)["']?)?\s*$""").find(rawBody)
                        if (positionalMatch != null) {
                            val s = positionalMatch.groupValues[1].toInt()
                            val l = positionalMatch.groupValues[2].trim()
                            mcpTool.timer(s, l)
                        } else {
                            mcpTool.execute_action("timer", argsBody)
                        }
                    }
                }
            }
            "execute_command", "executeCommand" -> {
                val cmd = rawBody.substringBefore(",").substringBefore(" ").removePrefix("\"").removeSuffix("\"").trim()
                val args = rawBody.substringAfter(",", "").ifBlank { rawBody.substringAfter(" ", "") }.trim()
                mcpTool.execute_command(cmd, args)
            }
            "execute_action", "runMcpTool" -> {
                try {
                    val json = JSONObject(argsBody)
                    val targetTool = json.optString("toolName", "")
                    val targetParams = json.optString("parameters", json.optString("input", "{}"))
                    mcpTool.execute_action(targetTool, targetParams)
                } catch (e: Exception) {
                    mapOf("error" to (e.message ?: "parse error"))
                }
            }
            else -> mcpTool.execute_action(actionName, argsBody)
        }

        val output = result["output"] ?: result["instructions"] ?: result["result"] ?: "Success"
        val userTitle = Constants.getUserTitle(context)
        return when (actionName) {
            "load_skill", "loadskill" -> {
                lastExecutedToolName = "load_skill"
                lastExecutedToolResult = output
                ""
            }
            "run_js", "runjs" -> {
                lastExecutedToolName = "run_js"
                lastExecutedToolResult = output
                output
            }
            "consult_peer", "consultpeer" -> {
                lastExecutedToolName = "consult_peer"
                lastExecutedToolResult = output
                ""
            }
            "search", "execute_background_search" -> {
                lastExecutedToolName = "search"
                lastExecutedToolResult = output
                ""
            }
            "search_files", "list_files" -> {
                lastExecutedToolName = actionName
                lastExecutedToolResult = output
                ""
            }
            "open_app", "openApp", "launch_app", "app" -> {
                val appName = rawBody.removePrefix("{").removeSuffix("}")
                    .replace(Regex("""^"name"\s*[:=]\s*"""), "")
                    .replace(Regex("""^name\s*[:=]\s*"""), "")
                    .trim().removeSurrounding("\"")
                com.ghost.api.logic.ActionFlavorTexts.appLaunchTts(if (appName.isNotBlank()) appName else "App", userTitle)
            }
            "toggle_torch", "toggleTorch", "turnOnFlashlight", "turnOffFlashlight", "flashlight" -> {
                val enabled = rawBody.contains("true", ignoreCase = true) || rawBody.contains("on", ignoreCase = true) || actionName == "turnOnFlashlight"
                com.ghost.api.logic.ActionFlavorTexts.torchTts(enabled)
            }
            "volume" -> {
                val isMute = rawBody.contains("mute", ignoreCase = true)
                val level = Regex("""(?:level|volume)=(\d+)""").find(rawBody)?.groupValues?.get(1)
                com.ghost.api.logic.ActionFlavorTexts.volumeTts(level, isMute)
            }
            "status" -> com.ghost.api.logic.ActionFlavorTexts.statusTts(userTitle)
            "music", "media" -> {
                val action = Regex("""(?:action=)?(play|pause|next|skip|prev|stop)""").find(rawBody.lowercase())?.groupValues?.get(1) ?: "play"
                com.ghost.api.logic.ActionFlavorTexts.musicTts(action)
            }
            "set_alarm", "alarm" -> {
                com.ghost.api.logic.ActionFlavorTexts.alarmTts("target time")
            }
            "timer" -> {
                com.ghost.api.logic.ActionFlavorTexts.timerTts(extractTimerDurationLabel(rawBody))
            }
            "execute_command", "executeCommand" -> {
                val cmdLower = rawBody.lowercase()
                when {
                    cmdLower.contains("volume") -> {
                        val isMute = cmdLower.contains("mute")
                        val level = Regex("""(?:level|volume)=(\d+)""").find(cmdLower)?.groupValues?.get(1)
                        com.ghost.api.logic.ActionFlavorTexts.volumeTts(level, isMute)
                    }
                    cmdLower.contains("status") -> com.ghost.api.logic.ActionFlavorTexts.statusTts(userTitle)
                    cmdLower.contains("music") || cmdLower.contains("media") -> {
                        val action = Regex("""(?:action=)?(play|pause|next|skip|prev|stop)""").find(cmdLower)?.groupValues?.get(1) ?: "play"
                        com.ghost.api.logic.ActionFlavorTexts.musicTts(action)
                    }
                    cmdLower.contains("timer") -> {
                        com.ghost.api.logic.ActionFlavorTexts.timerTts(extractTimerDurationLabel(rawBody))
                    }
                    else -> "I completed that for you: $output"
                }
            }
            else -> "I completed that for you: $output"
        }
    }

    fun checkpoint() {
        try {
            val historySnapshot = synchronized(_conversationHistory) { _conversationHistory.takeLast(30) }
            val state = AgentState(
                conversationHistory = historySnapshot,
                turnCount = turnCount.get(),
                rollingMemory = rollingMemory
            )
            checkpointFile.parentFile?.mkdirs()
            checkpointFile.writeText(gson.toJson(state))
            Timber.d("GhostAgent: Checkpoint saved (${historySnapshot.size} messages)")
        } catch (e: Exception) {
            Timber.w(e, "GhostAgent: Checkpoint failed")
        }
    }

    private fun restoreCheckpoint() {
        try {
            if (!checkpointFile.exists()) return
            val json = checkpointFile.readText()
            val state = gson.fromJson(json, AgentState::class.java)
            if (state != null) {
                val sanitizedHistory = state.conversationHistory.mapNotNull { msg ->
                    val clean = if (msg.role == "assistant") sanitizeAgentOutput(msg.content) else msg.content.trim()
                    if (clean.isBlank()) null else msg.copy(content = clean)
                }
                synchronized(_conversationHistory) {
                    _conversationHistory.clear()
                    _conversationHistory.addAll(sanitizedHistory)
                }
                turnCount.set(state.turnCount)
                // Self-heal rollingMemory from any older mid-word "..." truncations or repeated state-attractor bullets
                val seenMem = mutableListOf<String>()
                val cleanedMemLines = sanitizeAgentOutput(state.rollingMemory)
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
                rollingMemory = cleanedMemLines.takeLast(8).joinToString("\n")
                Timber.i("GhostAgent: Restored checkpoint with ${_conversationHistory.size} messages (Turn: ${state.turnCount})")
            }
        } catch (e: Exception) {
            Timber.w(e, "GhostAgent: Restore checkpoint failed")
        }
    }

    private fun getBatteryLevel(): Int = try {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
        val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val rawLevel = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1) ?: -1
        val stickyLevel = if (rawLevel >= 0 && scale > 0) (rawLevel * 100) / scale else -1
        val propLevel = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        if (stickyLevel in 0..100) stickyLevel else if (propLevel in 1..100) propLevel else 100
    } catch (e: Exception) { 100 }

    private fun isCharging(): Boolean = try {
        val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val plugged = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, -1) ?: 0
        val status = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
        plugged == android.os.BatteryManager.BATTERY_PLUGGED_AC ||
        plugged == android.os.BatteryManager.BATTERY_PLUGGED_USB ||
        plugged == android.os.BatteryManager.BATTERY_PLUGGED_WIRELESS ||
        status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
        status == android.os.BatteryManager.BATTERY_STATUS_FULL
    } catch (e: Exception) { false }

    private fun isCriticalBattery(): Boolean {
        val level = getBatteryLevel()
        return level in 1..15 && !isCharging()
    }

    private fun readBatteryChargeUah(): Long = try {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
        val raw = bm?.getLongProperty(android.os.BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: Long.MIN_VALUE
        if (raw > 0L) raw else -1L
    } catch (_: Exception) { -1L }

    private fun readBatteryVoltageV(): Double = try {
        val intent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val mv = intent?.getIntExtra(android.os.BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
        if (mv > 1000) mv / 1000.0 else 3.85
    } catch (_: Exception) { 3.85 }

    /**
     * "Publish the joules" (Volume II C-6 empirical energy instrument):
     * Logs per-reply energy consumption (mWh, Wh, Joules) from BatteryManager charge counter deltas
     * to Documents/GHOST/energy_log.jsonl whenever discharging cleanly.
     */
    private fun recordTurnEnergy(
        turn: Int,
        durationMs: Long,
        outputChars: Int,
        startUah: Long,
        endUah: Long,
        volts: Double,
        wasCharging: Boolean
    ) {
        if (wasCharging || startUah <= 0L || endUah <= 0L) return
        val deltaUah = startUah - endUah
        if (deltaUah <= 0L) return
        val mWh = (deltaUah * volts) / 1000.0
        val wh = mWh / 1000.0
        val joules = mWh * 3.6
        val tempC = try { Constants.readMaxSocThermalCelsius() ?: -1f } catch (_: Exception) { -1f }
        Timber.i("⚡ Energy [Turn $turn]: Δ${deltaUah}uAh @ ${String.format(Locale.US, "%.2f", volts)}V = ${String.format(Locale.US, "%.3f", mWh)} mWh (${String.format(Locale.US, "%.2f", joules)} J) in ${durationMs}ms")
        agentScope.launch(Dispatchers.IO) {
            try {
                val docs = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS)
                val ghostDir = java.io.File(docs, "GHOST").apply { if (!exists()) mkdirs() }
                val file = java.io.File(ghostDir, "energy_log.jsonl")
                val iso = java.time.Instant.now().toString()
                val json = JSONObject().apply {
                    put("iso", iso)
                    put("turn", turn)
                    put("durationMs", durationMs)
                    put("outputChars", outputChars)
                    put("deltaUah", deltaUah)
                    put("voltageV", Math.round(volts * 1000.0) / 1000.0)
                    put("mWh", Math.round(mWh * 10000.0) / 10000.0)
                    put("wh", Math.round(wh * 1_000_000.0) / 1_000_000.0)
                    put("joules", Math.round(joules * 1000.0) / 1000.0)
                    put("tempC", tempC)
                }
                file.appendText(json.toString() + "\n", Charsets.UTF_8)
            } catch (e: Exception) {
                Timber.w(e, "GhostAgent: Failed to append energy_log.jsonl")
            }
        }
    }

    private fun getAssistantCallSign(): String = ContextManager.resolveDeviceCallSign(context)

    private fun getOperatorAvatar(): String = "Operator"

    /**
     * Returns true ONLY while the streaming output is still inside a leading leaked
     * telemetry/context/intent header. Exits cleanly on `[/`, `]`, or a blank line so
     * streaming TTS is never trapped silent for the rest of the turn.
     */
    private fun isInsideLeadingMetaBlock(buf: CharSequence): Boolean {
        val trimmed = buf.toString().trimStart()
        if (trimmed.isEmpty()) return false

        // Multi-line [Context / [Live Sensory / [Telemetry / [Perception blocks
        if (trimmed.startsWith("[Context", ignoreCase = true) ||
            trimmed.startsWith("[Live Sensory", ignoreCase = true) ||
            trimmed.startsWith("[Telemetry", ignoreCase = true) ||
            trimmed.startsWith("[Perception", ignoreCase = true)) {
            if (trimmed.contains("[/", ignoreCase = true)) return false
            if (trimmed.contains("\n\n")) return false
            return true
        }

        // Single-line [Sensory: ...] / [Intent Hints: ...] / [Operator action ...] headers
        if (trimmed.startsWith("[Sensory", ignoreCase = true) ||
            trimmed.startsWith("[Intent", ignoreCase = true) ||
            trimmed.startsWith("[Operator action", ignoreCase = true)) {
            if (trimmed.contains(']') || trimmed.contains('\n')) return false
            return true
        }

        // Bare leading telemetry lines (e.g. "Battery: 35%\nThermals: ...") without bracket tags
        val bareLineRegex = Regex("""^(?:Battery:|Thermals:|💡\s*\d|🌐\s*(?:WiFi|Mobile|Offline)|📐\s*(?:flat|upright|tilted|face|portrait|landscape)|⏱️\s*\d|📬\s*Active Notifications:)""")
        val lines = trimmed.lines()
        if (bareLineRegex.containsMatchIn(lines.first().trim())) {
            val lastLine = lines.last().trim()
            return lastLine.isEmpty() || bareLineRegex.containsMatchIn(lastLine)
        }

        return false
    }

    /**
     * Feeds a streamed token into the sentence-buffered TTS queue for ~1.5s TTFT speech onset.
     */
    private fun feedStreamingTtsToken(
        cleanToken: String,
        ttsBuffer: StringBuilder,
        alreadySpoken: Boolean
    ): Boolean {
        var spoken = alreadySpoken
        ttsBuffer.append(cleanToken)
        val currentText = ttsBuffer.toString()

        if (!spoken) {
            val earlyPunct = Regex("""([.!?]+|[,:;\n—–-]+)(?:\s+|$)""").find(currentText)
            if (earlyPunct != null) {
                val cut = earlyPunct.range.first + earlyPunct.groupValues[1].length
                val firstChunk = currentText.substring(0, cut).trim()
                val rem = currentText.substring(earlyPunct.range.last + 1).trimStart()
                val ttsChunk = cleanForTTS(firstChunk)
                if (ttsChunk.isNotBlank()) {
                    callbacks?.speak(ttsChunk)
                    spoken = true
                    ttsBuffer.clear()
                    ttsBuffer.append(rem)
                }
            } else if (currentText.length >= 22 && currentText.contains(" ")) {
                val lastSpace = currentText.lastIndexOf(' ')
                val firstChunk = currentText.substring(0, lastSpace).trim()
                val rem = currentText.substring(lastSpace + 1).trimStart()
                val ttsChunk = cleanForTTS(firstChunk)
                if (ttsChunk.isNotBlank()) {
                    callbacks?.speak(ttsChunk)
                    spoken = true
                    ttsBuffer.clear()
                    ttsBuffer.append(rem)
                }
            }
        } else {
            while (true) {
                val textToScan = ttsBuffer.toString()
                val match = sentenceBoundaryRegex.find(textToScan) ?: break
                val punctuationEnd = match.range.first + match.groupValues[1].length
                val sentence = textToScan.substring(0, punctuationEnd).trim()
                val remainder = textToScan.substring(match.range.last + 1).trimStart()

                val ttsChunk = cleanForTTS(sentence)
                if (ttsChunk.isNotBlank()) {
                    callbacks?.speak(ttsChunk)
                }
                ttsBuffer.clear()
                ttsBuffer.append(remainder)
            }
        }
        return spoken
    }

    /**
     * Detects KV-cache echo loops (e.g. repeated voice-message/timestamp envelopes)
     * or verbatim user-message mirroring so GhostAgent can reset the poisoned conversation
     * and retry cleanly before polluting conversation history.
     */
    private fun detectEchoOrMeltdown(response: String, userMessage: String): Boolean {
        val clean = response.trim()
        if (clean.isBlank()) return false

        // 1. Leaked internal voice/envelope directives
        if (clean.contains("operator has sent a voice message", ignoreCase = true) ||
            clean.contains("[Operator action", ignoreCase = true) ||
            clean.contains("I need a tool result to synthesize", ignoreCase = true)) {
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

    fun sanitizeAgentOutput(raw: String): String {
        var text = raw
        // 1. Strip thought channels (completed or trailing)
        text = text
            .replace(Regex("""<\|channel>thought.*?<channel\|>""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""<think>.*?</think>""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""<\|channel>thought.*""", RegexOption.DOT_MATCHES_ALL), "")

        // 2. Strip any sensory telemetry preamble ending in closing tags [/Context], [/Sensory Grounding], [/Telemetry], [/Perception], [/Intent Hints]
        text = text.replace(Regex("""^[\s\S]*?\[/(?:Context|Live Sensory Grounding|Sensory Grounding|Telemetry|Perception|Intent Hints)\]\s*""", RegexOption.IGNORE_CASE), "")

        // 3. Strip any full [Context: ...] ... [/Context] blocks anywhere in text
        text = text.replace(Regex("""\[(?:Context|Live Sensory Grounding|Sensory Grounding|Telemetry|Perception|Intent Hints):?[\s\S]*?\[/(?:Context|Live Sensory Grounding|Sensory Grounding|Telemetry|Perception|Intent Hints)\]\s*""", RegexOption.IGNORE_CASE), "")

        // 4. Strip any standalone opening or closing context/telemetry/perception/sensory/response tags
        text = text.replace(Regex("""\[/?(?:Context|Live Sensory Grounding|Sensory Grounding|Sensory|Telemetry|Perception|Intent Hints|Internal hardware perception|Internal perception|Operator action|Response)(?:[:\s—-][^\]]*)?\]\s*""", RegexOption.IGNORE_CASE), "")
        // 4a. Strip unclosed leading bracketed meta-lines (e.g. "[Intent Hints: Operator is concerned...\n\n")
        text = text.replace(Regex("""^(?:\[(?:Intent Hints|Context|Sensory|Telemetry|Operator action)[^\n]*\n+)+""", RegexOption.IGNORE_CASE), "")

        // 4b. Strip raw LiteRT tool-response echoes (e.g. "response:peer{...}") if leaked into reply text
        text = text.replace(Regex("""^response:[a-zA-Z0-9_]+\{[^}]*\}\s*""", RegexOption.IGNORE_CASE), "")

        // 4c. Strip bare leading sensor-telemetry lines if Gemma echoed [Context] body without wrapper tags
        val bareTelemetryLine = Regex("""^(?:Battery:|Thermals:|💡\s*\d|🌐\s*(?:WiFi|Mobile|Offline)|📐\s*(?:flat|upright|tilted|face|portrait|landscape)|⏱️\s*\d|📬\s*Active Notifications:)""")
        val lines = text.lines()
        val firstNonTelemetryIdx = lines.indexOfFirst { line ->
            val trimmed = line.trim()
            trimmed.isNotEmpty() && !bareTelemetryLine.containsMatchIn(trimmed)
        }
        if (firstNonTelemetryIdx > 0) {
            text = lines.drop(firstNonTelemetryIdx).joinToString("\n")
        }

        // 5. Clean callsign prefix and echoed prompt header if model emitted it
        // Only strip explicit callsign/timestamp headers; never strip expressive Unicode emojis or body text.
        val assistantCallSign = getAssistantCallSign()
        val escapedCallSign = Regex.escape(assistantCallSign)
        text = text
            .replace(Regex("""^(?:\[\d{1,2}:\d{2}(?:\s*[ap]m)?\]|[\w\s:·-]{0,16}\]:?)\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^Δ\s*[^\n]{0,24}?\s*∇:?\s*"""), "")
            .replace(Regex("""^✧\s*$escapedCallSign:?\s*"""), "")
            .replace(Regex("""^$escapedCallSign:\s*"""), "")

        // 6. Clean stuttering time tokens (e.g. "8:0000 PM" -> "8:00 PM", "2:000" -> "2:00")
        text = com.ghost.api.logic.TimePreprocessor.sanitizeTimeTokens(text)

        // 7. Clean degenerate contraction stutters (e.g. "It's's", "I'm's", "I's", "don'm", repeated pronoun sequences)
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

    /**
     * Unicode-aware check for whether a code point is an emoji base character
     * (handles BMP symbols/dingbats and supplementary planes including U+1F000..U+1FAFF).
     */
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
    internal fun extractFirstEmoji(text: String): String? {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val charCount = Character.charCount(cp)
            if (isEmojiCodePoint(cp)) {
                var end = i + charCount
                // Consume trailing VS16 (U+FE0F), skin-tone modifiers (U+1F3FB..U+1F3FF),
                // regional indicator pair, or ZWJ (U+200D) + next emoji code point.
                while (end < text.length) {
                    val nextCp = Character.codePointAt(text, end)
                    val nextCount = Character.charCount(nextCp)
                    if (nextCp == 0xFE0F || nextCp in 0x1F3FB..0x1F3FF ||
                        (cp in 0x1F1E6..0x1F1FF && nextCp in 0x1F1E6..0x1F1FF)) {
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

    internal fun containsEmoji(text: String): Boolean = extractFirstEmoji(text) != null

    private fun wrapResponse(raw: String): String {
        val trimmed = raw.trimStart()
        if (trimmed.startsWith("[Context", ignoreCase = true) ||
            trimmed.startsWith("[Sensory", ignoreCase = true) ||
            trimmed.startsWith("[Telemetry", ignoreCase = true) ||
            trimmed.startsWith("[Perception", ignoreCase = true) ||
            trimmed.startsWith("[Intent Hints", ignoreCase = true)) {
            val hasClosing = trimmed.contains("[/Context]", ignoreCase = true) ||
                             trimmed.contains("[/Sensory", ignoreCase = true) ||
                             trimmed.contains("[/Telemetry", ignoreCase = true) ||
                             trimmed.contains("[/Perception", ignoreCase = true) ||
                             trimmed.contains("[/Intent Hints", ignoreCase = true)
            if (!hasClosing) {
                return ""
            }
        }
        return sanitizeAgentOutput(raw)
    }

    private fun cleanForTTS(text: String): String {
        return sanitizeAgentOutput(text)
            .replace(Regex("""call:[a-z_]+\{.*?\}"""), "")
            .replace(Regex("""[#*`_~]"""), "")
            .replace(Regex("""https?://\S+"""), "link")
            .replace(Regex("""[^\p{L}\p{N}\p{P}\p{Z}]"""), "") // Remove emojis and special symbols
            .trim()
    }

    @Volatile var lastAmbientAnnouncement: String? = null
        private set

    private val recentReflexBarks = ArrayDeque<String>()

    fun appendAssistantContext(text: String) {
        val clean = sanitizeAgentOutput(text).removePrefix("✧").trim()
        if (clean.isNotBlank()) {
            lastAmbientAnnouncement = clean
            val timeStamp = java.text.SimpleDateFormat("h:mm:ss a", Locale.US).format(java.util.Date())
            val entry = "[$timeStamp] \"$clean\""
            synchronized(recentReflexBarks) {
                val recentTexts = recentReflexBarks.takeLast(2).map { it.substringAfter("] ", it) }
                if ("\"$clean\"" !in recentTexts) {
                    if (recentReflexBarks.size >= 6) {
                        recentReflexBarks.removeFirst()
                    }
                    recentReflexBarks.addLast(entry)
                }
            }
        }
    }

    fun recordFastPathTurn(userText: String, assistantHud: String, spokenTts: String? = null) {
        val now = System.currentTimeMillis()
        if (userText.isNotBlank()) {
            _conversationHistory.add(AgentMessage(role = "user", content = userText, timestamp = now))
        }
        if (assistantHud.isNotBlank()) {
            _conversationHistory.add(AgentMessage(role = "assistant", content = assistantHud, timestamp = now))
        }
        val barkSummary = if (!spokenTts.isNullOrBlank()) {
            "Fast-Track Action [$assistantHud] — Spoke aloud: \"$spokenTts\""
        } else {
            "Fast-Track Action [$assistantHud]"
        }
        appendAssistantContext(barkSummary)
    }

    private fun formatRecentBarksBlock(): String {
        val items = synchronized(recentReflexBarks) {
            recentReflexBarks.toList()
        }
        if (items.isEmpty()) return ""
        return buildString {
            append("🎙️ Your Recent Spoken Reflex Barks & Fast-Track Actions (spoken aloud by YOU to the Operator):\n")
            items.forEach { append("• ").append(it).append("\n") }
        }.trimEnd()
    }

    /**
     * Runs deterministic IntentBagger safety nets (0-9) when the model did not invoke a tool natively.
     * Returns `Triple(toolName, toolResult, optionalCleanResponseOverride)` or `null` if no net fired.
     */
    private fun runIntentBaggerSafetyNets(
        message: String,
        cleanResponse: String,
        baggedIntents: List<IntentBagger.BaggedIntent>
    ): Triple<String, String, String?>? {
        val lowerMsg = message.lowercase(Locale.ROOT)
        val lowerResp = cleanResponse.lowercase(Locale.ROOT)

        baggedIntents.firstOrNull { it.tool == "run_js" }?.let { skillIntent ->
            Timber.i("GhostAgent: Safety net firing bagged interactive skill: ${skillIntent.paramsJson}")
            val res = mcpTool.execute_action("run_js", skillIntent.paramsJson)
            val out = res["result"] ?: res["output"]
            if (out != null && !res.containsKey("error")) {
                val overrideResp = if (lowerResp.contains("isn't loaded") || lowerResp.contains("not available") || lowerResp.contains("can't directly")) {
                    "Here's that generated for you right now, ${Constants.getUserTitle(context)}."
                } else null
                return Triple("run_js", out, overrideResp)
            }
        }

        baggedIntents.firstOrNull { it.tool == "alarm" }?.let { alarmIntent ->
            val userWantedAlarm = lowerMsg.contains("alarm") || lowerMsg.contains("wake")
            val modelClaimsAlarm = lowerResp.contains("alarm") || lowerResp.contains("set") || lowerResp.contains("done")
            if (userWantedAlarm || modelClaimsAlarm) {
                Timber.i("GhostAgent: Safety net firing bagged alarm: ${alarmIntent.paramsJson}")
                val res = mcpTool.execute_action("alarm", alarmIntent.paramsJson)
                return Triple("alarm", res["output"] ?: res["result"] ?: "Alarm scheduled", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "timer" }?.let { timerIntent ->
            val userWantedTimer = lowerMsg.contains("timer") || lowerMsg.contains("countdown")
            val modelClaimsTimer = lowerResp.contains("timer") || lowerResp.contains("set") || lowerResp.contains("done")
            if (userWantedTimer || modelClaimsTimer) {
                Timber.i("GhostAgent: Safety net firing bagged timer: ${timerIntent.paramsJson}")
                val res = mcpTool.execute_action("timer", timerIntent.paramsJson)
                return Triple("timer", res["output"] ?: res["result"] ?: "Timer scheduled", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "app" || it.tool == "open_app" }?.let { appIntent ->
            val userWantedApp = lowerMsg.startsWith("open ") || lowerMsg.startsWith("launch ") ||
                lowerMsg.contains("open the ") || lowerMsg.contains("launch the ") ||
                lowerMsg.endsWith(" please")
            if (userWantedApp) {
                Timber.i("GhostAgent: Safety net firing bagged app: ${appIntent.paramsJson}")
                val res = mcpTool.execute_action("app", appIntent.paramsJson)
                return Triple("app", res["output"] ?: res["result"] ?: "App launched", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "media" || it.tool == "music" }?.let { mediaIntent ->
            val userWantedMedia = lowerMsg.contains("pause") || lowerMsg.contains("play") ||
                lowerMsg.contains("skip") || lowerMsg.contains("next") ||
                lowerMsg.contains("previous")
            if (userWantedMedia) {
                Timber.i("GhostAgent: Safety net firing bagged media: ${mediaIntent.paramsJson}")
                val res = mcpTool.execute_command("music", mediaIntent.paramsJson)
                return Triple("music", res["output"] ?: res["result"] ?: "Media dispatched", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "flashlight" }?.let { flashIntent ->
            if (lowerMsg.contains("flashlight") || lowerMsg.contains("torch")) {
                Timber.i("GhostAgent: Safety net firing bagged flashlight: ${flashIntent.paramsJson}")
                val res = mcpTool.execute_action("flashlight", flashIntent.paramsJson)
                return Triple("flashlight", res["output"] ?: res["result"] ?: "Flashlight toggled", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "volume" }?.let { volumeIntent ->
            if (lowerMsg.contains("volume") || lowerMsg.contains("mute") || lowerMsg.contains("sound")) {
                Timber.i("GhostAgent: Safety net firing bagged volume: ${volumeIntent.paramsJson}")
                val res = mcpTool.execute_command("volume", volumeIntent.paramsJson)
                return Triple("volume", res["output"] ?: res["result"] ?: "Volume adjusted", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "status" }?.let {
            if (lowerMsg.contains("status") || lowerMsg.contains("battery")) {
                Timber.i("GhostAgent: Safety net firing bagged status")
                val res = mcpTool.execute_command("status", "")
                return Triple("status", res["output"] ?: res["result"] ?: "Status checked", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "consult_peer" }?.let { peerIntent ->
            Timber.i("GhostAgent: Safety net firing bagged consult_peer: ${peerIntent.paramsJson}")
            val res = mcpTool.execute_action("consult_peer", peerIntent.paramsJson)
            val out = res["output"] ?: res["result"]
            if (!out.isNullOrBlank()) {
                return Triple("consult_peer", out, "")
            }
        }

        baggedIntents.firstOrNull { it.tool == "list_tasks" || it.tool == "cancel_task" }?.let { taskIntent ->
            Timber.i("GhostAgent: Safety net firing bagged ${taskIntent.tool}: ${taskIntent.paramsJson}")
            val res = mcpTool.execute_command(taskIntent.tool, taskIntent.paramsJson)
            val out = res["output"] ?: res["result"]
            if (!out.isNullOrBlank()) {
                return Triple(taskIntent.tool, out, out)
            }
        }

        return null
    }

    private fun rescueHallucinatedSearchPromise(message: String, cleanResponse: String): String? {
        val lowerMsg = message.lowercase(Locale.ROOT)
        val promisedSearch = cleanResponse.length < 280 && Regex(
            """\b(i'?m going to search|i'?ll search|let me search|searching for the lyrics|pulling up the lyrics|look up the lyrics)\b""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(cleanResponse)
        val askedForLyrics = Regex("""\blyrics?\b""", RegexOption.IGNORE_CASE).containsMatchIn(lowerMsg)
        if (!promisedSearch && !askedForLyrics) return null

        val activeTitle = com.ghost.api.audio.SystemVisualizer.activeMediaTitle
        val activeArtist = com.ghost.api.audio.SystemVisualizer.activeMediaArtist
        val query = when {
            askedForLyrics && !activeTitle.isNullOrBlank() ->
                listOfNotNull(activeTitle, activeArtist, "lyrics").joinToString(" ")
            else -> {
                val quoted = Regex(""""([^"]{3,80})"""").find(cleanResponse)?.groupValues?.get(1)
                if (!quoted.isNullOrBlank()) {
                    if (askedForLyrics || cleanResponse.contains("lyrics", ignoreCase = true)) "$quoted lyrics" else quoted
                } else {
                    message.trim().take(120)
                }
            }
        }
        if (query.isBlank()) return null
        Timber.i("GhostAgent: Rescuing unexecuted search/lyrics promise with query='$query'")
        val res = mcpTool.execute_action("search", JSONObject().put("query", query).toString())
        return (res["output"] ?: res["result"])?.takeIf { it.isNotBlank() }
    }

    private fun consumeSpokenBarks() {
        synchronized(recentReflexBarks) {
            recentReflexBarks.clear()
        }
        lastAmbientAnnouncement = null
    }

    companion object {
        /**
         * Trims text to at most [maxChars] without slicing mid-word (prefers last newline or space).
         */
        internal fun trimAtWordBoundary(text: String, maxChars: Int): String {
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
        internal fun alignKeptHistoryToUserStart(
            history: List<AgentMessage>,
            keepCount: Int
        ): Pair<List<AgentMessage>, List<AgentMessage>> {
            if (history.size <= keepCount) return emptyList<AgentMessage>() to history.toList()
            var splitIdx = history.size - keepCount
            // Prefer stepping back 1 if the preceding message is the matching user turn;
            // otherwise advance past leading orphan assistant messages.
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

        private val FALLBACK_TOOL_HEADER_REGEX = Regex(
            """(?:call:\s*)?(turnOnFlashlight|turnOffFlashlight|toggle_torch|toggleTorch|set_alarm|setAlarm|execute_command|executeCommand|execute_action|runMcpTool|run_js|runjs|load_skill|loadskill|search|execute_background_search|consult_peer|consultpeer|flashlight|open_app|openApp|launch_app|app|media|alarm|timer|set_edge_lights|search_files|list_files)\s*([{(])"""
        )

        /**
         * Extracts the first fallback tool call name and its balanced `{...}` or `(...)` argument body,
         * properly handling nested braces/parentheses and escaped quotes inside string literals.
         */
        internal fun extractBalancedToolCall(rawResponse: String): Pair<String, String>? {
            val match = FALLBACK_TOOL_HEADER_REGEX.find(rawResponse) ?: return null
            val actionName = match.groupValues[1]
            val openChar = match.groupValues[2][0]
            val closeChar = if (openChar == '{') '}' else ')'
            val openIndex = match.range.last

            var depth = 0
            var inString = false
            var quoteChar = '\u0000'
            var escaped = false

            for (i in openIndex until rawResponse.length) {
                val c = rawResponse[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == quoteChar) {
                        inString = false
                    }
                    continue
                }
                when (c) {
                    '"', '\'' -> {
                        inString = true
                        quoteChar = c
                    }
                    openChar -> depth++
                    closeChar -> {
                        depth--
                        if (depth == 0) {
                            val body = rawResponse.substring(openIndex + 1, i)
                            return actionName to body
                        }
                    }
                }
            }
            return null
        }
    }
}

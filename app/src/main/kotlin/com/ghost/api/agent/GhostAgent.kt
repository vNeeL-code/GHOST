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
    private val checkpointStore = AgentCheckpointStore(File(checkpointDir, "ghost_agent_checkpoint.json"), gson)
    private val fallbackToolExecutor = FallbackToolExecutor(context, mcpTool)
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

    private fun isToolInvocation(buffer: CharSequence): Boolean = AgentOutputSanitizer.isToolInvocation(buffer)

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

    private fun extractTimerDurationLabel(params: String): String =
        FallbackToolExecutor.extractTimerDurationLabel(params)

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
        val execution = fallbackToolExecutor.tryExecuteFallbackTool(rawResponse) ?: return null
        if (execution.executedToolName != null) {
            lastExecutedToolName = execution.executedToolName
        }
        if (execution.executedToolOutput != null) {
            lastExecutedToolResult = execution.executedToolOutput
        }
        return execution.responseText
    }

    fun checkpoint() {
        val historySnapshot = synchronized(_conversationHistory) { _conversationHistory.takeLast(30) }
        checkpointStore.save(historySnapshot, turnCount.get(), rollingMemory)
    }

    private fun restoreCheckpoint() {
        val state = checkpointStore.restore(::sanitizeAgentOutput) ?: return
        synchronized(_conversationHistory) {
            _conversationHistory.clear()
            _conversationHistory.addAll(state.conversationHistory)
        }
        turnCount.set(state.turnCount)
        rollingMemory = state.rollingMemory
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
    private fun isInsideLeadingMetaBlock(buf: CharSequence): Boolean =
        AgentOutputSanitizer.isInsideLeadingMetaBlock(buf)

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
    private fun detectEchoOrMeltdown(response: String, userMessage: String): Boolean =
        AgentOutputSanitizer.detectEchoOrMeltdown(response, userMessage)

    fun sanitizeAgentOutput(raw: String): String =
        AgentOutputSanitizer.sanitizeAgentOutput(raw, getAssistantCallSign())

    internal fun extractFirstEmoji(text: String): String? =
        AgentOutputSanitizer.extractFirstEmoji(text)

    internal fun containsEmoji(text: String): Boolean =
        AgentOutputSanitizer.containsEmoji(text)

    private fun wrapResponse(raw: String): String =
        AgentOutputSanitizer.wrapResponse(raw, getAssistantCallSign())

    private fun cleanForTTS(text: String): String =
        AgentOutputSanitizer.cleanForTTS(text, getAssistantCallSign())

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

    private fun runIntentBaggerSafetyNets(
        message: String,
        cleanResponse: String,
        baggedIntents: List<IntentBagger.BaggedIntent>
    ): Triple<String, String, String?>? =
        fallbackToolExecutor.runIntentBaggerSafetyNets(message, cleanResponse, baggedIntents)

    private fun rescueHallucinatedSearchPromise(message: String, cleanResponse: String): String? =
        fallbackToolExecutor.rescueHallucinatedSearchPromise(message, cleanResponse)

    private fun consumeSpokenBarks() {
        synchronized(recentReflexBarks) {
            recentReflexBarks.clear()
        }
        lastAmbientAnnouncement = null
    }

    companion object {
        internal fun trimAtWordBoundary(text: String, maxChars: Int): String =
            AgentCheckpointStore.trimAtWordBoundary(text, maxChars)

        internal fun alignKeptHistoryToUserStart(
            history: List<AgentMessage>,
            keepCount: Int
        ): Pair<List<AgentMessage>, List<AgentMessage>> =
            AgentCheckpointStore.alignKeptHistoryToUserStart(history, keepCount)

        internal fun extractBalancedToolCall(rawResponse: String): Pair<String, String>? =
            FallbackToolExecutor.extractBalancedToolCall(rawResponse)
    }
}

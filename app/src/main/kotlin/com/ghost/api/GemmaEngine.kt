package com.ghost.api

import android.content.Context
import android.graphics.Bitmap
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ToolSet
import com.google.ai.edge.litertlm.tool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * GemmaEngine - LiteRT-LM based multimodal inference engine
 */
class GemmaEngine(private val context: Context) : LlmBackend {

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    @Volatile private var pendingCloseConversation: Conversation? = null
    private val sessionMutex = Mutex()

    private var toolSets: List<ToolSet> = emptyList()
    private val isBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Creates a LiteRT-LM [Conversation] attaching any active dynamic [com.google.ai.edge.litertlm.LoraConfig].
     * If loading the LoRA cartridge fails (e.g., incompatible base model or corrupt adapter),
     * automatically falls back to the base model (`loraConfig = null`) so inference never bricks.
     */
    private fun createConversationWithLora(eng: Engine, systemPrompt: String): Conversation {
        val sysInstr = if (systemPrompt.isNotBlank()) Contents.of(systemPrompt) else null
        val mappedTools = toolSets.map { tool(it) }
        val loraConfig = com.ghost.api.logic.LoraManager.resolveActiveLoraConfig(context)
        if (loraConfig != null) {
            try {
                val withLora = ConversationConfig(
                    samplerConfig = samplerConfig,
                    systemInstruction = sysInstr,
                    tools = mappedTools,
                    loraConfig = loraConfig
                )
                val conv = eng.createConversation(withLora)
                Timber.i("GemmaEngine: Attached dynamic LoRA cartridge (lora=${loraConfig.loraPath}, audioLora=${loraConfig.audioLoraPath})")
                return conv
            } catch (e: Throwable) {
                Timber.w(e, "GemmaEngine: Dynamic LoRA failed to attach (${loraConfig.loraPath}); falling back to base weights.")
            }
        }
        val baseConfig = ConversationConfig(
            samplerConfig = samplerConfig,
            systemInstruction = sysInstr,
            tools = mappedTools
        )
        return eng.createConversation(baseConfig)
    }

    /**
     * Safely closes any retired Conversation that was handed off by a late-finishing native callback thread.
     * Must be called while holding [sessionMutex].
     */
    private fun disposePendingConversationLocked() {
        val stale = pendingCloseConversation
        if (stale != null) {
            pendingCloseConversation = null
            try {
                stale.close()
                Timber.i("GemmaEngine: Disposed deferred stale conversation safely.")
            } catch (e: Throwable) {
                Timber.w(e, "GemmaEngine: Failed to close deferred stale conversation")
            }
        }
    }
    
    // Sampler config for inference - tuned for 4-bit E4B focus + grammar headroom (temp=0.65, topP=0.90, topK=45)
    private var samplerConfig: SamplerConfig = SamplerConfig(
        topK = 45,
        topP = 0.90,
        temperature = 0.65
    )

    override var activeBackend: String? = null
        private set

    override var maxNumTokens: Int = Constants.MAX_TOKENS_E4B
        private set

    override fun getActiveTokenCount(): Int {
        return try {
            conversation?.getTokenCount() ?: 0
        } catch (_: Throwable) {
            0
        }
    }

    private var lastModelPath: String = ""
    private var lastSystemPrompt: String = ""
    private var lastVisionEnabled: Boolean = true
    private var lastAudioEnabled: Boolean = true

    @OptIn(ExperimentalApi::class)
    suspend fun initialize(
        modelPath: String,
        systemPrompt: String,
        enableVision: Boolean = true,
        enableAudio: Boolean = true,
        toolSets: List<ToolSet> = emptyList(),
        forcedBackend: String? = null
    ): String? {
        // Cache these for potential hard resets
        this.lastModelPath = modelPath
        this.lastSystemPrompt = systemPrompt
        this.lastVisionEnabled = enableVision
        this.lastAudioEnabled = enableAudio
        this.toolSets = toolSets

        return sessionMutex.withLock {
            initializeInternal(modelPath, systemPrompt, enableVision, enableAudio, toolSets, forcedBackend)
        }
    }

    /**
     * Core initialization logic — must be called while sessionMutex is already held.
     * Extracted to avoid deadlock when called from hardReset() which also holds the mutex.
     */
    @OptIn(ExperimentalApi::class)
    private fun initializeInternal(
        modelPath: String,
        systemPrompt: String,
        enableVision: Boolean,
        enableAudio: Boolean,
        toolSets: List<ToolSet>,
        forcedBackend: String? = null
    ): String? {
        return runCatching {
            Timber.i("Initializing Gemma Engine...")
            disposePendingConversationLocked()
            Engine.setNativeMinLogSeverity(LogSeverity.INFO)

            val sharedGpuBackend = Backend.GPU()
            
            val backendsToTry = when (forcedBackend?.uppercase()) {
                "CPU" -> listOf("CPU" to Backend.CPU())
                "GPU" -> listOf("GPU" to sharedGpuBackend, "CPU" to Backend.CPU())
                else -> listOf("GPU" to sharedGpuBackend, "CPU" to Backend.CPU())
            }
            
            var modelMaxTokens = Constants.getMaxTokensForModel(modelPath, context)
            var supportsSpeculativeDecoding = false
            try {
                ModelInfo.from(modelPath).use { modelInfo ->
                    val nativeMaxContext = modelInfo.maxContextTokens()
                    if (nativeMaxContext > 0 && modelMaxTokens > nativeMaxContext) {
                        Timber.i("Clamping modelMaxTokens ($modelMaxTokens) to native bundle limit ($nativeMaxContext)")
                        modelMaxTokens = nativeMaxContext
                    }
                    if (modelInfo is ModelInfo.Llm) {
                        supportsSpeculativeDecoding = modelInfo.hasSpeculativeDecodingSupport()
                    }
                }
                Timber.i("ModelInfo for $modelPath: maxTokens=$modelMaxTokens, speculativeDecoding=$supportsSpeculativeDecoding")
            } catch (e: Exception) {
                Timber.d("ModelInfo capability check skipped/unsupported: ${e.message}")
            }

            maxNumTokens = modelMaxTokens
            Timber.i("Configuring GemmaEngine with maxNumTokens=$modelMaxTokens for model: $modelPath")

            var lastError: Throwable? = null
            for ((backendName, preferredBackend) in backendsToTry) {
                val isGpu = backendName == "GPU"
                val visionBackend = if (enableVision) {
                    if (isGpu) sharedGpuBackend else Backend.CPU()
                } else null

                val engineConfig = EngineConfig(
                    modelPath = modelPath,
                    backend = preferredBackend,  // Main inference backend
                    visionBackend = visionBackend,  // Match CPU/GPU mode cleanly
                    audioBackend = if (enableAudio) Backend.CPU() else null,    // must be CPU for Gemma
                    maxNumTokens = modelMaxTokens,
                    maxNumImages = if (enableVision) 2 else 0,
                    cacheDir = context.codeCacheDir.absolutePath  // Private internal storage (safe from Samsung Knox SELinux sandbox blocks)
                )

                var candidateEngine: Engine? = null
                var candidateConversation: Conversation? = null
                try {
                    ExperimentalFlags.enableSpeculativeDecoding = (isGpu && supportsSpeculativeDecoding)
                    val newEngine = Engine(engineConfig)
                    candidateEngine = newEngine
                    newEngine.initialize()
                    ExperimentalFlags.enableSpeculativeDecoding = false

                    val newConversation = createConversationWithLora(newEngine, systemPrompt)
                    candidateConversation = newConversation

                    try { conversation?.close() } catch (_: Throwable) {}
                    try { engine?.close() } catch (_: Throwable) {}
                    engine = newEngine
                    conversation = newConversation

                    activeBackend = "LiteRT-LM ($backendName${if (supportsSpeculativeDecoding && isGpu) " + MTP" else ""})"
                    Timber.i("GemmaEngine initialized successfully on $backendName (MTP=$supportsSpeculativeDecoding, maxNumTokens=$modelMaxTokens)")
                    return null // Success!
                } catch (e: Throwable) {
                    Timber.w(e, "Native Engine Initialization Failed for $backendName: ${e.message}")
                    lastError = e
                    ExperimentalFlags.enableSpeculativeDecoding = false
                    try { candidateConversation?.close() } catch (_: Throwable) {}
                    try { candidateEngine?.close() } catch (_: Throwable) {}
                    candidateConversation = null
                    candidateEngine = null
                    // Force GC after failed GPU allocation to free native buffers before trying CPU
                    System.gc()
                    Runtime.getRuntime().gc()
                    // Continue to the next backend in the loop
                }
            }
            
            // If we exhausted all backends
            val errorMsg = lastError?.message ?: "Unknown fatal error"
            Timber.e("All backends failed to initialize. Last error: $errorMsg")
            return errorMsg
        }.getOrElse { it.message ?: "Unknown fatal error" }
    }

    override suspend fun generateResponse(
        prompt: String,
        images: List<Bitmap>,
        audioData: ByteArray?
    ): String {
        var finalResponse = ""
        var error: String? = null
        streamResponse(
            prompt = prompt,
            images = images,
            audioData = audioData,
            onToken = {},
            onComplete = { finalResponse = it },
            onError = { error = it }
        )
        error?.let { throw Exception(it) }
        return finalResponse
    }

    override suspend fun streamResponse(
        prompt: String,
        images: List<Bitmap>,
        audioData: ByteArray?,
        onToken: (String) -> Unit,
        onComplete: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val startTime = System.currentTimeMillis()
        val streamSignal = CompletableDeferred<Unit>()
        val callbackFinished = CompletableDeferred<Unit>()
        val isAborted = java.util.concurrent.atomic.AtomicBoolean(false)
        val detachedByWatchdog = java.util.concurrent.atomic.AtomicBoolean(false)
        val isLoopDetected = java.util.concurrent.atomic.AtomicBoolean(false)
        val needsConversationReset = java.util.concurrent.atomic.AtomicBoolean(false)
        val pendingStreamError = java.util.concurrent.atomic.AtomicReference<String?>(null)
        
        // Use a lock ONLY to start the stream and verify state
        var startError: String? = null
        val activeConv = sessionMutex.withLock {
            disposePendingConversationLocked()
            if (isBusy.getAndSet(true)) {
                startError = "Engine is currently busy with another inference."
                null
            } else {
                if (conversation == null) {
                    val eng = engine
                    if (eng != null) {
                        try {
                            conversation = createConversationWithLora(eng, lastSystemPrompt)
                            Timber.i("GemmaEngine: Auto-recovered conversation from null state.")
                        } catch (e: Exception) {
                            Timber.e(e, "GemmaEngine: Failed to auto-recover conversation")
                        }
                    }
                }
                val conv = conversation
                if (conv == null) {
                    isBusy.set(false)
                    startError = "Engine not initialized"
                    null
                } else {
                    conv
                }
            }
        }

        if (startError != null || activeConv == null) {
            onError(startError ?: "Engine not initialized")
            return
        }

        try {
            val contents = withContext(kotlinx.coroutines.Dispatchers.IO) {
                val list = mutableListOf<Content>()
                
                for (image in images) {
                    list.add(Content.ImageBytes(image.toJpegByteArray()))
                }
                audioData?.let {
                    list.add(Content.AudioBytes(it))
                }
                // add the text after image and audio for the accurate last token
                if (prompt.isNotBlank()) {
                    list.add(Content.Text(prompt))
                }
                list
            }

            var fullResponse = ""
            activeConv.sendMessageAsync(
                Contents.of(contents),
                object : MessageCallback {
                    override fun onMessage(message: Message) {
                        if (isLoopDetected.get() || isAborted.get()) return
                        val token = message.toString()
                        
                        if (fullResponse.isEmpty()) {
                            Timber.i("⏱️ First token received after ${System.currentTimeMillis() - startTime}ms")
                        }
                        fullResponse += token

                        // Live runaway loop guard: immediately halt if token/phrase repeats.
                        // IMPORTANT: Never call activeConv.close() inside onMessage (which executes on the C++ worker thread),
                        // as destroying the native Conversation while its callback is on the call stack causes a native SIGSEGV.
                        val tail = fullResponse.takeLast(400)
                        val loopMatch = findDegenerateLoopMatch(tail)
                        if (loopMatch != null) {
                            Timber.w("🚨 Live runaway token loop detected in stream ('${loopMatch.value.take(60)}...'). Cancelling native generation.")
                            isLoopDetected.set(true)
                            needsConversationReset.set(true)
                            try {
                                activeConv.cancelProcess()
                            } catch (e: Throwable) {
                                Timber.w(e, "Error calling cancelProcess on loop detect")
                            }
                            streamSignal.complete(Unit)
                            return
                        }

                        onToken(token)
                    }
                    override fun onDone() {
                        try {
                            if (!isLoopDetected.get() && !isAborted.get()) {
                                onComplete(truncateRepetition(fullResponse))
                            }
                        } finally {
                            if (detachedByWatchdog.get()) {
                                // Watchdog already detached `conversation` and cleared `isBusy` — only queue
                                // the finished native handle for safe disposal without touching `isBusy`.
                                pendingCloseConversation = activeConv
                                Timber.i("GemmaEngine: Late native worker finished (onDone); queued detached conversation for safe disposal.")
                            }
                            callbackFinished.complete(Unit)
                            streamSignal.complete(Unit)
                        }
                    }
                    override fun onError(throwable: Throwable) {
                        try {
                            if (!isLoopDetected.get() && !isAborted.get()) {
                                val errMsg = throwable.message ?: "Stream error"
                                if (errMsg.contains("token", ignoreCase = true) || errMsg.contains("Status Code: 3", ignoreCase = true)) {
                                    Timber.w("GemmaEngine: Marking native conversation for reset due to token limit breach: $errMsg")
                                    needsConversationReset.set(true)
                                }
                                pendingStreamError.set(errMsg)
                            }
                        } finally {
                            if (detachedByWatchdog.get()) {
                                pendingCloseConversation = activeConv
                                Timber.i("GemmaEngine: Late native worker finished (onError); queued detached conversation for safe disposal.")
                            }
                            callbackFinished.complete(Unit)
                            streamSignal.complete(Unit)
                        }
                    }
                }
            )
            
            // Wait for completion outside the mutex - using await() with graceful recovery
            try {
                kotlinx.coroutines.withTimeout(45000) {
                    streamSignal.await()
                }
                if (isLoopDetected.get()) {
                    val exited = kotlinx.coroutines.withTimeoutOrNull(3000) {
                        callbackFinished.await()
                        true
                    } ?: false
                    if (!exited && !callbackFinished.isCompleted) {
                        detachedByWatchdog.set(true)
                        Timber.e("GemmaEngine: Native worker still active 3s after loop-detect cancelProcess(); watchdog detaching conversation without native close() and clearing isBusy.")
                    }
                    val truncated = truncateRepetition(fullResponse)
                    onComplete(truncated)
                } else {
                    pendingStreamError.get()?.let { errMsg ->
                        onError(errMsg)
                    }
                }
            } catch (te: kotlinx.coroutines.TimeoutCancellationException) {
                isAborted.set(true)
                needsConversationReset.set(true)
                Timber.w("GemmaEngine: Inference timed out after 45s, cancelling native process...")
                try {
                    activeConv.cancelProcess()
                } catch (e: Throwable) {
                    Timber.w(e, "Failed to cancel native process after timeout")
                }
                val exited = kotlinx.coroutines.withTimeoutOrNull(3000) {
                    callbackFinished.await()
                    true
                } ?: false
                if (!exited && !callbackFinished.isCompleted) {
                    detachedByWatchdog.set(true)
                    Timber.e("GemmaEngine: Native worker still active 3s after timeout cancelProcess(); watchdog detaching conversation without native close() and clearing isBusy to prevent permanent wedge.")
                }
                onError("Inference timed out after 45s.")
            } catch (ce: kotlinx.coroutines.CancellationException) {
                isAborted.set(true)
                needsConversationReset.set(true)
                Timber.i("GemmaEngine: Inference cancelled, cancelling active native process...")
                try {
                    activeConv.cancelProcess()
                } catch (e: Throwable) {
                    Timber.w(e, "Failed to cancel native process on cancellation")
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    val exited = kotlinx.coroutines.withTimeoutOrNull(3000) {
                        callbackFinished.await()
                        true
                    } ?: false
                    if (!exited && !callbackFinished.isCompleted) {
                        detachedByWatchdog.set(true)
                        Timber.e("GemmaEngine: Native worker still active 3s after cancellation; watchdog detaching conversation without native close() and clearing isBusy.")
                    }
                }
                throw ce
            }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                if (needsConversationReset.get() && (detachedByWatchdog.get() || !callbackFinished.isCompleted)) {
                    // Post-cancel watchdog: worker is wedged in JNI after 3s. Detach the local reference
                    // WITHOUT calling native close() (avoids UAF/SIGSEGV) so the next turn can spin up a fresh session.
                    sessionMutex.withLock {
                        if (conversation === activeConv) {
                            conversation = null
                        }
                    }
                } else if (needsConversationReset.get() && callbackFinished.isCompleted) {
                    // Brief yield so the JNI callback frame finishes returning to C++ before native close()
                    kotlinx.coroutines.delay(15)
                    sessionMutex.withLock {
                        disposePendingConversationLocked()
                        try {
                            activeConv.close()
                        } catch (e: Exception) {
                            Timber.w(e, "Failed to close conversation during reset")
                        }
                        if (conversation === activeConv) {
                            conversation = null
                        }
                        if (isLoopDetected.get()) {
                            val eng = engine
                            if (eng != null) {
                                try {
                                    conversation = createConversationWithLora(eng, lastSystemPrompt)
                                    Timber.i("Recreated clean conversation after loop detection.")
                                } catch (e: Exception) {
                                    Timber.w(e, "Error recreating conversation on loop detect")
                                    conversation = null
                                }
                            }
                        }
                    }
                }
                isBusy.set(false)
                if (!streamSignal.isCompleted) streamSignal.complete(Unit)
            }
        }
    }



    @OptIn(ExperimentalApi::class)
    override suspend fun softReset(systemPrompt: String, newToolSets: List<ToolSet>?) {
        lastSystemPrompt = systemPrompt
        if (newToolSets != null) {
            this.toolSets = newToolSets
        }
        if (isBusy.get()) {
            Timber.w("GemmaEngine: softReset called while inference is busy; cancelling active process and waiting...")
            try { conversation?.cancelProcess() } catch (_: Throwable) {}
            var waitTicks = 0
            while (isBusy.get() && waitTicks < 30) {
                kotlinx.coroutines.delay(100)
                waitTicks++
            }
            if (isBusy.get()) {
                Timber.e("GemmaEngine: Native worker still busy after 3s in softReset; skipping immediate close to prevent native UAF.")
                return
            }
        }
        sessionMutex.withLock {
            disposePendingConversationLocked()
            val eng = engine ?: return@withLock
            try {
                conversation?.close()
                conversation = null

                conversation = createConversationWithLora(eng, systemPrompt)
                Timber.i("Clean conversation soft reset succeeded.")
            } catch (e: Exception) {
                Timber.e(e, "Soft reset completely failed")
            }
        }
    }

    override suspend fun hardReset() {
        if (lastModelPath.isBlank()) return
        if (isBusy.get()) {
            Timber.w("GemmaEngine: hardReset called while inference is busy; cancelling active process and waiting...")
            try { conversation?.cancelProcess() } catch (_: Throwable) {}
            var waitTicks = 0
            while (isBusy.get() && waitTicks < 30) {
                kotlinx.coroutines.delay(100)
                waitTicks++
            }
        }
        sessionMutex.withLock {
            disposePendingConversationLocked()
            try {
                conversation?.close()
                engine?.close()
                conversation = null
                engine = null
                initializeInternal(lastModelPath, lastSystemPrompt, lastVisionEnabled, lastAudioEnabled, toolSets)
            } catch (e: Exception) {
                Timber.e(e, "Hard reset failure")
            }
        }
    }

    override suspend fun generateOneShot(prompt: String, systemPrompt: String?, temperature: Double?): String {
        return kotlinx.coroutines.withTimeoutOrNull(8000L) {
            sessionMutex.withLock {
                disposePendingConversationLocked()
                // Guard: wait briefly if a streaming inference is in flight
                var retries = 0
                while (isBusy.get() && retries < 15) {
                    kotlinx.coroutines.delay(200)
                    retries++
                }
                if (isBusy.getAndSet(true)) {
                    return@withLock "Error: Engine busy with active stream"
                }

                try {
                    val eng = engine ?: return@withLock "Error: Engine not initialized"

                    // LiteRT-LM C++ JNI restriction: ONLY ONE session/conversation can exist at a time on Engine!
                    // Close active conversation before creating temporary one-shot session to prevent FAILED_PRECONDITION
                    try {
                        conversation?.close()
                    } catch (e: Exception) {
                        Timber.w(e, "Error closing active conversation for generateOneShot")
                    }
                    conversation = null

                    val temp = temperature ?: 0.1
                    val config = ConversationConfig(
                        samplerConfig = SamplerConfig(topK = if (temp < 0.3) 1 else 64, topP = if (temp < 0.3) 0.1 else 0.95, temperature = temp),
                        systemInstruction = Contents.of(systemPrompt ?: "You are a concise observer.")
                    )
                    val tempConv = eng.createConversation(config)
                    val oneShotCallbackDone = CompletableDeferred<Unit>()

                    try {
                        val resp = kotlinx.coroutines.withTimeoutOrNull(7000L) {
                            suspendCancellableCoroutine<String> { continuation ->
                                continuation.invokeOnCancellation {
                                    try { tempConv.cancelProcess() } catch (_: Throwable) {}
                                }
                                val responseBuilder = StringBuilder()
                                tempConv.sendMessageAsync(
                                    Contents.of(listOf(Content.Text(prompt))),
                                    object : MessageCallback {
                                        override fun onMessage(message: Message) {
                                            responseBuilder.append(message.toString())
                                        }
                                        override fun onDone() {
                                            val resultText = responseBuilder.toString()
                                            oneShotCallbackDone.complete(Unit)
                                            if (continuation.isActive) continuation.resume(resultText)
                                        }
                                        override fun onError(throwable: Throwable) {
                                            oneShotCallbackDone.complete(Unit)
                                            if (continuation.isActive) continuation.resumeWithException(throwable)
                                        }
                                    }
                                )
                            }
                        }
                        if (resp == null) {
                            try { tempConv.cancelProcess() } catch (_: Throwable) {}
                            kotlinx.coroutines.withTimeoutOrNull(1500L) { oneShotCallbackDone.await() }
                        }
                        if (oneShotCallbackDone.isCompleted) {
                            kotlinx.coroutines.delay(15)
                            try { tempConv.close() } catch (_: Throwable) {}
                        } else {
                            pendingCloseConversation = tempConv
                        }
                        resp ?: "Error: generateOneShot timed out"
                    } catch (e: Exception) {
                        try { tempConv.cancelProcess() } catch (_: Throwable) {}
                        kotlinx.coroutines.withTimeoutOrNull(1500L) { oneShotCallbackDone.await() }
                        if (oneShotCallbackDone.isCompleted) {
                            kotlinx.coroutines.delay(15)
                            try { tempConv.close() } catch (_: Throwable) {}
                        } else {
                            pendingCloseConversation = tempConv
                        }
                        throw e
                    }
                } finally {
                    // Intentionally leave `conversation = null` on exit: LiteRT-LM allows only one active
                    // Conversation per Engine, and eagerly rebuilding the main system-prompt KV cache after
                    // an idle background one-shot wastes RAM/compute. `streamResponse` lazily recreates it.
                    isBusy.set(false)
                }
            }
        } ?: "Error: generateOneShot timed out"
    }

    private fun truncateRepetition(response: String): String {
        if (response.length < 20) return response

        // 1. Sentence-level deduplication within the same turn (prevents repeating the same sentence 2-3x in one reply)
        val rawSentences = response.split(Regex("""(?<=[.!?])\s+"""))
        if (rawSentences.size >= 2) {
            val kept = mutableListOf<String>()
            val seenNormalized = mutableListOf<String>()
            for (sentence in rawSentences) {
                val norm = sentence.trim().lowercase().replace(Regex("""[^a-z0-9\s]"""), "").replace(Regex("""\s+"""), " ")
                if (norm.length >= 20 && seenNormalized.any { it == norm || it.contains(norm) || norm.contains(it) }) {
                    // Duplicate sentence within the same turn — drop it
                    continue
                }
                kept.add(sentence)
                if (norm.length >= 20) {
                    seenNormalized.add(norm)
                }
            }
            if (kept.size < rawSentences.size) {
                val rejoined = kept.joinToString(" ").trim()
                if (rejoined.isNotBlank()) {
                    return rejoined
                }
            }
        }

        // 2. Token / word / phrase repetition
        val match = findDegenerateLoopMatch(response)
        if (match != null) {
            return response.substring(0, match.range.first).trimEnd()
        }

        return response
    }

    override suspend fun cleanup() {
        if (isBusy.get()) {
            try { conversation?.cancelProcess() } catch (_: Throwable) {}
            var waitTicks = 0
            while (isBusy.get() && waitTicks < 30) {
                kotlinx.coroutines.delay(100)
                waitTicks++
            }
        }
        // Mark busy upfront to prevent new inferences from queueing during teardown
        isBusy.set(true)
        val acquired = kotlinx.coroutines.withTimeoutOrNull(5000) {
            sessionMutex.lock()
            true
        } ?: false

        try {
            if (!acquired) {
                Timber.w("sessionMutex lock timed out during cleanup, proceeding with safe close")
            }
            disposePendingConversationLocked()
            try {
                conversation?.close()
            } catch (e: Exception) {
                Timber.w(e, "Error closing conversation during cleanup")
            }
            try {
                engine?.close()
            } catch (e: Exception) {
                Timber.w(e, "Error closing engine during cleanup")
            }
        } catch (e: Exception) {
            Timber.w(e, "Error during cleanup")
        } finally {
            conversation = null
            engine = null
            if (acquired) sessionMutex.unlock()
            isBusy.set(false)
        }
    }

    private fun Bitmap.toJpegByteArray(): ByteArray {
        val stream = java.io.ByteArrayOutputStream()
        // Rigid 1024 max dimension to prevent MAX_TOKENS OOM during native injection
        val maxDim = 1024
        val scaledBitmap = if (this.width > maxDim || this.height > maxDim) {
            val ratio = Math.min(maxDim.toFloat() / this.width, maxDim.toFloat() / this.height)
            Bitmap.createScaledBitmap(this, (this.width * ratio).toInt(), (this.height * ratio).toInt(), true)
        } else {
            this
        }
        scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 70, stream)
        if (scaledBitmap != this) scaledBitmap.recycle()
        return stream.toByteArray()
    }

    companion object {
        /**
         * Detects runaway degenerative token/phrase loops:
         * - Single letter repeated 8+ times (e.g. "aaaaaaaa")
         * - Contraction/pronoun stutters repeated 4+ times (e.g. "I'm's I's I'm I'm")
         * - Short units (2-3 chars) repeated 6+ times (e.g. "a,a,a,a,a,a")
         * - Medium phrases (4-9 chars) repeated 3+ times (e.g. "keep keep keep ")
         * - Long phrases (10-60 chars) repeated 2+ times back-to-back
         */
        fun findDegenerateLoopMatch(text: String): MatchResult? {
            if (text.length < 8) return null

            // 1. Single-letter runaway loop (must be a letter, 8+ consecutive repeats)
            val singleLetterMatch = Regex("""([a-zA-Z])\1{7,}""").find(text)
            if (singleLetterMatch != null) return singleLetterMatch

            // 2. Contraction / pronoun stutter loop (e.g. "I'm's I's I'm'm", "It's's it's's")
            val stutterMatch = Regex("""(?i)(?:\b(?:i'm|i's|it's)(?:'[ms])*\s+){3,}""").find(text)
            if (stutterMatch != null) return stutterMatch

            // 3. Long phrases (12..60 chars) repeated 2+ times contiguously (or 10..40 repeated 3+ times)
            val longPattern = Regex("""(.{14,60}?)\1{1,}""")
            for (m in longPattern.findAll(text)) {
                val unit = m.groupValues[1]
                if (unit.count { it.isLetter() } >= 8) {
                    return m
                }
            }

            // 4. Medium phrases / words (4..13 chars) repeated 3+ times (e.g. "keep keep keep")
            val mediumPattern = Regex("""(.{4,13}?)\1{2,}""")
            for (m in mediumPattern.findAll(text)) {
                val unit = m.groupValues[1]
                if (unit.any { it.isLetter() }) {
                    return m
                }
            }

            // 5. Short units (2..3 chars) repeated 5+ times (e.g. "'s's's's's")
            val shortPattern = Regex("""(.{2,3}?)\1{4,}""")
            for (m in shortPattern.findAll(text)) {
                val unit = m.groupValues[1]
                if (unit.any { it.isLetter() }) {
                    return m
                }
            }

            return null
        }
    }
}

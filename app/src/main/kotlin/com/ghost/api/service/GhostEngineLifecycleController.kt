package com.ghost.api.service

import android.content.Context
import android.os.Environment
import com.ghost.api.Constants
import com.ghost.api.GemmaEngine
import com.ghost.api.GemmaService
import com.ghost.api.LlmBackend
import com.ghost.api.ModelDownloader
import com.ghost.api.agent.AgentPlatformCallbacks
import com.ghost.api.agent.GhostAgent
import com.ghost.api.agent.GhostMcpTool
import com.ghost.api.hardware.SensorFusionManager
import com.ghost.api.logic.ContextManager
import com.ghost.api.logic.LocalDocumentRag
import com.ghost.api.mcp.MCPServer
import com.ghost.api.skills.SkillManager
import com.ghost.api.ui.GhostHudDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Extracted from `GemmaService.kt`:
 * Owns model discovery, hardware tier enforcement, crash-watchdog fallback,
 * `LlmBackend` lifecycle (init / unload / hot-reload / resume), and `GhostAgent` wiring.
 *
 * Future alternative engines (e.g. `LlamaCppBackend`) plug into [createBackend].
 */
class GhostEngineLifecycleController(
    private val context: Context,
    private val serviceScope: CoroutineScope,
    private val ioScope: CoroutineScope,
    private val engineRef: AtomicReference<LlmBackend?>,
    private val engineMutex: Mutex,
    private val isSystemReady: MutableStateFlow<Boolean>,
    private val isSuspendedDueToRam: AtomicBoolean,
    private val modelDownloaderProvider: () -> ModelDownloader,
    private val uiCallbackProvider: () -> GemmaService.UiCallback?,
    private val mcpServerProvider: () -> MCPServer,
    private val skillManagerProvider: () -> SkillManager,
    private val sensorFusionManagerProvider: () -> SensorFusionManager,
    private val contextManagerProvider: () -> ContextManager,
    private val agentCallbacks: AgentPlatformCallbacks,
    private val ghostAgentProvider: () -> GhostAgent?,
    private val onGhostAgentReplaced: (GhostAgent) -> Unit,
    private val onCancelInFlightJob: () -> Unit,
    private val onClearInferenceState: () -> Unit,
    private val onCancelThinking: () -> Unit,
    private val onUpdateNotification: (String) -> Unit,
    private val onReportStatus: (String) -> Unit
) {
    fun isGemmaLoaded(): Boolean = engineRef.get()?.let {
        try { it.activeBackend != null } catch (_: Exception) { false }
    } ?: false

    fun isAgentReady(): Boolean {
        val agent = ghostAgentProvider()
        return isGemmaLoaded() && agent != null && agent.isReady
    }

    /**
     * Single backend factory seam. Today returns [GemmaEngine] (LiteRT-LM);
     * future GGUF / llama.cpp engines will branch here by file extension / preference.
     */
    private fun createBackend(): GemmaEngine = GemmaEngine(context.applicationContext)

    suspend fun initialize(allowDownload: Boolean = true) {
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)

        // 1. EARLY CHECK: If user set backend to OFF, enter standalone mode immediately. Never search or download.
        val userBackend = prefs.getString(Constants.PREF_USER_BACKEND, "AUTO")
        if (userBackend == "OFF") {
            Timber.i("🛑 User selected backend: OFF. Entering standalone mode (RAM freed).")
            unloadEngine()
            isSystemReady.value = true
            isSuspendedDueToRam.set(false)
            prefs.edit().putBoolean("is_initializing", false).apply()
            onUpdateNotification("GHOST Online (Engine OFF)")
            onReportStatus("Standby: Engine OFF")
            return
        }

        // WATCHDOG: Detect previous crash
        // NOTE: Counter is already incremented in onCreate(). Do NOT double-increment here.
        val crashCount = prefs.getInt("init_crash_count", 0)
        val hardwareTier = Constants.resolveHardwareModelTier(context)
        var selectedModel = prefs.getString(Constants.PREF_SELECTED_MODEL, hardwareTier) ?: hardwareTier
        if (hardwareTier == "ECHO" && !selectedModel.equals("ECHO", ignoreCase = true)) {
            Timber.w("🛡️ Hardware constraint: Enforcing ECHO spinal-cord tier on <=4GB device")
            selectedModel = "ECHO"
            prefs.edit()
                .putString(Constants.PREF_SELECTED_MODEL, "ECHO")
                .remove(Constants.PREF_LAST_KNOWN_MODEL_PATH)
                .apply()
        } else if (hardwareTier == "E2B" && selectedModel.equals("E4B", ignoreCase = true)) {
            Timber.w("🛡️ Hardware constraint: Enforcing E2B model tier in initialize()")
            selectedModel = "E2B"
            prefs.edit()
                .putString(Constants.PREF_SELECTED_MODEL, "E2B")
                .remove(Constants.PREF_LAST_KNOWN_MODEL_PATH)
                .apply()
        }

        if (selectedModel.equals("ECHO", ignoreCase = true)) {
            Timber.i("⚡ Echo Mode active (Spinal Cord) — skipping generative cortex load.")
            unloadEngine()
            isSystemReady.value = true
            isSuspendedDueToRam.set(false)
            prefs.edit().putBoolean("is_initializing", false).apply()
            onUpdateNotification("GHOST Online (Echo Mode)")
            onReportStatus("Echo Mode: Spinal Cord")
            return
        }

        val protectedModelsDir = context.getExternalFilesDir("models")
            ?: context.getExternalFilesDir(null)?.let { File(it, "models") }
            ?: File(context.filesDir, "models")
        protectedModelsDir.mkdirs()

        val appFilesDir = context.getExternalFilesDir(null)

        // Storage readiness check: wait up to 2.5s if external storage is still mounting
        var mountWait = 0
        while (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED && mountWait < 5) {
            mountWait++
            delay(500)
        }

        val searchDirs = listOfNotNull(
            protectedModelsDir,
            appFilesDir,
            File("/storage/emulated/0/Android/data/${context.packageName}/files/models"),
            File("/sdcard/Android/data/${context.packageName}/files/models"),
            File(context.filesDir, "models"),
            context.filesDir
        ).distinct()

        if (prefs.getBoolean("is_initializing", false)) {
            Timber.e("🚨 WATCHDOG: Previous native initialization crashed! (Count: $crashCount, Model: $selectedModel)")

            val hasLocalE2B = searchDirs.any { dir ->
                if (!dir.exists() || !dir.isDirectory) return@any false
                val directE2b = File(dir, Constants.MODEL_NAME_E2B)
                (directE2b.exists() && directE2b.length() > 200 * 1024 * 1024L) ||
                    dir.listFiles { f -> f.name.contains("e2b", ignoreCase = true) && f.length() > 200 * 1024 * 1024L }?.isNotEmpty() == true
            }

            if (selectedModel.equals("E4B", ignoreCase = true) && crashCount >= 2) {
                if (hasLocalE2B) {
                    Timber.w("🛡️ WATCHDOG: Falling back to local E2B (Compact) weights.")
                    prefs.edit()
                        .putString(Constants.PREF_SELECTED_MODEL, "E2B")
                        .putBoolean("force_cpu", false)
                        .putInt("init_crash_count", 0)
                        .apply()
                    onUpdateNotification("Memory Safety: Switched to E2B (Compact)")
                } else {
                    Timber.w("🛡️ WATCHDOG: E4B crashed during init, but no local E2B file exists. Forcing CPU to avoid unwanted redownload.")
                    prefs.edit().putBoolean("force_cpu", true).apply()
                    onUpdateNotification("Safe Mode: Forcing CPU")
                }
            } else if (crashCount >= 4) {
                prefs.edit().putBoolean("force_cpu", true).apply()
                onUpdateNotification("Safe Mode: Forcing CPU")
            }
            prefs.edit().putBoolean("is_initializing", false).apply()
        }

        // PRE-INIT CLEANUP: Kill old engine to prevent memory leaks (95% RAM fix)
        unloadEngine()

        try {
            onUpdateNotification("Finding model...")

            val activeModel = selectedModel
            val targetVariant = activeModel.lowercase()

            val candidateFile = discoverLocalModel(
                prefs = prefs,
                searchDirs = searchDirs,
                protectedModelsDir = protectedModelsDir,
                hardwareTier = hardwareTier,
                activeModel = activeModel,
                targetVariant = targetVariant
            )

            // IN-PLACE RETENTION: Never move or delete the user's model file!
            val modelFile: File? = candidateFile

            if (modelFile != null) {
                prefs.edit().putString(Constants.PREF_LAST_KNOWN_MODEL_PATH, modelFile.absolutePath).apply()
                uiCallbackProvider()?.onDownloadProgress(null)
                val variant = when {
                    modelFile.name.contains("E4B", ignoreCase = true) -> "E4B (Frontier)"
                    modelFile.name.contains("E2B", ignoreCase = true) -> "E2B (Compact)"
                    else -> "unknown variant"
                }
                Timber.i("📦 Found model: ${modelFile.name} ($variant) in ${modelFile.parent}")
            }

            if (modelFile == null) {
                val searchedPaths = searchDirs.mapNotNull { it.absolutePath }
                Timber.w("Model not found! Searched: $searchedPaths")
                if (!allowDownload) {
                    Timber.w("🛡️ SAFETY LOCK: Automatic background model download prohibited. Halting initialization safely.")
                    onUpdateNotification("✧ GHOST: Model weights offline")
                    onReportStatus("Standby: Storage Offline")
                    isSystemReady.value = false
                    isSuspendedDueToRam.set(false)
                    prefs.edit().putBoolean("is_initializing", false).apply()
                    return
                }

                startAuthorizedModelDownload(selectedModel)
                return
            }

            // Determine backend: User override > Watchdog > Auto waterfall
            val forcedBackend = if (userBackend != null && userBackend != "AUTO") {
                Timber.i("🎮 User backend override: $userBackend")
                when (userBackend.uppercase()) {
                    "GPU" -> onUpdateNotification("✧ Running GPU systems diagnostic")
                    "CPU" -> onUpdateNotification("✧ Running CPU systems diagnostic")
                    else -> onUpdateNotification("✧ Running $userBackend systems diagnostic")
                }
                userBackend
            } else if (prefs.getInt("init_crash_count", 0) >= 4) {
                Timber.w("🚨 Forcing CPU backend due to repeated crashes (threshold 4)")
                onUpdateNotification("✧ Running CPU systems diagnostic")
                "CPU"
            } else if (prefs.getBoolean("force_cpu", false)) {
                onUpdateNotification("✧ Running CPU systems diagnostic")
                "CPU"
            } else {
                onUpdateNotification("✧ Running Full systems Diagnostic")
                null
            }

            // Determine Tools (ADK Dynamic MCP Toolset: ~80 tokens instead of ~3,800 tokens)
            val ghostMcpTool = GhostMcpTool(
                context = context.applicationContext,
                mcpServer = mcpServerProvider(),
                skillManager = skillManagerProvider()
            )
            val adkTools = listOf(ghostMcpTool)

            // Engine Creation (Locked to prevent double allocation)
            val newEngine = engineMutex.withLock {
                // CRITICAL: Cleanup old engine BEFORE creating new one to free RAM
                engineRef.getAndSet(null)?.cleanup()

                // Hardening: Defragment memory before heavy engine allocation
                System.gc()
                Runtime.getRuntime().gc()

                val engineInstance = createBackend()
                prefs.edit().putBoolean("is_initializing", true).apply()
                val error = try {
                    engineInstance.initialize(
                        modelFile.absolutePath,
                        "",
                        toolSets = adkTools,
                        forcedBackend = forcedBackend
                    )
                } finally {
                    prefs.edit().putBoolean("is_initializing", false).apply()
                }

                // Hardening: Final defrag after initialization
                System.gc()

                if (error != null) {
                    engineInstance.cleanup()
                    if (forcedBackend != "CPU") {
                        Timber.w("⚠️ Primary engine init error ($error). Automatically falling back to CPU backend to ensure GHOST stays alive!")
                        onUpdateNotification("Memory Pressure: Recovering on CPU...")
                        System.gc()
                        Runtime.getRuntime().gc()

                        val cpuEngine = createBackend()
                        val cpuError = try {
                            cpuEngine.initialize(
                                modelFile.absolutePath,
                                "",
                                toolSets = adkTools,
                                forcedBackend = "CPU"
                            )
                        } catch (t: Throwable) {
                            t.message
                        }
                        if (cpuError == null) {
                            Timber.i("✅ Cleanly recovered on CPU backend!")
                            cpuEngine
                        } else {
                            cpuEngine.cleanup()
                            isSystemReady.value = false
                            Timber.e("CPU fallback also failed: $cpuError")
                            onUpdateNotification("Load Error: ${cpuError.take(80)}")
                            return@initialize
                        }
                    } else {
                        isSystemReady.value = false
                        Timber.e("Model load failed on CPU: $error")
                        onUpdateNotification("Load Error: ${error.take(80)}")
                        return@initialize
                    }
                } else {
                    engineInstance
                }
            }

            engineRef.set(newEngine)

            if (forcedBackend == null) {
                onUpdateNotification("✧ All stations are now enabled")
            }

            // Init Cognitive Layer (now that engine is ready)
            onReportStatus("Init: GhostAgent...")
            ghostAgentProvider()?.let { oldAgent ->
                try {
                    oldAgent.shutdown()
                } catch (e: Exception) {
                    Timber.w(e, "Failed to shutdown old GhostAgent")
                }
            }
            val newAgent = GhostAgent(
                context = context.applicationContext,
                llmEngine = newEngine,
                sensorManager = sensorFusionManagerProvider(),
                contextManager = contextManagerProvider(),
                skillManager = skillManagerProvider(),
                checkpointDir = context.getExternalFilesDir(null) ?: context.filesDir,
                mcpTool = ghostMcpTool,
                callbacks = agentCallbacks
            )
            onGhostAgentReplaced(newAgent)

            newAgent.initialize()
            Timber.i("GhostAgent ready")

            // Success: Clear watchdog
            prefs.edit()
                .putBoolean("is_initializing", false)
                .putBoolean("force_cpu", false)
                .putInt("init_crash_count", 0)
                .apply()

            isSuspendedDueToRam.set(false)
            isSystemReady.value = true
            onReportStatus("Running on ${newEngine.activeBackend} Backend")
            onUpdateNotification("✧ Machine Status: Fully operational")
        } catch (e: Exception) {
            isSystemReady.value = false
            Timber.e(e)
            onUpdateNotification("Crash: ${e.message}")
        }
    }

    private suspend fun discoverLocalModel(
        prefs: android.content.SharedPreferences,
        searchDirs: List<File>,
        protectedModelsDir: File,
        hardwareTier: String,
        activeModel: String,
        targetVariant: String
    ): File? {
        // 0. Check cached model path from SharedPreferences first (fast-path bypasses directory listing)
        val cachedPath = prefs.getString(Constants.PREF_LAST_KNOWN_MODEL_PATH, null)
        var candidateFile: File? = if (!cachedPath.isNullOrBlank()) {
            val cached = File(cachedPath)
            if (cached.exists() && cached.length() > 200 * 1024 * 1024L) {
                if (hardwareTier == "E2B" && cached.name.contains("e4b", ignoreCase = true)) {
                    Timber.w("⚠️ Ignoring cached E4B path on E2B hardware tier: ${cached.absolutePath}")
                    null
                } else {
                    Timber.i("📦 Fast-path: Found cached model at ${cached.absolutePath} (${cached.length()} bytes)")
                    cached
                }
            } else null
        } else null

        // 1. Check direct file candidates in search dirs before relying on directory listing (case-insensitive)
        if (candidateFile == null) {
            val candidateNames = if (hardwareTier == "E2B" || targetVariant.contains("e2b")) {
                listOf(Constants.MODEL_NAME_E2B)
            } else {
                listOf(Constants.MODEL_NAME_E4B, Constants.MODEL_NAME_E2B)
            }
            for (name in candidateNames) {
                for (dir in searchDirs) {
                    if (!dir.exists() || !dir.isDirectory) continue
                    val directFile = File(dir, name)
                    if (directFile.exists() && directFile.length() > 200 * 1024 * 1024L) {
                        candidateFile = directFile
                        Timber.i("📦 Direct candidate match: ${directFile.absolutePath} (${directFile.length()} bytes)")
                        break
                    }
                    val ciFile = dir.listFiles { f ->
                        f.name.equals(name, ignoreCase = true) && f.length() > 200 * 1024 * 1024L
                    }?.firstOrNull()
                    if (ciFile != null) {
                        candidateFile = ciFile
                        Timber.i("📦 Case-insensitive candidate match: ${ciFile.absolutePath} (${ciFile.length()} bytes)")
                        break
                    }
                }
                if (candidateFile != null) break
            }
        }

        // 2. Directory listing scan if direct checks missed
        if (candidateFile == null) {
            candidateFile = searchDirs.filter { it.exists() && it.isDirectory }.flatMap { dir ->
                dir.listFiles { file ->
                    val name = file.name
                    val isCandidate = (name.endsWith(".litertlm", ignoreCase = true) ||
                        name.endsWith(".gguf", ignoreCase = true) ||
                        name.endsWith(".nexa", ignoreCase = true)) &&
                        file.length() > 200 * 1024 * 1024L

                    if (!isCandidate) false
                    else if (hardwareTier == "E2B" && name.contains("e4b", ignoreCase = true)) false
                    else true
                }?.toList() ?: emptyList()
            }.filter { file ->
                file.name.contains(targetVariant, ignoreCase = true)
            }.sortedByDescending { file ->
                val name = file.name.lowercase()
                var score = 0
                if (file.parentFile?.canonicalPath == protectedModelsDir.canonicalPath) score += 100
                if (name.endsWith(".litertlm")) score += 50
                score
            }.firstOrNull()
        }

        // FALLBACK SAFETY: If requested variant is missing on disk, adopt ANY valid local model before downloading
        if (candidateFile == null) {
            val fallbackModel = ModelDownloader.findAnyLocalModel(context, targetVariant = if (hardwareTier == "E2B") "E2B" else null)
            if (fallbackModel != null) {
                val detectedVariant = if (fallbackModel.name.contains("e4b", ignoreCase = true)) "E4B" else "E2B"
                if (hardwareTier == "E2B" && detectedVariant == "E4B") {
                    Timber.w("🛡️ Hardware constraint: Ignoring existing E4B file ${fallbackModel.name} on E2B hardware tier.")
                } else {
                    Timber.w("Targeted model $activeModel not found on disk, but found existing ${fallbackModel.name}. Adopting $detectedVariant to prevent redundant download.")
                    prefs.edit().putString(Constants.PREF_SELECTED_MODEL, detectedVariant).apply()
                    candidateFile = fallbackModel
                }
            }
        }

        // Storage Delay Guard: Retry up to 5 times with backoff in case storage volume was busy or mounting
        var retryCount = 0
        while (candidateFile == null && retryCount < 5) {
            retryCount++
            delay(retryCount * 500L)
            val fallback = ModelDownloader.findAnyLocalModel(context, targetVariant = if (hardwareTier == "E2B") "E2B" else null)
            if (fallback != null) {
                val detectedVariant = if (fallback.name.contains("e4b", ignoreCase = true)) "E4B" else "E2B"
                if (!(hardwareTier == "E2B" && detectedVariant == "E4B")) {
                    candidateFile = fallback
                    Timber.i("📦 Storage Delay Guard recovered model on attempt $retryCount: ${candidateFile.name}")
                    break
                }
            }
        }

        return candidateFile
    }

    private fun startAuthorizedModelDownload(selectedModel: String) {
        Timber.e("Initiating authorized model download...")
        val hfRepo = if (selectedModel.equals("E2B", ignoreCase = true)) Constants.MODEL_REPO_E2B else Constants.MODEL_REPO_E4B
        val hfFileName = if (selectedModel.equals("E2B", ignoreCase = true)) Constants.MODEL_NAME_E2B else Constants.MODEL_NAME_E4B
        onUpdateNotification("Downloading $selectedModel model...")

        val downloader = modelDownloaderProvider()
        downloader.startDownload(hfRepo, hfFileName)

        ioScope.launch {
            try {
                downloader.downloadStatus.collect { state ->
                    when (state) {
                        is ModelDownloader.DownloadState.Downloading -> {
                            val mbDone = state.bytesDownloaded / 1024 / 1024
                            val mbTotal = state.totalBytes / 1024 / 1024
                            val text = "Downloading Weights: ${state.progressPercent}% (${mbDone}MB / ${mbTotal}MB)"
                            onUpdateNotification(text)
                            uiCallbackProvider()?.onDownloadProgress(text)
                        }
                        is ModelDownloader.DownloadState.Success -> {
                            onUpdateNotification("Download complete! Initializing...")
                            uiCallbackProvider()?.onDownloadProgress(null)
                            initialize(allowDownload = false)
                            throw CancellationException("Done")
                        }
                        is ModelDownloader.DownloadState.Error -> {
                            onUpdateNotification("Download failed: ${state.message}")
                            uiCallbackProvider()?.onDownloadProgress("Download Error: ${state.message}")
                            throw CancellationException("Error")
                        }
                        else -> {}
                    }
                }
            } catch (_: CancellationException) {
                // Expected to exit flow collection
            }
        }
    }

    fun reloadWithBackend(backend: String) {
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(Constants.PREF_USER_BACKEND, backend)
            .putBoolean("force_cpu", false)
            .putBoolean("is_initializing", false)
            .putInt("init_crash_count", 0)
            .apply()

        serviceScope.launch {
            try {
                onCancelInFlightJob()
            } catch (e: Exception) {
                Timber.w(e, "Error cancelling in-flight job on backend reload")
            }
            onCancelThinking()
            onClearInferenceState()

            if (backend == "OFF") {
                unloadEngine()
                isSystemReady.value = true
                onUpdateNotification("GHOST Online (Engine OFF)")
                onReportStatus("Standby: Engine OFF")
                withContext(Dispatchers.Main) {
                    GhostHudDispatcher.show(context, "Inference Engine OFF (RAM freed) 🍃")
                }
            } else {
                onUpdateNotification("Switching to $backend...")
                initialize()
                val ready = isAgentReady()
                isSystemReady.value = ready
                withContext(Dispatchers.Main) {
                    val msg = if (ready) "Engine online on $backend 🚀" else "Engine failed to initialize on $backend ⚠️"
                    GhostHudDispatcher.show(context, msg)
                }
            }
        }
    }

    fun reloadWithModel(modelCore: String) {
        val hardwareTier = Constants.resolveHardwareModelTier(context)
        val targetCore = when {
            modelCore.equals("ECHO", ignoreCase = true) -> "ECHO"
            hardwareTier == "ECHO" -> {
                Timber.w("🛡️ Hardware constraint: Denying switch to $modelCore on 4GB ECHO tier.")
                "ECHO"
            }
            hardwareTier == "E2B" && modelCore.equals("E4B", ignoreCase = true) -> {
                Timber.w("🛡️ Hardware constraint: Denying switch to $modelCore on E2B tier.")
                "E2B"
            }
            else -> modelCore
        }
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(Constants.PREF_SELECTED_MODEL, targetCore)
            .remove(Constants.PREF_LAST_KNOWN_MODEL_PATH)
            .putBoolean("force_cpu", false)
            .putBoolean("is_initializing", false)
            .putInt("init_crash_count", 0)
            .apply()

        serviceScope.launch {
            onCancelThinking()
            onClearInferenceState()
            if (targetCore == "ECHO") {
                unloadEngine()
                isSystemReady.value = true
                isSuspendedDueToRam.set(false)
                onUpdateNotification("GHOST Online (Echo Mode)")
                onReportStatus("Echo Mode: Spinal Cord")
                withContext(Dispatchers.Main) {
                    GhostHudDispatcher.show(context, "Echo Mode active (Spinal Cord) ⚡")
                }
                return@launch
            }
            onUpdateNotification("Loading Gemma $targetCore...")
            initialize(allowDownload = true)
            val ready = isAgentReady()
            isSystemReady.value = ready
            withContext(Dispatchers.Main) {
                val msg = if (ready) {
                    "Active model core: $targetCore 🧠"
                } else if (modelDownloaderProvider().downloadStatus.value is ModelDownloader.DownloadState.Downloading) {
                    "Downloading $targetCore weights... 📥"
                } else {
                    "Model $targetCore weights offline ⚠️"
                }
                GhostHudDispatcher.show(context, msg)
            }
        }
    }

    fun triggerModelDownload(modelCore: String? = null) {
        serviceScope.launch {
            if (modelDownloaderProvider().downloadStatus.value is ModelDownloader.DownloadState.Downloading) {
                Timber.w("Model download already in progress")
                return@launch
            }
            val hardwareTier = Constants.resolveHardwareModelTier(context)
            val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
            var targetCore = modelCore ?: prefs.getString(Constants.PREF_SELECTED_MODEL, hardwareTier) ?: hardwareTier
            if (hardwareTier == "E2B") {
                targetCore = "E2B"
            }
            prefs.edit()
                .putString(Constants.PREF_SELECTED_MODEL, targetCore)
                .remove(Constants.PREF_LAST_KNOWN_MODEL_PATH)
                .apply()
            Timber.i("Manual model download initiated for: $targetCore (Hardware Tier: $hardwareTier)")
            initialize(allowDownload = true)
        }
    }

    suspend fun ensureEngineReady(): Boolean {
        if (isAgentReady()) {
            isSuspendedDueToRam.set(false)
            return true
        }
        Timber.i("Engine not loaded or agent not ready. Waking up engine weights...")
        onUpdateNotification("Waking up Gemma...")
        initialize()
        val ready = isAgentReady()
        if (ready) {
            isSuspendedDueToRam.set(false)
        }
        return ready
    }

    fun resumeEngineIfNeeded() {
        val userBackend = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(Constants.PREF_USER_BACKEND, "AUTO")
        if (userBackend == "OFF") return
        if (isSuspendedDueToRam.get() || !isGemmaLoaded()) {
            Timber.i("Resuming engine from suspension / inactive state...")
            serviceScope.launch {
                ensureEngineReady()
            }
        }
    }

    suspend fun unloadEngine() {
        engineMutex.withLock {
            ghostAgentProvider()?.let { agent ->
                try {
                    agent.shutdown()
                } catch (e: Exception) {
                    Timber.w(e, "Failed to shutdown GhostAgent on engine unload")
                }
            }
            val oldEngine = engineRef.getAndSet(null)
            oldEngine?.cleanup()
            LocalDocumentRag.clearCache()
            System.gc()
        }
    }
}

package com.ghost.api.service

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.ghost.api.Constants
import com.ghost.api.GemmaAccessibilityService
import com.ghost.api.GemmaService
import com.ghost.api.SharedMediaHolder
import com.ghost.api.agent.GhostAgent
import com.ghost.api.logic.InputSource
import com.ghost.api.services.TTSManager
import com.ghost.api.ui.GemmaNotificationManager
import com.ghost.api.ui.GhostHudDispatcher
import com.ghost.api.ui.OverlayManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Extracted from `GemmaService.kt`:
 * Routes incoming service start intents (`onStartCommand`) and handles multi-tier
 * external URL launches (`openUrl`).
 */
class GhostServiceIntentRouter(
    private val context: Context,
    private val serviceScope: CoroutineScope,
    private val ioScope: CoroutineScope,
    private val isSystemReady: StateFlow<Boolean>,
    private val uiCallbackProvider: () -> GemmaService.UiCallback?,
    private val ttsManagerProvider: () -> TTSManager?,
    private val ghostAgentProvider: () -> GhostAgent?,
    private val overlayManagerProvider: () -> OverlayManager?,
    private val ensureOverlayManager: () -> OverlayManager?,
    private val responseNotificationManagerProvider: () -> GemmaNotificationManager?,
    private val decodeAndDownsample: (String, Int) -> Bitmap?,
    private val onInitializeEngine: suspend (allowDownload: Boolean) -> Unit,
    private val onUpdateNotification: (String) -> Unit,
    private val onProcessQuery: suspend (
        userPrompt: String,
        sessionId: String?,
        fromUi: Boolean,
        inputSource: InputSource
    ) -> String?
) {
    fun handleStartCommand(intent: Intent?) {
        when (intent?.action) {
            Constants.ACTION_RECOVER_MODEL, "com.ghost.api.ACTION_DOWNLOAD_MODEL" -> {
                Timber.i("Manual model download / recovery requested by operator")
                serviceScope.launch {
                    onInitializeEngine(true)
                }
            }

            Constants.ACTION_QUERY -> {
                val query = intent.getStringExtra(Constants.EXTRA_QUERY)
                if (!query.isNullOrEmpty()) {
                    ioScope.launch {
                        if (!isSystemReady.value) {
                            Timber.w("Query received while initializing, waiting...")
                            isSystemReady.first { it }
                        }
                        onProcessQuery(query, null, false, InputSource.USER_TYPED)
                    }
                }
            }

            "com.ghost.api.ACTION_REMOTE_REPLY" -> {
                val replyText = intent.getStringExtra("text")?.trim()
                if (!replyText.isNullOrBlank()) {
                    Timber.i("GemmaService: Processing Smartwatch/Notification direct reply: '${replyText.take(60)}'")
                    ioScope.launch {
                        onProcessQuery(replyText, null, false, InputSource.USER_VOICE)
                    }
                }
            }

            "com.ghost.api.ACTION_TTS_SPEAK" -> {
                val text = intent.getStringExtra("text")
                val tts = ttsManagerProvider()
                if (!text.isNullOrEmpty() && tts != null) {
                    Timber.i("TTS replay: ${text.take(30)}...")
                    tts.speak(text)
                }
            }

            "com.ghost.api.ACTION_CRON_PROMPT" -> {
                val prompt = intent.getStringExtra("prompt")
                if (!prompt.isNullOrEmpty()) {
                    Timber.i("Cron prompt triggered: ${prompt.take(30)}...")
                    ioScope.launch {
                        onProcessQuery(prompt, null, false, InputSource.USER_TYPED)
                    }
                }
            }

            "com.ghost.api.ACTION_SHOW_OVERLAY" -> {
                Timber.i("Received ACTION_SHOW_OVERLAY")
                val overlay = overlayManagerProvider() ?: ensureOverlayManager()
                if (overlay != null) {
                    Handler(Looper.getMainLooper()).post {
                        try {
                            overlay.toggle { query ->
                                ioScope.launch {
                                    val sessionId = UUID.randomUUID().toString()
                                    onProcessQuery(query, sessionId, true, InputSource.OVERLAY)
                                }
                            }
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to toggle overlay")
                            GhostHudDispatcher.show(context, "Overlay Error: ${e.message}")
                        }
                    }
                } else {
                    Timber.e("OverlayManager still not initialized after force init")
                    GhostHudDispatcher.show(context, "System still initializing... try again.")
                }
            }

            "com.ghost.api.ACTION_SHARE_MEDIA" -> {
                val imagePath = intent.getStringExtra("image_path")
                    ?: SharedMediaHolder.pendingImagePath
                val sharedQuery = intent.getStringExtra("query")
                    ?: SharedMediaHolder.pendingQuery
                SharedMediaHolder.clear()

                if (!imagePath.isNullOrEmpty()) {
                    val bitmap = decodeAndDownsample(imagePath, 1024)
                    val agent = ghostAgentProvider()
                    if (bitmap != null && agent != null) {
                        agent.offerImage(bitmap, imagePath)
                        onUpdateNotification("Image ready ✨ ask me about it!")

                        if (!sharedQuery.isNullOrEmpty()) {
                            ioScope.launch {
                                onProcessQuery(sharedQuery, null, false, InputSource.USER_TYPED)
                            }
                        } else {
                            uiCallbackProvider()?.onMessageAdded(
                                "[Shared Image]",
                                isUser = true,
                                image = bitmap,
                                imageUri = imagePath
                            )
                        }
                    } else if (bitmap == null) {
                        Timber.e("Failed to decode shared image: $imagePath")
                    } else {
                        Timber.w("Agent not ready ✨ image dropped")
                    }
                } else {
                    Timber.w("No image path in intent or SharedMediaHolder")
                }
            }

            "com.ghost.api.ACTION_REQUEST_SCREENSHOT" -> {
                Timber.i("Received screenshot request from Agent")
                val accessService = GemmaAccessibilityService.instance
                if (accessService != null) {
                    accessService.captureScreen { bitmap ->
                        val agent = ghostAgentProvider()
                        if (bitmap != null && agent != null) {
                            val persistentPath = try {
                                val dir = File(context.filesDir, "chat_images").apply { mkdirs() }
                                val file = File(dir, "screen_${System.currentTimeMillis()}.jpg")
                                FileOutputStream(file).use { out ->
                                    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                                }
                                file.absolutePath
                            } catch (_: Exception) {
                                null
                            }
                            agent.offerImage(bitmap, persistentPath)
                            Timber.i("Agent screenshot captured and queued (path=$persistentPath)")
                        } else {
                            Timber.e("Agent screenshot failed (null bitmap)")
                        }
                    }
                } else {
                    Timber.w("Accessibility Service not connected. Cannot take screenshot.")
                }
            }
        }
    }

    fun openUrl(url: String): Boolean {
        val targetUrl = if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            "https://$url"
        } else {
            url
        }
        val uri = try {
            Uri.parse(targetUrl)
        } catch (e: Exception) {
            Timber.e(e, "GemmaService: Failed to parse URL $targetUrl")
            return false
        }

        // Tier 1: Dispatch through active foreground Activity if resumed
        val uiHandled = uiCallbackProvider()?.onOpenUrl(targetUrl) ?: false
        if (uiHandled) {
            Timber.i("GemmaService: URL opened via foreground Activity: $targetUrl")
            return true
        }

        // Tier 2: PendingIntent with Android 14+ Background Activity Launch (BAL) bypass
        var pendingIntentSucceeded = false
        try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                (System.currentTimeMillis() % 10000).toInt(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                options.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                )
            }
            if (Build.VERSION.SDK_INT >= 35) {
                try {
                    val m = ActivityOptions::class.java.getMethod(
                        "setPendingIntentCreatorBackgroundActivityStartMode",
                        Int::class.javaPrimitiveType
                    )
                    m.invoke(options, ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                } catch (_: Throwable) {}
            }
            pendingIntent.send(context, 0, null, null, null, null, options.toBundle())
            Timber.i("GemmaService: URL dispatched via PendingIntent BAL bypass: $targetUrl")
            pendingIntentSucceeded = true
        } catch (e: Exception) {
            Timber.w(e, "GemmaService: PendingIntent BAL bypass failed for $targetUrl")
        }

        // Tier 3: Privileged Accessibility Service context
        var accessibilitySucceeded = false
        val accessService = GemmaAccessibilityService.instance
        if (accessService != null) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                accessService.startActivity(intent)
                Timber.i("GemmaService: URL launched via AccessibilityService: $targetUrl")
                accessibilitySucceeded = true
            } catch (e: Exception) {
                Timber.w(e, "GemmaService: AccessibilityService launch failed for $targetUrl")
            }
        }

        // Tier 4: Direct Service context launch
        var serviceSucceeded = false
        try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            Timber.i("GemmaService: URL launched via Service context: $targetUrl")
            serviceSucceeded = true
        } catch (e: Exception) {
            Timber.w(e, "GemmaService: Direct startActivity failed for $targetUrl")
        }

        // Tier 5: Always post interactive heads-up notification so user has guaranteed instant 1-tap fallback
        responseNotificationManagerProvider()?.showUrlNotification(targetUrl)

        return pendingIntentSucceeded || accessibilitySucceeded || serviceSucceeded
    }
}

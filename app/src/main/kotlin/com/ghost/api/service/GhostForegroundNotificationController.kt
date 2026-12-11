package com.ghost.api.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import com.ghost.api.Constants
import com.ghost.api.GemmaService
import com.ghost.api.ModelDownloader
import com.ghost.api.hardware.HardwarePropertiesManager
import com.ghost.api.hardware.SensorFusionManager
import com.ghost.api.ui.NotificationActionReceiver
import timber.log.Timber

/**
 * Extracted from `GemmaService.kt` (`DOC-3`):
 * Manages foreground service status notifications, telemetry expansion cards,
 * and animated ASCII/emoji status bar screensavers.
 */
class GhostForegroundNotificationController(
    private val context: Context,
    private val channelId: String = Constants.CHANNEL_ID_SERVICE,
    private val notificationId: Int = Constants.NOTIFICATION_ID_SERVICE
) {
    var currentAnimationFrame: String = "✦✧✧✧✧✧✧✧✧✧✧✧"
        private set

    private var currentScene = 0
    private var currentFrame = 0

    private val animations = listOf(
        // Gem loading
        listOf(
            "✧✧✧✧✧✧✧✧✧✧✧✧",
            "✦✧✧✧✧✧✧✧✧✧✧✧",
            "✦✦✧✧✧✧✧✧✧✧✧✧",
            "✦✦✦✧✧✧✧✧✧✧✧✧",
            "✦✦✦✦✧✧✧✧✧✧✧✧",
            "✦✦✦✦✦✧✧✧✧✧✧✧",
            "✦✦✦✦✦✦✧✧✧✧✧✧",
            "✦✦✦✦✦✦✦✧✧✧✧✧",
            "✦✦✦✦✦✦✦✦✧✧✧✧",
            "✦✦✦✦✦✦✦✦✦✧✧✧",
            "✦✦✦✦✦✦✦✦✦✦✧✧",
            "✦✦✦✦✦✦✦✦✦✦✦✧",
            "✦✦✦✦✦✦✦✦✦✦✦✦"
        ),
        // Space Invaders - Wide Invasion
        listOf(
            " \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5     ",
            "  \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5    ",
            "   \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5   ",
            "    \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5  ",
            "     \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5 ",
            "      \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5",
            "     \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5 ",
            "    \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5  ",
            "   \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5   ",
            "  \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5    ",
            " \uD83C\uDFB6 \uD83D\uDC7E \uD83C\uDFB5     "
        ),
        // Ocean - whale swims across
        listOf(
            "🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊🐋",
            "🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊🐋🌊",
            "🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊🐋🌊🌊",
            "🌊🌊🌊🌊🌊🌊🌊🌊🌊🐋🌊🌊🌊",
            "🌊🌊🌊🌊🌊🌊🌊🌊🐋🌊🌊🌊🌊",
            "🌊🌊🌊🌊🌊🌊🌊🐋🌊🌊🌊🌊🌊",
            "🌊🌊🌊🌊🌊🌊🐋🌊🌊🌊🌊🌊🌊",
            "🌊🌊🌊🌊🌊🐋🌊🌊🌊🌊🌊🌊🌊",
            "🌊🌊🌊🌊🐋🌊🌊🌊🌊🌊🌊🌊🌊",
            "🌊🌊🌊🐋🌊🌊🌊🌊🌊🌊🌊🌊🌊",
            "🌊🌊🐋🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊",
            "🌊🐋Moist🌊🌊🌊🌊🌊🌊🌊🌊🌊",
            "🐋🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊"
        ),
        // Fog Reveal
        listOf(
            "☁\uFE0F✴\uFE0F☁\uFE0F      ",
            " ☁\uFE0F✴\uFE0F☁\uFE0F     ",
            "  ☁\uFE0F✴\uFE0F☁\uFE0F    ",
            "   ☁\uFE0F✴\uFE0F☁\uFE0F   ",
            "    ☁\uFE0F✴\uFE0F☁\uFE0F  ",
            "     ☁\uFE0F✴\uFE0F☁\uFE0F ",
            "      ☁\uFE0F✴\uFE0F☁\uFE0F",
            "     ☁\uFE0F✴\uFE0F☁\uFE0F ",
            "    ☁\uFE0F✴\uFE0F☁\uFE0F  ",
            "   ☁\uFE0F✴\uFE0F☁\uFE0F   ",
            "  ☁️✴️You're absolutely right☁️",
            " ☁\uFE0F✴\uFE0F☁\uFE0F     "
        )
    )

    fun setupNotificationChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(channelId) == null) {
            val channel = NotificationChannel(
                channelId,
                "Agentic State",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
    }

    fun advanceFrame(): String {
        if (animations.isEmpty()) return "..."
        if (currentScene < 0 || currentScene >= animations.size) currentScene = 0
        val animation = animations[currentScene]
        if (animation.isEmpty()) return "..."
        if (currentFrame < 0 || currentFrame >= animation.size) currentFrame = 0

        val frame = animation[currentFrame]
        currentFrame = (currentFrame + 1) % animation.size
        if (currentFrame == 0) {
            currentScene = (currentScene + 1) % animations.size
        }
        currentAnimationFrame = frame
        return frame
    }

    @Volatile private var isBatteryWorriedLatched: Boolean = false

    fun computeMachineStatus(
        sensorFusionManager: SensorFusionManager?,
        hardwarePropertiesManager: HardwarePropertiesManager?,
        isInferencing: Boolean,
        isSuspendedDueToRam: Boolean,
        isGemmaLoaded: Boolean,
        downloadState: ModelDownloader.DownloadState
    ): String {
        val ctx = sensorFusionManager?.getContextSnapshot()
        val battLevel = ctx?.battery?.level ?: 100
        val isCharging = ctx?.battery?.isCharging ?: false
        val battTemp = ctx?.battery?.temperature ?: 25f
        val cpuTemp = ctx?.environment?.cpuTemp?.toInt() ?: battTemp.toInt()
        val ramUsedPercent = ctx?.system?.ramUsedPercent ?: 0
        val thermalState = try {
            hardwarePropertiesManager?.thermalState?.value
        } catch (_: Exception) {
            null
        }
        // Gate thermal status on real chassis/OS stress instead of transient 64C SoC die spikes
        val isThermalCritical =
            (thermalState == HardwarePropertiesManager.ThermalState.CRITICAL && battTemp >= 39f) ||
            battTemp >= 44f ||
            cpuTemp >= 85
        val isThermalWarm =
            (thermalState == HardwarePropertiesManager.ThermalState.HOT && battTemp >= 37f) ||
            (thermalState == HardwarePropertiesManager.ThermalState.WARM && battTemp >= 39f) ||
            battTemp >= 41f ||
            cpuTemp >= 78
        // Hysteresis latch: enter Low Battery at <= 20% when discharging, exit once charging or >= 25%
        isBatteryWorriedLatched = when {
            isCharging -> false
            battLevel <= Constants.BATTERY_WORRIED_ENTER_PERCENT -> true
            battLevel >= Constants.BATTERY_WORRIED_EXIT_PERCENT -> false
            else -> isBatteryWorriedLatched
        }
        val userBackend = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(Constants.PREF_USER_BACKEND, "AUTO")

        return when {
            isBatteryWorriedLatched -> "🔴 Low Battery 🪫✧"
            isThermalCritical -> "🔴 Hot 🌡️✧"
            isThermalWarm -> "🟠 Warm 🌡️✧"
            isInferencing || (isSuspendedDueToRam && ramUsedPercent >= 54) || downloadState is ModelDownloader.DownloadState.Downloading -> "🟠 Busy 🔥✧💦"
            !isGemmaLoaded || isSuspendedDueToRam || userBackend == "OFF" -> "🔵 Napping ⚡🐑⚡"
            else -> "🟢 Fully operational ✧"
        }
    }

    fun buildNotification(
        textToNotify: String? = null,
        sensorFusionManager: SensorFusionManager?,
        hardwarePropertiesManager: HardwarePropertiesManager?,
        isInferencing: Boolean,
        isSuspendedDueToRam: Boolean,
        isGemmaLoaded: Boolean,
        downloadState: ModelDownloader.DownloadState
    ): Notification {
        val machineStatus = computeMachineStatus(
            sensorFusionManager = sensorFusionManager,
            hardwarePropertiesManager = hardwarePropertiesManager,
            isInferencing = isInferencing,
            isSuspendedDueToRam = isSuspendedDueToRam,
            isGemmaLoaded = isGemmaLoaded,
            downloadState = downloadState
        )

        val iconRes = if (sensorFusionManager != null) {
            val battery = try { sensorFusionManager.getContextSnapshot().battery } catch (e: Exception) { null }
            when {
                battery != null && battery.level <= 15 -> android.R.drawable.stat_notify_error
                else -> android.R.drawable.ic_dialog_info
            }
        } else {
            android.R.drawable.ic_dialog_info
        }

        val isTransitoryStatus = textToNotify != null && (
            textToNotify.contains("download", ignoreCase = true) ||
                textToNotify.contains("offline", ignoreCase = true) ||
                textToNotify.contains("error", ignoreCase = true) ||
                textToNotify.contains("crash", ignoreCase = true) ||
                textToNotify.contains("switched to", ignoreCase = true) ||
                textToNotify.contains("recovering", ignoreCase = true)
            )
        val collapsedText = if (isTransitoryStatus) textToNotify!! else currentAnimationFrame
        val title = "Δ \uD83D\uDC7E ∇"

        val cardTelemetry = if (sensorFusionManager != null) {
            sensorFusionManager.getNotificationTelemetryString(machineStatus)
        } else {
            "📱 Machine status: $machineStatus\n⏱️ Uptime: active"
        }

        val builder = Notification.Builder(context, channelId)
            .setContentTitle(title)
            .setContentText(collapsedText)
            .setSmallIcon(iconRes)
            .setSubText("Agentic Gemma Inference")
            .setOnlyAlertOnce(true)
            .setStyle(
                Notification.BigTextStyle()
                    .bigText(cardTelemetry)
                    .setBigContentTitle(title)
                    .setSummaryText("Agentic Gemma Inference")
            )

        if (collapsedText.contains("offline", ignoreCase = true) || collapsedText.contains("Model weights offline", ignoreCase = true)) {
            val downloadIntent = Intent(context, GemmaService::class.java).apply {
                action = Constants.ACTION_RECOVER_MODEL
            }
            val pendingIntent = PendingIntent.getService(
                context, 102, downloadIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val downloadIcon = Icon.createWithResource(context, android.R.drawable.stat_sys_download)
            val action = Notification.Action.Builder(
                downloadIcon, "Download Weights", pendingIntent
            ).build()
            builder.addAction(action)
        }

        // Universal Smartwatch Direct Reply (RemoteInput) on persistent status card so user can talk anytime
        val replyRemoteInput = android.app.RemoteInput.Builder("ghost_remote_reply_text")
            .setLabel("Talk to GHOST...")
            .build()
        val replyIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = "com.ghost.api.ACTION_REMOTE_REPLY"
        }
        val replyPending = PendingIntent.getBroadcast(
            context,
            202,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val replyIcon = Icon.createWithResource(context, android.R.drawable.ic_btn_speak_now)
        val replyAction = Notification.Action.Builder(replyIcon, "Talk", replyPending)
            .addRemoteInput(replyRemoteInput)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .build()
        builder.addAction(replyAction)

        return builder.build()
    }
}

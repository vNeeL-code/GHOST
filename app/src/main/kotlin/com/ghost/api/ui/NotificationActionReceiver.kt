package com.ghost.api.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ghost.api.GemmaService
import timber.log.Timber

/**
 * Handles notification action button clicks
 */
class NotificationActionReceiver : BroadcastReceiver() {

    @android.annotation.SuppressLint("MissingPermission")
    override fun onReceive(context: Context?, intent: Intent?) {
        context ?: return
        intent ?: return

        when (intent.action) {
            "com.ghost.api.ACTION_REMOTE_REPLY" -> {
                val results = androidx.core.app.RemoteInput.getResultsFromIntent(intent)
                val replyText = results?.getCharSequence("ghost_remote_reply_text")?.toString()?.trim()
                if (!replyText.isNullOrBlank()) {
                    Timber.i("Watch/Notification Direct Reply received: '${replyText.take(60)}'")
                    try {
                        GemmaNotificationManager(context).showThinking("Watch: ${replyText.take(40)}")
                    } catch (_: Exception) {}
                    val serviceIntent = Intent(context, GemmaService::class.java).apply {
                        action = "com.ghost.api.ACTION_REMOTE_REPLY"
                        putExtra("text", replyText)
                    }
                    try {
                        context.startService(serviceIntent)
                    } catch (e: Exception) {
                        Timber.e(e, "Failed to forward direct reply to GemmaService")
                    }
                }
            }
            "com.ghost.api.ACTION_COPY" -> {
                val text = intent.getStringExtra("text") ?: return
                ClipboardUtils.copyToClipboard(context, text)
            }
            "com.ghost.api.ACTION_TTS_REPLAY" -> {
                val text = intent.getStringExtra("text") ?: return
                Timber.d("TTS replay requested: ${text.take(30)}...")
                // Forward to GemmaService for TTS
                val serviceIntent = Intent(context, GemmaService::class.java).apply {
                    action = "com.ghost.api.ACTION_TTS_SPEAK"
                    putExtra("text", text)
                }
                try {
                    context.startService(serviceIntent)
                } catch (e: Exception) {
                    Timber.e(e, "Failed to start TTS service")
                }
            }
            "com.ghost.api.ACTION_SHOW_OVERLAY" -> {
                // Summon overlay for follow-up input
                Timber.d("Show overlay requested")
                val serviceIntent = Intent(context, GemmaService::class.java).apply {
                    action = "com.ghost.api.ACTION_SHOW_OVERLAY"
                }
                try {
                    context.startService(serviceIntent)
                } catch (e: Exception) {
                    Timber.e(e, "Failed to show overlay")
                }
            }
        }
    }
}

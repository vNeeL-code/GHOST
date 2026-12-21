package com.ghost.api.logic

import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import com.ghost.api.Constants
import com.google.ai.edge.litertlm.LoraConfig
import timber.log.Timber
import java.io.File
import java.util.Locale

/**
 * Discovers, validates, and resolves dynamic LiteRT-LM LoRA adapter cartridges
 * (`.tflite` / `.lora` / `.bin`) stored in `Documents/GHOST/loras/` or app-private `loras/`.
 *
 * Because LiteRT-LM attaches [LoraConfig] at [com.google.ai.edge.litertlm.ConversationConfig]
 * creation time, cartridges can be hot-swapped via `softReset()` without reloading the base model.
 */
object LoraManager {

    private val VALID_EXTENSIONS = setOf("tflite", "lora", "bin")
    private const val MIN_VALID_BYTES = 1024L

    data class LoraCartridge(
        val name: String,
        val path: String,
        val sizeBytes: Long,
        val isAudio: Boolean = false
    ) {
        val displayName: String
            get() = name.substringBeforeLast('.')
    }

    fun getSearchDirectories(context: Context): List<File> {
        val docsLoras = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            "GHOST/loras"
        )
        val extFilesLoras = context.getExternalFilesDir("loras")
            ?: context.getExternalFilesDir(null)?.let { File(it, "loras") }
        val internalLoras = File(context.filesDir, "loras")

        try { docsLoras.mkdirs() } catch (_: Exception) {}
        try { extFilesLoras?.mkdirs() } catch (_: Exception) {}

        return listOfNotNull(docsLoras, extFilesLoras, internalLoras).distinctBy {
            try { it.canonicalPath } catch (_: Exception) { it.absolutePath }
        }
    }

    fun discoverLocalLoras(context: Context): List<LoraCartridge> {
        return scanDirectories(getSearchDirectories(context))
    }

    /**
     * Pure JVM-testable directory scanner for valid LoRA adapter files.
     */
    fun scanDirectories(dirs: List<File>): List<LoraCartridge> {
        val seen = HashSet<String>()
        val results = mutableListOf<LoraCartridge>()

        for (dir in dirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            val files = dir.listFiles() ?: continue
            for (file in files) {
                if (!file.isFile || file.name.startsWith(".")) continue
                val ext = file.extension.lowercase(Locale.ROOT)
                if (ext !in VALID_EXTENSIONS) continue
                val len = file.length()
                if (len < MIN_VALID_BYTES) continue
                val canonical = try { file.canonicalPath } catch (_: Exception) { file.absolutePath }
                if (!seen.add(canonical)) continue

                val isAudio = file.name.contains("audio", ignoreCase = true)
                results.add(
                    LoraCartridge(
                        name = file.name,
                        path = file.absolutePath,
                        sizeBytes = len,
                        isAudio = isAudio
                    )
                )
            }
        }
        return results.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    fun resolveActiveLoraPaths(prefs: SharedPreferences): Pair<String?, String?> {
        val rawText = prefs.getString(Constants.PREF_ACTIVE_LORA_PATH, null)?.trim()
        val rawAudio = prefs.getString(Constants.PREF_ACTIVE_AUDIO_LORA_PATH, null)?.trim()

        val validText = rawText?.takeIf { it.isNotEmpty() }?.let { path ->
            val f = File(path)
            if (f.exists() && f.isFile && f.length() >= MIN_VALID_BYTES) path else {
                Timber.w("LoraManager: Selected LoRA file missing or invalid ($path), ignoring.")
                null
            }
        }
        val validAudio = rawAudio?.takeIf { it.isNotEmpty() }?.let { path ->
            val f = File(path)
            if (f.exists() && f.isFile && f.length() >= MIN_VALID_BYTES) path else {
                Timber.w("LoraManager: Selected audio LoRA file missing or invalid ($path), ignoring.")
                null
            }
        }
        return validText to validAudio
    }

    fun buildLoraConfig(loraPath: String?, audioLoraPath: String?): LoraConfig? {
        val t = loraPath?.takeIf { it.isNotBlank() }
        val a = audioLoraPath?.takeIf { it.isNotBlank() }
        if (t == null && a == null) return null
        return LoraConfig(loraPath = t, audioLoraPath = a)
    }

    fun resolveActiveLoraConfig(context: Context): LoraConfig? {
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        val (textPath, audioPath) = resolveActiveLoraPaths(prefs)
        return buildLoraConfig(textPath, audioPath)
    }

    fun formatSizeMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 10.0) {
            String.format(Locale.US, "%.0f MB", mb)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }
}

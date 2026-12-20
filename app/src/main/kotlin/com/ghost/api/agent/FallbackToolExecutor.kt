package com.ghost.api.agent

import android.content.Context
import com.ghost.api.Constants
import com.ghost.api.logic.IntentBagger
import org.json.JSONObject
import timber.log.Timber
import java.util.Locale

/**
 * Fallback tool parser, IntentBagger safety nets (0-9), and hallucinated search/lyrics rescue
 * extracted from [GhostAgent] so non-LiteRT backends and small 2B/4B quants share one clean
 * tool-recovery pipeline.
 */
class FallbackToolExecutor(
    private val context: Context,
    private val mcpTool: GhostMcpTool
) {
    data class FallbackExecution(
        val responseText: String,
        val executedToolName: String? = null,
        val executedToolOutput: String? = null
    )

    fun tryExecuteFallbackTool(rawResponse: String): FallbackExecution? {
        val parsedCall = extractBalancedToolCall(rawResponse) ?: return null
        val actionName = parsedCall.first
        val rawBody = parsedCall.second.trim()
        val argsBody = if (rawBody.isEmpty()) "{}" else if (rawBody.startsWith("{") && rawBody.endsWith("}")) rawBody else "{$rawBody}"
        Timber.i("FallbackToolExecutor: Executing fallback tool: $actionName with rawBody: '$rawBody'")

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
            "load_skill", "loadskill" -> FallbackExecution("", "load_skill", output)
            "run_js", "runjs" -> FallbackExecution(output, "run_js", output)
            "consult_peer", "consultpeer" -> FallbackExecution("", "consult_peer", output)
            "search", "execute_background_search" -> FallbackExecution("", "search", output)
            "search_files", "list_files" -> FallbackExecution("", actionName, output)
            "open_app", "openApp", "launch_app", "app" -> {
                val appName = rawBody.removePrefix("{").removeSuffix("}")
                    .replace(Regex("""^"name"\s*[:=]\s*"""), "")
                    .replace(Regex("""^name\s*[:=]\s*"""), "")
                    .trim().removeSurrounding("\"")
                FallbackExecution(com.ghost.api.logic.ActionFlavorTexts.appLaunchTts(if (appName.isNotBlank()) appName else "App", userTitle))
            }
            "toggle_torch", "toggleTorch", "turnOnFlashlight", "turnOffFlashlight", "flashlight" -> {
                val enabled = rawBody.contains("true", ignoreCase = true) || rawBody.contains("on", ignoreCase = true) || actionName == "turnOnFlashlight"
                FallbackExecution(com.ghost.api.logic.ActionFlavorTexts.torchTts(enabled))
            }
            "volume" -> {
                val isMute = rawBody.contains("mute", ignoreCase = true)
                val level = Regex("""(?:level|volume)=(\d+)""").find(rawBody)?.groupValues?.get(1)
                FallbackExecution(com.ghost.api.logic.ActionFlavorTexts.volumeTts(level, isMute))
            }
            "status" -> FallbackExecution(com.ghost.api.logic.ActionFlavorTexts.statusTts(userTitle))
            "music", "media" -> {
                val action = Regex("""(?:action=)?(play|pause|next|skip|prev|stop)""").find(rawBody.lowercase())?.groupValues?.get(1) ?: "play"
                FallbackExecution(com.ghost.api.logic.ActionFlavorTexts.musicTts(action))
            }
            "set_alarm", "alarm" -> FallbackExecution(com.ghost.api.logic.ActionFlavorTexts.alarmTts("target time"))
            "timer" -> FallbackExecution(com.ghost.api.logic.ActionFlavorTexts.timerTts(extractTimerDurationLabel(rawBody)))
            "execute_command", "executeCommand" -> {
                val cmdLower = rawBody.lowercase()
                val text = when {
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
                    cmdLower.contains("timer") -> com.ghost.api.logic.ActionFlavorTexts.timerTts(extractTimerDurationLabel(rawBody))
                    else -> "I completed that for you: $output"
                }
                FallbackExecution(text)
            }
            else -> FallbackExecution("I completed that for you: $output")
        }
    }

    /**
     * Runs deterministic IntentBagger safety nets (0-9) when the model did not invoke a tool natively.
     * Returns `Triple(toolName, toolResult, optionalCleanResponseOverride)` or `null` if no net fired.
     */
    fun runIntentBaggerSafetyNets(
        message: String,
        cleanResponse: String,
        baggedIntents: List<IntentBagger.BaggedIntent>
    ): Triple<String, String, String?>? {
        val lowerMsg = message.lowercase(Locale.ROOT)
        val lowerResp = cleanResponse.lowercase(Locale.ROOT)

        baggedIntents.firstOrNull { it.tool == "run_js" }?.let { skillIntent ->
            Timber.i("FallbackToolExecutor: Safety net firing bagged interactive skill: ${skillIntent.paramsJson}")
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
                Timber.i("FallbackToolExecutor: Safety net firing bagged alarm: ${alarmIntent.paramsJson}")
                val res = mcpTool.execute_action("alarm", alarmIntent.paramsJson)
                return Triple("alarm", res["output"] ?: res["result"] ?: "Alarm scheduled", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "timer" }?.let { timerIntent ->
            val userWantedTimer = lowerMsg.contains("timer") || lowerMsg.contains("countdown")
            val modelClaimsTimer = lowerResp.contains("timer") || lowerResp.contains("set") || lowerResp.contains("done")
            if (userWantedTimer || modelClaimsTimer) {
                Timber.i("FallbackToolExecutor: Safety net firing bagged timer: ${timerIntent.paramsJson}")
                val res = mcpTool.execute_action("timer", timerIntent.paramsJson)
                return Triple("timer", res["output"] ?: res["result"] ?: "Timer scheduled", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "app" || it.tool == "open_app" }?.let { appIntent ->
            val userWantedApp = lowerMsg.startsWith("open ") || lowerMsg.startsWith("launch ") ||
                lowerMsg.contains("open the ") || lowerMsg.contains("launch the ") ||
                lowerMsg.endsWith(" please")
            if (userWantedApp) {
                Timber.i("FallbackToolExecutor: Safety net firing bagged app: ${appIntent.paramsJson}")
                val res = mcpTool.execute_action("app", appIntent.paramsJson)
                return Triple("app", res["output"] ?: res["result"] ?: "App launched", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "media" || it.tool == "music" }?.let { mediaIntent ->
            val userWantedMedia = lowerMsg.contains("pause") || lowerMsg.contains("play") ||
                lowerMsg.contains("skip") || lowerMsg.contains("next") ||
                lowerMsg.contains("previous")
            if (userWantedMedia) {
                Timber.i("FallbackToolExecutor: Safety net firing bagged media: ${mediaIntent.paramsJson}")
                val res = mcpTool.execute_command("music", mediaIntent.paramsJson)
                return Triple("music", res["output"] ?: res["result"] ?: "Media dispatched", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "flashlight" }?.let { flashIntent ->
            if (lowerMsg.contains("flashlight") || lowerMsg.contains("torch")) {
                Timber.i("FallbackToolExecutor: Safety net firing bagged flashlight: ${flashIntent.paramsJson}")
                val res = mcpTool.execute_action("flashlight", flashIntent.paramsJson)
                return Triple("flashlight", res["output"] ?: res["result"] ?: "Flashlight toggled", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "volume" }?.let { volumeIntent ->
            if (lowerMsg.contains("volume") || lowerMsg.contains("mute") || lowerMsg.contains("sound")) {
                Timber.i("FallbackToolExecutor: Safety net firing bagged volume: ${volumeIntent.paramsJson}")
                val res = mcpTool.execute_command("volume", volumeIntent.paramsJson)
                return Triple("volume", res["output"] ?: res["result"] ?: "Volume adjusted", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "status" }?.let {
            if (lowerMsg.contains("status") || lowerMsg.contains("battery")) {
                Timber.i("FallbackToolExecutor: Safety net firing bagged status")
                val res = mcpTool.execute_command("status", "")
                return Triple("status", res["output"] ?: res["result"] ?: "Status checked", null)
            }
        }

        baggedIntents.firstOrNull { it.tool == "consult_peer" }?.let { peerIntent ->
            Timber.i("FallbackToolExecutor: Safety net firing bagged consult_peer: ${peerIntent.paramsJson}")
            val res = mcpTool.execute_action("consult_peer", peerIntent.paramsJson)
            val out = res["output"] ?: res["result"]
            if (!out.isNullOrBlank()) {
                return Triple("consult_peer", out, "")
            }
        }

        baggedIntents.firstOrNull { it.tool == "list_tasks" || it.tool == "cancel_task" }?.let { taskIntent ->
            Timber.i("FallbackToolExecutor: Safety net firing bagged ${taskIntent.tool}: ${taskIntent.paramsJson}")
            val res = mcpTool.execute_command(taskIntent.tool, taskIntent.paramsJson)
            val out = res["output"] ?: res["result"]
            if (!out.isNullOrBlank()) {
                return Triple(taskIntent.tool, out, out)
            }
        }

        return null
    }

    fun rescueHallucinatedSearchPromise(message: String, cleanResponse: String): String? {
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
        Timber.i("FallbackToolExecutor: Rescuing unexecuted search/lyrics promise with query='$query'")
        val res = mcpTool.execute_action("search", JSONObject().put("query", query).toString())
        return (res["output"] ?: res["result"])?.takeIf { it.isNotBlank() }
    }

    companion object {
        private val FALLBACK_TOOL_HEADER_REGEX = Regex(
            """(?:call:\s*)?(turnOnFlashlight|turnOffFlashlight|toggle_torch|toggleTorch|set_alarm|setAlarm|execute_command|executeCommand|execute_action|runMcpTool|run_js|runjs|load_skill|loadskill|search|execute_background_search|consult_peer|consultpeer|flashlight|open_app|openApp|launch_app|app|media|alarm|timer|set_edge_lights|search_files|list_files)\s*([{(])"""
        )

        fun extractTimerDurationLabel(params: String): String {
            val secFromKey = Regex("""(?i)\b(?:seconds?|secs?|duration)\s*[:=]\s*["']?(\d+)["']?""").find(params)?.groupValues?.get(1)?.toIntOrNull()
            val sec = secFromKey ?: com.ghost.api.hardware.SystemToolSet.parseDurationSeconds(params)
            return if (sec != null && sec > 0) com.ghost.api.hardware.SystemToolSet.formatDuration(sec) else "countdown"
        }

        /**
         * Extracts the first fallback tool call name and its balanced `{...}` or `(...)` argument body,
         * properly handling nested braces/parentheses and escaped quotes inside string literals.
         */
        fun extractBalancedToolCall(rawResponse: String): Pair<String, String>? {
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

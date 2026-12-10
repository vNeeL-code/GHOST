package com.ghost.api.mcp

import android.content.Context
import com.ghost.api.hardware.HardwareToolSet
import com.ghost.api.hardware.NetworkToolSet
import com.ghost.api.hardware.SystemToolSet
import com.ghost.api.hardware.AudioRecorder
import com.ghost.api.hardware.SensorFusionManager
import com.ghost.api.GemmaAccessibilityService
import com.ghost.api.GemmaNotificationListener
import com.ghost.api.database.MemoryManager
import com.ghost.api.skills.SkillManager
import timber.log.Timber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * MCP (Model Context Protocol) Server
 */
class MCPServer(
    private val context: Context,
    private val hardwareTools: HardwareToolSet,
    private val networkTools: NetworkToolSet,
    private val systemTools: SystemToolSet,
    private val uiMacroTools: com.ghost.api.hardware.UiMacroToolSet,
    val automationTools: com.ghost.api.hardware.AutomationToolSet,
    private val audioRecorder: AudioRecorder,
    val sensorManager: SensorFusionManager,
    private val memoryManager: MemoryManager,
    private val skillManager: SkillManager,
    private val fileTools: com.ghost.api.hardware.FileToolSet = com.ghost.api.hardware.FileToolSet(context)
) {
    val tuiCommandEngine: com.ghost.api.hardware.TuiCommandEngine by lazy {
        com.ghost.api.hardware.TuiCommandEngine(context, sensorManager)
    }
    
    data class ToolDefinition(val name: String, val description: String, val parameters: Map<String, ParameterSpec>)
    data class ParameterSpec(val type: String, val description: String, val required: Boolean = true, val enum: List<String>? = null)
    data class ToolResult(val success: Boolean, val output: String, val error: String? = null)
    
    private val toolRegistry = mapOf(
        // Hardware
        "flashlight"      to ToolDefinition("flashlight", "Toggle the device flashlight", mapOf("state" to ParameterSpec("string", "ON or OFF"))),
        "set_edge_lights" to ToolDefinition("set_edge_lights", "Controls or toggles ambient screen equalizer edge lights rim lighting", mapOf("state" to ParameterSpec("string", "ON, OFF, or TOGGLE"))),
        // System / Apps / T-UI Primitives
        "app"             to ToolDefinition("app", "Launch an installed app by name", mapOf("name" to ParameterSpec("string", "App name"))),
        "media"           to ToolDefinition("media", "Control media playback", mapOf("action" to ParameterSpec("string", "PLAY, PAUSE, NEXT, or PREV"))),
        "music"           to ToolDefinition("music", "Control media playback transport or query currently playing tracks", mapOf("action" to ParameterSpec("string", "PLAY, PAUSE, NEXT, PREV, STOP, or STATUS", required = false))),
        "play_media"      to ToolDefinition("play_media", "Search and play a specific song, artist, playlist, or video on YouTube Music, YouTube, or Spotify", mapOf(
            "query"   to ParameterSpec("string", "Song, artist, playlist, or video name"),
            "service" to ParameterSpec("string", "Target app: youtube_music (default), youtube, or spotify", required = false)
        )),
        "dial"            to ToolDefinition("dial", "Open system dialer pre-filled with a phone number (user taps Call)", mapOf(
            "phoneNumber" to ParameterSpec("string", "Phone number to pre-fill")
        )),
        "draft_sms"       to ToolDefinition("draft_sms", "Open default SMS app with a pre-filled recipient and draft text (user taps Send)", mapOf(
            "phoneNumber" to ParameterSpec("string", "Recipient phone number"),
            "message"     to ParameterSpec("string", "Draft SMS text", required = false)
        )),
        "send_email"      to ToolDefinition("send_email", "Open email composer pre-filled with recipient, subject, and body (user taps Send)", mapOf(
            "extra_email"   to ParameterSpec("string", "Recipient email address"),
            "extra_subject" to ParameterSpec("string", "Email subject", required = false),
            "extra_text"    to ParameterSpec("string", "Email body", required = false)
        )),
        "clipboard"       to ToolDefinition("clipboard", "Read ('get') or copy ('set') device clipboard text", mapOf(
            "action" to ParameterSpec("string", "get or set", required = false),
            "text"   to ParameterSpec("string", "Text to copy when action is set", required = false)
        )),
        "calculate"       to ToolDefinition("calculate", "Deterministically evaluate arithmetic, percentages, and tips (e.g. '18% tip on $73.50')", mapOf(
            "expression" to ParameterSpec("string", "Math expression to evaluate")
        )),
        "volume"          to ToolDefinition("volume", "Control stream volume or ringer profiles (media, ring, alarm, notification)", mapOf(
            "stream" to ParameterSpec("string", "Stream type: media, ring, alarm, notification, system", required = false),
            "level" to ParameterSpec("integer", "Volume level percentage (0-100)", required = false),
            "action" to ParameterSpec("string", "Action: mute, unmute, up, down, get", required = false),
            "mode" to ParameterSpec("string", "Ringer mode: silent, vibrate, normal", required = false)
        )),
        "status"          to ToolDefinition("status", "Instant aggregate device hardware telemetry report (battery, network, bluetooth, location, brightness, audio)", emptyMap()),
        "alarm"           to ToolDefinition("alarm", "Set an alarm", mapOf(
            "hour"    to ParameterSpec("integer", "Hour (0-23)"),
            "minutes" to ParameterSpec("integer", "Minute (0-59)"),
            "label"   to ParameterSpec("string", "Label", required = false)
        )),
        "timer"           to ToolDefinition("timer", "Set a countdown timer", mapOf(
            "seconds" to ParameterSpec("integer", "Duration in seconds"),
            "label"   to ParameterSpec("string", "Label", required = false)
        )),
        "calendar"        to ToolDefinition("calendar", "Create a calendar event", mapOf(
            "title"       to ParameterSpec("string", "Event title"),
            "description" to ParameterSpec("string", "Event description", required = false),
            "minutes"     to ParameterSpec("integer", "Duration in minutes", required = false)
        )),
        "read_calendar"   to ToolDefinition("read_calendar", "Read upcoming calendar events", mapOf(
            "days" to ParameterSpec("integer", "Days ahead to look", required = false)
        )),
        "read_diary"      to ToolDefinition("read_diary", "Read recent diary entries and reflections from persistent memory and calendar", mapOf(
            "days" to ParameterSpec("integer", "Number of days in the past to look back", required = false)
        )),
        // Autonomous Scheduling & Routines
        "schedule_task"   to ToolDefinition("schedule_task", "Schedule a one-shot or recurring background routine/cron task (deferred to screen-off by default)", mapOf(
            "prompt"          to ParameterSpec("string", "Instructions or prompt to execute"),
            "title"           to ParameterSpec("string", "Short task title", required = false),
            "delayMinutes"    to ParameterSpec("integer", "Delay in minutes before first run (default 30)", required = false),
            "intervalMinutes" to ParameterSpec("integer", "Recurring interval in minutes (0 for one-shot)", required = false),
            "screenOffOnly"   to ParameterSpec("boolean", "Defer until screen is off (default true)", required = false)
        )),
        "list_tasks"      to ToolDefinition("list_tasks", "List all active scheduled tasks, cron jobs, and pending screen-off tasks/reports", emptyMap()),
        "cancel_task"     to ToolDefinition("cancel_task", "Cancel and tear down a scheduled task by ID, title, or 'all'", mapOf(
            "target" to ParameterSpec("string", "Task ID, title, or 'all'")
        )),
        // Screen / Accessibility
        "click"           to ToolDefinition("click", "Click a UI element by visible text", mapOf("target" to ParameterSpec("string", "Text of element to click"))),
        "type"            to ToolDefinition("type", "Type text into the focused editable UI element (requires confirmation)", mapOf("text" to ParameterSpec("string", "Text to type"))),
        "scroll"          to ToolDefinition("scroll", "Scroll the screen", mapOf("direction" to ParameterSpec("string", "UP, DOWN, LEFT, or RIGHT"))),
        "navigate"        to ToolDefinition("navigate", "Android system navigation", mapOf("action" to ParameterSpec("string", "BACK, HOME, RECENTS, or NOTIFICATIONS"))),
        "take_screenshot" to ToolDefinition("take_screenshot", "Take a screenshot via Android Accessibility Service", emptyMap()),

        // Memory
        "remember"        to ToolDefinition("remember", "Store a memory", mapOf(
            "title"   to ParameterSpec("string", "Memory title"),
            "content" to ParameterSpec("string", "Memory content")
        )),
        "recall"          to ToolDefinition("recall", "Search stored memories", mapOf("query" to ParameterSpec("string", "Search query"))),
        "search"          to ToolDefinition("search", "DEFAULT SEARCH TOOL. Use naturally to silently scrape the web for info or unknown topics.", mapOf("query" to ParameterSpec("string", "Search query"))),
        "execute_background_search" to ToolDefinition("execute_background_search", "DEFAULT SEARCH TOOL. Use naturally to silently scrape the web for info or unknown topics.", mapOf("query" to ParameterSpec("string", "Search query"))),
        "fetch_webpage"   to ToolDefinition("fetch_webpage", "Fetches plaintext content from a webpage URL", mapOf("url" to ParameterSpec("string", "URL to fetch"))),
        "open_system_browser_bar" to ToolDefinition("open_system_browser_bar", "Open URL or search in system browser", mapOf("queryOrUrl" to ParameterSpec("string", "Search query or URL"))),
        // Messaging & Notifications
        "get_notifications"       to ToolDefinition("get_notifications", "Read active status-bar notifications", emptyMap()),
        "reply_notification"      to ToolDefinition("reply_notification", "Send an inline reply to an active notification (blocked unless pre-approved)", mapOf(
            "packageName" to ParameterSpec("string", "App package name of the notification"),
            "message"     to ParameterSpec("string", "Reply text to send")
        )),
        "send_whatsapp_message"   to ToolDefinition("send_whatsapp_message", "Send or draft a WhatsApp message to a phone number", mapOf(
            "phoneNumber" to ParameterSpec("string", "Recipient phone number"),
            "message"     to ParameterSpec("string", "Message text")
        )),
        // File Management & Search
        "search_files"    to ToolDefinition("search_files", "Search device files with fuzzy keywords, syllables, or extensions", mapOf(
            "query" to ParameterSpec("string", "Keyword, syllable, or extension"),
            "type"  to ParameterSpec("string", "Filter ('audio', 'video', 'image', 'doc', 'any')", required = false)
        )),
        "list_files"      to ToolDefinition("list_files", "List files in a folder or category (downloads, music, documents, etc.)", mapOf(
            "target"    to ParameterSpec("string", "Category or directory path", required = false),
            "extension" to ParameterSpec("string", "Extension filter (e.g. mp3, pdf, all)", required = false),
            "limit"     to ParameterSpec("integer", "Max items to return", required = false)
        )),
        "move_file"       to ToolDefinition("move_file", "Move or rename a file to a new path or directory", mapOf(
            "sourcePath"      to ParameterSpec("string", "Source file absolute path"),
            "destinationPath" to ParameterSpec("string", "Destination file or directory path")
        )),
        "copy_file"       to ToolDefinition("copy_file", "Copy a file to a destination path or directory", mapOf(
            "sourcePath"      to ParameterSpec("string", "Source file absolute path"),
            "destinationPath" to ParameterSpec("string", "Destination file or directory path")
        )),
        "delete_file"     to ToolDefinition("delete_file", "Delete a file at the specified path", mapOf(
            "filePath" to ParameterSpec("string", "Absolute path of file to delete")
        )),
        "get_file_info"   to ToolDefinition("get_file_info", "Get detailed metadata for a file (size, modified date, MIME)", mapOf(
            "filePath" to ParameterSpec("string", "Absolute path of file")
        )),
        "open_file"       to ToolDefinition("open_file", "Open a file with system handler or specific app", mapOf(
            "filePath" to ParameterSpec("string", "Absolute path of file to open"),
            "appName"  to ParameterSpec("string", "Optional app name (e.g. VLC)", required = false)
        )),
        "read_file_text"  to ToolDefinition("read_file_text", "Read paginated text or PDF content of a file (startOffset = page for PDF or line for text)", mapOf(
            "filePath"    to ParameterSpec("string", "Absolute path of text, markdown, code, or PDF file"),
            "startOffset" to ParameterSpec("integer", "Optional 1-indexed start page (PDF) or start line (text)", required = false)
        )),
        "search_document" to ToolDefinition("search_document", "Semantic + keyword search inside a long PDF or text file using on-device Gecko-110M RAG", mapOf(
            "filePath" to ParameterSpec("string", "Absolute path of PDF or text file"),
            "query"    to ParameterSpec("string", "Question or keywords to find inside the file")
        )),
        "search_wiki"     to ToolDefinition("search_wiki", "Search GHOST local offline wiki & static cartridges in Documents/GHOST/wiki/", mapOf(
            "query" to ParameterSpec("string", "Question, topic, or keywords to look up in local wiki")
        )),
        // AI Phonebook (Headless Gemini API + Installed Peer App Handoff)
        "consult_peer"    to ToolDefinition("consult_peer", "Consult an available peer AI (headless API for Gemini when configured, or clipboard + app handoff for installed peer apps)", mapOf(
            "peer"   to ParameterSpec("string", "Peer name from available Peers (e.g. Gemini, Claude, ChatGPT, DeepSeek, Grok, Perplexity, Kimi, Qwen, Mistral, Copilot)"),
            "prompt" to ParameterSpec("string", "Question or task to send to the peer")
        )),
        "consultpeer"     to ToolDefinition("consultpeer", "Alias for consult_peer", mapOf(
            "peer"   to ParameterSpec("string", "Peer name from available Peers"),
            "prompt" to ParameterSpec("string", "Question or task to send to the peer")
        )),

        // Skills
        "loadSkill"       to ToolDefinition("loadSkill", "Load skill instructions by name", mapOf("name" to ParameterSpec("string", "Skill name")))
    )

    fun getTools(): Map<String, ToolDefinition> = toolRegistry

    suspend fun executeTool(name: String, params: Map<String, Any>, preApproved: Boolean = false): ToolResult {
        if (!preApproved && com.ghost.api.agent.ToolPolicy.isRisky(name, params)) {
            val desc = com.ghost.api.agent.ToolPolicy.getRiskDescription(name)
            return ToolResult(
                success = false,
                output = "",
                error = "Tool '$name' requires user confirmation ($desc). Execution blocked by security policy."
            )
        }
        return try {
            when (name) {
                // Hardware
                "flashlight" -> {
                    val state = params["state"]?.toString()?.uppercase() ?: "OFF"
                    hardwareTools.flashlight(state)
                    ToolResult(true, "Flashlight $state")
                }
                "set_edge_lights" -> {
                    val state = params["state"]?.toString() ?: "TOGGLE"
                    val res = hardwareTools.set_edge_lights(state)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                // System / Apps
                "app" -> {
                    val appName = params["name"]?.toString() ?: ""
                    val res = systemTools.app(appName)
                    ToolResult(res["result"] == "success", res["message"] ?: res["output"] ?: "")
                }
                "media" -> {
                    val action = params["action"]?.toString() ?: "PAUSE"
                    val res = tuiCommandEngine.music(params)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "music" -> {
                    val res = tuiCommandEngine.music(params)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "play_media" -> {
                    val query = params["query"]?.toString() ?: ""
                    val service = params["service"]?.toString() ?: "youtube_music"
                    val res = systemTools.play_media(query, service)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "dial" -> {
                    val number = params["phoneNumber"]?.toString() ?: params["number"]?.toString() ?: ""
                    val res = systemTools.dial(number)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "draft_sms" -> {
                    val number = params["phoneNumber"]?.toString() ?: params["number"]?.toString() ?: ""
                    val msg = params["message"]?.toString() ?: params["body"]?.toString() ?: ""
                    val res = systemTools.draft_sms(number, msg)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "send_email" -> {
                    val ok = com.ghost.api.logic.IntentHandler.handleAction(context, "send_email", org.json.JSONObject(params).toString())
                    ToolResult(ok, if (ok) "Email composer opened." else "", if (ok) null else "Failed to open email composer")
                }
                "take_screenshot" -> {
                    val a11y = GemmaAccessibilityService.instance
                    if (a11y != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                        val ok = a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
                        ToolResult(ok, if (ok) "Screenshot captured." else "", if (ok) null else "Screenshot action failed")
                    } else {
                        ToolResult(false, "", "Accessibility Service not connected; cannot take screenshot")
                    }
                }
                "clipboard" -> {
                    val action = params["action"]?.toString() ?: "get"
                    val text = params["text"]?.toString() ?: ""
                    val res = systemTools.clipboard(action, text)
                    ToolResult(res["result"] == "success", res["content"] ?: res["message"] ?: "")
                }
                "calculate" -> {
                    val expr = params["expression"]?.toString() ?: params["input"]?.toString() ?: ""
                    val res = systemTools.calculate(expr)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "volume" -> {
                    val res = tuiCommandEngine.volume(params)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "status" -> {
                    val res = tuiCommandEngine.status()
                    ToolResult(res["result"] == "success", res["status"] ?: res["message"] ?: "")
                }
                "alarm" -> {
                    val parsed = com.ghost.api.hardware.SystemToolSet.parseAlarmParams(params)
                    if (parsed != null) {
                        val (hour, minutes, label) = parsed
                        val res = systemTools.alarm(hour, minutes, label)
                        ToolResult(res["result"] == "success", res["message"] ?: "")
                    } else {
                        ToolResult(false, "", "Could not parse alarm time from input. Please specify a time (e.g. 6:00 PM or 18:00).")
                    }
                }
                "timer" -> {
                    val parsed = com.ghost.api.hardware.SystemToolSet.parseTimerParams(params)
                    val seconds = parsed?.first ?: 60
                    val label   = parsed?.second ?: (params["label"]?.toString() ?: "")
                    val res = systemTools.timer(seconds, label)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "calendar" -> {
                    val title   = params["title"]?.toString() ?: ""
                    val desc    = params["description"]?.toString() ?: ""
                    val minutes = params["minutes"]?.toString()?.toIntOrNull() ?: 30
                    val res = systemTools.calendar(title, desc, minutes)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "read_calendar" -> {
                    val days = params["days"]?.toString()?.toIntOrNull() ?: 7
                    val res = systemTools.read_calendar(days)
                    ToolResult(res["result"] == "success", res["events"] ?: "")
                }
                "read_diary" -> {
                    val days = params["days"]?.toString()?.toIntOrNull() ?: 7
                    val res = systemTools.read_diary(days)
                    ToolResult(res["result"] == "success", res["diary_entries"] ?: res["message"] ?: "")
                }
                // Screen / Accessibility
                "click" -> {
                    val target = params["target"]?.toString() ?: ""
                    val res = uiMacroTools.click(target)
                    ToolResult(res["result"] == "success", "Clicked: $target")
                }
                "type", "inject_text", "input_text" -> {
                    val text = params["text"]?.toString() ?: params["input"]?.toString() ?: ""
                    val res = uiMacroTools.type(text)
                    ToolResult(res["result"] == "success", "Typed text into active element")
                }
                "scroll" -> {
                    val direction = params["direction"]?.toString() ?: "DOWN"
                    val res = uiMacroTools.scroll(direction)
                    ToolResult(res["result"] == "success", "Scrolled: $direction")
                }
                "navigate" -> {
                    val action = params["action"]?.toString() ?: "BACK"
                    val res = uiMacroTools.navigate(action)
                    ToolResult(res["result"] == "success", "Navigate: $action")
                }

                // Memory
                "remember" -> {
                    val title   = params["title"]?.toString() ?: ""
                    val content = params["content"]?.toString() ?: ""
                    val res = systemTools.remember(title, content)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "recall" -> {
                    val query = params["query"]?.toString() ?: ""
                    val res = systemTools.recall(query)
                    ToolResult(res["result"] == "success", res["memories"] ?: "")
                }
                // Autonomous Scheduling & Routines
                "schedule_task", "scheduletask" -> {
                    val prompt = params["prompt"]?.toString() ?: params["input"]?.toString() ?: ""
                    val title = params["title"]?.toString() ?: "Routine Task"
                    val delayMinutes = (params["delayMinutes"] ?: params["delay_minutes"] ?: params["minutes"])?.toString()?.toIntOrNull() ?: 30
                    val intervalMinutes = (params["intervalMinutes"] ?: params["interval_minutes"] ?: params["interval"])?.toString()?.toIntOrNull() ?: 0
                    val screenOffOnly = (params["screenOffOnly"] ?: params["screen_off_only"])?.toString()?.let { !it.equals("false", ignoreCase = true) } ?: true
                    val res = automationTools.schedule_task(
                        delayMinutes = delayMinutes,
                        prompt = prompt,
                        title = title,
                        intervalMinutes = intervalMinutes,
                        screenOffOnly = screenOffOnly
                    )
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "list_tasks", "listtasks", "tasks" -> {
                    val res = automationTools.list_tasks()
                    ToolResult(res["result"] == "success", res["output"] ?: res["message"] ?: "")
                }
                "cancel_task", "canceltask", "unschedule_task", "remove_task" -> {
                    val target = params["target"]?.toString() ?: params["id"]?.toString() ?: params["input"]?.toString() ?: ""
                    val res = automationTools.cancel_task(target)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "search", "web_search", "google", "execute_background_search" -> {
                    val query = params["query"]?.toString() ?: params["input"]?.toString() ?: ""
                    val res = networkTools.execute_background_search(query, 3)
                    if (res["result"] == "success") {
                        ToolResult(true, res["content"] ?: "")
                    } else {
                        ToolResult(false, "", res["message"] ?: "No search results found")
                    }
                }
                "fetch_webpage", "fetchWebpage" -> {
                    val url = params["url"]?.toString() ?: params["urlString"]?.toString() ?: ""
                    val res = networkTools.fetchWebpage(url)
                    if (res["result"] == "success") {
                        ToolResult(true, res["content"] ?: "")
                    } else {
                        ToolResult(false, "", res["message"] ?: "Failed to fetch webpage")
                    }
                }
                "open_system_browser_bar" -> {
                    val queryOrUrl = params["queryOrUrl"]?.toString() ?: ""
                    val res = networkTools.open_system_browser_bar(queryOrUrl)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                // Messaging & Notifications
                "notifications", "get_notifications", "read_notifications" -> {
                    val notifs = com.ghost.api.GemmaNotificationListener.getActiveNotificationsContext(10)
                    if (notifs.isEmpty()) {
                        ToolResult(true, "No active notifications in status bar.")
                    } else {
                        ToolResult(true, notifs.joinToString("\n"))
                    }
                }
                "reply_notification" -> {
                    val pkg = params["packageName"]?.toString() ?: ""
                    val msg = params["message"]?.toString() ?: ""
                    val res = systemTools.reply_notification(pkg, msg)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "send_whatsapp_message" -> {
                    val phone = params["phoneNumber"]?.toString() ?: ""
                    val msg = params["message"]?.toString() ?: ""
                    val res = systemTools.send_whatsapp_message(msg, phone)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                // File Management & Search
                "search_files" -> {
                    val query = params["query"]?.toString() ?: ""
                    val res = fileTools.search_files(query)
                    ToolResult(res["result"] == "success", res["files"] ?: res["message"] ?: "")
                }
                "list_files" -> {
                    val folder = params["folder"]?.toString() ?: params["target"]?.toString() ?: "downloads"
                    val res = fileTools.list_files(folder)
                    ToolResult(res["result"] == "success", res["files"] ?: res["message"] ?: "")
                }
                "move_file" -> {
                    val src = params["sourcePath"]?.toString() ?: ""
                    val dst = params["destinationPath"]?.toString() ?: ""
                    val res = fileTools.move_file(src, dst)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "copy_file" -> {
                    val src = params["sourcePath"]?.toString() ?: ""
                    val dst = params["destinationPath"]?.toString() ?: ""
                    val res = fileTools.copy_file(src, dst)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "delete_file" -> {
                    val path = params["filePath"]?.toString() ?: ""
                    val res = fileTools.delete_file(path)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "get_file_info" -> {
                    val path = params["filePath"]?.toString() ?: ""
                    val res = fileTools.get_file_info(path)
                    ToolResult(res["result"] == "success", res.toString())
                }
                "open_file" -> {
                    val path = params["filePath"]?.toString() ?: ""
                    val res = fileTools.open_file(path)
                    ToolResult(res["result"] == "success", res["message"] ?: "")
                }
                "read_file_text" -> {
                    val path = params["filePath"]?.toString() ?: ""
                    val offset = (params["startOffset"] ?: params["page"] ?: params["startLine"])
                        ?.toString()?.toIntOrNull() ?: 1
                    val res = fileTools.read_file_text(path, offset)
                    ToolResult(res["result"] == "success", res["content"] ?: res["message"] ?: "")
                }
                "search_document" -> {
                    val path = params["filePath"]?.toString() ?: ""
                    val query = params["query"]?.toString() ?: ""
                    val res = fileTools.search_document(path, query)
                    ToolResult(res["result"] == "success", res["content"] ?: res["message"] ?: "")
                }
                "search_wiki" -> {
                    val query = params["query"]?.toString() ?: ""
                    val res = fileTools.search_wiki(query)
                    ToolResult(res["result"] == "success", res["content"] ?: res["message"] ?: "")
                }
                // AI Phonebook (Extend Your Mind)
                "consult_peer", "consultpeer" -> {
                    val peer = params["peer"]?.toString() ?: ""
                    val prompt = params["prompt"]?.toString() ?: params["query"]?.toString() ?: ""
                    val res = networkTools.consult_peer(peer, prompt)
                    ToolResult(res["result"] == "success", res["content"] ?: res["message"] ?: "")
                }
                // Skills
                "loadSkill", "load_skill" -> {
                    val skillName = params["name"]?.toString() ?: ""
                    val inst = skillManager.getSkillInstructions(skillName)
                    if (inst != null) ToolResult(true, inst) else ToolResult(false, "", "Skill not found: $skillName")
                }
                else -> {
                    Timber.w("MCPServer: Unknown tool requested: $name")
                    ToolResult(false, "", "Unknown tool: $name")
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "MCPServer: Tool '$name' threw")
            ToolResult(false, "", e.message)
        }
    }
}

package com.ghost.api.agent

/**
 * Defines the explicit deny-list for synchronous tool usage.
 * Acts as the "Superego" for the Agent.
 *
 * Because GHOST executes LiteRT-LM native `@Tool` calls synchronously without a blocking
 * per-task modal dialog, any tool returning `true` from [isRisky] is hard-blocked in
 * `MCPServer` / `GhostMcpTool` unless explicitly `preApproved = true`.
 */
object ToolPolicy {

    /**
     * Explicit deny-list of destructive or externally-visible tools blocked for synchronous execution.
     */
    fun isRisky(toolName: String, params: Map<String, Any?>): Boolean {
        return when (toolName.trim().lowercase()) {
            "delete_file", "move_file", "copy_file", "run_intent", "reply_notification",
            "send_sms", "bash", "call_phone" -> true
            // All other built-in GHOST MCP tools (consult_peer, hardware, media, memory, search, tasks) are operator-authorized
            else -> false
        }
    }

    /**
     * User-friendly description of *why* this tool is blocked by [isRisky].
     */
    fun getRiskDescription(toolName: String): String {
        return when (toolName.trim().lowercase()) {
            "delete_file" -> "delete a file"
            "move_file" -> "move or overwrite a file"
            "copy_file" -> "copy or overwrite a file"
            "run_intent" -> "dispatch a system intent"
            "reply_notification" -> "send a reply to a notification"
            "send_sms" -> "send a text message"
            "bash" -> "run a system command"
            "call_phone" -> "make a phone call"
            else -> "perform a sensitive action ($toolName)"
        }
    }
}

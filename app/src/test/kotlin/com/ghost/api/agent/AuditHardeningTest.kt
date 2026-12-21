package com.ghost.api.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditHardeningTest {

    @Test
    fun `N1 extractBalancedToolCall parses run_js with nested braces and escaped quotes`() {
        val raw = """call: run_js{skillName: "calculate-hash", scriptName: "index.html", data: "{\"text\":\"hello {world}\"}"}"""
        val parsed = GhostAgent.extractBalancedToolCall(raw)
        assertNotNull(parsed)
        assertEquals("run_js", parsed!!.first)
        assertEquals(
            """skillName: "calculate-hash", scriptName: "index.html", data: "{\"text\":\"hello {world}\"}"""",
            parsed.second
        )
    }

    @Test
    fun `N1 extractBalancedToolCall parses run_js with nested object and load_skill`() {
        val runJs = """call:run_js{skillName: "qr-code", data: {text: "https://example.com"}}"""
        val parsedJs = GhostAgent.extractBalancedToolCall(runJs)
        assertNotNull(parsedJs)
        assertEquals("run_js", parsedJs!!.first)
        assertEquals("""skillName: "qr-code", data: {text: "https://example.com"}""", parsedJs.second)

        val loadSkill = """load_skill("calculate-hash")"""
        val parsedSkill = GhostAgent.extractBalancedToolCall(loadSkill)
        assertNotNull(parsedSkill)
        assertEquals("load_skill", parsedSkill!!.first)
        assertEquals(""""calculate-hash"""", parsedSkill.second)

        val ignoredIntent = """call:run_intent{intent: "bash", parameters: "{}"}"""
        assertNull(GhostAgent.extractBalancedToolCall(ignoredIntent))
    }

    @Test
    fun `N6 parseRawToolArgsForKeys ignores unknown free-text colons and preserves known keys`() {
        val alarmKeys = setOf("hour", "minutes", "label", "input")

        // Free text with colon must NOT create a phantom "Debug" parameter
        val plain = GhostMcpTool.parseRawToolArgsForKeys("Debug: test", alarmKeys)
        assertTrue(plain.isEmpty())

        // Known keys parse cleanly and preserve colons inside their value
        val structured = GhostMcpTool.parseRawToolArgsForKeys("hour: 18, label: Debug: test", alarmKeys)
        assertEquals(18, structured["hour"])
        assertEquals("Debug: test", structured["label"])
        assertEquals(2, structured.size)
    }

    @Test
    fun `N7 ToolPolicy isRisky and getRiskDescription stay aligned`() {
        val deniedTools = listOf(
            "delete_file", "move_file", "copy_file", "run_intent",
            "reply_notification", "send_sms", "bash", "call_phone"
        )
        for (tool in deniedTools) {
            assertTrue("Expected $tool to be denied by ToolPolicy.isRisky", ToolPolicy.isRisky(tool, emptyMap()))
            val desc = ToolPolicy.getRiskDescription(tool)
            assertFalse("Expected explicit risk description for $tool, got: $desc", desc.startsWith("perform a sensitive action"))
        }
        assertFalse(ToolPolicy.isRisky("search", emptyMap()))
        assertFalse(ToolPolicy.isRisky("send_email", emptyMap()))
        assertFalse(ToolPolicy.isRisky("take_screenshot", emptyMap()))
    }

    @Test
    fun `SkillManager parseFrontmatterDescription unfolds YAML block scalars`() {
        val foldedLines = listOf(
            "name: ghost-self-audit",
            "description: >",
            "  Independent third-party security and architecture audit",
            "  of the GHOST codebase.",
            "require-secret: false"
        )
        assertEquals(
            "Independent third-party security and architecture audit of the GHOST codebase.",
            com.ghost.api.skills.SkillManager.parseFrontmatterDescription(foldedLines)
        )

        val inlineLines = listOf(
            "name: calculate-hash",
            "description: \"Calculate the hash of a given text.\""
        )
        assertEquals(
            "Calculate the hash of a given text.",
            com.ghost.api.skills.SkillManager.parseFrontmatterDescription(inlineLines)
        )
    }

    @Test
    fun `GhostAgent trimAtWordBoundary avoids mid-word rollingMemory chops`() {
        val sample = "• Operator: last night i brought home a sirloin steak and i gave a quarter to my cats"
        val trimmed = GhostAgent.trimAtWordBoundary(sample, 80)
        assertFalse("Should not end mid-word: '$trimmed'", trimmed.endsWith("to m"))
        assertTrue(trimmed.length <= 80)
        assertTrue(trimmed.endsWith("to"))
    }

    @Test
    fun `GhostAgent alignKeptHistoryToUserStart never leaves orphan leading assistant turns`() {
        val msgs = listOf(
            AgentMessage("user", "u1"),
            AgentMessage("assistant", "a1"),
            AgentMessage("assistant", "a1-cont"),
            AgentMessage("user", "u2"),
            AgentMessage("assistant", "a2"),
            AgentMessage("user", "u3"),
            AgentMessage("assistant", "a3")
        )
        // keepCount=5 would naively land on a1-cont (index 2); stepping back to u1 or advancing keeps user-aligned start
        val (toCompact, toKeep) = GhostAgent.alignKeptHistoryToUserStart(msgs, 5)
        assertEquals("user", toKeep.first().role)
        assertEquals(msgs.size, toCompact.size + toKeep.size)
    }

    @Test
    fun `AgentOutputSanitizer strips leaked telemetry blocks and detects echo loops`() {
        val leaked = "[Context: Live Sensory]\nBattery: 80%\n[/Context]\n✧ Carolina: Ready to roll 🚀"
        assertEquals("Ready to roll 🚀", AgentOutputSanitizer.sanitizeAgentOutput(leaked, "Carolina"))
        assertEquals("🚀", AgentOutputSanitizer.extractFirstEmoji("Ready to roll 🚀"))
        assertTrue(AgentOutputSanitizer.isInsideLeadingMetaBlock("[Context: Live Sensory\nBattery: 80%"))
        assertFalse(AgentOutputSanitizer.isInsideLeadingMetaBlock("[Context: Live]\n[/Context]\nHello"))
        assertTrue(
            AgentOutputSanitizer.detectEchoOrMeltdown(
                "operator has sent a voice message please listen",
                "hey"
            )
        )
    }

    @Test
    fun `FallbackToolExecutor golden inputs parse real hallucinated tool calls and reject prose`() {
        // Real Gemma raw-text tool emissions with braces, parens, and escaped JSON
        val searchCall = FallbackToolExecutor.extractBalancedToolCall(
            """Sure, checking now. call:search{query: "Side Effects May Include lyrics"}"""
        )
        assertNotNull(searchCall)
        assertEquals("search", searchCall!!.first)
        assertEquals("""query: "Side Effects May Include lyrics"""", searchCall.second)

        val nestedAction = FallbackToolExecutor.extractBalancedToolCall(
            """call:execute_action{tool: "send_email", params: "{\"to\":\"a@b.com\",\"subject\":\"Hi {there}\"}"}"""
        )
        assertNotNull(nestedAction)
        assertEquals("execute_action", nestedAction!!.first)
        assertEquals(
            """tool: "send_email", params: "{\"to\":\"a@b.com\",\"subject\":\"Hi {there}\"}"""",
            nestedAction.second
        )

        val parenTimer = FallbackToolExecutor.extractBalancedToolCall(
            """timer(seconds: 300, label: "pasta")"""
        )
        assertNotNull(parenTimer)
        assertEquals("timer", parenTimer!!.first)
        assertEquals("""seconds: 300, label: "pasta"""", parenTimer.second)

        // Truncated/unbalanced emission must return null instead of throwing
        assertNull(FallbackToolExecutor.extractBalancedToolCall("""call:run_js{skillName: "qr-code""""))
        // Plain prose mentioning tool names without call delimiters must not trigger
        assertNull(FallbackToolExecutor.extractBalancedToolCall("I can search your files or set an alarm later."))

        // Timer duration label extraction
        assertEquals("5 minutes", FallbackToolExecutor.extractTimerDurationLabel("seconds: 300"))
        assertEquals("1 minute 30 seconds", FallbackToolExecutor.extractTimerDurationLabel("duration=90"))
        assertEquals("countdown", FallbackToolExecutor.extractTimerDurationLabel("nonsense"))
    }

    @Test
    fun `AgentCheckpointStore save and restore self-heals rollingMemory and sanitizes assistant turns`() {
        val tempFile = java.io.File.createTempFile("ghost_checkpoint_test_", ".json")
        try {
            val store = AgentCheckpointStore(tempFile)
            val history = listOf(
                AgentMessage("user", "  check the steak  "),
                AgentMessage("assistant", "[Context: Live]\nBattery: 80%\n[/Context]\n✧ Carolina: Steak is ready 🥩"),
                AgentMessage("assistant", "<think>internal only</think>")
            )
            val corruptedRolling = listOf(
                "• Operator: brought home a sirloin steak and gave some to...",
                "• Operator: brought home a sirloin steak and gave some to cats",
                "• Operator: asked about weather in London",
                "• Operator: set timer for pasta"
            ).joinToString("\n")

            store.save(history, turnCount = 12, rollingMemory = corruptedRolling)
            val restored = store.restore { raw -> AgentOutputSanitizer.sanitizeAgentOutput(raw, "Carolina") }

            assertNotNull(restored)
            assertEquals(12, restored!!.turnCount)
            // Blank think-only assistant turn is dropped; leaked context stripped from valid turn
            assertEquals(2, restored.conversationHistory.size)
            assertEquals("check the steak", restored.conversationHistory[0].content)
            assertEquals("Steak is ready 🥩", restored.conversationHistory[1].content)

            // Self-heal removes trailing mid-word "..." and deduplicates overlapping lines
            val memLines = restored.rollingMemory.lines()
            assertEquals(3, memLines.size)
            assertFalse(memLines.any { it.endsWith("...") })
            assertTrue(memLines.any { it.contains("weather in London") })
            assertTrue(memLines.any { it.contains("timer for pasta") })
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `AgentCheckpointStore restore handles missing and corrupt files gracefully`() {
        val missing = java.io.File(System.getProperty("java.io.tmpdir"), "nonexistent_ghost_cp_${System.nanoTime()}.json")
        assertNull(AgentCheckpointStore(missing).restore { it })

        val corrupt = java.io.File.createTempFile("ghost_checkpoint_corrupt_", ".json")
        try {
            corrupt.writeText("{not valid json")
            assertNull(AgentCheckpointStore(corrupt).restore { it })
        } finally {
            corrupt.delete()
        }
    }

    @Test
    fun `LoraManager scans valid cartridges, filters tiny or non-adapter files, and builds LoraConfig`() {
        val tempDir = java.nio.file.Files.createTempDirectory("ghost_lora_test_").toFile()
        try {
            val validText = java.io.File(tempDir, "carolina_tools_v1.tflite").apply {
                writeBytes(ByteArray(2048) { 1 })
            }
            val validAudio = java.io.File(tempDir, "gemma_audio_en.lora").apply {
                writeBytes(ByteArray(4096) { 2 })
            }
            // Should be ignored: too small, wrong extension, hidden file
            java.io.File(tempDir, "tiny.tflite").writeBytes(ByteArray(128))
            java.io.File(tempDir, "notes.txt").writeBytes(ByteArray(4096))
            java.io.File(tempDir, ".hidden.tflite").writeBytes(ByteArray(4096))

            val found = com.ghost.api.logic.LoraManager.scanDirectories(listOf(tempDir, tempDir))
            assertEquals(2, found.size)
            assertEquals("carolina_tools_v1", found[0].displayName)
            assertFalse(found[0].isAudio)
            assertEquals("gemma_audio_en", found[1].displayName)
            assertTrue(found[1].isAudio)

            assertNull(com.ghost.api.logic.LoraManager.buildLoraConfig(null, null))
            assertNull(com.ghost.api.logic.LoraManager.buildLoraConfig("  ", ""))

            val cfg = com.ghost.api.logic.LoraManager.buildLoraConfig(validText.absolutePath, validAudio.absolutePath)
            assertNotNull(cfg)
            assertEquals(validText.absolutePath, cfg!!.loraPath)
            assertEquals(validAudio.absolutePath, cfg.audioLoraPath)

            assertEquals("2.5 MB", com.ghost.api.logic.LoraManager.formatSizeMb((2.5 * 1024 * 1024).toLong()))
            assertEquals("24 MB", com.ghost.api.logic.LoraManager.formatSizeMb(24L * 1024 * 1024))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}

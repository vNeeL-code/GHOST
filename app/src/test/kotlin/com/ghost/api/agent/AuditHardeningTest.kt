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
}

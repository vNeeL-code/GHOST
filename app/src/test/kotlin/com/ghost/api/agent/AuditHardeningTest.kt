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
}

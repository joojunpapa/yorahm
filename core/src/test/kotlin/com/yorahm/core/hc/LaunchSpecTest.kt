package com.yorahm.core.hc

import com.yorahm.core.state.AgentKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LaunchSpecTest {
    @Test
    fun `defaults add nothing - plain claude`() = assertEquals("claude", LaunchSpec().line())

    @Test
    fun `everything picked - flags in a fixed order, the person's own options last`() {
        val spec = LaunchSpec(
            command = "claude-sp", model = "opus", effort = "xhigh", permissionMode = "acceptEdits",
            mcpConfigs = listOf("~/.claude/playwright-mcp.json"), telegram = true, extra = " --agent planner ",
        )
        assertEquals(
            "claude-sp --model opus --effort xhigh --permission-mode acceptEdits --mcp-config ~/.claude/playwright-mcp.json " +
                "--channels plugin:telegram@claude-plugins-official --agent planner",
            spec.line(),
        )
    }

    @Test
    fun `the session form of real sessions (13 measured 2026-12-01)`() {
        assertEquals("claude --channels plugin:telegram@claude-plugins-official", LaunchSpec(telegram = true).line())
    }

    @Test
    fun `a hand-typed line comes back as choices, the rest stays word for word (D101 양방향)`() {
        val spec = LaunchSpec.parse("claude-sp --settings '{\"a\": 1}' --model opus --agent planner --effort xhigh --channels plugin:telegram@claude-plugins-official")!!
        assertEquals(
            LaunchSpec(command = "claude-sp", model = "opus", effort = "xhigh", telegram = true, agent = "planner", extra = "--settings '{\"a\": 1}'"),
            spec,
        )
        // picking a choice afterwards keeps what was typed by hand
        assertEquals("claude-sp --model sonnet --effort xhigh --channels plugin:telegram@claude-plugins-official --agent planner --settings '{\"a\": 1}'", spec.copy(model = "sonnet").line())
    }

    @Test
    fun `every choice survives a round trip through the line`() {
        val specs = listOf(
            LaunchSpec(), LaunchSpec(telegram = true),
            LaunchSpec("claude-sp", "fable", "max", "bypassPermissions", listOf("~/.claude/a-mcp.json", "~/.claude/b-mcp.json"), true, "validator", "--verbose"),
        )
        for (s in specs) assertEquals(s, LaunchSpec.parse(s.line()), s.line())
    }

    @Test
    fun `every choice comes back out of the fields that outlive the screen, the hand-typed parts to the letter`() {
        val specs = listOf(
            LaunchSpec(), LaunchSpec("agy", "gemini-4-neon-medium", "none", "sandbox"), LaunchSpec(mcpConfigs = listOf("~/.claude/a-mcp.json"), agent = "pm"),
            // The line alone would lose the blanks at the end of what is being typed, and what stands there twice.
            LaunchSpec("claude-sp", "opus[1m]", "max", "plan", listOf("~/.claude/a-mcp.json", "~/.claude/b-mcp.json"), true, "validator", "--model  sonnet --verbose "),
        )
        for (s in specs) assertEquals(s, LaunchSpec.of(s.fields()), s.line())
    }

    @Test
    fun `an ended conversation is picked up by its own agent's command, that of a shell by none`() {
        assertEquals(
            listOf("Claude" to "claude --resume", "Codex" to "codex resume", "Antigravity" to "agy → /resume", null, null),
            AgentKind.entries.map { kind -> Resume.of(kind)?.let { it.agent to it.command } },
        )
    }

    @Test
    fun `a model with a window size in brackets is one word to the shell, not a pattern for files (D187)`() {
        val spec = LaunchSpec(model = "opus[1m]")
        assertEquals("claude --model 'opus[1m]'", spec.line())
        for (typed in listOf(spec.line(), "claude --model opus[1m]", "claude --model \"opus[1m]\"")) assertEquals(spec, LaunchSpec.parse(typed), typed)
        val dir = kotlin.io.path.createTempDirectory("model").toFile()
        java.io.File(dir, "opus1").writeText("") // what a pattern would find
        val said = ProcessBuilder("sh", "-c", "claude() { echo \"$2\"; }; ${spec.line()}").directory(dir).start().inputStream.bufferedReader().readText()
        assertEquals("opus[1m]", said.trim())
        dir.deleteRecursively()
    }

    @Test
    fun `an unknown value stays as typed instead of being dropped`() {
        assertEquals(LaunchSpec(extra = "--effort ultra --model"), LaunchSpec.parse("claude --effort ultra --model"))
        assertEquals(null, LaunchSpec.parse("FOO=1 claude"))
    }

    @Test
    fun `values outside the lists, shell words in names, or a second line are refused`() {
        assertFailsWith<IllegalArgumentException> { LaunchSpec(command = "claude; rm -rf ~") }
        assertFailsWith<IllegalArgumentException> { LaunchSpec(effort = "ultra") }
        assertFailsWith<IllegalArgumentException> { LaunchSpec(permissionMode = "yolo") }
        assertFailsWith<IllegalArgumentException> { LaunchSpec(mcpConfigs = listOf("x.json; echo")) }
        assertFailsWith<IllegalArgumentException> { LaunchSpec(extra = "a\nb") }
    }

    @Test
    fun `names a machine lists are offered only when a spec takes them (security review 2026-12-05)`() {
        assertTrue(LaunchSpec.usableAgent("reviewer") && LaunchSpec.usableAgent("team:lead"))
        assertFalse(LaunchSpec.usableAgent("a b") || LaunchSpec.usableAgent("x;rm") || LaunchSpec.usableAgent(""))
        assertTrue(LaunchSpec.usableMcp("~/.claude/mcp-tools.json"))
        assertFalse(LaunchSpec.usableMcp("~/.claude/my mcp.json") || LaunchSpec.usableMcp("~/.claude/x.json;id"))
        for (name in listOf("reviewer", "team:lead")) LaunchSpec(agent = name) // what is offered is also accepted
    }
}

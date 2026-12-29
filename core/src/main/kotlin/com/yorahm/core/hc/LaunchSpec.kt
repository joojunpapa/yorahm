package com.yorahm.core.hc

/**
 * What the new-agent window builds into the command typed into a new session's shell (D101). Model, effort and
 * permission mode go in as CLI flags: they hold for that session only — the in-app /effort·/model also save global
 * defaults (measured 2026-12-01). Values measured from `claude --help` 2.1.333. Null = leave Claude Code's default.
 */
data class LaunchSpec(
    /** The program or the person's own alias (claude-sp) — typed into an interactive shell, so .bashrc aliases work. */
    val command: String = "claude",
    val model: String? = null,
    val effort: String? = null,
    val permissionMode: String? = null,
    /** MCP config files on that machine, as listed there (~/.claude/…). */
    val mcpConfigs: List<String> = emptyList(),
    val telegram: Boolean = false,
    /** A persona: ~/.claude/agents or the project's .claude/agents (D101). */
    val agent: String? = null,
    /** Typed by the person and added as is: their own flags (--settings …). */
    val extra: String = "",
) {
    init {
        require(COMMAND.matches(command)) { "not a command name: $command" }
        model?.let { require(MODEL.matches(it)) { "not a model: $it" } }
        effort?.let {
            require(
                it in EFFORTS ||
                    (command == "codex" && it in CODEX_EFFORTS) ||
                    (command == "agy" && it in AGY_EFFORTS),
            ) { "not an effort: $it" }
        }
        permissionMode?.let {
            require(
                it in PERMISSION_MODES ||
                    (command == "codex" && it == "approveForMe") ||
                    (command == "agy" && it in AGY_MODES),
            ) { "not a permission mode: $it" }
        }
        mcpConfigs.forEach { require(MCP.matches(it)) { "not an MCP config file: $it" } }
        agent?.let { require(NAME.matches(it)) { "not an agent: $it" } }
        require('\n' !in extra) { "one line only" }
    }

    /** The line typed into the shell. A leading ~/ stays unquoted so the shell expands it. */
    fun line(): String = buildList {
        add(command)
        if (command == "codex") add("--no-daemon")
        model?.let { add("--model"); add(if ('[' in it) "'$it'" else it) } // to a shell [1m] is a pattern: it looks for files, and zsh stops there
        when (command) {
            "codex" -> {
                effort?.let { add("-c"); add("model_reasoning_effort=$it") }
                if (permissionMode == "approveForMe") add("--approve-for-me")
            }
            "agy" -> {
                effort?.let { add("--effort"); add(it) }
                when (permissionMode) {
                    "accept-edits", "auto", "plan" -> { add("--mode"); add(permissionMode) }
                    "dangerously-skip-permissions" -> add("--dangerously-skip-permissions")
                    "sandbox" -> add("--sandbox")
                }
            }
            else -> {
                effort?.let { add("--effort"); add(it) }
                permissionMode?.let { add("--permission-mode"); add(it) }
            }
        }
        if (mcpConfigs.isNotEmpty()) { add("--mcp-config"); mcpConfigs.forEach { add(it) } }
        if (telegram) { add("--channels"); add(TELEGRAM) }
        agent?.let { add("--agent"); add(it) }
        extra.trim().takeIf { it.isNotEmpty() }?.let(::add)
    }.joinToString(" ")

    /** What Android can keep of it while a screen is made anew: plain values and no others. [of] puts them together again. */
    fun fields(): List<String?> = listOf(command, model, effort, permissionMode, agent, extra, "telegram".takeIf { telegram }) + mcpConfigs

    companion object {
        fun of(fields: List<String?>) = LaunchSpec(
            command = fields[0]!!, model = fields[1], effort = fields[2], permissionMode = fields[3], agent = fields[4], extra = fields[5]!!,
            telegram = fields[6] != null, mcpConfigs = fields.drop(7).map { it!! },
        )

        /** Least to most capable, by Claude Code's own descriptions (2026-12-02 — see Pickers.byCapability). */
        val MODELS = listOf("haiku", "sonnet", "opus", "fable")
        val EFFORTS = listOf("low", "medium", "high", "xhigh", "max")
        val CODEX_EFFORTS = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")
        /** Values measured from `agy --help` 1.5.32 (D236). */
        val AGY_EFFORTS = listOf("none", "low", "medium", "high", "xhigh", "max")
        /** Execution modes and permission flags measured from `agy --help` 1.5.32 (D236). */
        val AGY_MODES = listOf("auto", "accept-edits", "plan", "sandbox", "dangerously-skip-permissions")
        val PERMISSION_MODES = listOf("manual", "acceptEdits", "plan", "auto", "dontAsk", "bypassPermissions")
        const val TELEGRAM = "plugin:telegram@claude-plugins-official"

        private val COMMAND = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
        private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}")

        /**
         * Whether a persona or MCP file a machine listed can go into a spec. The lists come from that machine (a
         * cloned repo's .claude/agents may name one 「a b」), and a chip for a name the spec refuses crashed the app
         * when pressed (security review 2026-12-05) — such names are not offered.
         */
        fun usableModel(name: String) = MODEL.matches(name)
        fun usableAgent(name: String) = NAME.matches(name)
        fun usableMcp(path: String) = MCP.matches(path)
        private val TOKEN = Regex("""'[^']*'|"(?:[^"\\]|\\.)*"|\S+""")

        /**
         * A line typed by hand back into choices (D101, both ways): the first word is the command, flags the window
         * knows become its choices, everything else stays — word for word — in [extra], so picking a choice afterwards
         * keeps it. null when the first word is not a command name (then the line is used as typed).
         */
        fun parse(line: String): LaunchSpec? {
            val words = TOKEN.findAll(line.trim()).map { it.value }.toMutableList()
            val command = words.removeFirstOrNull()?.takeIf { COMMAND.matches(it) } ?: return null
            var spec = LaunchSpec(command)
            val rest = mutableListOf<String>()
            var i = 0
            fun next(): String? = words.getOrNull(i + 1)
            while (i < words.size) {
                val w = words[i]
                val v = next()
                when {
                    command == "codex" && w == "--no-daemon" -> Unit
                    command == "codex" && w == "--approve-for-me" -> spec = spec.copy(permissionMode = "approveForMe")
                    command == "codex" && w in listOf("-c", "--config") &&
                        v?.startsWith("model_reasoning_effort=") == true &&
                        v.substringAfter('=').trim('"', '\'') in CODEX_EFFORTS -> {
                        spec = spec.copy(effort = v.substringAfter('=').trim('"', '\''))
                        i++
                    }
                    command == "agy" && w == "--mode" && v in listOf("accept-edits", "auto", "plan") -> {
                        spec = spec.copy(permissionMode = v)
                        i++
                    }
                    command == "agy" && w == "--dangerously-skip-permissions" -> spec = spec.copy(permissionMode = "dangerously-skip-permissions")
                    command == "agy" && w == "--sandbox" -> spec = spec.copy(permissionMode = "sandbox")
                    command == "agy" && w == "--effort" && v in AGY_EFFORTS -> {
                        spec = spec.copy(effort = v)
                        i++
                    }
                    w == "--model" && v != null && MODEL.matches(v.trim('\'', '"')) -> { spec = spec.copy(model = v.trim('\'', '"')); i++ }
                    w == "--effort" && v in EFFORTS -> { spec = spec.copy(effort = v); i++ }
                    w == "--permission-mode" && v in PERMISSION_MODES -> { spec = spec.copy(permissionMode = v); i++ }
                    w == "--agent" && v != null && NAME.matches(v) -> { spec = spec.copy(agent = v); i++ }
                    w == "--channels" && v == TELEGRAM -> { spec = spec.copy(telegram = true); i++ }
                    w == "--mcp-config" && v != null && MCP.matches(v) -> {
                        val files = words.drop(i + 1).takeWhile { MCP.matches(it) }
                        spec = spec.copy(mcpConfigs = spec.mcpConfigs + files); i += files.size
                    }
                    else -> rest += w
                }
                i++
            }
            return spec.copy(extra = rest.joinToString(" "))
        }
        private val MODEL = Regex("[A-Za-z0-9][A-Za-z0-9._\\[\\]-]{0,63}")
        private val MCP = Regex("~?[A-Za-z0-9._/-]{1,200}\\.json")
    }
}

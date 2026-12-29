package com.yorahm.core.system

/**
 * Yorahm's own session system (D254) as it stands on a machine: one Python file, for one that has neither hc nor the Herdr TUI and whose person has
 * asked for it. Each session there is a process of it, and it is the command `yorahm` that the person and the agents there type. It goes with its
 * comments, because it is the person's to read; it is not one of the helpers that are sent with each call, but has some of them in it.
 */
object OwnProgram {
    private const val CORE = "/com/yorahm/core"

    /** What a session runs. */
    private val session = listOf("$CORE/system/own/screen.py", "$CORE/system/own/session.py")

    /** This system's adapter, on what every system's leans on. */
    internal val adapter = listOf("", "_records", "_here", "_stays", "_acts").map { "$CORE/system/yorahm$it.py" }

    /** What the command is made of: the adapter, how the phone reads an agent's screen, and its own. */
    private val command = listOf("$CORE/hc/common.py", "$CORE/hc/programs.py", "$CORE/system/system.py", "$CORE/system/spoken.py") + adapter +
        listOf("replies", "session", "claude_home", "claude_screen", "claude_box", "agent_box", "codex_home", "agent_front", "shell_run", "words").map { "$CORE/hc/$it.py" } +
        listOf("talks", "words", "again", "family", "settings", "window", "command").map { "$CORE/system/own/$it.py" }

    val text: String by lazy {
        val first = HEAD + session.joinToString("\n\n", transform = ::read) + BEGINS
        // Behind as many empty lines the text has the numbers that its lines have in the file: a fault names them.
        first + "\"\\n\" * ${first.count { it == '\n' }} + r'''" + command.joinToString("\n\n", transform = ::read) + ENDS
    }

    /** The number of this file: an older one is brought up to date with it, a newer one is left as it is ([OwnReply.version]). */
    val version: String by lazy { requireNotNull(Regex("(?m)^VERSION, PROGRAM = \"([0-9.]+)\"").find(text)).groupValues[1] }

    private fun read(part: String) = requireNotNull(OwnProgram::class.java.getResourceAsStream(part)) { "$part missing" }.use { it.readBytes().decodeToString() }

    private val HEAD = """
        #!/usr/bin/env python3
        # This file is Yorahm's. Its app has put it here because you asked it to, and can take it away again: it keeps the terminals in which your
        # coding agents run, so that you can see and use them from your phone too. Each session is a small process of its own (yorahm … hold y.…),
        # with a socket and a note beside this file. It opens no port, and writes down nothing of what you type or see. The command is yorahm, or
        # this file's own name; with the word help it says what it can.

    """.trimIndent() + "\n"

    /** A session never comes this far. It would have to compile all of this, and keep it. */
    private val BEGINS = """


        # The command yorahm, for whoever is at the machine, person or agent, with the files by which the phone reads what stands in front of an agent
        # and types there. All of it is one text that only the command compiles.
        if __name__ == "__main__":
            exec(compile(
    """.trimIndent()

    private const val ENDS = "''', __file__, \"exec\"), {\"__name__\": \"yorahm\", \"__file__\": __file__})\n"
}

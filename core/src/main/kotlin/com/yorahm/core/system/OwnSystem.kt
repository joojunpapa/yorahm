package com.yorahm.core.system

import com.yorahm.core.hc.RemotePython

private const val CORE = "/com/yorahm/core"
private const val OWN = "$CORE/system/own"
private val screen = listOf("replies", "session", "claude_home", "claude_screen", "claude_box", "agent_box", "codex_home", "agent_front")
    .map { "$CORE/hc/$it.py" }
private val knowledge = listOf(RemotePython.PROGRAMS, "$CORE/system/spoken.py") + OwnProgram.adapter.take(2)
private val acts = knowledge + OwnProgram.adapter.drop(2)

object OwnSystem : ListedSystem("yorahm", "y", Adapter(
    reads = OwnProgram.adapter.take(1),
    knows = knowledge,
    lists = acts,
    here = listOf("$CORE/system/yorahm_present.py"),
    presses = acts,
    messages = acts + "$OWN/talks.py",
    launches = acts,
    extraCan = setOf(Can.AGAIN),
), streamParts = screen + "$OWN/talks.py") {
    override fun again(terminal: String): String = OwnCommands.again(terminal)
}

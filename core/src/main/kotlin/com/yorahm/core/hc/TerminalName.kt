package com.yorahm.core.hc

/**
 * The name of a terminal on its own machine (`t5`, `t1m`), in whatever session system. Commands take it as it is, so nothing else may
 * pass for one. The list of sessions goes by the same rule ([com.yorahm.core.state.usableAddress]): what it shows no command refuses.
 */
internal object TerminalName {
    const val RULE = "[a-z0-9][a-z0-9._-]{0,31}"
    private val whole = Regex(RULE)

    /** Which session system it belongs to ([SessionSystem.letter]): `h` for `h.term_1`, "" for hc's `t5`. */
    fun letterOf(name: String): String = if (name.getOrNull(1) == '.') name.take(1) else ""

    fun isOne(name: String): Boolean = whole.matches(name)
}

/** The name of a terminal and whose it is: what a command for it is made with ([com.yorahm.core.system.SessionSystems.terminal]). */
internal class Terminal(private val name: String, val system: SessionSystem) {
    override fun toString() = name
}

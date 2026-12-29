package com.yorahm.core.system

/**
 * What the phone can do with a session, or with the session system that keeps it, each thing by itself: one system shows its terminals and lets
 * nobody type there, another has no way to end a session from outside. [word] = what the system calls it (`can` in its lines, [SystemInfo.can]).
 * Which sessions there are, and whose, is not among these: that much every system tells.
 */
enum class Can(val word: String) {
    /** What stands on the terminal. */
    READ("read"),

    /** Words, as one paste, and Enter behind them. A system that can type can do both, but to a program that nobody knows only keys go. */
    WORDS("type"),
    KEYS("type"),

    /** A new session, with the command for it. */
    START("start"),
    END("kill"),

    /** One that has ended is taken off the list. Without this it leaves by itself. */
    REMOVE("remove"),

    /** A word is kept with a session: where on a desk it wants to stand, or which conversation is its. */
    LABEL("label"),

    /** One that was cut off, as by a restart of the machine, is opened once more, with its conversation. */
    AGAIN("again"),

    /** The sessions of other machines are passed on. Without this only its own can ring while the app is closed. */
    RELAY("relay");

    companion object {
        val ALL: Set<Can> = entries.toSet()

        /** With hc a session does not outlive its machine's restart, and there is nothing to open again. */
        val HC: Set<Can> = ALL - AGAIN

        fun of(words: Collection<String>): Set<Can> = entries.filterTo(mutableSetOf()) { it.word in words }

        /**
         * What is left where each of [these] has a say: never more than any of them has in it. And nothing is typed without a look at the terminal
         * first, words do not go in without the Enter behind them, and a new session is of no use without its command.
         */
        fun allowed(vararg these: Set<Can>): Set<Can> {
            val left = ALL.filterTo(mutableSetOf()) { can -> these.all { can in it } }
            if (READ !in left) left -= KEYS
            if (KEYS !in left) left -= WORDS
            if (WORDS !in left) left -= START
            return left
        }
    }
}

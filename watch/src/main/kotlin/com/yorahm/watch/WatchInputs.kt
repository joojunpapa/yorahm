package com.yorahm.watch

/**
 * D241: what a running watch is built from — the machines and their settings, the key, the background toggles. Leaving the
 * settings reconnects every machine only when one of these changed; a display setting (a preview switch, the
 * theme) closes the settings at once instead of leaving the list and usage empty while every link comes back.
 */
data class WatchInputs(val config: WatchConfig, val privateKey: String, val toggles: Toggles) {
    override fun toString() = "WatchInputs(config=$config, toggles=$toggles)" // never print the key

    enum class Next {
        STAY, RECONNECT,
        /** As RECONNECT, once what is on its way over the connections that are there has arrived. */
        LATER,
        /** There is no machine to go to any more, or no key: as before the first set-up. */
        SET_UP,
    }

    companion object {
        /**
         * What follows when the settings are left, by whatever way. [running] = what the connections were built from that are there, and not the settings as they
         * were when somebody opened them: pairing and Save keep what they change at once, and whoever went Back then had the old addresses until the app ended.
         * [going] = a message with files, or something else, is on its way (D268).
         */
        fun leaving(running: WatchInputs?, now: WatchInputs?, going: Boolean): Next = when {
            now == null -> Next.SET_UP
            now == running -> Next.STAY
            going -> Next.LATER
            else -> Next.RECONNECT
        }
    }
}

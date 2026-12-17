package com.yorahm.watch

/**
 * D241: what a running watch is built from — the machines and their settings, the key, the background toggles. The
 * settings' Apply reconnects every machine only when one of these changed; a display setting (a preview switch, the
 * theme) closes the settings at once instead of leaving the list and usage empty while every link comes back.
 */
data class WatchInputs(val config: WatchConfig, val privateKey: String, val toggles: Toggles) {
    override fun toString() = "WatchInputs(config=$config, toggles=$toggles)" // never print the key

    companion object {
        fun reconnect(before: WatchInputs?, after: WatchInputs?): Boolean = before != after
    }
}

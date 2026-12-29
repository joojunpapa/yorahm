package com.yorahm.core.hc

import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * A session that the phone has started, while its agent is not there yet: that can want an update, a login or a yes to the folder first
 * (D199, D236), so its start is followed. The machine writes [ticket] on the terminal ahead of the command (launch.py). What an earlier
 * start has left there is not taken for this one.
 */
data class LaunchTicket(val program: Program, val command: String, val ticket: String, val startedAt: Long) {
    /** The programs whose start is followed, by the word that is [typed] for them. Any other counts as there once it is typed. */
    enum class Program(internal val typed: String) {
        CODEX("codex"), AGY("agy");

        /** Where the phone keeps the ticket of the session at [address]. */
        fun key(address: String) = "${typed}Launch/$address"
    }

    /** What the phone keeps: a start goes on while the app is closed. */
    fun kept(): String = buildJsonObject {
        put("command", command)
        put("ticket", ticket)
        put("startedAt", startedAt)
    }.toString()

    companion object {
        /** A day later nobody waits for it any more, and its terminal's name may be another session's. */
        private const val GOOD_FOR_MS = 24 * 60 * 60 * 1_000L

        private val COMMAND = Regex("([a-z]+)(?:[ \\t]+[^\\r\\n\\u0000]+)?")

        /** Null where the start of what [command] calls is not followed, or where it is no single line. */
        fun of(command: String, nowMs: Long): LaunchTicket? {
            val typed = COMMAND.matchEntire(command)?.groupValues?.get(1)
            val program = Program.entries.firstOrNull { it.typed == typed } ?: return null
            return LaunchTicket(program, command, UUID.randomUUID().toString().replace("-", ""), nowMs)
        }

        /** From what the phone has [kept]; null once it is of no use any more. */
        fun read(program: Program, kept: String, nowMs: Long): LaunchTicket? = runCatching {
            val entry = Json.parseToJsonElement(kept).jsonObject.mapValues { it.value.jsonPrimitive }
            LaunchTicket(program, entry.getValue("command").content, entry.getValue("ticket").content, entry.getValue("startedAt").long)
        }.getOrNull()?.takeUnless { nowMs - it.startedAt > GOOD_FOR_MS }
    }
}

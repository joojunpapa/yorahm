package com.yorahm.core.system

import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.RemoteCommand
import com.yorahm.core.hc.RemotePython
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.hc.Terminal
import com.yorahm.core.hc.TerminalName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The session systems that the phone knows, in the order in which a new session goes to the first of them that a machine has. Which of them it
 * has the machine says itself ([here]); until then the first one is taken to be there.
 */
class SessionSystems(val all: List<SessionSystem>) {
    init {
        require(all.isNotEmpty() && all.distinctBy { it.letter }.size == all.size && all.distinctBy { it.name }.size == all.size) { "two of one name, or none" }
    }

    /** The one that has the terminal of this [name], which begins with its letter. Null: the phone does not know it, or that is no name at all. */
    fun find(name: String): SessionSystem? = if (TerminalName.isOne(name)) all.find { it.letter == TerminalName.letterOf(name) } else null

    /** The same for a command. Nothing goes to a terminal whose system is not known. */
    internal fun terminal(name: String): Terminal = Terminal(name, requireNotNull(find(name)) { "not a terminal: $name" })

    /** Asks a machine which of them it has (system/here.py). It answers in one line ([found]). */
    val here: String by lazy {
        val adapters = all.flatMap { it.adapter.here }.distinct().toTypedArray()
        RemoteCommand.untilStdinCloses(RemotePython(SessionSystems::class.java, *RemotePython.COMMON, *adapters, "here.py").command())
    }

    /** Those that are there by this [line], also one that gives no answer: it has sessions all the same. Null: the line is no answer to [here]. */
    fun found(line: String): List<SessionSystem>? = try {
        val said = (Json.parseToJsonElement(line) as? JsonObject)?.get("systems") as? JsonArray
        val names = said?.map { ((it as? JsonObject)?.get("system") as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }
        if (names == null || null in names) null else all.filter { it.name in names }
    } catch (_: IllegalArgumentException) { // SerializationException is one
        null
    }

    companion object {
        /** Those of the app. */
        val KNOWN = SessionSystems(listOf(HcSystem, OwnSystem))
    }
}

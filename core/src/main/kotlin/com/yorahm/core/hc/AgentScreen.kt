package com.yorahm.core.hc

import com.yorahm.core.transcript.Prompt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * What stands in front on a Codex or Antigravity terminal, as the session's machine makes it out (agent_front.py Front; Claude
 * Code's dialogs are [QuestionScreen] and [ApprovalScreen]). The app has no reading of its own for these: what it shows is what
 * the machine holds every message and key against.
 */
data class AgentScreen(
    /** The terminal's lines for what waits for keys. */
    val text: String,
    /** Which dialog that is and exactly how, to go back with a key for it. */
    val dialog: String,
    /** A menu, a dialog or a page waits for keys and has no buttons of its own here. */
    val menu: Boolean,
    /** What it asks to do, for Allow and Deny. */
    val request: Prompt.Request? = null,
    /** It asks something of which a part may be missing here: nothing says yes to it from the phone (D181). */
    val hidden: Boolean = false,
    val picker: CodexPicker? = null,
) {
    companion object {
        /** Null in a reply about anything else. */
        internal fun of(o: JsonObject): AgentScreen? {
            fun text(name: String) = (o[name] as? JsonPrimitive)?.content
            fun flag(name: String) = (o[name] as? JsonPrimitive)?.booleanOrNull
            val dialog = text("dialog") ?: return null
            return AgentScreen(
                text = text("text") ?: return null, dialog = dialog, menu = flag("menu") ?: return null,
                request = (o["asks"] as? JsonObject)?.let { request(it, (o["turn"] as? JsonPrimitive)?.longOrNull ?: return@let null, dialog) },
                hidden = flag("hidden") == true,
                picker = (o["picker"] as? JsonObject)?.let(CodexPicker::of),
            )
        }

        private fun request(o: JsonObject, turn: Long, dialog: String): Prompt.Request? {
            fun text(name: String) = (o[name] as? JsonPrimitive)?.content
            val act = Prompt.Request.Act.entries.firstOrNull { it.name.equals(text("kind"), ignoreCase = true) } ?: return null
            return Prompt.Request(turn, dialog, act, text("what") ?: return null, text("folder"), text("reason"), text("rights"), text("who"), (o["choices"] as? JsonArray)?.map { (it as JsonPrimitive).content }.orEmpty())
        }
    }
}

/**
 * A list Codex offers its models in, or the efforts of one. [rows] = those it shows at once, eight at most, [at] = the one with
 * the cursor; [above] and [below] = there are more.
 */
data class CodexPicker(val heading: String, val rows: List<String>, val at: Int, val above: Boolean = false, val below: Boolean = false) {
    data class Option(val raw: String, val label: String, val detail: String?, val selected: Boolean)

    val reasoning get() = heading != MODELS

    /** The one in use is marked; where none is and the whole list shows, the one Codex begins on is meant. */
    val options: List<Option> by lazy {
        val labels = rows.map { it.split(COLUMNS, limit = 2) }
        val marked = labels.any { it.first().endsWith(CURRENT) }
        rows.mapIndexed { i, raw ->
            val label = labels[i].first()
            Option(raw, label, labels[i].getOrNull(1), if (marked) label.endsWith(CURRENT) else i == at && !above && !below)
        }
    }

    /** The keys that bring the next row over or under the ones it shows into sight. */
    fun further(down: Boolean): List<String> = if (down) List(rows.size - at) { "down" } else List(at + 1) { "up" }

    companion object {
        private const val MODELS = "Select Model and Effort"
        private const val CURRENT = "(current)"
        private val COLUMNS = Regex("\\s{2,}")

        internal fun of(o: JsonObject): CodexPicker? {
            fun flag(name: String) = (o[name] as? JsonPrimitive)?.booleanOrNull == true
            val rows = (o["rows"] as? JsonArray)?.map { (it as JsonPrimitive).content } ?: return null
            val at = (o["at"] as? JsonPrimitive)?.intOrNull?.takeIf { it in rows.indices } ?: return null
            return CodexPicker((o["heading"] as? JsonPrimitive)?.content ?: return null, rows, at, flag("above"), flag("below"))
        }
    }
}

package com.yorahm.core.hc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * What the phone does to a session (D17 send · D25 / commands · D18 answer buttons and key pad · D23 stop · D98 new,
 * kill, rm), run by actions.py on the session's own machine. Terminal names and key names are checked here; free text
 * travels base64 ([RemotePython]).
 */
object ActionCommands {
    private val helper = RemotePython("actions.py", ActionCommands::class.java)
    private val TERMINAL = Regex("[a-z0-9][a-z0-9._-]{0,31}")
    // s = 「use this session only」 in Claude Code's /model·/effort pickers (D103); not on the key pad.
    private val KEY = Regex("esc|enter|tab|up|down|left|right|space|backspace|ctrl\\+u|[1-9]|s")
    private val KIND = Regex("[a-z]{1,20}")
    private val START_TICKET = Regex("[a-f0-9]{32}")

    /**
     * Keys for a menu the app cannot turn into buttons (D104 — shown only while one is on screen). No ctrl+c: twice
     * in a row ends Claude Code — stopping is [stop].
     */
    val PAD = listOf("up", "down", "space", "enter", "esc")

    fun send(terminal: String, text: String): String {
        require(text.isNotEmpty())
        return helper.command("send", t(terminal), RemotePython.b64(text))
    }

    /** D233: files already on the machine ([paths]) and words, pasted apart as a person would, then Enter. */
    fun sendFiles(terminal: String, paths: List<String>, text: String): String {
        require(paths.isNotEmpty() && paths.all { it.startsWith("/") && '\n' !in it })
        val json = JsonArray(paths.map { kotlinx.serialization.json.JsonPrimitive(it) }).toString()
        return helper.command("send_files", t(terminal), RemotePython.b64(json), if (text.isBlank()) "-" else RemotePython.b64(text))
    }

    fun keys(terminal: String, keys: List<String>): String = helper.command("keys", t(terminal), *k(keys))

    /** A / command that starts no turn — /model, /effort (D103): fast as keys when the input box is empty. */
    fun command(terminal: String, command: String): String {
        require(SlashCommands.BARE.matches(command)) { "not a / command: $command" }
        return helper.command("command", t(terminal), RemotePython.b64(command))
    }

    /** Keys for a dialog, pressed only if the session still shows it — same [turn] and [kind] (a race guard). */
    fun answer(terminal: String, turn: Int, kind: String, keys: List<String>): String {
        require(KIND.matches(kind))
        return helper.command("answer", t(terminal), turn, kind, *k(keys))
    }

    /**
     * D173: a question answered in the person's own words — [key] = its 「Type something」 row — with the same guard as
     * [answer]. The row is one line and Enter answers, so line breaks become spaces.
     */
    fun answerText(terminal: String, turn: Int, kind: String, key: String, text: String): String {
        require(KIND.matches(kind))
        val line = text.trim().replace(Regex("\\s*\\R\\s*"), " ")
        require(line.isNotEmpty())
        return helper.command("answer_text", t(terminal), turn, kind, *k(listOf(key)), RemotePython.b64(line))
    }

    /** Stop, then empty the input box Claude Code refills with the stopped prompt ([clear] presses of ctrl+u). */
    fun stop(terminal: String, clear: Int): String {
        require(clear in 0..200)
        return helper.command("stop", t(terminal), clear)
    }

    fun kill(terminal: String, alsoRemove: Boolean): String = helper.command("kill", t(terminal), if (alsoRemove) 1 else 0)

    fun rm(terminal: String): String = helper.command("rm", t(terminal))

    /** Personas for --agent on that machine: global, plus the project's own when [project] is given (D101). */
    fun agents(project: String?): String =
        helper.command("agents", project?.takeIf { it.isNotBlank() && '/' !in it }?.let(RemotePython::b64) ?: "-")

    /** D24: paths in [folder] holding [query], for an @ mention in the input box. */
    fun files(folder: String, query: String): String {
        require(folder.startsWith("/")) { "not an absolute folder: $folder" }
        return helper.command("files", RemotePython.b64(folder), RemotePython.b64(query))
    }

    /** / names a session in [folder] can use besides the built-ins: skills and commands, plugins' included (D119). */
    fun commands(folder: String?): String =
        helper.command("commands", folder?.takeIf { it.startsWith("/") }?.let(RemotePython::b64) ?: "-")

    /** The weekly usage cache on that machine (D29). */
    fun usage(): String = helper.command("usage")

    /**
     * D144 · D159: the app's skills on that machine ([AppSkills]) — `status` (are they there, with these texts),
     * `install` (writes only ~/.claude/skills/<name>/SKILL.md of those names) or `remove` (those files and folders).
     */
    fun skill(action: String, skills: Map<String, String> = emptyMap()): String {
        require(action in setOf("status", "install", "remove")) { "not a skill action: $action" }
        val texts = JsonObject(skills.mapValues { JsonPrimitive(it.value) }).toString()
        return helper.command("skill", action, if (skills.isEmpty()) "-" else RemotePython.b64(texts))
    }

    /** MCP config files in that machine's ~/.claude, for the new-agent window (D101). */
    fun mcps(): String = helper.command("mcps")

    /** The terminal screen — a question dialog is only there until answered ([QuestionScreen]). */
    fun codexAnswer(terminal: String, turn: Int, expected: String, allow: Boolean): String =
        helper.command("codex_answer", t(terminal), turn, RemotePython.b64(expected), if (allow) "yes" else "no")

    fun codexPick(terminal: String, heading: String, choice: String): String =
        helper.command("codex_pick", t(terminal), RemotePython.b64(heading), RemotePython.b64(choice))

    fun codexKeys(terminal: String, keys: List<String>): String =
        helper.command("codex_keys", t(terminal), *k(keys))

    fun codexCommand(terminal: String, command: String): String =
        helper.command("codex_command", t(terminal), RemotePython.b64(command))

    fun codexStartup(terminal: String, ticket: String): String =
        helper.command("codex_startup", t(terminal), startTicket(ticket))

    fun restartCodex(terminal: String, previous: String, ticket: String, command: String): String =
        helper.command("codex_restart", t(terminal), startTicket(previous), startTicket(ticket), RemotePython.b64(command))

    fun agyAnswer(terminal: String, turn: Int, expected: String, allow: Boolean): String =
        helper.command("agy_answer", t(terminal), turn, RemotePython.b64(expected), if (allow) "yes" else "no")

    fun agyStartup(terminal: String, ticket: String): String =
        helper.command("agy_startup", t(terminal), startTicket(ticket))

    fun restartAgy(terminal: String, previous: String, ticket: String, command: String): String =
        helper.command("agy_restart", t(terminal), startTicket(previous), startTicket(ticket), RemotePython.b64(command))

    fun agyCommand(terminal: String, command: String): String =
        helper.command("agy_command", t(terminal), RemotePython.b64(command))

    fun read(terminal: String, history: Int = 0): String {
        require(history in 0..500)
        return if (history == 0) helper.command("read", t(terminal)) else helper.command("read", t(terminal), history)
    }

    /** D98: [project] names the session (lower-cased) and the folder; [folder] null = find it. */
    fun create(project: String, folder: String?, command: String, bases: List<String> = emptyList(), ticket: String? = null): String {
        require(project.isNotBlank() && '/' !in project && project.length <= 32) { "not a project name: $project" }
        require(command.isNotBlank())
        val args = mutableListOf<Any>(RemotePython.b64(project), folder?.takeIf { it.isNotBlank() }?.let(RemotePython::b64) ?: "-", RemotePython.b64(command))
        if (bases.isNotEmpty() || ticket != null) args += if (bases.isEmpty()) "-" else RemotePython.b64(paths(bases))
        if (ticket != null) args += startTicket(ticket)
        return helper.command("new", *args.toTypedArray())
    }

    /** D126: folders for the new-session window; [bases] empty = guessed on that machine from its sessions. */
    fun folders(bases: List<String>): String =
        helper.command("folders", if (bases.isEmpty()) "-" else RemotePython.b64(paths(bases)))

    private fun paths(list: List<String>): String {
        require(list.all { it.startsWith("/") && '\u0000' !in it }) { "not absolute paths: $list" }
        return kotlinx.serialization.json.JsonArray(list.map { kotlinx.serialization.json.JsonPrimitive(it) }).toString()
    }

    private fun t(terminal: String) = terminal.also { require(TERMINAL.matches(it)) { "not a terminal: $it" } }

    private fun startTicket(ticket: String) = ticket.also { require(START_TICKET.matches(it)) }

    private fun k(keys: List<String>): Array<String> {
        require(keys.isNotEmpty() && keys.all { KEY.matches(it) }) { "not keys: $keys" }
        return keys.toTypedArray()
    }
}

/** What actions.py said. [why]: changed (the dialog moved on) · exists (new: reused) · no-folder · two-folders · hc's error kind. */
data class ActionResult(
    val ok: Boolean, val why: String?, val address: String?, val folders: List<String>, val text: String? = null,
    val files: List<String> = emptyList(),
    val usage: WeekUsage? = null,
    /** D126: each base folder and the folders under it (null = missing or unreadable there). */
    val bases: Map<String, List<String>?> = emptyMap(),
    val home: String? = null,
    /** D144 skill: on that machine at all, and the same text as the app's. */
    val installed: Boolean = false,
    val current: Boolean = false,
    val startup: String? = null,
    val version: String? = null,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(output: String): ActionResult = try {
            val o = output.lineSequence().map { it.trim() }.last { it.startsWith("{") }.let { json.parseToJsonElement(it) as JsonObject }
            ActionResult(
                ok = (o["ok"] as? JsonPrimitive)?.booleanOrNull == true,
                why = (o["why"] as? JsonPrimitive)?.content,
                address = (o["address"] as? JsonPrimitive)?.content,
                folders = (o["folders"] as? JsonArray)?.map { (it as JsonPrimitive).content }.orEmpty(),
                text = (o["text"] as? JsonPrimitive)?.content,
                files = (o["files"] as? JsonArray)?.map { (it as JsonPrimitive).content }.orEmpty(),
                usage = (o["usage"] as? JsonObject)?.let { u ->
                    val pct = (u["used_percentage"] as? JsonPrimitive)?.content?.toDoubleOrNull()
                    val resets = (u["resets_at"] as? JsonPrimitive)?.content?.toLongOrNull()
                    val asof = (u["asof"] as? JsonPrimitive)?.content?.toLongOrNull()
                    if (pct != null && asof != null) WeekUsage(pct.toInt(), resets, asof) else null
                },
                bases = (o["bases"] as? JsonObject)?.mapValues { (_, v) -> (v as? JsonArray)?.map { (it as JsonPrimitive).content } }.orEmpty(),
                home = (o["home"] as? JsonPrimitive)?.content,
                installed = (o["installed"] as? JsonPrimitive)?.booleanOrNull == true,
                current = (o["current"] as? JsonPrimitive)?.booleanOrNull == true,
                startup = (o["startup"] as? JsonPrimitive)?.content,
                version = (o["version"] as? JsonPrimitive)?.content,
            )
        } catch (e: RuntimeException) {
            ActionResult(false, "output", null, emptyList())
        }
    }
}

/**
 * The weekly (all models) usage the status line caches per machine (D29 — setup-token sees only this). [asOfSec] =
 * that machine's last reply: the freshest of the machines is the one to show (hcl's rule).
 */
data class WeekUsage(val percent: Int, val resetsAtSec: Long?, val asOfSec: Long)

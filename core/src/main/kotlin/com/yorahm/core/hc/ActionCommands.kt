package com.yorahm.core.hc

import com.yorahm.core.state.Session
import com.yorahm.core.system.Adapter
import com.yorahm.core.system.SessionSystems
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

private val pickerHeads = setOf("Select model", "Effort", "Switch Model", "Set Effort", "Switch model?")
private val pickerFoot = Regex("Keyboard:.*enter Select|to use this session only|Enter to confirm.*Esc to cancel")

private fun pickerFrame(screen: String): String {
    val lines = screen.split('\n').map(String::trimEnd)
    val top = lines.indexOfLast { it.trim() in pickerHeads }.coerceAtLeast(0)
    val end = (top + 1 until lines.size).firstOrNull { pickerFoot.containsMatchIn(lines[it]) }?.plus(1) ?: lines.size
    return lines.subList(top, end).joinToString("\n").trimEnd()
}

/** [command] with whom its key is for, as far as the phone knows: the program in front of [session], its conversation, and the picker on the [screen] that it goes by. */
fun withKeyTarget(command: String, session: Session?, screen: String? = null): String {
    val sha = screen?.let { java.security.MessageDigest.getInstance("SHA-256").digest(pickerFrame(it).encodeToByteArray()).joinToString("") { byte -> "%02x".format(byte) } }
    val fields = mapOf("name" to session?.foreground?.let(::JsonPrimitive), "pid" to session?.foregroundPid?.let(::JsonPrimitive), "start" to session?.foregroundStart?.let(::JsonPrimitive),
        "conversation" to session?.conversation?.id?.let(::JsonPrimitive), "screen" to sha?.let(::JsonPrimitive)).mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
    return if (fields.isEmpty()) command else command + " to:" + RemotePython.b64(JsonObject(fields).toString())
}

/**
 * What the phone does to a session (D17 send · D25 / commands · D18 answer buttons and key pad · D23 stop · D98 new,
 * kill, rm), run on the session's own machine by the Python files next to this class. Terminal names and key names are checked
 * here; free text travels base64 ([RemotePython]). With each command go the files that know the session system of its terminal, and of no
 * other ([SessionSystems.terminal]); what asks none goes without. What types throws [CannotThere] where the phone does not know yet how to.
 */
open class ActionCommands(private val systems: SessionSystems) {
    /** For all the session systems that the app knows. */
    companion object : ActionCommands(SessionSystems.KNOWN) {
        // A command is sent with its own file and those that this one leans on, no more: a terminal is read every 1.5 s while someone
        // watches it, and every 150 ms while a list opens. All that a file leans on stands before it (CommandPartsTest).
        private fun parts(needs: (Adapter) -> List<String>?, vararg files: String) =
            SystemScripts(ActionCommands::class.java, needs,
                *listOf("replies.py", "session.py", *files, "entry.py").map { "/com/yorahm/core/hc/$it" }.toTypedArray(),
                replies = Adapter::actionReplies)
        private val plainKeys = parts(Adapter::presses, "press.py", "keys.py")
        private val stopping = parts(Adapter::stops, "claude_home.py", "claude_screen.py", "claude_box.py",
            "agent_box.py", "codex_home.py", "agent_front.py", "press.py", "stop.py")
        private val ending = parts(Adapter::presses, "press.py", "ending.py")
        private val claudeScreen = parts(Adapter::reads, "claude_screen.py")
        private val claudeDialogParts = arrayOf("claude_home.py", "claude_screen.py", "claude_box.py", "press.py", "claude_dialogs.py")
        private val claudeDialogs = parts(Adapter::presses, *claudeDialogParts)
        private val claudeText = parts(Adapter::answers, "claude_home.py", "claude_screen.py", "press.py", "claude_answer.py")
        private val agentFront = parts(Adapter::knows, "agent_box.py", "codex_home.py", "agent_front.py")
        private val agentDialogs = parts(Adapter::presses, "press.py", "agent_box.py", "codex_home.py", "agent_front.py", "agent_dialogs.py")
        private val talk = parts(Adapter::messages, "claude_home.py", "claude_screen.py", "claude_box.py", "press.py", "claude_dialogs.py", "agent_box.py", "codex_home.py", "agent_front.py", "shell_run.py", "words.py", "talk.py")
        private val launch = parts(Adapter::launches, "bases.py", "agent_box.py", "press.py", "shell_run.py", "launch.py")
        private val machine = parts(Adapter::lists, "bases.py", "machine.py")

        // s = 「use this session only」 in Claude Code's /model·/effort pickers (D103); not on the key pad.
        private val KEY = Regex("esc|enter|tab|up|down|left|right|space|backspace|ctrl\\+u|[1-9]|s")
        private val KIND = Regex("[a-z]{1,20}|-")
        private val DIALOG = Regex("[0-9a-f]{16}\\.[0-9a-f]{16}")
        private val START_TICKET = Regex("[a-f0-9]{32}")

        /**
         * Keys for a menu the app cannot turn into buttons (D104 — shown only while one is on screen). No ctrl+c: twice
         * in a row ends Claude Code — stopping is [stop].
         */
        val PAD = listOf("up", "down", "space", "enter", "esc")
    }

    fun send(terminal: String, text: String): String {
        require(text.isNotEmpty())
        return talk.command("send", t(terminal), RemotePython.b64(text))
    }

    /** D233: files already on the machine ([paths]) and words, pasted apart as a person would, then Enter. */
    fun sendFiles(terminal: String, paths: List<String>, text: String): String {
        require(paths.isNotEmpty() && paths.all { it.startsWith("/") && '\n' !in it })
        val json = JsonArray(paths.map { kotlinx.serialization.json.JsonPrimitive(it) }).toString()
        return talk.command("send_files", t(terminal), RemotePython.b64(json), if (text.isBlank()) "-" else RemotePython.b64(text))
    }

    /** The app's own steps through a picker it has just opened. */
    fun keys(terminal: String, keys: List<String>): String = plainKeys.command("keys", t(terminal), *k(keys))

    /** A key of the pad over a menu, pressed only while one is open there: OK and Pick only over [dialog], the one the phone shows. */
    fun menuKey(terminal: String, dialog: String?, key: String): String =
        claudeDialogs.command("menu_key", t(terminal), dialog?.let(::dialog) ?: "-", *k(listOf(key)))

    /** A / command that starts no turn — /model, /effort (D103): fast as keys when the input box is empty. */
    fun command(terminal: String, command: String): String {
        require(SlashCommands.BARE.matches(command)) { "not a / command: $command" }
        return talk.command("command", t(terminal), RemotePython.b64(command))
    }

    /**
     * Allow or deny a tool (D18): the machine presses only while the session still waits for [asked], in hc's words — the
     * phone shows no more of it — and for Allow only if the first choice there is a plain 「Yes」 (D253).
     */
    fun permit(terminal: String, turn: Long, asked: String, allow: Boolean): String =
        claudeDialogs.command("permit", t(terminal), turn, RemotePython.b64(asked), if (allow) "yes" else "no")

    /**
     * A choice of a dialog by its number, pressed only while the terminal still shows the dialog the phone does: same
     * [turn] and [kind], and the same [dialog] as came with the screen it was read from ([TerminalScreen]) — a
     * several-question dialog moves on to its next question without a new turn (D253). [words] = the number of its row for
     * words of one's own, where a number would be typed. [typed] = the words the phone has answered this dialog with so far:
     * a cancel puts them into Claude Code's input box, and the machine takes them out again. [asked] = for a permission, hc's line about
     * what it is for ([Prompt.Permission.asked]): a helper's request can take its place within the same turn.
     */
    fun choose(terminal: String, turn: Long, kind: String, dialog: String, key: String, words: String?, typed: List<String> = emptyList(), asked: String? = null): String {
        require(key.length == 1 && key[0].isDigit() && key != words)
        return claudeDialogs.command("choose", t(terminal), turn, kind(kind), dialog(dialog), *k(listOf(key)), words?.let { row(it) } ?: "-", *(if (asked == null) typed(typed) else arrayOf<Any>(RemotePython.b64(JsonArray(typed.map(::JsonPrimitive)).toString()), RemotePython.b64(asked))))
    }

    /** A key for a dialog that names none of its choices — cancel, the key pad — with the same guard, and [typed], as [choose]. */
    fun answer(terminal: String, turn: Long, kind: String, dialog: String, key: String, typed: List<String> = emptyList()): String {
        require(!key.first().isDigit()) { "a number is a choice: choose" }
        return claudeDialogs.command("answer", t(terminal), turn, kind(kind), dialog(dialog), *k(listOf(key)), *typed(typed))
    }

    /**
     * D173: a dialog answered in the person's own words, through its row for them, [words] (「Type something」) — with the
     * same guard as [choose]. The row is one line and Enter answers, so line breaks become spaces.
     */
    fun answerText(terminal: String, turn: Long, kind: String, dialog: String, words: String, text: String): String {
        val line = text.trim().replace(Regex("\\s*\\R\\s*"), " ")
        require(line.isNotEmpty())
        return claudeText.command("answer_text", t(terminal), turn, kind(kind), dialog(dialog), row(words), RemotePython.b64(line))
    }

    private fun kind(kind: String) = kind.also { require(KIND.matches(it)) { "not a kind: $it" } }

    private fun dialog(dialog: String) = dialog.also { require(DIALOG.matches(it)) { "not a dialog: $it" } }

    private fun typed(words: List<String>): Array<String> =
        if (words.isEmpty()) emptyArray() else arrayOf(RemotePython.b64(JsonArray(words.map(::JsonPrimitive)).toString()))

    private fun row(number: String) = number.also { require(it.length == 1 && it[0] in '1'..'9') { "not a row: $it" } }

    /** Stop, then empty the input box Claude Code refills with the stopped prompt ([clear] presses of ctrl+u). */
    fun stop(terminal: String, clear: Int): String {
        require(clear in 0..200)
        return stopping.command("stop", t(terminal), clear)
    }

    fun kill(terminal: String, alsoRemove: Boolean): String = ending.command("kill", t(terminal), if (alsoRemove) 1 else 0)

    fun rm(terminal: String): String = ending.command("rm", t(terminal))

    /** Personas for --agent on that machine: global, plus the project's own when [project] is given (D101). */
    fun agents(project: String?): String =
        machine.alone.command("agents", project?.takeIf { it.isNotBlank() && '/' !in it }?.let(RemotePython::b64) ?: "-")

    /** D24: paths in [folder] holding [query], for an @ mention in the input box. */
    fun files(folder: String, query: String): String {
        require(folder.startsWith("/")) { "not an absolute folder: $folder" }
        return machine.alone.command("files", RemotePython.b64(folder), RemotePython.b64(query))
    }

    /** / names a session in [folder] can use besides the built-ins: skills and commands, plugins' included (D119). */
    fun commands(folder: String?): String =
        machine.alone.command("commands", folder?.takeIf { it.startsWith("/") }?.let(RemotePython::b64) ?: "-")

    /** The weekly usage cache on that machine (D29). */
    fun usage(): String = machine.alone.command("usage")

    /**
     * D144 · D159: the app's skills on that machine ([AppSkills]) — `status` (are they there, with these texts),
     * `install` (writes only ~/.claude/skills/<name>/SKILL.md of those names) or `remove` (those files and folders).
     */
    fun skill(action: String, skills: Map<String, String> = emptyMap()): String {
        require(action in setOf("status", "install", "remove")) { "not a skill action: $action" }
        val texts = JsonObject(skills.mapValues { JsonPrimitive(it.value) }).toString()
        return machine.alone.command("skill", action, if (skills.isEmpty()) "-" else RemotePython.b64(texts))
    }

    /** MCP config files in that machine's ~/.claude, for the new-agent window (D101). */
    fun mcps(): String = machine.alone.command("mcps")

    /** What stands in front of a Codex or Antigravity session ([AgentScreen]). */
    fun look(terminal: String): String = agentFront.command("look", t(terminal))

    /** Allow or Deny for the request that [look] gave with [dialog], and for no other. */
    fun codexAnswer(terminal: String, dialog: String, allow: Boolean): String =
        agentDialogs.command("codex_answer", t(terminal), dialog(dialog), if (allow) "yes" else "no")

    /** One of the terminal's own choices for that request ([Prompt.Request.choices]), in its words. */
    fun codexAnswer(terminal: String, dialog: String, choice: String): String =
        agentDialogs.command("codex_answer", t(terminal), dialog(dialog), "pick", RemotePython.b64(choice))

    fun codexPick(terminal: String, heading: String, choice: String): String =
        agentDialogs.command("codex_pick", t(terminal), RemotePython.b64(heading), RemotePython.b64(choice))

    /**
     * The pad over what [look] showed: OK and Pick only over [dialog] and over nothing that may be missing a part, no Cancel
     * where Esc makes a choice, and nothing where the input box has the keys.
     */
    fun codexKeys(terminal: String, dialog: String?, keys: List<String>): String =
        agentDialogs.command("codex_keys", t(terminal), dialog?.let(::dialog) ?: "-", *k(keys))

    fun codexCommand(terminal: String, command: String): String =
        talk.command("codex_command", t(terminal), RemotePython.b64(command))

    fun codexStartup(terminal: String, ticket: String): String =
        launch.command("codex_startup", t(terminal), startTicket(ticket))

    fun restartCodex(terminal: String, previous: String, ticket: String, command: String): String =
        launch.command("codex_restart", t(terminal), startTicket(previous), startTicket(ticket), RemotePython.b64(command))

    fun agyAnswer(terminal: String, dialog: String, allow: Boolean): String =
        agentDialogs.command("agy_answer", t(terminal), dialog(dialog), if (allow) "yes" else "no")

    fun agyAnswer(terminal: String, dialog: String, choice: String): String =
        agentDialogs.command("agy_answer", t(terminal), dialog(dialog), "pick", RemotePython.b64(choice))

    fun agyKeys(terminal: String, dialog: String?, keys: List<String>): String =
        agentDialogs.command("agy_keys", t(terminal), dialog?.let(::dialog) ?: "-", *k(keys))

    fun agyStartup(terminal: String, ticket: String): String =
        launch.command("agy_startup", t(terminal), startTicket(ticket))

    fun restartAgy(terminal: String, previous: String, ticket: String, command: String): String =
        launch.command("agy_restart", t(terminal), startTicket(previous), startTicket(ticket), RemotePython.b64(command))

    fun agyCommand(terminal: String, command: String): String =
        talk.command("agy_command", t(terminal), RemotePython.b64(command))

    /** The terminal screen — a question dialog is only there until answered ([QuestionScreen]). */
    fun read(terminal: String, history: Int = 0): String {
        require(history in 0..500)
        return if (history == 0) claudeScreen.command("read", t(terminal)) else claudeScreen.command("read", t(terminal), history)
    }

    /** D98: a new session of [system]. [project] names it (lower-cased) and the folder; [folder] null = find it. */
    fun create(system: SessionSystem, project: String, folder: String?, command: String, bases: List<String> = emptyList(), ticket: String? = null): String {
        require(project.isNotBlank() && '/' !in project && project.length <= 32) { "not a project name: $project" }
        require(command.isNotBlank())
        val args = mutableListOf<Any>(RemotePython.b64(project), folder?.takeIf { it.isNotBlank() }?.let(RemotePython::b64) ?: "-", RemotePython.b64(command))
        if (bases.isNotEmpty() || ticket != null) args += if (bases.isEmpty()) "-" else RemotePython.b64(paths(bases))
        if (ticket != null) args += startTicket(ticket)
        return launch.of(system).command("new", *args.toTypedArray())
    }

    /** D126: folders for the new-session window: where the sessions of [system] work, and under [bases], which are guessed from those when empty. */
    fun folders(system: SessionSystem, bases: List<String>): String =
        machine.of(system).command("folders", if (bases.isEmpty()) "-" else RemotePython.b64(paths(bases)))

    private fun paths(list: List<String>): String {
        require(list.all { it.startsWith("/") && '\u0000' !in it }) { "not absolute paths: $list" }
        return kotlinx.serialization.json.JsonArray(list.map { kotlinx.serialization.json.JsonPrimitive(it) }).toString()
    }

    private fun t(terminal: String) = systems.terminal(terminal)

    private fun startTicket(ticket: String) = ticket.also { require(START_TICKET.matches(it)) }

    private fun k(keys: List<String>): Array<String> {
        require(keys.isNotEmpty() && keys.all { KEY.matches(it) }) { "not keys: $keys" }
        return keys.toTypedArray()
    }
}

/**
 * What came of it on the machine. [why]: changed (the dialog moved on; stale = a request of Codex or Antigravity did) · draft (words
 * unsent at the terminal would take the key) · not-yes (Allow: the first choice there is no plain 「Yes」, [screen] says what
 * is) · no-cancel (Esc makes a choice there) · hidden (OK: a part of what is asked may be missing) · menu (one is open,
 * [screen] or [agent] likewise) · unconfirmed (typed, perhaps into something else; sent, and nothing began) · exists (new:
 * reused) · no-folder · two-folders · no-system (new: the machine has none) · cannot (the phone does not know yet how to type there) · hc's
 * error kind.
 */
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
    val dialog: String? = null,
    /** What stands in front of a Codex or Antigravity session, in the reply to [ActionCommands.look] or with why = menu. */
    val agent: AgentScreen? = null,
    val left: Boolean = false,
    /** Adapter or helper explanation, shown to the person when why = cannot. */
    val message: String? = null,
    val typed: Boolean? = null,
) {
    val screen: TerminalScreen? get() = if (text != null && dialog != null) TerminalScreen(text, dialog) else null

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
                dialog = (o["dialog"] as? JsonPrimitive)?.content,
                agent = AgentScreen.of(o),
                left = (o["left"] as? JsonPrimitive)?.booleanOrNull == true,
                typed = (o["typed"] as? JsonPrimitive)?.booleanOrNull,
                message = (o["message"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                    ?: ((o["hc"] as? JsonObject)?.get("error") as? JsonObject)?.let { (it["message"] as? JsonPrimitive)?.content }?.takeIf { it.isNotBlank() },
            )
        } catch (e: RuntimeException) {
            ActionResult(false, "output", null, emptyList())
        }
    }
}

/**
 * A terminal's screen, and [dialog] = which dialog stands on it and exactly how, as the machine makes it out
 * (claude_screen.py dialog_id). It goes back with every key for that dialog, so what the phone shows is what is answered.
 */
data class TerminalScreen(val text: String, val dialog: String)

/**
 * The weekly (all models) usage the status line caches per machine (D29 — setup-token sees only this). [asOfSec] =
 * that machine's last reply: the freshest of the machines is the one to show (hcl's rule).
 */
data class WeekUsage(val percent: Int, val resetsAtSec: Long?, val asOfSec: Long)

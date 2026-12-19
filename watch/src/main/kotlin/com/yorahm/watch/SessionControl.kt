package com.yorahm.watch

import com.yorahm.core.hc.ActionCommands
import com.yorahm.core.hc.AgyPickers
import com.yorahm.core.hc.AppSkills
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.Pickers
import com.yorahm.core.hc.QuestionScreen
import com.yorahm.core.hc.WeekUsage
import com.yorahm.core.state.ownerOf
import com.yorahm.core.transcript.TranscriptParser
import com.yorahm.core.transcript.TranscriptCommands
import com.yorahm.core.transcript.HelperLine
import com.yorahm.core.transcript.Prompt
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.hc.HcCommands
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import com.yorahm.ssh.SshConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What the phone does to sessions (D17·D18·D23·D25·D98), on the machine that owns each one, over the supervisor's
 * live connection. Addresses are `<machine>/tN` (D19); the machine's own hc gets the bare `tN`.
 */
class SessionControl(private val connection: suspend (host: String) -> SshConnection?) {
    suspend fun send(address: String, text: String) = on(address) { ActionCommands.send(it, text) }

    /** D233: uploaded files and words, as a person pastes them (see actions.py send_files). */
    suspend fun sendFiles(address: String, paths: List<String>, text: String) = on(address) { ActionCommands.sendFiles(it, paths, text) }

    suspend fun screen(address: String): String? =
        on(address) { ActionCommands.read(it, history = 120) }.text

    suspend fun codexScreen(address: String): String? =
        on(address) { ActionCommands.read(it) }.text

    suspend fun codexAnswer(address: String, prompt: Prompt.Permission, allow: Boolean) =
        on(address) { ActionCommands.codexAnswer(it, prompt.turn, prompt.what, allow) }

    suspend fun codexPick(address: String, heading: String, choice: String) =
        on(address) { ActionCommands.codexPick(it, heading, choice) }

    suspend fun codexKeys(address: String, keys: List<String>) =
        on(address) { ActionCommands.codexKeys(it, keys) }

    suspend fun codexCommand(address: String, command: String) =
        on(address) { ActionCommands.codexCommand(it, command) }

    suspend fun codexStartup(address: String, ticket: String) =
        on(address) { ActionCommands.codexStartup(it, ticket) }

    suspend fun restartCodex(address: String, previous: String, ticket: String, command: String) =
        on(address) { ActionCommands.restartCodex(it, previous, ticket, command) }

    suspend fun linkCodexConversation(address: String): ActionResult =
        on(address, CodexTranscript::link)

    suspend fun codexPage(address: String, known: String?, start: Long, end: Long = -1): CodexTranscript.Page? =
        codexExec(ownerOf(address), CodexTranscript.page(address.substringAfter('/'), known, start, end))?.let(CodexTranscript::parse)

    suspend fun codexUsage(host: String, terminals: List<String>): CodexTranscript.AccountUsageBatch? = try {
        withTimeoutOrNull(18_000) {
            val command = HcCommands.untilStdinCloses(CodexTranscript.accountUsage(terminals))
            connection(host)?.lines(command)?.firstOrNull()?.let(CodexTranscript::parseAccountUsage)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun codexModels(host: String): List<CodexTranscript.Model> =
        codexExec(host, CodexTranscript.models())?.let(CodexTranscript::parseModels).orEmpty()

    suspend fun agyScreen(address: String): String? =
        on(address) { ActionCommands.read(it) }.text

    suspend fun agyAnswer(address: String, prompt: Prompt.Permission, allow: Boolean) =
        on(address) { ActionCommands.agyAnswer(it, prompt.turn, prompt.what, allow) }

    suspend fun agyStartup(address: String, ticket: String) =
        on(address) { ActionCommands.agyStartup(it, ticket) }

    suspend fun restartAgy(address: String, previous: String, ticket: String, command: String) =
        on(address) { ActionCommands.restartAgy(it, previous, ticket, command) }

    suspend fun agyPage(address: String, known: String?, start: Long, end: Long = -1): AgyTranscript.Page? =
        codexExec(ownerOf(address), AgyTranscript.page(address.substringAfter('/'), known, start, end))?.let(AgyTranscript::parse)

    suspend fun agyUsage(host: String, terminals: List<String>): AgyTranscript.AccountUsageBatch? = try {
        withTimeoutOrNull(20_000) {
            val command = HcCommands.untilStdinCloses(AgyTranscript.accountUsage(terminals))
            connection(host)?.lines(command)?.firstOrNull()?.let(AgyTranscript::parseAccountUsage)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun agyModels(host: String): List<AgyTranscript.Model> =
        codexExec(host, AgyTranscript.models())?.let(AgyTranscript::parseModels).orEmpty()

    /** D240: reads the open agy session's /model picker (options, current model, efforts) then closes it with Esc. */
    suspend fun agyModelMenu(address: String): AgyPickers.ModelMenu? = inAgyPicker(address) {
        if (!openAgyPicker(address, "/model").ok) return@inAgyPicker null
        awaitScreen(address) { AgyPickers.modelMenu(it) }
    }

    /**
     * D240: one agy picker at a time, and none left open. Two opens close together typed the second `/model` into
     * the first picker's search (measured 2026-12-17); a read cancelled between its open and its esc (the dialog
     * closed) left the picker on the terminal. The closing runs even when cancelled.
     */
    private val agyPicker = Mutex()

    /** A picker this app opened and has not seen closed (guarded by [agyPicker]). */
    private var agyPickerUp = false

    /** True while this app is driving an agy `/model` or `/effort` picker on the terminal (D240). */
    fun isAgyPickerRunning(): Boolean = agyPicker.isLocked

    private suspend fun <T> inAgyPicker(address: String, body: suspend () -> T): T = agyPicker.withLock {
        try {
            body()
        } finally {
            if (agyPickerUp) withContext(NonCancellable) { closeAgyPicker(address) }
            agyPickerUp = false
        }
    }

    /** Counted as up before it is sent: cancelled mid-send, the open may still reach the terminal. */
    private suspend fun openAgyPicker(address: String, command: String): ActionResult {
        agyPickerUp = true
        return on(address) { ActionCommands.agyCommand(it, command) }.also { if (!it.ok) agyPickerUp = false }
    }

    /** Esc once the picker shows (it may still be drawing after a cancelled open), then wait for it to go. */
    private suspend fun closeAgyPicker(address: String) {
        fun up(screen: String) = AgyPickers.modelMenu(screen) != null || AgyPickers.effortMenu(screen) != null
        awaitScreen(address) { s -> true.takeIf { up(s) } } ?: return
        keys(address, listOf("esc"))
        awaitScreen(address) { s -> true.takeIf { !up(s) } }
    }

    /** D240: picks a model in agy's /model menu (updates host global default as warned in the dialog). */
    suspend fun setAgyModel(address: String, label: String): ActionResult = inAgyPicker(address) {
        val opened = openAgyPicker(address, "/model")
        if (!opened.ok) return@inAgyPicker opened
        val moves = awaitScreen(address) { screen ->
            AgyPickers.modelMenu(screen)?.let { m ->
                m.options.indexOfFirst { it.label == label }.takeIf { it >= 0 }
                    ?.let { AgyPickers.moves(m.cursor, it, "up", "down") }
            }
        } ?: return@inAgyPicker ActionResult(false, "picker", null, emptyList())
        val sent = keys(address, moves)
        if (!sent.ok) return@inAgyPicker sent
        val closed = awaitScreen(address) { s -> true.takeIf { AgyPickers.modelMenu(s) == null } }
        if (closed != null) agyPickerUp = false
        if (closed != null) ActionResult(true, null, null, emptyList()) else ActionResult(false, "unconfirmed", null, emptyList())
    }

    /** D240: picks an effort level in agy's /effort menu (updates host global default as warned in the dialog). */
    suspend fun setAgyEffort(address: String, level: String): ActionResult = inAgyPicker(address) {
        val opened = openAgyPicker(address, "/effort")
        if (!opened.ok) return@inAgyPicker opened
        val moves = awaitScreen(address) { screen ->
            AgyPickers.effortMenu(screen)?.let { m ->
                m.levels.indexOf(level).takeIf { it >= 0 }
                    ?.let { AgyPickers.moves(m.cursor, it, "left", "right") }
            }
        } ?: return@inAgyPicker ActionResult(false, "picker", null, emptyList())
        val sent = keys(address, moves)
        if (!sent.ok) return@inAgyPicker sent
        val closed = awaitScreen(address) { s -> true.takeIf { AgyPickers.effortMenu(s) == null } }
        if (closed != null) agyPickerUp = false
        if (closed != null) ActionResult(true, null, null, emptyList()) else ActionResult(false, "unconfirmed", null, emptyList())
    }

    private suspend fun codexExec(host: String, command: String): String? = try {
        connection(host)?.exec(command)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }


    suspend fun keys(address: String, keys: List<String>) = on(address) { ActionCommands.keys(it, keys) }

    /** D119 C: a bare / command typed as keys — refused (why = input·menu) rather than typed after someone's words. */
    suspend fun command(address: String, command: String) = on(address) { ActionCommands.command(it, command) }

    /** D24: files in the session's folder for an @ mention (empty when it cannot be reached). */
    suspend fun files(address: String, folder: String, query: String): List<String> =
        on(address) { ActionCommands.files(folder, query) }.files

    /** D119: the session machine's skills and commands for the / suggestions (empty when it cannot be reached). */
    suspend fun commands(address: String, folder: String?): List<String> =
        on(address) { ActionCommands.commands(folder) }.files

    suspend fun answer(address: String, prompt: Prompt, keys: List<String>) =
        on(address) { ActionCommands.answer(it, prompt.turn, prompt.kind, keys) }

    /** D173: a question answered in the person's words, through its 「Type something」 row [key]. */
    suspend fun answerText(address: String, prompt: Prompt, key: String, text: String) =
        on(address) { ActionCommands.answerText(it, prompt.turn, prompt.kind, key, text) }

    suspend fun stop(address: String, clear: Int) = on(address) { ActionCommands.stop(it, clear) }

    suspend fun kill(address: String, alsoRemove: Boolean) = on(address) { ActionCommands.kill(it, alsoRemove) }

    suspend fun rm(address: String) = on(address) { ActionCommands.rm(it) }

    /**
     * D14: a phone file up to the session's machine, into ~/yorahm-files/<session>/ — outside the project (git stays
     * clean) and outside hc's own file folder (hc rm would delete it, and it renames Korean names). Returns the
     * absolute path, or null when the machine is not up. D245: the folder takes the product's name (it was
     * ~/sct-files until 2026-12-18; what is there stays, older messages name it).
     */
    suspend fun upload(address: String, sessionName: String?, fileName: String, input: java.io.InputStream): String? {
        // The picker is another app: while it is open this app is in the background and only the background machine stays connected
        // (D47). Coming back, the other machines reconnect within seconds — wait for them instead of failing.
        val c = connectionWithin(ownerOf(address), RECONNECT_WAIT_MS) ?: return null
        val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        return runCatching { c.upload("$UPLOAD_DIR/${safeName(sessionName ?: address.substringAfter('/'))}/$stamp-${safeName(fileName)}", input) }.getOrNull()
    }

    /** D113: a file's size on the session's machine; null when it cannot be reached or there is no such file. */
    suspend fun size(address: String, remotePath: String): Long? =
        connection(ownerOf(address))?.let { c -> runCatching { c.size(remotePath) }.getOrNull() }

    /** D113: a piece of a file, for thumbnails; null on any failure. */
    suspend fun readRange(address: String, remotePath: String, offset: Long, length: Int): ByteArray? =
        connection(ownerOf(address))?.let { c -> runCatching { c.readRange(remotePath, offset, length) }.getOrNull() }

    /**
     * D14: a file of the session's machine to the phone; null = not up or failed, [TooLarge] passes through. [max] is
     * enforced while copying, whatever size the machine reported.
     */
    suspend fun download(address: String, remotePath: String, output: java.io.OutputStream, max: Long = MAX_DOWNLOAD): Long? {
        val c = connection(ownerOf(address)) ?: return null
        return try {
            c.download(remotePath, output, max)
        } catch (e: com.yorahm.ssh.TooLarge) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** D29: the freshest weekly usage among [hosts] (each machine caches its own; the latest reply wins, like hcl). */
    suspend fun weekUsage(hosts: List<String>): WeekUsage? =
        hosts.mapNotNull { exec(it, ActionCommands.usage()).usage }.maxByOrNull { it.asOfSec }

    /** Personas on [host] (global + [project]'s own) for the new-agent window (D101). */
    suspend fun agents(host: String, project: String?): List<String> = exec(host, ActionCommands.agents(project)).files

    /** MCP config files on [host] for the new-agent window (D101); empty when it cannot be reached. */
    suspend fun mcps(host: String): List<String> = exec(host, ActionCommands.mcps()).files

    /** D103: the models the session's /model picker offers (opened, read, closed with Esc — Esc keeps the model). */
    suspend fun models(address: String): Pickers.ModelMenu? {
        if (!on(address) { ActionCommands.command(it, "/model") }.ok) return null
        val menu = awaitScreen(address) { Pickers.modelMenu(it) }
        keys(address, listOf("esc"))
        return menu
    }

    /** D103: effort for this session only — arrows on the /effort picker, then s; checked by the line it prints. */
    suspend fun setEffort(address: String, level: String): ActionResult {
        val target = Pickers.EFFORTS.indexOf(level).also { require(it >= 0) }
        return throughPicker(address, "/effort", { Pickers.effortConfirmations(it, level) }) { screen ->
            Pickers.effortCursor(screen)?.let { Pickers.moves(it, target, "left", "right") }
        }
    }

    /** D103: model for this session only — arrows on the /model picker, then s. [label] as the picker lists it. */
    suspend fun setModel(address: String, label: String, shownAs: String): ActionResult =
        throughPicker(address, "/model", { Pickers.modelConfirmations(it, shownAs) }) { screen ->
            Pickers.modelMenu(screen)?.let { m -> m.options.indexOfFirst { it.label == label }.takeIf { it >= 0 }?.let { Pickers.moves(m.cursor, it, "up", "down") } }
        }

    /**
     * Opens a picker, works out the keys from what is on screen, presses them, and counts the confirmation line before
     * and after — an old line from an earlier change must not pass for this one. Anything unexpected: Esc (= cancel).
     */
    private suspend fun throughPicker(address: String, open: String, confirmations: (String) -> Int, plan: (String) -> List<String>?): ActionResult {
        // Counted on the screen alone (120 rows): right after a change `hc read --lines` took 2.5 s, the screen 0.06 s
        // (measured 2026-12-02); the new line lands just above the input box, on screen.
        val before = on(address) { ActionCommands.read(it) }.text?.let(confirmations) ?: return OFFLINE
        val sent = on(address) { ActionCommands.command(it, open) }
        if (!sent.ok) return sent
        val keys = awaitScreen(address, plan)
        if (keys == null) {
            keys(address, listOf("esc"))
            return ActionResult(false, "picker", null, emptyList())
        }
        keys(address, keys)
        // Done, or Claude Code asks once more before switching models (why = confirm, text = its warning): the
        // person answers that in the app — [confirmSwitch].
        val outcome = awaitScreen(address) { screen ->
            if (confirmations(screen) > before) ActionResult(true, null, null, emptyList())
            else Pickers.switchConfirm(screen)?.let { ActionResult(false, "confirm", null, emptyList(), text = it) }
        }
        return outcome ?: ActionResult(false, "unconfirmed", null, emptyList())
    }

    /**
     * Answers the 「Switch model?」 warning [setModel] stopped at. Yes = its first choice, checked by the line the
     * switch prints; no = Esc, then Esc again for the picker it goes back to. Pressed only while the warning is
     * still on screen.
     */
    suspend fun confirmSwitch(address: String, shownAs: String, yes: Boolean): ActionResult {
        val screen = on(address) { ActionCommands.read(it) }.text ?: return OFFLINE
        if (Pickers.switchConfirm(screen) == null) return ActionResult(false, "changed", null, emptyList())
        if (!yes) {
            keys(address, listOf("esc"))
            awaitScreen(address) { s -> true.takeIf { Pickers.switchConfirm(s) == null } }
            return keys(address, listOf("esc"))
        }
        val before = Pickers.modelConfirmations(screen, shownAs)
        keys(address, listOf("1"))
        val done = awaitScreen(address) { s -> true.takeIf { Pickers.modelConfirmations(s, shownAs) > before } }
        return if (done != null) ActionResult(true, null, null, emptyList()) else ActionResult(false, "unconfirmed", null, emptyList())
    }

    /**
     * Reads the screen until [ready] gives a value, for at most [PICKER_WAIT_MS]. A fixed wait (1.2 s, twice per
     * change) was most of the time left once the open itself got fast; a read takes ~60 ms.
     */
    private suspend fun <T> awaitScreen(address: String, ready: (String) -> T?): T? {
        var waited = 0L
        while (true) {
            on(address) { ActionCommands.read(it) }.text?.let(ready)?.let { return it }
            if (waited >= PICKER_WAIT_MS) return null
            delay(POLL_MS); waited += POLL_MS
        }
    }

    /**
     * D124: the opening line of the session's last answer, for the done alert. From its own machine when that is
     * linked, else through [relay] (the watching machine reaches it by the same name). Null on any failure — the alert
     * then stays as it was.
     */
    suspend fun lastAnswer(address: String, relay: String?): String? {
        val owner = ownerOf(address)
        val direct = connection(owner)
        val out = runCatching {
            val command = TranscriptCommands.last(address.substringAfter('/'))
            when {
                direct != null -> direct.exec(command)
                relay != null && relay != owner -> connection(relay)?.exec(TranscriptCommands.via(owner, command))
                else -> null
            }
        }.getOrNull() ?: return null
        return (out.lineSequence().firstOrNull { it.isNotBlank() }?.let(TranscriptParser::parse) as? HelperLine.Last)?.text
    }

    /** D104: a menu waits for keys on the session's terminal; null when the screen cannot be read. [Menu.sideways] = D119 D. */
    suspend fun menuOnScreen(address: String): Menu? = on(address) { ActionCommands.read(it) }.text?.let { Menu.of(it) }

    /** [text] = the menu's lines while one is open (D127), shown above the key pad. */
    data class Menu(val open: Boolean, val sideways: Boolean, val text: String? = null) {
        companion object {
            /** The menu on [screen]; [open] is given when the helper has just refused a send over it. */
            fun of(screen: String, open: Boolean = QuestionScreen.menuOnScreen(screen)) =
                Menu(open, QuestionScreen.arrowsOnScreen(screen), if (open) QuestionScreen.menuText(screen) else null)
        }
    }

    /** The question dialog on the session's screen; null when the screen could not be read. */
    suspend fun question(address: String): QuestionScreen? =
        on(address) { ActionCommands.read(it) }.text?.let(QuestionScreen::parse)

    /** D98. The result's address comes back as `<host>/tN`, ready to open. */
    suspend fun create(host: String, project: String, folder: String?, command: String, bases: List<String> = emptyList(), ticket: String? = null): ActionResult {
        val r = exec(host, ActionCommands.create(project, folder, command, bases, ticket))
        return r.copy(address = r.address?.let { "$host/$it" })
    }

    /** D126: the new-session window's folders on [host] — where its sessions work, and under each base folder. */
    suspend fun folders(host: String, bases: List<String>): Folders? =
        exec(host, ActionCommands.folders(bases)).takeIf { it.ok }?.let { Folders(it.folders, it.bases, it.home) }

    /**
     * D144 · D159: the app's skills on [host] — [action] = status, install or remove; null when it cannot be reached.
     * Settings asks once, as it opens — often just as the app comes back and the machines other than the background
     * one are still reconnecting (2026-12-06: one machine showed "could not check" while the others answered).
     */
    suspend fun skill(host: String, action: String): SkillState? =
        exec(host, ActionCommands.skill(action, if (action == "remove") emptyMap() else AppSkills.ALL), RECONNECT_WAIT_MS)
            .takeIf { it.ok }?.let { SkillState(it.installed, it.current) }

    data class SkillState(val installed: Boolean, val current: Boolean)

    /** [bases] keeps the order the machine gave (most used first); a null list = that base folder is not there. */
    data class Folders(val used: List<String>, val bases: Map<String, List<String>?>, val home: String?)

    private suspend fun connectionWithin(host: String, waitMs: Long): SshConnection? {
        var waited = 0L
        while (true) {
            connection(host)?.let { return it }
            if (waited >= waitMs) return null
            delay(500); waited += 500
        }
    }

    private suspend fun on(address: String, build: (terminal: String) -> String) =
        exec(ownerOf(address), build(address.substringAfter('/')))

    /** [waitMs] = how long to wait for the machine's connection; 0 = fail at once when it is not up. */
    private suspend fun exec(host: String, command: String, waitMs: Long = 0): ActionResult {
        val c = connectionWithin(host, waitMs) ?: return OFFLINE
        return try {
            ActionResult.parse(c.exec(command))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            OFFLINE
        }
    }

    private companion object {
        val OFFLINE = ActionResult(false, "offline", null, emptyList())
        /** D245: where phone files go on a machine, under the login's home. */
        const val UPLOAD_DIR = "yorahm-files"
        const val PICKER_WAIT_MS = 4_000L
        const val POLL_MS = 150L
        const val MAX_DOWNLOAD = 100L * 1024 * 1024 // D14
        const val RECONNECT_WAIT_MS = 15_000L

        /** A file or folder name kept as typed (Korean included) minus what breaks a path or a shell line. */
        fun safeName(name: String): String =
            name.replace(Regex("[/\\\\\\u0000-\\u001f'\"`$]"), "_").trim().trimStart('.').ifEmpty { "file" }.take(120)
    }
}

package com.yorahm.core.system

import com.yorahm.core.hc.RemoteCommand
import com.yorahm.core.hc.RemotePython
import com.yorahm.core.hc.TerminalName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * What the phone sends for Yorahm's own session system (D254), beside what every system is asked: to put it on a machine, once its person has
 * said so, to bring it up to date and to take it away (own/setup.py), to open a session again that was cut off (own/again.py), and to listen to
 * its sessions (stream.py).
 */
object OwnCommands {
    private const val CORE = "/com/yorahm/core"
    private const val LETTER = "y"
    internal val VERSION = Regex("[0-9]{1,9}(\\.[0-9]{1,9}){0,7}")
    internal val OWN_ID = Regex("y\\.[a-z0-9]{8}")

    /** This system's adapter, with all that it can. */
    private val adapter = arrayOf("$CORE/hc/common.py", "$CORE/hc/programs.py", "$CORE/system/system.py", "$CORE/system/spoken.py") + OwnProgram.adapter
    private val reads = arrayOf("claude_home", "claude_screen", "claude_box", "agent_box", "codex_home", "agent_front").map { "$CORE/hc/$it.py" }.toTypedArray()

    // hc's adapter is there only to say whether hc is, and stands before the one that counts.
    private val setup = script(
        "$CORE/hc/common.py", "$CORE/hc/programs.py", "$CORE/system/system.py", "$CORE/system/hc.py", "$CORE/system/hc_here.py", "$CORE/system/spoken.py", *OwnProgram.adapter.toTypedArray(),
        "$CORE/hc/replies.py", "$CORE/hc/session.py", "own/setup.py",
    )
    private val again = script(*adapter, "$CORE/hc/replies.py", "$CORE/hc/session.py", *reads, "own/talks.py", "$CORE/hc/shell_run.py", "$CORE/hc/words.py", "own/words.py", "own/again.py")

    private fun script(vararg parts: String) = RemotePython(OwnCommands::class.java, *parts, "$CORE/hc/entry.py")

    /** What is on a machine ([OwnReply]): asked before anything is offered, and it writes nothing. */
    fun look(): String = withPython(setup.command("own_look"))

    /** Puts the [program] there, which it gets to read, or a newer one in the place of an older. The old one stays unless the new one has shown that it can hold a session there. */
    fun install(): String = setup.command("own_install")

    /** [sessions] that run go on as the program that is there now; all of them if none is named. */
    fun renew(sessions: List<String> = emptyList()): String = setup.command("own_renew", *sessions.map(::one).toTypedArray())

    /** Whether the account's programs outlive its logins. [on] null: the person leaves it as it is, and is not asked again. */
    fun linger(on: Boolean?): String = setup.command("own_linger", if (on == null) "no" else if (on) "on" else "off")

    /** D282: whether agents on this machine may pass extra options and folder settings when opening child sessions. */
    fun limits(relaxed: Boolean): String = setup.command("own_limits", if (relaxed) "on" else "off")

    /** Ends all of its sessions and takes away what it has put there. [alsoLinger]: that switch goes back too, if it was turned on here. */
    fun remove(alsoLinger: Boolean, shown: Removal? = null): String {
        val off = if (alsoLinger) listOf("off") else emptyList()
        val checked = if (shown == null) emptyList() else listOf("checked", shown.version ?: "-") + shown.sessions.sorted()
        return setup.command("own_remove", *(off + checked).toTypedArray())
    }

    /** The destruction agreed to on the phone. Check it on the machine while it holds the start lock. */
    data class Removal(val version: String?, val sessions: Set<String>) {
        init {
            require(version == null || VERSION.matches(version))
            require(sessions.all(OWN_ID::matches))
        }
    }

    private fun withPython(command: String): String {
        val check = "import sys; sys.exit(0 if sys.version_info >= (3,6) else 1)"
        val missing = """{"sct":"done","ok":false,"why":"python"}"""
        return "sh -c " + RemoteCommand.quoted("if python3 -c '$check' >/dev/null 2>&1; then exec $command; else printf '%s\\n' '$missing'; fi")
    }

    /** Opens a session that was cut off again, with its conversation. The reply has its new address. */
    fun again(session: String): String = again.command("own_again", one(session))

    /** What its sessions do, line by line; [back]: only what is worth waking the phone. It ends with its stdin. */
    fun stream(back: Boolean): String = if (back) OwnSystem.background(includeWorking = false) else OwnSystem.full

    /** The name of a session of this system's: nothing else goes into a command. */
    private fun one(session: String): String = session.also { require(TerminalName.isOne(it) && TerminalName.letterOf(it) == LETTER) { "not a session here: $it" } }

    /** What [install] reads: the program as it is, with its comments, for it stays there. It is too large for a command, of which Linux takes 128 KB. */
    val program: ByteArray by lazy {
        ByteArrayOutputStream().also { out -> DeflaterOutputStream(out, Deflater(Deflater.BEST_COMPRESSION)).use { it.write(OwnProgram.text.encodeToByteArray()) } }.toByteArray()
    }
}

/**
 * What came of a setup command ([OwnCommands]). [why]: python (older than 3.6) · others ([others] keep the sessions there) · taken (something of
 * somebody else's stands in its place) · trial (it could not hold a session there: [message]) · newer (a newer app has put a newer one there) ·
 * changed (there is more by now than the person was told: nothing has gone) · refused (lingering is for the administrator) · running (sessions that do not end) · system (what the machine did not let it do: [message]) · or a
 * word of the session contract.
 */
data class OwnReply(
    val ok: Boolean, val why: String?, val message: String?,
    /** The systems that keep sessions there already. */
    val others: List<String>,
    /** Of the program that is there, null without one. */
    val version: String?,
    /** linked, free, taken or nowhere: whether `yorahm` can be typed there. */
    val command: String?,
    /** The file can be run as it is; else it is `python3 ~/.yorahm/yorahm.py`. */
    val runs: Boolean?,
    /** Sessions end with the last login, and whether the account lingers; [asked]: that question has been answered. */
    val ends: Boolean?, val lingers: Boolean?, val asked: Boolean,
    /** The sessions there, address to name; or, after a renewal, to what came of it. */
    val sessions: Map<String, String?>,
    /** Sessions that run and cannot be shown, for somebody has deleted their folder: a removal ends them. */
    val unreachable: List<String>,
    /** Files of somebody else's that a removal has left in the folder. */
    val left: List<String>,
    val address: String?,
    val python: String? = null,
    /** Nothing of somebody else's stands where the program goes. */
    val free: Boolean? = null,
    /** The account lingers because Yorahm has switched that on. */
    val lingeringOwned: Boolean = false,
    /** Those of the [sessions] that run. */
    val live: Set<String> = emptySet(),
    /** Of a session that was opened again: whether the command for its conversation has gone in. */
    val typed: Boolean? = null,
    val ended: Int? = null,
    /** D282: whether agents may pass extra options and folder settings when opening child sessions on this machine. */
    val limitsRelaxed: Boolean = false,
) {
    companion object {
        fun unavailable(why: String) = OwnReply(false, why, null, emptyList(), null, null, null, null, null, false,
            emptyMap(), emptyList(), emptyList(), null)

        fun parse(output: String): OwnReply = parseOrNull(output) ?: unavailable("output")

        /** Without the helper's acknowledgement there is no result to act on. */
        fun parseOrNull(output: String): OwnReply? {
            val o = runCatching { output.lineSequence().map { it.trim() }.last { it.startsWith("{") }.let { Json.parseToJsonElement(it) as JsonObject } }.getOrNull()
                ?: return null
            fun text(name: String) = (o[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun yes(name: String) = (o[name] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            fun texts(name: String) = (o[name] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }.orEmpty()
            val ok = yes("ok") ?: return null
            val why = text("why")
            if (text("sct") != "done" || !ok && why == null) return null
            val records = (o["sessions"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
            val noted = records.mapNotNull { row ->
                val id = (row["address"] as? JsonPrimitive)?.takeIf { it.isString && OwnCommands.OWN_ID.matches(it.content) }?.content ?: return@mapNotNull null
                val name = (row["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                id to name
            }.toMap()
            val sessions = when (val all = o["sessions"]) {
                is JsonObject -> all.mapValues { (_, value) -> (value as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content }
                is JsonArray -> if (why == "running") texts("sessions").associateWith { null } else noted
                else -> emptyMap()
            }
            val live = records.filter { (it["state"] as? JsonPrimitive)?.takeIf { value -> value.isString }?.content == "live" }
                .mapNotNull { (it["address"] as? JsonPrimitive)?.content?.takeIf(noted::containsKey) }.toSet()
            val answer = text("answer")?.takeIf { it == "on" || it == "no" }
            return OwnReply(
                ok, why, text("message"), texts("others"), text("version")?.takeIf(OwnCommands.VERSION::matches),
                text("command"), yes("runs"), yes("ends"), yes("lingers"), answer != null, sessions,
                texts("unreachable").filter(OwnCommands.OWN_ID::matches), texts("left"), text("address"),
                text("python"), yes("free"), answer == "on" && yes("lingers") == true,
                live, yes("typed"), (o["ended"] as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it >= 0 },
                yes("limits_relaxed") == true,
            )
        }
    }
}

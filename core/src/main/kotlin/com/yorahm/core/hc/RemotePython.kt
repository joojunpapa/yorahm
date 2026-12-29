package com.yorahm.core.hc

import com.yorahm.core.system.Adapter
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * A helper script shipped inside the app and sent on every call, so the machines need only python3 — nothing is
 * installed there (D96). It is made of [parts], joined in that order: files next to [anchor], or by their whole path. A command goes
 * without those it has no use for. base64 keeps the script, and any text a person typed, out of shell quoting entirely. The script
 * goes compressed and without what is only there to be read ([program]): Linux takes 128 KB as one argument at most, and script and
 * text share it.
 */
class RemotePython(anchor: Class<*>, vararg parts: String) {
    // Both on first use: there is a script for each kind of command, and hardly anyone gives every kind.
    val source: String by lazy {
        parts.joinToString("\n") { part ->
            requireNotNull(anchor.getResourceAsStream(part)) { "$part missing" }.use { it.readBytes().decodeToString() }
        }
    }

    private val encoded by lazy {
        ByteArrayOutputStream()
            .also { out -> DeflaterOutputStream(out, Deflater(Deflater.BEST_COMPRESSION)).use { it.write(program(source).encodeToByteArray()) } }
            .let { Base64.getEncoder().encodeToString(it.toByteArray()) }
    }

    /**
     * [args] must already be shell-safe words: checked names, numbers, or [b64] of free text. -I: Python takes its modules from where they are
     * and never from the folder it is started in, the home folder here, nor from what the person's own set-up adds to it.
     */
    fun command(vararg args: Any): String =
        "python3 -I -c 'import base64,sys,zlib;exec(zlib.decompress(base64.b64decode(sys.argv[1])))' $encoded ${args.joinToString(" ")}"

    companion object {
        private const val QUOTES = "\"\"\""
        private const val COMMENT = "  # "
        private const val CORE = "/com/yorahm/core"

        /** What every script begins with but transcript.py's. Neither this nor any helper knows which session system there is ([Adapter]). */
        internal val COMMON = arrayOf("$CORE/hc/common.py", "$CORE/system/system.py")

        /** What Linux tells of the programs that run, the same whatever keeps the sessions. */
        internal const val PROGRAMS = "$CORE/hc/programs.py"

        /** [source] without its comments, and without the docstrings: texts that begin a line with three quotes, and end one so. */
        internal fun program(source: String): String {
            var inText = false
            return source.lineSequence().filter { line ->
                val words = line.trim()
                when {
                    inText -> false.also { inText = !words.endsWith(QUOTES) }
                    words.startsWith(QUOTES) -> false.also { inText = words == QUOTES || !words.endsWith(QUOTES) }
                    else -> !words.startsWith("#")
                }
            }.joinToString("\n", transform = ::uncommented)
        }

        /**
         * [line] without the comment behind it. That begins with two blanks, #, and one more, and not within a text: the quotes before it come in
         * pairs. Where that is not enough to tell, a test finds that what goes out is another program (ActionsTest).
         */
        private fun uncommented(line: String): String {
            val ends = generateSequence(line.indexOf(COMMENT)) { line.indexOf(COMMENT, it + 1) }.takeWhile { it >= 0 }
            return ends.map(line::take).firstOrNull { code -> "\"'".all { quote -> code.count { it == quote } % 2 == 0 } } ?: line
        }

        fun b64(text: String): String = Base64.getEncoder().encodeToString(text.encodeToByteArray())
    }
}

/**
 * The scripts for one kind of command: [parts], behind the files that know the session system whose terminal it is about. [needs] says which of
 * these, null: the phone cannot do that there yet. For each system the script is made on first use, and hardly anyone has more than one.
 */
internal class SystemScripts(
    private val anchor: Class<*>, private val needs: (Adapter) -> List<String>?, private vararg val parts: String,
    private val replies: (Adapter) -> List<String> = { emptyList() },
) {
    private val made = ConcurrentHashMap<Adapter, RemotePython>()

    fun of(system: SessionSystem): RemotePython =
        made[system.adapter] ?: with(needs(system.adapter) ?: throw CannotThere(system), replies(system.adapter)).also { made[system.adapter] = it }

    /** For what asks no session system for anything. */
    val alone by lazy { with(listOf(RemotePython.PROGRAMS)) }

    private fun with(files: List<String>, replies: List<String> = emptyList()): RemotePython {
        val body = if (replies.isEmpty()) parts.toList() else parts.dropLast(1) + replies + parts.last()
        return RemotePython(anchor, *(RemotePython.COMMON.toList() + files + body).distinct().toTypedArray())
    }

    /** For one terminal, whose name stands in front of [args]. It is the only way there, so none goes out with the files of another system. */
    fun command(command: String, at: Terminal, vararg args: Any): String = of(at.system).command(command, at, *args)

    /** For several at once, which have to be of one system: no script can ask two of them. For none it needs no system. */
    fun command(command: String, at: List<Terminal>): String {
        require(at.distinctBy { it.system.name }.size < 2) { "of several session systems: $at" }
        return (at.firstOrNull()?.let { of(it.system) } ?: alone).command(command, *at.toTypedArray())
    }
}

/** The phone cannot do this in a session of [system]: it does not know yet how to type there. Nothing has been sent. */
class CannotThere(system: SessionSystem) : Exception("not in a session of ${system.name}")

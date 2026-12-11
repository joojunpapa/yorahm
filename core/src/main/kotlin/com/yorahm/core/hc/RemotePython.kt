package com.yorahm.core.hc

import java.util.Base64

/**
 * A helper script shipped inside the app and sent whole on every call, so the machines need only python3 — nothing
 * is installed there (D96). base64 keeps the script, and any text a person typed, out of shell quoting entirely.
 */
class RemotePython(resource: String, anchor: Class<*>) {
    val source: String = requireNotNull(anchor.getResourceAsStream(resource)) { "$resource missing" }
        .use { it.readBytes().decodeToString() }

    private val encoded = b64(source)

    /** [args] must already be shell-safe words: checked names, numbers, or [b64] of free text. */
    fun command(vararg args: Any): String =
        "python3 -c 'import base64,sys;exec(base64.b64decode(sys.argv[1]))' $encoded ${args.joinToString(" ")}"

    companion object {
        fun b64(text: String): String = Base64.getEncoder().encodeToString(text.encodeToByteArray())
    }
}

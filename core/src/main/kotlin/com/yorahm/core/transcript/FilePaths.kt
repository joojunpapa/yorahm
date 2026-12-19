package com.yorahm.core.transcript

/** Which files in a conversation the phone can fetch (D14): what file tools touched, and paths an answer names. */
object FilePaths {
    private val FILE_TOOLS = setOf("Read", "Write", "Edit", "NotebookEdit")

    // An absolute or ~/ path ending in a file name with an extension, not inside a longer word or a URL (//host/x.png).
    private val IN_TEXT = Regex("""(?<![\w/~.:])((?:/(?!/)|~/)[^\s'"`<>()\[\]{}|,;]*[^\s'"`<>()\[\]{}|,;.]\.[A-Za-z0-9]{1,8})(?![\w/])""")

    /** The file a file tool worked on, when its summary is a path. */
    fun ofTool(tool: String, summary: String): String? =
        summary.takeIf { tool in FILE_TOOLS && (it.startsWith("/") || it.startsWith("~/")) }?.let(::remote)

    /** At most this many file cards under one answer (the yorahm-share skill tells agents, D159). */
    const val MAX_IN_TEXT = 5

    /** Paths an answer mentions, at most [MAX_IN_TEXT], without repeats. */
    fun inText(text: String): List<String> = IN_TEXT.findAll(text).map { remote(it.groupValues[1]) }.distinct().take(MAX_IN_TEXT).toList()

    /** ~/x is relative to the login's home over SFTP. */
    private fun remote(path: String) = path.removePrefix("~/")
}

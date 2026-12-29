package com.yorahm.ssh

import net.schmizz.sshj.SSHClient
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import kotlin.concurrent.thread

/**
 * relay.py on a machine that the phone is connected to, for the way in to another one (D180). It is a command like all others, because the line of
 * the phone's key forbids forwarding and lets commands run. Whoever holds the key could do the same, so it opens nothing that was shut.
 */
internal object Relay {
    private val command by lazy {
        val source = requireNotNull(javaClass.getResourceAsStream("relay.py")) { "relay.py missing" }.use { it.readBytes() }
        "python3 -I -c 'import base64,sys;exec(base64.b64decode(sys.argv[1]))' " + Base64.getEncoder().encodeToString(source)
    }

    /**
     * Blocking, until it is connected with [at] from there, or an [IOException]. The relay ends with [over]: as soon as its stdin closes. What comes in
     * is read until that machine says that it is over, also when nobody wants it any more: sshj ends the whole connection, and with it the next
     * attempts, when something comes for a stream that was closed on this side. So nothing here closes it, and nothing lets sshj do it.
     */
    fun start(on: SSHClient, at: Address, over: Line, patienceSec: Long): Pair<InputStream, OutputStream> {
        val session = on.startSession()
        over.endsWith { thread(name = "ssh-relay-end", isDaemon = true) { runCatching { session.close() } } } // apart, since it waits for that machine
        val relay = session.exec(command)
        relay.outputStream.run { write("${at.host} ${at.port} $patienceSec\n".toByteArray()); flush() }
        when (val word = word(relay.inputStream)) {
            "open" -> return over.counted(object : FilterInputStream(relay.inputStream) { override fun close() {} }) to relay.outputStream
            null -> throw IOException("no relay there")
            else -> throw IOException("from there: $word")
        }
    }

    /** What the relay says first, after anything that the login's own scripts may say; null when it has ended without a word. */
    private fun word(from: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            // Not a byte more than the line: the next one is that machine's first.
            when (val byte = from.read()) {
                -1 -> return null
                '\n'.code -> { if (line.startsWith(MARK)) return line.substring(MARK.length); line.clear() }
                else -> if (line.length < 200) line.append(byte.toChar())
            }
        }
    }

    private const val MARK = "yorahm-relay: "
}

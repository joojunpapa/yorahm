package com.yorahm.ssh

import kotlinx.coroutines.flow.Flow
import java.io.Closeable
import java.io.File

/**
 * The seam the app talks to (D38). No SSH library type crosses it, so the library can be swapped (D89: sshj).
 */
interface SshConnector {
    suspend fun connect(host: SshHost, credentials: SshCredentials, keepAliveSec: Int): SshConnection
}

interface SshConnection : Closeable {
    /** Runs a command to completion and returns its stdout. */
    suspend fun exec(command: String): String

    /**
     * Runs a long command and emits stdout line by line. Cancelling the collector ends the remote command at once —
     * a stream that is not cancelled promptly keeps a connection and a remote process alive (battery night 1, D89).
     */
    fun lines(command: String): Flow<String>

    /**
     * Files over SFTP (D14). [remotePath] is relative to the login's home unless absolute. Upload makes the folders it
     * needs and returns the absolute path written; download refuses files over [maxBytes] and returns the size.
     */
    suspend fun upload(remotePath: String, input: java.io.InputStream): String
    suspend fun download(remotePath: String, output: java.io.OutputStream, maxBytes: Long): Long

    /** D113: a file's size, and a piece of it — thumbnails from the start of a photo or the parts of a video. */
    suspend fun size(remotePath: String): Long
    suspend fun readRange(remotePath: String, offset: Long, length: Int): ByteArray

    /** Changes the keepalive on the live connection; it takes effect after the interval already waiting (D86). */
    fun setKeepAlive(sec: Int)
}

/** A remote file larger than the download limit (D14: 100 MB). */
class TooLarge(val size: Long, val limit: Long) : Exception("file is $size bytes, limit $limit")

/**
 * Copies to the end, refusing once past [max]. The size asked for first is only what the machine said; a file that
 * grows meanwhile, or a machine that lies, would otherwise fill the phone's memory or cache (security review
 * 2026-12-05). Returns the bytes copied.
 */
internal fun copyAtMost(input: java.io.InputStream, output: java.io.OutputStream, max: Long): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) return total
        total += n
        if (total > max) throw TooLarge(total, max)
        output.write(buffer, 0, n)
    }
}

/** One machine as the phone reaches it over Tailscale. */
data class SshHost(val name: String, val address: String, val user: String, val port: Int = 22)

/** Private key text (OpenSSH format) and a known_hosts file holding the hosts' keys (checked on first use, D87). */
class SshCredentials(val privateKey: String, val knownHosts: File) {
    override fun toString() = "SshCredentials(knownHosts=$knownHosts)" // never print the key
}

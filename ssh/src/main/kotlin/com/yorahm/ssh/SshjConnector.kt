package com.yorahm.ssh

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.transport.verification.OpenSSHKnownHosts
import java.io.InputStream
import kotlin.concurrent.thread

/** sshj (com.hierynomus) behind [SshConnector] — D89. */
class SshjConnector : SshConnector {
    init {
        BouncyCastle.install()
    }

    override suspend fun connect(host: SshHost, credentials: SshCredentials, keepAliveSec: Int): SshConnection =
        withContext(Dispatchers.IO) {
            val ssh = SSHClient()
            try {
                ssh.addHostKeyVerifier(OpenSSHKnownHosts(credentials.knownHosts))
                ssh.connectTimeout = 15_000
                ssh.connect(host.address, host.port)
                ssh.connection.keepAlive.keepAliveInterval = keepAliveSec
                ssh.authPublickey(host.user, ssh.loadKeys(credentials.privateKey, null, null))
            } catch (e: Exception) {
                runCatching { ssh.close() }
                throw IllegalStateException("${host.name}: ${e.message}", e)
            }
            SshjConnection(ssh)
        }
}

private class SshjConnection(private val ssh: SSHClient) : SshConnection {
    // sshj's keepalive thread reads the interval again before every wait (KeepAlive.run, 0.41.2), so no reconnect.
    override fun setKeepAlive(sec: Int) {
        ssh.connection.keepAlive.keepAliveInterval = sec
    }

    override suspend fun exec(command: String): String = withContext(Dispatchers.IO) {
        ssh.startSession().use { session ->
            val cmd = session.exec(command)
            cmd.inputStream.bufferedReader(Charsets.UTF_8).readText().also { cmd.join() }
        }
    }

    /**
     * WHY callbackFlow + a reader thread: sshj's read is blocking Java IO and never sees coroutine cancellation. On a
     * filtered stream no line may come for hours, so a cancelled collector kept its connection open — battery night
     * 2026-11-30: sessions opened 01:41 and 05:22 closed only at 07:50 (the PC's sshd log). A cancel handler on the
     * blocked coroutine does not help: it runs only once the read returns (trial 12:27, 5 min late). Here the
     * producer waits in awaitClose, which cancellation does wake. It first closes the channel the polite way — stdin
     * EOF makes the remote wrapper exit, the server closes the channel, the read ends — so the connection stays usable.
     * If the reader is still stuck after [CLOSE_GRACE_MS] (a command without the wrapper, a dead network), it closes
     * the socket, which always ends the read but also the connection (trial 12:45 and night 2: closed on the second).
     */
    override fun lines(command: String): Flow<String> = callbackFlow {
        val session = ssh.startSession()
        val cmd = session.exec(command)
        val reader = thread(name = "sshj-read", isDaemon = true) {
            runCatching { forEachLine(cmd.inputStream) { trySendBlocking(it) } }
                .onSuccess { channel.close() }
                .onFailure { channel.close(it) }
        }
        awaitClose {
            runCatching { cmd.outputStream.close() } // EOF → HcCommands.untilStdinCloses ends the remote command
            reader.join(CLOSE_GRACE_MS)
            if (reader.isAlive) runCatching { ssh.socket?.close() }
            runCatching { session.close() }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun upload(remotePath: String, input: java.io.InputStream): String = withContext(Dispatchers.IO) {
        ssh.newSFTPClient().use { sftp ->
            val absolute = if (remotePath.startsWith("/")) remotePath else sftp.canonicalize(".") + "/" + remotePath
            sftp.mkdirs(absolute.substringBeforeLast('/'))
            sftp.open(absolute, java.util.EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)).use { file ->
                file.RemoteFileOutputStream(0, 16).use { out -> input.copyTo(out) }
            }
            absolute
        }
    }

    override suspend fun download(remotePath: String, output: java.io.OutputStream, maxBytes: Long): Long = withContext(Dispatchers.IO) {
        ssh.newSFTPClient().use { sftp ->
            val size = sftp.size(remotePath)
            if (size > maxBytes) throw TooLarge(size, maxBytes)
            // Sixteen reads in flight: one at a time, 8 KB each, a phone whose link goes through a Tailscale relay
            // (≈110 ms, 2026-12-04) waited 6.9 s for a 440 KB photo; this way 1.05 s (5 MB: 2.1 s), measured
            // through a 55 ms-each-way delay proxy.
            sftp.open(remotePath).use { file -> file.ReadAheadRemoteFileInputStream(16).use { copyAtMost(it, output, maxBytes) } }
        }
    }

    override suspend fun size(remotePath: String): Long = withContext(Dispatchers.IO) {
        ssh.newSFTPClient().use { it.size(remotePath) }
    }

    // One SFTP channel kept for range reads: a video frame takes dozens of them in a row (D113).
    private var ranges: net.schmizz.sshj.sftp.SFTPClient? = null
    private val rangeLock = Any()

    override suspend fun readRange(remotePath: String, offset: Long, length: Int): ByteArray = withContext(Dispatchers.IO) {
        synchronized(rangeLock) {
            val sftp = ranges ?: ssh.newSFTPClient().also { ranges = it }
            sftp.open(remotePath).use { file ->
                val buf = ByteArray(length)
                var got = 0
                while (got < length) {
                    val n = file.read(offset + got, buf, got, length - got)
                    if (n <= 0) break
                    got += n
                }
                if (got == length) buf else buf.copyOf(got)
            }
        }
    }

    override fun close() {
        synchronized(rangeLock) { runCatching { ranges?.close() }; ranges = null }
        ssh.close()
    }
}

private const val CLOSE_GRACE_MS = 3_000L

/** UTF-8 lines from a byte stream; the reader decodes across read boundaries, so a split Korean character survives. */
internal fun forEachLine(input: InputStream, onLine: (String) -> Unit) =
    input.bufferedReader(Charsets.UTF_8).forEachLine(onLine)

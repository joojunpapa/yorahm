package com.yorahm.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.sftp.OpenMode
import java.io.InputStream
import kotlin.concurrent.thread

/** One logged-in connection. [scope] is for what goes on beside the callers: the life signs, and streams that are ending. */
internal class SshjConnection(private val ssh: SSHClient, private val line: Line, keepAliveSec: Int, private val pace: Pace) : SshConnection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val life = LifeSigns(
        scope, line, running = { ssh.transport.isRunning },
        // OpenSSH's own request. "I do not know that one" is what a server says that does not have it, and an answer as good as any.
        ask = { ssh.connection.sendGlobalRequest("keepalive@openssh.com", true, ByteArray(0)).let { answer -> { answer.isDelivered || answer.inError() } } },
        everyMs = keepAliveSec * pace.secondMs, checkMs = pace.checkMs, strayMs = pace.strayMs,
    )

    private val over = CompletableDeferred<Unit>()

    init {
        val before = ssh.transport.disconnectListener
        ssh.transport.setDisconnectListener { reason, message ->
            before.notifyDisconnect(reason, message)
            over.complete(Unit)
        }
        if (!ssh.transport.isRunning) over.complete(Unit) // in between
    }

    override suspend fun ended() = over.await()

    private val reachable = MutableStateFlow(true)

    override fun setKeepAlive(sec: Int) = life.every(sec * pace.secondMs)

    override fun setReachable(yes: Boolean) { reachable.value = yes }

    override val quietMs: Long get() = line.quietMs

    override suspend fun alive(withinMs: Long): Boolean = life.alive(withinMs)

    override suspend fun exec(command: String): String = run(command, null)

    override suspend fun exec(command: String, input: ByteArray): String = run(command, input)

    private suspend fun run(command: String, input: ByteArray?): String = withContext(Dispatchers.IO) {
        ssh.startSession().use { session ->
            val cmd = session.exec(command)
            input?.let { all -> cmd.outputStream.use { it.write(all) } }
            cmd.inputStream.bufferedReader(Charsets.UTF_8).readText().also { cmd.join() }
        }
    }

    /**
     * WHY callbackFlow + a reader thread: sshj's read is blocking Java IO and never sees coroutine cancellation. On a
     * filtered stream no line may come for hours, so a cancelled collector kept its connection open — battery night
     * 2026-11-30: sessions opened 01:41 and 05:22 closed only at 07:50 (the PC's sshd log). A cancel handler on the
     * blocked coroutine does not help: it runs only once the read returns (trial 12:27, 5 min late). Here the
     * producer waits in awaitClose, which cancellation does wake. The collector goes on at once; [end] sees to the rest.
     *
     * Several of these go over one connection, and none of them may cost the others anything. What a machine sends faster than it is
     * taken in stays on the machine: here one line waits, not many.
     */
    override fun lines(command: String): Flow<String> = callbackFlow {
        val session = ssh.startSession()
        val cmd = try {
            session.exec(command)
        } catch (e: Exception) {
            // Refused, but the channel is there: one of the few that a machine lets one connection have (OpenSSH: MaxSessions, 10).
            runCatching { session.close() }
            throw e
        }
        val ended = CompletableDeferred<Unit>()
        thread(name = "sshj-read", isDaemon = true) {
            val read = runCatching { forEachLine(cmd.inputStream) { trySendBlocking(it) } }
            ended.complete(Unit)
            channel.close(read.exceptionOrNull())
        }
        awaitClose { scope.launch { end(session, cmd, ended) } }
    }.buffer(Channel.RENDEZVOUS).flowOn(Dispatchers.IO)

    /**
     * Ends a stream the polite way — stdin EOF makes the remote wrapper exit, the server closes the channel, the read ends — so the
     * connection stays usable. Only when the machine sends nothing any more is the socket closed, which always ends the read but also
     * the connection (trial 12:45 and night 2: closed on the second). As long as it sends, the end of this stream is merely waiting
     * behind a file: closing the socket after three seconds in any case broke the downloads of whoever left or opened the app. And one
     * that sent something a moment ago is slow rather than gone, so it gets longer ([Pace.lullMs]). While the phone has no network nobody is judged.
     */
    private suspend fun end(session: Session, cmd: Session.Command, ended: Deferred<Unit>) {
        if (!ended.isCompleted) {
            // Apart, because it waits its turn to write. EOF → RemoteCommand.untilStdinCloses ends the remote command.
            scope.launch(Dispatchers.IO) { runCatching { cmd.outputStream.close() } }
            for (round in 1..END_ROUNDS) {
                if (!answers((pace.lullMs - quietMs).coerceIn(pace.endMs, pace.lullMs))) return
                if (withTimeoutOrNull(pace.endMs) { ended.await() } != null) break
            }
        }
        // A command without the wrapper lives on; its channel goes all the same.
        withContext(Dispatchers.IO) { runCatching { session.close() } }
    }

    /** [alive], but only judged with a network. When that goes in the middle of it, which Android may say some seconds late, it is asked anew once there is one again. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun answers(withinMs: Long): Boolean {
        var gap = false
        return reachable.mapLatest { yes ->
            if (!yes) gap = true
            if (yes) life.alive(if (gap) patienceMs(pace.checkMs) else withinMs) else null
        }.filterNotNull().first()
    }

    /** With more patience than sshj's half a minute: a photo that waits out a gap in the network lasts as long as its connection, and that one is asked ([alive]). */
    private fun files() = ssh.newSFTPClient().apply { sftpEngine.timeoutMs = FILES_MS }

    override suspend fun upload(remotePath: String, input: InputStream): String = withContext(Dispatchers.IO) {
        files().use { sftp ->
            val absolute = if (remotePath.startsWith("/")) remotePath else sftp.canonicalize(".") + "/" + remotePath
            sftp.mkdirs(absolute.substringBeforeLast('/'))
            sftp.open(absolute, java.util.EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)).use { file ->
                file.RemoteFileOutputStream(0, 16).use { out -> input.copyTo(out) }
            }
            absolute
        }
    }

    override suspend fun download(remotePath: String, output: java.io.OutputStream, maxBytes: Long): Long = withContext(Dispatchers.IO) {
        files().use { sftp ->
            val size = sftp.size(remotePath)
            if (size > maxBytes) throw TooLarge(size, maxBytes)
            // Sixteen reads in flight: one at a time, 8 KB each, a phone whose link goes through a Tailscale relay
            // (≈110 ms, 2026-12-04) waited 6.9 s for a 440 KB photo; this way 1.05 s (5 MB: 2.1 s), measured
            // through a 55 ms-each-way delay proxy.
            sftp.open(remotePath).use { file -> file.ReadAheadRemoteFileInputStream(16).use { copyAtMost(it, output, maxBytes) } }
        }
    }

    override suspend fun size(remotePath: String): Long = withContext(Dispatchers.IO) {
        files().use { it.size(remotePath) }
    }

    // One SFTP channel kept for range reads: a video frame takes dozens of them in a row (D113).
    private var ranges: net.schmizz.sshj.sftp.SFTPClient? = null
    private val rangeLock = Any()

    override suspend fun readRange(remotePath: String, offset: Long, length: Int): ByteArray = withContext(Dispatchers.IO) {
        synchronized(rangeLock) {
            val sftp = ranges ?: files().also { ranges = it }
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

    override suspend fun reach(host: SshHost, at: Address): Reached = reached(host, pace, through = this) { own ->
        keyExchange(own, pace.reachMs) { inside, over ->
            val (from, to) = Relay.start(ssh, at, over, pace.relaySec)
            inside.connectVia(from, to)
        }
    }

    /** At once and without a goodbye. */
    internal fun cut() {
        scope.cancel()
        line.cut()
    }

    /** A goodbye first, for as long as it takes to say one: it waits for its turn to write, which behind a stuck upload never comes. */
    override fun close() {
        scope.cancel()
        val bye = thread(name = "ssh-bye", isDaemon = true) {
            synchronized(rangeLock) { runCatching { ranges?.close() }; ranges = null }
            runCatching { ssh.close() }
        }
        runCatching { bye.join(pace.byeMs) }
        line.cut()
    }

    private companion object {
        /** Half a minute for a command that does not end although its machine answers. */
        const val END_ROUNDS = 10
        const val FILES_MS = 90_000
    }
}

/**
 * UTF-8 lines from a byte stream, each once its end has come: what is behind the last one was cut off, and is no line. The reader decodes across
 * read boundaries, so a split Korean character survives.
 *
 * How long a line gets is for the machine to say, and one that never ends would fill the phone's memory (D187). Of one with more than [most]
 * characters only the beginning goes on, for the count of those that nobody could read. The rest is read all the same: sshj ends the whole
 * connection when something comes for a stream that was closed on this side.
 */
internal fun forEachLine(input: InputStream, most: Int = LINE_MOST, onLine: (String) -> Unit) {
    val reader = input.reader(Charsets.UTF_8)
    val piece = CharArray(8 * 1024)
    var line = StringBuilder()
    var tooLong = false
    fun take(from: Int, to: Int) {
        if (tooLong) return
        line.append(piece, from, to - from)
        if (line.length > most) {
            tooLong = true
            line = StringBuilder(line.substring(0, minOf(most, BEGINNING)))
        }
    }
    while (true) {
        val n = reader.read(piece)
        if (n < 0) return
        var from = 0
        for (i in 0 until n) if (piece[i] == '\n') {
            take(from, i)
            onLine(line.removeSuffix("\r").toString())
            line = StringBuilder()
            tooLong = false
            from = i + 1
        }
        take(from, n)
    }
}

/** hc's list of a thousand sessions, as many as the phone keeps, is about a quarter of this. */
private const val LINE_MOST = 4 * 1024 * 1024
private const val BEGINNING = 200

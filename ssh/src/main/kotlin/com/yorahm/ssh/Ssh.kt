package com.yorahm.ssh

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable

/**
 * The seam the app talks to (D38). No SSH library type crosses it, so the library can be swapped (D89: sshj).
 */
interface SshConnector {
    /** At the machine's first address, all the way. Choosing among several is watch's part (Dialer). */
    suspend fun connect(host: SshHost, credentials: SshCredentials, keepAliveSec: Int): SshConnection

    /**
     * To [at], as far as the machine showing one of its own keys. Nothing that says who the phone is has been sent by then, so
     * several addresses can be tried at the same time and only one of them is logged in to. Takes fifteen seconds at most, and the
     * login as long again. Given up (cancelled), it returns at once and leaves nothing open. Throws [SshFailure].
     */
    suspend fun reach(host: SshHost, at: Address): Reached = object : Reached {
        override suspend fun logIn(credentials: SshCredentials, keepAliveSec: Int) =
            connect(host.copy(addresses = listOf(at)), credentials, keepAliveSec)
        override fun close() {}
    }
}

/** A machine that has shown its own key. Closing it without a login leaves it as if nobody had been there. */
interface Reached : Closeable {
    suspend fun logIn(credentials: SshCredentials, keepAliveSec: Int): SshConnection
}

/** Why there is no connection, as far as it makes a difference to what is done next. */
class SshFailure(val why: Why, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Why {
        NO_ANSWER,
        /** Somebody answered who is not this machine — or the machine was set up anew. Nothing was sent to it. */
        OTHER_KEY,
        /** The machine itself, and it does not let this phone in: no line for its key, or not from this network. */
        REFUSED,
    }
}

interface SshConnection : Closeable {
    /** Runs a command to completion and returns its stdout. */
    suspend fun exec(command: String): String

    /** The same, with [input] for it to read, to its end: a command itself has room for 128 KB, and is shown to whoever lists the machine's programs. */
    suspend fun exec(command: String, input: ByteArray): String

    /**
     * Runs a long command and emits stdout line by line. Cancelling the collector ends the remote command at once —
     * a stream that is not cancelled promptly keeps a connection and a remote process alive (battery night 1, D89).
     *
     * Several can go over one connection, and what becomes of one is no matter of the others. It ends where the command does, and fails where the
     * command could not be begun or the connection is gone.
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

    /** How often the machine is asked whether it is still there (D86), from now on. 0 = not at all, and its silence says nothing. */
    fun setKeepAlive(sec: Int)

    /**
     * Comes back once the connection is over, whoever has ended it. Whoever has a command running on it hears that by itself; this is for a
     * connection on which nothing runs.
     */
    suspend fun ended(): Unit = awaitCancellation()

    /**
     * Whether the phone has a network now. A connection inside a VPN outlives a gap, and what is under way on it as well. Until there is one again no silence
     * counts where a stream is given up ([lines]): that is looked at then.
     */
    fun setReachable(yes: Boolean) {}

    /** How long nothing has come from there. */
    val quietMs: Long get() = 0

    /**
     * Whether the machine is still there: asks it now, and takes anything at all that it sends within [withinMs] for a yes. A
     * connection that stays silent is closed, so whatever still waits on it ends as well (D85).
     */
    suspend fun alive(withinMs: Long): Boolean = withTimeoutOrNull(withinMs) {
        try {
            exec("true")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    } ?: false

    /**
     * To [host] at [at] as this machine reaches it, for one that the phone itself does not (D180). A small program here passes on what goes between the
     * two, and that is an SSH connection of its own, for which all holds that [SshConnector.reach] says. So this machine learns whom the phone calls, when
     * and how much is said; it can hold that up or cut it off, and neither read nor change it. What is logged in to this way takes this connection along:
     * it serves nothing else from then on, and ends together with it.
     */
    suspend fun reach(host: SshHost, at: Address): Reached = throw SshFailure(SshFailure.Why.NO_ANSWER, "${host.name}: no way through here")
}

/**
 * How long to wait for a sign of life with something under way, or after a gap in the network: TCP tries again at ever longer intervals, so a machine may
 * stay silent for as long again as it has been, and the photo that was on its way after a gap of fifteen seconds was cut off just before it went on
 * (2026-12-25). At most half a minute, since the connection may be dead all the same.
 */
fun SshConnection.patienceMs(leastMs: Long): Long = maxOf(leastMs, minOf(quietMs + 2_000, 30_000))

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

/**
 * One machine: its name, who logs in there, every address to try, in this order, and its own keys. The keys belong to the machine and
 * not to an address: whatever is dialled has to show one of them, so a further address, or another device at a known one, is never
 * trusted for where it is. Without a key the machine is not dialled at all.
 */
data class SshHost(val name: String, val addresses: List<Address>, val user: String, val hostKeys: List<HostKey> = emptyList()) {
    constructor(name: String, address: String, user: String, port: Int = Address.SSH_PORT) : this(name, listOf(Address(address, port)), user)
}

/** The phone's private key, in OpenSSH's text form. */
class SshCredentials(val privateKey: String) {
    override fun toString() = "SshCredentials" // never print the key
}

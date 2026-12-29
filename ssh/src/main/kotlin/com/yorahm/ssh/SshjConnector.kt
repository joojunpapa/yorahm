package com.yorahm.ssh

import com.yorahm.ssh.SshFailure.Why
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import java.security.PublicKey
import java.util.Base64
import kotlin.concurrent.thread

/** sshj (com.hierynomus) behind [SshConnector] — D89. */
class SshjConnector internal constructor(private val pace: Pace) : SshConnector {
    constructor() : this(Pace())

    init {
        // Ahead of the first attempt, which has only a second before the next address is tried beside it — and apart, because the app makes this on its main thread.
        thread(name = "ssh-crypto", isDaemon = true) { BouncyCastle.install() }
    }

    override suspend fun connect(host: SshHost, credentials: SshCredentials, keepAliveSec: Int): SshConnection =
        reach(host, host.addresses.first()).logIn(credentials, keepAliveSec)

    override suspend fun reach(host: SshHost, at: Address): Reached = reached(host, pace) { keyExchange(at, it, pace.reachMs) }
}

/** The machine [host] once it has shown one of its own keys in this [exchange], or why it has not. [through] = the connection that leads there. */
internal suspend fun reached(host: SshHost, pace: Pace, through: SshjConnection? = null, exchange: suspend (HostKeyVerifier) -> Pair<SSHClient, Line>): Reached {
    require(host.hostKeys.isNotEmpty()) { "${host.name}: no key to tell it by" }
    val own = OwnKeys(host.hostKeys)
    try {
        val (ssh, line) = exchange(own)
        return SshjReached(host, ssh, line, pace, through)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SshFailure(if (own.sawAnother) Why.OTHER_KEY else Why.NO_ANSWER, "${host.name}: ${e.message}", e)
    }
}

/** How long things may take. Tests run the same code at a faster pace. */
internal data class Pace(
    /** To the machine's key. sshj limits only the TCP connect: a device that accepts and says nothing would be waited for without end. */
    val reachMs: Long = 15_000,
    val logInMs: Long = 15_000,
    /** The check of a live connection, before a machine that stays silent is given up. */
    val checkMs: Long = 10_000,
    /** So long something may still come in after a question that was on its way before it. */
    val strayMs: Long = 1_000,
    /** The same when a stream on it was given up: less, because somebody may be opening the app. */
    val endMs: Long = 3_000,
    /**
     * But one that was heard just now has so long since then. When nothing got through for 5 s, nothing was heard for 7 to 10, since TCP tries again at
     * ever longer intervals; and beside an upload over a slow way 3 s of silence are nothing special (both measured, 2026-12-24).
     */
    val lullMs: Long = 15_000,
    val byeMs: Long = 1_000,
    /** A relay that has not heard from the phone for five of the questions it should be asking is of no use to anybody. */
    val relaySec: Long = 300,
    /** What a second of the keepalive interval lasts. */
    val secondMs: Long = 1_000,
)

/** The only one who decides about a key: it has to be one of the machine's own, whatever was dialled. */
private class OwnKeys(private val keys: List<HostKey>) : HostKeyVerifier {
    @Volatile
    var sawAnother = false
        private set

    override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
        val shown = Buffer.PlainBuffer().putPublicKey(key).compactData
        return keys.any { Base64.getDecoder().decode(it.base64).contentEquals(shown) }.also { if (!it) sawAnother = true }
    }

    /** sshj asks for these first: a machine that has several keys then shows one that we know. */
    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = keys.flatMap { if (it.type == "ssh-rsa") RSA else listOf(it.type) }

    private companion object {
        // One key, three ways to sign with it; OpenSSH has not used the last one since 8.8.
        val RSA = listOf("rsa-sha2-512", "rsa-sha2-256", "ssh-rsa")
    }
}

/** TCP and the key exchange, at the end of which the machine has proven its key and [trust] has agreed to it. Leaves nothing open when it fails. */
internal suspend fun keyExchange(at: Address, trust: HostKeyVerifier, withinMs: Long): Pair<SSHClient, Line> = keyExchange(trust, withinMs) { ssh, line ->
    ssh.socketFactory = line
    ssh.connectTimeout = withinMs.toInt()
    ssh.connect(at.host, at.port)
}

/** The same over whatever [connect] puts under it. */
internal suspend fun keyExchange(trust: HostKeyVerifier, withinMs: Long, connect: (SSHClient, Line) -> Unit): Pair<SSHClient, Line> {
    BouncyCastle.install()
    val line = Line()
    val ssh = SSHClient()
    ssh.addHostKeyVerifier(trust)
    try {
        withTimeoutOrNull(withinMs) { blocking { connect(ssh, line) } } ?: error("no answer within ${withinMs / 1000} s")
        return ssh to line
    } catch (e: Throwable) {
        line.cut()
        throw e
    }
}

private class SshjReached(
    private val host: SshHost, private val ssh: SSHClient, private val line: Line, private val pace: Pace, private val through: SshjConnection?,
) : Reached {
    override suspend fun logIn(credentials: SshCredentials, keepAliveSec: Int): SshConnection {
        try {
            withTimeoutOrNull(pace.logInMs) {
                blocking { ssh.authPublickey(host.user, ssh.loadKeys(credentials.privateKey, null, null)) }
            } ?: error("no answer to the login")
        } catch (e: Throwable) {
            line.cut()
            if (e is CancellationException) throw e
            // A plain no carries no cause; a connection that broke, or a timeout, comes with one.
            throw SshFailure(if (e is UserAuthException && e.cause == null) Why.REFUSED else Why.NO_ANSWER, "${host.name}: ${e.message}", e)
        }
        through?.let { line.endsWith(it::cut) }
        return SshjConnection(ssh, line, keepAliveSec, pace)
    }

    override fun close() = line.cut()
}

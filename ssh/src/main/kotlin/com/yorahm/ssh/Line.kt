package com.yorahm.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * What one SSH connection goes over: a socket, or a relay on another machine ([Relay]). It counts what comes in, since anything at all shows that the
 * other end is alive, and it can be cut from any thread at any moment, also while it is still being connected: that ends every read and write on it,
 * whatever locks sshj holds.
 */
internal class Line : SocketFactory() {
    private val came = AtomicLong()
    @Volatile
    private var lastMs = System.currentTimeMillis()
    private val ends = ArrayDeque<() -> Unit>()
    private var gone = false

    /** Bytes so far. */
    val heard: Long get() = came.get()

    /** How long nothing has come. By the clock on the wall, which goes on while the phone sleeps: the waits stand still then, and an hour would look like seconds. */
    val quietMs: Long get() = System.currentTimeMillis() - lastMs

    override fun createSocket(): Socket = object : Socket() {
        override fun getInputStream(): InputStream = counted(super.getInputStream())
    }.also { endsWith(it::close) }

    fun counted(from: InputStream): InputStream = Counted(from)

    /** [end] belongs to what [cut] does. It must not wait for anything. The one that was named last comes first, and one named too late comes at once. */
    @Synchronized
    fun endsWith(end: () -> Unit) {
        if (gone) runCatching(end) else ends.addFirst(end)
    }

    @Synchronized
    fun cut() {
        gone = true
        ends.forEach { runCatching(it) }
        ends.clear()
    }

    private inner class Counted(from: InputStream) : FilterInputStream(from) {
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it) }

        private fun count(bytes: Int) {
            lastMs = System.currentTimeMillis()
            came.addAndGet(bytes.toLong())
        }
    }

    // sshj asks for an unconnected socket and connects it itself.
    override fun createSocket(host: String, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress, port: Int, localHost: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()
}

/**
 * The IP addresses that [name] stands for, as [resolver] has them; none when it does not say within fifteen seconds. [on] = whatever tells the network that it is
 * asked on from others.
 */
suspend fun lookUp(name: String, on: Any? = null, resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }): List<Address> =
    withTimeoutOrNull(LOOK_UP_MS) {
        try {
            LookUps.of(name, on, resolver).await().map { Address(it.hostAddress) }
        } catch (_: java.net.UnknownHostException) {
            null
        } catch (_: SecurityException) {
            null // Android says this of a network that the app may not use, as when a VPN keeps everybody from the one below it
        }
    }.orEmpty()

/**
 * The names that are being asked for just now, each once on each network. Nobody can end the wait for a name server: whoever gives up leaves it behind on its
 * thread, and asks again a moment later while the phone's networks are changing. So he hears then what was asked first.
 */
private object LookUps {
    private val running = ConcurrentHashMap<Pair<String, Any?>, CompletableDeferred<List<InetAddress>>>()

    fun of(name: String, on: Any?, resolver: (String) -> List<InetAddress>): Deferred<List<InetAddress>> {
        val key = name.lowercase() to on
        val new = CompletableDeferred<List<InetAddress>>()
        running.putIfAbsent(key, new)?.let { return it }
        thread(name = "ssh-names", isDaemon = true) {
            val answer = runCatching { resolver(name) }
            running -= key
            answer.fold(new::complete, new::completeExceptionally)
        }
        return new
    }
}

private const val LOOK_UP_MS = 15_000L

/**
 * Blocking [work] on a thread of its own. Neither a socket nor sshj sees a coroutine's cancellation, so whoever gives up goes on at once — and
 * has to make the work fail that is left behind ([Line.cut]).
 */
internal suspend fun <T> blocking(work: () -> T): T = suspendCancellableCoroutine { waiting ->
    thread(name = "ssh-dial", isDaemon = true) {
        runCatching(work).fold({ waiting.resume(it) }, { waiting.resumeWithException(it) })
    }
}

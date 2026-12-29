package com.yorahm.ssh

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * A whole SSH server in one class, because sshj has none: one key exchange, a login by public key, commands, global requests — on
 * loopback. It can do what a real one is hard to get to do: fall silent, stop reading, or send so slowly that every answer waits
 * behind a file. Its commands are `true`, `echo WORDS`, `pour BYTES`, `flood LINES LENGTH` (as fast as they are taken in); `refused` it does
 * not run; anything else runs until its stdin ends, and `deaf` not even then. What begins with `python3` really runs, on this PC: the relay of
 * the way in.
 */
class MemorySshd(private val own: Ed25519PrivateKeyParameters = Ed25519PrivateKeyParameters(SecureRandom())) : Closeable {
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val address = Address("127.0.0.1", socket.localPort)
    val hostKey = HostKey("ssh-ed25519", Base64.getEncoder().encodeToString(keyBlob()))
    val connections = CopyOnWriteArrayList<Connection>()

    /** Logins get a no, as when the phone's line has a from= that does not fit. */
    @Volatile
    var refuses = false

    /** What stands in front of a command that really runs, as a login's own scripts would; or in place of it, when it ends in a `#`. */
    @Volatile
    var shell = ""
    val processes = CopyOnWriteArrayList<Process>()

    /** All that such a command was told, and all that it said. */
    val passed = java.io.ByteArrayOutputStream()

    init {
        thread(isDaemon = true, name = "memory-sshd") {
            runCatching { while (true) socket.accept().let { s -> Connection(s).also { connections += it }.start() } }
        }
    }

    fun last(): Connection = connections.last()

    /** Known to the phone as this machine, with this key. */
    fun host(name: String = "desk") = SshHost(name, listOf(address), "me", listOf(hostKey))

    override fun close() {
        socket.close()
        connections.forEach { it.drop() }
    }

    private fun keyBlob() = string("ssh-ed25519") + string(own.generatePublicKey().encoded)

    inner class Connection(private val s: Socket) {
        /** Messages by number, and global requests by name. */
        val heard = ConcurrentHashMap<String, Int>()
        val users = CopyOnWriteArrayList<String>()
        val commands = CopyOnWriteArrayList<String>()

        /** Nothing goes out any more; what comes in is still read and acknowledged by the kernel. */
        @Volatile
        var silent = false

        /** Nothing is read any more, so what the phone sends piles up and its writes block. */
        @Volatile
        var stalled = false

        /** As much as the way carries. One queue for everything, so an answer comes after the file that was before it. */
        @Volatile
        var bytesPerSec = Int.MAX_VALUE

        /** So many channels at once, as with OpenSSH's MaxSessions. */
        @Volatile
        var mostChannels = Int.MAX_VALUE

        /** Those that are open now, each with the number of bytes that the phone takes in on it. */
        private val channels = ConcurrentHashMap<Int, AtomicLong>()
        val open: Int get() = channels.size

        /** Of what floods. */
        val flooded = AtomicLong()

        @Volatile
        var ended = false
            private set

        private val input = DataInputStream(s.getInputStream().buffered())
        private val out = s.getOutputStream()
        private val queue = LinkedBlockingQueue<ByteArray>()
        private var dec: Cipher? = null
        private var enc: Cipher? = null
        private lateinit var macOut: Mac
        private var sent = 0
        private val waiting = ConcurrentHashMap<Int, String>()
        private val closing = ConcurrentHashMap.newKeySet<Int>()

        private val running = ConcurrentHashMap<Int, Process>()

        fun times(what: String) = heard[what] ?: 0

        /** As when the machine's sshd ends: the phone hears of it at once. */
        fun drop() = s.close()

        internal fun start() = thread(isDaemon = true, name = "memory-sshd-connection") {
            runCatching { serve() }
            ended = true
            s.close()
            running.values.forEach { runCatching { it.outputStream.close() } } // as sshd does: it closes what it holds, and kills nothing
        }

        private fun serve() {
            handshake()
            thread(isDaemon = true, name = "memory-sshd-sender") {
                runCatching {
                    while (true) {
                        val payload = queue.take()
                        if (bytesPerSec != Int.MAX_VALUE) Thread.sleep(payload.size * 1000L / bytesPerSec)
                        if (!silent) write(payload)
                    }
                }
            }
            while (true) handle(read())
        }

        private fun handle(p: ByteArray) {
            val b = ByteBuffer.wrap(p, 1, p.size - 1)
            when (val type = p[0].toInt() and 0xff) {
                1 -> throw java.io.EOFException("goodbye")
                5 -> queue += byteArrayOf(6) + string(b.text())
                50 -> { users += b.text(); queue += if (refuses) byteArrayOf(51) + string("publickey") + byteArrayOf(0) else byteArrayOf(52) }
                80 -> { heard.merge(b.text(), 1, Int::plus); if (b.get() != 0.toByte()) queue += byteArrayOf(82) } // OpenSSH: "unknown request" is an answer
                90 -> {
                    b.text(); val id = b.getInt()
                    if (open >= mostChannels) queue += byteArrayOf(92) + int(id) + int(1) + string("open failed") + string("")
                    else { channels[id] = AtomicLong(b.getInt().toLong()); queue += byteArrayOf(91) + int(id) + int(id) + int(Int.MAX_VALUE) + int(PACKET) }
                }
                93 -> { val id = b.getInt(); channels[id]?.addAndGet(b.getInt().toLong()) }
                98 -> {
                    val id = b.getInt(); val exec = b.text() == "exec"; val reply = b.get() != 0.toByte(); val command = if (exec) b.text() else ""
                    if (reply) queue += byteArrayOf(if (command.startsWith("refused")) 100 else 99) + int(id)
                    if (exec && !command.startsWith("refused")) run(id, command)
                }
                94 -> { val id = b.getInt(); heard.merge("94", 1, Int::plus); running[id]?.let { p -> runCatching { p.outputStream.run { write(b.bytes().also(passed::writeBytes)); flush() } } } }
                96 -> { val id = b.getInt(); running[id]?.let { runCatching { it.outputStream.close() } } ?: if (waiting[id]?.startsWith("deaf") == false) finish(id) else {} }
                97 -> {
                    val id = b.getInt()
                    running[id]?.let { runCatching { it.outputStream.close() } }
                    synchronized(waiting) { waiting -= id; channels -= id; if (!closing.remove(id)) queue += byteArrayOf(97) + int(id) }
                }
                else -> heard.merge("$type", 1, Int::plus)
            }
        }

        private fun run(id: Int, command: String) {
            commands += command
            waiting[id] = command
            val (word, rest) = command.split(' ', limit = 2) + ""
            when (word) {
                "true" -> finish(id)
                "echo" -> { say(id, "$rest\n"); finish(id) }
                "pour" -> { var left = rest.toInt(); while (left > 0) { val n = minOf(left, 1_000); say(id, "x".repeat(n - 1) + "\n"); left -= n }; finish(id) }
                "flood" -> thread(isDaemon = true, name = "memory-sshd-flood") {
                    val (lines, length) = rest.split(' ').map { it.toInt() }
                    repeat(lines) { for (part in ("x".repeat(length) + "\n").chunked(PACKET)) flood(id, part) }
                    finish(id)
                }
                "python3" -> really(id, command)
            }
        }

        private fun really(id: Int, command: String) {
            val process = ProcessBuilder("sh", "-c", shell + command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            running[id] = process
            processes += process
            thread(isDaemon = true, name = "memory-sshd-process") {
                val piece = ByteArray(16_384)
                while (true) {
                    val n = process.inputStream.read(piece)
                    if (n < 0) break
                    // Nothing goes out for a channel that is closed: sshj would end the connection for it, and be right.
                    synchronized(waiting) { if (waiting.containsKey(id)) queue += byteArrayOf(94) + int(id) + string(piece.copyOf(n).also(passed::writeBytes)) }
                }
                synchronized(waiting) { if (waiting.containsKey(id)) finish(id) }
            }
        }

        /** No more than the phone takes in, as a real one does. */
        private fun flood(id: Int, text: String) {
            while (true) {
                val room = channels[id] ?: return
                if (room.get() >= text.length) { room.addAndGet(-text.length.toLong()); break }
                Thread.sleep(1)
            }
            flooded.addAndGet(text.length.toLong())
            say(id, text)
        }

        /** A line from the command that runs as the [nth] on this connection. */
        fun say(line: String, nth: Int = 0) = say(waiting.keys.sorted()[nth], line + "\n")

        /** What [command] says, as it is: a line only if it ends as one. */
        fun tell(command: String, text: String) = say(id(command), text)

        /** [command] is over by itself. */
        fun over(command: String) = finish(id(command))

        private fun id(command: String) = waiting.entries.first { it.value == command }.key

        private fun say(id: Int, text: String) { queue += byteArrayOf(94) + int(id) + string(text) }

        private fun finish(id: Int) {
            waiting.remove(id) ?: return
            closing += id
            queue += byteArrayOf(98) + int(id) + string("exit-status") + byteArrayOf(0) + int(0)
            queue += byteArrayOf(96) + int(id)
            queue += byteArrayOf(97) + int(id)
        }

        private fun handshake() {
            val mine = "SSH-2.0-memory"
            out.write("$mine\r\n".toByteArray()); out.flush()
            val theirs = StringBuilder().apply { while (true) { val c = input.readByte().toInt().toChar(); if (c == '\n') break; if (c != '\r') append(c) } }.toString()
            val offer = byteArrayOf(20) + ByteArray(16) + listOf("curve25519-sha256", "ssh-ed25519", "aes128-ctr", "aes128-ctr", "hmac-sha2-256", "hmac-sha2-256", "none", "none", "", "")
                .map(::string).reduce(ByteArray::plus) + ByteArray(5)
            write(offer)
            val theirOffer = read()
            val point = read().copyOfRange(5, 37)
            val secret = X25519PrivateKeyParameters(SecureRandom())
            val shared = ByteArray(32).also { X25519Agreement().apply { init(secret) }.calculateAgreement(X25519PublicKeyParameters(point, 0), it, 0) }
            val k = string(BigInteger(1, shared).toByteArray())
            val h = sha256(string(theirs) + string(mine) + string(theirOffer) + string(offer) + string(keyBlob()) + string(point) + string(secret.generatePublicKey().encoded) + k)
            val signature = Ed25519Signer().apply { init(true, own); update(h, 0, h.size) }.generateSignature()
            write(byteArrayOf(31) + string(keyBlob()) + string(secret.generatePublicKey().encoded) + string(string("ssh-ed25519") + string(signature)))
            write(byteArrayOf(21))
            read() // their NEWKEYS
            val keys = ('A'..'F').map { sha256(k + h + byteArrayOf(it.code.toByte()) + h) }
            fun aes(mode: Int, key: Int, iv: Int) = Cipher.getInstance("AES/CTR/NoPadding").apply { init(mode, SecretKeySpec(keys[key].copyOf(16), "AES"), IvParameterSpec(keys[iv].copyOf(16))) }
            macOut = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(keys[5], "HmacSHA256")) }
            dec = aes(Cipher.DECRYPT_MODE, 2, 0)
            enc = aes(Cipher.ENCRYPT_MODE, 3, 1)
        }

        private fun write(payload: ByteArray) {
            val block = if (enc == null) 8 else 16
            var pad = block - (5 + payload.size) % block
            if (pad < 4) pad += block
            val packet = int(1 + payload.size + pad) + byteArrayOf(pad.toByte()) + payload + ByteArray(pad)
            out.write(enc?.let { c -> c.update(packet) + macOut.apply { update(int(sent)) }.doFinal(packet) } ?: packet)
            out.flush()
            sent++
        }

        private fun read(): ByteArray {
            while (stalled) Thread.sleep(20)
            val first = input.readNBytes(16).also { if (it.size < 16) throw java.io.EOFException() }.let { dec?.update(it) ?: it }
            val size = ByteBuffer.wrap(first).getInt()
            val rest = ByteArray(size + 4 - 16).also(input::readFully).let { r -> if (r.isEmpty()) r else dec?.update(r) ?: r }
            if (dec != null) input.readFully(ByteArray(32)) // the MAC: the tests do not forge
            return (first + rest).let { it.copyOfRange(5, it.size - it[4]) }
        }
    }

    private companion object {
        const val PACKET = 32_768
        fun int(v: Int): ByteArray = ByteBuffer.allocate(4).putInt(v).array()
        fun string(b: ByteArray): ByteArray = int(b.size) + b
        fun string(s: String): ByteArray = string(s.toByteArray())
        fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
        fun ByteBuffer.bytes() = ByteArray(getInt()).also(::get)
        fun ByteBuffer.text() = String(bytes())
    }
}

package com.yorahm.watch

import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.system.Adapter
import com.yorahm.core.system.SessionLines
import com.yorahm.core.system.SessionSystems
import com.yorahm.ssh.Address
import com.yorahm.ssh.HostKey
import com.yorahm.ssh.Reached
import com.yorahm.ssh.SshConnection
import com.yorahm.ssh.SshConnector
import com.yorahm.ssh.SshCredentials
import com.yorahm.ssh.SshFailure
import com.yorahm.ssh.SshHost
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow

/** Scripted SSH: the test decides when connects fail, what each stream says, and when it ends. [systems] = the session systems that the phone knows. */
class FakeSsh(private val systems: SessionSystems = SessionSystems.KNOWN) : SshConnector {
    /** What a machine says when it is asked which session systems it has, by its name. Where nothing is given that is hc; null: it says nothing. */
    val has = mutableMapOf<String, String?>()

    /** The command that says so goes on afterwards. */
    var lingers = false

    /** A system that is not on the machine: the command for its stream ends at once. */
    private fun lacks(host: String, command: String): Boolean {
        val whose = systems.all.find { command in listOf(it.full, it.background(true), it.background(false)) }
        return whose != null && has.getOrDefault(host, HC)?.let(systems::found)?.contains(whose) == false
    }

    /** How long each answer of a new connection is under way, from the first one on ([Conn.answerMs]). */
    var answersMs = 0L

    /** [through] = the connection that it leads through, and takes along when it closes. */
    inner class Conn(val host: String, var keepAliveSec: Int = 60, val through: Conn? = null) : SshConnection {
        val streams = mutableListOf<Stream>()
        var closed = false
        init { made += this }
        var probeOk = true

        /** False: the machine answers, and lets no stream begin. */
        var takesStreams = true
        private var broken = false

        private val over = CompletableDeferred<Unit>()
        override suspend fun ended() = over.await()

        /** Everything on it fails, and so does what is begun afterwards. */
        fun breaks() { broken = true; over.complete(Unit); streams.forEach { it.fails() } }

        /** How often it was asked which session systems it has. That is no stream. */
        var questions = 0
            private set
        private fun answer() = flow {
            questions++
            if (broken || !takesStreams) error("connection reset")
            val said = has.getOrDefault(host, HC)
            if (answerMs > 0) delay(answerMs)
            said?.lines()?.forEach { emit(it) }
            if (said == null || lingers) { over.await(); error("connection reset") }
        }

        /** What exec answers besides the probe (`true`); the conversation tests script the helper's replies here. */
        var reply: (String) -> String = { "" }
        val execs = mutableListOf<String>()

        /** What was asked of the helpers since the last time, word by word: of what travels as base64, those at [text] made readable. */
        fun asked(vararg text: Int): List<List<String>> = execs.map { command ->
            command.substringAfter("sys.argv[1])))' ").split(" ").drop(1)
                .mapIndexed { i, word -> if (i in text && word != "-") java.util.Base64.getDecoder().decode(word).decodeToString() else word }
        }.also { execs.clear() }
        /** How long an answer is under way. What was asked for is done by then: a caller that gives up does not undo it. */
        var answerMs = answersMs
        /** What went along with a command, in order. */
        val inputs = mutableListOf<ByteArray>()
        override suspend fun exec(command: String, input: ByteArray): String { inputs += input; return exec(command) }
        override suspend fun exec(command: String): String {
            execs += command
            if (!probeOk || broken) error("probe failed")
            val said = if (command == "true") "" else reply(command)
            if (answerMs > 0) delay(answerMs)
            return said
        }
        override fun lines(command: String): Flow<String> = if (gone) flow { error("connection abort") } else if (command == systems.here) answer() else
            Stream(command) { if (live[host] === this) breaks() }.also { streams += it; if (broken || !takesStreams) it.fails() else if (lacks(host, command)) it.ends() }.lines()
        /** It has ended by itself, with the phone's address for one. */
        private var gone = false
        fun go() { gone = true; probeOk = false; over.complete(Unit); streams.forEach { it.drop() } }
        val files = mutableMapOf<String, ByteArray>()
        override suspend fun upload(remotePath: String, input: java.io.InputStream): String {
            val absolute = if (remotePath.startsWith("/")) remotePath else "/home/u/$remotePath"
            delay(answerMs)
            files[absolute] = input.readBytes(); return absolute
        }
        override suspend fun download(remotePath: String, output: java.io.OutputStream, maxBytes: Long): Long {
            val bytes = files[remotePath] ?: error("no such file")
            if (bytes.size > maxBytes) throw com.yorahm.ssh.TooLarge(bytes.size.toLong(), maxBytes)
            delay(answerMs)
            output.write(bytes); return bytes.size.toLong()
        }
        /** Of those that do not answer the phone itself, the ones that this machine reaches. */
        override suspend fun reach(host: SshHost, at: Address): Reached {
            if (host.name !in beyond) throw SshFailure(SshFailure.Why.NO_ANSWER, "${host.name}: from there neither")
            return object : Reached {
                override fun close() {}
                override suspend fun logIn(credentials: SshCredentials, keepAliveSec: Int): SshConnection {
                    connects[host.name] = (connects[host.name] ?: 0) + 1
                    return Conn(host.name, keepAliveSec, through = this@Conn).also { live[host.name] = it }
                }
            }
        }
        val keepAlives = mutableListOf<Int>()
        override fun setKeepAlive(sec: Int) { keepAliveSec = sec; keepAlives += sec }
        override var quietMs = 0L
        var hasNetwork = true
        override fun setReachable(yes: Boolean) { hasNetwork = yes }
        override suspend fun size(remotePath: String): Long = (files[remotePath] ?: error("no such file")).size.toLong().also { delay(answerMs) }
        override suspend fun readRange(remotePath: String, offset: Long, length: Int): ByteArray {
            val bytes = files[remotePath] ?: error("no such file")
            delay(answerMs)
            return bytes.copyOfRange(offset.toInt().coerceAtMost(bytes.size), (offset + length).toInt().coerceAtMost(bytes.size))
        }
        /** What happens while it says goodbye, which may take a second. */
        var onClose: () -> Unit = {}
        override fun close() { closed = true; over.complete(Unit); streams.forEach { it.channel.close() }; through?.close(); onClose.also { onClose = {} }() }
    }

    class Stream(val command: String, private val reset: () -> Unit = {}) {
        val channel = Channel<String>(Channel.UNLIMITED)

        /** Somebody listens to it. */
        var heard = false
            private set
        internal fun lines() = channel.receiveAsFlow().onStart { heard = true }.onCompletion { heard = false }
        fun say(vararg lines: String) = lines.forEach { channel.trySend(it) }

        /** The connection breaks, if it is one that was dialled, and this stream with it. */
        fun drop() { reset(); fails() }

        /** This one alone: the connection goes on. */
        fun fails() { channel.close(IllegalStateException("connection reset")) }

        /** Its command has ended. */
        fun ends() { channel.close() }
    }

    val connects = mutableMapOf<String, Int>()
    val failNext = mutableMapOf<String, Int>()
    val live = mutableMapOf<String, Conn>()

    /** Every connection that was made to a machine, in their order. */
    val made = mutableListOf<Conn>()
    fun made(host: String) = made.filter { it.host == host }

    /** Every attempt from where the phone is. */
    val tried = mutableListOf<String>()

    /** What happens as the next one is made. */
    var onConnect: (Conn) -> Unit = {}

    /** Machines that do not answer where the phone is, and those of them that another machine reaches. */
    val away = mutableSetOf<String>()
    val beyond = mutableSetOf<String>()

    override suspend fun reach(host: SshHost, at: Address): Reached {
        tried += host.name
        if (host.name in away) throw SshFailure(SshFailure.Why.NO_ANSWER, "${host.name}: no answer")
        return super.reach(host, at)
    }

    override suspend fun connect(host: SshHost, credentials: SshCredentials, keepAliveSec: Int): SshConnection {
        connects[host.name] = (connects[host.name] ?: 0) + 1
        val fails = failNext[host.name] ?: 0
        if (fails > 0) {
            failNext[host.name] = fails - 1
            error("${host.name}: connect refused")
        }
        // A second one to a machine that has one is only a way to others: the first keeps its place.
        return Conn(host.name, keepAliveSec).also { if (keepAliveSec > 0 || host.name !in live) live[host.name] = it; onConnect.also { onConnect = {} }(it) }
    }

    fun stream(host: String): Stream = live.getValue(host).streams.last()

    /** The last one that runs this command. */
    fun stream(host: String, command: String): Stream = live.getValue(host).streams.last { it.command == command }

    companion object {
        private val HC = there(HcSystem)

        /** The answer of a machine that has these; [silent]: and these, which give no answer. */
        fun there(vararg systems: SessionSystem, silent: List<SessionSystem> = emptyList()) =
            """{"systems":[${(systems.map { """{"system":"${it.name}","version":"1.2.3","running":true}""" } + silent.map { """{"no_answer":"timeout","system":"${it.name}"}""" }).joinToString(",")}]}"""

        val credentials = SshCredentials("key")
        /** Without a key a machine is not dialled at all. */
        val key = HostKey("ssh-ed25519", "AAAAC3NzaC1lZDI1NTE5AAAAIIXJgoW6AZTbOx8PvOLLNk8t/BjBVWP+xEjoelG9stkA")
        val hosts = listOf("desk" to "100.0.0.1", "server" to "100.0.0.2", "nas" to "100.0.0.3").map { (name, address) -> SshHost(name, listOf(Address(address)), "u", listOf(key)) }
    }
}

/** A session system that tells whole records, as all of them do but hc, with its lines. Nobody runs its commands. [types]: the phone can type there. */
class WholeRecords(override val name: String, override val letter: String, types: Boolean = false) : SessionSystem {
    private val files = listOf("/systems/other.py")
    override val adapter = Adapter(files, files, files, presses = if (types) files + "/systems/other_types.py" else null)
    override val full = "$name, everything"
    override fun background(includeWorking: Boolean) = "$name, what may ring" + if (includeWorking) ", and work" else ""
    override fun parse(line: String): HcMessage = SessionLines.parse(line)

    fun record(id: String, state: String, turn: Long, alive: Boolean = true) =
        """{"address":"$id","state":"${if (alive) "live" else "finished"}","status":{"app":"claude-code","state":"$state"},"turn":$turn}"""
    fun session(id: String, state: String, turn: Long) = """{"session":${record(id, state, turn)}}"""
    fun removed(id: String) = """{"removed":"$id"}"""
    fun list(vararg records: String, running: Boolean = true, can: List<String> = listOf("read")) =
        """{"system":"$name","can":[${can.joinToString(",") { "\"$it\"" }}],"running":$running,"terminals":[${records.joinToString(",")}]}"""
}

/** hc lines in the observed shapes (same as core's test helper). */
object Hc {
    fun snapshot(seq: Long, vararg terminals: String) = """{"channel":null,"seq":$seq,"terminals":[${terminals.joinToString(",")}]}"""
    fun missed(seq: Long, vararg terminals: String) = """{"jsonrpc":"2.0","method":"missed","params":{"seq":$seq,"terminals":[${terminals.joinToString(",")}]}}"""
    fun terminal(address: String, state: String?, turn: Int = 1) =
        """{"address":"$address","name":"n","state":"live","status":${state?.let { """{"app":"claude-code","state":"$it"}""" } ?: "null"},"turn":$turn,"parent":null}"""
    fun created(seq: Long, terminal: String) = """{"jsonrpc":"2.0","method":"event","params":{"data":${terminal(terminal, null, 0)},"seq":$seq,"terminal":"$terminal","type":"created"}}"""
    fun removed(seq: Long, terminal: String) = """{"jsonrpc":"2.0","method":"event","params":{"data":{},"seq":$seq,"terminal":"$terminal","type":"removed"}}"""
    fun status(seq: Long, terminal: String, state: String) =
        """{"jsonrpc":"2.0","method":"event","params":{"data":{"records":{},"reported":true,"status":{"app":"claude-code","state":"$state"}},"seq":$seq,"terminal":"$terminal","type":"status"}}"""
}

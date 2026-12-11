package com.yorahm.watch

import com.yorahm.ssh.SshConnection
import com.yorahm.ssh.SshConnector
import com.yorahm.ssh.SshCredentials
import com.yorahm.ssh.SshHost
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import java.io.File

/** Scripted SSH: the test decides when connects fail, what each stream says, and when it ends. */
class FakeSsh : SshConnector {
    inner class Conn(val host: String, var keepAliveSec: Int = 60) : SshConnection {
        val streams = mutableListOf<Stream>()
        var closed = false
        var probeOk = true
        /** What exec answers besides the probe (`true`); the conversation tests script the helper's replies here. */
        var reply: (String) -> String = { "" }
        val execs = mutableListOf<String>()
        override suspend fun exec(command: String): String {
            execs += command
            if (!probeOk) error("probe failed")
            return if (command == "true") "" else reply(command)
        }
        override fun lines(command: String): Flow<String> = Stream(command).also { streams += it }.channel.receiveAsFlow()
        val files = mutableMapOf<String, ByteArray>()
        override suspend fun upload(remotePath: String, input: java.io.InputStream): String {
            val absolute = if (remotePath.startsWith("/")) remotePath else "/home/u/$remotePath"
            files[absolute] = input.readBytes(); return absolute
        }
        override suspend fun download(remotePath: String, output: java.io.OutputStream, maxBytes: Long): Long {
            val bytes = files[remotePath] ?: error("no such file")
            if (bytes.size > maxBytes) throw com.yorahm.ssh.TooLarge(bytes.size.toLong(), maxBytes)
            output.write(bytes); return bytes.size.toLong()
        }
        override fun setKeepAlive(sec: Int) { keepAliveSec = sec }
        override suspend fun size(remotePath: String): Long = (files[remotePath] ?: error("no such file")).size.toLong()
        override suspend fun readRange(remotePath: String, offset: Long, length: Int): ByteArray {
            val bytes = files[remotePath] ?: error("no such file")
            return bytes.copyOfRange(offset.toInt().coerceAtMost(bytes.size), (offset + length).toInt().coerceAtMost(bytes.size))
        }
        override fun close() { closed = true; streams.forEach { it.channel.close() } }
    }

    class Stream(val command: String) {
        val channel = Channel<String>(Channel.UNLIMITED)
        fun say(vararg lines: String) = lines.forEach { channel.trySend(it) }
        fun drop() = channel.close(IllegalStateException("connection reset"))
    }

    val connects = mutableMapOf<String, Int>()
    val failNext = mutableMapOf<String, Int>()
    val live = mutableMapOf<String, Conn>()

    override suspend fun connect(host: SshHost, credentials: SshCredentials, keepAliveSec: Int): SshConnection {
        connects[host.name] = (connects[host.name] ?: 0) + 1
        val fails = failNext[host.name] ?: 0
        if (fails > 0) {
            failNext[host.name] = fails - 1
            error("${host.name}: connect refused")
        }
        return Conn(host.name, keepAliveSec).also { live[host.name] = it }
    }

    fun stream(host: String): Stream = live.getValue(host).streams.last()

    companion object {
        val credentials = SshCredentials("key", File("/dev/null"))
        val hosts = listOf(SshHost("desk", "100.0.0.1", "u"), SshHost("server", "100.0.0.2", "u"), SshHost("nas", "100.0.0.3", "u"))
    }
}

/** hc lines in the observed shapes (same as core's test helper). */
object Hc {
    fun snapshot(seq: Long, vararg terminals: String) = """{"channel":null,"seq":$seq,"terminals":[${terminals.joinToString(",")}]}"""
    fun terminal(address: String, state: String?, turn: Int = 1) =
        """{"address":"$address","name":"n","state":"live","status":${state?.let { """{"app":"claude-code","state":"$it"}""" } ?: "null"},"turn":$turn,"parent":null}"""
    fun status(seq: Long, terminal: String, state: String) =
        """{"jsonrpc":"2.0","method":"event","params":{"data":{"records":{},"reported":true,"status":{"app":"claude-code","state":"$state"}},"seq":$seq,"terminal":"$terminal","type":"status"}}"""
}

package com.yorahm.core.state

import com.yorahm.core.hc.HcStreamParser

/** Builds `hc events --json` lines in the shape observed on 2026-11-28, so state tests go through the real parser. */
object Lines {
    fun snapshot(seq: Long, vararg terminals: String) =
        """{"channel":null,"seq":$seq,"terminals":[${terminals.joinToString(",")}]}"""

    fun terminal(address: String, state: String?, turn: Int = 1, parent: String? = null, msg: String? = null): String {
        val msgJson = msg?.let { ""","msg":"$it"""" } ?: ""
        val status = state?.let { """{"app":"claude-code"$msgJson,"state":"$it"}""" } ?: "null"
        val parentJson = parent?.let { "\"$it\"" } ?: "null"
        return """{"address":"$address","name":"n","state":"live","status":$status,"turn":$turn,"parent":$parentJson}"""
    }

    fun status(seq: Long, terminal: String, state: String?, msg: String? = null): String {
        val msgJson = msg?.let { ""","msg":"$it"""" } ?: ""
        val status = state?.let { """{"app":"claude-code"$msgJson,"state":"$it"}""" } ?: "null"
        return """{"jsonrpc":"2.0","method":"event","params":{"data":{"records":{},"reported":true,"status":$status},"seq":$seq,"terminal":"$terminal","type":"status"}}"""
    }

    fun turn(seq: Long, terminal: String, turn: Int) =
        """{"jsonrpc":"2.0","method":"event","params":{"data":{"state":"done","turn":$turn},"seq":$seq,"terminal":"$terminal","type":"turn"}}"""

    fun heartbeat(seq: Long) = """{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":$seq}}"""

    /** Each line is received at [nowMs] (state tests that care about time pass it; the rest use 0). */
    fun StreamState.feed(vararg lines: String, nowMs: Long = 0): StreamState =
        lines.fold(this) { s, l -> s.apply(HcStreamParser.parse(l), nowMs) }
}

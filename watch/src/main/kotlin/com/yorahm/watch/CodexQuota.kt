package com.yorahm.watch

import com.yorahm.core.state.ownerOf
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.CodexTranscript.UsageReport


data class CodexQuotaReading(
    val source: String,
    val report: UsageReport,
    val checkedAtMs: Long?,
    val account: String? = null,
    val stale: Boolean = false,
) : QuotaReading {
    val updatedAtMs: Long? get() = checkedAtMs ?: report.reportedAt?.toEpochMilli()
    fun usable(nowMs: Long): Boolean = report.limits.any { it.active(nowMs) != null }
}

data class CodexQuotaHost(
    val accounts: Map<String, CodexQuotaReading> = emptyMap(),
    val terminals: Map<String, String> = emptyMap(),
    val recent: Map<String, CodexQuotaReading> = emptyMap(),
) : QuotaHost<CodexQuotaHost, CodexTranscript.AccountUsageBatch> {
    override fun offline(): CodexQuotaHost = copy(accounts = accounts.mapValues { (_, reading) -> reading.copy(stale = true) })

    override fun refresh(host: String, batch: CodexTranscript.AccountUsageBatch?, nowMs: Long): CodexQuotaHost {
        if (batch == null) return offline()
        val accounts = buildMap {
            for ((profile, reply) in batch.profiles) {
                val reading = when (reply.status) {
                    "ready" -> CodexQuotaReading(
                        source = if (profile == batch.defaultProfile) host else
                            batch.terminals.entries.firstOrNull { it.value == profile }?.let { "$host/${it.key}" } ?: host,
                        report = UsageReport(limits = reply.limits), checkedAtMs = nowMs, account = reply.account,
                    )
                    "retry" -> this@CodexQuotaHost.accounts[profile]?.copy(stale = true)
                    else -> null
                }
                if (reading != null) put(profile, reading)
            }
        }
        val recent = batch.recent.mapValues { (terminal, report) ->
            CodexQuotaReading("$host/$terminal", report, checkedAtMs = null, stale = true)
        }
        return CodexQuotaHost(accounts, batch.terminals, recent)
    }
}

class CodexQuotaView(private val hosts: Map<String, CodexQuotaHost>) {
    private fun preferred(values: List<CodexQuotaReading>): CodexQuotaReading? =
        values.maxWithOrNull(compareBy<CodexQuotaReading> { !it.stale }.thenBy { it.updatedAtMs ?: 0 })

    fun forSession(address: String, nowMs: Long): CodexQuotaReading? {
        val host = hosts[ownerOf(address)] ?: return null
        val terminal = address.substringAfter('/')
        val direct = host.terminals[terminal]?.let(host.accounts::get)
        val id = direct?.account
        if (id != null) {
            val sameAccount = hosts.values.flatMap { it.accounts.values }.filter { it.account == id }
            preferred(sameAccount.filter { it.usable(nowMs) })?.let { return it }
        }
        return direct?.takeIf { it.usable(nowMs) } ?: host.recent[terminal]?.takeIf { it.usable(nowMs) }
    }

    fun summaries(nowMs: Long): List<CodexQuotaReading> {
        val official = hosts.values.flatMap { it.accounts.values }.filter { it.usable(nowMs) }
        val identified = official.filter { it.account != null }.groupBy { it.account }
        val separate = official.filter { it.account == null }
        val recent = hosts.values.filter { host -> host.accounts.values.none { it.usable(nowMs) } }
            .mapNotNull { host -> preferred(host.recent.values.filter { it.usable(nowMs) }) }
        return (identified.values.mapNotNull(::preferred) + separate + recent).sortedBy { it.source }
    }

    fun hasData(): Boolean = hosts.values.any { it.accounts.isNotEmpty() || it.recent.isNotEmpty() }
}

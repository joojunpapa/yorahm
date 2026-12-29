package com.yorahm.watch

import com.yorahm.core.state.ownerOf
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.AgyTranscript.QuotaGroup

/**
 * Antigravity CLI (agy) official quota state across connected hosts (D236).
 * Preserves per-profile readings without merging across hosts unless verified, clears cache
 * on explicit logout/unauthenticated responses, and marks stale on transient errors or offline.
 */
data class AgyQuotaReading(
    val source: String,
    val groups: List<QuotaGroup>,
    val checkedAtMs: Long?,
    val stale: Boolean = false,
) : QuotaReading {
    fun usable(nowMs: Long): Boolean = groups.any { g -> g.buckets.any { it.active(nowMs) != null } }
}

data class AgyQuotaHost(
    val accounts: Map<String, AgyQuotaReading> = emptyMap(),
    val terminals: Map<String, String> = emptyMap(),
    val status: String? = null,
) : QuotaHost<AgyQuotaHost, AgyTranscript.AccountUsageBatch> {
    override fun offline(): AgyQuotaHost = copy(accounts = accounts.mapValues { (_, reading) -> reading.copy(stale = true) })

    override fun refresh(host: String, batch: AgyTranscript.AccountUsageBatch?, nowMs: Long): AgyQuotaHost {
        if (batch == null) return offline()
        val accounts = buildMap {
            for ((profile, reply) in batch.profiles) {
                val reading = when (reply.status) {
                    "ready" -> AgyQuotaReading(
                        source = if (profile == batch.defaultProfile) host else
                            batch.terminals.entries.firstOrNull { it.value == profile }?.let { "$host/${it.key}" } ?: host,
                        groups = reply.groups,
                        checkedAtMs = nowMs,
                    )
                    "retry" -> this@AgyQuotaHost.accounts[profile]?.copy(stale = true)
                    else -> null // unauthenticated, missing, unsupported clear previous cache
                }
                if (reading != null) put(profile, reading)
            }
        }
        val defaultStatus = batch.profiles[batch.defaultProfile]?.status
        return AgyQuotaHost(accounts, batch.terminals, defaultStatus)
    }
}

class AgyQuotaView(private val hosts: Map<String, AgyQuotaHost>) {
    private fun preferred(values: List<AgyQuotaReading>): AgyQuotaReading? =
        values.maxWithOrNull(compareBy<AgyQuotaReading> { !it.stale }.thenBy { it.checkedAtMs ?: 0 })

    fun forSession(address: String, nowMs: Long): AgyQuotaReading? {
        val host = hosts[ownerOf(address)] ?: return null
        val terminal = address.substringAfter('/')
        val direct = host.terminals[terminal]?.let(host.accounts::get)
        return direct?.takeIf { it.usable(nowMs) }
            ?: preferred(host.accounts.values.filter { it.usable(nowMs) })
    }

    fun summaries(nowMs: Long): List<AgyQuotaReading> =
        hosts.values.flatMap { it.accounts.values }.filter { it.usable(nowMs) }.sortedBy { it.source }

    fun statusForHost(host: String): String? = hosts[host]?.status

    fun unauthenticated(): Boolean =
        hosts.values.any { it.status == "unauthenticated" } && hosts.values.none { it.accounts.isNotEmpty() }

    fun missing(): Boolean =
        hosts.isNotEmpty() && hosts.values.all { it.status == "missing" }

    fun hasData(): Boolean = hosts.values.any { it.accounts.isNotEmpty() }
}

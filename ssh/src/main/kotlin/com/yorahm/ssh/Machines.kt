package com.yorahm.ssh

/**
 * The machines the phone knows, and which of them keeps the connection while the app is closed (D171: the first one until another is
 * picked). What changes a list is here, because it decides what is trusted: only [trusting] and a pairing give a machine a key.
 */
data class Machines(val list: List<SshHost> = emptyList(), val backgroundHost: String = "") {
    companion object {
        /** [picked] counts when there is such a machine. */
        fun of(list: List<SshHost>, picked: String?) = Machines(list, picked?.takeIf { name -> list.any { it.name == name } } ?: list.firstOrNull()?.name.orEmpty())

        /** What the rows of the settings come to; each of them has to be without a [MachineRow.flaw]. Rows left empty are none. */
        fun of(rows: List<MachineRow>): Machines {
            val kept = rows.filterNot { it.empty }
            return of(kept.map { it.machine() }, kept.firstOrNull { it.background }?.name)
        }
    }

    /** One row for each machine, to be typed in. */
    fun rows(): List<MachineRow> = list.map { MachineRow(it, it.name, Addresses.show(it.addresses), it.user, it.name == backgroundHost) }

    /**
     * A person has compared the fingerprint. Only a machine without a key takes one this way: the moment in which somebody would want to
     * replace one is the moment in which another device answers at its address.
     */
    fun trusting(name: String, key: HostKey): Machines =
        copy(list = list.map { if (it.name == name && it.hostKeys.isEmpty()) it.copy(hostKeys = listOf(key)) else it })

    /** What a pairing changes besides adding: it brings the PC's whole list, in place of the one that was here. */
    fun changesTo(paired: Machines): Changes {
        val after = paired.list.associateBy { it.name }
        return Changes(
            newKeys = list.filter { it.hostKeys.isNotEmpty() }.flatMap { was ->
                paired.list.filter { now -> now.name == was.name || now.addresses.any { it in was.addresses } }
                    .filter { now -> now.hostKeys.none { it in was.hostKeys } }
                    .map { now -> NewKey(was.name, now.name, was.hostKeys.first().fingerprint, now.hostKeys.firstOrNull()?.fingerprint.orEmpty()) }
            },
            gone = list.flatMap { was ->
                val now = after[was.name] ?: return@flatMap listOf(was.name)
                (was.addresses - now.addresses.toSet()).map { "$it (${was.name})" }
            },
        )
    }

    data class Changes(val newKeys: List<NewKey>, val gone: List<String>)

    /**
     * A machine that would be known by another key: right after a reinstall, and never otherwise. It is told by its addresses as well as by its
     * name: else somebody in the PC's place had only to leave the old name out and give the address to a machine of his own, without a question.
     */
    data class NewKey(val was: String, val now: String, val known: String, val sent: String)
}

/**
 * A machine in the settings while a person types. [was] = the machine this row came from: its keys go with the row, never with a name
 * that is looked up, so two names that are swapped do not swap what is trusted.
 */
data class MachineRow(val was: SshHost?, val name: String = "", val addresses: String = "", val user: String = "", val background: Boolean = false) {
    val empty: Boolean get() = name.isBlank() && addresses.isBlank() && user.isBlank()

    /** What keeps this row from being saved, among [all] of them; null when nothing does. Nothing is left out without a word. */
    fun flaw(all: List<MachineRow>): Flaw? {
        if (empty) return null
        if (name.isBlank()) return Flaw.NoName
        // As hc names machines, since a session's address begins with it; any other name would show no sessions at all.
        if (!NAME.matches(name)) return Flaw.BadName
        if (all.count { it.name == name } > 1) return Flaw.NameTwice
        try {
            Addresses.read(addresses)
        } catch (e: Addresses.Unreadable) {
            return Flaw.Address(e)
        }
        return if (user.isBlank()) Flaw.NoUser else null
    }

    sealed interface Flaw {
        /** Still to come, rather than wrong. */
        val missing: Boolean get() = false

        data object NoName : Flaw { override val missing get() = true }
        data object BadName : Flaw
        data object NameTwice : Flaw
        data object NoUser : Flaw { override val missing get() = true }
        data class Address(val why: Addresses.Unreadable) : Flaw { override val missing get() = why.why == Addresses.Unreadable.Why.NONE }
    }

    /** It keeps its keys while its name or one of its addresses stays. When both are new it is another machine, and nobody has checked that one. */
    internal fun machine(): SshHost {
        val to = Addresses.read(addresses)
        val same = was != null && (name == was.name || to.any { it in was.addresses })
        return SshHost(name, to, user, if (same) was.hostKeys else emptyList())
    }

    companion object {
        val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    }
}

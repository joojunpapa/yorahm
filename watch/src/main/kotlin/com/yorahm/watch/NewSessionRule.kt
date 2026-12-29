package com.yorahm.watch

/**
 * What the form for a new session offers (D98, D101). A machine on which none can be begun stands there grey, with the reason (D264): somebody who
 * does not find it would take it for lost. noStart = why, null where one can be begun ([WatchState.noStart]).
 */
object NewSessionRule {
    /** The machine that is chosen as the form opens: the first on which one can be begun. "" where that is none. */
    fun first(hosts: List<String>, noStart: (host: String) -> NoStart?): String = hosts.firstOrNull { noStart(it) == null }.orEmpty()

    /**
     * The machine that is chosen from then on. What a machine has it says some seconds after it is linked: one that turns out to have nothing would stay
     * chosen in grey, beside others that can. [byHand] = somebody has chosen it, or a folder there, and nothing is changed behind their back.
     */
    fun settled(chosen: String, byHand: Boolean, hosts: List<String>, noStart: (host: String) -> NoStart?): String =
        if (byHand || chosen.isNotEmpty() && noStart(chosen) == null) chosen else first(hosts, noStart).ifEmpty { chosen }

    /** Those that are grey, and why. */
    fun grey(hosts: List<String>, noStart: (host: String) -> NoStart?): List<Pair<String, NoStart>> = hosts.mapNotNull { host -> noStart(host)?.let { host to it } }

    enum class Folders {
        /** They are on their way, so somebody may wait for them. */
        COMING,

        /** The machine is not linked, and they come once it is. Until 2026-12-28 this was told as loading, without an end. */
        NOT_LINKED,

        /** It was asked, and there was no answer to read. A path can be written all the same. */
        UNREAD,

        /** Nothing is said: they are there, or no session can be begun on it and the reason stands there. */
        NOTHING,
    }

    /** What is said of its folders. [asked]: the machine has been asked for them since it was linked, and that is over. */
    fun folders(host: String, noStart: (host: String) -> NoStart?, linked: Boolean, asked: Boolean, loaded: Boolean): Folders = when {
        loaded || host.isEmpty() || noStart(host) != null -> Folders.NOTHING
        !linked -> Folders.NOT_LINKED
        asked -> Folders.UNREAD
        else -> Folders.COMING
    }

    /** It has all that it takes, and is not on its way already. */
    fun opens(host: String, noStart: (host: String) -> NoStart?, name: String, line: String, busy: Boolean): Boolean =
        !busy && host.isNotBlank() && noStart(host) == null && name.isNotBlank() && line.isNotBlank()
}

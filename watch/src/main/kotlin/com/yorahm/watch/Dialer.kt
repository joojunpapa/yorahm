package com.yorahm.watch

import com.yorahm.ssh.Address
import com.yorahm.ssh.Reached
import com.yorahm.ssh.SshConnection
import com.yorahm.ssh.SshConnector
import com.yorahm.ssh.SshCredentials
import com.yorahm.ssh.SshFailure
import com.yorahm.ssh.SshHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A connection to a machine, the address that it was found at, and the name of the machine that it leads through, if it does. */
class Linked(val connection: SshConnection, val at: Address, val through: String? = null)

/**
 * Finds the way to one machine (D180). In a round its addresses are tried from where the phone is — in order, but not one after the other: the next one
 * starts when the one before has failed or has been silent for a moment, so a dead address costs a second and not fifteen. The first that shows the
 * machine's own key is logged in to; everything else is closed before that. When none of them does, another machine is asked to pass the phone on ([Middle]),
 * and the same begins from there. Between rounds it waits, for as long as what came of the last one makes sense of, and when the network leaves
 * nothing to try it waits for another network and not for a clock.
 */
class Dialer(
    private val host: SshHost,
    private val connector: SshConnector,
    private val credentials: SshCredentials,
    private val keepAliveSec: () -> Int,
    private val phone: StateFlow<PhoneNetwork>,
    private val around: Surroundings,
    private val backoff: Backoff,
    /** Nobody is looking, so where perhaps nobody is there the waits may grow longer. */
    private val background: () -> Boolean,
    private val clock: () -> Long,
    /** The last thing that is tried; null for that machine itself. */
    private val middle: Middle? = null,
) {
    private data class Nudges(val all: Int = 0, val forgetful: Int = 0)
    private data class Moment(val phone: PhoneNetwork, val nudges: Nudges)

    private val nudges = MutableStateFlow(Nudges())
    private val now get() = Moment(phone.value, nudges.value)
    private suspend fun moved(since: Moment) { combine(phone, nudges, ::Moment).first { differs(since, it) } }
    private fun differs(a: Moment, b: Moment) = a.nudges != b.nudges || matters(a.phone, b.phone)

    /** The addresses that the names among the machine's stood for when they were last looked up. */
    @Volatile
    private var named = emptyMap<String, List<Address>>()

    /** The addresses for which it makes a difference that the VPN has other routes now. */
    private fun rerouted(before: PhoneNetwork, now: PhoneNetwork): Set<Address> = (host.addresses + named.values.flatten())
        .filterTo(mutableSetOf()) { chance(it, before, around::ownRanges) != chance(it, now, around::ownRanges) || lacksVpn(it, before) != lacksVpn(it, now) }

    /** Whether it is another place for this machine: that the phone's VPN has other routes is none, as long as they do not lead to it or away from it. */
    fun matters(before: PhoneNetwork, now: PhoneNetwork): Boolean = before != now && (before.place != now.place || rerouted(before, now).isNotEmpty())

    /** As it stood when the last round began. What was learned below holds until that changes. */
    private var known: Moment? = null
    private val strikes = mutableMapOf<Road, Strike>()
    private val refusedAt = mutableSetOf<Road>()

    /** The way in is left out for a while: what was found out there, and until when that will do. */
    private var shut: Shut? = null

    /** How long it was left out the last time because nobody answered from there, and because the one in the middle let no further connection in. */
    private var nobodyMs = 0L
    private var doorMs = 0L

    /** The link of the machine in the middle that was last known here, and whether the last round came to the point where it was of use. */
    private var knownLink: Middle.State.There? = null
    private var wanted = false
    private val link get() = middle?.state?.value as? Middle.State.There

    /** That one as a machine to be dialled: its own link may have outlived a change of networks, at an address that no new call reaches. */
    private val toMiddle: Dialer? = middle?.let { Dialer(it.machine, connector, credentials, { 0 }, phone, around, backoff, background, clock) }

    /** How often it has had this machine on its own list, and how often when the last round began; and whether that is what this round began for. */
    private val sightings = MutableStateFlow(0)
    private var knownSightings = 0
    private var sighted = false

    /** Where the machine has shown its key, so that silence there means that it is off. The VPN belongs to it: another way there says nothing about this one. */
    private var answeredAt: Pair<Long?, Long?>? = null
    private var waited: Pair<Patience, Long>? = null

    /** An address as it is called from here, or [through] the machine in the middle: there the same one may be another device, and each has its own past. */
    private data class Road(val at: Address, val through: Boolean = false)
    private class Strike(val until: Long, val ms: Long)

    /**
     * [link] = what the machine in the middle has seen, which weighs more than what the phone sees from here; null: it could not be asked. [sighted] = it had this
     * one on its list then, and it did not answer all the same: that list is no reason any more to ask before the time is over.
     */
    private class Shut(val until: Long, val link: Link?, val sighted: Boolean = false) {
        val hasSeenNobody get() = link == Link.DOWN && !sighted
    }

    /** What came of a round. */
    private sealed interface Outcome
    private class Up(val linked: Linked) : Outcome
    private class Not(val link: Link, val patience: Patience, val through: String? = null) : Outcome

    /** How long to leave it alone after a round; [NONE] = no clock runs at all. */
    private enum class Patience { NONE, SOON, SLOW, REFUSED, STRUCK }

    /**
     * Starts a round now, from the first wait on, if none is running: the phone woke up. With [forget] also addresses that another device had, or where
     * the login was refused, count again: somebody is looking, and may just have put it right.
     */
    fun nudge(forget: Boolean) = nudges.update { Nudges(it.all + 1, if (forget) it.forgetful + 1 else it.forgetful) }

    /** The machine in the middle tells of a session on this one, so it is there: when nobody answered from there before, that is asked again now. */
    fun seen() = sightings.update { it + 1 }

    /**
     * Until there is a connection. [tell] hears how it stands meanwhile, and the name of the other machine if that is so only by way of it; a round that
     * only the clock started changes nothing before its end.
     */
    suspend fun connect(tell: suspend (Link, through: String?) -> Unit): Linked {
        var asked = true
        var middleCame = false // and nothing else has changed, so where the login was just refused from here it still would be
        while (true) {
            val at = now
            remember(at)
            val outcome = unlessMoved(at) { Round(at.phone, refusedToo = !middleCame).run { if (asked) tell(Link.CONNECTING, null) } }
            if (outcome is Up) return outcome.linked
            if (outcome is Not) tell(outcome.link, outcome.through)
            asked = outcome !is Not || pause(at, waitAfter(outcome))
            middleCame = outcome is Not && asked && !differs(at, now)
        }
    }

    /** For a machine that is linked through the middle: one look for a way of its own. Where its login was refused from here is not asked again. */
    suspend fun direct(): Linked? {
        val at = now
        remember(at)
        return (unlessMoved(at) { Round(at.phone, wayIn = false, refusedToo = false).run {} } as? Up)?.linked
    }

    /** The connection fell after [upMs]. One that held is dialled again soon; one that did not, less and less often (D85) — or at once, on another network. */
    suspend fun fell(upMs: Long) {
        if (upMs >= backoff.stableMs) waited = null
        wanted = false
        val at = now
        if (known?.let { differs(it, at) } == false) pause(at, step(Patience.SOON, backoff.firstMs, backoff.maxMs))
    }

    /** True when something has changed before the time was over. */
    private suspend fun pause(since: Moment, ms: Long?): Boolean {
        val change = combine(phone, nudges, middle?.state ?: NOWHERE, sightings) { p, n, m, seen ->
            differs(since, Moment(p, n)) || wanted && (m is Middle.State.There && m !== knownLink || seen != knownSightings && shut?.hasSeenNobody == true)
        }
        val woken = if (ms == null) change.first { it } else withTimeoutOrNull(ms) { change.first { it } } != null
        if (woken && !differs(since, now)) waited = null // by the machine in the middle
        return woken
    }

    /** What still holds of what was found out before. Routes come and go too often to begin all waits anew for them; they only change what they lead to. */
    private fun remember(at: Moment) {
        val before = known
        known = at
        if (link != null && link !== knownLink) { knownLink = link; shut = null; nobodyMs = 0; doorMs = 0 }
        val seen = sightings.value
        sighted = seen != knownSightings && shut?.hasSeenNobody == true
        knownSightings = seen
        if (sighted) shut = null
        if (before == null || before == at) return
        val elsewhere = before.phone.place != at.phone.place
        if (elsewhere || before.nudges != at.nudges) waited = null
        if (elsewhere || before.nudges.forgetful != at.nudges.forgetful) forget()
        else if (before.phone != at.phone) rerouted(before.phone, at.phone).forEach { strikes -= Road(it); refusedAt -= Road(it) }
    }

    private fun forget() {
        strikes.clear(); refusedAt.clear(); shut = null; nobodyMs = 0; doorMs = 0
        toMiddle?.forget()
    }

    /** [work], given up as soon as the network changes or somebody asks anew. Null then. */
    private suspend fun unlessMoved(at: Moment, work: suspend () -> Outcome): Outcome? {
        var outcome: Outcome? = null
        try {
            coroutineScope {
                val round = launch { outcome = work() }
                val watch = launch { moved(at); round.cancel() }
                round.join()
                watch.cancel()
            }
            return outcome
        } catch (e: CancellationException) {
            (outcome as? Up)?.linked?.connection?.close() // given up in the very moment in which it had logged in
            throw e
        }
    }

    // ── one round ────────────────────────────────────────────────────────────────────────────────────────────

    private sealed interface Candidate
    private class Call(val road: Road, val chance: Chance.Try) : Candidate

    /** The machine in the middle. Once it is reached, all addresses follow, as they are called from there. */
    private data object WayIn : Candidate

    /** What was learned on the way, for the case that nothing comes of it. */
    private class Tally { var silence = false; var sure = false; var otherKey = false; var refused = 0; var lacksVpn = false }

    private sealed interface News { val of: Candidate }
    private class Silent(override val of: Candidate) : News
    private class Failed(override val of: Candidate, val why: SshFailure.Why) : News
    private class Found(override val of: Call, val addresses: List<Address>) : News
    private class Open(override val of: WayIn) : News
    private class Got(override val of: Call, val reached: Reached) : News

    private class Win(val road: Road, val reached: Reached, val left: List<Candidate>)

    /** [refusedToo] = also where the login was refused from here before. [first] = an address that is known to have worked, ahead of all others. */
    private inner class Round(private val phone: PhoneNetwork, private val wayIn: Boolean = true, private val refusedToo: Boolean, private val first: Address? = null) {
        private val here = Tally()
        private val beyond = Tally()

        /** To the machine in the middle, for this round alone: its own link has the event stream and the person's work on it, and sshd allows ten of them on one. */
        private var passage: SshConnection? = null

        suspend fun run(begin: suspend () -> Unit): Outcome {
            wanted = false
            if (host.hostKeys.isEmpty()) return Not(Link.UNCHECKED, Patience.NONE)
            if (!phone.usable) return Not(Link.OFFLINE, Patience.NONE)
            shut?.let { if (clock() >= it.until) shut = null else wanted = true }
            val last = WayIn.takeIf { wayIn && middle != null && shut == null && callsBeyond().isNotEmpty() }
            val (new, again) = calls(listOfNotNull(first) + host.addresses)
            var open: List<Candidate> = new + again
            if (open.isNotEmpty() || last != null && middle?.state?.value != Middle.State.Away) begin()
            open = open + listOfNotNull(last)
            try {
                while (true) {
                    val win = race(open) ?: return verdict()
                    if (!win.road.through) answeredAt = placeOf(phone)
                    strikes -= win.road
                    val tally = if (win.road.through) beyond else here
                    try {
                        val connection = win.reached.logIn(credentials, keepAliveSec())
                        refusedAt -= win.road
                        nobodyMs = 0
                        if (win.road.through) passage = null // it belongs to that connection now
                        return Up(Linked(connection, win.road.at, middle?.machine?.name?.takeIf { win.road.through }))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Without an answer to the login it is silent like any other: the next round begins at the same address, and the others would never have their turn.
                        val refused = (e as? SshFailure)?.why == SshFailure.Why.REFUSED
                        if (refused) { refusedAt += win.road; tally.refused++ } else tally.silence = true
                        open = win.left.filter { tally.refused == 0 || worth(it, win.road, tally.refused) }
                    }
                }
            } finally {
                passage?.close()
            }
        }

        /**
         * After the login was refused at [refused], for the [times]th time on that way. The key's line may allow another network that the machine sees us in:
         * one more, of another kind or family, and that is it. From the other side it sees another device altogether.
         */
        private fun worth(c: Candidate, refused: Road, times: Int): Boolean {
            if (c !is Call || c.road.through != refused.through) return true
            return times == 1 && (c.chance.name || c.road.at.kind != refused.at.kind || (':' in c.road.at.host) != (':' in refused.at.host))
        }

        /** What can be tried from here, in its order, and apart from it where the login was refused before: that comes last, or not at all. */
        private fun calls(addresses: List<Address>, late: Boolean = false): Pair<List<Call>, List<Call>> {
            val all = addresses.mapNotNull { a ->
                if (lacksVpn(a, phone)) here.lacksVpn = true
                when (val c = chance(a, phone, around::ownRanges)) {
                    is Chance.Try -> if (struck(Road(a))) { here.otherKey = true; null } else Call(Road(a), if (late) c.copy(late = true) else c)
                    Chance.NeedsVpn, Chance.Elsewhere, Chance.Never -> null
                }
            }
            val (again, new) = all.sortedBy { it.chance.late }.partition { it.road in refusedAt } // a stable sort: as given, otherwise
            if (!refusedToo) here.refused += again.size
            return new to if (refusedToo) again else emptyList()
        }

        /**
         * From the machine in the middle everything is tried, also what was left out here or belonged to a stranger: that one is at home. Names it looks up
         * itself. Only what means "this very device" would be itself there.
         */
        private fun callsBeyond(): List<Call> = host.addresses.filter { it.kind != Address.Kind.THIS_PHONE && it.kind != Address.Kind.NEVER }.map { Road(it, through = true) }
            .filter { road -> !struck(road).also { if (it) beyond.otherKey = true } }.sortedBy { if (it in refusedAt) 1 else 0 }.map { Call(it, Chance.Try(sure = true)) }

        private fun struck(road: Road) = strikes[road]?.let { clock() < it.until } == true

        /** The first to show the machine's key, and who was not needed for it; null when nobody did. All others are closed when this returns. */
        private suspend fun race(all: List<Candidate>): Win? {
            val news = Channel<News>(Channel.UNLIMITED)
            val queue = ArrayDeque(all)
            val running = mutableListOf<Candidate>()
            val begun = mutableSetOf<Road>()
            var won: Got? = null
            try {
                coroutineScope {
                    var newest: Candidate? = null
                    fun next() {
                        // A name may stand for an address that is in the list as well: once is enough.
                        val c = generateSequence { queue.removeFirstOrNull() }.firstOrNull { it !is Call || begun.add(it.road) } ?: return
                        newest = c
                        val alone = running.isEmpty()
                        running += c
                        launch { news.trySend(attempt(c, alone)) }
                        val head = if (queue.firstOrNull() == WayIn) WAY_IN_MS else HEAD_START_MS
                        launch { delay(head); news.trySend(Silent(c)) }
                    }
                    /** Their turn has come: before all others, and the first of them at once. */
                    fun ahead(calls: List<Call>) { queue.addAll(0, calls); next() }
                    next()
                    while (won == null && running.isNotEmpty()) {
                        val n = news.receive()
                        if (n !is Silent) running -= n.of
                        when (n) {
                            is Silent -> {}
                            is Failed -> (n.of as? Call)?.let { failed(it, n.why) }
                            is Found -> {
                                // Some name servers answer 0.0.0.0 for what they keep from us: no more of an answer than none.
                                if (n.addresses.all { it.kind == Address.Kind.NEVER }) failed(n.of, SshFailure.Why.NO_ANSWER)
                                val (new, again) = calls(n.addresses.distinct().take(MOST_OF_A_NAME), n.of.chance.late)
                                queue.addAll(queue.indexOf(WayIn).let { if (it < 0) queue.size else it }, again)
                                if (new.isNotEmpty()) { ahead(new); continue }
                            }
                            is Open -> {
                                val calls = callsBeyond()
                                if (calls.isNotEmpty()) { ahead(calls); continue }
                            }
                            is Got -> won = n
                        }
                        if (won == null && (n.of === newest || running.isEmpty())) next()
                    }
                    coroutineContext.cancelChildren()
                }
                return won?.let { Win(it.of.road, it.reached, running + queue) }
            } catch (e: CancellationException) {
                won?.reached?.close()
                throw e
            } finally {
                // Whoever came in just now came second.
                while (true) (news.tryReceive().getOrNull() ?: break).let { if (it is Got && it !== won) it.reached.close() }
            }
        }

        private suspend fun attempt(c: Candidate, alone: Boolean): News = try {
            when {
                c !is Call -> if (open(alone)) Open(WayIn) else Failed(c, SshFailure.Why.NO_ANSWER)
                c.road.through -> Got(c, checkNotNull(passage).reach(host, c.road.at))
                c.chance.name -> Found(c, around.find(c.road.at.host, phone).map { it.copy(port = c.road.at.port) }.also { named += c.road.at.host to it })
                else -> Got(c, connector.reach(host, c.road.at))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Failed(c, (e as? SshFailure)?.why ?: SshFailure.Why.NO_ANSWER)
        }

        private fun failed(c: Call, why: SshFailure.Why) {
            val tally = if (c.road.through) beyond else here
            if (why == SshFailure.Why.OTHER_KEY) {
                tally.otherKey = true
                val ms = strikes[c.road]?.let { minOf(it.ms * 2, STRIKE_MOST_MS) } ?: STRIKE_FIRST_MS
                strikes[c.road] = Strike(clock() + ms, ms)
            } else {
                tally.silence = true
                if (c.chance.sure) tally.sure = true
            }
        }

        /** Whether the machine in the middle is reached for this round. [alone] = nothing else is being tried any more. */
        @OptIn(ExperimentalCoroutinesApi::class)
        private suspend fun open(alone: Boolean): Boolean {
            val state = checkNotNull(middle).state
            wanted = true
            // While others are being tried the wait costs nothing. It must not keep away what could be tried here again in a moment; and its coming starts a round.
            if (!alone || !here.silence) withTimeoutOrNull(MIDDLE_MS) { state.first { it != Middle.State.Coming } }
            if (state.value !is Middle.State.There) return false
            // It may be linked anew meanwhile, at another address: then that one counts. That its link falls is no reason to stop: where only its session system
            // has ended, it still leads on.
            return state.filterIsInstance<Middle.State.There>().mapLatest { goTo(it) }.first()
        }

        /** Where its own link runs first, and then as to any other machine, also where it has refused the login: the door's clock says when. Without questions of its own: those to the machine behind it go this way too. */
        private suspend fun goTo(there: Middle.State.There): Boolean {
            knownLink = there
            val to = (checkNotNull(toMiddle).Round(phone, wayIn = false, refusedToo = true, first = there.at).run {} as? Up)?.linked?.connection
            passage?.close()
            passage = to
            doorMs = if (to == null) longer(doorMs, NO_PASSAGE_FIRST_MS, NO_PASSAGE_MOST_MS) else 0
            if (to == null) shut = Shut(clock() + doorMs, null)
            return to != null
        }

        private fun placeOf(phone: PhoneNetwork) = phone.joined to phone.vpn?.id

        /** Nothing came of it: in one word for the person, and how patient to be. The way in has a clock of its own and does not stretch the waits of what is tried from here. */
        private fun verdict(): Not {
            when {
                beyond.refused > 0 -> shut = Shut(clock() + NOT_LET_IN_MS, Link.REFUSED)
                beyond.silence -> {
                    nobodyMs = longer(nobodyMs, NOBODY_FIRST_MS, NOBODY_MOST_MS)
                    shut = Shut(clock() + nobodyMs, Link.DOWN, sighted)
                }
                beyond.otherKey -> shut = Shut(untilNextStrike(through = true) ?: (clock() + NOT_LET_IN_MS), Link.OTHER_KEY)
            }
            val from = when {
                here.refused > 0 -> Not(Link.REFUSED, Patience.REFUSED)
                here.silence && (here.sure || answeredAt == placeOf(phone)) -> Not(Link.DOWN, Patience.SOON)
                here.silence -> Not(if (here.lacksVpn) Link.NEEDS_VPN else Link.NOT_FOUND, Patience.SLOW)
                here.otherKey -> Not(Link.OTHER_KEY, Patience.STRUCK)
                else -> Not(if (here.lacksVpn) Link.NEEDS_VPN else Link.AWAY, Patience.NONE)
            }
            val seen = shut?.link
            return if (seen == null || from.link == Link.REFUSED) from else Not(seen, from.patience, middle?.machine?.name?.takeIf { seen == Link.REFUSED })
        }
    }

    // ── and until the next ───────────────────────────────────────────────────────────────────────────────────

    private fun waitAfter(outcome: Not): Long? {
        val here = when (outcome.patience) {
            Patience.NONE -> null
            Patience.SOON -> step(Patience.SOON, backoff.firstMs, backoff.maxMs)
            // The same steps, so that going to the background goes on from where they were.
            Patience.SLOW -> step(Patience.SOON, backoff.firstMs, if (background()) backoff.slowMs else backoff.maxMs)
            Patience.REFUSED -> step(Patience.REFUSED, REFUSED_FIRST_MS, REFUSED_MOST_MS)
            // Of those that are left alone now: an address that a name no longer stands for keeps its old strike.
            Patience.STRUCK -> untilNextStrike(through = false)?.let { it - clock() } ?: backoff.firstMs
        }
        val wayIn = shut?.takeIf { wanted && link != null }?.let { (it.until - clock()).coerceAtLeast(0) }
        return listOfNotNull(here, wayIn).minOrNull()
    }

    private fun untilNextStrike(through: Boolean): Long? = clock().let { now -> strikes.filter { it.key.through == through && it.value.until > now }.values.minOfOrNull { it.until } }

    /** After the last one of its kind. */
    private fun step(kind: Patience, first: Long, most: Long): Long {
        val ms = longer(waited?.takeIf { it.first == kind }?.second ?: 0, first, most)
        waited = kind to ms
        return ms
    }

    /** Twice [ms], up to [most]; [first] where there was none. */
    private fun longer(ms: Long, first: Long, most: Long) = if (ms == 0L) first else minOf(ms * 2, most)

    private companion object {
        val NOWHERE = MutableStateFlow<Middle.State>(Middle.State.Away)

        /** How long an address may be silent before the next one starts. Over a VPN with the screen on, 51 of 51 connects took less (2026-12-01). */
        const val HEAD_START_MS = 1_000L

        /** And before the machine in the middle is asked, who has to be logged in to for that. */
        const val WAY_IN_MS = 3_000L

        /** So long its first link may take: as long as an attempt of its own. */
        const val MIDDLE_MS = 15_000L

        /**
         * A machine that does not answer from there either is off, and asking costs the one in the middle a login each time. One that is only started anew is
         * back in a minute or two, so it begins there and doubles.
         */
        const val NOBODY_FIRST_MS = 60_000L
        const val NOBODY_MOST_MS = 15 * 60_000L

        /** It is there, and does not let this phone in, or is somebody else: nothing that would be over in a minute. */
        const val NOT_LET_IN_MS = 15 * 60_000L

        /**
         * It is linked and takes no second connection: the way to it is dead and nobody knows yet, or its sshd has too many callers who are half-way through
         * their login. From ten on that turns three in ten away, by chance, so the next one may well be let in.
         */
        const val NO_PASSAGE_FIRST_MS = 2_000L
        const val NO_PASSAGE_MOST_MS = 30_000L
        const val MOST_OF_A_NAME = 4

        /** sshd shuts an address out after four refused logins in quick succession, for about twenty seconds (OpenSSH 10.2, measured). */
        const val REFUSED_FIRST_MS = 60_000L
        const val REFUSED_MOST_MS = 15 * 60_000L

        /** A stranger's device stays one; a machine that is unlocked over SSH after a restart has another key for some minutes only. */
        const val STRIKE_FIRST_MS = 5 * 60_000L
        const val STRIKE_MOST_MS = 60 * 60_000L
    }
}

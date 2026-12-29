package com.yorahm.watch

/**
 * Makes one [PhoneNetwork] out of what Android tells bit by bit, and passes it on when it differs from the last one.
 *
 * Two callbacks feed it. The [Which.DEFAULT] network carries the app's connections; when that is a VPN, only [Which.BELOW] — the best network that is
 * none — tells that the phone went from one Wi-Fi to another. Each network is announced by itself first, then what it can do, then its routes
 * (Android's documentation, NetworkCallback.onAvailable), and a VPN may change its routes later without a word about anything else. So nothing counts
 * before both have come: a VPN whose routes are not known yet would look like one that leads nowhere.
 */
class NetworkSense(private val tell: (PhoneNetwork) -> Unit) {
    enum class Which { DEFAULT, BELOW }

    /** What a network can do, as far as it matters here. [local] of a VPN is that of the network it runs over. */
    data class Traits(val vpn: Boolean, val local: Boolean)

    private class Slot {
        var id: Long? = null
        var traits: Traits? = null
        var routes: List<PhoneNetwork.Route>? = null
        var blocked = false
        val complete get() = traits != null && routes != null

        /** Android has named a network here once, or said that there is none. */
        var told = false

        fun become(id: Long?) {
            told = true
            this.id = id
            traits = null
            routes = null
            blocked = false
        }
    }

    private val slots = Which.entries.associateWith { Slot() }
    private var last: PhoneNetwork? = null

    fun available(which: Which, id: Long) = about(which) { become(id) }
    fun traits(which: Which, id: Long, traits: Traits) = about(which) { if (this.id == id) this.traits = traits }
    fun routes(which: Which, id: Long, routes: List<PhoneNetwork.Route>) = about(which) { if (this.id == id) this.routes = routes }
    fun blocked(which: Which, id: Long, blocked: Boolean) = about(which) { if (this.id == id) this.blocked = blocked }
    fun lost(which: Which, id: Long) = about(which) { if (this.id == id) become(null) }

    /** There is no network at all: then Android calls nobody back. As a first word only: it answers the same about one that it holds back. */
    fun none() = about(Which.DEFAULT) { if (!told) become(null) }

    // Told under the lock, so that two changes on two threads arrive in their order.
    @Synchronized
    private fun about(which: Which, change: Slot.() -> Unit) {
        slots.getValue(which).change()
        val now = value() ?: return
        if (now == last) return
        last = now
        tell(now)
    }

    /** Null while half of it is still to come. */
    private fun value(): PhoneNetwork? {
        val main = slots.getValue(Which.DEFAULT)
        val id = main.id ?: return if (main.told) PhoneNetwork.NONE else null
        if (!main.complete) return null
        val traits = checkNotNull(main.traits)
        if (!traits.vpn) return PhoneNetwork(id, traits.local, null, main.blocked)
        val below = slots.getValue(Which.BELOW)
        if (below.id != null && !below.complete) return null
        // A VPN stays when the network below it goes, in a tunnel or in airplane mode, and nothing gets through it then.
        if (below.id == null && below.told) return PhoneNetwork.NONE
        return PhoneNetwork(
            // Should Android never name the network below, the VPN still has its traits.
            joined = below.id ?: id, local = below.traits?.local ?: traits.local,
            vpn = PhoneNetwork.Vpn(id, checkNotNull(main.routes)), blocked = main.blocked,
        )
    }
}

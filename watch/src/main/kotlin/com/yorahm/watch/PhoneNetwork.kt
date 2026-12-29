package com.yorahm.watch

import com.yorahm.ssh.Address
import com.yorahm.ssh.IpRange
import com.yorahm.ssh.ipBytes
import java.net.NetworkInterface

/**
 * Where the phone is, as far as dialling needs to know it (D180). Android calls back for every change of signal or speed; only a value that
 * differs is a change of network.
 */
data class PhoneNetwork(
    /** Android's number for the network that the phone has joined — the one below, when a VPN is on. A new one each time it joins. Null = none. */
    val joined: Long?,
    /** Wi-Fi, a cable, Bluetooth or USB, where the machines of a home may be; false on mobile data. */
    val local: Boolean,
    val vpn: Vpn? = null,
    /** Android lets nothing of this app through right now. */
    val blocked: Boolean = false,
) {
    data class Vpn(val id: Long, val routes: List<Route>)

    /** [through] = into the VPN; false for what it leaves out on purpose. */
    data class Route(val to: IpRange, val through: Boolean = true)

    val usable: Boolean get() = joined != null && !blocked

    /** Where it is, without the routes of its VPN: those come and go in bursts, with machines that are others'. */
    val place: PhoneNetwork get() = copy(vpn = vpn?.copy(routes = emptyList()))

    companion object {
        /** Before Android has told anything: whatever a machine has is tried, as it stands. */
        val UNTOLD = PhoneNetwork(joined = 0, local = true)
        val NONE = PhoneNetwork(joined = null, local = false)
    }
}

/** What only the phone itself can say about where it is. */
interface Surroundings {
    /** The IP addresses a name stands for, here and now; none when nobody knows. [below] = asked on the network under the VPN, not through it. */
    suspend fun lookUp(name: String, below: Boolean = false): List<Address>

    /** The networks that the phone's own interfaces are in. One of them may be the phone's own: machines on its hotspot are near, though its network is mobile data. */
    fun ownRanges(): List<IpRange>
}

/**
 * A home's name may be known to the name server that comes with the VPN, as one's own WireGuard and Tailscale have it, or only on the Wi-Fi below it, or on
 * both. `.local` means a question to everybody nearby (mDNS), which no VPN passes on.
 */
internal suspend fun Surroundings.find(name: String, phone: PhoneNetwork): List<Address> {
    if (phone.vpn == null || !phone.local || Address(name).kind != Address.Kind.HOME_NAME) return lookUp(name)
    val nearFirst = name.lowercase().trimEnd('.').endsWith(".local")
    return lookUp(name, below = nearFirst).ifEmpty { lookUp(name, below = !nearFirst) }
}

open class JavaSurroundings : Surroundings {
    override suspend fun lookUp(name: String, below: Boolean): List<Address> = if (below) emptyList() else com.yorahm.ssh.lookUp(name)

    override fun ownRanges(): List<IpRange> = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }.flatMap { it.interfaceAddresses }
            .mapNotNull { runCatching { IpRange.of(it.address.address, it.networkPrefixLength.toInt()) }.getOrNull() }.toList()
    }.getOrDefault(emptyList())
}

/** What an address is worth from where the phone is. */
internal sealed interface Chance {
    /**
     * [sure] = when nobody answers, the machine is off or cut off, and it is worth asking again soon. Otherwise perhaps nobody is there at all:
     * another home has the same addresses. [late] = only after all others. [name] = to be looked up first.
     */
    data class Try(val sure: Boolean, val late: Boolean = false, val name: Boolean = false) : Chance

    /** Left out: only a VPN leads there, and it is not on. */
    data object NeedsVpn : Chance

    /** Left out: it is at home, and the phone is on mobile data. */
    data object Elsewhere : Chance

    /** Not an address to be reached at all. */
    data object Never : Chance
}

/** The VPN's route to [ip], if it carries it: the most specific one decides, as in any router. */
private fun PhoneNetwork.Vpn?.routeTo(ip: ByteArray): IpRange? =
    this?.routes?.filter { ip in it.to }?.maxByOrNull { it.to.length }?.takeIf { it.through }?.to

/**
 * Whether the VPN is one that machines with [Address.Kind.VPN] addresses are in. By any route it has there, not by one for this very machine: Tailscale may
 * give Android a route for each machine it knows, and one that is missing there is switched off or thrown out, which no VPN will change.
 */
private val PhoneNetwork.Vpn?.isTailnet: Boolean get() = this != null && routes.any { r -> r.through && Address.VPN_RANGES.any { r.to in it } }

private fun ipOf(address: Address): ByteArray = checkNotNull(ipBytes(address.host))

internal fun chance(address: Address, phone: PhoneNetwork, ownRanges: () -> List<IpRange>): Chance {
    val vpn = phone.vpn
    // The app dials before Android's first word about the networks, and may well be linked by then. Nobody knows yet whether the VPN is on, so its addresses keep
    // their place: a link over the home's address, taken in that moment, falls when the phone leaves the house.
    val told = phone != PhoneNetwork.UNTOLD
    return when (address.kind) {
        Address.Kind.NEVER -> Chance.Never
        Address.Kind.PUBLIC, Address.Kind.THIS_PHONE -> Chance.Try(sure = true)
        Address.Kind.NAME -> Chance.Try(sure = true, name = true)
        // On mobile data a home's names are asked of the carrier, who does not know them.
        Address.Kind.HOME_NAME -> if (vpn != null || phone.local) Chance.Try(sure = false, name = true) else Chance.Elsewhere
        Address.Kind.VPN_NAME -> when {
            vpn.isTailnet -> Chance.Try(sure = true, name = true)
            vpn != null || phone.local -> Chance.Try(sure = false, late = told, name = true)
            else -> Chance.NeedsVpn
        }
        Address.Kind.VPN -> when {
            vpn.isTailnet -> Chance.Try(sure = true)
            // A router at home can be in the tailnet on behalf of the whole house, and another VPN may lead there in some way: last.
            phone.local || vpn.routeTo(ipOf(address)) != null -> Chance.Try(sure = false, late = told)
            else -> Chance.NeedsVpn
        }
        Address.Kind.PRIVATE -> {
            val ip = ipOf(address)
            val range = checkNotNull(address.range)
            val route = vpn.routeTo(ip)
            when {
                // Only a route inside the range is a way home. One to everything, or to half of it, is a way to the internet: a VPN that somebody
                // bought has it, and nobody's home is behind that.
                route != null && route in range -> Chance.Try(sure = true)
                route != null || phone.local || ownRanges().any { ip in it && it in range } -> Chance.Try(sure = false)
                else -> Chance.Elsewhere
            }
        }
    }
}

/** Whether this address leads through a VPN that is not on: another one may be, or none. */
internal fun lacksVpn(address: Address, phone: PhoneNetwork): Boolean =
    (address.kind == Address.Kind.VPN || address.kind == Address.Kind.VPN_NAME) && !phone.vpn.isTailnet

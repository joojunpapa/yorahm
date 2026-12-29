package com.yorahm

import android.content.Context
import android.net.ConnectivityManager
import android.net.ConnectivityManager.NetworkCallback
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.RouteInfo
import android.os.Handler
import android.os.Looper
import com.yorahm.ssh.Address
import com.yorahm.ssh.IpRange
import com.yorahm.ssh.lookUp
import com.yorahm.watch.JavaSurroundings
import com.yorahm.watch.NetworkSense
import com.yorahm.watch.NetworkSense.Which
import com.yorahm.watch.PhoneNetwork

/**
 * What Android says of the phone's networks, put into the plain words that [NetworkSense] takes, and names as each network knows them. What is made of
 * it is in watch, where the tests are.
 */
class PhoneNetworks(context: Context) : JavaSurroundings() {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private var callbacks = emptyList<NetworkCallback>()

    /** The best network that is no VPN. */
    @Volatile
    private var under: Network? = null

    fun start(tell: (PhoneNetwork) -> Unit) {
        stop()
        val sense = NetworkSense(tell)
        val handler = Handler(Looper.getMainLooper())
        // NOT_VPN is among a request's defaults. First, so that the first word about a VPN comes with the network below it.
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        val below = Callback(sense, Which.BELOW).also { cm.registerBestMatchingNetworkCallback(request, it, handler) }
        val main = Callback(sense, Which.DEFAULT).also { cm.registerDefaultNetworkCallback(it, handler) }
        callbacks = listOf(below, main)
        handler.post { if (cm.activeNetwork == null) sense.none() } // nobody calls back about a network that is not there
    }

    fun stop() {
        callbacks.forEach(cm::unregisterNetworkCallback)
        callbacks = emptyList()
    }

    private inner class Callback(private val sense: NetworkSense, private val which: Which) : NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (which == Which.BELOW) under = network
            sense.available(which, network.networkHandle)
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
            sense.traits(which, network.networkHandle, NetworkSense.Traits(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN), LOCAL.any(caps::hasTransport)))

        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) =
            sense.routes(which, network.networkHandle, link.routes.map { PhoneNetwork.Route(it.destination.let { to -> IpRange.of(to.rawAddress, to.prefixLength) }, it.type == RouteInfo.RTN_UNICAST) })

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = sense.blocked(which, network.networkHandle, blocked)

        override fun onLost(network: Network) {
            if (which == Which.BELOW && under == network) under = null
            sense.lost(which, network.networkHandle)
        }
    }

    override suspend fun lookUp(name: String, below: Boolean): List<Address> {
        if (!below) return lookUp(name, on = cm.activeNetwork)
        val here = under ?: return emptyList()
        return lookUp(name, on = here) { here.getAllByName(it).toList() } // some VPNs forbid it: then nobody knows the name
    }

    private companion object {
        /** Where the machines of a home may be. */
        val LOCAL = listOf(
            NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET, NetworkCapabilities.TRANSPORT_BLUETOOTH, NetworkCapabilities.TRANSPORT_USB,
        )
    }
}

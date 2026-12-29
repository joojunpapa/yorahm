package com.yorahm.ssh

/** One way to a machine: an IP address or a name, and the port its sshd listens on there. */
data class Address(val host: String, val port: Int = SSH_PORT) {
    /**
     * From where it can be reached, as far as its text tells: what a name stands for is known only once it was looked up. The PC's tool
     * has the same lists (tests on both sides read addresses.json), because Java's and Python's own notions of "private" differ.
     */
    enum class Kind {
        /** Tailscale's ranges, which Headscale and NetBird use as well — and some carriers, for their own customers. */
        VPN,
        /** A home or an office, or a VPN of one's own. */
        PRIVATE,
        PUBLIC,
        /** Loopback: a tunnel that another app on this phone keeps open. */
        THIS_PHONE,
        VPN_NAME,
        /** A name that only the network at home knows. */
        HOME_NAME,
        NAME,
        /** Not an address, or one that no machine can be reached at. */
        NEVER,
    }

    val kind: Kind
        get() {
            val ip = ipBytes(host)
            if (ip != null) return RANGES.firstOrNull { ip in it.first }?.second ?: Kind.PUBLIC
            if (!NAME.matches(host) || DIGITS.matches(host)) return Kind.NEVER
            val name = host.lowercase().trimEnd('.')
            return when {
                name.endsWith(VPN_ENDING) -> Kind.VPN_NAME
                '.' !in name || HOME_ENDINGS.any(name::endsWith) -> Kind.HOME_NAME
                else -> Kind.NAME
            }
        }

    /** The range that makes it [Kind.VPN] or [Kind.PRIVATE]; null for all others. */
    val range: IpRange?
        get() = ipBytes(host)?.let { ip -> RANGES.firstOrNull { ip in it.first } }?.takeIf { it.second == Kind.VPN || it.second == Kind.PRIVATE }?.first

    /** As a person types it and the files keep it: `192.0.2.7`, `192.0.2.7:2222`, `[2001:db8::7]:2222`. */
    override fun toString() = when {
        port == SSH_PORT -> host
        ':' in host -> "[$host]:$port"
        else -> "$host:$port"
    }

    companion object {
        const val SSH_PORT = 22
        private const val VPN_ENDING = ".ts.net"
        private val HOME_ENDINGS = listOf(".local", ".lan", ".home", ".internal", ".home.arpa")
        internal val NAME = Regex("[A-Za-z0-9][A-Za-z0-9.-]{0,252}")
        internal val DIGITS = Regex("[0-9.]+")
        val VPN_RANGES = listOf(IpRange.of("100.64.0.0/10"), IpRange.of("fd7a:115c:a1e0::/48"))

        // In order: the first range that has it decides, so the narrower ones come before those around them.
        private val RANGES = listOf(
            Kind.NEVER to listOf("0.0.0.0/8", "169.254.0.0/16", "224.0.0.0/3", "::/128", "::ffff:0:0/96", "fe80::/10", "ff00::/8").map(IpRange::of),
            Kind.THIS_PHONE to listOf("127.0.0.0/8", "::1/128").map(IpRange::of),
            Kind.VPN to VPN_RANGES,
            Kind.PRIVATE to listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "fc00::/7").map(IpRange::of),
        ).flatMap { (kind, ranges) -> ranges.map { it to kind } }
    }
}

/** Several addresses in one text, as the settings' field, the files and the PC's tool have them: separated by commas or spaces. */
object Addresses {
    const val MOST = 8

    /** [part] = the piece that is no address; null when there is none at all, or more than [MOST]. */
    class Unreadable(val why: Why, val part: String? = null) : IllegalArgumentException("$why ${part.orEmpty()}") {
        enum class Why { NONE, TOO_MANY, PART }
    }

    /** All of them, or [Unreadable]: one bad part refuses the whole text, so that nothing a person typed goes missing without a word. */
    fun read(text: String): List<Address> {
        val all = text.split(SEPARATORS).filter { it.isNotEmpty() }.map(::one).distinct()
        if (all.isEmpty()) throw Unreadable(Unreadable.Why.NONE)
        if (all.size > MOST) throw Unreadable(Unreadable.Why.TOO_MANY)
        return all
    }

    fun show(addresses: List<Address>): String = addresses.joinToString(", ")

    private fun one(text: String): Address {
        val m = when {
            text.startsWith("[") -> BRACKETS.matchEntire(text)
            text.count { it == ':' } == 1 -> WITH_PORT.matchEntire(text)
            else -> null
        }
        val host = m?.groupValues?.get(1) ?: text
        val port = m?.groupValues?.get(2)?.ifEmpty { null }?.let { it.toIntOrNull() ?: 0 } ?: Address.SSH_PORT
        val address = Address(host, port)
        if (port !in 1..65535 || address.kind == Address.Kind.NEVER) throw Unreadable(Unreadable.Why.PART, text)
        return address
    }

    private val SEPARATORS = Regex("[,\\s]+")
    private val BRACKETS = Regex("\\[([^\\[\\]]*:[^\\[\\]]*)](?::([0-9]{1,5}))?")
    private val WITH_PORT = Regex("([^:]+):([0-9]{1,5})")
}

/** A range of IP addresses: `192.0.2.0/24`. Made of text and bytes alone — nothing here ever asks a name server. */
class IpRange private constructor(private val first: ByteArray, val length: Int) {
    operator fun contains(ip: ByteArray): Boolean = ip.size == first.size && masked(ip, length).contentEquals(first)

    operator fun contains(other: IpRange): Boolean = other.length >= length && other.first in this

    override fun equals(other: Any?) = other is IpRange && other.length == length && other.first.contentEquals(first)
    override fun hashCode() = 31 * first.contentHashCode() + length
    override fun toString() = java.net.InetAddress.getByAddress(first).hostAddress + "/" + length

    companion object {
        /** The network that [ip] is in: its bits after [length] do not matter. */
        fun of(ip: ByteArray, length: Int): IpRange {
            require(length in 0..ip.size * 8) { "not a prefix length: $length" }
            return IpRange(masked(ip, length), length)
        }

        fun of(text: String): IpRange =
            of(requireNotNull(ipBytes(text.substringBefore('/'))) { "not a range: $text" }, text.substringAfter('/').toInt())

        private fun masked(ip: ByteArray, length: Int) = ByteArray(ip.size) { i ->
            val kept = (length - i * 8).coerceIn(0, 8)
            (ip[i].toInt() and (0xff shl (8 - kept))).toByte()
        }
    }
}

/**
 * The bytes of an IP address, or null when [text] is not one. Our own reading, because Java's takes `10.1` and `010.0.0.1`, and on Android
 * it asks a name server about whatever it cannot read — here, about every half-typed address, on the main thread.
 */
fun ipBytes(text: String): ByteArray? = if (':' in text) v6Bytes(text) else v4Bytes(text)

private fun v4Bytes(text: String): ByteArray? {
    val parts = text.split('.')
    if (parts.size != 4 || parts.any { !V4_PART.matches(it) }) return null
    return ByteArray(4) { parts[it].toInt().toByte() }
}

private fun v6Bytes(text: String): ByteArray? {
    // The last two groups may be written as an IPv4 address.
    val end = text.substringAfterLast(':')
    val all = if ('.' !in end) text else {
        val v4 = v4Bytes(end) ?: return null
        text.dropLast(end.length) + "%02x%02x:%02x%02x".format(*v4.toTypedArray())
    }
    val halves = all.split("::")
    if (halves.size > 2) return null
    val (front, back) = listOf(halves[0], halves.getOrElse(1) { "" }).map { if (it.isEmpty()) emptyList() else it.split(':') }
    val left = 8 - front.size - back.size
    if (if (halves.size == 2) left < 1 else left != 0) return null
    val groups = front + List(left) { "0" } + back
    if (groups.any { !V6_GROUP.matches(it) }) return null
    return ByteArray(16) { (groups[it / 2].toInt(16) shr (if (it % 2 == 0) 8 else 0)).toByte() }
}

private val V4_PART = Regex("25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9]")
private val V6_GROUP = Regex("[0-9A-Fa-f]{1,4}")

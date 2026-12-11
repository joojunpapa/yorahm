package com.yorahm.ssh

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import javax.net.SocketFactory
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Phone side of pairing with the PC (D94 A) — mirror of tools/sct_pair.py; both test suites check the same vectors.
 * The code proves each side to the other (HMAC), the number lets a person see both screens agree, and the PC's reply
 * hands over the machines and the host keys it already trusts, so nobody compares fingerprints by eye.
 */
object Pairing {
    const val PORT = 47622

    fun mac(code: String, vararg parts: String): String {
        val m = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(code.toByteArray(), "HmacSHA256")) }
        return m.doFinal(parts.joinToString("|").toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun phoneMac(code: String, nonce: String, publicKey: String) = mac(code, "phone", nonce, publicKey)
    fun pcMac(code: String, nonce: String, configJson: String) = mac(code, "pc", nonce, configJson)
    fun number(code: String, nonce: String, publicKey: String): Int = (mac(code, "number", nonce, publicKey).take(8).toLong(16) % 100).toInt()

    fun newNonce(random: SecureRandom = SecureRandom()): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    data class Paired(val hosts: List<SshHost>, val hostKeys: List<HostKey>, val backgroundHost: String, val registered: Map<String, Boolean>) {
        val ok get() = registered.isNotEmpty() && registered.values.all { it }
    }

    /** Why pairing stopped; the app words it (D161). */
    class PairingRefused(val why: Why) : Exception(why.name) {
        enum class Why { NO_VPN, NOT_TAILNET, CLOSED, WRONG_CODE, UNTRUSTED_REPLY, NUMBER_DECLINED }
    }

    /**
     * The machines in a pairing config — the PC's ~/.config/sct/pair.json, or the copy of it the PC hands the phone.
     * The live tests read the PC's file through this too, so no address or user name sits in the repo (D171).
     */
    fun hostsOf(config: String): List<SshHost> = hostsOf(Json.parseToJsonElement(config).jsonObject)

    private fun hostsOf(config: JsonObject): List<SshHost> =
        config.getValue("hosts").jsonArray.map { it.jsonObject.run { SshHost(str("name"), str("address"), str("user")) } }
            .onEach { if (!usable(it)) throw PairingRefused(PairingRefused.Why.UNTRUSTED_REPLY) }

    /**
     * The fields go into known_hosts and SSH logins as they are, so a reply (or a pair.json) may not slip in a line
     * break, a known_hosts pattern (`*`, `,`, `!`) or a space (security review 2026-12-05).
     */
    internal fun usable(h: SshHost) = NAME.matches(h.name) && HostKey.ADDRESS.matches(h.address) && USER.matches(h.user)
    private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    private val USER = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,31}")

    /** D171: the machine named for the background stream, or the first one when the config names none or one it lacks. */
    internal fun backgroundOf(config: JsonObject, hosts: List<SshHost>): String =
        config["backgroundHost"]?.jsonPrimitive?.content?.takeIf { name -> hosts.any { it.name == name } } ?: hosts.first().name

    /** The phone's Tailscale network: its sockets and its name lookup (MagicDNS), so neither leaves the tailnet. */
    class Route(val sockets: SocketFactory, val resolve: (String) -> List<InetAddress>)

    /** Tailscale's ranges: 100.64.0.0/10 and fd7a:115c:a1e0::/48 (D183). */
    fun inTailnet(a: InetAddress): Boolean {
        val b = a.address.map { it.toInt() and 0xff }
        return when (a) {
            is Inet4Address -> b[0] == 100 && (b[1] and 0xc0) == 64
            is Inet6Address -> b.take(6) == listOf(0xfd, 0x7a, 0x11, 0x5c, 0xa1, 0xe0)
            else -> false
        }
    }

    /**
     * Sends the public key, checks the PC knew the code, shows [onNumber], then waits for the person at the PC to
     * confirm (up to [waitMs]). Throws [PairingRefused] on a wrong code, a forged reply or a declined number.
     *
     * [route] = the phone's Tailscale network, or null when it has none: then nothing is sent (D177), and nothing
     * either when the PC's address is outside the tailnet (D183). The six-digit code keys the HMACs, so whoever
     * receives the first message can find it offline in a second; inside Tailscale only the real machine at the PC's
     * address receives it, outside (another VPN, or 100.x sent to the carrier, whose CGNAT uses the same range) anyone
     * on the path could. [tailnet] is for tests, which pair over 127.0.0.1.
     */
    suspend fun pair(
        pcAddress: String, code: String, device: String, publicKey: String,
        onNumber: (Int) -> Unit, route: Route?, port: Int = PORT, waitMs: Int = 150_000, nonce: String = newNonce(),
        tailnet: (InetAddress) -> Boolean = ::inTailnet,
    ): Paired = withContext(Dispatchers.IO) {
        if (route == null) throw PairingRefused(PairingRefused.Why.NO_VPN)
        val pc = route.resolve(pcAddress).firstOrNull()?.takeIf(tailnet) ?: throw PairingRefused(PairingRefused.Why.NOT_TAILNET)
        route.sockets.createSocket().use { s ->
            s.connect(InetSocketAddress(pc, port), 10_000)
            s.soTimeout = waitMs
            val out = s.getOutputStream().bufferedWriter(Charsets.UTF_8)
            val inp = s.getInputStream().bufferedReader(Charsets.UTF_8)
            val req = JsonObject(mapOf(
                "op" to JsonPrimitive("pair"), "device" to JsonPrimitive(device), "publicKey" to JsonPrimitive(publicKey),
                "nonce" to JsonPrimitive(nonce), "mac" to JsonPrimitive(phoneMac(code, nonce, publicKey)),
            ))
            out.write(req.toString()); out.write("\n"); out.flush()
            val reply = Json.parseToJsonElement(inp.readLine() ?: throw PairingRefused(PairingRefused.Why.CLOSED)).jsonObject
            if (reply["ok"]?.jsonPrimitive?.booleanOrNull != true) throw PairingRefused(PairingRefused.Why.WRONG_CODE)
            val config = reply.getValue("config").jsonPrimitive.content
            if (!MessageDigest.isEqual(reply.getValue("mac").jsonPrimitive.content.toByteArray(), pcMac(code, nonce, config).toByteArray())) {
                throw PairingRefused(PairingRefused.Why.UNTRUSTED_REPLY)
            }
            onNumber(number(code, nonce, publicKey))
            val done = Json.parseToJsonElement(inp.readLine() ?: throw PairingRefused(PairingRefused.Why.CLOSED)).jsonObject
            if (done["registered"]?.jsonPrimitive?.booleanOrNull != true && done["reason"] != null) throw PairingRefused(PairingRefused.Why.NUMBER_DECLINED)
            val c = Json.parseToJsonElement(config).jsonObject
            val hosts = c.getValue("hosts").jsonArray.map { it.jsonObject }
            val sshHosts = hostsOf(c)
            val keys = hosts.zip(sshHosts).map { (h, host) ->
                val (type, b64) = h.str("hostKey").split(" ").takeIf { it.size == 2 } ?: throw PairingRefused(PairingRefused.Why.UNTRUSTED_REPLY)
                runCatching { HostKey(host, type, b64) }.getOrElse { throw PairingRefused(PairingRefused.Why.UNTRUSTED_REPLY) }
            }
            val reg = done["hosts"]?.jsonObject?.mapValues { it.value.jsonPrimitive.boolean } ?: emptyMap()
            Paired(sshHosts, keys, backgroundOf(c, sshHosts), reg)
        }
    }

    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content
}

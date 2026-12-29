package com.yorahm.ssh

import com.yorahm.ssh.Pairing.PairingRefused.Why
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * The phone's part in pairing with the PC (D94, D180): whom it calls, how long it waits, and what it takes from the answer. What is said on the way is
 * [PairExchange]; the PC's part is tools/yorahm_pair.py. The code proves each side to the other, the number lets a person see that both screens speak of
 * the same call, and the answer hands over the machines with the keys that the PC knows them by, so nobody compares fingerprints by eye.
 */
object Pairing {
    const val PORT = 47622

    /** The machines with their keys, as the PC has them, and on which of them the phone's key is registered now. */
    data class Paired(val machines: Machines, val registered: Map<String, Boolean>) {
        val ok get() = registered.isNotEmpty() && registered.values.all { it }
    }

    /** Why pairing stopped; the app words it (D161). */
    class PairingRefused(val why: Why, cause: Throwable? = null) : Exception(why.name, cause) {
        enum class Why {
            NOT_AN_ADDRESS,
            NO_ANSWER,
            /** The address lies in a VPN, and this phone is in none now. */
            NEEDS_VPN,
            /** The PC is there and nobody listens: the tool has not been started, or its two minutes are over. */
            NOT_RUNNING,
            CLOSED,
            WRONG_CODE,
            /** Three calls showed somebody that this phone knows the code, and none of them brought the machines. */
            CODE_USED_UP,
            OLD_TOOL,
            OLD_APP,
            UNTRUSTED_REPLY,
            NUMBER_DECLINED,
        }
    }

    /**
     * Calls the PC at [pc], shows it that the phone knows [code] and lets it show the same, shows [onNumber], then waits for the person there to agree.
     * [hasVpn] only tells why nobody answers. Throws [PairingRefused]. Given up (cancelled), it hangs up at once, which ends the question on the PC as well.
     */
    suspend fun pair(pc: String, code: String, device: String, publicKey: String, hasVpn: Boolean, onNumber: (Int) -> Unit): Paired =
        pair(pc, code, device, publicKey, hasVpn, onNumber, PORT, tries, PairPace()) { lookUp(it) }

    internal suspend fun pair(
        pc: String, code: String, device: String, publicKey: String, hasVpn: Boolean, onNumber: (Int) -> Unit, port: Int, tries: CodeTries, pace: PairPace,
        names: suspend (String) -> List<Address>,
    ): Paired {
        // The port is the tool's own and always the same: one that is typed belongs to an sshd.
        val at = runCatching { Addresses.read(pc).single() }.getOrNull()?.takeIf { it.port == Address.SSH_PORT } ?: throw PairingRefused(Why.NOT_AN_ADDRESS)
        if (tries.usedUp(code)) throw PairingRefused(Why.CODE_USED_UP)
        val found = if (ipBytes(at.host) != null) listOf(at) else names(at.host).take(4)
        // A router may be in the VPN for everybody at home, so it is called all the same — with less patience, since the likely reason is known.
        val lacksVpn = !hasVpn && (at.kind == Address.Kind.VPN || at.kind == Address.Kind.VPN_NAME)
        val line = Line()
        try {
            return blocking {
                val exchange = PairExchange(code)
                val line1 = exchange.line1() // ahead of the call: the PC does not wait long for it
                val socket = try {
                    call(line, found, port, if (lacksVpn) pace.callMs / 3 else pace.callMs)
                } catch (e: PairingRefused) {
                    throw if (lacksVpn) PairingRefused(Why.NEEDS_VPN, e) else e
                }
                socket.use { talk(Wire(it), exchange, line1, tries.of(code), device, publicKey, onNumber, pace) }
            }
        } catch (e: CancellationException) {
            line.cut()
            throw e
        } catch (e: Exception) {
            line.cut()
            throw when {
                tries.usedUp(code) -> PairingRefused(Why.CODE_USED_UP, e)
                e is PairingRefused -> e
                e is SocketTimeoutException -> PairingRefused(Why.NO_ANSWER, e)
                e is IOException -> PairingRefused(Why.CLOSED, e)
                else -> PairingRefused(Why.UNTRUSTED_REPLY, e)
            }
        }
    }

    private fun call(line: Line, found: List<Address>, port: Int, withinMs: Int): Socket {
        var last: IOException? = null
        for (a in found) {
            val s = line.createSocket()
            try {
                s.connect(InetSocketAddress(InetAddress.getByAddress(ipBytes(a.host)), port), withinMs / found.size)
                return s
            } catch (e: IOException) {
                s.close()
                last = e
            }
        }
        throw PairingRefused(if (last is ConnectException && turnedAway(last)) Why.NOT_RUNNING else Why.NO_ANSWER, last)
    }

    /** On a JVM a ConnectException is always that, in the words of the system's language. Android throws it for other errors as well, and names each. */
    internal fun turnedAway(e: ConnectException) = e.message.orEmpty().let { "ECONNREFUSED" in it || !Regex("\\bE[A-Z]{4,}\\b").containsMatchIn(it) }

    private fun talk(
        wire: Wire, exchange: PairExchange, line1: ByteArray, tries: CodeTries.One, device: String, publicKey: String, onNumber: (Int) -> Unit, pace: PairPace,
    ): Paired {
        wire.say(line1)
        val line2 = wire.hear(pace.nextMs)
        when (val e = error(line2)) {
            null -> {}
            // The tool of 0.2.x takes line 1 for a wrong code. A later one says what it speaks.
            "code" -> throw PairingRefused(Why.OLD_TOOL)
            "version" -> {
                val speaks = (PairExchange.fields(line2)["speaks"] as? JsonPrimitive)?.intOrNull ?: 0
                throw PairingRefused(if (speaks > PairExchange.VERSION) Why.OLD_APP else Why.OLD_TOOL)
            }
            else -> throw PairExchange.Unfit(e)
        }
        val line3 = exchange.line3(line2)
        tries.count() // before it goes out: whoever gets it can try one code against it
        wire.say(line3)
        val line4 = wire.hear(pace.nextMs)
        if (error(line4) != null) throw PairingRefused(Why.WRONG_CODE)
        val keys = exchange.keys(line4)
        onNumber(keys.number)
        wire.say(keys.seal("phone", buildJsonObject { put("device", device); put("publicKey", publicKey) }))
        val answer = keys.open("pc", wire.hear(pace.answerMs, MOST_MACHINES))
        if ((answer["declined"] as? JsonPrimitive)?.booleanOrNull == true) throw PairingRefused(Why.NUMBER_DECLINED)
        return paired(answer).also { tries.forget() }
    }

    private fun error(line: ByteArray): String? = (PairExchange.fields(line)["error"] as? JsonPrimitive)?.contentOrNull

    private fun paired(answer: JsonObject): Paired {
        val list = machines(answer.getValue("machines").jsonArray)
        // The PC knows every machine's key: one without would leave the phone to trust whoever answers.
        if (list.isEmpty() || list.any { it.hostKeys.isEmpty() } || list.distinctBy { it.name }.size < list.size) throw PairingRefused(Why.UNTRUSTED_REPLY)
        val registered = answer["registered"]?.jsonObject?.mapValues { it.value.jsonPrimitive.boolean }.orEmpty()
        return Paired(Machines.of(list, answer["backgroundHost"]?.jsonPrimitive?.content), registered)
    }

    /**
     * The machines in a pairing config — the PC's ~/.config/yorahm/pair.json (~/.config/sct/pair.json before 0.3.0). The live tests read the PC's file
     * through this, so no address or user name sits in the repo (D171).
     */
    fun hostsOf(config: String): List<SshHost> = machines(Json.parseToJsonElement(config).jsonObject.getValue("hosts").jsonArray)

    private fun machines(list: JsonArray): List<SshHost> = list.map { machine(it.jsonObject) }

    /**
     * The fields go into files and SSH logins as they are, so an answer (or a pair.json) may not slip in a line break, a known_hosts pattern
     * (`*`, `,`, `!`) or a space (security review 2026-12-05). Its addresses are a list, or the one of older files.
     */
    private fun machine(o: JsonObject): SshHost {
        val texts = o["addresses"]?.jsonArray?.map { it.jsonPrimitive.content }
            ?: listOf(Address(o.str("address"), o["port"]?.jsonPrimitive?.intOrNull ?: Address.SSH_PORT).toString())
        val name = o.str("name")
        val user = o.str("user")
        val addresses = runCatching { Addresses.read(texts.joinToString(",")) }.getOrNull()
        val key = o["hostKey"]?.jsonPrimitive?.content?.let { HostKey.of(it) ?: throw PairingRefused(Why.UNTRUSTED_REPLY) }
        if (addresses == null || !MachineRow.NAME.matches(name) || !USER.matches(user)) throw PairingRefused(Why.UNTRUSTED_REPLY)
        return SshHost(name, addresses, user, listOfNotNull(key))
    }

    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content

    private val USER = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,31}")
    private const val MOST_MACHINES = 256 * 1024 // bytes of the last line
    private val tries = CodeTries()
}

/** How long the phone waits. The PC gives the person two minutes, and each machine half a minute afterwards. */
internal data class PairPace(val callMs: Int = 10_000, val nextMs: Int = 20_000, val answerMs: Int = 180_000)

/**
 * How often this phone has shown somebody that it knows a code, and got no machines for it. Whoever answers in the PC's place can try one code each time; and
 * one who has seen the code and passes the calls on could hang up until both screens happen to show the same number. So after three times the code is not
 * used any more, whatever is typed.
 */
internal class CodeTries(private val most: Int = 3) {
    private val counts = mutableMapOf<String, Int>()

    @Synchronized
    fun usedUp(code: String): Boolean = (counts[code] ?: 0) >= most

    fun of(code: String) = One(code)

    inner class One(private val code: String) {
        fun count() = synchronized(this@CodeTries) { counts[code] = (counts[code] ?: 0) + 1 }
        fun forget(): Unit = synchronized(this@CodeTries) { counts -= code }
    }
}

/** Lines over a socket. What takes too long counts as no answer, however steadily it trickles in. */
internal class Wire(private val socket: Socket) {
    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()
    private var held = ByteArray(0)

    fun say(line: ByteArray) = output.run { write(line + END); flush() }

    fun hear(withinMs: Int, most: Int = 16 * 1024): ByteArray {
        val until = System.nanoTime() + withinMs * 1_000_000L
        val chunk = ByteArray(8 * 1024)
        while (true) {
            val end = held.indexOf(END)
            if ((if (end < 0) held.size else end) > most) throw PairExchange.Unfit("a line without an end")
            if (end >= 0) return held.copyOf(end).also { held = held.copyOfRange(end + 1, held.size) }
            val left = (until - System.nanoTime()) / 1_000_000
            if (left <= 0) throw SocketTimeoutException("no whole line within $withinMs ms")
            socket.soTimeout = left.toInt()
            val n = input.read(chunk)
            if (n < 0) throw EOFException("hung up")
            held += chunk.copyOf(n)
        }
    }

    private companion object {
        const val END = '\n'.code.toByte()
    }
}

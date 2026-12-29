package com.yorahm.ssh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.bouncycastle.crypto.CryptoException
import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant
import org.bouncycastle.crypto.agreement.jpake.JPAKEPrimeOrderGroups
import org.bouncycastle.crypto.agreement.jpake.JPAKERound1Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound2Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound3Payload
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.digests.SHAKEDigest
import org.bouncycastle.util.BigIntegers
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The phone's side of what goes over the network while it is paired, version 2 (D94, D180). Phone and PC both have the six digits. J-PAKE (RFC 8236)
 * lets each prove that to the other, and gives them a key that nobody else has: whoever only listens learns nothing to try codes against, and whoever
 * sits in between can try one code for each call. The rest is sealed with keys drawn from the shared one, and so is the number on both screens.
 *
 * The arithmetic is BouncyCastle's. What the lines look like, and everything that BouncyCastle leaves to its caller, is here and in the PC's side,
 * tools/pair_exchange.py; both test suites check the exchange kept in pairing.json. One object is one call.
 */
internal class PairExchange(code: String, random: SecureRandom = SecureRandom()) {
    /** A line that is not what it should be: from somebody who does not know the code, or who changed something on the way. */
    class Unfit(what: String, cause: Throwable? = null) : Exception(what, cause)

    private val me = JPAKEParticipant(PHONE, code.toCharArray(), GROUP, SHA256Digest.newInstance(), random)
    private val lines = mutableListOf<ByteArray>()
    private lateinit var shared: BigInteger

    /** Says nothing about the code: it is the same for every one. */
    fun line1(): ByteArray {
        val mine = me.createRound1PayloadToSend()
        return sent(buildJsonObject {
            put("yorahm-pair", VERSION)
            put("g1", element(mine.gx1))
            put("g2", element(mine.gx2))
            putJsonArray("p1") { proof(mine.knowledgeProofForX1).forEach(::add) }
            putJsonArray("p2") { proof(mine.knowledgeProofForX2).forEach(::add) }
        })
    }

    /** The phone's half with the code in it, and the proof that it knows it. Whoever gets this line can try one code against it. */
    fun line3(line2: ByteArray): ByteArray {
        val theirs = fields(line2)
        val b = theirs.group("b")
        return try {
            me.validateRound1PayloadReceived(JPAKERound1Payload(PC, theirs.group("g3"), theirs.group("g4"), theirs.proof("p3"), theirs.proof("p4")))
            val mine = me.createRound2PayloadToSend()
            me.validateRound2PayloadReceived(JPAKERound2Payload(PC, b, theirs.proof("pb")))
            shared = me.calculateKeyingMaterial()
            val tag = tagBytes(me.createRound3PayloadToSend(shared).macTag)
            lines += line2
            sent(buildJsonObject {
                put("a", element(mine.a))
                putJsonArray("pa") { proof(mine.knowledgeProofForX2s).forEach(::add) }
                put("tag", HEX.formatHex(tag))
            })
        } catch (e: CryptoException) {
            throw Unfit("line 2", e)
        }
    }

    /** The PC has proven that it knows the code too; only now is there anything to say. */
    fun keys(line4: ByteArray): Keys {
        val tag = HEX.parseHex(digits(fields(line4)["tag"], EXPONENT))
        try {
            me.validateRound3PayloadReceived(JPAKERound3Payload(PC, BigInteger(tag)), shared)
        } catch (e: CryptoException) {
            throw Unfit("line 4", e)
        }
        return Keys(shared, lines + line4)
    }

    private fun sent(message: JsonObject): ByteArray = message.toString().encodeToByteArray().also { lines += it }

    /**
     * What the shared number gives (HKDF with SHA-256): a key for each purpose. The four lines go into them as they were on the wire, so a line that was
     * changed on the way, though it says the same, leaves the two sides with different keys.
     */
    class Keys(shared: BigInteger, lines: List<ByteArray>) {
        private val bytes = BigIntegers.asUnsignedByteArray(ELEMENT / 2, shared)
        private val root = MessageDigest.getInstance("SHA-256").let { d ->
            for (l in lines) { d.update(ByteBuffer.allocate(4).putInt(l.size).array()); d.update(l) }
            hmac(d.digest(), bytes)
        }
        private val used = mutableSetOf<String>()

        /**
         * The two digits on both screens. From the shared number alone, which nobody can change once line 2 is out: were the lines in it too, somebody
         * who knows the code could word line 3 in other ways until both screens agree.
         */
        val number: Int = BigInteger(1, hmac("yorahm-pair-2 number".encodeToByteArray(), bytes).copyOf(8)).mod(BigInteger.valueOf(100)).toInt()

        fun key(purpose: String): ByteArray = hmac(root, "yorahm-pair-2 $purpose".encodeToByteArray() + 1)

        /** [who] = "phone" or "pc", who says it. */
        fun seal(who: String, message: JsonObject): ByteArray {
            check(used.add(who)) { "one line for each key: a second one would give away both" }
            val hidden = cipher(who, message.toString().encodeToByteArray())
            return buildJsonObject { put("sealed", Base64.getEncoder().encodeToString(hidden + hmac(key("$who mac"), hidden))) }.toString().encodeToByteArray()
        }

        fun open(who: String, line: ByteArray): JsonObject {
            val raw = (fields(line)["sealed"] as? JsonPrimitive)?.content?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
            if (raw == null || raw.size < 32) throw Unfit("not sealed")
            val hidden = raw.copyOf(raw.size - 32)
            if (!MessageDigest.isEqual(raw.copyOfRange(hidden.size, raw.size), hmac(key("$who mac"), hidden))) throw Unfit("not sealed with this key")
            return fields(cipher(who, hidden))
        }

        private fun cipher(who: String, text: ByteArray): ByteArray {
            val stream = ByteArray(text.size)
            SHAKEDigest(256).run { update(key("$who cipher"), 0, 32); doFinal(stream, 0, stream.size) }
            return ByteArray(text.size) { (text[it].toInt() xor stream[it].toInt()).toByte() }
        }

        private fun hmac(key: ByteArray, text: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(text) }
    }

    companion object {
        const val VERSION = 2

        // Who says it is part of every proof, so neither side's words can be sent back to it.
        private const val PHONE = "yorahm-pair-2/phone"
        private const val PC = "yorahm-pair-2/pc"
        private val GROUP = JPAKEPrimeOrderGroups.NIST_3072
        private const val ELEMENT = 768 // hex digits
        private const val EXPONENT = 64
        private val HEX = HexFormat.of()

        fun fields(line: ByteArray): JsonObject =
            runCatching { Json.parseToJsonElement(line.decodeToString(throwOnInvalidSequence = true)) as JsonObject }
                .getOrElse { throw Unfit("not an object of JSON", it) }

        /** BouncyCastle reads a tag's 32 bytes as a signed number. Filled up in front with its sign, they are the tag again. */
        fun tagBytes(tag: BigInteger): ByteArray = tag.toByteArray().let { short -> ByteArray(32 - short.size) { if (tag.signum() < 0) -1 else 0 } + short }

        private fun element(n: BigInteger): String = n.toString(16).padStart(ELEMENT, '0')
        private fun proof(p: Array<BigInteger>): List<String> = listOf(element(p[0]), p[1].toString(16).padStart(EXPONENT, '0'))

        /** Exactly so many small digits. BouncyCastle would take any number and count with it: one of two million bits keeps a PC busy for seconds. */
        private fun digits(text: JsonElement?, count: Int): String {
            val s = (text as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (s?.length != count || s.any { it !in '0'..'9' && it !in 'a'..'f' }) throw Unfit("not a number of $count digits")
            return s
        }

        private fun number(text: JsonElement?, count: Int, below: BigInteger): BigInteger =
            BigInteger(digits(text, count), 16).also { if (it >= below) throw Unfit("too large") }

        /** BouncyCastle lets 1 pass for g3 and b: it lies in the group, and everybody knows its exponent. */
        private fun JsonObject.group(name: String): BigInteger =
            number(this[name], ELEMENT, GROUP.p).also { if (it <= BigInteger.ONE) throw Unfit("$name says nothing") }

        private fun JsonObject.proof(name: String): Array<BigInteger> {
            val pair = this[name] as? JsonArray
            if (pair?.size != 2) throw Unfit("$name is no proof")
            return arrayOf(number(pair[0], ELEMENT, GROUP.p), number(pair[1], EXPONENT, GROUP.q))
        }
    }
}

package com.yorahm.ssh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import org.bouncycastle.crypto.agreement.jpake.JPAKEPrimeOrderGroups
import org.bouncycastle.crypto.agreement.jpake.JPAKEUtil
import org.bouncycastle.crypto.digests.SHA256Digest
import java.math.BigInteger
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/** The phone's half against values that the PC's half is checked with as well (pairing.json), and against a PC that bends its numbers. */
class PairExchangeTest {
    private val known = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/pairing.json")).readText()).jsonObject
    private fun text(name: String) = known.getValue(name).jsonPrimitive.content
    private fun line(n: Int) = text("line$n").encodeToByteArray()
    private val secrets = known.getValue("phone").jsonObject.values.map { it.jsonPrimitive.content }

    /** Gives BouncyCastle these secrets, each of them 32 bytes. What it asks for in other sizes only hides its arithmetic from somebody with a clock. */
    private class Drawn(secrets: List<String>) : SecureRandom() {
        private val next = secrets.iterator()
        override fun nextBytes(bytes: ByteArray) = if (bytes.size == 32) HexFormat.of().parseHex(next.next()).copyInto(bytes).let {} else bytes.fill(0)
    }

    private fun phone(code: String = text("code")) = PairExchange(code, Drawn(secrets))

    @Test
    fun `same values as the PC side`() {
        val phone = phone()
        assertEquals(text("line1"), phone.line1().decodeToString())
        assertEquals(text("line3"), phone.line3(line(2)).decodeToString())
        val keys = phone.keys(line(4))
        for ((purpose, key) in known.getValue("keys").jsonObject) assertEquals(key.jsonPrimitive.content, HexFormat.of().formatHex(keys.key(purpose)), purpose)
        assertEquals(known.getValue("number").jsonPrimitive.int, keys.number)
        assertEquals(text("line5"), keys.seal("phone", known.getValue("told").jsonObject).decodeToString())
        assertEquals(known.getValue("answer"), keys.open("pc", line(6)))
    }

    @Test
    fun `a tag has all its 32 bytes, also when it begins with zeros or ones - one in 256 does`() {
        for (first in listOf("00", "0000", "007f", "0080", "ff", "ffff", "ff80", "ff7f", "7f", "80", "00".repeat(32), "ff".repeat(32))) {
            val tag = HexFormat.of().parseHex(first.padEnd(64, '5'))
            assertContentEquals(tag, PairExchange.tagBytes(BigInteger(tag)), first)
        }
    }

    @Test
    fun `the first line is the same whatever the code is - nobody can try codes against it`() {
        assertEquals(phone("000000").line1().decodeToString(), phone("999999").line1().decodeToString())
        assertNotEquals(PairExchange("000000").line1().decodeToString(), PairExchange("000000").line1().decodeToString())
    }

    @Test
    fun `a line that was changed on the way leaves both sides with different keys, even when it says the same`() {
        val spaced = text("line2").replaceFirst(",", ", ").encodeToByteArray()
        val keys = phone().run { line1(); line3(spaced); keys(line(4)) }
        assertEquals(known.getValue("number").jsonPrimitive.int, keys.number)
        assertFailsWith<PairExchange.Unfit> { keys.open("pc", line(6)) }
    }

    @Test
    fun `another code - the proof does not hold, and neither does the PC's`() {
        val phone = phone("012346").apply { line1() }
        assertNotEquals(text("line3").takeLast(70), phone.line3(line(2)).decodeToString().takeLast(70))
        assertFailsWith<PairExchange.Unfit> { phone.keys(line(4)) }
    }

    @Test
    fun `one line for each key`() {
        val keys = phone().run { line1(); line3(line(2)); keys(line(4)) }
        keys.seal("phone", buildJsonObject {})
        assertFailsWith<IllegalStateException> { keys.seal("phone", buildJsonObject {}) }
    }

    @Test
    fun `a sealed line that is another's, or cut, or not sealed at all, is refused`() {
        val keys = phone().run { line1(); line3(line(2)); keys(line(4)) }
        // One letter turned into another on the way: the cipher alone would let that through, and it still reads.
        val raw = Base64.getDecoder().decode(PairExchange.fields(line(6)).getValue("sealed").jsonPrimitive.content)
        val at = known.getValue("answer").toString().indexOf("desk")
        raw[at] = (raw[at].toInt() xor 'd'.code xor 'b'.code).toByte()
        assertFailsWith<PairExchange.Unfit> { keys.open("pc", """{"sealed":"${Base64.getEncoder().encodeToString(raw)}"}""".encodeToByteArray()) }
        val cut = text("line6").replace("\"}", "A\"}")
        for (bad in listOf(text("line5"), cut, """{"sealed":""}""", """{"sealed":"AAAA"}""", """{"sealed":"not base64!"}""", """{"sealed":7}""", "{}", "[]", "")) {
            assertFailsWith<PairExchange.Unfit>(bad) { keys.open("pc", bad.encodeToByteArray()) }
        }
    }

    // ── a PC that does not play by the rules ────────────────────────────────────────────────────────────────────────

    private val group = JPAKEPrimeOrderGroups.NIST_3072
    private val random = SecureRandom()
    private fun some() = BigInteger(255, random).add(BigInteger.ONE)
    private fun proof(base: BigInteger, x: BigInteger, secret: BigInteger, who: String = "yorahm-pair-2/pc") =
        JPAKEUtil.calculateZeroKnowledgeProof(group.p, group.q, base, x, secret, who, SHA256Digest.newInstance(), random)

    /** Line 2 with proofs that hold for whatever numbers it has. */
    private fun line2(
        line1: ByteArray, x3: BigInteger = some(), x4: BigInteger = some(), b: BigInteger? = null, who: String = "yorahm-pair-2/pc", bend: (JsonObject) -> JsonObject = { it },
    ): ByteArray {
        val theirs = PairExchange.fields(line1)
        val (g1, g2) = listOf("g1", "g2").map { BigInteger(theirs.getValue(it).jsonPrimitive.content, 16) }
        val g3 = group.g.modPow(x3, group.p)
        val g4 = group.g.modPow(x4, group.p)
        val base = g1.multiply(g2).mod(group.p).multiply(g3).mod(group.p)
        val secret = if (b == null) x4.multiply(BigInteger("012345".encodeToByteArray())).mod(group.q) else BigInteger.ZERO
        val half = b ?: base.modPow(secret, group.p)
        fun hex(n: BigInteger, digits: Int = 768) = n.toString(16).padStart(digits, '0')
        return bend(buildJsonObject {
            put("g3", hex(g3)); put("g4", hex(g4)); put("b", hex(half))
            for ((name, p) in listOf("p3" to proof(group.g, g3, x3, who), "p4" to proof(group.g, g4, x4, who), "pb" to proof(base, half, secret, who))) {
                putJsonArray(name) { add(hex(p[0])); add(hex(p[1], 64)) }
            }
        }).toString().encodeToByteArray()
    }

    @Test
    fun `numbers that say nothing are refused, though their proofs hold - BouncyCastle would take two of them`() {
        PairExchange("012345").run { line3(line2(line1())) } // honest: this is how it goes
        for ((what, bent) in mapOf<String, PairExchange.() -> ByteArray>(
            "g3 = 1" to { line2(line1(), x3 = BigInteger.ZERO) },
            "g4 = 1" to { line2(line1(), x4 = BigInteger.ZERO) },
            "b = 1" to { line2(line1(), b = BigInteger.ONE) },
        )) {
            assertFailsWith<PairExchange.Unfit>(what) { PairExchange("012345").run { line3(bent()) } }
        }
    }

    @Test
    fun `an exponent is below the order of the group, though one that is larger by it proves the same`() {
        val digits = group.q.bitLength() / 4
        for (name in listOf("p3", "p4", "pb")) {
            var larger: String? = null
            val phone = PairExchange("012345")
            val line1 = phone.line1()
            var line2 = line2(line1)
            while (larger == null) { // it has to fit into the same number of digits, or its length alone gives it away
                val r = BigInteger((PairExchange.fields(line2).getValue(name) as JsonArray)[1].jsonPrimitive.content, 16)
                larger = (r + group.q).toString(16).takeIf { it.length <= digits }?.padStart(digits, '0')
                if (larger == null) line2 = line2(line1)
            }
            val bent = JsonObject(PairExchange.fields(line2).mapValues { (k, v) ->
                if (k != name) v else JsonArray(listOf((v as JsonArray)[0], JsonPrimitive(larger)))
            })
            assertFailsWith<PairExchange.Unfit>(name) { phone.line3(bent.toString().encodeToByteArray()) }
        }
    }

    @Test
    fun `numbers outside the group, proofs of others and numbers of another shape are refused`() {
        val p = group.p
        fun put(name: String, value: String): (JsonObject) -> JsonObject = { JsonObject(it + (name to JsonPrimitive(value))) }
        fun hex(n: BigInteger) = n.toString(16).padStart(768, '0')
        val bends = mapOf<String, PairExchange.() -> ByteArray>(
            "g3 of order 2" to { line2(line1(), bend = put("g3", hex(p - BigInteger.ONE))) },
            "g3 = 0" to { line2(line1(), bend = put("g3", hex(BigInteger.ZERO))) },
            "g3 = p" to { line2(line1(), bend = put("g3", hex(p))) },
            "the phone's own proofs" to { line2(line1(), who = "yorahm-pair-2/phone") },
            "the phone's own values" to {
                val l = line1()
                val mine = PairExchange.fields(l)
                line2(l, bend = { o -> JsonObject(o + listOf("g3" to "g1", "g4" to "g2", "p3" to "p1", "p4" to "p2").associate { (its, my) -> its to mine.getValue(my) }) })
            },
            "capital digits" to { line2(line1(), bend = { o -> JsonObject(o + ("b" to JsonPrimitive(o.getValue("b").jsonPrimitive.content.uppercase()))) }) },
            "a digit too many" to { line2(line1(), bend = { o -> JsonObject(o + ("b" to JsonPrimitive("0" + o.getValue("b").jsonPrimitive.content))) }) },
            "a number, not a text" to { line2(line1(), bend = { o -> JsonObject(o + ("b" to JsonPrimitive(7))) }) },
            "no proof" to { line2(line1(), bend = { o -> JsonObject(o - "pb") }) },
            "nothing at all" to { line1(); "{}".encodeToByteArray() },
        )
        for ((what, bent) in bends) assertFailsWith<PairExchange.Unfit>(what) { PairExchange("012345").run { line3(bent()) } }
    }
}

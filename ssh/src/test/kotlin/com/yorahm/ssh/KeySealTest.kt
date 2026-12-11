package com.yorahm.ssh

import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class KeySealTest {
    private val aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val seal = KeySeal { aes }
    private val secret = SshKeys.generate("t").privateOpenSsh.toByteArray()

    @Test
    fun `round trip`() {
        assertContentEquals(secret, seal.open(seal.seal(secret)))
    }

    @Test
    fun `the sealed bytes do not show the key`() {
        assertFalse("OPENSSH" in String(seal.seal(secret), Charsets.ISO_8859_1))
    }

    @Test
    fun `tampering is refused`() {
        val sealed = seal.seal(secret)
        sealed[sealed.size - 1] = (sealed[sealed.size - 1].toInt() xor 1).toByte()
        assertFailsWith<AEADBadTagException> { seal.open(sealed) }
    }

    @Test
    fun `another key cannot open it`() {
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertFailsWith<AEADBadTagException> { KeySeal { other }.open(seal.seal(secret)) }
    }

    @Test
    fun `every seal uses a new nonce`() {
        assertFalse(seal.seal(secret).copyOf(12).contentEquals(seal.seal(secret).copyOf(12)))
    }
}

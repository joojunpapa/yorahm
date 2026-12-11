package com.yorahm.ssh

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a machine or a pairing reply sends is checked before the phone keeps it (security review 2026-12-05). */
class HardeningTest {
    private val b64 = "AAAAC3NzaC1lZDI1NTE5AAAAIIXJgoW6AZTbOx8PvOLLNk8t/BjBVWP+xEjoelG9stkA"

    @Test
    fun `a download stops past its limit whatever size was announced`() {
        val out = ByteArrayOutputStream()
        assertEquals(10, copyAtMost(ByteArrayInputStream(ByteArray(10)), out, 10))
        assertEquals(10, out.size())
        assertFailsWith<TooLarge> { copyAtMost(ByteArrayInputStream(ByteArray(200_000)), ByteArrayOutputStream(), 100_000) }
    }

    @Test
    fun `host keys hold one known_hosts line - no line breaks, patterns or odd types`() {
        val host = SshHost("desk", "100.0.0.2", "u")
        assertEquals("100.0.0.2 ssh-ed25519 $b64", HostKey(host, "ssh-ed25519", b64).knownHostsLine())
        HostKey(host.copy(address = "fd7a:115c:a1e0::1"), "ssh-ed25519", b64)
        HostKey(host.copy(address = "desk.tail1234.ts.net"), "ssh-ed25519", b64)
        for (address in listOf("100.0.0.2\n* ssh-ed25519 $b64", "*", "a,b", "!x", "a b", "")) {
            assertFailsWith<IllegalArgumentException>(address) { HostKey(host.copy(address = address), "ssh-ed25519", b64) }
        }
        assertFailsWith<IllegalArgumentException> { HostKey(host, "x", b64) }
        assertFailsWith<IllegalArgumentException> { HostKey(host, "ssh-ed25519", "not base64!") }
    }

    @Test
    fun `a pairing reply with a field that could change other lines is refused`() {
        assertTrue(Pairing.usable(SshHost("desk", "100.0.0.2", "me")))
        assertFalse(Pairing.usable(SshHost("desk", "100.0.0.2\n*", "me")))
        assertFalse(Pairing.usable(SshHost("desk", "100.0.0.2", "me x")))
        assertFalse(Pairing.usable(SshHost("de sk", "100.0.0.2", "me")))
        val bad = """{"hosts":[{"name":"desk","address":"100.0.0.2,*","user":"me"}]}"""
        val e = assertFailsWith<Pairing.PairingRefused> { Pairing.hostsOf(bad) }
        assertEquals(Pairing.PairingRefused.Why.UNTRUSTED_REPLY, e.why)
    }
}

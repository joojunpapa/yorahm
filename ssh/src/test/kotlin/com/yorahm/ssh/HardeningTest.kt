package com.yorahm.ssh

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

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
    fun `a host key is one word of a known type and one of base64 - no line breaks, no odd types`() {
        assertEquals(HostKey("ssh-ed25519", b64), HostKey.of("ssh-ed25519 $b64"))
        for (bad in listOf("x $b64", "ssh-rsa $b64", "ssh-ed25519 not base64!", "ssh-ed25519 nonsense", "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5", "ssh-ed25519 ", "ssh-ed25519", "ssh-ed25519 $b64 comment", "ssh-ed25519 $b64\n* ssh-ed25519 $b64", "")) {
            assertNull(HostKey.of(bad), bad)
        }
        assertFailsWith<IllegalArgumentException> { HostKey("x", b64) }
        assertFailsWith<IllegalArgumentException> { HostKey("ssh-ed25519", "$b64\n$b64") }
    }

    @Test
    fun `a pairing reply with a field that could change other lines is refused`() {
        fun hosts(name: String = "desk", address: String = "100.0.0.2", user: String = "me", more: String = "") =
            Pairing.hostsOf("""{"hosts":[{"name":"$name","address":"$address","user":"$user"$more}]}""")
        assertEquals(listOf(SshHost("desk", "100.0.0.2", "me")), hosts())
        val key = ""","hostKey":"ssh-ed25519 $b64\nnas ssh-ed25519 $b64""""
        for (bad in listOf<() -> Any>({ hosts(address = "100.0.0.2\\n*") }, { hosts(address = "100.0.0.2,*") }, { hosts(address = "!100.0.0.2") }, { hosts(user = "me x") }, { hosts(name = "de sk") }, { hosts(more = key) })) {
            assertEquals(Pairing.PairingRefused.Why.UNTRUSTED_REPLY, assertFailsWith<Pairing.PairingRefused> { bad() }.why)
        }
    }
}

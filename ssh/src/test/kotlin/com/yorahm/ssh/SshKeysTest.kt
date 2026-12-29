package com.yorahm.ssh

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import net.schmizz.sshj.SSHClient
import java.io.File
import java.net.ServerSocket
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SshKeysTest {
    @Test
    fun `a generated key loads in sshj and its public half matches the authorized_keys line`() {
        val pair = SshKeys.generate("sct-test")
        assertTrue(pair.privateOpenSsh.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n"))
        assertTrue(pair.publicLine.matches(Regex("ssh-ed25519 [A-Za-z0-9+/=]+ sct-test")))
        val loaded = SSHClient().loadKeys(pair.privateOpenSsh, null, null)
        val blob = net.schmizz.sshj.common.Buffer.PlainBuffer().putPublicKey(loaded.public).compactData
        assertEquals(pair.publicLine.split(" ")[1], Base64.getEncoder().encodeToString(blob))
    }

    @Test
    fun `two keys are never the same and toString hides the private key`() {
        val a = SshKeys.generate("a")
        val b = SshKeys.generate("a")
        assertTrue(a.publicLine != b.publicLine)
        assertTrue("PRIVATE" !in a.toString())
    }

    @Test
    fun `the line for setting up by hand is restricted`() {
        val pair = SshKeys.generate("sct-test")
        assertEquals("restrict ${pair.publicLine}", SshKeys.handLine(pair.publicLine))
    }

    @Test
    fun `whose fingerprint is fetched for a person to compare is told nothing, and the connection ends there`() = runBlocking<Unit> {
        // Nobody has said yet that this is the machine. Had the key been agreed to for a moment, the connection would stand, and with a stranger.
        MemorySshd().use { sshd ->
            assertEquals(sshd.hostKey, SshKeys.fetchHostKey(listOf(Address("127.0.0.1", ServerSocket(0).use { it.localPort }), sshd.address)))
            var left = 500
            while (!sshd.last().ended && left-- > 0) delay(10)
            assertTrue(sshd.last().ended)
            assertEquals(emptyList<String>() to emptyMap<String, Int>(), sshd.last().users.toList() to sshd.last().heard.toMap())
        }
    }

    @Test
    fun `fingerprint reads like ssh-keygen`() {
        // ssh-keygen -lf on this line prints SHA256:nThbg6kXUpJWGl7E1IGOCspRomTxdCARLviKw6E5SY8 (empty-key test vector).
        val key = HostKey("ssh-ed25519", "AAAAC3NzaC1lZDI1NTE5AAAAIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
        val expected = File("/tmp").let { ProcessBuilder("ssh-keygen", "-lf", "-").redirectErrorStream(true).start() }.run {
            outputStream.bufferedWriter().use { it.write("1.2.3.4 $key\n") }
            inputStream.bufferedReader().readText().split(" ").getOrNull(1)
        }
        if (expected != null) assertEquals(expected, key.fingerprint)
    }
}

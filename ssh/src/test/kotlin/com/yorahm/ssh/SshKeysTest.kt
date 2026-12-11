package com.yorahm.ssh

import net.schmizz.sshj.SSHClient
import java.io.File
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
    fun `fingerprint reads like ssh-keygen`() {
        // ssh-keygen -lf on this line prints SHA256:nThbg6kXUpJWGl7E1IGOCspRomTxdCARLviKw6E5SY8 (empty-key test vector).
        val key = HostKey(SshHost("x", "1.2.3.4", "u"), "ssh-ed25519", "AAAAC3NzaC1lZDI1NTE5AAAAIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
        val expected = File("/tmp").let { ProcessBuilder("ssh-keygen", "-lf", "-").redirectErrorStream(true).start() }.run {
            outputStream.bufferedWriter().use { it.write("1.2.3.4 ${key.type} ${key.base64}\n") }
            inputStream.bufferedReader().readText().split(" ").getOrNull(1)
        }
        if (expected != null) assertEquals(expected, key.fingerprint)
        assertEquals("1.2.3.4 ssh-ed25519 ${key.base64}", key.knownHostsLine())
    }
}

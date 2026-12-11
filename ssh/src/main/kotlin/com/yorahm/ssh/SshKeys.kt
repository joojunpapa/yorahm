package com.yorahm.ssh

import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.util.OpenSSHPrivateKeyUtil
import org.bouncycastle.crypto.util.OpenSSHPublicKeyUtil
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.util.Base64

/** A new SSH identity: the private key in OpenSSH text (stays on the phone — D87) and the line for authorized_keys. */
class SshKeyPair(val privateOpenSsh: String, val publicLine: String) {
    override fun toString() = "SshKeyPair($publicLine)" // never print the private half
}

/** A machine's host key as seen on first contact, to be compared with the PC's known_hosts by a person (D87). */
data class HostKey(val host: SshHost, val type: String, val base64: String) {
    // Kept as one known_hosts line: nothing in it may start another line or read as a pattern (security review 2026-12-05).
    init {
        require(ADDRESS.matches(host.address)) { "not an address: ${host.address}" }
        require(type in TYPES) { "not a host key type: $type" }
        require(runCatching { Base64.getDecoder().decode(base64) }.getOrNull()?.isNotEmpty() == true) { "not a key" }
    }

    /** Same text as `ssh-keygen -lf`: SHA256:<base64 without padding>. */
    val fingerprint: String
        get() = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(base64)),
        )

    /** The known_hosts line to keep once a person has confirmed the fingerprint. */
    fun knownHostsLine(): String = (if (host.port == 22) host.address else "[${host.address}]:${host.port}") + " $type $base64"

    companion object {
        /** An IP address or a host name: letters, digits, dots, colons (IPv6) and hyphens. */
        val ADDRESS = Regex("[A-Za-z0-9][A-Za-z0-9.:-]{0,252}")
        val TYPES = setOf("ssh-ed25519", "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521", "ssh-rsa")
    }
}

object SshKeys {
    /**
     * The line a person pastes into authorized_keys by hand (D182). restrict shuts forwarding and the pty and leaves
     * commands and SFTP, all the app uses. No from= as pairing adds: a hand set-up may run over a LAN, off the tailnet.
     */
    fun handLine(publicLine: String) = "restrict $publicLine"

    fun generate(comment: String, random: SecureRandom = SecureRandom()): SshKeyPair {
        BouncyCastle.install()
        val gen = Ed25519KeyPairGenerator().apply { init(Ed25519KeyGenerationParameters(random)) }
        val pair = gen.generateKeyPair()
        val private = OpenSSHPrivateKeyUtil.encodePrivateKey(pair.private)
        val public = OpenSSHPublicKeyUtil.encodePublicKey(pair.public)
        val pem = Base64.getMimeEncoder(70, "\n".toByteArray()).encodeToString(private)
        return SshKeyPair(
            privateOpenSsh = "-----BEGIN OPENSSH PRIVATE KEY-----\n$pem\n-----END OPENSSH PRIVATE KEY-----\n",
            publicLine = "ssh-ed25519 ${Base64.getEncoder().encodeToString(public)} $comment",
        )
    }

    /**
     * Connects only far enough to see the host key, trusts nothing, and returns the key. Nothing is authenticated or
     * sent beyond the key exchange.
     */
    fun fetchHostKey(host: SshHost): HostKey {
        BouncyCastle.install()
        var seen: PublicKey? = null
        val ssh = SSHClient()
        ssh.addHostKeyVerifier(object : net.schmizz.sshj.transport.verification.HostKeyVerifier {
            override fun verify(hostname: String, port: Int, key: PublicKey): Boolean { seen = key; return false }
            override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = listOf("ssh-ed25519")
        })
        ssh.connectTimeout = 15_000
        runCatching { ssh.connect(host.address, host.port) } // rejected on purpose once the key is seen
        runCatching { ssh.close() }
        val key = checkNotNull(seen) { "${host.name}: no host key received" }
        val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
        val type = String(blob, 4, ((blob[0].toInt() and 0xff) shl 24) or ((blob[1].toInt() and 0xff) shl 16) or ((blob[2].toInt() and 0xff) shl 8) or (blob[3].toInt() and 0xff))
        return HostKey(host, type, Base64.getEncoder().encodeToString(blob))
    }
}

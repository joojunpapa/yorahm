package com.yorahm.ssh

import kotlinx.coroutines.CancellationException
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.transport.verification.HostKeyVerifier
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

/** A machine's own key, written `type base64` as in OpenSSH's files. */
data class HostKey(val type: String, val base64: String) {
    // Kept in files of one key a line: nothing in it may start another line or read as a pattern (security review 2026-12-05).
    init {
        require(type in TYPES) { "not a host key type: $type" }
        // A key's bytes begin with its type, after four for the length: what does not is something else that happens to be base64.
        val head = runCatching { Base64.getDecoder().decode(base64) }.getOrNull()?.let { if (it.size > 4 + type.length) it.copyOfRange(4, 4 + type.length) else null }
        require(head != null && String(head) == type) { "not a key" }
    }

    /** Same text as `ssh-keygen -lf`: SHA256:<base64 without padding>. */
    val fingerprint: String
        get() = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(base64)),
        )

    override fun toString() = "$type $base64"

    companion object {
        val TYPES = setOf("ssh-ed25519", "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521", "ssh-rsa")

        /** `type base64`, or null when it is anything else. */
        fun of(text: String): HostKey? = text.split(' ').takeIf { it.size == 2 }?.let { (type, b64) -> runCatching { HostKey(type, b64) }.getOrNull() }

        internal fun of(key: PublicKey): HostKey {
            val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
            return HostKey(Buffer.PlainBuffer(blob).readString(), Base64.getEncoder().encodeToString(blob))
        }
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
     * The key of whatever answers first at one of these addresses, for a person to compare. Connects only far enough to see it, trusts
     * nothing, and sends nothing beyond the key exchange.
     */
    suspend fun fetchHostKey(addresses: List<Address>): HostKey {
        var last: Exception? = null
        for (at in addresses) {
            val look = Look()
            try {
                keyExchange(at, look, FETCH_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e // always: Look refuses every key once it has seen it
            }
            look.seen?.let { return HostKey.of(it) }
        }
        throw IllegalStateException(last?.message ?: "no address", last)
    }

    private class Look : HostKeyVerifier {
        @Volatile
        var seen: PublicKey? = null

        override fun verify(hostname: String, port: Int, key: PublicKey): Boolean { seen = key; return false }
        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = listOf("ssh-ed25519")
    }

    private const val FETCH_MS = 8_000L
}

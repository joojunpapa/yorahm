package com.yorahm.ssh

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals the SSH private key at rest (D87). The app passes a key that lives in Android Keystore and cannot be read
 * out, so a copy of the app's files alone does not reveal the SSH key. AES-GCM: tampering fails the open.
 * Layout: [12-byte nonce][ciphertext + 16-byte tag].
 */
class KeySeal(private val key: () -> SecretKey) {
    fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORM)
        // Android Keystore keys pick their own nonce; plain JVM keys get a fresh random one.
        runCatching { cipher.init(Cipher.ENCRYPT_MODE, key()) }.getOrElse {
            cipher.init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, ByteArray(NONCE).also(SecureRandom()::nextBytes)))
        }
        val nonce = cipher.iv
        check(nonce.size == NONCE) { "unexpected nonce size ${nonce.size}" }
        return ByteBuffer.allocate(NONCE + cipher.getOutputSize(plain.size)).put(nonce).put(cipher.doFinal(plain)).array()
    }

    fun open(sealed: ByteArray): ByteArray {
        require(sealed.size > NONCE) { "sealed data too short" }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 0, NONCE))
        return cipher.doFinal(sealed, NONCE, sealed.size - NONCE)
    }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val NONCE = 12
        const val TAG_BITS = 128
    }
}

package com.yorahm.ssh

import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

/**
 * Android ships a stripped provider also named "BC"; sshj looks the provider up by that name and fails on ed25519
 * with the stub (first test app, 2026-11-28; host-key fetch on the emulator, 2026-12-01 — "no host key received"). Every entry
 * into sshj or BouncyCastle in this module calls [install] first. Harmless on a desktop JVM. Lives here, not in the
 * app, so the app never touches the SSH library's crypto (D89 check).
 */
internal object BouncyCastle {
    @Synchronized
    fun install() {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) is BouncyCastleProvider) return
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        Security.addProvider(BouncyCastleProvider())
    }
}

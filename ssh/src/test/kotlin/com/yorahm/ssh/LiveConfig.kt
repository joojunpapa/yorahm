package com.yorahm.ssh

import java.io.File

/**
 * The machines the live tests reach: this PC's pairing config (tools/sct_pair.py reads the same file), so no address or
 * user name sits in the repo (D171). Another file: SCT_PAIR_CONFIG. Read only when a live test runs.
 */
object LiveConfig {
    val hosts: List<SshHost> by lazy {
        Pairing.hostsOf(File(System.getenv("SCT_PAIR_CONFIG") ?: "${System.getProperty("user.home")}/.config/sct/pair.json").readText())
    }
}

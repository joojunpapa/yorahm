package com.yorahm.ssh

import java.io.File

/**
 * The machines the live tests reach: this PC's pairing config (tools/yorahm_pair.py reads the same file), so no address
 * or user name sits in the repo (D171). Another file: SCT_PAIR_CONFIG. Their keys: ~/.config/sct/live/known_hosts, or
 * SCT_KNOWN_HOSTS. Read only when a live test runs.
 */
object LiveConfig {
    /** The pairing config as the tool finds it: the new place, else where it was before 0.2.2 (D249). */
    val file: File get() = System.getenv("SCT_PAIR_CONFIG")?.let(::File)
        ?: File("$home/.config/yorahm/pair.json").takeIf { it.isFile } ?: File("$home/.config/sct/pair.json")
    private val home = System.getProperty("user.home")
    private val knownHosts get() = File(System.getenv("SCT_KNOWN_HOSTS") ?: "$home/.config/sct/live/known_hosts")
    val hosts: List<SshHost> by lazy { MachineFiles.withKeys(Pairing.hostsOf(file.readText()), knownHosts.readText()) }

    /** The background machine, which is also the way in to the others (D180). */
    val background: SshHost by lazy {
        val name = Regex("\"backgroundHost\"\\s*:\\s*\"([^\"]*)\"").find(file.readText())?.groupValues?.get(1)
        hosts.firstOrNull { it.name == name } ?: hosts.first()
    }
}

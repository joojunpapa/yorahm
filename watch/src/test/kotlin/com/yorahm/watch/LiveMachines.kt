package com.yorahm.watch

import com.yorahm.ssh.MachineFiles
import com.yorahm.ssh.Pairing
import com.yorahm.ssh.SshCredentials
import com.yorahm.ssh.SshHost
import java.io.File

/**
 * The machines the live tests reach — the same key and the same pairing config as the ssh module's LiveConfig, so no
 * address or user name sits in the repo (D171). Off unless SCT_LIVE=1.
 */
object LiveMachines {
    val live = System.getenv("SCT_LIVE") == "1"
    private val home = System.getProperty("user.home")
    val credentials by lazy { SshCredentials(File(System.getenv("SCT_KEY") ?: "$home/.config/sct/live/key").readText()) }
    private val knownHosts get() = File(System.getenv("SCT_KNOWN_HOSTS") ?: "$home/.config/sct/live/known_hosts")
    /** The pairing config as the tool finds it: the new place, else where it was before 0.2.2 (D249). */
    private val config: File get() = System.getenv("SCT_PAIR_CONFIG")?.let(::File)
        ?: File("$home/.config/yorahm/pair.json").takeIf { it.isFile } ?: File("$home/.config/sct/pair.json")
    val hosts: List<SshHost> by lazy { MachineFiles.withKeys(Pairing.hostsOf(config.readText()), knownHosts.readText()) }
}

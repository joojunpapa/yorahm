package com.yorahm.watch

import com.yorahm.ssh.SshHost
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** D241: Apply reconnects only when what the watch is built from changed. */
class WatchInputsTest {
    private val hosts = listOf(SshHost("a", "10.0.0.1", "u"), SshHost("b", "10.0.0.2", "u"))
    private val base = WatchInputs(WatchConfig(hosts, "a"), "key", Toggles())

    @Test
    fun `nothing the watch uses changed - no reconnect`() {
        assertFalse(WatchInputs.reconnect(base, base.copy()))
    }

    @Test
    fun `a machine, the background machine, the key or a background toggle changed - reconnect`() {
        assertTrue(WatchInputs.reconnect(base, base.copy(config = WatchConfig(hosts.take(1), "a"))))
        assertTrue(WatchInputs.reconnect(base, base.copy(config = WatchConfig(listOf(hosts[0].copy(address = "10.0.0.9"), hosts[1]), "a"))))
        assertTrue(WatchInputs.reconnect(base, base.copy(config = WatchConfig(hosts, "b"))))
        assertTrue(WatchInputs.reconnect(base, base.copy(privateKey = "other")))
        assertTrue(WatchInputs.reconnect(base, base.copy(toggles = Toggles(backgroundWatch = false))))
    }

    @Test
    fun `setup finished or undone - reconnect`() {
        assertTrue(WatchInputs.reconnect(null, base))
        assertTrue(WatchInputs.reconnect(base, null))
    }

    @Test
    fun `the key is never printed`() {
        assertFalse("SECRET" in base.copy(privateKey = "SECRET").toString())
    }
}

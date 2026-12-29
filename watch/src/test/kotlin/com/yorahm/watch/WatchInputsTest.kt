package com.yorahm.watch

import com.yorahm.ssh.Address
import com.yorahm.ssh.SshHost
import com.yorahm.watch.WatchInputs.Next
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** D241: leaving the settings reconnects only when what the running watch is built from changed. */
class WatchInputsTest {
    private val hosts = listOf(SshHost("a", "10.0.0.1", "u"), SshHost("b", "10.0.0.2", "u"))
    private val base = WatchInputs(WatchConfig(hosts, "a"), "key", Toggles())

    @Test
    fun `nothing the watch uses changed - it stays`() {
        assertEquals(Next.STAY, WatchInputs.leaving(base, base.copy(), going = false))
    }

    @Test
    fun `a machine, the background machine, the key or a background toggle changed - reconnect`() {
        for (now in listOf(
            base.copy(config = WatchConfig(hosts.take(1), "a")),
            base.copy(config = WatchConfig(listOf(hosts[0].copy(addresses = hosts[0].addresses + Address("10.0.0.9")), hosts[1]), "a")),
            base.copy(config = WatchConfig(listOf(hosts[0].copy(hostKeys = listOf(FakeSsh.key)), hosts[1]), "a")),
            base.copy(config = WatchConfig(hosts, "b")),
            base.copy(privateKey = "other"),
            base.copy(toggles = Toggles(backgroundWatch = false)),
        )) assertEquals(Next.RECONNECT, WatchInputs.leaving(base, now, going = false), "$now")
    }

    @Test
    fun `nothing runs yet, or there is nothing to go to any more`() {
        assertEquals(Next.RECONNECT, WatchInputs.leaving(null, base, going = false))
        assertEquals(Next.SET_UP, WatchInputs.leaving(base, null, going = false))
        assertEquals(Next.SET_UP, WatchInputs.leaving(null, null, going = false))
    }

    @Test
    fun `with a photo on its way the new settings count once it has arrived`() {
        // Back from the settings cut it off; and put away from there, the app went on by the old ones although it had arrived long since.
        val now = base.copy(privateKey = "other")
        assertEquals(Next.LATER, WatchInputs.leaving(base, now, going = true))
        assertEquals(Next.STAY, WatchInputs.leaving(base, base.copy(), going = true))
        assertEquals(Next.SET_UP, WatchInputs.leaving(base, null, going = true)) // there is nowhere to go to
    }

    @Test
    fun `the key is never printed`() {
        assertFalse("SECRET" in base.copy(privateKey = "SECRET").toString())
    }
}

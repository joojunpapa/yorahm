package com.yorahm.watch

import com.yorahm.core.hc.AgyPickers
import com.yorahm.core.hc.HcCommands
import com.yorahm.ssh.SshjConnector
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * D240 against a real agy: a throwaway session's pickers read with their effort row, opens that overlap or are
 * cancelled leave no picker behind, and a switch and its way back work. Switching rewrites agy's global
 * settings.json, so this saves the file first and writes it back after — and runs only when asked by name:
 * SCT_LIVE=1 SCT_LIVE_AGY=1 ./gradlew :watch:test --tests '*LiveAgyPickerTest*'
 */
class LiveAgyPickerTest {
    private val settings = "\$HOME/.gemini/antigravity-cli/settings.json"

    @Test
    fun `agy pickers - effort row, overlapping and cancelled opens, switch and back`() = runBlocking<Unit> {
        if (!LiveMachines.live || System.getenv("SCT_LIVE_AGY") != "1") return@runBlocking
        var tried = 0
        for (host in LiveMachines.hosts) {
            SshjConnector().connect(host, LiveMachines.credentials, keepAliveSec = 60).use { c ->
                if (c.exec("command -v agy || test -x \$HOME/.local/bin/agy && echo yes").isBlank()) return@use
                tried++
                val saved = c.exec("base64 -w0 $settings").trim()
                val hashBefore = c.exec("sha256sum $settings | cut -d' ' -f1").trim()
                // A folder agy already trusts, so no trust question comes up (and the trust list is not touched).
                val folder = c.exec("jq -r '.trustedWorkspaces[0] // empty' $settings").trim()
                assertTrue(folder.isNotEmpty(), "${host.name}: no trusted folder for a throwaway session")
                val started = c.exec("${HcCommands.HC} run --bg --json --no-notify --no-parent --name sct-live-agy --cwd '$folder' -- agy")
                val terminal = Regex(""""address":"([^"/]+)"""").find(started)?.groupValues?.get(1)
                assertNotNull(terminal, "${host.name}: hc run gave $started")
                val address = "${host.name}/$terminal"
                val control = SessionControl({ if (it == host.name) c else null })
                suspend fun screen() = c.exec("${HcCommands.HC} read $terminal")
                suspend fun noPicker(why: String) {
                    val s = screen()
                    assertEquals(null, AgyPickers.modelMenu(s), "$why: model picker left open")
                    assertEquals(null, AgyPickers.effortMenu(s), "$why: effort picker left open")
                    assertTrue("No models match" !in s, "$why: a command typed into the picker's search")
                    assertEquals("", AgyPickers.inputLine(s), "$why: something left in the input box")
                }
                try {
                    for (i in 1..60) { if ("? for shortcuts" in screen()) break; delay(500) }

                    val menu = assertNotNull(control.agyModelMenu(address), "the model picker read")
                    assertTrue(menu.efforts.isNotEmpty(), "effort row read: ${menu.efforts}")
                    val effort = menu.efforts[assertNotNull(menu.effortCursor)]
                    val model = menu.options.first { it.current }.label
                    noPicker("after a read")

                    // Overlapping: a read, another read and an effort pick at once.
                    coroutineScope {
                        listOf(
                            async { control.agyModelMenu(address) != null },
                            async { control.agyModelMenu(address) != null },
                            async { control.setAgyEffort(address, effort).ok },
                        ).awaitAll().forEachIndexed { i, ok -> assertTrue(ok, "overlapping call $i") }
                    }
                    noPicker("after overlapping calls")

                    // Cancelled between the open and the esc: the dialog closed while it was reading.
                    for (after in listOf(250L, 20L, 100L)) { // after the open; while `/model` is still being typed
                        coroutineScope {
                            val read = launch { control.agyModelMenu(address) }
                            delay(after)
                            read.cancel()
                            read.join()
                        }
                        noPicker("after a read cancelled at $after ms")
                    }

                    // Back to back, as the dialog does after a switch: the next open typed right as the last picker closed.
                    repeat(8) { i ->
                        assertNotNull(control.agyModelMenu(address), "read $i in a row")
                        noPicker("after read $i in a row")
                    }

                    val otherEffort = menu.efforts.first { it != effort }
                    assertTrue(control.setAgyEffort(address, otherEffort).ok, "effort to $otherEffort")
                    assertTrue(control.setAgyEffort(address, effort).ok, "effort back to $effort")
                    val otherModel = menu.options.first { !it.current }.label
                    assertTrue(control.setAgyModel(address, otherModel).ok, "model to $otherModel")
                    assertEquals(otherModel, control.agyModelMenu(address)?.options?.first { it.current }?.label)
                    assertTrue(control.setAgyModel(address, model).ok, "model back to $model")
                    noPicker("at the end")
                } finally {
                    c.exec("${HcCommands.HC} kill $terminal; ${HcCommands.HC} rm $terminal")
                    c.exec("echo $saved | base64 -d > $settings")
                    assertEquals(hashBefore, c.exec("sha256sum $settings | cut -d' ' -f1").trim(), "${host.name}: settings.json restored")
                }
            }
        }
        assertTrue(tried > 0, "no machine with agy")
    }
}

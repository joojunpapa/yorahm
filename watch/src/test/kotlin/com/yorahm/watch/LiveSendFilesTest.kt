package com.yorahm.watch

import com.yorahm.core.hc.HcCommands
import com.yorahm.ssh.SshjConnector
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * D233 against real agents: a picture goes up as the app sends it, then is pasted apart from the words, and Claude
 * Code, Codex and Antigravity CLI each take it as a picture — not as a path in the words. Throwaway sessions on each
 * machine that has the agent; each costs a short answer, so this runs only when asked by name:
 * SCT_LIVE=1 SCT_LIVE_FILES=1 ./gradlew :watch:test --tests '*LiveSendFilesTest*' (SCT_LIVE_HOST=<name>: that machine only)
 */
class LiveSendFilesTest {
    private val picture = javaClass.getResourceAsStream("/live-picture.png")?.readBytes() ?: ByteArray(0)

    @Test
    fun `a picture and words reach each agent as a picture`() = runBlocking<Unit> {
        if (!LiveMachines.live || System.getenv("SCT_LIVE_FILES") != "1") return@runBlocking
        assertTrue(picture.isNotEmpty(), "test picture missing")
        val repo = File(System.getProperty("user.dir")).parentFile.path // a folder the agents already trust
        val agents = listOf(
            Triple("claude", "bash -lic 'claude --model haiku'", Regex("""\[Image #\d+\] two words""")),
            Triple("codex", "bash -lic 'codex --no-daemon -c model_reasoning_effort=low'", Regex("""\[Image #\d+\] two words""")),
            Triple("agy", "agy --model gemini-4-neon-low", Regex("""📎 1 image""")),
        )
        var tried = 0
        for (host in LiveMachines.hosts.filter { h -> System.getenv("SCT_LIVE_HOST")?.let { it == h.name } ?: true }) {
            SshjConnector().connect(host, LiveMachines.credentials, keepAliveSec = 60).use { c ->
                val control = SessionControl({ if (it == host.name) c else null })
                for ((agent, command, seen) in agents) {
                    if (c.exec("command -v $agent || test -x \$HOME/.local/bin/$agent && echo yes").isBlank()) continue
                    val folder = if (agent == "agy") c.exec("jq -r '.trustedWorkspaces[0] // empty' \$HOME/.gemini/antigravity-cli/settings.json").trim() else repo
                    if (folder.isEmpty()) continue
                    val started = c.exec("${HcCommands.HC} run --bg --json --no-notify --no-parent --name sct-live-files --cwd '$folder' -- $command")
                    val terminal = Regex(""""address":"([^"/]+)"""").find(started)?.groupValues?.get(1) ?: continue
                    val address = "${host.name}/$terminal"
                    try {
                        tried++
                        for (i in 1..40) { if (c.exec("${HcCommands.HC} get $terminal --json").contains("\"state\":\"idle\"")) break; delay(500) }
                        delay(2_000)
                        val path = control.upload(address, "sct-live-files", "picture.png", picture.inputStream())
                        assertTrue(path != null, "$agent: upload")
                        val sent = control.sendFiles(address, listOf(path!!), "two words. answer with one word: ok")
                        assertTrue(sent.ok, "$agent: send ${sent.why}")
                        var screen = ""
                        for (i in 1..40) {
                            screen = c.exec("${HcCommands.HC} read $terminal --lines 200")
                            if (seen.containsMatchIn(screen)) break
                            delay(1_000)
                        }
                        assertTrue(seen.containsMatchIn(screen), "$agent did not take it as a picture:\n${screen.takeLast(1500)}")
                        assertTrue(path !in screen.substringAfterLast("two words"), "$agent: the path went in the words")
                        c.exec("rm -f '$path'; rmdir \"\$(dirname '$path')\" 2>/dev/null; true")
                    } finally {
                        c.exec("${HcCommands.HC} kill $terminal; sleep 1; ${HcCommands.HC} rm $terminal")
                    }
                }
            }
        }
        assertTrue(tried > 0, "no machine with an agent")
    }
}

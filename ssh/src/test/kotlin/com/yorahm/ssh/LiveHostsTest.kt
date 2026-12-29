package com.yorahm.ssh

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Against the three real machines from the PC — the ssh module is plain JVM, so this is the same code the phone
 * runs. Off unless asked: SCT_LIVE=1 ./gradlew :ssh:test
 * Machines and their keys: [LiveConfig]. The phone's part: ~/.config/sct/live/key, a test key the machines accept (D82), or SCT_KEY.
 */
class LiveHostsTest {
    private val live = System.getenv("SCT_LIVE") == "1"
    private val home = System.getProperty("user.home")
    private val credentials by lazy { SshCredentials(File(System.getenv("SCT_KEY") ?: "$home/.config/sct/live/key").readText()) }
    private val hosts get() = LiveConfig.hosts
    private val hc = "\"\$HOME/.local/bin/hc\""

    @Test
    fun `every host - exec, first stream line, and cancel ends the remote command`() = runBlocking<Unit> {
        if (!live) return@runBlocking
        val failures = mutableListOf<String>()
        for (host in hosts) {
            try {
                SshjConnector().connect(host, credentials, keepAliveSec = 60).use { c ->
                    assertTrue(c.exec("$hc ls --json").contains("\"terminals\""), "${host.name} hc ls")
                    // A tag in the command line lets us find the remote process; [x] keeps pgrep from matching itself.
                    val tag = "sct-live-" + UUID.randomUUID().toString().take(8)
                    val command = ": $tag; sh -c '$hc events --json; kill 0' & cat >/dev/null; kill 0" // as core's RemoteCommand has it
                    val first = withTimeout(30_000) { c.lines(command).first() }
                    assertTrue(first.contains("\"terminals\""), "${host.name} snapshot")
                    // Hold a quiet stream, then cancel it like a block switch or a service stop would.
                    val job = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { c.lines(": $tag-hold; $command").collect {} }
                    delay(2_000)
                    assertTrue(running(c, "$tag-hold") > 0, "${host.name} stream should be running")
                    job.cancelAndJoin()
                    delay(1_000)
                    assertEquals(0, running(c, "$tag-hold"), "${host.name} remote command should end on cancel")
                    // The connection stays usable after a polite close.
                    assertTrue(c.exec("echo ok").trim() == "ok", "${host.name} connection usable after cancel")
                }
                // A command that ignores stdin EOF: the socket fallback must still end it and the stream.
                UnwrappedCheck.unwrapped(host, credentials, tag = "sct-live-raw-" + UUID.randomUUID().toString().take(8))
            } catch (e: Throwable) {
                failures += "${host.name}: ${e::class.simpleName}: ${e.message}"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private object UnwrappedCheck {
        suspend fun unwrapped(host: SshHost, credentials: SshCredentials, tag: String) = kotlinx.coroutines.coroutineScope {
            val c = SshjConnector().connect(host, credentials, keepAliveSec = 60)
            val job = launch(Dispatchers.IO) { c.lines(": $tag; sleep 300").collect {} }
            delay(2_000)
            val t0 = System.nanoTime()
            job.cancelAndJoin()
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue(ms < 10_000, "${host.name} unwrapped cancel took ${ms}ms")
            runCatching { c.close() }
            // sshd ends the session's processes when the connection drops.
            SshjConnector().connect(host, credentials, keepAliveSec = 60).use { check ->
                delay(1_000)
                val left = check.exec("pgrep -fc '[" + tag.first() + "]" + tag.drop(1) + "'; true").trim().toIntOrNull() ?: 0
                assertEquals(0, left, "${host.name} unwrapped remote command should be gone")
            }
        }
    }

    @Test
    fun `fetched host keys match the PC's known_hosts fingerprints`() = runBlocking<Unit> {
        if (!live) return@runBlocking
        for (host in hosts) {
            val key = SshKeys.fetchHostKey(host.addresses)
            val pc = ProcessBuilder("ssh-keygen", "-F", host.addresses.first().host, "-lf", "$home/.ssh/known_hosts").start()
                .inputStream.bufferedReader().readText()
            assertTrue(key.fingerprint in pc, "${host.name}: ${key.fingerprint} not in PC known_hosts")
        }
    }

    @Test
    fun `every other host through the background one - by its own key, a stream that ends on cancel, a file, and no relay left behind (D180)`() = runBlocking<Unit> {
        if (!live) return@runBlocking
        val middle = LiveConfig.background
        val bytes = ByteArray(300_000) { (it * 31 % 251).toByte() }
        SshjConnector().connect(middle, credentials, keepAliveSec = 60).use { watching ->
            val relay = "python3 -I -c import base64,sys;exec"
            val before = running(watching, relay) // a phone may be linked this way just now
            val failures = mutableListOf<String>()
            for (host in hosts - middle) try {
                val way = SshjConnector().connect(middle, credentials, keepAliveSec = 0)
                val reached = host.addresses.firstNotNullOfOrNull { at -> runCatching { way.reach(host, at) }.onFailure { failures += "${it.message}" }.getOrNull() } ?: continue
                reached.logIn(credentials, 60).use { c ->
                    failures.removeAll { it.startsWith(host.name) } // one address is enough
                    assertEquals(before + 1, running(watching, relay))
                    val tag = "sct-live-" + UUID.randomUUID().toString().take(8)
                    val job = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { c.lines(": $tag; sh -c 'sleep 300; kill 0' & cat >/dev/null; kill 0").collect {} }
                    delay(1_000)
                    assertTrue(running(c, tag) > 0, "${host.name} stream should be running")
                    job.cancelAndJoin(); delay(1_000)
                    assertEquals(0, running(c, tag), "${host.name} remote command should end on cancel")
                    val path = c.upload("sct-files/sct-live-test/way.bin", bytes.inputStream())
                    val back = java.io.ByteArrayOutputStream()
                    c.download(path, back, maxBytes = 1_000_000)
                    assertTrue(bytes.contentEquals(back.toByteArray()), "${host.name}: bytes differ")
                    c.exec("rm -r \"\$HOME/sct-files/sct-live-test\"; rmdir \"\$HOME/sct-files\" 2>/dev/null; true")
                }
                delay(1_000)
                assertEquals(before, running(watching, relay), "a relay to ${host.name} is left")
                val stranger = SshjConnector().connect(middle, credentials, keepAliveSec = 0)
                stranger.use { assertEquals(SshFailure.Why.OTHER_KEY, runCatching { it.reach(host.copy(hostKeys = middle.hostKeys), host.addresses.first()) }.exceptionOrNull().let { e -> (e as? SshFailure)?.why }) }
            } catch (e: Throwable) {
                failures += "${host.name}: ${e::class.simpleName}: ${e.message}"
            }
            assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        }
    }

    private suspend fun running(c: SshConnection, tag: String): Int {
        val pattern = "[" + tag.first() + "]" + tag.drop(1)
        return c.exec("pgrep -fc '$pattern'; true").trim().toIntOrNull() ?: 0
    }

    @Test
    fun `every host - a file goes up and comes back byte for byte, an oversized one is refused (D14)`() = runBlocking<Unit> {
        if (!live) return@runBlocking
        val bytes = ByteArray(300_000) { (it * 31 % 251).toByte() } + "한글 이름 파일".encodeToByteArray()
        for (host in hosts) {
            SshjConnector().connect(host, credentials, keepAliveSec = 60).use { c ->
                val path = c.upload("sct-files/sct-live-test/사진 1.bin", bytes.inputStream())
                assertTrue(path.startsWith("/") && path.endsWith("/sct-files/sct-live-test/사진 1.bin"), path)
                val back = java.io.ByteArrayOutputStream()
                assertEquals(bytes.size.toLong(), c.download(path, back, maxBytes = 100L * 1024 * 1024))
                assertTrue(bytes.contentEquals(back.toByteArray()), "${host.name}: bytes differ")
                assertTrue(runCatching { c.download(path, java.io.ByteArrayOutputStream(), maxBytes = 1000) }.exceptionOrNull() is TooLarge)
                // D113: size and pieces, twice over the kept channel, and a piece past the end comes back short
                assertEquals(bytes.size.toLong(), c.size(path))
                assertTrue(bytes.copyOfRange(1000, 6000).contentEquals(c.readRange(path, 1000, 5000)))
                assertTrue(bytes.copyOfRange(200_000, 200_100).contentEquals(c.readRange(path, 200_000, 100)))
                assertEquals(10, c.readRange(path, bytes.size - 10L, 4096).size)
                c.exec("rm -r \"\$HOME/sct-files/sct-live-test\"; rmdir \"\$HOME/sct-files\" 2>/dev/null; true")
            }
        }
    }
}

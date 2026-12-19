package com.yorahm.core.transcript

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * A fake home for transcript.py: ~/.claude/projects/<dir>/<session>.jsonl, ~/.claude/sessions/<pid>.json, and a fake
 * hc. Commands run exactly as the app sends them (TranscriptCommands), through bash, with HOME pointed here.
 */
class FakeHome {
    val dir: File = Files.createTempDirectory("sct-transcript").toFile()

    fun transcript(sessionId: String, text: String): File =
        File(dir, ".claude/projects/-home-user-demo/$sessionId.jsonl").apply { parentFile.mkdirs(); writeText(text) }

    /** A session file for a live process; [procStart] defaults to that process's real start time. */
    fun session(pid: Long, sessionId: String, procStart: String = startTime(pid), cwd: String = "/home/user/demo") =
        File(dir, ".claude/sessions/$pid.json").apply {
            parentFile.mkdirs()
            writeText("""{"pid":$pid,"sessionId":"$sessionId","cwd":"$cwd","procStart":"$procStart"}""")
        }

    /** A file under the fake home, [rel] like `.claude/settings.json`. */
    fun file(rel: String, text: String): File = File(dir, rel).apply { parentFile.mkdirs(); writeText(text) }

    fun hc(getJson: String) = File(dir, ".local/bin/hc").apply {
        parentFile.mkdirs()
        writeText("#!/bin/sh\ncat <<'EOF'\n$getJson\nEOF\n")
        setExecutable(true)
    }

    /**
     * A fake hc that logs every call's argv (one JSON array per line, [hcCalls]) and answers `hc <sub>` with
     * [replies]`[sub]` (default `{}`), exiting with [codes]`[sub]` (default 0). [later]`[sub]` = the replies to its
     * second, third… call, the last one repeated (a screen that changes after a key).
     */
    fun recordingHc(replies: Map<String, String> = emptyMap(), codes: Map<String, Int> = emptyMap(), later: Map<String, List<String>> = emptyMap()) {
        val bin = File(dir, ".local/bin").apply { mkdirs() }
        replies.forEach { (sub, reply) -> File(bin, "reply-$sub.json").writeText(reply) }
        later.forEach { (sub, list) -> list.forEachIndexed { i, reply -> File(bin, "reply-$sub.${i + 2}.json").writeText(reply) } }
        codes.forEach { (sub, code) -> File(bin, "rc-$sub").writeText(code.toString()) }
        File(bin, "hc").apply {
            writeText(
                """
                #!/usr/bin/env python3
                import json, os, sys
                d = os.path.dirname(os.path.abspath(__file__))
                with open(os.path.join(d, "hc.log"), "a") as f:
                    f.write(json.dumps(sys.argv[1:], ensure_ascii=False, separators=(",", ":")) + "\n")
                sub = sys.argv[1]
                if sub == "attach":  # a person's terminal: what was typed into it, raw, until ctrl+\ detaches
                    import tty
                    try:
                        tty.setraw(0)
                    except Exception:
                        pass
                    got = b""
                    while b"\x1c" not in got:
                        chunk = os.read(0, 4096)
                        if not chunk:
                            break
                        got += chunk
                    with open(os.path.join(d, "attach.log"), "ab") as f:
                        f.write(got)
                    sys.exit(0)
                n = sum(1 for l in open(os.path.join(d, "hc.log")) if json.loads(l)[0] == sub)
                later = sorted(int(f.split(".")[1]) for f in os.listdir(d) if f.startswith("reply-" + sub + ".") and f.count(".") == 2)
                p = os.path.join(d, "reply-%s.%d.json" % (sub, min(n, later[-1]))) if later and n >= 2 else os.path.join(d, "reply-" + sub + ".json")
                print(open(p).read() if os.path.exists(p) else "{}")
                rc = os.path.join(d, "rc-" + sub)
                sys.exit(int(open(rc).read()) if os.path.exists(rc) else 0)
                """.trimIndent() + "\n",
            )
            setExecutable(true)
        }
    }

    /** What was typed into an attached terminal (D233), raw. */
    val attached: String get() = File(dir, ".local/bin/attach.log").takeIf { it.exists() }?.readText().orEmpty()

    val hcCalls: List<String> get() = File(dir, ".local/bin/hc.log").takeIf { it.exists() }?.readLines().orEmpty()

    /** Runs a command to the end; its stdout lines. */
    fun run(command: String): List<String> {
        val p = start(command)
        val out = p.inputStream.bufferedReader().readLines()
        check(p.waitFor(30, TimeUnit.SECONDS)) { "timed out" }
        return out
    }

    /** setsid: the stream wrapper ends with `kill 0`, which must not reach the test JVM's process group. */
    fun start(command: String): Process =
        ProcessBuilder("setsid", "bash", "-c", command).also { it.environment()["HOME"] = dir.path }.redirectError(ProcessBuilder.Redirect.INHERIT).start()

    companion object {
        val available: Boolean by lazy {
            runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false) && File("/proc/self/stat").exists()
        }

        fun startTime(pid: Long): String = File("/proc/$pid/stat").readText().substringAfterLast(')').trim().split(" ")[19]
    }
}

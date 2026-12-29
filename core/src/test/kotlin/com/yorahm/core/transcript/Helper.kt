package com.yorahm.core.transcript

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/**
 * A fake home for transcript.py: ~/.claude/projects/<dir>/<session>.jsonl, ~/.claude/sessions/<pid>.json, and a fake
 * hc. Commands run exactly as the app sends them (TranscriptCommands), through bash, with HOME pointed here.
 */
class FakeHome {
    val dir: File = Files.createTempDirectory(homes, "home").toFile()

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

    /** An executable of this machine. A helper finds it before the real one of that name, which no test may start ([start]). */
    fun program(name: String, text: String): File = file(".local/bin/$name", text).apply { setExecutable(true) }

    /** An hc that says [getJson] to every call, and exits with [code]. */
    fun hc(getJson: String, code: Int = 0): File = program("hc", "#!/bin/sh\ncat <<'EOF'\n$getJson\nEOF\nexit $code\n")

    /**
     * A fake hc that logs every call's argv (one JSON array per line, [hcCalls]) and answers `hc <sub>` with
     * [replies]`[sub]` (default `{}`, for `read` and `get` an empty terminal, but none by a name), exiting with [codes]`[sub]` (default
     * 0). [later]`[sub]` = the replies to its second, third… call, the last one repeated (a screen that changes after a key).
     * [slow]`[sub]` = the seconds its first, second… call takes: hc holds keys and words back while someone types at the terminal.
     * Without a reply given, `send --if` finds its condition not met, as hc then does. `connect` is logged with what was asked of hc's
     * API; its list of all sessions has a reply of its own, `list`.
     */
    fun recordingHc(
        replies: Map<String, String> = emptyMap(), codes: Map<String, Int> = emptyMap(), later: Map<String, List<String>> = emptyMap(),
        slow: Map<String, List<Double>> = emptyMap(),
        afterKeys: Map<String, List<String>> = emptyMap(), late: Int = 0, meanwhile: Map<String, String> = emptyMap(), afterPastes: List<String> = emptyList(),
    ) {
        val bin = File(dir, ".local/bin").apply { mkdirs() }
        replies.forEach { (sub, reply) -> File(bin, "reply-$sub.json").writeText(reply) }
        later.forEach { (sub, list) -> list.forEachIndexed { i, reply -> File(bin, "reply-$sub.${i + 2}.json").writeText(reply) } }
        afterKeys.forEach { (sub, list) ->
            list.forEachIndexed { i, reply -> File(bin, "after-key-$sub.${i + 1}.json").writeText(reply) }
        }
        afterPastes.forEachIndexed { i, reply -> File(bin, "after-paste-read.${i + 1}.json").writeText(reply) }
        File(bin, "late").writeText("$late")
        meanwhile.forEach { (sub, reply) -> File(bin, "meanwhile-$sub.json").writeText(reply) }
        codes.forEach { (sub, code) -> File(bin, "rc-$sub").writeText(code.toString()) }
        slow.forEach { (sub, seconds) -> File(bin, "slow-$sub").writeText(seconds.joinToString(" ")) }
        File(bin, "hc").apply {
            writeText(
                """
                #!/usr/bin/env python3
                import json, os, sys
                d = os.path.dirname(os.path.abspath(__file__))
                sub = sys.argv[1]
                asked = []
                if sub == "connect":  # one request to hc's API on stdin, or a framed window (paste)
                    first = sys.stdin.buffer.readline()
                    request = json.loads(first.decode("utf-8"))
                    if request.get("method") == "hello" and (request.get("params") or {}).get("framed"):
                        import struct
                        def take(n):
                            buf = b""
                            while len(buf) < n:
                                more = sys.stdin.buffer.read(n - len(buf))
                                if not more:
                                    break
                                buf += more
                            return buf
                        def put(ch, kind, payload=b""):
                            sys.stdout.buffer.write(struct.pack("<IBI", ch, kind, len(payload)) + payload)
                            sys.stdout.buffer.flush()
                        sys.stdout.buffer.write(b'{"jsonrpc":"2.0","id":1,"result":{"framed":true}}\n')
                        sys.stdout.buffer.flush()
                        _, _, sz = struct.unpack("<IBI", take(9))
                        attach = json.loads(take(sz).decode("utf-8"))
                        term = attach["params"]["terminal"]
                        if attach["params"].get("observe"):
                            with open(os.path.join(d, "hc.log"), "a") as f:
                                f.write(json.dumps(["read", term, "--json"], ensure_ascii=False, separators=(",", ":")) + "\n")
                            entries = [json.loads(l) for l in open(os.path.join(d, "hc.log"))]
                            n = sum(1 for e in entries if e[0] == "read")
                            slow_r = os.path.join(d, "slow-read")
                            if os.path.exists(slow_r):
                                import time
                                time.sleep(float((open(slow_r).read().split()[n - 1:] + ["0"])[0]))
                            rc_r = os.path.join(d, "rc-read")
                            if os.path.exists(rc_r) and int(open(rc_r).read()) != 0 and os.path.exists(os.path.join(d, "reply-read.json")):
                                put(0, 0, open(os.path.join(d, "reply-read.json"), "rb").read())
                                sys.exit(0)
                            later_r = sorted(int(f.split(".")[1]) for f in os.listdir(d) if f.startswith("reply-read.") and f.count(".") == 2)
                            pr = os.path.join(d, "reply-read.%d.json" % min(n, later_r[-1])) if later_r and n >= 2 else os.path.join(d, "reply-read.json")
                            key_count = sum(1 for e in entries if e[0] == "keys")
                            for count in range(key_count, 0, -1):
                                redrawn = os.path.join(d, "after-key-read.%d.json" % count)
                                if os.path.exists(redrawn):
                                    pr = redrawn
                                    break
                            pasted_r = [(idx, e[2]) for idx, e in enumerate(entries) if e[0] == "paste" and len(e) > 2]
                            last_key = max((idx for idx, e in enumerate(entries) if e[0] == "keys"), default=-1)
                            if pasted_r and pasted_r[-1][0] > last_key:
                                rendered = os.path.join(d, "after-paste-read.%d.json" % len(pasted_r))
                                if os.path.exists(rendered):
                                    pr = rendered
                            said_r = open(pr).read() if os.path.exists(pr) else '{"text":""}'
                            if '"error"' in said_r and not said_r.startswith('{"text"'):
                                put(0, 0, said_r.encode("utf-8"))
                                sys.exit(0)
                            body_r = json.loads(said_r).get("text", "") if said_r.startswith('{"text"') else ""
                            if pasted_r and pasted_r[-1][0] > last_key and "after-key" not in pr and "after-paste" not in pr and not (later_r and n >= 2):
                                # Insert pasted text into Claude/Codex/AGY prompt line if present, else append.
                                lines_r = body_r.split("\n")
                                placed = False
                                for idx in range(len(lines_r) - 1, -1, -1):
                                    line = lines_r[idx]
                                    seg_start = line.rfind("│") + 1 if "│" in line and not line.lstrip().startswith(("❯", "›", "»", ">")) else 0
                                    s = line[seg_start:].lstrip()
                                    if s.startswith(("❯", "›", "»", ">")):
                                        mark = s[0]
                                        at = line.index(mark, seg_start)
                                        bar = line.find("│", at)
                                        prefix = line[:at + 1] + " " + pasted_r[-1][1]
                                        lines_r[idx] = prefix.ljust(bar) + line[bar:] if bar != -1 else prefix
                                        placed = True
                                        break
                                body_r = "\n".join(lines_r) if placed else body_r + pasted_r[-1][1]
                            put(0, 0, b'{"jsonrpc":"2.0","id":1,"result":{"channel":1,"automatic_input":true}}')
                            put(1, 0, b"\x1b[H" + body_r.replace("\n", "\r\n").encode("utf-8") + b"\x1b[?9001l")
                            sys.exit(0)
                        rc_paste = os.path.join(d, "rc-paste")
                        rp = os.path.join(d, "reply-paste.json")
                        if os.path.exists(rc_paste) and int(open(rc_paste).read()) != 0 and os.path.exists(rp):
                            # Written down first: whoever has the answer is done with this program, and ends it.
                            with open(os.path.join(d, "hc.log"), "a") as f:
                                f.write(json.dumps(["paste", term], ensure_ascii=False, separators=(",", ":")) + "\n")
                            put(0, 0, open(rp, "rb").read())
                            sys.exit(0)
                        put(0, 0, b'{"jsonrpc":"2.0","id":1,"result":{"channel":1,"automatic_input":true}}')
                        put(1, 0, b"\x1b[H\x1b[?2004h\x1b[?9001l")
                        pasted = b""
                        while True:
                            hdr = take(9)
                            if len(hdr) < 9:
                                break
                            ch, kind, sz = struct.unpack("<IBI", hdr)
                            body = take(sz)
                            if kind in (0, 6):
                                pasted += body
                            elif kind == 2:
                                raw = pasted.decode("utf-8", "replace")
                                if raw.startswith("\x1b[200~") and raw.endswith("\x1b[201~"):
                                    raw = raw[6:-6]
                                with open(os.path.join(d, "hc.log"), "a") as f:
                                    f.write(json.dumps(["paste", term, raw], ensure_ascii=False, separators=(",", ":")) + "\n")
                                put(1, 2)
                                break
                        sys.exit(0)
                    if request["method"] == "terminal.list":
                        sub, asked = "list", ["terminal.list"]
                    else:
                        asked = [request["method"], request["params"]["terminal"]] + request["params"]["keys"]
                with open(os.path.join(d, "hc.log"), "a") as f:
                    f.write(json.dumps(sys.argv[1:] + asked, ensure_ascii=False, separators=(",", ":")) + "\n")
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
                n = sum(1 for l in open(os.path.join(d, "hc.log")) if json.loads(l)[0] == sys.argv[1])
                slow = os.path.join(d, "slow-" + sub)
                if os.path.exists(slow):
                    import time
                    time.sleep(float((open(slow).read().split()[n - 1:] + ["0"])[0]))
                if sub == "send" and "--if" in sys.argv and not os.path.exists(os.path.join(d, "reply-send.json")):
                    print('{"error":{"kind":"status_mismatch"}}')
                    sys.exit(1)
                later = sorted(int(f.split(".")[1]) for f in os.listdir(d) if f.startswith("reply-" + sub + ".") and f.count(".") == 2)
                p = os.path.join(d, "reply-%s.%d.json" % (sub, min(n, later[-1]))) if later and n >= 2 else os.path.join(d, "reply-" + sub + ".json")
                calls = [json.loads(l)[0] for l in open(os.path.join(d, "hc.log"))]
                arrived = os.environ.get("HC_GIVEN", "") + ".arrived"
                key_count = calls.count("keys") + (len(open(arrived).readlines()) if os.path.exists(arrived) else 0)
                # What the last key brings can come late: until then there stands what stood there before.
                if "keys" in calls and calls[::-1][:calls[::-1].index("keys")].count(sub) <= int(open(os.path.join(d, "late")).read()):
                    key_count -= 1
                    if os.path.exists(os.path.join(d, "meanwhile-%s.json" % sub)):
                        p = os.path.join(d, "meanwhile-%s.json" % sub)
                        key_count = 0
                for count in range(key_count, 0, -1):
                    redrawn = os.path.join(d, "after-key-%s.%d.json" % (sub, count))
                    if os.path.exists(redrawn):
                        p = redrawn
                        break
                if sub == "get" and not os.path.exists(p) and not sys.argv[2][1:2].isdigit():
                    print('{"error":{"kind":"not_found"}}')
                    sys.exit(3)
                said = open(p).read() if os.path.exists(p) else {"read": '{"text":""}', "get": '{"address":"t5","state":"live"}'}.get(sub, "{}")
                if sub == "get" and "paste" in calls and "after-key" not in p and "keys" in calls[calls.index("paste"):]:
                    # An agent that gets a message and its Enter goes to work.
                    said = said.replace('"state":"idle"', '"state":"working"').replace('"state":"done"', '"state":"working"').replace('"state":"error"', '"state":"working"')
                if sub == "read" and "after-key" not in p and said.startswith('{"text"'):
                    entries = [json.loads(l) for l in open(os.path.join(d, "hc.log"))]
                    pasted = [e[2] for e in entries if e[0] == "paste" and len(e) > 2]
                    if pasted and not key_count:
                        said = json.dumps({"text": json.loads(said)["text"] + pasted[-1]})
                    elif key_count:
                        # A terminal is drawn anew for every key, though it may say the same again.
                        said = json.dumps({"text": json.loads(said)["text"] + "\n" * key_count})
                print(said)
                rc = os.path.join(d, "rc-" + sub)
                sys.exit(int(open(rc).read()) if os.path.exists(rc) else 0)
                """.trimIndent() + "\n",
            )
            setExecutable(true)
        }
    }

    /**
     * [block] with the pid of a process that holds [files] open, as an agent holds the records of its talks. [env] = what it was
     * started with, on top of this machine's own. It is python3: a helper that starts the same program once more, to ask it for its
     * quota, runs the file in its home that is named like the first word it gives it (`app-server`, `usage`).
     */
    fun <T> holding(files: List<File>, env: Map<String, String> = emptyMap(), block: (pid: Long) -> T): T {
        val opens = "for f in \"\$@\"; do exec {held}<\"\$f\"; done; exec python3 -c 'import time; print(\"open\", flush=True); time.sleep(60)'"
        val p = ProcessBuilder(listOf("bash", "-c", opens, "agent") + files.map { it.path }).also { it.environment().at(this) += env }.start()
        try {
            check(p.inputStream.bufferedReader().readLine() == "open")
            return block(p.pid())
        } finally {
            p.destroy()
        }
    }

    /** [block] with the pid of a shell that waits for a command at a terminal of its own: whatever was reported there before, its agent has ended. */
    fun <T> shell(block: (pid: Long) -> T): T {
        val waits = "import os, pty, sys, time\npid, terminal = pty.fork()\npid or os.execvp('bash', ['bash', '--norc'])\nos.read(terminal, 1)\nprint(pid, flush=True)\nsys.stdin.read()\nos.kill(pid, 9)"
        val p = ProcessBuilder("python3", "-c", waits).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            return block(p.inputStream.bufferedReader().readLine().toLong())
        } finally {
            p.outputStream.close()
            p.waitFor()
        }
    }

    /**
     * [block] with the pid of the first process of a terminal in which a Codex runs that hides what it has open, as it does with
     * a secret from its terminal: it holds a lock on each of its talks in [home]. [launcher]: a program named node has started it,
     * as npm's does. What it has started got its variables, a part of them, or names another home, and one is itself once more,
     * as it is for some of its work. [begun] = a talk without a record yet. [around] = the home that its variables name: where that is
     * another one than its own, no program near it knows of its own.
     */
    fun <T> hiding(files: List<File>, home: File = File(dir, ".codex"), launcher: Boolean = false, begun: Boolean = false, around: File = home, block: (pid: Long) -> T): T {
        val hides = """
            import ctypes, fcntl, os, re, subprocess, sys, time
            home, other, launcher, begun, files = sys.argv[1], sys.argv[2], sys.argv[3] == "true", sys.argv[4] == "true", sys.argv[6:]
            name = lambda n: ctypes.CDLL(None).prctl(15, n, 0, 0, 0)  # PR_SET_NAME
            child, terminal = os.forkpty()
            if child:
                said = b""
                while b"open" not in said:
                    said += os.read(terminal, 99)
                codex = re.search(rb"codex (\d+) open", said)[1].decode()
                print(child if not os.access("/proc/%s/fd" % codex, os.R_OK) else "it shows what it has open", flush=True)
                sys.stdin.read()  # until the test is done
                for p in {int(codex), child}:
                    os.kill(p, 15)
                sys.exit()
            if launcher:
                name(b"node")
                if os.fork():
                    os.wait()
                    sys.exit()
            path = {"PATH": os.environ["PATH"]}
            elsewhere = dict(path, CODEX_HOME=other)
            kids = [subprocess.Popen(["sleep", "60"], stdout=subprocess.DEVNULL, env=env) for env in (None, elsewhere)]
            again = "import ctypes, time; ctypes.CDLL(None).prctl(15, b'codex', 0, 0, 0); print(flush=True); time.sleep(60)"
            kids.append(subprocess.Popen([sys.executable, "-c", again], stdout=subprocess.PIPE, env=path if os.environ["CODEX_HOME"] == home else elsewhere))
            kids[-1].stdout.readline()
            name(b"codex")
            ctypes.CDLL(None).prctl(4, 0, 0, 0, 0)  # PR_SET_DUMPABLE
            held, talks = [open(p) for p in files], [re.search(r"[0-9a-f]{8}-[-0-9a-f]{27}(?=\.jsonl)", p)[0] for p in files]
            for folder in (home, other):
                os.makedirs(folder + "/thread-writer-locks", exist_ok=True)
                for talk in talks + ["01a2a168-0000-7000-8000-000000000000"]:  # left behind by a Codex that has gone
                    open("%s/thread-writer-locks/%s.lock" % (folder, talk), "w").close()
            for talk in talks + ["01a2a168-1111-7000-8000-000000000000"] * begun:
                held.append(open("%s/thread-writer-locks/%s.lock" % (home, talk), "w"))
                fcntl.flock(held[-1], fcntl.LOCK_EX)
            print("codex", os.getpid(), "open", flush=True)
            try:
                time.sleep(60)
            finally:
                [kid.kill() for kid in kids]
        """.trimIndent()
        val p = ProcessBuilder(listOf("python3", file("hides.py", hides).path, home.path, File(dir, "another-home").path, "$launcher", "$begun", "--no-daemon") + files.map { it.path })
            .also { it.environment()["HOME"] = dir.path; it.environment()["CODEX_HOME"] = around.path }.redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            return block(p.inputStream.bufferedReader().readLine().toLong())
        } finally {
            p.descendants().forEach { it.destroy() }
            p.destroy()
        }
    }

    /** The home that some of what a Codex has started names ([hiding]) has no locks of its own, but a link to those of the usual one. */
    fun shareLocks() {
        val locks = File(dir, ".codex/thread-writer-locks").apply { mkdirs() }
        Files.createSymbolicLink(File(dir, "another-home").apply { mkdirs() }.toPath().resolve(locks.name), locks.toPath())
    }

    /** What was typed into an attached terminal (D233), raw. */
    val attached: String get() = File(dir, ".local/bin/attach.log").takeIf { it.exists() }?.readText().orEmpty()

    val hcCalls: List<String> get() = File(dir, ".local/bin/hc.log").takeIf { it.exists() }?.readLines().orEmpty()

    /**
     * Runs a command to the end; its stdout lines. One that has not come to an end after [seconds] fails, and is ended with all that it
     * has started: a helper that hangs had blocked the whole test run.
     */
    fun run(command: String, seconds: Long = 60): List<String> {
        val p = start(command)
        val reading = FutureTask { p.inputStream.bufferedReader().readLines() }
        thread(isDaemon = true, block = reading::run)
        try {
            return reading.get(seconds, TimeUnit.SECONDS).also { if (!p.waitFor(seconds, TimeUnit.SECONDS)) throw TimeoutException() }
        } catch (_: TimeoutException) {
            throw AssertionError("still running after $seconds s: … ${command.takeLast(200)}")
        } finally {
            if (!reading.isDone || p.isAlive) ProcessBuilder("bash", "-c", "kill -9 -- -${p.pid()}").start().waitFor() // all of it: it is a session of its own ([start])
        }
    }

    /**
     * [command] where hc takes longer than the helper waits: a call with a time limit runs into it, without the wait - the helper's
     * clock is put forward instead - and one without a limit gets its answer in the end. [call] = the slow one, 「all」 or 「none」; 「read 2」 =
     * from the second one on. The second value is how long the helper gave every call, in order: 「read 30」, 「get None」.
     */
    fun slow(command: String, call: String = "all"): Pair<List<String>, List<String>> {
        // Every way in which Python waits for a program that long goes through this one method.
        file("slow/sitecustomize.py", """
            import os, subprocess, time
            wait, clocks, late, came = subprocess.Popen.communicate, (time.time, time.monotonic), [0], []
            slow, _, first = os.environ["HC_SLOW"].partition(" ")

            def communicate(self, input=None, timeout=None):
                call = self.args[1] if os.path.basename(str(self.args[0])) == "hc" else None
                if call:
                    came.append(call)
                    with open(os.environ["HC_GIVEN"], "a") as f:
                        f.write("%s %s\n" % (call, timeout))
                if call and timeout is not None and slow in ("all", call) and came.count(call) >= int(first or 1):
                    late[0] += timeout
                    if call == "keys":  # they may arrive all the same: the terminal then shows what they bring
                        open(os.environ["HC_GIVEN"] + ".arrived", "a").write("keys\n")
                    raise subprocess.TimeoutExpired(self.args, timeout)
                return wait(self, input, timeout)

            subprocess.Popen.communicate = communicate
            time.time, time.monotonic = [lambda clock=clock: clock() + late[0] for clock in clocks]
        """.trimIndent())
        val given = file("slow/given.txt", "")
        val lines = run("PYTHONPATH=$dir/slow\${PYTHONPATH:+:\$PYTHONPATH} HC_GIVEN=$given HC_SLOW='$call' ${letIn(command)}")
        return lines to given.readLines()
    }

    /** The app's Python takes nothing from outside. Where a test has to change something in it, this lets its variables in again. */
    fun letIn(command: String): String = command.replace("python3 -I -c ", "python3 -c ").also { check(it != command) }

    /** setsid: the stream wrapper ends with `kill 0`, which must not reach the test JVM's process group. */
    fun start(command: String): Process =
        ProcessBuilder("setsid", "bash", "-c", command).also { it.environment().at(this) }.redirectError(ProcessBuilder.Redirect.INHERIT).start()

    companion object {
        val available: Boolean by lazy {
            runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false) && File("/proc/self/stat").exists()
        }

        /**
         * All fake homes of a run, gone when it is over: it makes some 2,000 of them, and /tmp is memory on many machines. In two days
         * 440,000 had piled up there, 7 GB and nearly all the files it can hold (2026-12-23).
         */
        private val homes: Path by lazy { Files.createTempDirectory("sct-homes").also { root -> Runtime.getRuntime().addShutdownHook(Thread { clear(root) }) } }

        /** What a link in it leads to stays. */
        private fun clear(root: Path) = Files.walk(root).use { all -> all.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.delete(it) } } }

        /**
         * The variables of a program on that machine: nothing of whoever runs the tests. A commit hook runs with GIT_DIR set, and git
         * then reads the repository that is being committed in place of the folder it was given (2026-12-23).
         */
        private fun MutableMap<String, String>.at(home: FakeHome): MutableMap<String, String> = apply {
            keys.removeIf { it.startsWith("GIT_") || it == "CODEX_HOME" }
            this += mapOf("HOME" to home.dir.path, "PATH" to "${home.dir}/.local/bin:$programs")
        }

        fun startTime(pid: Long): String = File("/proc/$pid/stat").readText().substringAfterLast(')').trim().split(" ")[19]

        /** Where programs are found, but for the folders that have a real agent in them: the helpers start those for models and quota. */
        private val programs: String by lazy {
            val (agents, others) = System.getenv("PATH").split(':').partition { folder -> listOf("codex", "agy").any { File(folder, it).exists() } }
            (if (others.any { File(it, "python3").exists() }) others else others + agents).joinToString(":")
        }
    }
}

/**
 * What a [process] says that goes on, as a follower does. The next line is waited for no longer than this: one that has fallen silent had held up
 * the whole test run.
 */
class Said(process: Process, private val seconds: Long = 20) {
    private val lines = LinkedBlockingQueue<String>()

    init {
        thread(isDaemon = true) {
            runCatching { process.inputStream.bufferedReader().forEachLine(lines::put) }
            lines.put("") // it has ended
        }
    }

    fun next(): String = lines.poll(seconds, TimeUnit.SECONDS) ?: throw AssertionError("it has said nothing for $seconds s")

    /** Whether there is a line that nobody has asked for. */
    val more: Boolean get() = lines.isNotEmpty()
}

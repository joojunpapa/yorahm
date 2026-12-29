"""hc's own ways, which its adapter is as it is for: asked of hc past the adapter, of the real one and of what stands in for it. Where one of
these is not so any more, the adapter has to be looked at again."""
import json
import os
import re
import signal
import subprocess
import threading
import time

from benches import OUT, WORK, Agent, lives, until
from cases import EMPTY, Cases


class Ways(Cases):
    FIELDS = {"address", "argv", "cols", "created_ms", "cwd", "die_with_parent", "exit_code", "finished_ms", "foreground", "identity", "keep", "labels", "name", "notify", "parent", "pid", "reason",
              "reported", "rm", "rows", "screen", "signal", "state", "status", "status_ms", "template", "title", "turn"}

    def way(self, what, good, *there):
        self.say("hc", what, good, *there)

    def asked(self, id):
        return self.bench.ask("get", id)[0]

    def leads(self, id):
        """Who is in front, as it says. Of a new session it does not say so at once."""
        return (self.asked(id).get("foreground") or {}).get("name")

    def case_words(self):
        ask, one = self.bench.ask, self.bench.open("one")
        self.way("its ids are a t and a number, with 30 signs from the second on", re.fullmatch("t[1-9][0-9bcdfghjkmnpqrstvwxyz]*", one), one)
        run = "run --bg --cwd %s --name " % WORK
        for line, word in {"get t999": ("not_found", 3), "get nobody/t1": ("machine_unknown", 4), "keys %s a none" % one: ("invalid_params", 6),
                           run + "one": ("name_taken", 1), run + "One": ("invalid_params", 6), run + "t7": ("invalid_params", 6),
                           "run --bg --name two --cwd /no/such/folder": ("spawn_failed", 1), "rm " + one: ("live", 1),
                           "label %s =x" % one: ("usage", 2), "nonsense": ("usage", 2)}.items():
            said, code = ask(*line.split())
            self.way("its word for a no, and what it exits with: %s, %d" % word, (said["error"]["kind"], code) == word and said["error"]["message"], line, said, code)
        said = ask("kill", one)[0]["state"], ask("kill", one)[0]["state"], ask("keys", one, "a")[0]["error"]["kind"], ask("keys", one, "a")[1]
        self.way("kill of one that has ended is done as any other, a key is refused", said == ("finished", "finished", "finished", 11), said)
        two = self.bench.open("one")
        said = ask("get", "one")[0]["address"], ask("kill", two)[1], ask("get", "one")[0]["address"]
        self.way("a name is that of the session that lives, or of the last one", said == (two, 0, two), said)
        said = ask("get", self.adapter.start("kept", WORK)[0]["address"])[0]
        self.way("a session that the adapter starts gets a new shell when the old one is lost", said["keep"] is True, said)
        self.bench.close(said["address"])
        said = ask("ls")[0], ask("ls", "--all")[0]
        self.way("its list has little of each, and of ended ones only how many", said[0] == {"hidden_finished": 2, "terminals": []} and
                 [sorted(each) for each in said[1]["terminals"]] == [["address", "agent", "cwd", "name", "reason", "signal", "state", "turn"]] * 2, said)
        said = self.adapter.get("one")[0]["address"]
        self.way("asked for by its name it is told with its id", said == two, said)
        for each in (one, two):
            ask("rm", each)

    def case_answers(self):
        """What the adapter makes of each word that hc has for these calls, by its schema and its source (0.1.21 and 0.1.23), and of what is no
        answer at all; and of a session that hc only passes on."""
        one = self.bench.open("one")
        gone, cannot = ("not_found", "machine_unknown", "finished"), ("invalid_params", "config", "usage")

        for word in gone + cannot + ("live", "name_taken", "unavailable", "spawn_failed", "invalid_template", "needs_target", "needs_framed", "unsupported_generation",
                                     "blocked", "status_mismatch", "cancelled", "busy", "denied", "refused", "internal", "unknown_method", "parse_error"):
            wanted = "gone" if word in gone else "cannot" if word in cannot else {"live": "live", "name_taken": "exists"}.get(word, "no answer")
            error = {"kind": word, "message": "why"}
            with self.bench.says(json.dumps({"error": error}), 1):
                ends = {name: self.end(ask, *args) for name, ask, args in (("remove", self.adapter.remove, ("t5",)), ("start", self.adapter.start, ("new", WORK)))}
            with self.bench.says(json.dumps({"error": {"code": -32000, "message": "why", "data": error}})):
                ends["quiet"] = self.end(self.adapter.quiet, "t5")
            self.way("%s is %s" % (word, wanted), set(ends.values()) == {wanted}, ends)
        with self.bench.instead("echo '%s' >&2" % json.dumps({"address": one, "state": "live"})):
            how = self.end(self.adapter.get, one)
        self.way("it says that all went well, and speaks only of something else - no answer", how == "no answer", how)
        with self.bench.says(json.dumps({"error": {"message": "why", "data": {"kind": "unavailable"}}}), 0, "connect"):
            how = self.end(self.adapter.quiet, one)
        self.way("it does not say whether anybody types - no answer: nobody was seen", how == "no answer", how)
        with self.bench.away():
            ends = {name: self.end(call, *args) for name, (call, args) in dict(self.calls(one), list=(self.adapter.list, ())).items()}
        self.way("its program is not there just now, as while it is brought up to date - no answer, and no empty list", set(ends.values()) == {"no answer"}, ends)
        with self.bench.says("{}"):
            how = self.end(self.adapter.start, "new", WORK)
        self.way("a start of which it says nothing - no answer", how == "no answer", how)
        with self.bench.instead("printf 'x\\n\\0\\0\\0\\0\\0\\002\\0\\0\\0{}'", "connect"):
            how = self.end(self.adapter.paste, one, "words")
        self.way("a window that is none - no answer", how == "no answer", how)
        usual, self.adapter.END = self.adapter.END, 0.5
        with self.bench.says('{"address": "t5", "state": "live", "pid": null}'):
            how = self.end(self.adapter.kill, "t5")
        self.adapter.END = usual
        self.way("it says that it has ended a session, and that this lives - no answer", how == "no answer", how)
        with self.bench.says("hc 0.1.23"):
            said = self.adapter.here()
        self.way("another version - that one", said == ({"version": "0.1.23", "running": True}, True), said)
        told = {"address": "server/t1f", "state": "live", "pid": self.asked(one)["pid"], "foreground": {"name": "bash", "pid": 1, "argv": ["bash", "start.sh"]},
                "status": {"app": "claude-code", "state": "working"}}
        with self.bench.says(json.dumps({"id": 1, "result": {"terminals": [told]}})):
            said = self.list()
        self.way("a session of another machine is what hc says, a script in front and the agent's word: its programs are not here", said == {"server/t1f": {each: told[each] for each in told if each != "pid"}} and
                 self.sent.agent_of(said["server/t1f"]) == "claude", said)
        good, seen = self.asked(one), {}
        known, left = self.adapter.record(good), {"address": "t9", "name": "its name", "cwd": WORK, "state": "live", "status": {"state": "unknown"}}
        for part in {"records": ["odd"]}, {"status": "odd"}, {"state": "a new word"}:
            odd = dict(good, address="t9", name="its name", **part)
            with self.bench.says(json.dumps({"id": 1, "result": {"terminals": [odd, good]}})):
                seen[str(part)] = [self.list()]
            with self.bench.says(json.dumps(odd)):
                seen[str(part)].append(self.end(self.adapter.get, "t9"))
        self.way("something in one of its records cannot be read - in the list that session has its name and its folder and is unknown, and the others are as they are; for it alone there is no answer",
                 all(each == [{"t9": left, one: known}, "no answer"] for each in seen.values()), seen)
        ends = {}
        for odd in None, "t9", {}, {"address": 9, "state": "live"}:
            with self.bench.says(json.dumps({"id": 1, "result": {"terminals": [odd, good]}})):
                ends[str(odd)] = self.end(self.adapter.list)
        self.way("one of them does not even say of which session it is - no answer: without that one the list would say that it is gone", set(ends.values()) == {"no answer"}, ends)
        with self.bench.says(json.dumps(told)), self.bench.says(json.dumps(dict(told, state="finished")), 0, "kill"):
            began = time.time()
            how = self.end(self.adapter.kill, "server/t1f")
        self.way("it has ended when hc says so: what has the number of its shell here is another program", how == "done" and time.time() - began < 1, how)
        self.bench.close(one)

    def case_limits(self):
        """How long each call is waited for."""
        one, usual = self.bench.open("one"), (self.adapter.LOOK, self.adapter.TYPE, self.adapter.END)
        self.adapter.LOOK, self.adapter.TYPE, self.adapter.END = look, type, end = (5, 20, 30) if self.bench.lab else (0.5, 1.5, 2.5)
        took = {}

        def ask(name, call, *args):
            began = time.time()
            took[name] = self.end(call, *args), time.time() - began
        with self.bench.silent():
            calls = dict({name: (call,) + args for name, (call, args) in self.calls(one).items()}, start=(self.adapter.start, "new", WORK), here=(self.adapter.here,), list=(self.adapter.list,))
            threads = [threading.Thread(target=ask, args=(name,) + call) for name, call in calls.items()]
            for each in threads:
                each.start()
            for each in threads:
                each.join()
        with self.bench.silent("kill"):
            ask("the kill of it", self.adapter.kill, one)
        self.adapter.LOOK, self.adapter.TYPE, self.adapter.END = usual
        waits = dict({name: look for name in took}, keys=type, paste=type, quiet=type + look, start=end, **{"the kill of it": end, "read more": end})
        wrong = {name: each for name, each in took.items() if each[0] != "no answer" or not waits[name] - 0.05 < each[1] < waits[name] + (2 if self.bench.lab else 0.9)}
        self.way("each call has its time: 5 s to look, 20 to type, 30 to start or end, and to bring back what has gone off the screen", not wrong and len(took) == 13, wrong, took)
        self.bench.close(one)

    def case_record(self):
        one = self.bench.open("one")
        told = self.asked(one)
        self.way("a new terminal has 120 rows of 200", (told["rows"], told["cols"]) == (120, 200), told)
        until(lambda: self.leads(one))
        seen = []
        while not any(leads for leads, _ in seen) and len(seen) < 12:  # it looks twice a second, and can do so just then
            self.bench.person(one, "sleep 0.3 | tail -f /dev/null\r")
            until(lambda: self.front(one) == "tail")
            seen.append((self.leads(one), self.get(one)))
            self.bench.person(one, "\x03")
            until(lambda: self.leads(one) in self.sent.SHELLS and self.front(one) in self.sent.SHELLS)
        self.way("it hears late of it when somebody has ended - of who is in front not its word counts", seen[-1][0] and all(told["foreground"]["name"] == "tail" for _, told in seen), seen)
        self.bench.ask("kill", one)
        told = self.asked(one)
        self.way("nobody is in front of one that has ended", "foreground" not in told and told["state"] == "finished", told)
        self.bench.ask("rm", one)
        a = Agent(self.bench, script=Agent.SCRIPT)
        until(lambda: self.leads(a.id))
        told = self.asked(a.id)
        self.way("who is in front is who leads there: a script, not the agent that it has started", told["foreground"]["name"] in self.sent.SHELLS and told["status"]["state"] == "idle", told)
        self.way("its record: these fields, and null or empty where there is none", set(told) == self.FIELDS and [told[each] for each in ("parent", "exit_code", "finished_ms", "reason", "signal", "title", "labels")] == [None] * 5 + ["", {}],
                 set(told) ^ self.FIELDS, told)
        os.kill(a.pid, signal.SIGKILL)
        until(lambda: self.get(a.id)["status"] is None)
        time.sleep(0.7)  # it looks twice a second
        self.way("an agent is killed under its script - what it said last stays", self.asked(a.id)["status"] == told["status"], self.asked(a.id))
        a.close()
        a = Agent(self.bench)
        seen = [(0, self.asked(a.id)["status_ms"])]
        for state in ("working", "blocked", "working", "done", "done", "idle"):
            time.sleep(0.02)
            word = "%s %d" % (state, len(seen))
            a.do("say", state=state, msg=word)
            until(lambda: self.asked(a.id)["status"].get("msg") == word)
            seen.append((self.asked(a.id)["turn"], self.asked(a.id)["status_ms"]))
        self.way("its turn goes up each time that an agent leaves off working", [turn for turn, _ in seen] == [0, 0, 1, 1, 2, 2, 2], seen)
        self.way("its time is that of the state, not of the word", [b > a for (_, a), (_, b) in zip(seen, seen[1:])] == [True, True, True, True, False, True], seen)
        a.do("say", state="thinking")
        time.sleep(0.05)
        self.way("a state that is none of its five changes nothing", self.asked(a.id)["status"]["state"] == "idle", self.asked(a.id))
        a.do("say", state="clear")
        until(lambda: self.asked(a.id)["status"] is None)
        stands = lambda: [self.asked(a.id)[each] for each in ("status", "turn", "status_ms")]
        before = stands()
        a.do("say", state="working", id="task/1")
        a.do("say", state="blocked", id="task/1")
        until(lambda: "blocked" in str(self.asked(a.id).get("records")))
        self.way("neither its turn nor its time is ever that of a piece of its work", stands() == before and before[2] > seen[-1][1], self.asked(a.id), before)
        said, code = self.bench.ask("send", a.id, "words")
        self.way("where only such a piece asks something hc refuses no words: whoever types has to look himself", code == 0 and a.got("message") == ["words"], said, a.got("message"))
        a.do("exit")
        self.way("the shell is back - the agent's word is gone, half a second later", until(lambda: self.leads(a.id) in self.sent.SHELLS and self.asked(a.id)["status"] is None, 2), self.asked(a.id))
        a.close()
        a = Agent(self.bench, shuts=0.8, trust=True)
        until(lambda: self.asked(a.id).get("records"))
        told = self.asked(a.id)
        self.way("a piece of its work asks before its own first word - there is neither a state then nor a time", (told["status"], told["status_ms"]) == (None, None), told)
        a.do("key", name="1")
        a.do("say", state="working", id="task/1")
        until(lambda: self.asked(a.id)["status"] and self.asked(a.id).get("records"))
        pid = a.pid
        said = self.bench.ask("kill", a.id)[0]["state"], lives(pid)
        self.way("a session has ended with its shell - the agent may still be at it", said == ("finished", True), said)
        told = self.asked(a.id)
        self.way("and nothing of what that has said is there any more", told["status"] is None and "records" not in told, told)
        until(lambda: not lives(pid))
        self.bench.ask("rm", a.id)

    def case_typing(self):
        a, hold = Agent(self.bench), self.bench.hold
        time.sleep(hold)
        self.bench.person(a.id, "x")
        self.bench.ask("keys", a.id, "k")
        until(lambda: len(a.log("key")) == 2)
        x, k = a.log("key")
        self.way("a key waits until nobody has typed for %.1f s" % hold, k["key"] == "k" and hold - 0.05 < k["at"] - x["at"] < hold + 2, k["at"] - x["at"])
        self.bench.person(a.id, "y")
        try:
            subprocess.run([self.bench.PROGRAM, "keys", a.id, "l"], stdout=subprocess.PIPE, timeout=hold / 2)
        except subprocess.TimeoutExpired:
            pass
        self.way("one that nobody waits for any more is pressed all the same", len(a.log("key")) == 3 and until(lambda: a.log("key")[-1]["key"] == "l"), a.log("key"))
        n, many = len(a.log("key")), ["down"] * 20  # by now nobody has typed for long enough
        hers = threading.Thread(target=lambda: until(lambda: len(a.log("key")) > n + 2) and self.bench.person(a.id, "m"))
        hers.start()
        self.bench.ask("keys", a.id, *many)
        hers.join()
        self.way("what a person types while hc presses its keys comes behind them", until(lambda: a.got("key")[n:] == many + ["m"]), a.got("key")[n:])
        self.bench.person(a.id, "\x15a draft")
        cleared, clears = [], threading.Timer(hold + 0.5, lambda: cleared.append(time.time()) or self.bench.person(a.id, "\x15"))
        clears.start()
        said, _ = self.bench.ask("send", a.id, "words of another agent")
        came = a.log("message")
        self.way("words wait for a draft, and go in once it is cleared", said.get("started") is True and [each["message"] for each in came] == ["words of another agent"] and came[0]["at"] > cleared[0], said, came, cleared)
        until(lambda: self.state(a.id) == "done")
        a.do("ask", title="Which color?", rows=["Red", "Blue"])
        said = [(each[0]["error"]["kind"], each[1]) for each in (self.bench.ask("send", a.id, "words"), self.bench.ask("send", "--if", "idle", a.id, "words"))]
        self.way("they are refused while the agent asks something", said == [("blocked", 9)] * 2 and not a.log("answer"), said)
        self.bench.ask("keys", a.id, "esc")
        until(lambda: self.state(a.id) == "idle")
        said, code = self.bench.ask("send", "--if", "working", a.id, "words")
        self.way("and in another state than was asked for", (said["error"]["kind"], code) == ("status_mismatch", 10) and len(a.log("message")) == 1, said)
        a.close()

    def case_windows(self):
        a, adapter = Agent(self.bench), self.adapter
        a.do("suggest", words="run it")
        until(lambda: EMPTY + "run it" in self.rows(a.id))
        with adapter.Window(adapter, 5) as window:
            opened = json.loads(window.ask(a.id, observe=True).decode("utf-8"))["result"]
            painted = window.paint(opened)
            window.send(window.ANSWER, b"abc")
            window.send(window.CLOSE)
            window.frame(window.CLOSE)
        self.way("a window: the record of the session, and that it takes what nobody has typed", opened["automatic_input"] is True and set(opened["terminal"]) >= self.FIELDS - {"foreground"}, opened)
        rows = painted.rpartition("\x1b[H")[2]
        self.way("its paint: row for row, each look by itself behind the one that ends all others", EMPTY + "\x1b[0m\x1b[7mr\x1b[0m\x1b[2m\x1b[38;5;245mun it\x1b[0m\r\n" in rows, rows[-600:])
        self.way("then where the cursor stands", re.search("shortcuts(\x1b\\[0m)?\x1b\\[[0-9]+;[0-9]+H\x1b\\[0m", rows), rows[-600:])
        self.way("and before all that which modes are on", painted.rpartition("\x1b[?2004")[2][:1] == "h" and "\x1b[?1l" in painted, painted[:300])
        self.way("who only watches types nothing", a.got("key") == [], a.got("key"))
        size = [(each["rows"], each["cols"]) for each in [self.asked(a.id)]]
        with adapter.Window(adapter, 5) as window:
            window.paint(json.loads(window.ask(a.id, observe=True, rows=30, cols=90, resumed=False).decode("utf-8"))["result"])
            size += [(each["rows"], each["cols"]) for each in [self.asked(a.id)]]
        self.way("nor does the terminal get the size of its window", size[0] == size[1], size)
        asked, send = [], adapter.Window.send
        adapter.Window.send = lambda window, kind, payload=b"": (asked.append(payload), send(window, kind, payload))[1]
        adapter.read(a.id), adapter.paste(a.id, "x")
        adapter.Window.send = send
        until(lambda: EMPTY + "x" in self.rows(a.id))
        asked = [json.loads(each.decode("utf-8"))["params"] for each in asked if b"terminal.attach" in each]
        self.way("ours have no size, and are back again: a person's keeps the terminal's size and colours - and the one for a read only watches",
                 [(each["rows"], each["cols"], each["resumed"], each.get("observe", False)) for each in asked] == [(0, 0, True, True), (0, 0, True, False)], asked)
        looks = self.bench.looks
        self.way("what only looks says the same without all that: of the screen, though that is painted here, and of the sessions", looks.read(a.id) == ({"text": adapter.read(a.id)[0]["text"]}, True) and
                 looks.list() == adapter.list() and looks.get(a.id) == adapter.get(a.id) and looks.here() == adapter.here(), looks.read(a.id), adapter.read(a.id))
        shell = self.bench.open("shell")
        with open(os.path.join(OUT, "more"), "w", encoding="utf-8") as f:
            f.write("\n".join([("e" + "\u0301" * 10) * 200] * 100))
        self.bench.person(shell, "clear; cat %s; echo; echo end\r" % os.path.join(OUT, "more"))
        until(lambda: "end" in self.rows(shell), 20)
        with adapter.Window(adapter, 5) as window:
            window.channel = json.loads(window.ask(shell, observe=True).decode("utf-8"))["result"]["channel"]
            came = []

            def comes(enough, limit):
                window.until = time.monotonic() + limit
                try:
                    while sum(came) < enough:
                        came.append(len(window.frame(window.DATA)[1]))
                except self.sent.NoAnswer:
                    pass
                return sum(came)
            first = comes(256 << 10, 5), comes(1 << 30, 0.3)
            window.send(window.CREDIT, (1 << 20).to_bytes(4, "little"))
            whole = comes(400 << 10, 5)
        self.way("a window gets 256 KB, and the rest once it has said that it has read them", first == (256 << 10,) * 2 and whole >= 400 << 10, first, whole)
        self.bench.person(shell, "clear; printf 'x%.0s' $(seq 250); echo\r")
        until(lambda: "x" * 50 in self.rows(shell))
        self.way("a line that the terminal has broken is whole in what hc reads, and two rows in its paint", "x" * 250 in looks.read(shell)[0]["text"].split("\n") and
                 {"x" * 200, "x" * 50} <= set(self.rows(shell)), looks.read(shell), self.rows(shell))
        self.bench.close(shell)
        self.bench.person(a.id, "x")
        until(lambda: a.log("key"))
        self.bench.ask("keys", a.id, "k")
        until(lambda: len(a.log("key")) == 2)
        x, k = a.log("key")
        self.way("what a person types in one holds up the next key", k["at"] - x["at"] > self.bench.hold - 0.05, k["at"] - x["at"])
        with adapter.Window(adapter, 5) as hers:
            hers.paint(json.loads(hers.ask(a.id, rows=40, cols=100, resumed=False).decode("utf-8"))["result"])
            until(lambda: a.log("resized"))
            adapter.paste(a.id, "x")
            adapter.read(a.id)
            told = self.get(a.id)
            self.way("the terminal has the size of a person's window, and ours beside it does not change that", (told["rows"], told["cols"]) == (40, 100) and len(a.log("resized")) == 1, told, a.log("resized"))
        with adapter.Window(adapter, 5) as window:
            window.paint(json.loads(window.ask(a.id, rows=30, cols=90).decode("utf-8"))["result"])
            told = self.asked(a.id)
        self.way("so it is not that ours are back again that leaves the terminal its size: with one of its own such a window changes it too", (told["rows"], told["cols"]) == (30, 90), told)

        def sleeps():
            """The program that passes on what we write stands still for a moment."""
            ours = [pid for pid in map(int, filter(str.isdigit, os.listdir("/proc"))) if (self.sent.stat_of(pid) or "--")[1] == str(os.getpid())]
            line = next(pid for pid in ours if self.sent.slurp("/proc/%d/cmdline" % pid).endswith(b"connect\0"))
            os.kill(line, signal.SIGSTOP)
            threading.Timer(0.3, os.kill, (line, signal.SIGCONT)).start()
            return True
        adapter.paste(a.id, "late words", still=sleeps)
        self.way("a paste is done once hc has it, and not when it has left us", a.got("paste")[-1:] == ["late words"], a.got("paste"))
        starts = lambda: os.path.getsize(self.bench.STARTS)
        looked = []
        adapter.paste(a.id, "words", still=lambda: looked.append(starts()) or True)
        self.way("a paste needs no program more once the last look is done", looked == [starts()], looked, starts())
        a.close()

"""The cases of the session contract (../contract/cases.py) on Yorahm's own system, through its adapter, on real sessions: nothing stands in for
anything here but the agent. The cases are the common ones. Two of them are asked in this system's own way, as the contract says it for one whose
sessions each have a program: 3, for there is nothing in the middle that could be silent for all of them, and 29, for a session that was ended
leaves nothing: what stays as ended was cut off.

    contract.py <the program> <folder of the helpers> [lab] [case ...]

HOME is a folder of its own, with the program where it belongs."""
import json
import os
import signal
import socket
import subprocess
import sys
import threading
import time
import traceback

HERE = os.path.dirname(os.path.realpath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), "contract"))
from benches import HOME, WORK, Agent, Answers, Bench, Instead, lives, sent, set_up, until
from cases import AROUND, NEEDS, Cases

ADAPTER = ["system/spoken.py"] + ["system/yorahm%s.py" % piece for piece in ("", "_records", "_here", "_stays", "_acts")]


class OwnBench(Bench):
    apart = listed = True
    adapters = ADAPTER + ["system/stream.py"]
    folder, programs = os.path.join(HOME, ".yorahm"), ("yorahm.py hold",)

    def __init__(self, helpers, lab):
        self.sent, self.lab = sent(helpers, *self.adapters), lab
        self.adapter = self.sent.Yorahm()
        self.adapter.HANDED = self.adapter.HANDED | {"CONTRACT"}  # by that the last case knows what this run has started
        # A session outlives whoever has started it, but not this run, however that ends.
        with open(os.path.join(HOME, ".bash_profile"), "w") as f:
            f.write(". ~/.bashrc\n(session=$PPID; while [ -e /proc/$CONTRACT ] && grep -qs '^State:.[^Z]' /proc/$session/status; do sleep 0.2; done; "
                    "grep -qF $HOME/.yorahm/yorahm.py /proc/$session/cmdline && kill -9 $session) </dev/null >/dev/null 2>&1 & disown\n")

    def open(self, name):
        said, ok = self.adapter.start(name, WORK)
        assert ok, said
        return said["address"]

    def program(self, id):
        """The process of a session's own program."""
        return next(int(pid) for pid in filter(str.isdigit, os.listdir("/proc")) if self.sent.slurp("/proc/%s/cmdline" % pid).rstrip(b"\0").endswith(b"hold\0" + id.encode()))

    def facts(self, id):
        told = self.adapter.ask(id, 5, do="get")[0]
        return {"address": id, "name": told["name"], "state": "live", "cwd": told["folder"], "title": told["title"] or None, "rows": told["rows"], "cols": told["cols"],
                "parent": told["parent"], "labels": told["labels"], "created_ms": told["created_ms"]}

    def person(self, id, keys):
        """She types at the machine, in a window without a size of its own."""
        line, folder = socket.socket(socket.AF_UNIX), os.open(self.folder, os.O_RDONLY)
        line.connect("/proc/self/fd/%d/%s" % (folder, id))
        os.close(folder)
        line.sendall(b'{"do": "attach"}\n')
        line.recv(1 << 16)
        line.sendall(keys.encode())
        line.shutdown(socket.SHUT_WR)
        while line.recv(1 << 16):  # by then it has all of them
            pass
        line.close()
        time.sleep(0.03)  # and she sees what comes of that

    def close(self, id):
        self.adapter.kill(id)

    def cut_off(self, id):
        """Its program is gone in a moment, as where the machine goes down, and what ran in it."""
        shell = self.adapter.ask(id, 5, do="get")[0]["shell"]
        os.kill(self.program(id), signal.SIGKILL)
        until(lambda: not lives(shell))

    def mute(self, id, on):
        os.kill(self.program(id), signal.SIGSTOP if on else signal.SIGCONT)

    def instead(self, id, said):
        """While this lasts somebody else answers for a session: [said], or nothing at all."""
        return Answers(os.path.join(self.folder, id), said)

    def away(self):
        return Instead(os.path.join(self.folder, "yorahm.py"), lambda: None)

    def stop(self):
        pass


class Own(Cases):
    def case_3(self):
        one = self.bench.open("one")
        calls = {name: call for name, call in self.calls(one).items()}
        limits = self.adapter.LOOK, self.adapter.TYPE, self.adapter.END
        self.say(3, "so long a call may take: 5 s to look, 20 to type, 30 to start or end", limits == (5, 20, 30), limits)
        if not self.bench.lab:
            self.adapter.LOOK, self.adapter.TYPE, self.adapter.END = 0.3, 0.5, 0.7
        may, ends = {"keys": self.adapter.TYPE, "paste": self.adapter.TYPE, "kill": self.adapter.END}, {}
        with self.bench.instead(one, None):
            for name, (call, args) in calls.items():
                began = time.time()
                ends[name] = self.end(call, *args), time.time() - began < may.get(name, self.adapter.LOOK) + 1
        self.say(3, "a session is silent - no answer from any call, and that in time", set(ends.values()) == {("no answer", True)} and len(ends) == 9 and "quiet" in ends, ends)
        self.adapter.LOOK, self.adapter.TYPE, self.adapter.END = limits
        odd = '{"program": 1, "shell": 1, "text": 1, "looks": 1, "mark": "x", "typed": 1, "words": 1, "records": 1, "ended": 0}'
        for said in ("Segmentation fault", "", "[1, 2]", "null", "{}", '{"program": 1', '{"no": 7}', '{"no": "a new word"}', '{"program": 1}', odd):
            with self.bench.instead(one, said.encode()):
                ends = {name: self.end(calls[name][0], *calls[name][1]) for name in ("get", "read", "read more", "kill", "keys", "paste", "remove")}
                told = self.list()[one].get("status")
            self.say(3, "it says 「%s」 - no answer, and it is listed as one of which nobody knows more" % said, told == {"state": "unknown"} and set(ends.values()) == {"no answer"}, ends, told)
        self.say(3, "it speaks for itself again - as before", self.front(one) in self.sent.SHELLS, self.get(one))
        self.bench.close(one)

    def case_29(self):
        a, b = Agent(self.bench, shuts=0.5), Agent(self.bench)
        pids, program = [a.pid, os.getsid(a.pid)], self.bench.program(a.id)
        how = self.end(self.adapter.remove, a.id)
        self.say(29, "remove one that lives - live, and it goes on", how == "live" and self.state(a.id, "idle"), how)
        how = self.end(self.adapter.kill, a.id), [pid for pid in pids if lives(pid)]
        self.say(29, "kill - once it is done nothing of it runs any more, though the agent takes its time", how == ("done", []) and until(lambda: not lives(program), 1), how)
        self.say(29, "the other session goes on", self.state(b.id, "idle") and lives(b.pid), self.get(b.id))
        self.say(29, "it was ended, so it leaves nothing", list(self.list()) == [b.id] and not [name for name in os.listdir(self.bench.folder) if a.id in name] and self.end(self.adapter.get, a.id) == "gone", self.list())
        self.adapter.label(b.id, "yorahm.place", "right")
        self.bench.cut_off(b.id)
        told = self.list()
        self.say(29, "one that was cut off is listed as ended, with nobody in front, and with what it takes to open it again",
                 [told[b.id][each] for each in ("state", "status", "foreground", "name", "cwd", "labels")] == ["finished", None, None, b.name, WORK, {"yorahm.place": "right"}] and told[b.id] == self.get(b.id), told)
        ends = {name: self.end(call, *args) for name, (call, args) in self.calls(b.id).items() if name not in ("get", "remove")}
        self.say(29, "whatever is asked of it but that - gone", set(ends.values()) == {"gone"}, ends)
        how = self.end(self.adapter.remove, b.id)
        self.say(29, "remove - it leaves the list", how == "done" and not self.list() and self.end(self.adapter.get, b.id) == "gone", how, self.list())
        a = Agent(self.bench, shuts=None)
        pid, began = a.pid, time.time()
        how = self.end(self.adapter.kill, a.id)
        self.say(29, "the agent does not want to end - it is ended after three seconds", how == "done" and not lives(pid) and 2.5 < time.time() - began < 6, how, time.time() - began)


    def case_1(self):
        super().case_1()
        with self.bench.away():
            how = self.end(self.adapter.start, "new", WORK)
        os.rename(self.bench.folder, self.bench.folder + ".away")
        ends = {name: self.end(call, *args) for name, (call, args) in self.calls("y.aaaaaaaa").items()}
        self.say(1, "where it is not there nothing is started, and nothing is a session - not_here, gone, an empty list", how == "not_here" and set(ends.values()) == {"gone"} and not self.list() and self.end(self.adapter.start, "new", WORK) == "not_here" and
                 not os.path.exists(self.bench.folder), how, ends)
        with self.adapter.alone("y.aaaaaaaa") as mine:
            self.say(1, "nor does anybody wait there for his turn", mine is True)
        os.rename(self.bench.folder + ".away", self.bench.folder)

    def case_34(self):
        """A session goes on with the program that it was begun with, whatever the phone has learned since: or has not yet."""
        program = os.path.join(self.bench.folder, "yorahm.py")
        with open(program, encoding="utf-8") as f:
            text = f.read()
        with open(program, "w", encoding="utf-8") as f:
            f.write(text.replace('VERSION, PROGRAM = "1", 1', 'VERSION, PROGRAM = "9", 2'))
        one = self.bench.open("newer")
        with open(program, "w", encoding="utf-8") as f:
            f.write(text)
        told = self.list()
        self.say(34, "one of a later number - its name, and that nobody here knows more; it can do nothing here", told == {one: {"address": one, "name": "newer", "state": "live", "status": {"state": "unknown"}, "can": []}} and self.get(one) == told[one], told)
        ends = {name: self.end(call, *args) for name, (call, args) in self.calls(one).items() if name not in ("get", "kill", "remove")}
        self.say(34, "nothing is typed there - cannot, and why", set(ends.values()) == {"cannot"} and "newer Yorahm" in self.adapter.read(one)[0]["error"]["message"], ends)
        how = self.end(self.adapter.kill, one)
        self.say(34, "it can still be ended", how == "done" and not self.list(), how)

    def case_25(self):
        """A key goes in only on a look that still holds."""
        a = Agent(self.bench)
        mark = lambda: self.adapter.read(a.id)[0]["mark"]
        time.sleep(0.4)
        now = mark()
        self.say(25, "nothing has happened since the look - typed", self.end(self.adapter.keys, a.id, ["x"], now) == "done" and a.got("key") == ["x"], a.got("key"))
        self.say(25, "the same look once more: a key of our own has gone in on it - changed", self.end(self.adapter.keys, a.id, ["y"], now) == "changed" and self.end(self.adapter.paste, a.id, "y", now) == "changed" and a.got("key", "paste") == ["x"], a.got("key", "paste"))
        until(lambda: self.rows(a.id)[-3].endswith("x"))
        self.say(25, "a look right behind our own key - it holds", self.end(self.adapter.keys, a.id, ["z"], mark()) == "done", a.got("key"))
        until(lambda: self.rows(a.id)[-3].endswith("xz"))
        now = mark()
        a.do("title", words="drawn since")
        self.say(25, "something was drawn since - changed", until(lambda: self.get(a.id)["title"] == "drawn since") and self.end(self.adapter.keys, a.id, ["y"], now) == "changed", a.got("key"))
        self.bench.person(a.id, "h")
        ends = [self.end(self.adapter.keys, a.id, ["y"], mark())]
        time.sleep(0.35)
        ends.append(self.end(self.adapter.keys, a.id, ["y"], mark()))
        self.say(25, "a look right behind somebody else's key, which may be in and not drawn yet - it never holds, and a third of a second later it does", ends == ["changed", "done"] and a.got("key") == ["x", "z", "h", "y"], ends, a.got("key"))
        self.say(25, "what is no key - cannot, and nothing is typed", self.end(self.adapter.keys, a.id, ["\x03"]) == self.end(self.adapter.keys, a.id, ["a", ""]) == "cannot" and len(a.got("key")) == 4, a.got("key"))
        a.close()
        shell = self.bench.open("shell")
        until(lambda: "desk$" in self.rows(shell)[0])
        self.bench.person(shell, "yes\r")
        until(lambda: self.front(shell) == "yes")
        began = time.time()
        said = self.adapter.keys(shell, ["a"])
        self.say(25, "a program that writes without a pause - cannot, after two seconds", said[1] is False and said[0]["error"]["kind"] == "cannot" and 1.5 < time.time() - began < 4, said, time.time() - began)
        self.bench.person(shell, "\x03")
        until(lambda: self.front(shell) == "bash")
        self.bench.person(shell, "clear; printf 'x%.0s' $(seq 250); echo; echo end\r")
        until(lambda: "end" in self.rows(shell) and "x" * 250 in self.rows(shell))
        self.say(25, "a line that the terminal has broken is whole in what is read", "x" * 250 in self.rows(shell) and "x" * 250 in self.rows(shell, "solid"), self.rows(shell)[:4])
        self.bench.close(shell)

    def case_names(self):
        """Two phones, or a phone and somebody at the machine, start one of the same name at the same moment."""
        code = "import sys; sys.path[:0] = %r; import contract; print(contract.OwnBench(%r, False).adapter.start(sys.argv[1], %r)[1])" % (sys.path[:3], self.helpers, WORK)
        runs = [subprocess.Popen([sys.executable, "-SEB", "-c", code, name], stdout=subprocess.PIPE) for name in ("same", "Same", "SAME") * 2]
        ways = [each.communicate()[0] == b"True\n" for each in runs]
        self.say("names", "six start a session of one name at once - there is one", ways.count(True) == 1 and len(self.list()) == 1, ways, self.list())
        self.adapter.kill(list(self.list())[0])
        a = Agent(self.bench)
        os.kill(a.pid, signal.SIGKILL)  # it says nothing at its end, so the note still has whose it was
        until(lambda: self.front(a.id) in self.sent.SHELLS)
        self.bench.person(a.id, "exit\r")
        until(lambda: (self.adapter.ask_all([a.id], 1, do="get")[a.id] or {}).get("no") == "gone")
        free, seen = self.adapter.names() == {}, []
        until(lambda: seen.append(self.list()) or not os.path.exists(os.path.join(self.bench.folder, a.id)))
        self.say("names", "one that ends is never told as cut off, though its program waits a second before it goes", not any(record["state"] == "finished" for each in seen for record in each.values()) and len(seen) > 3, seen)
        self.say("names", "and its name is free at once", free)
        path = os.path.join(self.bench.folder, "y.ending00")
        for left in (True, False):  # asked in the very moment in which it goes: its line ends without a word, and so does its socket if it was the end
            door, here = socket.socket(socket.AF_UNIX), os.getcwd()
            os.chdir(self.bench.folder)
            door.bind("y.ending00"), door.listen(1), os.chdir(here)

            def ends():
                line = door.accept()[0]
                line.recv(999)
                left or os.unlink(path)
                line.close()
            thread = threading.Thread(target=ends)
            thread.start()
            how = self.end(self.adapter.get, "y.ending00")
            thread.join(), door.close()
            self.say("names", "its line ends without a word while it %s" % ("is there - no answer" if left else "goes - gone"), how == ("no answer" if left else "gone"), how)
            os.path.exists(path) and os.unlink(path)

    def case_spoken(self):
        """What the programs have said, made into a state."""
        spoken, front = self.sent.spoken, {"name": "claude", "pid": 5, "argv": []}

        def told(*said, **more):
            words = [{"n": 100 + i, "ms": 1000 + i, "front": each.pop("front", 5), "said": each} for i, each in enumerate(said)]
            return spoken(dict({"front": 5, "shell": 0, "words": words, "records": {}}, **more), front)
        text = lambda words: __import__("base64").b64encode(words.encode()).decode()
        long = text("한글 " * 40)
        for cut in range(4):
            said = told({"state": "working", "msg": long[:len(long) - 20 - cut]})["status"]["msg"]
            self.say("spoken", "a text that was cut after %d letters more or less - what is left of it" % cut, said.startswith("한글 한글") and len(said) > 90, said)
        self.say("spoken", "a text that is none - left out", told({"state": "working", "msg": "\u00e4\u00f6"})["status"] == {"state": "working"}, told({"state": "working", "msg": "\u00e4\u00f6"}))
        self.say("spoken", "what another program has said in that terminal does not count", "status" not in told({"state": "done", "front": 4}) and told({"state": "done", "front": 4}, {"state": "idle"})["status"]["state"] == "idle")
        one = told({"state": "working"}, {"state": "done"}, {"state": "working", "msg": text("1 shell still running")}, {"state": "done", "app": "claude-code"})
        self.say("spoken", "an answer, and the end of the work behind it - one stop, since it was finished", (one["turn"], one["status_ms"], one["status"]) == (101, 1001, {"state": "done", "app": "claude-code"}), one)
        two = told({"state": "blocked", "msg": text("one")}, {"state": "blocked", "msg": text("two")})
        self.say("spoken", "two requests, one right behind the other - two stops", (two["turn"], two["status"]["msg"]) == (101, "two"), two)
        work = {"a": {"n": 7, "ms": 8, "front": 5, "said": {"state": "blocked", "title": text("Wait")}}, "b": {"n": 9, "ms": 9, "front": 4, "said": {"state": "working"}}}
        three = told({"state": "idle"}, {"state": "clear"}, records=work)
        self.say("spoken", "no word of its own, and a piece of its work asks - that, and which", three["status"] == {"state": "blocked", "title": "Wait", "id": "a"} and three["turn"] == 7 and list(three["records"]) == ["a"], three)
        self.say("spoken", "it says so itself - its own word counts", told({"state": "working"}, records=work)["status"] == {"state": "working"}, told({"state": "working"}, records=work))
        self.say("spoken", "a shell in front - nobody is there who has a state", spoken({"front": 5, "shell": 0, "words": [{"n": 1, "ms": 1, "front": 5, "said": {"state": "done", "app": "codex"}}], "records": {}}, {"name": "zsh"}) == {"status": None})


def main(helpers, *more):
    set_up()
    cases = Own(OwnBench(helpers, "lab" in more), helpers)
    names = [each[5:] for each in dir(cases) if each.startswith("case_") and each[5:] not in ("35", "matters", "2", "32") and (each[5:] not in NEEDS or cases.can(NEEDS[each[5:]]))]
    before = cases.files()
    for name in [each for each in names if each in more] or names:
        try:
            getattr(cases, "case_" + name)()
        except Exception:
            cases.say(name, "it broke off", False, traceback.format_exc()[-1200:])
    cases.case_35(before)
    print(json.dumps({"cases": names}))  # 2 and 32 are about a system that can be down or silent as a whole


if __name__ == "__main__":
    main(*sys.argv[2:])

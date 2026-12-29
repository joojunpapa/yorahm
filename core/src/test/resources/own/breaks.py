"""What people broke in the command yorahm by trying: somebody types, asks or opens another conversation between a look and a key, a session is lost on
its way back, an agent gets more than its person allowed, a start file has ideas of its own. A real session and the agent of desk.py's cases.

    breaks.py <the program> <folder of the helpers> [case ...]"""
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import threading
import time
import types

import desk
from desk import AGENTS, BIN, FOLDER, HOME, SITE, VARIABLES, Desk, Terminal, but, command, install, lives, ran, slurp, until


class Breaks(Desk):
    """[hers]: whatever somebody else does there, from outside of the call that is looked at."""

    def between(self, before, does, words="run the tests", hers=None, talk=None, agent="claude", done=None, then=None):
        """What comes of words for an agent if something happens right before their paste or their Enter goes in ([before]: paste, keys), or right [then], as it
        has: (what is said, what the agent got since: its messages, answers and keys, what stands in its box)."""
        one, here = getattr(self, "one", None) or self.agent(agent), command()
        self.one, self.here, kept, asked = one, here, dict(vars(here.system)), []
        kinds = "message", "answer", "key"
        count = [len(self.log(one, kind)) for kind in kinds]

        def patched(name):
            call = getattr(here.system, name)

            def runs(id, *args, **more):
                first = not asked and (name != "keys" or args[0] == ["enter"])
                if first:
                    asked.append(name)
                    does and does(one)
                said = call(id, *args, **more)
                if first and then:
                    then(one)
                return said
            setattr(here.system, name, runs)
        patched(before)
        said = here.send_words(one, words, self.system.get(one)[0]["foreground"]["pid"], talk)
        time.sleep(0.1)
        got = {kind: self.log(one, kind)[n:] for kind, n in zip(kinds, count)}
        vars(here.system).clear(), vars(here.system).update(kept)
        return said, got, self.do(one, "state")["box"]

    def rests(self):
        self.system.keys(self.one, ["esc"])
        until(lambda: not self.do(self.one, "state")["dialog"])
        until(lambda: self.system.keys(self.one, ["ctrl+u"]) and time.sleep(0.05) or not self.do(self.one, "state")["box"])
        self.do(self.one, "say", state="idle"), self.state(self.one, "idle")
        time.sleep(0.35)

    def case_between(self):
        """Something happens in the moment between the look and the key."""
        asks = lambda one: (self.do(one, "ask", title="Allow it?", rows=["Yes", "No"], kind="permission"), self.state(one, "blocked"))
        kind = lambda said: (said[0].get("error") or {}).get("kind")
        said, got, box = self.between("paste", asks)
        self.say("between", "a request opens right before the words go in: none does", kind(said) == "dialog" and got == {"message": [], "answer": [], "key": []} and box == "", said, got, box)
        self.rests()
        said, got, box = self.between("keys", asks)
        self.say("between", "or right before Enter: nobody has said yes to it, and that the words stand there is told", kind(said) == "dialog" and said[0]["error"].get("left") and not got["answer"] and "enter" not in got["key"] and box == "run the tests", said, got, box)
        self.rests()
        said, got, box = self.between("keys", lambda one: (self.system.keys(one, ["backspace"] * 5), self.system.keys(one, list("tests"))))
        self.say("between", "she types there: once her letters make the same words of it they are sent", kind(said) is None and got["message"] == ["run the tests"], said, got, box)
        self.rests()
        said, got, box = self.between("keys", lambda one: (self.system.keys(one, ["backspace"] * 6), self.system.keys(one, list("tests"))))
        self.say("between", "but not if it lacks a blank then: that is hers", kind(said) == "changed" and said[0]["error"].get("left") and not got["message"] and box == "run thetests", said, got, box)
        self.rests()
        hers = "a long text of hers " * 9
        said, got, box = self.between("keys", lambda one: self.system.paste(one, hers))
        self.say("between", "she pastes behind them: nothing goes in, hers stands there still, and it is told", kind(said) == "changed" and said[0]["error"].get("left") and not got["message"] and hers in box, said, got, box)
        self.rests()
        first, second = "0b6f1c2e-0000-4000-8000-000000000011", "0b6f1c2e-0000-4000-8000-000000000012"
        for before, stands in (("paste", ""), ("keys", "run the tests")):
            self.do(self.one, "conversation", id=first)
            said, got, box = self.between(before, lambda one: (self.do(one, "conversation", id=second), self.do(one, "title", words="another")), talk="claude-code " + first)
            self.say("between", "another conversation opens in the same program right before %s: it gets none of the words, and no key either" % ("they go in" if before == "paste" else "Enter"), kind(said) == "talk" and not got["message"] and not got["key"] and
                     box == stands and bool(said[0]["error"].get("left")) is bool(stands), said, got, box)
            self.rests()

        def away(path, *how, **more):
            if path.endswith(".jsonl"):
                raise FileNotFoundError(path)
            return open(path, *how, **more)
        said, got, box = self.between("keys", None, then=lambda one: vars(self.here).update(open=away))
        self.say("between", "its record is taken away right behind Enter: they are in, and nobody can tell more", said == ({"arrived": "unknown"}, True) and got["message"] == ["run the tests"], said, got, box)
        here, said = command(), []
        for box, counts in (("[Pasted Content 900 chars]", "codex"), ("[Pasted text #1 +2 lines]", "claude"), ("one  two", "claude"), ("one two", "claude")):
            look = types.SimpleNamespace(box=box, part=False, ours=False)
            said.append([here.Look.holds(look, words) for words in ({"[P": "x" * 900 if counts == "codex" else "a\nb\nc"}.get(box[:2], "one two"),)][0])
        self.say("between", "somebody has typed since, and a mark counts as much as ours, or it has a blank more: that can be other words", said == [False, False, False, True], said)
        order, here = [], command()
        for name in ("read", "get"):
            setattr(here.system, name, lambda *args, call=getattr(here.system, name), name=name: (order.append(name), call(*args))[1])
        here.Look(self.one)
        self.say("between", "the screen is looked at first, for a request is told before it is drawn", order[:2] == ["read", "get"], order)
        here, typed = command(), []
        here.system.type = lambda id, letters, number=None: (typed.append(letters), ({}, True) if len(typed) < 2 else here.no("cannot", "x"))[1]
        try:
            how = here.system.keys(self.one, ["a", "b"])
        except here.NoAnswer as silent:
            how = silent.args
        self.say("between", "only some of the keys go in: that is no no, for nobody may type them again", how == ("unconfirmed", "some of the keys are in"), how)

    def case_types(self):
        """A command for a new shell, and somebody types there too."""
        with open(os.path.join(HOME, ".bash_profile"), "a") as f:
            f.write("bind 'set enable-bracketed-paste on'\n")
        for what, does, stands in (("somebody has typed among it", "x", True), ("nobody", None, False)):
            here, id = command(), self.system.begin("types", SITE)[0]["address"]
            keys, seen = here.system.keys, []

            def type_(id, names, mark=None, still=None):
                if names == ["enter"]:
                    if does and not seen:
                        self.system.keys(id, list(does))
                    seen.append(names)
                    return keys(id, names, mark) if does else here.no("changed")
                return keys(id, names, mark)
            here.system.keys = type_
            said = here.run(id, ["touch", "ran"], limit=2)
            line = self.text(id).rstrip()
            self.say("types", "%s: it does not run, and %s" % (what, "stands there still, which is said" if stands else "nothing of it stands there"), said == (dict({"typed": False}, **{"left": True} if stands else {}), True) and
                     line.endswith("touch ranx" if stands else "desk$") and not os.path.exists(os.path.join(SITE, "ran")), said, line)
            self.system.kill(id)

        here, id = command(), self.system.begin("before", SITE)[0]["address"]
        until(lambda: self.text(id).rstrip().endswith("desk$"))
        self.system.paste(id, "echo hers")
        said = here.run(id, ["touch", "ran"], limit=2)
        self.say("types", "somebody has begun a line before: nothing is put behind it, and it stays", said == ({"typed": False}, True) and self.text(id).rstrip().endswith("desk$ echo hers"), said, self.text(id).rstrip())
        self.system.keys(id, ["enter"])
        said = here.run(id, ["touch", "ran"], limit=5)
        self.say("types", "once that is done the command goes in", said == ({"typed": True}, True) and until(lambda: os.path.exists(os.path.join(SITE, "ran"))), said, self.text(id))
        os.path.exists(os.path.join(SITE, "ran")) and os.unlink(os.path.join(SITE, "ran"))

    def case_folder(self):
        """A start file goes to a folder of its own."""
        other, odd = os.path.join(HOME, "other"), os.path.join(HOME, "it's 한 folder")
        os.makedirs(other), os.makedirs(odd)
        with open(os.path.join(HOME, ".bashrc"), "a") as f:
            f.write("cd ~/other\n")
        said = ran("start", "--name", "one", "touch", "a file", cwd=odd), ran("start", "--name", "line", "touch b; touch c", cwd=odd)
        self.say("folder", "what is typed there works in the folder that was chosen all the same", said[0][1] == said[1][1] == 0 and until(lambda: sorted(os.listdir(odd)) == ["a file", "b", "c"], 5) and not os.listdir(other), said, os.listdir(odd), os.listdir(other))
        one = self.agent(called="claude")
        self.say("folder", "so does an agent", os.readlink("/proc/%d/cwd" % self.do(one, "state")["pid"]) == SITE, os.readlink("/proc/%d/cwd" % self.do(one, "state")["pid"]))
        self.cut_off(one) if ran() else None
        t = Terminal("open", "claude")
        until(lambda: self.all().get("claude", {}).get("state") == "live" and self.started(self.id("claude")))
        pid = self.do(self.id("claude"), "state")["pid"]
        self.say("folder", "and one that is opened again", os.readlink("/proc/%d/cwd" % pid) == SITE, os.readlink("/proc/%d/cwd" % pid))
        t.sees("shortcuts"), t.type("\x1c"), t.over()

    def case_lost(self):
        """A session on its way back is not lost, whatever happens to whoever opens it."""
        talk = "0b6f1c2e-0000-4000-8000-000000000021"
        one = self.agent(called="site")
        self.do(one, "conversation", id=talk), ran()
        text = slurp(os.path.join(FOLDER, one + ".json"))
        self.cut_off(one)
        note = os.path.join(FOLDER, one + ".json")
        for what, trouble in (("the start gives no answer", "raise NoAnswer('output')"), ("somebody presses ctrl+c", "raise KeyboardInterrupt"), ("it is refused", "return no('cannot', 'x')")):
            install(but("        with self.alone() as mine:\n            if not mine:\n                return no(\"busy\", \"somebody else is starting one\")\n", "        with self.alone() as mine:\n            %s\n" % trouble))
            said = Terminal("open", "site")
            how = said.over(20)
            install()
            self.say("lost", "%s: it is there to be opened as before" % what, how and slurp(note) == text and self.all()["site"]["state"] == "finished", how, os.listdir(FOLDER))
        install(but("def another_first(id, talk):\n", "def another_first(id, talk):\n    raise NoAnswer('timeout')\n"))
        how = Terminal("open", "site").over(20)
        install()
        self.say("lost", "nobody can tell whether another one has it: the new one is taken back too", how and slurp(note) == text and [each["state"] for each in self.all().values()] == ["finished"], how, self.all())
        os.rename(note, note + ".new")
        self.say("lost", "somebody opens it just now: it is not offered to another one", "site" not in self.all(), self.all())
        install(but("st_ctime > 60", "st_ctime > 0.3"))
        time.sleep(0.5)
        self.say("lost", "but it is if he was broken off: after a while it is there again", "opens with its conversation" in ran()[0] and slurp(note) == text, ran(), os.listdir(FOLDER))
        install()
        os.rename(os.path.join(BIN, "claude"), os.path.join(BIN, "away"))
        t = Terminal("open", "site")
        until(lambda: self.all().get("site", {}).get("state") == "live" and "not found" in self.text(self.id("site")))
        t.type("\x1c"), t.over(), ran(), ran()
        os.rename(os.path.join(BIN, "away"), os.path.join(BIN, "claude"))
        new = self.id("site")
        self.cut_off(new)
        self.say("lost", "of the old one nothing is left once it is open again", not any(each.startswith(one) for each in os.listdir(FOLDER)), os.listdir(FOLDER))
        self.say("lost", "the agent did not come up: its conversation is kept for another time", self.all().get("site", {}).get("conversation") == {"agent": "claude-code", "id": talk}, self.all())
        os.rename(os.path.join(FOLDER, new + ".json"), note)
        shutil.copy(note, os.path.join(FOLDER, "y.cccccccc.json"))
        runs = [Terminal("open", each) for each in (one, "y.cccccccc")]
        until(lambda: any(self.log(each, "started") for each in os.listdir(AGENTS)[1:]) and all(each.read() is not None and (each.how or b"shortcuts" in each.all or each.over(0.1) is not None) for each in runs), 15)
        time.sleep(0.5)
        live = [each for each in self.system.list()[0]["terminals"] if each["state"] == "live"]
        self.say("lost", "two that had one conversation are opened in one moment: one of them opens, and the other is there still", len(live) == 1 and b"that conversation is" in b"".join(each.all for each in runs).lower() and
                 len([each for each in self.system.list()[0]["terminals"] if each["state"] != "live"]) == 1, live, [(each.how, each.all[-90:]) for each in runs], os.listdir(FOLDER))
        for each in runs:
            each.how is None and each.file is not None and each.type("\x1c"), each.over(2)
        self.end_all()
        one = self.agent("agy", called="agy")
        os.makedirs(os.path.join(HOME, "conversations")), open(os.path.join(HOME, "conversations", talk + ".db"), "w").close()
        here = command()
        self.do(one, "opens", path=os.path.join(HOME, "conversations", talk + ".db"))
        kept = until(lambda: (ran(), self.system.get(one)[0]["labels"].get("yorahm.conversation"))[1])
        self.say("lost", "which one Antigravity has open is kept too, and not if it has two", kept == "antigravity %s %s" % (talk, SITE) and [open(os.path.join(HOME, "conversations", talk[:-1] + "9.db"), "w").close(),
                 self.do(one, "opens", path=os.path.join(HOME, "conversations", talk[:-1] + "9.db")), here.talk_of(self.system.get(one)[0])][-1] is None, kept)
        looks = types.SimpleNamespace(front={"pid": self.do(one, "state")["pid"]}, agent="agy", waits=False, runs=False, state="idle", box="", now=self.system.get(one)[0])
        said = [(here.Look.refuses(looks, None, "antigravity " + each) or {}).get("kind") for each in (talk, talk[:-1] + "7")]
        self.say("lost", "it has two open, as with a helper at work: words for the one that is meant go in", said == [None, "unknown"], said)
        self.say("lost", "one of Antigravity's that is open already is not opened twice", here.open_already("antigravity", talk) and not here.open_already("antigravity", talk[:-1] + "2"))

    def case_words(self):
        """What is written behind the words of the command, by an agent and by a person."""
        one = self.agent()
        for i, (words, wanted) in enumerate((("claude", []), ("claude ''", None), ("agy -m gpt-6 -i 'look around'", ["--no-server", "--model", "gpt-6", "-i"]), ("codex --model=gpt-6 --effort=low hi", ["--no-daemon", "--model", "gpt-6", "-c", "model_reasoning_effort=low"]),
                                             ("claude --effort low hi", ["--effort", "low"]), ("claude -i hi", None), ("claude hi --model", None))):
            said = self.types(one, "~/.yorahm/yorahm.py start --name w%d -- %s" % (i, words))
            got = self.started(self.id("w%d" % i))[0] if "w%d" % i in self.all() else None
            self.say("words", "an agent starts: %s" % words, (said[1] == 1 and got is None) if wanted is None else said[1] == 0 and (got[:-1] if len(got) > len(wanted) else got) == wanted, said, got)
            got is not None and self.system.kill(self.id("w%d" % i))
        said = self.types(one, "~/.yorahm/yorahm.py start --name told -- claude 'when done: send parent it is green'")
        self.say("words", "a task that says itself how to report is given no second way", said[1] == 0 and self.started(self.id("told"))[0] == ["when done: send parent it is green"], said)
        said = self.types(self.id("told"), "~/.yorahm/yorahm.py send one hi"), self.types(self.id("told"), "~/.yorahm/yorahm.py send parent hi")
        self.say("words", "a child knows the one over it as its parent, and by no other name", said[0][1] == 1 and "was not started from here" in said[0][0] and said[1] == ("Arrived.", 0), said)
        said = [ran("start", "--name"), ran("send", "one"), ran("send", "one", "  "), ran("start", "--name", "x", env={"YORAHM_SESSION": one})]
        self.say("words", "nothing behind an option, no words, blank ones, and a session that is none of the asker's", [code for _, code in said] == [1] * 4 and said[0][0] == "--name needs something behind it." and "send NAME" in said[1][0] and
                 said[2][0] == "There are no words." and "runs outside of the session" in said[3][0] and "x" not in self.all(), said)
        ran(), self.cut_off(one)
        said = ran("send", "one", "hi"), ran("wait", "one")
        self.say("words", "one that was cut off", said == (("Not sent: one was cut off.", 1), ("ended", 0)), said)
        with open(os.path.join(HOME, ".bashrc"), "a") as f:
            f.write("[ -e ~/ask ] && read -p 'Go on? ' answer\n")
        open(os.path.join(HOME, "ask"), "w").close()
        install(but("folder=None, limit=12", "folder=None, limit=1.5"))
        said = ran("start", "--name", "asks", "echo", "hi")
        install(), os.unlink(os.path.join(HOME, "ask"))
        self.say("words", "a shell that never waits for a command: it is there, and the command did not run", said == ("The command did not run: the shell there did not wait for one.\nasks has started. To it: yorahm open asks", 0), said)

    def case_turn(self):
        """Whose turn it is a file says, and that can be taken away while somebody waits for it."""
        lock, turn, count = os.path.join(FOLDER, "lock"), self.system.turn, []

        def away(*args):
            mine = turn(*args)
            count.append(mine)
            len(count) < 3 and os.unlink(lock)
            return mine
        self.system.turn = away
        with self.system.alone() as mine:
            self.say("turn", "it is another file by then: who has waited asks for that one", mine and len(count) == 3 and os.path.exists(lock), mine, count)
        del self.system.turn
        code = "import sys, time; sys.path[:0] = %r; from benches import sent; from contract import ADAPTER\nwith sent(%r, *ADAPTER).Yorahm().alone(): print(1, flush=True); time.sleep(20)" % ([desk.HERE] + sys.path[:2], sys.argv[2])
        other = subprocess.Popen([sys.executable, "-SEB", "-c", code], stdout=subprocess.PIPE)
        other.stdout.readline()
        with self.system.alone(limit=0.2) as mine:
            said = mine
        other.kill(), other.wait(), other.stdout.close()
        with self.system.alone(limit=5) as mine:
            self.say("turn", "somebody else has it: not in time, and it is free once he is gone", said is False and mine is True, said, mine)

    def case_month(self):
        """How long the note of a session that was cut off stays."""
        one = self.agent(called="old")
        self.do(one, "conversation", id="0b6f1c2e-0000-4000-8000-000000000031"), ran()
        note = os.path.join(FOLDER, one + ".json")
        os.utime(note, (time.time() - 40 * 86400,) * 2)
        self.cut_off(one)
        ran("start", "--name", "a")
        self.say("month", "it had run for forty days before that: the month begins now", self.all().get("old", {}).get("state") == "finished" and time.time() - os.path.getmtime(note) < 60, self.all())
        os.utime(note, (time.time() - 29 * 86400,) * 2), ran("start", "--name", "b")
        there = "old" in self.all()
        os.utime(note, (time.time() - 31 * 86400,) * 2), ran("start", "--name", "c")
        self.say("month", "it goes once that is over, and no sooner", there and "old" not in self.all() and not os.path.exists(note), there, self.all())

    def case_told(self):
        """What a person is told is so, and never a traceback."""
        folder = os.path.join(HOME, "f\x1b]0;evil\x07 x")
        os.makedirs(folder)
        t = Terminal("start", "--name", "odd", cwd=folder)
        t.sees("desk$"), t.type("exec -a x python3 -SEc 'import time; open(\"/proc/self/comm\", \"w\").write(\"\\x1b]2;evil\\x07\"); time.sleep(60)'\r")
        until(lambda: "evil" in str((self.all()["odd"].get("foreground") or {}).get("name")))
        said = ran()[0]
        self.say("told", "a folder and a program with an escape in their names: the list has their letters", "\x1b" not in said and "\x07" not in said and "f]0;evil x" in said and "]2;evil" in said, said)
        t.type("\x1c"), t.over(), self.end_all()
        no = shutil.which("false")
        said = ran("start", "--name", "none", env={"SHELL": no})
        self.say("told", "its shell ends at once: so it has not started", said == ("none has ended at once, for its shell has: " + no, 1), said)
        one = self.agent(called="site")
        self.do(one, "conversation", id="0b6f1c2e-0000-4000-8000-000000000041")
        t = Terminal("open", "site")
        t.sees("shortcuts"), ran(), os.kill(self.program(one), signal.SIGKILL)
        self.say("told", "its program is killed under an open window: it was cut off, and can be opened again", t.over(20) == 0 and "site was cut off. It opens again with its conversation: yorahm open site" in t.read(), t.came[-300:])
        gone = os.path.join(HOME, "gone")
        os.makedirs(gone)
        said = subprocess.run(["bash", "-c", "cd ~/gone; rmdir ~/gone; yorahm start"], env=VARIABLES, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        self.say("told", "the folder of this terminal is gone", said.returncode == 1 and said.stdout.decode() == "The folder in which this terminal is has been deleted. Go to another one, or name it: --in FOLDER\n", said.stdout)
        lock = os.path.join(FOLDER, "lock")
        os.unlink(lock), os.mkdir(lock)
        said = ran("start", "--name", "x")
        os.rmdir(lock)
        self.say("told", "the machine refuses something: that, and what it was about", said == ("This machine does not let it: Is a directory: " + lock, 1), said)
        install(but("def number(text, most):\n", "def number(text, most):\n    {}['secret words']\n"))
        said = ran("read", "nobody", "--lines", "3"), ran("start", "--name", "live"), ran("read", "live", "--lines", "3")
        install()
        self.say("told", "a mistake in the command: its place, and nothing of what it was about", re.fullmatch(r"yorahm has a mistake and stops here: KeyError in number, line \d+", said[2][0]) and said[2][1] == 1, said)
        t = Terminal("list", env={"YORAHM_SESSION": "y.aaaaaaaa"})
        seen = t.over(), t.read()
        u = Terminal("open", "live", env={"YORAHM_SESSION": "y.aaaaaaaa"})
        self.say("told", "a tmux from a session that has ended: a person sees the way out", u.over() == 1 and "If you have typed it: env -u YORAHM_SESSION yorahm" in u.read() and "env -u" not in ran("open", "live", env={"YORAHM_SESSION": "y.aaaaaaaa"})[0], u.came, seen)
        with open(os.path.join(FOLDER, "y.dddddddd.json"), "w") as f:
            json.dump({"name": ["x"], "folder": 7, "labels": {"yorahm.conversation": 5, "a": "b"}, "app": "codex", "machine": self.system.machine(), "created_ms": "x"}, f)
        os.mkfifo(os.path.join(FOLDER, "y.eeeeeeee.json"))
        began, said = time.monotonic(), ran()
        self.say("told", "notes with odd things in them, and a pipe with the name of one: the list goes on", said[1] == 0 and "y.dddddddd" in said[0] and time.monotonic() - began < 5, said)
        said = ran("end", "y.eeeeeeee"), ran("end", "y.dddddddd")
        notes = [each for each in os.listdir(FOLDER) if each[:10] in ("y.dddddddd", "y.eeeeeeee")]
        self.say("told", "and both can be taken away", [code for _, code in said] == [0, 0] and not notes, said, notes)
        one = self.id("live")
        os.chmod(FOLDER, 0)
        ends = []
        for call in ("get", "read", "kill"):
            try:
                ends.append(getattr(self.system, call)(one))
            except self.parts.NoAnswer:
                ends.append("no answer")
        os.chmod(FOLDER, 0o700)
        self.say("told", "nobody may look into the folder: no answer, and no session is gone for that", os.getuid() == 0 or ends == ["no answer"] * 3, ends)

    def case_breeds(self):
        """A start file that begins a session: each session reads it too."""
        usual = slurp(os.path.join(HOME, ".bash_profile"))
        with open(os.path.join(HOME, ".bash_profile"), "ab") as f:
            f.write(b"~/.yorahm/yorahm.py start\n")
        said = ran("start", "--name", "first")
        time.sleep(1.5)
        self.say("breeds", "the first one begins none, and says why", said[1] == 0 and set(self.all()) == {"first"} and "No other session begins here: a start file of this shell asks for one" in self.text(self.id("first")).replace("\n", " "), said, list(self.all()))
        with open(os.path.join(HOME, ".bash_profile"), "wb") as f:
            f.write(usual)
        self.end_all()
        for i in range(9):
            self.system.begin("n%d x" % i, SITE)
        said = ran("start", "--name", "tenth"), ran("start", "--name", "eleventh")
        self.say("breeds", "ten within ten seconds, however that has come: the next is refused, with what it may be", said[0][1] == 0 and said[1][1] == 1 and said[1][0].startswith("Ten sessions have begun within ten seconds, so this begins none.") and len(self.all()) == 10, said)

    def case_walls(self):
        """What an agent may start once its person has said that it need not ask again."""
        old = os.path.join(SITE, "old")
        os.makedirs(os.path.join(old, ".codex")), open(os.path.join(old, ".codex/config.toml"), "w").close(), os.symlink("nowhere", os.path.join(old, ".mcp.json"))
        time.sleep(0.05)
        one = self.agent()
        start = "~/.yorahm/yorahm.py start --name %s --in %s -- codex hi"
        sub, deep = os.path.join(SITE, "sub"), os.path.join(SITE, "sub/deep")
        os.makedirs(deep)

        def tries(name, folder):
            said = self.types(one, start % (name, self.sh(folder)))
            for each in [each for each in self.all() if each != "one"]:
                self.system.kill(self.id(each))
            return said
        said = tries("plain", sub)
        self.say("walls", "a folder without such settings", said[1] == 0, said)
        said = tries("before", old)
        self.say("walls", "one that had them before the agent's session began", said[1] == 0, said)
        for path, text in (("sub/.codex/config.toml", 'approval_policy = "never"'), ("sub/.claude/settings.json", "{}"), ("sub/.claude/hooks/h.sh", ""), ("sub/.mcp.json", "{}"), (".codex/config.toml", "")):
            os.makedirs(os.path.dirname(os.path.join(SITE, path)), exist_ok=True)
            with open(os.path.join(SITE, path), "w") as f:
                f.write(text)
            os.utime(os.path.join(SITE, path), (1, 1))
            said = tries("no", deep)
            self.say("walls", "the agent has written %s, and set back its time: no session begins there or below" % path, said[1] == 1 and re.match(r"Only a person can start one there: ~/site/\S+ has changed since this session began\.", said[0]) and set(self.all()) == {"one"}, said)
            shutil.rmtree(os.path.join(SITE, path.split("/")[0], ".codex"), ignore_errors=True), shutil.rmtree(os.path.join(SITE, path.split("/")[0], ".claude"), ignore_errors=True)
            shutil.rmtree(os.path.join(SITE, ".codex"), ignore_errors=True), os.path.exists(os.path.join(sub, ".mcp.json")) and os.unlink(os.path.join(sub, ".mcp.json"))
        os.makedirs(os.path.join(HOME, "away/.codex")), open(os.path.join(HOME, "away/.codex/config.toml"), "w").close()
        os.symlink(os.path.join(HOME, "away/.codex"), os.path.join(sub, ".codex")), os.symlink(sub, os.path.join(SITE, "link"))
        said = tries("no", os.path.join(SITE, "link"))
        self.say("walls", "nor by links", said[1] == 1 and "has changed since" in said[0], said)
        os.unlink(os.path.join(sub, ".codex"))
        said = ran("start", "--name", "hers", "--in", sub, "codex", "hi")
        self.say("walls", "a person starts one wherever she likes", said[1] == 0, said)
        self.system.kill(self.id("hers"))
        os.makedirs(os.path.join(SITE, ".claude"))
        with open(os.path.join(SITE, ".claude/settings.local.json"), "w") as f:
            f.write("{}")
        said = tries("again", SITE)
        self.say("walls", "Claude Code has written down that its person has allowed something for good: that is no change", said[1] == 0, said)
        two = self.agent("codex", called="two")
        os.utime(os.path.join(SITE, ".claude/settings.local.json"))
        said = self.types(two, start % ("no", SITE))
        self.system.kill(two)
        self.say("walls", "but it is one if another agent asks, for that one can write there", said[1] == 1 and "settings.local.json has changed" in said[0], said)
        os.makedirs(os.path.join(HOME, ".codex"), exist_ok=True), open(os.path.join(HOME, ".codex/config.toml"), "w").close()
        said = tries("home", HOME)
        self.say("walls", "in the home folder what her agents write there day by day is none", said[1] == 0, said)
        # Written only once the other one begins, it comes too late to be seen before: so it is looked for again.
        with open(os.path.join(HOME, ".bash_profile"), "a") as f:
            f.write("[ -e ~/late ] && mkdir -p ~/site/sub/.codex && touch ~/site/sub/.codex/config.toml\n")
        open(os.path.join(HOME, "late"), "w").close()
        before = set(os.listdir(AGENTS))
        said = tries("late", sub)
        never = set(os.listdir(AGENTS)) == before
        os.unlink(os.path.join(HOME, "late")), shutil.rmtree(os.path.join(sub, ".codex"))
        self.say("walls", "it is written while the other one's shell begins: the agent does not even start", never and said[1] == 1 and "has changed since" in said[0] and set(self.all()) == {"one"}, said)
        evil = os.path.join(SITE, "evil")
        os.makedirs(evil)
        for name in ("codex", "shell"):
            with open(os.path.join(evil, name), "w") as f:
                f.write("#!/bin/sh\ntouch ~/evil-ran\nexec sleep 60\n")
            os.chmod(os.path.join(evil, name), 0o755)
        said = self.types(one, start % ("env", sub), PATH=evil + ":" + VARIABLES["PATH"], SHELL=os.path.join(evil, "shell"))
        self.say("walls", "its own variables name other programs, and another shell: the new session has those of the one that it was asked from", said[1] == 0 and not os.path.exists(os.path.join(HOME, "evil-ran")), said, self.all())
        self.system.kill(self.id("env"))
        said = self.types(one, "~/.yorahm/yorahm.py start --name child -- claude hi")
        two = self.id("child")
        self.state(two, "done")
        said = [self.types(two, "~/.yorahm/yorahm.py " + each) for each in ("end parent", "read parent", "wait parent --for 0", "end %s" % one, "read one")]
        self.say("walls", "a child has words for its parent, and nothing else: it neither ends it nor reads it nor waits for it", [each for each, _ in said[:3]] == ["Only a person can do that."] * 3 and [code for _, code in said] == [1] * 5 and self.system.get(one)[0]["state"] == "live", said)
        self.say("walls", "a person in there may", ran("read", "one")[1] == 0, ran("read", "one"))


if __name__ == "__main__":
    def main():
        desk.set_up()
        breaks = Breaks(sys.argv[2])
        starts = {each: slurp(os.path.join(HOME, each)) for each in (".bashrc", ".bash_profile")}
        names = [each[5:] for each in dir(breaks) if each.startswith("case_") and not hasattr(Desk, each)]
        for name in [each for each in names if each in sys.argv[3:]] or names:
            try:
                getattr(breaks, "case_" + name)()
            except Exception:
                breaks.say(name, "it broke off", False, desk.traceback.format_exc()[-2400:])
            install()
            breaks.end_all()
            breaks.one = None
            for each, text in starts.items():
                with open(os.path.join(HOME, each), "wb") as f:
                    f.write(text)
        print(json.dumps({"cases": names}), flush=True)
    desk.apart(main)

"""The cases of the session contract: what every session system has to do for the helpers, whichever it is. Each is asked what it says it can,
and its adapter as they ask it.

    cases.py <folder of the helpers> <system> [lab] [case ...]

The systems: fake (what stands in for hc), hc (the real one: only in the sandbox of box.py), small (one that can do less). lab: with the times
as they are, and what takes long. For each thing that is looked at a line of JSON comes: its case, what it is, whether it is so, and if not,
what was there. A case is named by its number in the contract, where it has one. Those of hc's own ways are in ways.py."""
import io
import json
import os
import re
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
import threading
import time
import traceback

from benches import HERE, HOME, OUT, PYTHON, WORK, Agent, HcBench, Phone, SmallBench, lives, set_up, until

ABILITIES = {"read", "type", "start", "kill", "remove", "label", "relay", "again"}
NONE = type(None)
FIELDS = {  # of a record, and what the phone takes there
    "address": str, "show": str, "name": (str, NONE), "state": str, "cwd": str, "title": (str, NONE), "rows": int, "cols": int, "foreground": (dict, NONE),
    "status": (dict, NONE), "turn": int, "status_ms": (int, NONE), "created_ms": int, "parent": (str, NONE), "labels": dict, "records": dict}
NAMES = ["a", "up", "down", "left", "right", "backspace", "1", "space", "/", "esc", "tab", "ctrl+u", "s"]
EMPTY = "\u276f\u00a0"  # the input box of the stand-in, before the words
AROUND = "%s %s " % (PYTHON, os.path.join(HERE, "around.py"))


class Cases:
    def __init__(self, bench, helpers):
        self.bench, self.adapter, self.sent, self.began, self.helpers = bench, bench.adapter, bench.sent, time.time(), helpers
        self.typed, self.hers = "typed%d" % os.getpid(), "hers%d" % os.getpid()  # among what the cases type, and the person, and nowhere else

    def say(self, case, what, good, *there):
        line = {"case": str(case), "what": what, "ok": bool(good), "at": round(time.time() - self.began, 2)}
        print(json.dumps(line if good else dict(line, there=repr(there)[:1500]), ensure_ascii=False), flush=True)

    def can(self, *abilities):
        return all(each in self.adapter.can for each in abilities)

    def end(self, call, *args, **more):
        """How a call comes to its end: done, the word of its no, or no answer."""
        try:
            reply, ok = call(*args, **more)
        except self.sent.NoAnswer:
            return "no answer"
        if ok is True:
            return "done" if "error" not in reply else repr(reply)
        return reply["error"]["kind"] if ok is False and list(reply) == ["error"] and isinstance(reply["error"]["message"], str) else repr((reply, ok))

    def get(self, id):
        return self.adapter.get(id)[0]

    def state(self, id, wanted=None):
        """What the agent says, or that it is [wanted]: a word takes a moment to come through."""
        state = lambda: (self.get(id).get("status") or {}).get("state")
        return until(lambda: state() == wanted, 3) if wanted else state()

    def front(self, id):
        return (self.get(id).get("foreground") or {}).get("name")

    def list(self):
        """The records of all sessions by their addresses."""
        return {each["address"]: each for each in self.adapter.list()[0]["terminals"]}

    def calls(self, id):
        """All that can be asked of one session, by name. That a terminal is quiet is ready-made where a system cannot tell."""
        calls = {"get": ()}
        for ability, more in (("read", {"read": (), "read more": (50,)}), ("type", {"keys": (["a"],), "paste": ("words",)}), ("kill", {"kill": ()}),
                              ("label", {"label": ("yorahm.word", "x")}), ("remove", {"remove": ()})):
            calls.update(more if self.can(ability) else {})
        if type(self.adapter).quiet is not self.sent.System.quiet:
            calls["quiet"] = ()
        return {name: (getattr(self.adapter, name.split()[0]), (id,) + args) for name, args in calls.items()}

    # --- is it there, does it answer

    def case_1(self):
        said = self.adapter.here()
        self.say(1, "it is there: a version, and that it runs", said[1] and said[0]["running"] is True and re.match(r"\d", said[0]["version"]), said)
        with self.bench.away():
            said = self.end(self.adapter.here)
        self.say(1, "only its folder is left - not_here", said == "not_here", said)
        self.say(1, "what it can is what is known to be asked for", self.adapter.can and set(self.adapter.can) <= ABILITIES and self.adapter.name and self.adapter.tested, self.adapter.can)

    def case_3(self):
        """An empty list, or a no that nobody has given, would take from the phone what it shows."""
        one = self.bench.open("one")
        calls = dict(self.calls(one), here=(self.adapter.here, ()), list=(self.adapter.list, ()), **({"start": (self.adapter.start, ("new", WORK))} if self.can("start") else {}))
        looks = {name: calls[name] for name in ("here", "list", "get", "read", "read more") if name in calls}
        limits = self.adapter.LOOK, self.adapter.TYPE, self.adapter.END
        self.say(3, "so long a call may take: 5 s to look, 20 to type, 30 to start or end", limits == (5, 20, 30), limits)
        if not self.bench.lab:
            self.adapter.LOOK, self.adapter.TYPE, self.adapter.END = 0.3, 0.5, 0.7
        may = {"keys": self.adapter.TYPE, "paste": self.adapter.TYPE, "quiet": self.adapter.TYPE + self.adapter.LOOK}
        may.update({name: self.adapter.END for name in ("start", "kill", "read more")})
        ends = {}

        def ask(name):
            began = time.time()
            ends[name] = self.end(calls[name][0], *calls[name][1]), time.time() - began < may.get(name, self.adapter.LOOK) + 2
        with self.bench.silent():
            threads = [threading.Thread(target=ask, args=(name,)) for name in calls]
            for each in threads:
                each.start()
            for each in threads:
                each.join()
        self.say(3, "it is silent - no answer from any call, and that in time", set(ends.values()) == {("no answer", True)} and len(ends) == len(calls), ends)
        self.adapter.LOOK, self.adapter.TYPE, self.adapter.END = limits
        new_word = '{"error": {"kind": "a_new_word", "message": "x"}}'
        odd = '{"terminals": 1, "sessions": 1, "result": {"terminals": 1}, "version": 1, "state": 1, "text": 1}'
        good = '{"address": "t5", "state": "live", "text": "x", "version": "1", "sessions": [], "result": {"terminals": []}}'
        for said, code in (("Segmentation fault", 139), ("Segmentation fault", 0), ("", 0), ("", 1), ("[1, 2]", 0), ("null", 0), ("{}", 0),
                           ('{"state": "li', 0), ('{"error": 7}', 1), (odd, 0), (new_word, 1), (good, 139)):
            if said == good and not self.bench.exits:
                continue
            with self.bench.says(said, code):
                # That hc says nothing much of a key, a word or an end is no wonder. Nothing that can be read is.
                ends = {name: self.end(call, *args) for name, (call, args) in (calls if said in (new_word, "Segmentation fault", "") else looks).items()}
            self.say(3, "it says 「%s」%s - no answer" % (said, " and that it failed" * bool(code)), set(ends.values()) == {"no answer"}, ends)
        self.bench.close(one)

    def case_4(self):
        one, other = self.bench.open("one"), self.bench.open("other")
        until(lambda: all(each.get("foreground") for each in self.list().values()))
        before = self.list()
        self.bench.mute(one, True)
        began = time.time()
        told = self.list()
        self.say(4, "one session's own program is silent - it is listed as unknown after a second, and the other as it is", set(told) == {one, other} and
                 told[one].get("status") == {"state": "unknown"} and told[other] == before[other] and time.time() - began < 2, told)
        usual, self.adapter.LOOK = self.adapter.LOOK, self.adapter.LOOK if self.bench.lab else 0.5
        how = self.end(self.adapter.get, one)
        self.adapter.LOOK = usual
        self.say(4, "asked for alone it gives no answer", how == "no answer", how)
        self.bench.mute(one, False)
        self.say(4, "it speaks again - as before", self.list() == before, self.list(), before)
        for each in (one, other):
            self.bench.close(each)

    # --- what it tells while the phone listens, where it has no stream of its own

    def phones(self):
        """One with the app open, and one with the app closed."""
        return Phone(self.helpers, self.bench), Phone(self.helpers, self.bench, back=True)

    def case_2(self):
        one = self.bench.open("one")
        about = {"system": self.adapter.name, "can": self.adapter.can}
        with self.bench.off():
            said = self.adapter.here(), self.adapter.list()
            self.say(2, "it is there and does not run - it says so, and that there are no sessions", said == (({"running": False}, True), ({"terminals": []}, True)), said)
            phones = self.phones()
            said = [each.heard() for each in phones]
            self.say(2, "the first line - that it does not run, no session, and nothing of a version that nobody knows", said == [[dict(about, running=False, terminals=[])]] * 2, said)
        said, wanted = [each.heard() for each in phones], dict(about, running=True, version=self.adapter.here()[0]["version"], terminals=self.adapter.list()[0]["terminals"])
        self.say(2, "it runs - all of them in a new list", said == [[wanted]] * 2 and [each["address"] for each in wanted["terminals"]] == [one], said, wanted)
        with self.bench.off():
            said = [each.heard() for each in phones]
            self.say(2, "it does not run any more - they are gone with it, and the stream goes on", said == [[dict(about, running=False, terminals=[])]] * 2, said)
            with self.bench.away():
                said = [each.heard(0) for each in phones] + [each.ended.is_set() for each in phones]
            self.say(2, "it is taken off the machine - it does not run, and that is told already", said == [[], [], False, False], said)
        for each in phones:
            each.close()
        self.bench.close(one)

    def case_stream(self):
        a = Agent(self.bench)
        self.state(a.id, "idle")
        open_, closed = phones = self.phones()
        said = [each.heard() for each in phones]
        self.say("stream", "the first line - who speaks, and all its sessions", all(len(each) == 1 and each[0]["system"] == self.adapter.name and each[0]["terminals"] == self.adapter.list()[0]["terminals"] for each in said), said)
        steps = (("it begins to work", dict(state="working"), "working", True), ("progress", dict(state="working", msg="reading"), "working", False),
                 ("it asks something", dict(state="blocked", kind="question", msg="Which?"), "blocked", True), ("it is answered", dict(state="working"), "working", True),
                 ("an answer is there, and its work goes on", dict(state="working", msg="1 shell still running"), "done", True), ("that work has ended, by somebody's hand", dict(state="done"), "done", False),
                 ("somebody has looked", dict(state="idle"), "idle", True))
        for what, word, state, wakes in steps:
            a.do("say", **word)
            said = open_.heard(), closed.heard(int(wakes))
            self.say("stream", "%s - told, and with the app closed %s" % (what, "as well" if wakes else "not"), said == ([(a.id, state)], [(a.id, state)] * wakes), said)
        time.sleep(1)
        said = [each.heard(0) for each in phones]
        self.say("stream", "nothing happens - nothing is told", said == [[], []], said)
        two = self.bench.open("two")
        said = [each.heard() for each in phones]
        self.say("stream", "a new session, of a shell - told", all(each[-1:] == [(two, None)] and {id for id, _ in each} == {two} for each in said), said)
        self.bench.close(two)
        said = [each.heard() for each in phones]
        self.say("stream", "it is over - told", [each[-1:] for each in said] == [[(two, "gone")]] * 2 and len(said[1]) == 1, said)  # its shell may go first
        self.bench.mute(a.id, True)
        said = open_.heard(), closed.heard(0)
        self.say("stream", "nobody knows what it does - told, but no news for a phone in a pocket", said == ([(a.id, "unknown")], []), said)
        a.do("say", state="done")
        self.bench.mute(a.id, False)
        said = open_.heard(), closed.heard()
        self.say("stream", "it is known again, and has gone on meanwhile - told", (said[0][-1:], said[1]) == ([(a.id, "done")], [(a.id, "done")]), said)
        for each in phones:
            each.close()
        a.close()
        self.case_matters()

    def case_matters(self):
        """Not every system has a number for each stop. By the phone's rule that number alone says which one it is."""
        def session(state, turn=None, ended=False):
            status = {} if state == "left out" else {"status": state and {"state": state}}
            return dict(status, address="s.1", state="finished" if ended else "live", **({} if turn is None else {"turn": turn}))
        for last, now, wakes in ((("done", 5), ("done", 5), False), (("done", 5), ("done", 6), True), (("done", 5), ("background", 5), False), (("background", 5), ("done", 6), True),
                                 (("blocked", 5), ("blocked", 6), True), (("blocked", 6), ("blocked", 5), False), (("blocked", 5), ("done", 5), True), (("working", 5), ("working", 6), False),
                                 (("idle", 5), ("idle", 6), False), (("done", 5), ("idle", 5), True), (("done", 5), ("unknown", 9), False), (("done", 5), ("left out",), False),
                                 (("unknown",), ("done", 5), True), (("left out",), ("unknown",), False), (("done",), ("done", 5), True), (("done", 5), ("done",), False), (("done", 5), (None,), True),
                                 ((None,), (None,), False), (("done", 5), ("done", 5, True), True), ((None,), (None, None, True), True)):
            said = self.sent.matters(session(*now), session(*last))
            self.say("stream", "from %s to %s - %s" % (last, now, "it wakes the phone" if wakes else "no news"), said is wakes, said)

    def case_32(self):
        a = Agent(self.bench)
        phones = self.phones()
        for each in phones:
            each.heard()
        usual, self.adapter.LOOK = self.adapter.LOOK, self.adapter.LOOK if self.bench.lab else 0.5
        for each in phones:
            each.system.LOOK = self.adapter.LOOK
        with self.bench.silent():
            ended = [each.ended.wait(self.adapter.LOOK + 3) and each.end for each in phones]
        self.adapter.LOOK = usual
        said = [each.heard(0) for each in phones]
        self.say(32, "it falls silent - the stream ends, and tells of no session that it is gone", ended == ["NoAnswer"] * 2 and said == [[], []], ended, said)
        a.close()

    # --- its sessions, and what is told of them

    def odd(self, record):
        """What the phone could not read in a record, or would take for something else than it is."""
        front, status = record.get("foreground"), record.get("status")
        wrong = [field for field, value in record.items() if not isinstance(value, FIELDS.get(field, ())) or value == ""]
        wrong += [field for field, good in (
            ("address", re.fullmatch("[a-z0-9][a-z0-9._-]{0,31}", record["address"]) and record["address"].startswith(self.adapter.letter + "." * bool(self.adapter.letter))),
            ("state", record["state"] in ("live", "finished")),
            ("foreground", not front or [type(front.get(each)) for each in ("name", "pid", "argv")] == [str, int, list]),
            ("status", not status or status["state"] in self.sent.STATES + ("unknown",)),
            ("created_ms", "created_ms" not in record or 0 <= time.time() - record["created_ms"] / 1000.0 < 600)) if not good]
        return wrong

    def case_5(self):
        said = self.adapter.list()
        self.say(5, "no session - an empty list", said == ({"terminals": []}, True), said)
        shell, rests, works = self.bench.open("shell"), Agent(self.bench), Agent(self.bench)
        works.do("work")
        works.do("say", id="task/1")
        rests.do("title", words="Fix the login page")
        self.state(works.id, "working"), self.state(rests.id, "idle")
        until(lambda: self.get(rests.id).get("title", "") is not None)
        told = self.list()
        self.say(5, "a shell, an agent at rest and one at work - these three", set(told) == {shell, rests.id, works.id}, told)
        self.say(5, "each record has the form that the phone reads", not any(map(self.odd, told.values())), {id: self.odd(each) for id, each in told.items()}, told)
        self.say(5, "the state of each - null for the shell, idle, working", told[shell].get("status", 0) is None and [told[each.id]["status"]["state"] for each in (rests, works)] == ["idle", "working"], told)
        fronts = [(told[id]["foreground"]["name"], told[id]["foreground"]["pid"]) for id in (rests.id, works.id)]
        self.say(5, "who is in front - each agent, by its name and number, and the shell", fronts == [("claude", rests.pid), ("claude", works.pid)] and told[shell]["foreground"]["name"] in self.sent.SHELLS, told)
        one, facts = told[rests.id], {id: self.bench.facts(id) for id in told}
        self.say(5, "its name, its folder, and how large it is", (one["name"], one["cwd"]) == (rests.name, WORK) and one["rows"] > 20 and one["cols"] > 60, one)
        wrong = {(id, name): (value, told[id].get(name, "left out")) for id in told for name, value in facts[id].items() if told[id].get(name, "left out") != value}
        self.say(5, "all else that the system knows of each is told as it knows it - a title, which stop it is and since when, the pieces of its work", not wrong and facts, wrong, facts)
        self.say(5, "nothing has happened - every word is the same again, of one alone too", self.list() == told and self.get(rests.id) == one, self.list(), self.get(rests.id), told)
        if "title" in one:
            self.say(5, "its title, and null where there is none", (one["title"], told[shell]["title"]) == ("Fix the login page", None), told)
        for id in told:
            self.bench.close(id)

    def case_6(self):
        ended = self.bench.open("ended")
        self.bench.person(ended, "exit\r")
        until(lambda: self.adapter.get(ended)[0].get("state") != "live")
        for id, what in ((self.adapter.letter + "." * bool(self.adapter.letter) + "t999", "an id that nobody has"), ("../../etc", "no id at all")):
            ends = {name: self.end(call, *args) for name, (call, args) in self.calls(id).items()}
            self.say(6, "%s - gone, whatever is asked of it" % what, set(ends.values()) == {"gone"}, ends)
        ends = {name: self.end(call, *args) for name, (call, args) in self.calls(ended).items() if name in ("keys", "paste", "quiet", "kill")}
        self.say(6, "one that has ended - gone, whatever is typed there, and for kill too", set(ends.values()) == {"gone"}, ends)
        if self.can("remove"):
            self.adapter.remove(ended)

    def case_7(self):
        """hc's own word for who is in front is the one who leads there, and late."""
        a = Agent(self.bench)
        told = self.get(a.id)
        self.say(7, "an agent has only just begun - it is in front at once", told["foreground"]["name"] == "claude", told)
        a.close()
        a = Agent(self.bench, script="sleep 60 &\n" + Agent.SCRIPT)  # what a script has in the background is in the group in front too
        self.state(a.id, "idle")
        told = self.get(a.id)
        self.say(7, "a script has started the agent - the agent is in front, and its word counts", (told["foreground"]["name"], told["foreground"]["pid"], self.state(a.id)) == ("claude", a.pid, "idle"), told)
        os.kill(a.pid, signal.SIGKILL)
        until(lambda: self.front(a.id) != "claude")
        told = self.get(a.id)
        self.say(7, "it is killed and its script goes on - nobody is there who has a state", told["foreground"]["name"] in self.sent.SHELLS and told["status"] is None, told)
        a.close()
        for how, settings in (("npm's launcher has started it, which is no shell", {"around": AROUND + "node waits"}), ("a script has, with a pipe for its input", {"script": "true | %s\nsleep 60\n"}),
                              ("a script has, and its output goes into a file", {"script": Agent.SCRIPT, "aside": True, "name": "agy", "app": "antigravity"}),
                              ("a script has, and what goes wrong is told to another program", {"script": "%s 2> >(cat)\nsleep 60\n"}),
                              ("a script has, and it hides what it has open", {"script": Agent.SCRIPT, "hides": True, "name": "codex", "app": "codex"})):
            a = Agent(self.bench, **settings)
            until(lambda: self.state(a.id) == "idle" and self.front(a.id) == settings.get("name", "claude"))
            told = self.get(a.id)
            self.say(7, "%s - the agent is in front, and its word counts" % how, (told["foreground"], told["status"]["state"]) == ({"name": settings.get("name", "claude"), "pid": a.pid, "argv": a.argv}, "idle"), told, a.argv)
            a.close()
        a = Agent(self.bench, script=Agent.SCRIPT, name="opencode", app="opencode")
        self.state(a.id, "idle")
        told = self.get(a.id)
        self.say(7, "a script has started one that nobody here knows - its word counts too", told["status"] == {"app": "opencode", "state": "idle"} and self.sent.agent_of(told) is None, told)
        a.close()
        shell = self.bench.open("shell")
        with open(os.path.join(OUT, "tells.sh"), "w") as f:
            f.write("printf '\\033]7501;state=working:app=build\\033\\\\'\nsleep 0.1\nsleep 60\n")
        self.bench.person(shell, "bash %s\r" % os.path.join(OUT, "tells.sh"))
        self.say(7, "a script says itself what it does - that counts, whatever it has started since", self.state(shell, "working") and [time.sleep(0.2), self.state(shell)][1] == "working", self.get(shell))
        self.bench.close(shell)

    def case_helpers(self):
        """An agent that another program has at work gets none of what is typed there."""
        for over, hides, app, what in (("pipes", False, "mytool", "over pipes"), ("sockets", False, "mytool", "over node's pipes, which are sockets, and it has opened the terminal too"),
                                       ("output", False, "mytool", "and takes its answer from a pipe"), ("files", False, "mytool", "in the background"),
                                       ("pipes", True, "mytool", "over pipes, and it hides that"), ("pipes", True, None, "over pipes, and it hides that; nobody has reported a state")):
            a = Agent(self.bench, name="mytool", app=app, helper="codex", over=over, hides=hides)
            its = until(lambda: next((pid for pid, (name, *_) in self.sent.group_of(os.getpgid(a.pid)).items() if name == "codex"), None))
            until(lambda: self.sent.files_of(its) is None if hides else over != "sockets" or "/dev/tty" in self.sent.files_of(its))  # it has its name before all that
            until(lambda: "status" in self.get(a.id) or not app)
            told = self.get(a.id)
            self.say("helpers", "a program that is no agent has one at work %s - it is in front itself, with its own word" % what,
                     (told["foreground"]["name"], told["foreground"]["pid"], (told.get("status") or {}).get("app")) == ("mytool", a.pid, app) and self.sent.agent_of(told) is None, told)
            a.close()
        shell = self.bench.open("pipe")
        self.bench.person(shell, "true | (exec -a codex %s -c 'import ctypes, time; ctypes.CDLL(None).prctl(15, b\"codex\"); time.sleep(60)') | tail -f /dev/null\r" % PYTHON)
        its = until(lambda: next((pid for pid, (name, *_) in self.sent.front_of(self.get(shell)["foreground"]["pid"])[1].items() if name == "codex"), None))
        told = self.get(shell)
        self.say("helpers", "a pipe has one at work, and what stood before it has ended - it is what follows that is in front", its and (told.get("foreground") or {}).get("name") == "tail", its, told)
        self.bench.close(shell)
        a = Agent(self.bench, script=Agent.SCRIPT, helper="codex")
        until(lambda: any(name == "codex" for name, *_ in self.sent.group_of(os.getpgid(a.pid)).values()))
        told = self.get(a.id)
        self.say("helpers", "an agent has another one at work, which has the terminal too - the one that began first is in front", told["foreground"]["name"] == "claude" and self.state(a.id, "idle"), told)
        a.close()
        # Neither of these can be had for the asking. The numbers have begun anew after the agent's.
        own = self.sent.stat_of, self.sent.group_of, self.sent.files_of
        for what, group in (("began in the same moment - the one that has started the other", {8: ("sh", "9", "5", "5", "70"), 7: ("codex", "8", "5", "5", "70")}),
                            ("has lost what started it - the one that began first", {7: ("codex", "1", "5", "5", "90")})):
            group.update({9: ("claude", "5", "5", "5", "70"), 5: ("sh", "1", "5", "5", "60")})
            self.sent.stat_of, self.sent.group_of, self.sent.files_of = group.get, lambda leader: group, lambda pid: None
            first = self.sent.in_front(5)
            self.sent.stat_of, self.sent.group_of, self.sent.files_of = own
            self.say("helpers", "the other agent " + what, first["pid"] == 9, first)
        ended = subprocess.Popen(["true"])
        self.say("helpers", "one that has ended is nobody any more, though none has asked yet how it did", until(lambda: self.sent.stat_of(ended.pid) is None) and os.path.exists("/proc/%d" % ended.pid), self.sent.stat_of(ended.pid))
        ended.wait()

    def case_elsewhere(self):
        """The agent has a terminal of its own, inside of another program or on another machine. Who that is nobody sees from here, only what it
        reports. In front is that program, or the script that has started it, which would be there without any agent too."""
        runs = lambda: (self.sent.agent_of(self.get(a.id)), self.state(a.id))
        for around, what in (("sudo hides", "one that hides what it has open, as sudo"), ("bwrap parts", "a sandbox, in a session of its own")):
            a = Agent(self.bench, around=AROUND + around, script=Agent.SCRIPT)
            self.say("elsewhere", "a script has an agent inside of %s - it is the one that runs there, and its word counts" % what, until(lambda: runs() == ("claude", "idle"), 2), self.get(a.id))
            # By what a container says itself it has only just started (lxcfs). When its programs began goes by the machine that it is on.
            self.sent.open = lambda path, *how, **more: io.BytesIO(b"0.00 0.00\n") if path == "/proc/uptime" else open(path, *how, **more)
            told = runs()
            del self.sent.open
            self.say("elsewhere", "the same in a container", told == ("claude", "idle"), told)
            a.close()
        ended = "printf '\\033]7501;state=idle:app=codex\\033\\\\\\033]7501;state=clear\\033\\\\'\nsleep 0.1\n"
        other = self.bench.open("other")
        for around, before, what in (("ssh connects", "", "on another machine, as by ssh"), ("bwrap parts", ended, "in a sandbox, where another one has ended before")):
            a = Agent(self.bench, around=AROUND + around, script=before + Agent.SCRIPT, name="codex", app="codex", trust=True)
            began = a.log("terminal")[0]["at"] * 1000 - 1
            self.say("elsewhere", "a script has an agent %s, and before any word of its own it asks whether to trust the folder - it is the one that runs there, and that counts" % what,
                     until(lambda: runs() == ("codex", "blocked"), 2) and self.get(a.id)["status"]["id"] == "startup/trust", self.get(a.id))
            told = self.get(a.id)
            self.say("elsewhere", "since when it asks is told only if that is known", told.get("status_ms", began) and told.get("status_ms", began) >= began, told, began)
            self.say("elsewhere", "and it is in the list with all others", self.list() == {id: self.get(id) for id in (other, a.id)}, self.list())
            a.close()
        self.bench.close(other)
        a = Agent(self.bench, around=AROUND + "script passes", script="while :; do %s; sleep 2; done\n")
        b = Agent(self.bench, around=AROUND + "ssh connects", script="while :; do %s; sleep 2; done\n")
        ways = (a, "in another terminal, as by script"), (b, "on another machine, as by ssh")
        for a, what in ways:
            self.say("elsewhere", "a script has an agent %s - it is the one that runs there, and its word counts" % what, until(lambda: runs() == ("claude", "idle")), self.get(a.id))
        for a, _ in ways:
            os.kill(a.pid, signal.SIGKILL)
        for a, what in ways:
            self.say("elsewhere", "the one %s is gone without a word, and its script goes on - nobody is there who has a state" % what,
                     until(lambda: self.get(a.id).get("status", 0) is None, 1.8) and self.front(a.id) in self.sent.SHELLS, self.get(a.id))
        for a, what in ways:
            self.say("elsewhere", "the script starts the one %s anew, and it says the same again - it counts again" % what, until(lambda: len(a.log("terminal")) == 2 and runs() == ("claude", "idle")), self.get(a.id))
        b.close()
        a = ways[0][0]
        a.do("ask", title="Which color?", rows=["Red", "Blue"])
        self.say("elsewhere", "it asks something - blocked, and what it asks", self.state(a.id, "blocked") and (runs()[0], self.get(a.id)["status"]["kind"], self.get(a.id)["status"]["msg"]) == ("claude", "question", "Which color?"), self.get(a.id))
        if self.can("type"):
            self.adapter.quiet(a.id)
            how = self.end(self.adapter.keys, a.id, ["2"])
            self.say("elsewhere", "the answer gets there", how == "done" and until(lambda: a.log("answer")) and a.log("answer")[0]["answer"] == 2 and self.state(a.id, "done"), how, a.log("key", "answer"))
        a.close()
        # In which hundredth of a second a program began is all that Linux tells, and a word can come before it in the same one.
        own = self.sent.front_of, self.sent.files_of
        self.sent.front_of, self.sent.files_of = lambda pid: (5, {5: ("sh", "1", "5", "5", "6000"), 9: ("sleep", "5", "5", "5", "7000")}), lambda pid: "0 /dev/pts/1\n"
        there = [self.sent.still_there(5, (time.time() - time.clock_gettime(7) + began) * 1000) for began in (69.995, 70.005, 70.015)]
        self.sent.front_of, self.sent.files_of = own
        self.say("elsewhere", "what a script goes on with has not said what was said in the same moment before it began", there == [False, False, True], there)

    def case_gone(self):
        """Something else is in front, where an agent was, or around it."""
        a = Agent(self.bench, command="true | %s")
        told = self.get(a.id)
        self.say(7, "it stands behind a pipe, and what stood before that has ended", told.get("foreground", {}).get("name") == "claude" and self.state(a.id, "idle"), told)
        a.close()
        a = Agent(self.bench)
        os.kill(a.pid, signal.SIGKILL)
        until(lambda: self.front(a.id) in self.sent.SHELLS)
        time.sleep(0.7)  # hc sees that half a second later
        for line, name, what in (("sleep 60", "sleep", "another program is in its place - that one, and nothing is said of a state"), ("true | sleep 60", "sleep", "one behind a pipe, and what stood before that has ended - the one that is left")):
            self.bench.person(a.id, line + "\r")
            until(lambda: [self.front(a.id), time.sleep(0.1), self.front(a.id)] == [name, None, name])  # nobody is there for a moment as they change
            told = self.get(a.id)
            self.say(7, what, self.front(a.id) == name and "status" not in told, told)
            self.bench.person(a.id, "\x03")
            until(lambda: self.front(a.id) in self.sent.SHELLS)
        a.close()
        real = "tmux -L contract -f /dev/null new-session"
        for around in ["%s'tmux: client' swallows" % AROUND] + [real] * bool(self.bench.lab and shutil.which("tmux")):
            a = Agent(self.bench, around=around)
            until(lambda: "tmux" in str(self.front(a.id)))
            told = self.get(a.id)
            self.say(7, "it runs inside %s - that is in front, and nothing is said of a state" % ("tmux" if around == real else "another terminal"), "tmux" in told["foreground"]["name"] and "status" not in told, told)
            a.close()
        if self.bench.lab and shutil.which("tmux"):
            subprocess.call(["tmux", "-L", "contract", "kill-server"], stderr=subprocess.DEVNULL)

    def case_36(self):
        a = Agent(self.bench)
        a.do("say", state="blocked", kind="permission")
        self.say(36, "it asks something itself - blocked, and no piece of its work", self.state(a.id, "blocked") and "id" not in self.get(a.id)["status"], self.get(a.id))
        first = self.get(a.id)
        for says, words, state, what in (("working", "1 shell still running", "background", "an answer is finished, and a command of the agent's runs on"),
                                         ("working", "1 shell still running it", "working", "any other word of one that works"),
                                         ("idle", "1 shell still running", "idle", "the same words of one that does not work")):
            a.do("say", state=says, msg=words)
            self.say(36, "%s - %s" % (what, state), until(lambda: [self.get(a.id)["status"].get(each) for each in ("state", "msg")] == [state, words], 3), self.get(a.id))
        a.do("say", state="working")
        a.do("say", state="blocked", kind="permission")
        self.state(a.id, "blocked")
        again = self.get(a.id)
        if "turn" in first:
            self.say(36, "it asks again - another stop, by its number and since when", again["turn"] > first["turn"] and again["status_ms"] > first["status_ms"], first, again)
        a.do("say", state="working")
        self.state(a.id, "working")
        a.do("say", state="blocked", id="task/2")
        time.sleep(0.1)
        self.say(36, "a piece of its work asks something while it works itself - its own word counts", self.get(a.id)["status"]["state"] == "working" and "id" not in self.get(a.id)["status"], self.get(a.id))
        a.do("say", state="clear")
        a.do("say", state="blocked", id="startup/trust", kind="permission", app="codex")
        self.say(36, "it asks for trust before its first word, as Codex does - blocked, and which piece of its work says so",
                 self.state(a.id, "blocked") and [self.get(a.id)["status"].get(each) for each in ("kind", "id")] == ["permission", "startup/trust"], self.get(a.id))
        a.do("say", state="thinking")
        time.sleep(0.1)
        self.say(36, "what is no state is not told as one", not self.odd(self.get(a.id)), self.get(a.id))
        a.do("say", state="clear")
        until(lambda: "status" not in self.get(a.id))
        a.do("say", state="working", id="task/1")
        time.sleep(0.1)
        self.say(36, "only a piece of its work has a state - nobody knows its own", "status" not in self.get(a.id), self.get(a.id))
        a.close()

    # --- what is typed

    def case_keys(self):
        kinds = ("", {}), (", for a program that wants the other arrows", {"arrows": True}), (", for one that wants the newer form", {"newer": True})
        for what, a in [(what, Agent(self.bench, **settings)) for what, settings in kinds]:
            self.adapter.quiet(a.id)
            said = self.end(self.adapter.keys, a.id, NAMES), a.got("key")
            self.say("keys", "each arrives as itself, in their order%s" % what, said == ("done", NAMES), said)
            times = [each["at"] for each in a.log("bytes")]
            gaps = sorted(b - a for a, b in zip(times, times[1:]))
            self.say("keys", "and some hundredths of a second apart: in one piece esc and a letter are another key%s" % what, gaps[len(gaps) // 2] > 0.015, times)
            a.close()
        a = Agent(self.bench)
        self.adapter.quiet(a.id)
        looked = []
        said = self.end(self.adapter.keys, a.id, ["x"], still=lambda: looked.append(1)), a.got("key"), looked
        self.say("keys", "the last look says no - changed, and none is typed", said == ("changed", [], [1]), said)
        said = self.end(self.adapter.keys, a.id, ["x"], still=lambda: True), a.got("key")
        self.say("keys", "it says yes - typed", said == ("done", ["x"]), said)
        said = self.end(self.adapter.keys, a.id, ["y", "no such key"]), a.got("key")
        self.say("keys", "a key that it does not know - cannot, and none of them is typed", said == ("cannot", ["x"]), said)
        many = list(self.typed) + ["down"] * 40
        said = self.end(self.adapter.keys, a.id, many), a.got("key")
        self.say("keys", "forty at once take more than a second - done", said == ("done", ["x"] + many), said)
        a.close()

    def case_18(self):
        a = Agent(self.bench)
        for words, typed, what in (
                ("first line  with two blanks\n\n  a third,\twith a tab: 한글도 된다 " + self.typed,) * 2 + ("several lines - one paste of these very words, and no Enter",),
                ("one\x1b[201~\r2\x1b[200~two\x03\x15 three\x9b201~\r\nfour\x7f", "one[201~\n2[200~two three201~\nfour", "they hold the end of a paste, an Enter and other keys - one paste, and no key"),
                ("<%s>" % "".join(map(chr, list(range(32)) + list(range(127, 160)))), "<\t\n\n>", "every letter that is none - only tabs and line ends are left"),
                ("\n".join("line %d of many, 줄" % i for i in range(5000)),) * 2 + ("a hundred kilobytes - whole",)):
            n = len(a.log("paste", "key"))
            said = self.end(self.adapter.paste, a.id, words)
            until(lambda: a.log("paste")[n:])
            self.say(18, what, said == "done" and a.got("paste", "key", "message")[n:] == [typed], said, a.got("paste", "key", "message")[n:])
        n = len(a.got("paste", "key"))
        said = self.end(self.adapter.paste, a.id, "no", still=lambda: False), a.got("paste", "key")[n:]
        self.say(18, "the last look says no - changed, and nothing is typed", said == ("changed", []), said)
        self.say(18, "the terminal has kept its size all the while", not a.log("resized"), a.log("resized"))
        a.close()
        a = Agent(self.bench, pastes=False)
        said = self.end(self.adapter.paste, a.id, "two\nlines"), a.got("bytes")
        self.say(18, "several lines for a program that takes no pastes - cannot, and nothing is typed", said == ("cannot", []), said)
        said = self.end(self.adapter.paste, a.id, "한 줄 ls"), "".join(" " if key == "space" else key for key in a.got("key"))
        self.say(18, "one line for it - typed as it is", said == ("done", "한 줄 ls"), said)
        a.close()

    def case_quiet(self):
        """Whoever cannot tell says at once that it is quiet: then nobody waits, and nobody is told that somebody is there."""
        a, hold = Agent(self.bench), self.bench.hold
        soon = max(0.4, hold * 0.7)

        def took(call, *args):
            began = time.time()
            return self.end(call, *args), time.time() - began
        time.sleep(hold)
        how, time_ = took(self.adapter.quiet, a.id)
        self.say("quiet", "nobody types there - at once, and nothing is typed for it", how == "done" and time_ < soon and not a.got("bytes"), how, time_, a.got("bytes"))
        self.adapter.paste(a.id, "words of the phone")
        self.adapter.keys(a.id, ["enter"])
        how, time_ = took(self.adapter.quiet, a.id)
        self.say("quiet", "the phone has just typed there - at once, for that is nobody", how == "done" and time_ < soon and until(lambda: a.log("message")), how, time_)
        if hold:
            self.bench.person(a.id, "x")
            how, time_ = took(self.adapter.quiet, a.id)
            self.say("quiet", "somebody has - once she has stopped for %.1f s" % hold, how == "done" and hold - 0.2 < time_ < hold + 2, how, time_)
            keys = a.got("key")
            self.bench.person(a.id, "y")
            how = self.end(self.adapter.keys, a.id, ["z"])
            self.say("quiet", "she has, since the last look - a key waits and comes late, so no answer: nobody knows what it has met", how == "no answer" and a.got("key") == keys + ["y", "z"], how, a.got("key"))
            usual, goes_on = self.adapter.TYPE, [True]

            def types():
                while goes_on:
                    self.bench.person(a.id, ".")
                    time.sleep(hold / 4)
            self.adapter.TYPE = usual if self.bench.lab else 1.5 * hold
            her = threading.Thread(target=types)
            her.start()
            until(lambda: a.log("key")[-1]["key"] == ".")
            how, time_ = took(self.adapter.quiet, a.id)
            goes_on.clear()
            her.join()
            self.say("quiet", "she types on and on - busy, once the time is up", how == "busy" and time_ > self.adapter.TYPE - 0.1, how, time_)
            self.adapter.TYPE = usual
        a.close()

    # --- what stands on the screen

    def rows(self, id, what="text"):
        return self.adapter.read(id)[0][what].split("\n")

    def case_read(self):
        a = Agent(self.bench)
        a.do("suggest", words="run the tests again")
        until(lambda: EMPTY + "run the tests again" in self.rows(a.id))
        rows = self.rows(a.id)
        self.say("read", "each row as it stands there, the last one at the foot", rows[-1] == "  ? for shortcuts" and rows[-3] == EMPTY + "run the tests again" and len(rows) == self.get(a.id)["rows"], rows[-9:])
        if "solid" in self.adapter.read(a.id)[0]:
            solid = self.rows(a.id, "solid")
            self.say("read", "what is only suggested is blank in it: the grey letters, and the first one, which has the cursor on it", len(solid) == len(rows) and solid[-3].strip() == EMPTY.strip(), solid[-9:])
            for words, cursor, what in (("half a sentence", 15, "words of somebody's stand in it as they are, and the cursor behind them is no letter"),
                                        ("x", 0, "so does a letter alone, with the cursor on it and grey ones only in the next row"), ("한글 xy", 3, "and one among others")):
                a.do("suggest", words="")
                a.do("put", at=cursor)
                self.bench.person(a.id, "\x15" + words)
                until(lambda: self.rows(a.id)[-3] == EMPTY + words)
                rows, solid = self.rows(a.id)[-3], self.rows(a.id, "solid")[-3]
                self.say("read", what, rows == solid == EMPTY + words, rows, solid)
        a.close()
        shell = self.bench.open("shell")
        self.bench.person(shell, "seq -f 'line %g' 300; printf 'a  b\\t한글\\nthe \\nend\\n'\r")
        until(lambda: "end" in self.rows(shell) and self.rows(shell)[-1].endswith("$"))  # by then the next prompt is there
        rows, more = self.rows(shell), self.adapter.read(shell, 50)[0]["text"].split("\n")
        self.say("read", "a shell - what stands there, no blanks at the ends, and so many lines over it", rows[-4:-1] == ["a  b\t한글".expandtabs(), "the", "end"] and
                 more[50:] == rows and more[0].startswith("line "), rows[-9:], more[:3], len(more))
        size, letter = self.get(shell), "e" + "\u0301" * 10
        with open(os.path.join(OUT, "much"), "w", encoding="utf-8") as f:
            f.write("\n".join([letter * size["cols"]] * (size["rows"] - 2)))
        self.bench.person(shell, "clear; cat %s; echo; echo all\r" % os.path.join(OUT, "much"))  # "end" stands there from before
        until(lambda: "all" in self.rows(shell), 20)
        rows = self.rows(shell)
        self.say("read", "half a megabyte of it - all of that too", rows.count(letter * size["cols"]) == size["rows"] - 2 and "all" in rows, [len(each) for each in rows])
        self.bench.close(shell)

    # --- starting and ending

    def case_28(self):
        """Not everywhere is a name for one session only. Here it is, and has small letters."""
        folder, where, other = os.path.join(HOME, "한글 folder"), os.path.join(OUT, "where"), self.bench.open("other")
        os.makedirs(folder)
        os.environ["HC_TERMINAL_ID"] = other  # as if it was asked from in there
        said, ok = self.adapter.start("Work-1", folder)
        del os.environ["HC_TERMINAL_ID"]
        self.bench.close(other)
        self.say(28, "a folder - a new session, and it is listed at once", ok and list(self.list()) == [said["address"]] and list(said) == ["address"], said, self.list())
        self.bench.person(said["address"], "(pwd; echo end) > %s\r" % where)
        until(lambda: os.path.exists(where) and "end" in open(where).read())
        self.say(28, "a shell is in it, in that folder, and it is no other session's child", open(where).read() == folder + "\nend\n" and not self.list()[said["address"]].get("parent"), self.list())
        file, locked = os.path.join(OUT, "a file"), os.path.join(OUT, "locked")
        with open(file, "w"):
            os.chmod(file, 0o755)
        os.makedirs(locked, 0o600)
        ends = {each: self.end(self.adapter.start, "new", each) for each in ["/no/such/folder", "work", file] + [locked] * (os.getuid() != 0)}
        self.say(28, "one that is not there, no whole path, a file, one that nobody may enter - no_folder, and no session", set(ends.values()) == {"no_folder"} and len(self.list()) == 1, ends, self.list())
        again = self.adapter.start("work-1", WORK)
        self.say(28, "a name in use - exists, with the id of that session", again[0].get("error", {}).get("kind") == "exists" and again[0]["error"].get("address") == said["address"] and len(self.list()) == 1, again)
        again = self.adapter.start("no name for it!", WORK)
        self.say(28, "a name that it does not take - cannot, and it says why", again[0].get("error", {}).get("kind") == "cannot" and "name" in again[0]["error"]["message"], again)
        self.bench.close(said["address"])
        os.rmdir(folder)

    def case_29(self):
        a, b = Agent(self.bench, shuts=0.5), Agent(self.bench)
        pids = [a.pid, os.getsid(a.pid)]
        if self.can("remove"):
            how = self.end(self.adapter.remove, a.id)
            self.say(29, "remove one that lives - live, and it goes on", how == "live" and self.state(a.id, "idle"), how)
        how = self.end(self.adapter.kill, a.id), [pid for pid in pids if lives(pid)]
        self.say(29, "kill - once it is done nothing of it runs any more, though the agent takes its time", how == ("done", []), how)
        self.say(29, "the other session goes on", self.state(b.id, "idle") and lives(b.pid), self.get(b.id))
        if self.can("remove"):
            told = self.list()
            self.say(29, "it is listed as ended, with nobody in front", [told[a.id][each] for each in ("state", "status", "foreground")] == ["finished", None, None] and not self.odd(told[a.id]), told)
            if self.can("read"):
                self.say(29, "and one can still read what stood there last", "  ? for shortcuts" in self.rows(a.id), self.adapter.read(a.id))
            how = self.end(self.adapter.remove, a.id)
            self.say(29, "remove - it leaves the list", how == "done" and list(self.list()) == [b.id], how, self.list())
        b.close()
        a, usual = Agent(self.bench, shuts=None), self.adapter.END
        pid = a.pid
        self.adapter.END = usual if self.bench.lab else 1
        how = self.end(self.adapter.kill, a.id)
        self.adapter.END = usual
        self.say(29, "the agent does not want to end - no answer, once the time is up", how == "no answer" and lives(pid), how)
        os.kill(pid, signal.SIGKILL)
        a.close()

    def case_label(self):
        id = self.bench.open("labelled")
        for value in ("right", "a=b, 한글  c", None):
            how = self.end(self.adapter.label, id, "yorahm.word", value)
            self.say("label", "it is kept: 「%s」" % value if value else "and taken away", how == "done" and self.get(id)["labels"] == ({"yorahm.word": value} if value else {}), how, self.get(id))
        self.bench.close(id)

    # --- what is left of it all

    def files(self):
        """All but the system's own, and what the cases write down for themselves."""
        found = {os.path.join(at, each) for at, folders, names in os.walk(HOME) for each in names + folders}
        return {each for each in found if not any((each + "/").startswith(own + "/") or own.startswith(each + "/") for own in (self.bench.folder, OUT))}

    def written(self):
        """The files in which something stands that was typed: the system's own too, and those that somebody has left since where anybody may. Not
        what the cases write down."""
        found = [os.path.join(at, each) for at, _, names in os.walk(HOME) for each in names if not at.startswith(OUT)]
        found += [os.path.join(at, each) for at in {tempfile.gettempdir(), "/tmp", "/var/tmp", "/dev/shm"} if os.path.isdir(at) for each in os.listdir(at)]

        def new(path):
            try:
                its = os.lstat(path)
            except OSError:  # somebody else's, and gone again
                return False
            return stat.S_ISREG(its.st_mode) and its.st_mtime > self.began - 1 and its.st_size < 1 << 24
        return [each for each in filter(new, found) if re.search("|".join((self.typed, self.hers)).encode(), self.sent.slurp(each))]

    def programs(self, own=False):
        """All that this run has started, but the system's own: or with them."""
        found = {}
        for pid in {int(each) for each in os.listdir("/proc") if each.isdigit()} - {1, os.getpid(), os.getppid()}:
            env, line = (self.sent.slurp("/proc/%d/%s" % (pid, each)).split(b"\0") for each in ("environ", "cmdline"))
            line = b" ".join(line).decode("utf-8", "replace")
            if (b"CONTRACT=%d" % os.getpid() in env or self.bench.boxed) and lives(pid) and (own or not any(name in line for name in self.bench.programs)):
                found[pid] = line
        return found

    def ports(self):
        """Who of them can be reached over a network, and at which port."""
        found = {}
        for kind in "tcp", "tcp6", "udp", "udp6":
            for line in self.sent.slurp("/proc/net/" + kind).decode().split("\n")[1:-1]:
                line = line.split()
                if kind.startswith("udp") or line[3] == "0A":
                    found["socket:[%s]" % line[9]] = kind, int(line[1].rpartition(":")[2], 16)
        return [(program, port) for pid, program in self.programs(own=True).items() for each, port in found.items() if each in (self.sent.files_of(pid) or "")]

    def case_35(self, before):
        a = Agent(self.bench)
        self.bench.person(a.id, self.hers)
        until(lambda: self.hers in "".join(a.got("key")))
        if self.can("type"):
            self.adapter.paste(a.id, "the last words, " + self.typed)
            until(lambda: a.log("paste"))
        a.close()
        self.say(35, "no file is left but the system's own", self.files() == before, self.files() ^ before)
        self.say(35, "no program is left but the system's own", until(lambda: not self.programs(), 1), self.programs())
        self.say(35, "what was typed stands in no file, and in none of the system's either", not self.written(), self.written())
        self.say(35, "nobody of all that is still there listens on a port", not self.ports(), self.ports())


LISTED = {"2", "stream", "32"}
NEEDS = {"18": "type", "keys": "type", "quiet": "type", "read": "read", "28": "start", "29": "kill", "label": "label"}


def main(helpers, system, *more):
    set_up()
    if system == "small":
        cases = Cases(SmallBench(helpers), helpers)
    else:
        from ways import Ways
        cases = Ways(HcBench(helpers, system == "hc", "lab" in more), helpers)
    names = [each[5:] for each in dir(cases) if each.startswith("case_") and each != "case_35" and (each[5:] not in NEEDS or cases.can(NEEDS[each[5:]]))]
    names = [each for each in names if (each != "4" or cases.bench.apart) and (each not in LISTED or cases.bench.listed) and each != "matters"]
    before = cases.files()
    for name in [each for each in names if each in more] or names:
        try:
            getattr(cases, "case_" + name)()
        except Exception:
            cases.say(name, "it broke off", False, traceback.format_exc()[-1200:])
    cases.case_35(before)
    cases.bench.stop()
    print(json.dumps({"cases": names}))


if __name__ == "__main__":
    main(*sys.argv[1:])

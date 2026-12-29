"""What the app sends for Yorahm's own session system, as it sends it: to put it on a machine and take it away, to open a session again, and to listen.

    phone.py <the program> <folder of the helpers> [case ...]

HOME is a folder of its own. In it are the program (which is not installed there when the cases begin) and commands.json: the commands of OwnCommands,
by name, y.aaaaaaaa in place of a session. For each thing that is looked at a line of JSON comes, as in desk.py."""
import base64
import json
import os
import re
import select
import shutil
import signal
import socket
import stat
import subprocess
import sys
import threading
import time
import traceback
import zlib

import desk
from desk import AGENTS, BIN, FOLDER, HOME, PROGRAM, SITE, VARIABLES, YORAHM, Desk, slurp, until
from machine import lives

COMMANDS = os.path.join(HOME, "commands.json")
LOGIN = {"HOME": HOME, "PATH": "/usr/bin:/bin", "SHELL": shutil.which("bash"), "USER": "me", "LOGNAME": "me", "SSH_CONNECTION": "1 2 3 4", "MY_TOKEN": "secret"}


def packed(text):
    return base64.b64encode(zlib.compress(text if isinstance(text, bytes) else text.encode())).decode()


def changed(line, old, new):
    """A command of the app's with something else in its script."""
    script = next(each for each in line.split(" ") if len(each) > 1000)
    source = zlib.decompress(base64.b64decode(script)).decode()
    assert source.count(old) == 1, (old, source.count(old))
    return line.replace(script, packed(source.replace(old, new)))


class Stream:
    """The phone listens. The stream looks five times in a second, as it goes out from here, so that these cases need not wait as long as a phone does."""

    def __init__(self, line, poll_stream=True):
        if poll_stream:
            line = changed(line, "TICK = 1\n", "TICK = 0.2\n")
        self.process = subprocess.Popen(["bash", "-c", line], stdin=subprocess.PIPE, stdout=subprocess.PIPE, env=LOGIN, cwd=HOME, start_new_session=True)
        self.came = b""

    def lines(self, quiet=0.5, limit=6):
        """What has come by now, once nothing more comes for a while: that is more than a round of its."""
        end, last = time.monotonic() + quiet, time.monotonic() + limit
        while time.monotonic() < min(end, last):
            if select.select([self.process.stdout], [], [], 0.05)[0]:
                more = os.read(self.process.stdout.fileno(), 1 << 20)
                if not more:
                    break
                self.came, end = self.came + more, time.monotonic() + quiet
        said, _, self.came = self.came.rpartition(b"\n")
        return [json.loads(line.decode("utf-8")) for line in said.split(b"\n") if line]

    def close(self):
        """How long it takes to end once the phone has gone."""
        began = time.monotonic()
        self.process.stdin.close()
        until(lambda: self.process.poll() is not None, 5)
        took = time.monotonic() - began if self.process.poll() is not None else None
        self.process.stdout.close()
        return took


class Phone(Desk):
    def __init__(self, helpers):
        Desk.__init__(self, helpers)
        self.whole = slurp(PROGRAM)
        with open(COMMANDS) as f:
            self.commands = json.load(f)
        # Others that run these cases at the same time have a Herdr server too, and it counts on the whole machine.
        own = ' and ("/yorahm-test-" not in path or "/yorahm-test-%d/" in path)' % os.getpid()
        self.commands = {name: changed(line, 'path.endswith("/herdr.sock")', 'path.endswith("/herdr.sock")' + own) if 'own_' in line and "own_again" not in line else line for name, line in self.commands.items()}
        self.starts = "import sys; sys.path[:0] = %r; from benches import sent; from contract import ADAPTER; print(repr(sent(%r, *ADAPTER).Yorahm().start(sys.argv[1], %r)[0]))" % ([desk.HERE] + sys.path[:2], helpers, SITE)
        os.unlink(PROGRAM), os.rmdir(FOLDER), os.unlink(YORAHM)

    def sent(self, name, session=None, program=None, **more):
        """One of the app's commands, over ssh: its reply."""
        line = self.commands[name].replace("y.aaaaaaaa", session or "y.aaaaaaaa")
        if name == "discover":
            stream = Stream(line, poll_stream=False)
            try:
                return stream.lines()[0]
            finally:
                stream.close()
        given = b"" if name != "install" else base64.b64decode(self.commands["program"]) if program is None else zlib.compress(program if isinstance(program, bytes) else program.encode())
        done = subprocess.run(["bash", "-c", line], input=given, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=dict(LOGIN, **more), cwd=HOME, timeout=100)
        rows = [row for row in done.stdout.decode("utf-8").split("\n") if row.startswith("{")]
        return json.loads(rows[-1]) if rows else {"nothing": done.stderr.decode("utf-8")[-1500:]}

    def files(self):
        return sorted(os.path.relpath(os.path.join(at, name), HOME) for at, folders, names in os.walk(HOME) for name in names + folders if not at.startswith(AGENTS))

    def end_all(self):
        if os.path.isdir(FOLDER):
            Desk.end_all(self)
            shutil.rmtree(FOLDER, ignore_errors=True)
        for each in (YORAHM,):
            if os.path.lexists(each):
                os.unlink(each)

    def case_install(self):
        before = self.files()
        said = self.sent("look")
        self.say("install", "a look: nothing is there, nothing is in the way, and nothing is written for it", said.get("ok") and [said[name] for name in ("others", "version", "free", "command", "runs", "sessions", "answer")] == [[], None, True, "free", True, [], None] and
                 re.match(r"3\.\d+\.\d+$", said["python"]) and self.files() == before, said)
        said = self.sent("install")
        self.say("install", "it is there, and says so", said.get("ok") and said["version"] == self.system.here()[0]["version"] and said["command"] == "linked", said)
        modes = {name: oct(stat.S_IMODE(os.lstat(name).st_mode)) for name in (FOLDER, PROGRAM)}
        self.say("install", "the file as the app has it, its folder and a link; only this account can open them, and nothing of the trial is left", slurp(PROGRAM) == self.whole and set(modes.values()) == {"0o700"} and
                 sorted(set(self.files()) - set(before)) == [".local/bin/yorahm", ".yorahm", ".yorahm/lock", ".yorahm/yorahm.py"] and os.path.realpath(YORAHM) == PROGRAM, modes, self.files())
        # D282: limits switch is per-machine, survives reinstall, refuses callers inside a session, uses setup lock, and resets on remove+reinstall.
        self.say("install", "limits default to strict", self.sent("look").get("limits_relaxed") is False)
        lim = self.sent("limits on")
        lim_path = self.system.limits_path()
        self.say("install", "app can relax limits via per-machine regular file", lim.get("ok") and lim.get("limits_relaxed") is True and self.sent("look").get("limits_relaxed") is True
                 and slurp(lim_path) == b"relaxed\n" and stat.S_IMODE(os.lstat(lim_path).st_mode) == 0o600, lim)
        lim = self.sent("limits off", YORAHM_SESSION="y.aaaaaaaa")
        self.say("install", "setup command refused inside a session", not lim.get("ok") and lim.get("why") == "system" and "inside" in lim["message"] and self.sent("look").get("limits_relaxed") is True, lim)
        blind = changed(self.commands["limits off"], "        stat = stat_of(pid)\n", "        stat = None\n")
        old_off = self.commands["limits off"]
        self.commands = dict(self.commands, **{"limits off": blind})
        lim = self.sent("limits off")
        self.commands = dict(self.commands, **{"limits off": old_off})
        self.say("install", "setup command refused when caller ancestry cannot be verified", not lim.get("ok") and lim.get("why") == "system" and "inside" in lim["message"] and self.sent("look").get("limits_relaxed") is True, lim)
        quick_off = changed(self.commands["limits off"], '    if not version_of(slurp(PROGRAM)):\n        return emit(False, "not_here")\n    with system.alone(limit=60) as mine:\n',
                            '    if not version_of(slurp(PROGRAM)):\n        return emit(False, "not_here")\n    with system.alone(limit=0.2) as mine:\n')
        self.commands = dict(self.commands, **{"limits off": quick_off})
        with self.system.alone():
            lim = self.sent("limits off")
        self.commands = dict(self.commands, **{"limits off": old_off})
        self.say("install", "limits toggle shares setup lock and returns busy", not lim.get("ok") and lim.get("why") == "busy" and self.sent("look").get("limits_relaxed") is True, lim)
        lim = self.sent("install")
        self.say("install", "reinstall keeps the limits switch", lim.get("ok") and lim.get("limits_relaxed") is True, lim)
        lim = self.sent("limits off")
        self.say("install", "app can restore strict limits", lim.get("ok") and lim.get("limits_relaxed") is False and not os.path.lexists(lim_path), lim)
        # A machine that hides the processes of others: the server of the login, over the phone's command, is not to be seen.
        old_on = self.commands["limits on"]
        self.commands = dict(self.commands, **{"limits on": changed(old_on, '            if os.stat("/proc/%d" % pid).st_uid != os.getuid():\n', '            if pid != os.getpid():\n                raise FileNotFoundError(pid)\n            if os.stat("/proc/%d" % pid).st_uid != os.getuid():\n')})
        lim = self.sent("limits on")
        self.say("install", "a machine that hides the processes of others is not taken for a session", lim.get("ok") and lim.get("limits_relaxed") is True, lim)
        self.sent("limits off")
        self.commands = dict(self.commands, **{"limits on": changed(old_on, 'return slurp("/etc/machine-id")', 'return b""')})
        lim, there = self.sent("limits on"), [name for name in self.files() if "limits" in name]
        self.commands = dict(self.commands, **{"limits on": old_on})
        self.say("install", "nothing tells the machine from others that share its home: it stays strict, and says why", lim.get("why") == "system" and "share this home" in lim["message"] and not there, lim, there)
        os.mkdir(lim_path)
        lim = self.sent("look"), self.sent("limits off")
        self.say("install", "a folder in the place of the switch is strict, and off is off", lim[0].get("limits_relaxed") is False and lim[1].get("ok") and os.path.isdir(lim_path), lim)
        os.rmdir(lim_path)
        self.say("install", "the command runs by both of its names", all(desk.ran("--version", command=each) == (said["version"], 0) for each in (YORAHM, PROGRAM)), desk.ran("--version"))
        os.environ["DISPLAY"] = ":7"
        one, ok = self.system.start("one", SITE)
        del os.environ["DISPLAY"]
        shell = self.system.get(one["address"])[0]["foreground"]["pid"]
        self.say("install", "the phone starts a session there, which has no display: only a person's own terminal knows of one", ok and shell and b"DISPLAY=" not in slurp("/proc/%d/environ" % shell) and self.sent("look")["sessions"] == [{"address": one["address"], "name": "one", "state": "live"}], one)
        newer = self.whole.replace(b'VERSION, PROGRAM = "%s"' % said["version"].encode(), b'VERSION, PROGRAM = "9.10"')
        said = self.sent("install", program=newer)
        told = self.system.ask(one["address"], 5, do="get")[0]
        self.say("install", "a newer one takes its place beside a session that runs: that goes on as it was", said.get("version") == "9.10" and slurp(PROGRAM) == newer and told["version"] != "9.10" and told["shell"] == shell, said, told.get("version"))
        said = self.sent("renew", session=one["address"]), self.system.ask(one["address"], 5, do="get")[0]
        self.say("install", "until it is asked to go on as the newer one", said[0].get("sessions") == {one["address"]: "renewed"} and said[1]["version"] == "9.10" and said[1]["shell"] == shell, said)
        said = self.sent("install"), self.sent("install", program=newer.replace(b'"9.10"', b'"9.9"'))
        self.say("install", "an older app leaves a newer one alone", [each.get("why") for each in said] == ["newer"] * 2 and said[0]["version"] == "9.10" and slurp(PROGRAM) == newer, said)
        before = self.files()
        for what, bad in (("cannot hold a session", newer.replace(b"        self.terminal, self.inner = os.openpty()", b"        self.terminal, self.inner = None")), ("is no Python", newer.replace(b"class Session:", b"class Session"))):
            assert bad != newer
            said = self.sent("install", program=bad)
            self.say("install", "one that %s is not put there: the old one stays" % what, said.get("why") == "trial" and slurp(PROGRAM) == newer and self.files() == before, said)
        whole, bad = self.commands["install"], newer.replace(b"self.screen.feed(self.decode(data))", b"self.screen.feed(self.decode(data)[:0])")
        assert bad != newer
        self.commands = dict(self.commands, install=changed(whole, "end = time.monotonic() + 10\n", "end = time.monotonic() + 1\n"))
        said = self.sent("install", program=bad)
        self.commands = dict(self.commands, install=whole)
        self.say("install", "nor one that shows nothing of what was typed", said.get("why") == "trial" and "nothing came" in said["message"] and slurp(PROGRAM) == newer, said)
        said = self.sent("install", program="#!/bin/sh\necho hello\n")
        self.say("install", "nor what is none", said.get("why") == "input" and slurp(PROGRAM) == newer, said)
        said = self.sent("install", program='#!/bin/sh\nVERSION, PROGRAM = "99", 1\n')
        self.say("install", "nor what only has a number like ours", said.get("why") == "input" and slurp(PROGRAM) == newer, said)
        whole = self.commands["program"]
        for much in 0, 40, len(whole) // 2, len(whole) - 40:  # the connection went while it was on its way
            self.commands = dict(self.commands, program=whole[:much // 4 * 4])
            said = self.sent("install")
            self.say("install", "nor one that has not come whole (%d of %d letters)" % (much, len(whole)), said.get("why") == "input" and slurp(PROGRAM) == newer, said)
        self.commands = dict(self.commands, program=whole)

    def case_actions(self):
        """The app sends its ordinary action scripts to a real own session."""
        assert self.sent("install").get("ok")
        home = os.path.join(HOME, "work")
        os.makedirs(os.path.join(home, "new"))
        create = self.commands["action new"]
        self.commands = dict(self.commands, **{"action new": create.replace(base64.b64encode(b'["/tmp"]').decode(), base64.b64encode(json.dumps([home]).encode()).decode())})
        profile = os.path.join(HOME, ".bash_profile")
        original = slurp(profile)
        with open(profile, "ab") as f:
            f.write(b'cd "$HOME"\n')
        try:
            said = self.sent("action new", PATH=VARIABLES["PATH"])
        finally:
            with open(profile, "wb") as f:
                f.write(original)
        one = said.get("address")
        self.say("actions", "a new session starts its agent in the selected folder", bool(one and said.get("ok") and self.state(one, "idle") and self.system.get(one)[0].get("cwd") == os.path.join(home, "new")), said)
        if not one:
            return
        said = self.sent("action send", one)
        self.say("actions", "a message is entered once", said.get("ok") and until(lambda: self.log(one, "message") == ["run the tests"]), said, self.log(one, "message"))
        self.state(one, "done", "idle")
        self.system.paste(one, "a draft")
        assert until(lambda: "a draft" in self.text(one))
        said = self.sent("action send", one)
        self.say("actions", "a draft is left alone", not said.get("ok") and "a draft" in self.text(one) and self.log(one, "message") == ["run the tests"], said)
        self.system.keys(one, ["ctrl+u"])
        self.do(one, "ask", title="approve Bash: ls", rows=["Yes", "No"], kind="permission")
        self.state(one, "blocked")
        said = self.sent("action send", one)
        self.say("actions", "a message does not answer a permission dialog", not said.get("ok") and self.log(one, "message") == ["run the tests"], said)
        for answer in ("allow", "deny"):
            if answer == "deny":
                self.do(one, "ask", title="approve Bash: ls", rows=["Yes", "No"], kind="permission")
                self.state(one, "blocked")
            current = self.system.get(one)[0]["turn"]
            key = "action " + answer
            old = self.commands[key]
            self.commands[key] = old.replace(" %s %d " % ("y.aaaaaaaa", 1 if answer == "allow" else 2), " y.aaaaaaaa %d " % current)
            said = self.sent(key, one)
            self.say("actions", "a matching permission can be " + answer, said.get("ok") and self.state(one, "idle", "done", "working"), said, self.text(one))
        before = self.system.get(one)[0]
        said = self.sent("action picture", one)
        after = self.system.get(one)[0]
        self.say("actions", "a picture and its caption are pasted apart without resizing",
                 said.get("ok") and self.log(one, "paste")[-2:] == ["/tmp/sample.png", "look here"]
                 and self.log(one, "message")[-1] == "[Image #1]look here"
                 and (before.get("rows"), before.get("cols")) == (after.get("rows"), after.get("cols")), said, self.log(one, "paste"), self.log(one, "message"))
        self.state(one, "idle", "done")  # with the picture
        self.do(one, "work", seconds=30)
        self.state(one, "working")
        said = self.sent("action stop", one)
        self.say("actions", "a working agent is stopped", said.get("ok") and self.state(one, "idle", "done"), said)
        said = self.sent("action remove", one)
        self.say("actions", "a live session cannot be removed", not said.get("ok") and said.get("why") == "live", said)
        end = self.commands["action end"]
        self.commands["action label"] = changed(end, "reply, ok = tried(system.kill, terminal)", 'reply, ok = tried(system.label, terminal, "sample", "project")')
        said = self.sent("action label", one)
        self.say("actions", "a label is stored through the app host", said.get("ok") and self.system.get(one)[0]["labels"].get("sample") == "project", said)
        two = self.agent(called="cut")
        conversation = self.log(two, "conversation")[-1]
        assert self.system.label(two, self.system.TALK, "claude-code %s %s" % (conversation, SITE))[1]
        self.cut_off(two)
        assert self.system.get(two)[0].get("state") == "finished"
        said = self.sent("action remove", two)
        self.say("actions", "a finished session is removed", said.get("ok") and two not in self.system.ids(), said)
        said = self.sent("action end", one)
        self.say("actions", "a session ends", said.get("ok") and until(lambda: one not in self.system.ids()), said)

    def action_dialog(self, name, id, front="action read"):
        before = self.sent(front, id)
        dialog = before.get("dialog")
        assert dialog, before
        line = self.commands[name]
        turn = self.system.get(id)[0].get("turn", 0)
        self.commands[name] = line.replace("0123456789abcdef.0123456789abcdef", dialog).replace(" y.aaaaaaaa 1 ", " y.aaaaaaaa %d " % turn)
        try:
            return self.sent(name, id)
        finally:
            self.commands[name] = line

    def case_reworked(self):
        os.makedirs(FOLDER)
        with open(os.path.join(FOLDER, "someone-elses-file"), "w") as f:
            f.write("keep")
        said = self.sent("discover")
        self.say("reworked", "a folder without a program or session is absent", said == {"systems": []}, said)
        os.unlink(os.path.join(FOLDER, "someone-elses-file"))
        if os.getuid():
            os.chmod(FOLDER, 0)
            try:
                said = self.sent("discover")
                self.say("reworked", "an unreadable own folder is an unknown answer", said == {"systems": [{"system": "yorahm", "no_answer": "output"}]}, said)
            finally:
                os.chmod(FOLDER, 0o700)
        assert self.sent("install").get("ok")
        self.say("reworked", "the installed program is found", [one["system"] for one in self.sent("discover").get("systems", [])] == ["yorahm"])
        one = self.agent(called="new")
        rows = ["Red", "Blue", "Type something else"]
        for action, answer in (("choose", 2), ("esc", None)):
            self.do(one, "free_answer", kind="question", rows=rows)
            assert until(lambda: "Type something else" in self.text(one))
            old = len(self.log(one, "answer"))
            said = self.action_dialog("action " + action, one)
            self.say("reworked", action + " acts on the shown question", said.get("ok") and until(lambda: len(self.log(one, "answer")) > old) and self.log(one, "answer")[-1] == answer, said, self.log(one, "answer"))
        for kind, labels in (("question", rows), ("plan", ["Yes, and use auto mode", "Yes, manually approve edits", "Tell Claude what to change"])):
            self.do(one, "free_answer", kind="permission" if kind == "plan" else kind, rows=labels)
            assert until(lambda: labels[-1] in self.text(one))
            old = len(self.log(one, "feedback"))
            said = self.action_dialog("action " + kind + " text", one)
            self.say("reworked", kind + " receives the written answer once", said.get("ok") and until(lambda: len(self.log(one, "feedback")) > old) and self.log(one, "feedback")[-1] == "smaller steps", said, self.text(one))
            if self.do(one, "state")["dialog"]:
                self.system.keys(one, ["esc"])
                assert until(lambda: not self.do(one, "state")["dialog"])
        self.do(one, "free_answer", kind="question", rows=rows)
        assert until(lambda: "Type something else" in self.text(one))
        key = "action question text"
        before = self.commands[key]
        self.commands[key] = changed(before, '            reply, ok = steadily(system.paste, words, field, args)',
            '            reply, ok = steadily(system.paste, words, field, args)\n            this_system().paste(terminal, " from the desk")')
        old = len(self.log(one, "feedback"))
        try:
            said = self.action_dialog(key, one)
            self.say("reworked", "another input after the paste leaves a warning and gets no Enter",
                     said.get("why") == "changed" and said.get("left") is True and len(self.log(one, "feedback")) == old and until(lambda: "from the desk" in self.text(one)), said, self.text(one))
        finally:
            self.commands[key] = before
            self.system.keys(one, ["esc"])
            assert until(lambda: not self.do(one, "state")["dialog"])
        self.do(one, "free_answer", kind="question", rows=rows)
        assert until(lambda: "Type something else" in self.text(one))
        before = self.commands[key]
        self.commands[key] = changed(before, 'reply, ok = steadily(system.keys, ["enter"], fresh, args)', 'reply, ok = no("changed")')
        try:
            said = self.action_dialog(key, one)
            field = self.do(one, "state")["dialog"]
            self.say("reworked", "a definite Enter refusal removes only the phone text",
                     said.get("why") == "changed" and (field or {}).get("field") == "" and len(self.log(one, "feedback")) == old, said, field)
        finally:
            self.commands[key] = before
            self.system.keys(one, ["esc"])
            assert until(lambda: not self.do(one, "state")["dialog"])
        self.do(one, "menu")
        said = self.action_dialog("action menu", one)
        self.say("reworked", "the menu keypad closes the shown menu", said.get("ok") and until(lambda: "Pick a theme" not in self.text(one)), said)
        said = self.sent("action command", one)
        self.say("reworked", "a slash command reaches the input box", said.get("ok") and until(lambda: "/compact" in self.log(one, "message")), said, self.text(one))
        self.state(one, "done", "idle")
        first = self.system.get(one)[0]["foreground"]["pid"]
        previous_messages = self.log(one, "message")
        said = self.sent("action new", PATH=VARIABLES["PATH"])
        self.say("reworked", "a repeated create opens the existing session without typing", said.get("ok") and said.get("why") == "exists" and said.get("address") == one and self.system.get(one)[0]["foreground"]["pid"] == first and self.log(one, "message") == previous_messages, said)
        os.kill(self.program(one), signal.SIGSTOP)
        try:
            said = self.sent("action send", one)
        finally:
            os.kill(self.program(one), signal.SIGCONT)
        self.say("reworked", "a silent session refuses the send without claiming delivery", not said.get("ok") and said.get("why") == "timeout" and "run the tests" not in self.log(one, "message"), said)
        codex = self.agent("codex", called="codex-choice")
        self.do(codex, "codex_request")
        assert until(lambda: "Yes, proceed" in self.text(codex))
        said = self.action_dialog("action codex answer", codex, front="action look")
        self.say("reworked", "Codex accepts the exact recorded request once",
                 said.get("ok") and until(lambda: self.log(codex, "answer") == [1]), said, self.log(codex, "answer"))
        said = self.sent("action end and remove", one)
        self.say("reworked", "ending and removing a session that vanishes succeeds", said.get("ok") and until(lambda: one not in self.system.ids()), said)
        folder = os.path.join(HOME, "new")
        os.makedirs(folder)
        launch = self.commands["action new"]
        own_bases = base64.b64encode(json.dumps([HOME]).encode()).decode()
        launch = launch.replace(base64.b64encode(b'["/tmp"]').decode(), own_bases)
        self.commands = dict(self.commands, **{"broken launch": changed(launch, '    end, before, since, stands, was = time.monotonic() + limit, None, time.monotonic(), None, None',
            '    raise No({"kind": "gone", "message": "the shell has ended"})')})
        said = self.sent("broken launch")
        self.say("reworked", "a disappearing shell returns a reason instead of a traceback",
                 not said.get("ok") and said.get("why") == "command-gone" and bool(said.get("address")), said)


    def case_wrapped(self):
        assert self.sent("install").get("ok")
        one = self.agent(called="wrapped")
        key = "action question text"
        sample = base64.b64encode(b"smaller steps").decode()
        window = None
        try:
            for width, words, after in (
                (200, "아주 긴 답을 적습니다. 화면 폭보다 길어서 줄이 바뀝니다. " * 8 + "끝", []),
                (45, "The next line belongs to this answer, including this long-unbroken-word.", ["Keep the fourth choice"]),
                (45, "Keep  the gap inside the answer and wrap at the edge of the terminal. " * 2 + "End", []),
                (45, "[x] Leave this literal marker at the beginning of the answer after it wraps.", []),
            ):
                if width == 45 and not window:
                    window = desk.Terminal("open", "wrapped", rows=40, cols=width)
                    assert until(lambda: self.system.get(one)[0].get("cols") == width)
                rows = ["Red", "Blue", "[ ] Type something else" if after else "Type something else"] + after
                self.do(one, "free_answer", kind="question", rows=rows, number=3)
                assert until(lambda: "Type something else" in self.text(one))
                old = len(self.log(one, "feedback"))
                before = self.commands[key]
                self.commands[key] = before.replace(sample, base64.b64encode(words.encode()).decode())
                try:
                    said = self.action_dialog(key, one)
                    if after:
                        field = self.do(one, "state")["dialog"]
                        good = bool(field and field.get("field") == words and len(self.log(one, "feedback")) == old)
                    else:
                        good = until(lambda: len(self.log(one, "feedback")) > old) and self.log(one, "feedback")[-1] == words
                    self.say("wrapped", "a %d-character reply at %d columns%s goes in whole and once" %
                             (len(words), width, " with a lower choice" if after else ""),
                             said.get("ok") and good, said, self.text(one)[-1050:])
                finally:
                    self.commands[key] = before
                    if self.do(one, "state")["dialog"]:
                        self.system.keys(one, ["esc"])
                        assert until(lambda: not self.do(one, "state")["dialog"])
            self.do(one, "free_answer", kind="question", rows=["Red", "Blue", "Type something else"], clear_row=True)
            assert until(lambda: "Type something else" in self.text(one))
            old = len(self.log(one, "feedback"))
            before = self.commands[key]
            words = "a wrapped reply that may need several presses to clear every row " * 2 + "end"
            self.commands[key] = changed(before, 'reply, ok = steadily(system.keys, ["enter"], fresh, args)',
                'reply, ok = no("changed")').replace(sample, base64.b64encode(words.encode()).decode())
            try:
                said = self.action_dialog(key, one)
                field = self.do(one, "state")["dialog"]
                self.say("wrapped", "an Enter refusal clears a reply even when each erase takes one part",
                         said.get("why") == "changed" and (field or {}).get("field") == ""
                         and len(self.log(one, "feedback")) == old, said, field)
            finally:
                self.commands[key] = before
        finally:
            if window and window.file is not None:
                window.type("\x1c")
                window.over()

    def case_others(self):
        """Where something keeps sessions already nothing is put, nor where something of somebody else's stands."""
        hc, herdr, config = os.path.join(BIN, "hc"), os.path.join(BIN, "herdr"), os.path.join(HOME, ".config/herdr")
        with open(hc, "w") as f:
            f.write("#!/bin/sh\necho hc 0.1.21\n")
        os.chmod(hc, 0o755)
        said = self.sent("look"), self.sent("install")
        self.say("others", "hc is there", said[0]["others"] == ["hc"] and said[1].get("why") == "others" and not os.path.exists(FOLDER), said)
        os.unlink(hc)
        os.makedirs(config)
        self.say("others", "only the folder of a Herdr TUI that was removed: that is none", self.sent("look")["others"] == [], self.sent("look"))
        shutil.copy("/bin/true", herdr)
        said = self.sent("look"), self.sent("install")
        self.say("others", "its program too: it is there", said[0]["others"] == ["herdr"] and said[1].get("why") == "others" and not os.path.exists(FOLDER), said)
        os.unlink(herdr)
        line, here = socket.socket(socket.AF_UNIX), os.getcwd()
        os.makedirs("/tmp/yorahm-test-%d" % os.getpid())
        try:
            line.bind("/tmp/yorahm-test-%d/herdr.sock" % os.getpid())
            line.listen(1)
            self.say("others", "a server of it listens somewhere: it is there", self.sent("look")["others"] == ["herdr"], self.sent("look"))
        finally:
            line.close()
            shutil.rmtree("/tmp/yorahm-test-%d" % os.getpid())
        shutil.rmtree(config)
        self.sent("install")
        with open(hc, "w") as f:
            f.write("#!/bin/sh\n")
        self.say("others", "it is there and says nothing: it is there", self.sent("look")["others"] == ["hc"], self.sent("look"))
        self.say("others", "hc came later: ours can still be brought up to date, and taken away", self.sent("install").get("ok") and self.sent("remove").get("ok") and not os.path.exists(FOLDER), self.files())
        os.unlink(hc)
        for what, make in (("a file", lambda: open(FOLDER, "w").close()), ("a link", lambda: os.symlink(SITE, FOLDER)), ("a folder with another program", lambda: (os.mkdir(FOLDER), open(PROGRAM, "w").close()))):
            make()
            before = self.files()
            said = self.sent("look"), self.sent("install"), self.sent("remove")
            self.say("others", "%s of somebody else's in its place: it stays" % what, said[0]["free"] is False and [each.get("why") for each in said[1:]] == ["taken"] * 2 and self.files() == before, said)
            os.unlink(FOLDER) if os.path.islink(FOLDER) or os.path.isfile(FOLDER) else shutil.rmtree(FOLDER)
        with open(YORAHM, "w") as f:
            f.write("another\n")
        said = self.sent("install"), self.sent("remove")
        self.say("others", "the command's name is taken: it is left alone, also when ours goes", [each.get("ok") for each in said] == [True] * 2 and said[0]["command"] == "taken" and slurp(YORAHM) == b"another\n", said)
        os.unlink(YORAHM), os.symlink("/bin/true", YORAHM)
        said = self.sent("install"), self.sent("remove")
        self.say("others", "so is a link of that name to something else", said[0].get("command") == "taken" and said[1].get("ok") and os.readlink(YORAHM) == "/bin/true", said)
        os.unlink(YORAHM)
        os.rename(BIN, BIN + ".away")
        said = self.sent("install")
        self.say("others", "without ~/.local/bin there is no link, and that folder is not made", said.get("ok") and said["command"] == "nowhere" and not os.path.exists(BIN), said)
        os.rename(BIN + ".away", BIN)

    def case_remove(self):
        self.sent("install")
        before = self.files()
        ids = [self.system.start(name, SITE)[0]["address"] for name in ("one", "two", "three")]
        shells = [self.system.get(id)[0]["foreground"]["pid"] for id in ids]
        os.kill(self.program(ids[1]), signal.SIGSTOP)
        self.cut_off(ids[2])
        # One that does not answer is given up after thirty seconds, and no test waits for that.
        self.commands = dict(self.commands, remove=changed(self.commands["remove"], "TYPE, END = 5, 20, 30", "TYPE, END = 5, 20, 3"))
        with open(os.path.join(FOLDER, "notes.txt"), "w") as f:
            f.write("somebody else's\n")
        with open(os.path.join(FOLDER, "y.bbbbbbbb.json"), "w") as f:
            json.dump({"name": "far", "folder": "/", "app": "codex", "labels": {}, "machine": "another", "start": ""}, f)
        with open(os.path.join(FOLDER, "limits.another"), "wb") as f:
            f.write(b"relaxed\n")
        assert self.sent("limits on").get("ok")
        looked = self.sent("look")
        live = [row["address"] for row in looked["sessions"] if row["state"] == "live"]
        self.say("remove", "a silent session is named before removal", set(live) == set(ids[:2]), looked)
        plain = self.commands["remove"]
        self.commands["remove"] = plain + " checked " + looked["version"] + " " + ids[0]
        stale = self.sent("remove")
        self.say("remove", "another session appeared after confirmation: nothing is removed",
                 stale.get("why") == "changed" and os.path.exists(PROGRAM) and all(map(lives, shells[:2])), stale)
        if stale.get("ok"):  # Reuse the isolated fixture after showing what the old command did.
            return
        self.commands["remove"] = plain + " checked " + looked["version"] + " " + " ".join(live)
        said = self.sent("remove")
        self.commands["remove"] = plain
        self.say("remove", "all sessions have ended, one that did not answer too, and one that was cut off is gone", said.get("ok") and said["ended"] == 2 and not until(lambda: not any(map(lives, shells))) is None and not any(map(lives, shells)), said)
        self.say("remove", "all that is its own has gone, and another machine's limits and notes stay", said.get("left") == ["limits.another", "notes.txt", "y.bbbbbbbb.json"] and set(before) - set(self.files()) == {".local/bin/yorahm", ".yorahm/lock", ".yorahm/yorahm.py"} and
                 set(self.files()) - set(before) == {".yorahm/limits.another", ".yorahm/notes.txt", ".yorahm/y.bbbbbbbb.json"} and not os.path.lexists(self.system.limits_path()), said, self.files())
        os.unlink(os.path.join(FOLDER, "limits.another")), os.unlink(os.path.join(FOLDER, "notes.txt")), os.unlink(os.path.join(FOLDER, "y.bbbbbbbb.json"))
        reinstalled = self.sent("install")
        self.say("remove", "after removing while relaxed, reinstall starts strict", reinstalled.get("ok") and reinstalled.get("limits_relaxed") is False and self.sent("look").get("limits_relaxed") is False, reinstalled)
        one = self.system.start("one", SITE)[0]["address"]
        shell = self.system.get(one)[0]["foreground"]["pid"]
        shutil.rmtree(FOLDER)
        said = self.sent("remove")
        self.say("remove", "somebody has deleted the folder: its sessions are found, and end", said.get("ok") and said["ended"] == 1 and until(lambda: not lives(shell)) and not os.path.exists(FOLDER) and not os.path.lexists(YORAHM), said)
        self.say("remove", "where nothing is left there is nothing to do", self.sent("remove").get("ok") and self.sent("look")["version"] is None, self.sent("remove"))

    def case_broken(self):
        """What an install that was broken off has left, a program that cannot be read, a folder that is gone, and a machine that does not let it."""
        holds = lambda: self.system.programs()
        script = changed(self.commands["install"], "            done(trial.paste(id, \"echo $((40+2))\"))\n", "            time.sleep(60)\n")
        run = subprocess.Popen(["bash", "-c", "exec " + script], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, env=LOGIN, cwd=HOME)
        run.stdin.write(base64.b64decode(self.commands["program"])), run.stdin.close()
        until(lambda: any(trial for _, trial in holds().values()))
        run.kill(), run.wait()
        left = holds(), self.sent("look")
        self.say("broken", "an install is killed in the midst of its trial: that is no session", len(left[0]) == 1 and left[1]["sessions"] == [] and left[1]["unreachable"] == [], left)
        said = self.sent("install")
        self.say("broken", "the next one clears it away, with what runs of it", said.get("ok") and not holds() and sorted(os.listdir(FOLDER)) == ["lock", "yorahm.py"], said, holds(), os.listdir(FOLDER))
        one = self.system.start("one", SITE)[0]["address"]
        for what, spoil in (("empty", lambda: open(PROGRAM, "w").close()), ("not to be read", lambda: os.chmod(PROGRAM, 0))):
            spoil()
            said = self.sent("look"), self.sent("install")
            self.say("broken", "the program is %s: by what is beside it it is ours, and is put there anew" % what, said[0]["free"] is True and said[1].get("ok") and slurp(PROGRAM) == self.whole and self.system.get(one)[0]["state"] == "live", said)
        os.rename(FOLDER, FOLDER + ".away")
        said = self.sent("look")
        self.say("broken", "somebody has moved the folder away while a session runs: it is named", said["sessions"] == [] and said["unreachable"] == [one], said)
        said = self.sent("install"), self.sent("look")
        self.say("broken", "also once the program is there anew", said[0].get("ok") and said[1]["unreachable"] == [one], said)
        said = self.sent("remove")
        self.say("broken", "and it ends with a removal", said.get("ok") and said["ended"] == 1 and not holds() and not os.path.exists(FOLDER), said)
        shutil.rmtree(FOLDER + ".away")
        link = os.path.join(HOME, "home-too")
        os.symlink(HOME, link)
        self.sent("install", HOME=link)
        two = self.system.start("two", SITE)[0]["address"]
        said = self.sent("remove", HOME=link)
        self.say("broken", "the home folder has two names: the session that was begun by the one ends by the other", said.get("ok") and said["ended"] == 1 and not holds() and not os.path.lexists(YORAHM), said, two)
        os.unlink(link)
        if os.getuid():
            os.chmod(BIN, 0o500)
            said = self.sent("install")
            os.chmod(BIN, 0o700)
            self.say("broken", "no link can be made: it is there all the same, and goes by its full name", said.get("ok") and said["command"] == "free" and slurp(PROGRAM) == self.whole, said)
            self.sent("install")
            os.chmod(BIN, 0o500)
            said = self.sent("remove")
            os.chmod(BIN, 0o700)
            self.say("broken", "nor be taken away: all else goes, and the link is named", said.get("ok") and said["left"] == [YORAHM] and not os.path.exists(FOLDER), said)
            os.unlink(YORAHM)
            os.chmod(HOME, 0o500)
            said = self.sent("install")
            os.chmod(HOME, 0o700)
            self.say("broken", "nothing can be written there: a no, with what the machine says", said.get("why") == "system" and "Permission denied" in said["message"], said)
        os.makedirs(os.path.join(FOLDER, "lock"))
        said = self.sent("install")
        shutil.rmtree(FOLDER)
        self.say("broken", "a folder stands where the lock should be: the same", said.get("why") == "system" and "directory" in said["message"], said)

    def case_atonce(self):
        """Several of them in one moment."""
        newer = self.whole.replace(b'VERSION, PROGRAM = "1"', b'VERSION, PROGRAM = "9.10"')
        assert newer != self.whole
        rounds = []
        for i in range(6):
            said = {}
            runs = [threading.Thread(target=lambda name, program, wait: (time.sleep(wait), said.update({name: self.sent("install", program=program)})), args=each) for each in
                    (("old", self.whole, 0.03 * (i % 3)), ("new", newer, 0.03 * (i % 2)), ("new too", newer, 0.05))]
            [each.start() for each in runs], [each.join() for each in runs]
            rounds.append((os.path.exists(PROGRAM) and slurp(PROGRAM) == newer and said["new"].get("version") == said["new too"].get("version") == "9.10" and (said["old"].get("ok") or said["old"].get("why")) in (True, "newer"), said))
            self.sent("remove")
        self.say("atonce", "an older app and two newer ones: the newer one stays", all(good for good, _ in rounds), rounds)
        # Between two things that it takes away somebody else can always come.
        self.commands = dict(self.commands, remove=changed(self.commands["remove"], "            os.unlink(path)\n", "            os.unlink(path), time.sleep(0.15)\n"))
        rounds = []
        for i in range(5):
            self.sent("install")
            starts = []  # each by a program of its own: to one alone a lock says nothing
            runs = [threading.Thread(target=lambda n=n: (time.sleep(0.07 * n), starts.append(subprocess.run([sys.executable, "-SEB", "-c", self.starts, "s%d x" % n], stdout=subprocess.PIPE).stdout.decode()))) for n in range(8)]
            [each.start() for each in runs]
            time.sleep(0.04 * i)
            said = self.sent("remove")
            [each.join() for each in runs]
            rounds.append((said.get("ok") and not self.system.programs() and not os.path.exists(FOLDER) and all("'address'" in each or "'not_here'" in each for each in starts), said, starts, self.system.programs()))
        self.say("atonce", "sessions are begun while all is taken away: none stays that nobody finds", all(good for good, *_ in rounds), [each for each in rounds if not each[0]])
        rounds = []
        for i in range(6):
            said = {}
            self.sent("install")
            runs = [threading.Thread(target=lambda name, wait: (time.sleep(wait), said.update({name: self.sent(name)})), args=each) for each in (("install", 0.06 * i), ("remove", 0.1))]
            [each.start() for each in runs], [each.join() for each in runs]
            there = os.path.exists(PROGRAM)
            rounds.append((said["install"].get("ok") and said["remove"].get("ok") and os.path.lexists(YORAHM) is there and os.path.exists(FOLDER) is there and self.sent("remove").get("ok"), said, there, os.path.lexists(YORAHM)))
        self.say("atonce", "an install and a removal: all of it is there, or nothing", all(good for good, *_ in rounds), [each for each in rounds if not each[0]])

    def case_linger(self):
        linger, me = os.path.join(HOME, "linger"), subprocess.run(["id", "-un"], stdout=subprocess.PIPE).stdout.decode().strip()
        os.makedirs(linger)
        with open(os.path.join(BIN, "loginctl"), "w") as f:
            f.write("#!/bin/sh\n[ -e $HOME/refuses ] || { [ $1 = enable-linger ] && touch %s/$2 || rm -f %s/$2; }\n" % (linger, linger))
        os.chmod(os.path.join(BIN, "loginctl"), 0o755)
        self.sent("install")
        path = {"PATH": BIN + ":/usr/bin:/bin"}
        self.commands = {name: changed(line, '"/var/lib/systemd/linger"', '"%s"' % linger) if "own_" in line and "again" not in line else line for name, line in self.commands.items()}
        said = self.sent("linger on", **path), self.sent("look", **path)
        self.say("linger", "it is switched on, and known to be Yorahm's", said[0] == {"sct": "done", "ok": True, "lingers": True} and [said[1][each] for each in ("lingers", "answer", "ends")] == [True, "on", False] and os.listdir(linger) == [me], said)
        said = self.sent("remove", **path), os.listdir(linger)
        self.say("linger", "taken away without that: it says that it is on still", said[0].get("lingers") is True and said[1] == [me], said)
        self.sent("install"), self.sent("linger on", **path)
        said = self.sent("remove lingering", **path), os.listdir(linger)
        self.say("linger", "and with it: it is off again", said[0].get("ok") and said[0]["lingers"] is False and said[1] == [], said)
        self.sent("install")
        said = self.sent("linger no", **path), self.sent("look", **path)
        self.say("linger", "the person leaves it as it is: that is kept", said[0].get("ok") and said[1]["answer"] == "no" and not said[1]["lingers"], said)
        open(os.path.join(HOME, "refuses"), "w").close()
        said = self.sent("linger on", **path)
        self.say("linger", "the machine does not let the account do it", said.get("why") == "refused", said)
        self.sent("remove")
        said = self.sent("linger on", **path)
        self.say("linger", "nor before anything is there: no folder is left for that", said.get("why") == "refused" and not os.path.exists(FOLDER), said)
        os.unlink(os.path.join(HOME, "refuses")), self.sent("install"), self.sent("linger on", **path), os.unlink(os.path.join(linger, me))
        said = self.sent("remove", **path)
        self.say("linger", "she has switched it off herself since: it is said to be off", said.get("ok") and said["lingers"] is False, said)
        os.unlink(os.path.join(BIN, "loginctl"))

    def case_again(self):
        self.sent("install")
        one = self.agent(called="site")
        self.do(one, "conversation", id="0b6f1c2e-0000-4000-8000-000000000001")
        s = Stream(self.commands["stream full"])
        s.lines()
        self.do(one, "say", state="working")
        self.state(one, "working")
        s.lines()
        self.do(one, "say", state="done")
        self.say("again", "whoever listens keeps the conversation with its session, at each stop", until(lambda: self.system.get(one)[0]["labels"].get("yorahm.conversation") == "claude-code 0b6f1c2e-0000-4000-8000-000000000001 " + SITE, 5), self.system.get(one))
        s.close()
        self.cut_off(one)
        s = Stream(self.commands["stream full"])
        told = s.lines()[0]["terminals"]
        self.say("again", "the phone has it among the others, as ended, with its conversation", [told[0].get(name) for name in ("address", "state", "cut_off", "conversation")] == [one, "finished", "outside", {"agent": "claude-code", "id": "0b6f1c2e-0000-4000-8000-000000000001"}], told)
        said = self.sent("again", session=one, PATH=BIN + ":/usr/bin:/bin")
        new = said.get("address")
        self.say("again", "a tap opens it again, under a new id", said.get("ok") and said["typed"] is True and new != one and until(lambda: self.started(new) == [["--resume", "0b6f1c2e-0000-4000-8000-000000000001"]]), said)
        lines = s.lines()
        self.say("again", "the phone sees the old one go and the new one come", {"removed": one} in lines and any(line.get("session", {}).get("address") == new for line in lines), lines)
        s.close()
        self.cut_off(new)
        said = []
        runs = [threading.Thread(target=lambda: said.append(self.sent("again", session=new, PATH=BIN + ":/usr/bin:/bin"))) for _ in range(3)]
        [each.start() for each in runs], [each.join() for each in runs]
        self.say("again", "three taps in one moment: it opens once", sorted(str(each.get("ok")) for each in said) == ["False", "False", "True"] and len(self.system.list()[0]["terminals"]) == 1, said)
        new = next(each["address"] for each in said if each.get("ok"))
        self.say("again", "one that is gone, and one that lives", [self.sent("again", session=each).get("why") for each in (one, new)] == ["gone", "live"], self.sent("again", session=new))

    def case_stream(self):
        self.sent("install")
        full, back = Stream(self.commands["stream full"]), Stream(self.commands["stream back"])
        said = full.lines(), back.lines()
        self.say("stream", "the first line says who speaks, what it can, and that there are none", said[0] == said[1] == [{"system": "yorahm", "version": self.system.here()[0]["version"], "can": self.system.can, "running": True, "terminals": []}], said)
        one = self.agent(called="한글")
        said = [line.get("session", {}) for line in full.lines()], [line.get("session", {}) for line in back.lines()]
        self.say("stream", "a new session comes as a whole record, like that which it has when asked", said[0][-1] == self.system.get(one)[0] and said[0][-1]["name"] == "한글" and all(each["address"] == one for each in said[1]), said)
        self.do(one, "say", state="working", msg="Reading")
        self.state(one, "working")
        full.lines(), back.lines()
        for i in range(3):
            self.do(one, "say", state="working", msg="Reading file %d" % i)
            self.do(one, "title", words="title %d" % i)
            time.sleep(0.25)
        said = full.lines(), back.lines()
        self.say("stream", "titles and progress come while the app is open, and wake no phone", len(said[0]) >= 2 and said[1] == [], said)
        self.do(one, "say", state="working", msg="1 shell still running")
        first = back.lines(), full.lines()
        self.do(one, "say", state="done")
        second = back.lines(), full.lines()
        self.say("stream", "an answer is finished, and the work behind it later: one stop, by its state and its number", [line["session"]["status"]["state"] for line in first[0]] == ["background"] and second[0] == [] and
                 second[1][-1]["session"]["turn"] == first[0][0]["session"]["turn"] and second[1][-1]["session"]["status"]["state"] == "done", first, second)
        turn = first[0][0]["session"]["turn"]
        self.do(one, "say", state="working"), self.do(one, "say", state="done")
        said = back.lines()
        self.say("stream", "one that began and ended between two looks is told as another stop", len(said) == 1 and said[0]["session"]["turn"] > turn, said)
        said = full.lines(), full.lines(quiet=1), back.lines(quiet=1)
        self.say("stream", "nothing happens: no line", said[1:] == ([], []), said)
        os.kill(self.program(one), signal.SIGSTOP)
        said = full.lines(1.5), back.lines(1.5)
        os.kill(self.program(one), signal.SIGCONT)
        later = full.lines(1.5), back.lines(1.5)
        self.say("stream", "it falls silent and speaks again: unknown and as before, and no phone wakes", [line["session"]["status"]["state"] for line in said[0] + later[0]] == ["unknown", "done"] and said[1] == later[1] == [], said, later)
        for words in ("one", "two"):
            self.do(one, "say", state="blocked", kind="permission", msg=words)
        said = back.lines()
        self.say("stream", "it asks, and asks again: each is told", said and said[-1]["session"]["status"]["msg"] == "two" and said[-1]["session"]["turn"] > turn, said)
        full.lines()
        self.system.kill(one)
        # On a busy machine a look can come while it is ending and has no time for an answer.
        said = [[line for line in lines if (line.get("session") or {}).get("status", {}).get("state") != "unknown"] for lines in (full.lines(), back.lines())]
        self.say("stream", "it has ended", said == [[{"removed": one}]] * 2, said)
        took = full.close(), back.close()
        self.say("stream", "it ends with the phone, within two seconds", None not in took and max(took) < 2, took)
        s = Stream(self.commands["stream full"])
        s.lines()
        os.chmod(FOLDER, 0)
        ended = until(lambda: s.process.poll() is not None, 5)
        os.chmod(FOLDER, 0o700)
        self.say("stream", "no answer is to be had: it ends, and says nothing of any session", ended and s.lines() == [], ended)
        s.close()
        s = Stream(self.commands["stream full"])
        s.lines()
        os.unlink(PROGRAM)
        said = s.lines()
        self.say("stream", "its program goes, and nothing of its runs: it is not there any more", [(line.get("running"), line.get("terminals")) for line in said] == [(False, [])], said)
        s.close()


if __name__ == "__main__":
    def main():
        desk.set_up()
        phone = Phone(sys.argv[2])
        commands = phone.commands
        names = [each[5:] for each in dir(phone) if each.startswith("case_") and not hasattr(Desk, each) or each == "case_again"]
        for name in [each for each in names if each in sys.argv[3:]] or names:
            try:
                getattr(phone, "case_" + name)()
            except Exception:
                phone.say(name, "it broke off", False, traceback.format_exc()[-2400:])
            phone.end_all()
            phone.commands = commands
        print(json.dumps({"cases": names}), flush=True)
    desk.apart(main)

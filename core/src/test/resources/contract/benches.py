"""What the cases of the session contract (cases.py) run on: a machine with one session system, a person who sits there, and an agent that is
no real one. HOME is that machine, an empty folder; nothing else is touched."""
import ast
import json
import os
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import types

HERE = os.path.dirname(os.path.realpath(__file__))
HOME = os.path.realpath(os.path.expanduser("~"))
WORK, OUT = os.path.join(HOME, "work"), os.path.join(HOME, "out")  # where the sessions are, and what the agents write down
PYTHON = "%s -SEB" % sys.executable


def until(good, limit=5):
    """What [good] comes to once it is something, or when the time is up."""
    end = time.time() + limit
    while True:
        found = good()
        if found or time.time() > end:
            return found
        time.sleep(0.01)


def lives(pid):
    try:
        with open("/proc/%d/stat" % pid) as f:
            return f.read().rpartition(")")[2].split()[0] != "Z"
    except OSError:
        return False


def sent(helpers, *parts):
    """An adapter with what goes in front of it, and perhaps behind it, as the phone sends it: all in one."""
    all, text = types.ModuleType("sent"), ""
    for part in ("hc/common.py", "hc/programs.py", "system/system.py") + parts:
        with open(os.path.join(helpers, part), encoding="utf-8") as f:
            text += f.read() + "\n"
    if sys.version_info >= (3, 8):
        ast.parse(text, feature_version=(3, 6))  # a machine can have one as old as that
    exec(compile(text, "sent", "exec"), all.__dict__)
    return all


class Bench:
    """[adapter] is the system's, [sent] all that goes with it. [folder] and [programs] are the system's own, which stay. facts(id): what the
    system itself says of a session, past the adapter, by the names of a record's fields: but who is in front, and the state."""
    lab = boxed = False  # with real times; on a machine where nothing else runs
    apart = False  # each session has a program of its own, and one can fall silent alone (mute)
    exits = False  # what answers is a program, and can fail
    listed = False  # it has no stream of its own, and system/stream.py makes one
    hold = 0  # so long the system waits for a person who has typed something, 0 if it does not see her


class HcBench(Bench):
    """hc: the real one, or what stands in for it (fakehc.py). Both let their times be set."""
    PROGRAM, exits = os.path.join(HOME, ".local/bin/hc"), True
    STARTS = os.path.join(OUT, "starts")  # a letter for each time that it was started
    folder = os.path.join(HOME, ".local/state/herdr-core")
    programs = ("fakecore.py", "/opt/hc serve", "/opt/hc hold")

    def __init__(self, helpers, real, lab):
        self.real, self.lab, self.boxed, self.hold = real, lab, real, 3.0 if lab else 1.2
        os.environ.update(HC_QUIET_MS="%d" % (self.hold * 1000), HC_SETTLE_MS="800" if lab else "200", FAKEHC_FOR=str(os.getpid()))
        os.makedirs(os.path.dirname(self.PROGRAM), exist_ok=True)
        self.place("printf x >> %s; exec %s \"$@\"" % (self.STARTS, "/opt/hc" if real else "%s %s" % (PYTHON, os.path.join(HERE, "fakehc.py"))))
        looks = "system/hc.py", "system/hc_records.py", "system/hc_here.py"
        self.looks = sent(helpers, *looks).Hc()  # what goes with a command that does nothing
        self.sent = sent(helpers, *looks + ("system/hc_acts.py", "system/hc_window.py"))
        self.adapter = self.sent.Hc()
        self.adapter.HELD = self.adapter.HELD if lab else self.hold / 2

    def place(self, script):
        with open(self.PROGRAM + ".new", "w") as f:
            f.write("#!/bin/sh\n%s\n" % script)
        os.chmod(self.PROGRAM + ".new", 0o755)
        os.rename(self.PROGRAM + ".new", self.PROGRAM)

    def ask(self, *args):
        """hc itself, past the adapter: what it says, and what it exits with."""
        ran = subprocess.run([self.PROGRAM] + list(args) + ["--json"], stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=90)
        return json.loads((ran.stdout or ran.stderr).decode("utf-8")), ran.returncode

    def open(self, name):
        return self.ask("run", "--bg", "--name", name, "--cwd", WORK, "--keep", "--no-parent")[0]["address"]

    def person(self, id, keys):
        """She types at the machine, in a window of hc's."""
        with self.adapter.Window(self.adapter, 5) as window:
            window.paint(json.loads(window.ask(id).decode("utf-8"))["result"])
            window.send(window.DATA, keys.encode())
            window.send(window.CLOSE)
            window.frame(window.CLOSE)

    def facts(self, id):
        told = self.ask("get", id)[0]
        return dict({each: told[each] for each in ("address", "name", "state", "cwd", "rows", "cols", "parent", "labels", "turn", "status_ms", "created_ms")},
                    title=told["title"] or None, **({"records": told["records"]} if "records" in told else {}))

    def close(self, id):
        self.ask("kill", id)
        self.ask("rm", id)

    def instead(self, script, command=None):
        """It is another program for every call, or only for a [command]."""
        with open(self.PROGRAM) as f:
            own = f.read()
        return Instead(self.PROGRAM, lambda: self.place("if [ $1 = %s ]; then\n%s\nfi\n%s" % (command, script, own) if command else script))

    def silent(self, command=None):
        return self.instead("exec sleep 60", command)

    def says(self, said, code=0, command=None):
        return self.instead("cat <<'EOF'\n%s\nEOF\nexit %d" % (said, code), command)

    def away(self):
        return Instead(self.PROGRAM, lambda: None)

    def stop(self):
        if self.real:
            self.ask("server", "stop")
        else:
            os.unlink(os.path.join(self.folder, "default.sock"))


class SmallBench(Bench):
    apart = listed = True
    folder = os.path.join(HOME, ".small")
    programs = ("keeper.py",)

    def __init__(self, helpers):
        os.makedirs(self.folder)
        with open(os.path.join(self.folder, "keeper"), "w"):
            self.keeper = subprocess.Popen(PYTHON.split() + [os.path.join(HERE, "keeper.py")], env=dict(os.environ, KEEPER_FOR=str(os.getpid())))
        self.adapters = os.path.join(HERE, "small.py"), "system/stream.py"
        self.sent = sent(helpers, *self.adapters)
        self.adapter = self.sent.Small()
        self.door = os.path.join(self.folder, "door")
        until(lambda: os.path.exists(self.door) and self.adapter.ask(5, do="version"))  # its door is there a moment before it listens

    def open(self, name):
        return "s." + self.adapter.ask(5, do="open", name=name, folder=WORK)["id"]

    def person(self, id, keys):
        self.adapter.ask(5, do="type", id=id[2:], typed=keys)

    def facts(self, id):
        told = self.adapter.ask(5, do="one", id=id[2:])
        return {"address": id, "show": told["place"], "name": told["name"], "state": "live", "cwd": told["folder"], "rows": told["rows"], "cols": told["cols"]}

    def close(self, id):
        self.adapter.ask(5, do="end", id=id[2:])
        until(lambda: id not in str(self.adapter.list()))

    def mute(self, id, on):
        self.adapter.ask(5, do="mute", id=id[2:], on=on)

    def silent(self):
        return Answers(self.door, None)

    def says(self, said, code=0):
        return Answers(self.door, said.encode())

    def away(self):
        return Instead(os.path.join(self.folder, "keeper"), lambda: None)

    def off(self):
        """It is there, and does not run."""
        return Instead(self.door, lambda: None)

    def stop(self):
        self.keeper.kill()
        self.keeper.wait()


class Instead:
    """While this lasts a file is another one, or none."""

    def __init__(self, path, place):
        self.path, self.away, self.place = path, "%s.%d" % (path, id(self)), place

    def __enter__(self):
        os.rename(self.path, self.away)
        self.place()

    def __exit__(self, *_):
        os.rename(self.away, self.path)


class Answers(Instead):
    """While this lasts somebody else answers on a socket: [said], or nothing at all."""

    def __init__(self, path, said):
        Instead.__init__(self, path, None)
        self.said, self.kept = said, []

    def __enter__(self):
        """In one step: whoever asks meanwhile must not find that nobody is there."""
        here, self.door = os.getcwd(), socket.socket(socket.AF_UNIX)
        os.chdir(os.path.dirname(self.path))  # a socket's name can have 107 letters, and a folder is easily longer
        self.door.bind("instead")
        os.chdir(here)
        self.door.listen(8)
        threading.Thread(target=self.serve, daemon=True).start()
        os.link(self.path, self.away)
        os.rename(os.path.join(os.path.dirname(self.path), "instead"), self.path)

    def serve(self):
        while True:
            try:
                line = self.door.accept()[0]
            except OSError:
                return
            if self.said is None:
                self.kept.append(line)
            else:
                line.sendall(self.said + b"\n")

    def __exit__(self, *_):
        self.door.close()
        Instead.__exit__(self)


class Phone:
    """What the phone hears of a system that has no stream of its own, with the app open or closed ([back])."""

    def __init__(self, helpers, bench, back=False):
        self.sent, self.lines, self.ended, self.lets_go = sent(helpers, *bench.adapters), [], threading.Event(), False
        self.sent.say, self.sent.TICK = self.hear, 1 if bench.lab else 0.1
        self.system = self.sent.this_system()
        self.system.LOOK = bench.adapter.LOOK
        self.line = threading.Thread(target=self.listen, args=(back,), daemon=True)
        self.line.start()

    def listen(self, back):
        try:
            self.sent.listen(self.system, back)
        except Exception as end:  # of whatever kind: on the phone it is over then
            self.end = type(end).__name__
            self.ended.set()

    def hear(self, line, **form):
        if self.lets_go:
            raise EOFError
        self.lines.append(json.loads(json.dumps(line, **form)))

    def heard(self, count=1):
        """What has come since the last time: [count] lines, or what else there is when nothing more comes. Of a session its state, or that it is
        gone, and of all of them the whole line."""
        until(lambda: len(self.lines) >= count)
        time.sleep(self.sent.TICK * 2.5)
        found, self.lines = self.lines, []
        return [each if "terminals" in each else (each["session"]["address"], self.sent.state_of(each["session"])) if "session" in each else (each["removed"], "gone") for each in found]

    def close(self):
        self.lets_go = True


class Agent:
    """The stand-in for an agent (standin.py, which has the [settings]) in a session of its own, where the person starts it: by hand, with
    something [around] it, by a [script] of hers that goes on when it has ended."""
    SCRIPT = "%s\nsleep 60\n"
    count = 0

    def __init__(self, bench, command="%s", around=None, script=None, **settings):
        Agent.count += 1
        self.bench, self.name = bench, "agent-%d" % Agent.count
        self.folder = os.path.join(OUT, self.name)
        self.argv = PYTHON.split() + [os.path.join(HERE, "standin.py"), self.folder, json.dumps(settings)]
        own = "%s '%s'" % (" ".join(self.argv[:-1]), self.argv[-1])
        if around:
            own = "%s %s" % (around, own)
        if script:
            with open(self.folder + ".sh", "w") as f:
                f.write(script % own)
            own = "bash %s.sh" % self.folder
        self.id = bench.open(self.name)
        bench.person(self.id, command % own + "\r")
        assert until(lambda: os.path.exists(os.path.join(self.folder, "ctl"))), "the agent does not start"

    def do(self, what, **how):
        """Makes it do something (its do has the list), and says what it answers."""
        folder, line = os.open(self.folder, os.O_RDONLY), socket.socket(socket.AF_UNIX)
        line.connect("/proc/self/fd/%d/ctl" % folder)
        os.close(folder)
        line.sendall(json.dumps(dict(how, what=what)).encode() + b"\n")
        said = json.loads(line.makefile("rb").readline().decode("utf-8") or "{}")
        line.close()
        assert "trouble" not in said, said
        return said

    @property
    def pid(self):
        return self.do("state")["pid"]

    def log(self, *kinds):
        with open(os.path.join(self.folder, "log.jsonl"), encoding="utf-8") as f:
            return [each for each in map(json.loads, f.read().split("\n")[:-1]) if any(kind in each for kind in kinds)]

    def got(self, *kinds):
        """What has come of what was typed there, once nothing more comes: each key, each paste, each message."""
        found, before = self.log(*kinds), None
        while found != before:
            time.sleep(0.05)
            found, before = self.log(*kinds), found
        return [each[kind] for each in found for kind in kinds if kind in each]

    def close(self):
        self.bench.close(self.id)


def set_up():
    """A person's machine, with a shell that says little and keeps no history."""
    for number in (signal.SIGHUP, signal.SIGINT):  # a test run in the background ignores these, and all that it starts with it
        signal.signal(number, signal.SIG_DFL)
    os.environ.update(CONTRACT=str(os.getpid()), SHELL=shutil.which("bash") or "/bin/sh", LANG="C.UTF-8")
    for name in ("HC_TERMINAL_ID", "PROMPT_COMMAND"):
        os.environ.pop(name, None)
    for each in (WORK, OUT):
        os.makedirs(each)
    os.chdir(HOME)  # where a call from the phone begins, too
    with open(os.path.join(HOME, ".bashrc"), "w") as f:
        f.write("PS1='desk$ '\nHISTFILE=\n")

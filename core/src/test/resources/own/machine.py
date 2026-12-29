"""A machine with sessions of Yorahm's own system, for the cases of its program (cases.py): HOME is that machine, an empty folder but for the
program, and nothing else is touched. What is asked and said here is what goes over the sockets, without an adapter."""
import base64
import json
import os
import re
import shutil
import signal
import socket
import subprocess
import sys
import time

HOME = os.path.realpath(os.path.expanduser("~"))
FOLDER, WORK = os.path.join(HOME, ".yorahm"), os.path.join(HOME, "work")
PROGRAM = os.path.join(FOLDER, "yorahm.py")
PYTHON = os.environ.get("YORAHM_PYTHON", sys.executable)  # the one that the sessions run with


def until(good, limit=10):
    """What [good] comes to once it is something, or when the time is up."""
    end = time.monotonic() + limit
    while True:
        found = good()
        if found or time.monotonic() > end:
            return found
        time.sleep(0.01)


def lives(pid):
    try:
        with open("/proc/%d/stat" % pid) as f:
            return f.read().rpartition(")")[2].split()[0] != "Z"
    except OSError:
        return False


def slurp(path):
    with open(path, "rb") as f:
        return f.read()


def install(change=lambda program: program, mode=0o700):
    """The program as it was given, or with something changed in it."""
    if not hasattr(install, "own"):
        install.own = slurp(PROGRAM).decode("utf-8")
    text = change(install.own)
    assert change("") == "" or text != install.own, "nothing was changed"
    with open(PROGRAM + ".new", "w", encoding="utf-8") as f:
        f.write(text)
    os.chmod(PROGRAM + ".new", mode)
    os.rename(PROGRAM + ".new", PROGRAM)


def but(old, new):
    """[install] with this in place of that."""
    def change(program):
        assert not program or program.count(old) == 1, "%d times: %s" % (program.count(old), old)
        return program.replace(old, new)
    return change


def connect(id):
    line, folder = socket.socket(socket.AF_UNIX), os.open(FOLDER, os.O_RDONLY)
    try:
        while True:
            try:
                line.connect("/proc/self/fd/%d/%s" % (folder, id))  # a socket's name can have 107 letters, and a folder is easily longer
                line.settimeout(15)
                return line
            except BlockingIOError:  # more at once than can wait there
                time.sleep(0.001)
    finally:
        os.close(folder)


def answer(line):
    """The next line that comes there, None if it ends. What is behind it stays where it is."""
    data = b""
    while not data.endswith(b"\n"):
        seen = line.recv(1 << 16, socket.MSG_PEEK)
        if not seen:
            return None
        data += line.recv(seen.find(b"\n") + 1 or len(seen))
    return json.loads(data.decode("ascii"))


class Session:
    count, all = 0, []

    def __init__(self, id=None, env=None, begin=None, **job):
        """[env]: more variables than the usual. [begin]: the line that says what it is to be, if it is not made out of [job]."""
        Session.count += 1
        self.id = id or "y.%08d" % Session.count
        env = dict({"HOME": HOME, "SHELL": shutil.which("bash"), "PATH": os.environ["PATH"], "LANG": "C.UTF-8", "OWN": os.environ["OWN"]}, **(env or {}))
        self.process = subprocess.Popen([PYTHON, "-I", "-S", PROGRAM, "hold", self.id], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=subprocess.DEVNULL, start_new_session=True, env=env, cwd=HOME)
        try:
            self.process.stdin.write((json.dumps(dict({"name": "one", "folder": WORK}, **job)) if begin is None else begin).encode() + b"\n")
            self.process.stdin.close()
        except OSError:  # it had no use for it
            pass
        Session.all.append(self.process)
        self.said = self.process.stdout.readline().decode("utf-8").rstrip("\n")
        self.pid = self.process.pid
        if self.said == "ready":
            until(lambda: "desk$" in (self.quietly(do="read") or {}).get("text", ""))

    @classmethod
    def end_all(cls):
        """What a case that broke off has left."""
        for process in cls.all:
            if process.poll() is None:
                process.kill()
                process.wait()
        cls.all = []
        for name in os.listdir(FOLDER):
            if name.startswith("y."):
                os.unlink(os.path.join(FOLDER, name))

    def ask(self, **q):
        line = connect(self.id)
        try:
            line.sendall(json.dumps(q).encode() + b"\n")
            return answer(line)
        finally:
            line.close()

    def quietly(self, **q):
        """[ask] where it may be that nobody answers."""
        try:
            return self.ask(**q)
        except (OSError, ValueError):
            return None

    def get(self):
        return self.ask(do="get")

    def text(self):
        return self.ask(do="read").get("text", "")

    def type(self, text, mark=None):
        """Types it, on the look that is right now if none is given."""
        keys, end = base64.b64encode(text if isinstance(text, bytes) else text.encode("utf-8")).decode(), time.monotonic() + 10
        while True:
            said = self.ask(do="type", keys=keys, mark=self.get()["mark"] if mark is None else mark)
            if mark is not None or said.get("no") != "changed":
                return said
            assert time.monotonic() < end, "it never holds still"

    def run(self, command, seen=None, limit=10):
        """Types a command, and waits for what is to be seen of it, or for the next prompt."""
        self.type(command + "\r")
        prompt = "desk$" if seen is None else ""
        if seen is None:
            seen = "end of %d" % time.monotonic_ns() if hasattr(time, "monotonic_ns") else "end of %f" % time.monotonic()
            self.type("echo '%s'\r" % seen.replace("end", "e''nd"))
        assert until(lambda: (lambda text: seen in text and text.rstrip().endswith(prompt))(self.text()), limit), "nothing of 「%s」: %s" % (seen, self.text().rstrip()[-600:])

    def writes(self, text, seen=None):
        """Something is written there by a program, just as it is."""
        Session.count += 1
        path = os.path.join(HOME, "written-%d" % Session.count)
        with open(path, "wb") as f:
            f.write(text.encode("utf-8") if isinstance(text, str) else text)
        self.run("cat " + path, seen)

    def program(self, code, *args):
        """A Python program in front of it. OUT is a file of its own, whose name comes back."""
        Session.count += 1
        path = os.path.join(HOME, "program-%d.py" % Session.count)
        with open(path, "w", encoding="utf-8") as f:
            raw = "tty.setraw(0)\n" * code.startswith("tty.setraw(0)\n")  # before it says that it has begun: what is typed until then it may never get
            f.write("import json, os, select, signal, sys, termios, time, tty\nOUT = %r\ndef out(text): os.write(1, text.encode())\n%sopen(OUT + '.begun', 'w').close()\n%s\n" % (path + ".out", raw, code[len(raw):]))
        self.type("%s -SE %s\r" % (sys.executable, path))
        assert until(lambda: os.path.exists(path + ".out.begun")), self.text()[-600:]
        return path + ".out"

    def quit(self):
        """The program in front ends at a q. What is typed before it has ended it would take for itself."""
        self.type("q")
        assert until(lambda: (lambda told: told["front"] == told["shell"])(self.get())), self.text()[-600:]

    def note(self):
        try:
            return json.loads(slurp(os.path.join(FOLDER, self.id + ".json")).decode("utf-8"))
        except OSError:
            return None

    def end(self):
        """Asks it to end, and says what it said to that once its line has ended too."""
        try:
            line = connect(self.id)
        except OSError:
            return None
        line.sendall(b'{"do": "end"}\n')
        said = answer(line)
        assert not line.recv(1)
        line.close()
        self.process.wait(5)
        return said


class Window:
    """A person's window on a session: the answer to attach, and all that comes behind it."""

    def __init__(self, session, rows=None, cols=None, lines=0):
        self.session, self.line, self.open, data = session, connect(session.id), True, b""
        self.line.sendall(json.dumps({"do": "attach", "rows": rows, "cols": cols, "lines": lines}).encode() + b"\n")
        while b"\n" not in data:
            more = self.line.recv(1 << 16)
            assert more, "it has closed"
            data += more
        said, _, self.came = data.partition(b"\n")
        self.said = json.loads(said.decode("ascii"))
        self.line.settimeout(0)

    def read(self, quiet=0.15):
        """What has come by now, once nothing more comes for a moment, or after two seconds."""
        end, last = time.monotonic() + quiet, time.monotonic() + 2
        while self.open and time.monotonic() < min(end, last):
            try:
                more = self.line.recv(1 << 20)
            except BlockingIOError:
                time.sleep(0.005)
                continue
            except OSError:
                more = b""
            self.open, self.came, end = bool(more), self.came + more, time.monotonic() + quiet
        return self.came.decode("utf-8")

    def type(self, text):
        self.line.sendall(text.encode("utf-8"))

    def size(self, rows, cols):
        return self.session.ask(do="size", window=self.said["window"], rows=rows, cols=cols)

    def close(self):
        self.line.close()
        self.open = False


def memory(pid):
    """KB that it has for itself alone, what it has only read of files not among them."""
    return sum(int(n) for n in re.findall(r"^Private_Dirty:\s+(\d+)", slurp("/proc/%d/smaps_rollup" % pid).decode(), re.M))


def used(pid):
    """For how many seconds it has used the processor in all."""
    return sum(map(int, slurp("/proc/%d/stat" % pid).rpartition(b")")[2].split()[11:13])) / float(os.sysconf("SC_CLK_TCK"))


def wakes(pid):
    """How often it has gone to sleep and been woken."""
    return int(re.search(r"^voluntary_ctxt_switches:\s+(\d+)", slurp("/proc/%d/status" % pid).decode(), re.M).group(1))


def set_up():
    """A shell that says little and keeps no history. A session outlives whoever has begun it, but not this run, however that ends: each has somebody
    beside it who waits for that. By then the number of its process can be another one's, or have been so from the start, if it broke down at once."""
    os.makedirs(WORK)
    os.environ["OWN"] = str(os.getpid())
    with open(os.path.join(HOME, ".profile"), "w") as f:
        f.write("PS1='desk$ '\n")
    with open(os.path.join(HOME, ".bash_profile"), "w") as f:
        f.write("PS1='desk$ '\nHISTFILE=\n(session=$PPID; while [ -e /proc/$OWN ]; do sleep 1; done; grep -qF $HOME/.yorahm/yorahm.py /proc/$session/cmdline && kill -9 $session) </dev/null >/dev/null 2>&1 & disown\n")
    signal.signal(signal.SIGCHLD, signal.SIG_DFL)

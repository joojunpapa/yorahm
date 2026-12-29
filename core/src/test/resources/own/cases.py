"""What the program of a session of Yorahm's own system does: asked over its socket, as an adapter asks it, with the person's shell and programs in
it, which are real ones.

    cases.py <the program> [case ...]
    cases.py <the program> state        a line for states.jsonl: what this version of the program hands over when it is renewed

HOME is a folder of its own, with the program where it belongs. For each thing that is looked at a line of JSON comes: its case, what it is, whether
it is so, and if not, what was there."""
import ast
import base64
import importlib.util
import json
import os
import random
import re
import resource
import shutil
import signal
import socket
import stat
import subprocess
import sys
import threading
import time
import traceback

from machine import FOLDER, HOME, PROGRAM, PYTHON, WORK, Session, Window, answer, but, connect, install, lives, memory, set_up, slurp, until, used, wakes

KINDS = {  # of the facts, and what an adapter takes there
    "id": str, "name": (str, type(None)), "folder": str, "parent": (str, type(None)), "labels": dict, "created_ms": int, "shell": int, "front": int, "rows": int, "cols": int,
    "title": str, "modes": list, "keyboard": list, "mark": int, "typed": (list, type(None)), "words": list, "records": dict, "windows": list, "faults": list, "program": int, "version": str}
RAW = "tty.setraw(0)\n"
# Reads keys and writes down what it gets, until a q comes.
READS = RAW + "while True:\n    data = os.read(0, 9999)\n    with open(OUT, 'ab') as f:\n        f.write(data)\n    if data.endswith(b'q'):\n        break\n"
# The same, but not before it is told to, and slower: until then it stands still.
STANDS = RAW + "while not os.path.exists(OUT + '.go'):\n    time.sleep(0.02)\n" + READS[len(RAW):]
BEGINS, ENDS = b"\x1b[200~", b"\x1b[201~"  # a paste
DRAWS = RAW + """out("\\x1b[?1049h\\x1b[?2004h\\x1b[?25l\\x1b[>1u")
n = 0
while not select.select([0], [], [], 0.01)[0]:
    n += 1
    size = os.get_terminal_size(0)
    out("\\x1b[?2026h\\x1b[H" + "".join("\\x1b[%d;1H\\x1b[2K\\x1b[38;5;%dmrow %d \\ud55c\\uae00 %d\\x1b[m" % (y + 1, (n + y) % 256, y, n) for y in range(size.lines - 1)) + "\\x1b[?2026l")
out("\\x1b[%d;1Hit has come to rest" % size.lines)
while b"q" not in os.read(0, 99):
    pass
out("\\x1b[<u\\x1b[?25h\\x1b[?2004l\\x1b[?1049l")
"""
# A later version that shares nothing with this program: it knows only what each of them is promised, and writes down what it was handed.
LATER = """import fcntl, json, os, signal, socket, struct, sys
ident, (shell, terminal, inner, door, asker, state) = sys.argv[2], map(int, sys.argv[3:])
stat = lambda pid: open("/proc/%d/stat" % pid).read().rpartition(")")[2].split()
seen = {"called": sys.argv[1], "id": ident, "pid": os.getpid(), "flags": [sys.flags.isolated, sys.flags.no_site], "names": sorted(set(os.environ) - {"LC_CTYPE"}), "folder": os.getcwd(), "shell": shell, "its": stat(shell)[:2],
        "open": sorted(fd for fd in map(int, os.listdir("/proc/self/fd")) if fd > 2 and os.path.exists("/proc/self/fd/%d" % fd)), "handed": sorted((terminal, inner, door, asker, state)), "from": os.lseek(state, 0, os.SEEK_CUR),
        "ends": [os.ttyname(inner), "/dev/pts/%d" % struct.unpack("I", fcntl.ioctl(terminal, 0x80045430, bytes(4)))[0]]}
door, asker = [socket.socket(socket.AF_UNIX, socket.SOCK_STREAM, fileno=each) for each in (door, asker)]
seen["door"] = [door.getsockopt(socket.SOL_SOCKET, socket.SO_ACCEPTCONN), repr(door.getsockname())]
with os.fdopen(state, "rb") as f:
    seen["state"] = left = json.loads(f.read().decode("ascii"))
door.setblocking(True), asker.setblocking(True)
asker.sendall(b'{"renewed": true}\\n')
seen["asked"] = asker.recv(99).decode()  # nothing if he has had what he wanted, and has gone
with open(OUT, "a") as f:
    f.write(json.dumps(seen) + "\\n")
if seen["asked"]:
    asker.sendall(json.dumps(left["facts"]).encode() + b"\\n")
while True:
    line = door.accept()[0]
    do = json.loads(line.recv(9999).decode())["do"]
    line.sendall(json.dumps({"later": do, "facts": left["facts"]}).encode() + b"\\n")
    if do == "end":
        os.kill(shell, signal.SIGKILL)
        os._exit(0)
"""


class Cases:
    def __init__(self):
        self.began = time.monotonic()

    def say(self, case, what, good, *there):
        line = {"case": case, "what": what, "ok": bool(good), "at": round(time.monotonic() - self.began, 2)}
        print(json.dumps(line if good else dict(line, there=repr(there)[:1500])), flush=True)

    def files(self):
        return sorted(os.listdir(FOLDER))

    def called(self, ident):
        """The processes that have the program of this session on their command line."""
        found = []
        for pid in filter(str.isdigit, os.listdir("/proc")):
            try:
                found += [pid] * (b"\0".join([PROGRAM.encode(), b"hold", ident.encode()]) in slurp("/proc/%s/cmdline" % pid))
            except OSError:  # it has just ended
                pass
        return found

    def go(self, out):
        """What STANDS stands still for."""
        open(out + ".go", "w").close()

    def got(self, out, wanted=None):
        """What a program has read by now, or once it has [wanted]."""
        def read():
            return slurp(out) if os.path.exists(out) else b""
        until(lambda: read() == wanted, 3) if wanted is not None else time.sleep(0.2)
        return read()

    def busy(self, session, seconds=0.5):
        """How much of that time its program has used the processor for."""
        before = used(session.pid)
        time.sleep(seconds)
        return used(session.pid) - before

    def named(self, session):
        """Neither its name nor its command line has anything of Python's, and that ends with its session."""
        argv = slurp("/proc/%d/cmdline" % session.pid).rstrip(b"\0").split(b"\0")
        return argv == [b"yorahm", PROGRAM.encode(), b"hold", session.id.encode()] and slurp("/proc/%d/comm" % session.pid) == b"yorahm\n"

    def handed(self, pid):
        """The open files that a process would hand on to the next that it starts, beside its first three."""
        found = []
        for fd in os.listdir("/proc/%d/fdinfo" % pid):
            try:
                flags = int(re.search(rb"flags:\s+(\d+)", slurp("/proc/%d/fdinfo/%s" % (pid, fd))).group(1), 8)
                found += [fd] * (int(fd) > 2 and not flags & os.O_CLOEXEC)
            except OSError:  # it was closed meanwhile
                pass
        return found

    # --- how it begins

    def case_begin(self):
        os.umask(0)
        one = Session(name="site 한글", parent="y.aaaaaaaa", labels={"yorahm.place": "right"})
        os.umask(0o022)
        told, status = one.get(), slurp("/proc/%d/status" % one.pid).decode()
        self.say("begin", "it says ready, and can be asked", one.said == "ready" and told["program"] == 1, one.said, told)
        self.say("begin", "each fact is there, and of its kind", set(told) == set(KINDS) and all(isinstance(told[name], kind) for name, kind in KINDS.items()), told)
        self.say("begin", "what it was told to be", (told["name"], told["folder"], told["parent"], told["labels"]) == ("site 한글", WORK, "y.aaaaaaaa", {"yorahm.place": "right"}), told)
        self.say("begin", "120 rows of 200, no title, no words, nobody has it open", (told["rows"], told["cols"], told["title"], told["words"], told["windows"], told["typed"], told["faults"]) == (120, 200, "", [], [], None, [0, None]), told)
        modes = {name: oct(stat.S_IMODE(os.lstat(os.path.join(FOLDER, name)).st_mode)) for name in self.files()}
        self.say("begin", "only this account can open its socket and its note, also where all files are open to all", modes == {"yorahm.py": "0o700", one.id: "0o600", one.id + ".json": "0o600"}, modes)
        note = one.note()
        self.say("begin", "its note has what it takes to open it again", {name: note[name] for name in ("name", "folder", "parent", "labels", "app")} == dict(name="site 한글", folder=WORK, parent="y.aaaaaaaa", labels={"yorahm.place": "right"}, app=None)
                 and note["created_ms"] == told["created_ms"] and re.fullmatch(r"[0-9a-f-]{36} \d+", note["start"]) and set(note) == {"name", "folder", "parent", "labels", "app", "created_ms", "machine", "start"}, note)
        self.say("begin", "nobody meets it who ends all Pythons, and it is found by its session", self.named(one), slurp("/proc/%d/cmdline" % one.pid))
        limits = re.search(r"Max core file size\s+(\S+)", slurp("/proc/%d/limits" % one.pid).decode()).group(1)
        self.say("begin", "its memory goes into no file if it breaks down, nor to a program that takes such things", limits == ("1" if resource.getrlimit(resource.RLIMIT_CORE)[1] else "0") and int(slurp("/proc/%d/coredump_filter" % one.pid), 16) == 0, limits)
        shell = told["shell"]
        self.say("begin", "that is so for itself and not for the shell", re.search(r"Max core file size\s+(\S+)", slurp("/proc/%d/limits" % shell).decode()).group(1) == re.search(r"Max core file size\s+(\S+)", slurp("/proc/self/limits").decode()).group(1)
                 and slurp("/proc/%d/coredump_filter" % shell) == slurp("/proc/self/coredump_filter"))
        ends = {fd: os.readlink("/proc/%d/fd/%s" % (one.pid, fd)) for fd in os.listdir("/proc/%d/fd" % one.pid)}
        self.say("begin", "it has let go of its input and output, and of the folder where it was begun", all(ends[fd] == "/dev/null" for fd in "012") and os.readlink("/proc/%d/cwd" % one.pid) == "/" and not any("(deleted)" in each for each in ends.values()), ends)
        self.say("begin", "the person's login shell is in front, in that folder", slurp("/proc/%d/cmdline" % shell).startswith(b"-bash\0") and os.readlink("/proc/%d/cwd" % shell) == WORK and told["front"] == shell and "SigBlk:\t0000000000000000" in status, slurp("/proc/%d/cmdline" % shell))
        env = dict(each.split(b"=", 1) for each in slurp("/proc/%d/environ" % shell).split(b"\0") if each)
        self.say("begin", "with the variables that it was started with, and what tells which terminal and session this is", {name.decode(): env.get(name, b"").decode() for name in (b"HOME", b"LANG", b"OWN", b"TERM", b"COLORTERM", b"TERM_PROGRAM", b"YORAHM_SESSION")} == {
            "HOME": HOME, "LANG": "C.UTF-8", "OWN": os.environ["OWN"], "TERM": "xterm-256color", "COLORTERM": "truecolor", "TERM_PROGRAM": "yorahm", "YORAHM_SESSION": one.id} and one.id.encode() not in slurp("/proc/%d/environ" % one.pid), env)
        one.run("umask", "\n0000\n")
        self.say("begin", "the shell gives its files the rights that they have elsewhere, though the socket has fewer", "\n0000\n" in one.text(), one.text().rstrip()[-60:])
        one.type("cat\r")
        until(lambda: one.get()["front"] != shell)
        one.type("가나\x7f다\r")
        self.say("begin", "backspace takes a whole letter, also where no shell looks after the line", until(lambda: "\n가다\n" in one.text()), one.text().rstrip())
        one.type("\x03")
        one.end()
        plain = Session(env={"SHELL": "/bin/sh"})  # bash closes what it was handed, this one does not
        self.say("begin", "nothing that the program has open is handed to the shell", set(os.listdir("/proc/%d/fd" % plain.get()["shell"])) <= {"0", "1", "2", "10", "255"}, os.listdir("/proc/%d/fd" % plain.get()["shell"]))
        plain.end()
        small = Session(rows=30, cols=90, name=None)
        self.say("begin", "of the size that it was told, without a name", (small.get()["rows"], small.get()["cols"], small.get()["name"]) == (30, 90, None) and (small.run("stty size"), "30 90" in small.text())[1], small.get())
        small.end()
        # A script that starts something with & has it ignore ctrl+C, and that would go on into the shell and all that runs there.
        ignores = "import os, resource, signal, sys; os.environ.pop('LC_CTYPE', None); resource.setrlimit(resource.RLIMIT_CORE, (0, 0)); [signal.signal(n, signal.SIG_IGN) for n in (1, 2, 3, 13, 15, 20)]; signal.pthread_sigmask(signal.SIG_BLOCK, [15, 17]); os.execv(sys.argv[1], sys.argv[1:])"
        ident, job = "y.ignoring", json.dumps({"folder": WORK}).encode() + b"\n"
        held = subprocess.Popen([sys.executable, "-c", ignores, PYTHON, "-I", "-S", PROGRAM, "hold", ident], stdin=subprocess.PIPE, stdout=subprocess.PIPE, start_new_session=True,
                                env={name: value for name, value in dict(os.environ, SHELL=shutil.which("bash")).items() if name not in ("LANG", "LC_ALL", "LC_CTYPE")})
        Session.all.append(held)
        held.stdin.write(job), held.stdin.close(), held.stdout.readline()
        other = Session.__new__(Session)
        other.id, other.process = ident, held
        until(lambda: "desk$" in other.text())
        other.type("sleep 60\r")
        until(lambda: other.get()["front"] != other.get()["shell"])
        until(lambda: b"sleep" in slurp("/proc/%d/cmdline" % other.get()["front"]))
        names = {each.partition(b"=")[0] for each in slurp("/proc/%d/environ" % other.get()["shell"]).split(b"\0")}
        self.say("begin", "where no language is set there is none in the shell either: Python adds one, for itself", b"HOME" in names and not names & {b"LANG", b"LC_ALL", b"LC_CTYPE"}, names)
        # Not at the first look: some programs ignore one by themselves for a moment as they begin.
        kept = lambda: [name for name in ("SigIgn", "SigBlk") if int(re.search(name + r":\s+(\w+)", slurp("/proc/%d/status" % other.get()["front"]).decode()).group(1), 16)]
        self.say("begin", "no signal is ignored or held back for what runs there, though it was for whoever has started it", until(lambda: not kept()), kept())
        other.type("\x03")
        self.say("begin", "ctrl+C works there, also if it was started by somebody who ignores that", until(lambda: other.get()["front"] == other.get()["shell"]))
        status = dict(re.findall(r"(Sig\w+):\s+(\w+)", slurp("/proc/%d/status" % held.pid).decode()))
        self.say("begin", "nor for the program itself: what ends all of a login ends it too", not int(status["SigIgn"], 16) & (1 << 0 | 1 << 1 | 1 << 14) and int(status["SigBlk"], 16) == 0, status)
        self.say("begin", "nor would anything be in its memory where such files are forbidden: a program that takes them gets them all the same", int(slurp("/proc/%d/coredump_filter" % held.pid), 16) == 0)
        other.ask(do="renew")
        self.say("begin", "once it was renewed there is one of it: whoever took the shell's part when that was tried is gone", until(lambda: self.called(ident) == [str(held.pid)]), self.called(ident))
        other.type("exit\r")
        self.say("begin", "it hears that its shell has ended, also if whoever started it has kept that from itself", until(lambda: ident not in self.files()), self.files())

    def case_refused(self):
        os.makedirs(os.path.join(HOME, "locked"), 0o600)
        first = Session()
        before = self.files()
        for what, how in (("an id that is none", {"id": "../../x"}), ("another one", {"id": "y.short"}), ("a folder that is not there", {"folder": "/no/such/folder"}), ("a file in place of a folder", {"folder": PROGRAM}),
                          ("a shell that is not there", {"env": {"SHELL": "/no/such/shell"}}), ("no folder", {"folder": None}), ("a name that is no text", {"name": 5}), ("labels that are none", {"labels": {"a": 1}}), ("labels in a list", {"labels": ["a"]}),
                          ("rows that are none", {"rows": "many"}), ("no JSON", {"begin": "{nonsense"}), ("a list", {"begin": "[1]"}), ("nothing", {"begin": ""}), ("a session that is there", {"id": first.id})) + ((
                          ("a folder that nobody may enter", {"folder": os.path.join(HOME, "locked")}),) if os.getuid() else ()):
            session = Session(**how)
            code = session.process.wait(5)
            self.say("refused", "%s - it says why not, and leaves nothing" % what, session.said and session.said != "ready" and code and self.files() == before, session.said, code, self.files())
            if what in ("an id that is none", "a folder that is not there", "a session that is there"):
                self.say("refused", "%s - in words that a person can be shown" % what, session.said in ("that is no id", "No such file or directory", "Address already in use"), session.said)
        self.say("refused", "the session that is there goes on", first.get()["shell"] and first.end() == {"ended": True, "program": 1, "version": first.said and "1"})
        gone = Session.__new__(Session)
        gone.id = "y.whogone0"
        held = subprocess.Popen([PYTHON, "-I", "-S", PROGRAM, "hold", gone.id], stdin=subprocess.PIPE, stdout=subprocess.PIPE, start_new_session=True, env=dict(os.environ, SHELL=shutil.which("bash")))
        held.stdout.close()
        held.stdin.write(json.dumps({"folder": WORK}).encode() + b"\n"), held.stdin.close()
        gone.process = held
        self.say("refused", "whoever has begun it is gone before it is ready - it is there all the same", until(lambda: os.path.exists(os.path.join(FOLDER, gone.id + ".json"))) and gone.get()["shell"], self.files())
        gone.end()

    # --- what it is asked

    def case_questions(self):
        one = Session()
        window = Window(one)
        shell, whole = one.get()["shell"], {"get": {}, "read": {"lines": 3}, "type": {"keys": "eA==", "mark": 0}, "label": {"name": "a", "value": "b"}, "attach": {"rows": 30, "cols": 90, "lines": 3}, "size": {"window": window.said["window"], "rows": 30, "cols": 90}, "end": {}, "renew": {}}
        needed = {"type": ("keys", "mark"), "label": ("name",), "size": ("window", "rows", "cols")}
        others = [None, 5, -1, 1.5, 10 ** 30, "5", "", True, [], [1], {}, {"a": 1}]
        asked = 0
        for do, fields in whole.items():
            if do not in ("end", "renew", "attach"):
                said = one.ask(do=do, **dict(fields, more="than it knows"))
                self.say("questions", "%s, with something more that nobody knows - as without" % do, "why" not in said, said)
            for name, right in fields.items():
                wrong = {}
                for value in others + ["left out"]:
                    q = dict(fields, do=do, **{name: value})
                    if value == "left out":
                        del q[name]
                    kind = type(right) is type(value) or value in (None, "left out") and name not in needed.get(do, ())
                    if kind and not (name == "keys" or name != "window" and do == "size" and value == -1):
                        continue  # that is a form it knows
                    said, asked = one.ask(**q), asked + 1
                    if said.get("no") != "cannot" or set(said) != {"no", "why", "program", "version"}:
                        wrong[repr(value)] = said
                self.say("questions", "%s, and %s is something else or left out - cannot" % (do, name), not wrong, wrong)
        for what, line in (("no JSON", b"nonsense"), ("half of it", b'{"do": "ge'), ("other letters", b"\xff\xfe\x00"), ("nothing", b""), ("a number", b"5"), ("a list", b'["get"]'), ("null", b"null"), ("a hundred thousand brackets", b"[" * 100000), ("a number without end", b'{"do": "read", "lines": 1e999}'),
                           ("one with five thousand digits", b'{"do": "read", "lines": ' + b"9" * 5000 + b"}"), ("no such thing", b'{"do": "fly"}'), ("nothing to do", b"{}"), ("to do a list", b'{"do": ["get"]}'), ("to do null", b'{"do": null}'), ("the same twice", b'{"do": "get", "do": 7}'), ("NaN", b'{"do": "read", "lines": NaN}')):
            connection = connect(one.id)
            connection.sendall(line + b"\n" + b'{"do": "get"}\n')
            said, then = answer(connection), answer(connection)
            connection.close()
            self.say("questions", "%s - cannot, and the next question on that connection is answered" % what, said.get("no") == "cannot" and then["shell"] == shell, said)
        connection = connect(one.id)
        for letter in b'{"do": "get"}\n':
            connection.sendall(bytes([letter]))
            time.sleep(0.001)
        self.say("questions", "one that comes letter for letter is answered", answer(connection)["shell"] == shell)
        try:
            connection.sendall(b"x" * (3 << 20))  # without an end
        except OSError:
            pass
        said = answer(connection)
        connection.close()
        self.say("questions", "one of three million letters - cannot, and it is not waited for its end", said and said["no"] == "cannot", said)
        for lines in (0, 5, 10 ** 9, -5):
            said = one.ask(do="read", lines=lines)
            self.say("questions", "%d lines over the screen - as many as there are" % lines, said["text"].count("\n") + 1 == len(said["looks"]) == said["rows"], said["rows"])
        one.writes("so many words that an answer is a long one " * 500 + "\r\n")
        greedy, before = connect(one.id), memory(one.pid)
        greedy.sendall(b'{"do": "read"}\n' * 1500)
        greedy.shutdown(socket.SHUT_WR)
        until(lambda: greedy.recv(1, socket.MSG_PEEK))
        began = time.monotonic()
        shown, took, grown = one.text(), time.monotonic() - began, memory(one.pid) - before
        with greedy.makefile("rb") as f:
            answers = sum(json.loads(line.decode("ascii"))["text"] == shown for line in f)
        greedy.close()
        self.say("questions", "one asks 1500 times and takes no answer - others are answered meanwhile, and it does not grow. Once it takes them they are all there", answers == 1500 and took < 3 and grown < 1500, answers, took, grown)
        self.say("questions", "it is the same session with the same shell, and there was no fault in it", one.get()["shell"] == shell and one.get()["faults"] == [0, None] and asked > 60, one.get(), asked)
        one.end()

    def case_type(self):
        one = Session()
        out = one.program(READS)
        mark = one.get()["mark"]
        said = one.type("a", mark)
        self.say("type", "on the look that is right - typed, and it gets a new mark", said["mark"] == mark + 1 and until(lambda: os.path.exists(out) and slurp(out) == b"a"), said)
        self.say("type", "the same once more - changed, and nothing is typed", one.type("b", mark)["no"] == "changed" and (time.sleep(0.1), slurp(out))[1] == b"a", slurp(out))
        self.say("type", "without a mark, or what is no base64, or nothing at all - cannot", all(one.ask(do="type", mark=one.get()["mark"], keys=keys)["no"] == "cannot" for keys in ("%%%", "YQ", "YQ=", "YQ==YQ==", "Y Q==", "", "한글", "YR==")) and slurp(out) == b"a", slurp(out))
        os.unlink(out)
        words = ("줄 %d of many, with words\r" * 5000 % tuple(range(5000))).encode("utf-8")
        said = one.type(words)
        self.say("type", "a hundred and eighty kilobytes - each letter, and it is told once all are in", "mark" in said and until(lambda: os.path.exists(out) and slurp(out) == words), said, len(words))
        both, threads = [], [threading.Thread(target=lambda: both.append(one.type("x", one.get()["mark"]))) for _ in range(20)]
        for each in threads:
            each.start()
        for each in threads:
            each.join()
        typed = until(lambda: slurp(out)[len(words):] == b"x" * sum("no" not in said for said in both))
        self.say("type", "twenty at the same time - each that was told so is typed, and no other", typed and all(said.get("no", "changed") == "changed" for said in both), both, slurp(out)[len(words):])
        one.quit()
        one.run("true")

        one.program(RAW + "while not os.path.exists(OUT + '.go'):\n    time.sleep(0.05)\nout('it reads: %d' % len(os.read(0, 1 << 20)))\nwhile select.select([0], [], [], 0.3)[0]:\n    out(' %d' % len(os.read(0, 1 << 20)))\nout(' that was all')")
        began, answers, line = time.monotonic(), [], connect(one.id)
        line.sendall(json.dumps({"do": "type", "mark": one.get()["mark"], "keys": base64.b64encode(b"k" * 300000).decode()}).encode() + b"\n")
        time.sleep(0.1)
        while time.monotonic() - began < 0.6:
            asked = time.monotonic()
            answers.append((one.get()["shell"] > 0, time.monotonic() - asked < 0.3))
        second = one.ask(do="type", mark=one.get()["mark"], keys="eA==")
        said, took = answer(line), time.monotonic() - began
        line.close()
        self.say("type", "a program that reads nothing - told after a second, with how much went in", said["no"] == "full" and 0 < said["typed"] < 300000 and 0.9 < took < 5, said, took)
        self.say("type", "others are answered in the meantime, and nobody else can type there", set(answers) == {(True, True)} and len(answers) > 5 and (second["no"], second["typed"]) == ("full", 0), second, len(answers))
        out = [os.path.join(HOME, name) for name in os.listdir(HOME) if name.endswith(".py")]
        for each in out:
            open(each + ".out.go", "w").close()
        assert until(lambda: "that was all" in one.text()), one.text()[-300:]
        read = sum(map(int, re.search(r"it reads: ([\d ]+)", one.text()).group(1).split()))
        self.say("type", "nothing of the rest goes in later", read == said["typed"], read, said)
        one.end()
        one = Session()
        one.program(RAW + "time.sleep(60)")
        line = connect(one.id)
        line.sendall(json.dumps({"do": "type", "mark": one.get()["mark"], "keys": base64.b64encode(b"k" * 300000).decode()}).encode() + b"\n" + b'{"do": "get"}\n')
        said = answer(line), answer(line)
        line.close()
        self.say("type", "he asks something else right behind it - he is told what became of his keys first", said[0].get("no") == "full" and "shell" in said[1], said[0], sorted(said[1]))
        one.end()

        one = Session()
        one.program(RAW + "time.sleep(60)")
        line = connect(one.id)
        line.sendall(json.dumps({"do": "type", "mark": one.get()["mark"], "keys": base64.b64encode(b"k" * 300000).decode()}).encode() + b"\n")
        time.sleep(0.2)
        line.close()
        began, said = time.monotonic(), one.type("k" * 300000)
        self.say("type", "who types leaves in the midst of it - what waited is dropped, and the next one has a second of its own", said["no"] == "full" and time.monotonic() - began > 0.9 and one.get()["faults"] == [0, None], said, time.monotonic() - began)
        one.end()

    def case_paste(self):
        """An agent shows nothing of a paste before its end, and until then it takes all for more of it, whoever types that."""
        one = Session()
        for what, leaves in (("told so", False), ("he has gone by then", True)):  # one letter more in front, so that not both are cut between two letters
            line = b"x" * leaves + "줄이 긴 글\n".replace(" ", "없").encode("utf-8") * 12000
            out = one.program(STANDS)
            asker = connect(one.id)
            asker.sendall(json.dumps({"do": "type", "mark": one.get()["mark"], "keys": base64.b64encode(BEGINS + line + ENDS).decode()}).encode() + b"\n")
            time.sleep(0.3)
            said = None if leaves else answer(asker)
            asker.close()
            until(lambda: "no" not in one.get())
            self.go(out)
            until(lambda: self.got(out).endswith(ENDS), 3)
            then = one.type("the next words")
            got = self.got(out)
            whole = got[len(BEGINS):got.find(ENDS)]
            self.say("paste", "one that somebody types is too long for a program that reads nothing just then - what went in has an end, %s, and the next words come behind that" % what,
                     "no" not in then and got == BEGINS + whole + ENDS + b"the next words" and line.startswith(whole) and len(whole) > 1000 and (leaves or (said["no"], said["typed"]) == ("full", len(BEGINS + whole))), said, then, got[:20], got[-60:])
            self.say("paste", "%s - and no letter is parted" % what, whole and whole.decode("utf-8", "replace").count("\ufffd") == 0, whole[-20:])
            one.quit()

        out, hers, other = one.program(READS), Window(one), Window(one)
        hers.type("\x1b[200~her first line")
        first = self.got(out, BEGINS + b"her first line")
        said = one.type("x", one.get()["mark"])
        hers.type(" and the rest\x1b[201~")
        got = self.got(out, BEGINS + b"her first line and the rest" + ENDS)
        self.say("paste", "a person's comes piece by piece - whoever types meanwhile is told that it stands otherwise, and nothing of his goes in", first == BEGINS + b"her first line" and said.get("no") == "changed" and got == BEGINS + b"her first line and the rest" + ENDS, first, said, got)
        said = one.type("x", one.get()["mark"])
        self.say("paste", "it has come to its end - he can", "no" not in said and self.got(out, got + b"x") == got + b"x", said, self.got(out))
        os.unlink(out)
        hers.type("\x1b[200~one")
        self.got(out, BEGINS + b"one"), time.sleep(1.2)
        said = [one.type("x", one.get()["mark"]), one.type("x")]
        hers.type("two"), hers.type("three\x1b[201~y")
        wanted = BEGINS + b"one" + ENDS + b"x" + BEGINS + b"twothree" + ENDS + b"y"
        got = self.got(out, wanted)
        self.say("paste", "nothing more comes of it for a second - it is ended for him, and what comes of it later is a paste of its own", [each.get("no") for each in said] == ["changed", None] and got == wanted, said, got)
        os.unlink(out)
        hers.type("\x1b[200~one")
        self.got(out, BEGINS + b"one")
        other.type("z")
        self.got(out, BEGINS + b"one" + ENDS + b"z")
        hers.type("\x1b[201~two")
        wanted = BEGINS + b"one" + ENDS + b"ztwo"
        got = self.got(out, wanted)
        self.say("paste", "somebody else types in another window - not into it, and at once; and what comes is no empty paste", got == wanted, got)
        os.unlink(out)
        for piece in (BEGINS[:4], BEGINS[4:], "가나".encode()[:4], "나".encode()[1:] + ENDS[:3], ENDS[3:], BEGINS, b"last" + "다".encode()[:2]):
            hers.line.sendall(piece)
            time.sleep(0.05)
        hers.close()
        wanted = BEGINS + "가나".encode() + ENDS + BEGINS + b"last" + ENDS
        got = self.got(out, wanted)
        self.say("paste", "its marks and letters come in pieces, and her window is closed in the midst of the next - whole letters only, and it is ended", got == wanted, got)
        os.unlink(out)
        hers = Window(one)
        hers.line.sendall(BEGINS + "가".encode()[:2]), time.sleep(0.1), hers.close()
        other.type("a")
        got = self.got(out, b"a")
        self.say("paste", "it is closed before there was a whole letter - no paste at all: one of nothing has an agent look for a picture in the clipboard", got == b"a", got)
        other.type("q"), other.close()
        until(lambda: one.get()["front"] == one.get()["shell"])
        out = one.program(READS.replace("if data.endswith(b'q')", "if b'one' in data:\n        out('\\x1b[6n')\n    if data.endswith(b'q')"))
        hers = Window(one)
        hers.type("\x1b[200~one")
        until(lambda: b"R" in self.got(out), 3)
        hers.type("two\x1b[201~")
        got = self.got(out)
        self.say("paste", "the program asks its terminal something in the midst of it - the answer is no part of it", re.fullmatch(re.escape(BEGINS + b"one" + ENDS) + rb"\x1b\[\d+;\d+R" + re.escape(BEGINS + b"two" + ENDS), got), got)
        one.end()

        one = Session()
        hers = Window(one)
        hers.type("\x1b[200~echo pas\x1b[201~")
        self.say("paste", "a shell gets one as it is", until(lambda: one.text().rstrip().endswith("$ echo pas")), one.text()[-200:])
        hers.type("\x15")
        # She types on while the shell begins the program: the paste is for that, though the shell has the terminal as it begins.
        slow = os.path.join(HOME, "slow.py")
        with open(slow, "w") as f:
            f.write("import os, time\nopen(%r, 'w').close()\nwhile not os.path.exists(%r):\n    time.sleep(0.01)\nimport termios, tty\nOUT = %r\n%s" % (slow + ".begun", slow + ".go", slow + ".out", READS.replace("setraw(0)", "setraw(0, termios.TCSANOW)")))
        hers.type("%s -SE %s\r" % (sys.executable, slow)), hers.type("\x1b[200~ahead, ")
        until(lambda: os.path.exists(slow + ".begun") and one.get()["front"] != one.get()["shell"])
        hers.type("and the rest\x1b[201~"), time.sleep(0.2), open(slow + ".go", "w").close()
        wanted = BEGINS + b"ahead, and the rest" + ENDS
        got = self.got(slow + ".out", wanted)
        self.say("paste", "one that begins before the program does that it is for goes to that, all of it", got == wanted, got)
        os.unlink(slow + ".out")
        asker = connect(one.id)
        asker.sendall(json.dumps({"do": "type", "mark": one.get()["mark"], "keys": base64.b64encode(BEGINS + b"only its begin").decode()}).encode() + b"\n")
        said = answer(asker), one.ask(do="renew")
        got = self.got(slow + ".out", BEGINS + b"only its begin" + ENDS)
        asker.close()
        self.say("paste", "somebody has begun one, and the session goes on as a newer program - nobody goes on with it, so it is ended", "no" not in said[0] and said[1].get("renewed") and got == BEGINS + b"only its begin" + ENDS, said, got)
        one.end()
        # The program in front can end in the midst of it.
        one = Session()
        one.program(RAW + "os.read(0, 64)")
        said = one.type(BEGINS + b"k" * 300000 + ENDS)
        until(lambda: one.get()["front"] == one.get()["shell"])
        time.sleep(0.3)
        one.type("\r")
        self.say("paste", "one is for a program that ends in the midst of it - no end of a paste is typed to the shell behind it, which would take that for letters", said.get("no") == "full" and "~" not in one.text().partition("kkkk")[2], said, one.text()[-200:])
        one.end()
        # Behind it is the shell, which runs what comes line by line. This one is a quick one.
        one = Session(env={"SHELL": "/bin/sh"})
        hers, other = Window(one), Window(one)
        one.program("before = termios.tcgetattr(0)\n" + RAW + "out('\\x1b[?2004hready')\nos.read(0, 64)\ntermios.tcsetattr(0, termios.TCSANOW, before)")
        until(lambda: "ready" in one.text())
        hers.line.sendall(BEGINS + b"n=1\n")
        until(lambda: one.get()["front"] == one.get()["shell"])
        said = one.type("\x15", one.get()["mark"])
        other.type("\x15"), one.get()
        hers.line.sendall(b"n=2\nn=3\n" + ENDS + b"m=4\n"), one.get(), time.sleep(0.2)
        one.run("echo it' 'is $n.$m.", "it is")
        self.say("paste", "it has ended, and somebody else types there - he can at once, what comes of her paste after that is for nobody, and what she types behind it is typed", "no" not in said and re.search(r"it is 1?\.4\.", one.text()), said, one.text()[-300:])
        hers.close(), other.close()
        ends = "before = termios.tcgetattr(0)\n" + RAW + "out('\\x1b[?2004hready')\nread = b''\nwhile len(read) < 64:\n    read += os.read(0, 64)\nout('\\x1b[?2004l')\ntermios.tcsetattr(0, termios.TCSANOW, before)"
        for whose, first in (("somebody's", None), ("a person's", 0), ("a person's, in two pieces,", len(BEGINS) + 2)):
            one.run("clear; n=0")
            hers = Window(one)  # it was there before the program
            one.program(ends)
            until(lambda: "ready" in one.text())
            said, many = None, BEGINS + b"n=$((n+1))\n" * 9000 + ENDS
            if first is not None:
                hers.line.settimeout(10)
                hers.line.sendall(many[:first]), one.get()
                hers.line.sendall(many[first:])
            else:
                said = one.type(many)
            until(lambda: one.get()["front"] == one.get()["shell"])
            hers.type("\x15echo it ran $n of them\n")
            ran = until(lambda: re.search(r"it ran (\d+) of them\n", one.text()), 20)
            self.say("paste", "%s is for a program that ends with its first letters - the shell behind it does not get the most of it, but what is typed next" % whose,
                     ran and int(ran.group(1)) < 3000 and (first is not None or said.get("no") == "full" and said["typed"] < 36000), ran, said, one.text()[-300:])
            hers.close()
        one.end()

    def case_waits(self):
        """Keys that a program does not read. They wait, and that costs nothing, nor does it keep anybody from anything else."""
        one = Session(rows=50, cols=100)
        out = one.program(STANDS)
        window, sent = Window(one, 30, 90), 0
        window.line.settimeout(0.5)
        try:
            while sent < 1 << 20:
                sent += window.line.send(b"".join(b"%09d " % n for n in range(sent // 10, sent // 10 + 400)))
        except OSError:
            pass
        began = time.monotonic()
        said = one.ask(do="type", mark=one.get()["mark"], keys="eA==")
        self.say("waits", "a person's keys wait - who types there on a look is told at once that nothing went in: his would come behind hers, and she can have changed what he saw", (said["no"], said["typed"]) == ("full", 0) and time.monotonic() - began < 0.7, said, time.monotonic() - began)
        time.sleep(0.6)
        used = self.busy(one)
        self.say("waits", "the processor has nothing to do with it", used < 0.1, used)
        window.close()
        gone = until(lambda: one.get()["windows"] == [], 2)
        self.say("waits", "a person has pasted more than the terminal takes, and closed her window - it is let go, and the terminal has its first size again", gone and one.get()["rows"] == 50 and sent > 20000, one.get()["windows"], one.get()["rows"], sent)
        used = self.busy(one)
        self.say("waits", "nor now that she is gone", used < 0.1, used)
        said = one.ask(do="renew")
        self.say("waits", "it goes on as a newer one all the same", said.get("renewed") and one.get()["faults"] == [0, None], said)
        self.go(out)
        wanted = b"".join(b"%09d " % n for n in range(sent // 10))
        got = until(lambda: len(self.got(out)) >= sent and self.got(out)) or self.got(out)
        self.say("waits", "the program reads again - all of it is there, in its order", got == wanted, len(got), sent)
        one.quit()
        out, many = one.program(STANDS), b"".join(b"%09d " % n for n in range(250000))
        window = Window(one)
        window.line.settimeout(20)
        later = threading.Timer(0.3, lambda: self.go(out))
        later.start(), window.line.sendall(many)
        got = until(lambda: os.path.exists(out) and os.path.getsize(out) >= len(many) and slurp(out), 20)
        self.say("waits", "somebody pastes two and a half megabytes, and the program begins to read only after a while - all of it goes in", got == many, len(got or b""), len(many))
        window.close(), one.quit()
        out, before, gave = one.program(STANDS), memory(one.pid), 0
        for _ in range(20):
            window = connect(one.id)
            window.sendall(b'{"do": "attach"}\n')
            answer(window)
            window.setblocking(False)
            try:
                while gave < 1 << 23:
                    gave += window.send(b"k" * 9999)
            except OSError:
                pass
            window.close()
            one.get()
        self.go(out)
        until(lambda: "no" not in one.type("q", one.get()["mark"]))
        until(lambda: one.get()["front"] == one.get()["shell"])
        self.say("waits", "twenty have come and gone with more than anybody reads - some of it is kept for the program, and not all without an end", gave > 1500000 and 1 << 19 < os.path.getsize(out) < 1500000, gave, os.path.getsize(out), before, memory(one.pid))
        out = one.program(STANDS)
        line = connect(one.id)
        line.sendall(json.dumps({"do": "type", "mark": one.get()["mark"], "keys": base64.b64encode(b"k" * 300000).decode()}).encode() + b"\n")
        time.sleep(0.2)
        said = one.ask(do="renew"), answer(line)
        line.close()
        self.say("waits", "somebody waits for what becomes of his keys - it does not go on as a newer one in the midst of that", said[0].get("no") == "cannot" and said[1].get("no") == "full", said)
        one.end()
        one = Session()
        out = one.program(RAW + "time.sleep(0.4)\nout('\\x1b[6n')\ntime.sleep(1.5)\n" + READS[len(RAW):])
        said = one.type(b"k" * 300000)
        read = until(lambda: self.got(out).endswith(b"R") and self.got(out), 5) or self.got(out)
        self.say("waits", "the program asks its terminal something meanwhile, and then nothing more happens there - it gets its answer behind what went in of them", said.get("no") == "full" and re.fullmatch(rb"k{%d}\x1b\[\d+;\d+R" % said["typed"], read), said, len(read), read[-20:])
        one.end()
        # A busy machine has time for that then, and all has ended before the program can look after anybody again.
        install(lambda program: but("            if self.safely(self.over):\n", "            time.sleep(0.3 if self.until else 0)\n            if self.safely(self.over):\n")(but("asker, mark, clock() + 1  #", "asker, mark, clock() + 9  #")(program)))
        one = Session()
        one.program(STANDS)
        line = connect(one.id)
        line.sendall(json.dumps({"do": "type", "mark": one.get()["mark"], "keys": base64.b64encode(b"k" * 300000).decode()}).encode() + b"\n")
        time.sleep(0.3)
        told = one.end(), answer(line), answer(line)
        line.close()
        self.say("waits", "the session ends in the midst of that - he is told, once", told[0] and told[1:] == ({"no": "gone", "program": 1, "version": "1"}, None), told)
        install()
        one = Session()
        one.program(STANDS)
        window = Window(one)
        window.line.settimeout(0.3)
        try:
            window.line.sendall(b"k" * 1000000)
        except OSError:
            pass
        self.say("waits", "it ends while a person's keys wait - as any other", one.end() == {"ended": True, "program": 1, "version": "1"} and self.files() == ["yorahm.py"], self.files())
        window.close()

    def case_marks(self):
        one = Session()
        told = one.get()
        self.say("marks", "nothing happens - the same mark", all(one.get()["mark"] == told["mark"] for _ in range(5)) and one.ask(do="read")["mark"] == told["mark"])
        self.say("marks", "nobody has typed yet", told["typed"] is None, told["typed"])
        said = one.type("#")
        ago, by = one.get()["typed"]
        self.say("marks", "somebody has: how long ago, and the mark that this made", 0 <= ago < 1000 and by == said["mark"] and until(lambda: one.get()["mark"] > by), ago, by, said)
        time.sleep(0.2)
        self.say("marks", "and longer ago", one.get()["typed"][0] >= ago + 200)
        one.type("\x15")
        one.run("printf '\\033]0;a title\\007'")
        self.say("marks", "the title", one.get()["title"] == "a title", one.get()["title"])
        window = Window(one, 40, 100)
        mark = one.get()["mark"]
        window.size(41, 100)
        self.say("marks", "another size - another mark", one.get()["mark"] > mark)
        one.program(RAW + "time.sleep(60)")
        time.sleep(0.2)
        mark = one.get()["mark"]
        window.size(42, 100)
        self.say("marks", "also if the program there draws nothing for that: its lines can be parted elsewhere", one.get()["mark"] > mark)
        mark, came = one.get()["mark"], (time.sleep(0.3), window.read())[1]
        other = Window(one, 42, 100)
        other.size(42, 100), time.sleep(0.3)
        self.say("marks", "another window of that size - the same mark, and the first one gets no other picture", one.get()["mark"] == mark and window.read() == came, one.get()["mark"], mark, window.came[len(came):][:200])
        other.close(), window.close()
        one.end()
        one = Session()
        until(lambda: one.get()["rows"] == 120)
        # Between its look at who wants something and its answer something can be written: it takes a while for that here.
        install(but("        if self.woken in ready:\n", "        time.sleep(0.15)\n        if self.woken in ready:\n"))
        slow = Session()
        line, terminal = connect(slow.id), os.readlink("/proc/%d/fd/0" % slow.get()["shell"])
        mark = slow.get()["mark"]
        time.sleep(0.4)
        line.sendall(json.dumps({"do": "type", "mark": mark, "keys": "eA=="}).encode() + b"\n")
        time.sleep(0.05)
        with open(terminal, "wb", 0) as f:
            f.write(b"now it asks something")
        said = answer(line)
        line.close()
        self.say("marks", "something is written while the question is on its way - changed", said.get("no") == "changed", said)
        slow.end()
        install()
        one.program("for n in range(200):\n    out('\\x1b[?2026h\\x1b[HTOP %d ' % n)\n    time.sleep(0.004)\n    out('\\x1b[2;1HEND %d \\x1b[?2026l' % n)\n    time.sleep(0.002)\nout('\\x1b[3;1Hdone')")
        torn, looks = [], 0
        while "done" not in one.text():
            rows, looks = one.text().split("\n"), looks + 1
            numbers = [re.match(word + r" (\d+)", row) for word, row in zip(("TOP", "END"), rows)]
            if all(numbers) and numbers[0].group(1) != numbers[1].group(1):
                torn.append(rows[:2])
        self.say("marks", "a picture that is being drawn is told once it is whole", not torn and looks > 10, looks, torn[:3])
        one.run("printf '\\033[?2026h'")
        time.sleep(0.2)
        began = time.monotonic()
        for _ in range(100):
            one.get()
        self.say("marks", "a program that never ends its picture holds nobody up", time.monotonic() - began < 3, time.monotonic() - began)
        one.run("printf '\\033[?2026l'")
        one.program("for _ in range(3):\n    os.fork()\nsignal.signal(signal.SIGINT, signal.SIG_DFL)\nwhile True:\n    os.write(1, b'y\\n' * 2000)")  # eight of them, so that there is always something
        time.sleep(0.2)
        began = time.monotonic()
        looks = [one.ask(do="read")["mark"] for _ in range(10)]
        self.say("marks", "one that writes without end does not either", time.monotonic() - began < 10 and len(set(looks)) == 10, time.monotonic() - began)
        window = Window(one)  # no look at such a program is ever right any more. A person's window types without one
        window.type("\x03")
        self.say("marks", "and a person can end it", until(lambda: one.get()["front"] == one.get()["shell"]), one.get()["front"])
        window.close()
        one.end()

    def case_front(self):
        """Another program can have the terminal by now, though it has drawn nothing yet. The keys were meant for the one before."""
        one = Session()
        out = one.program(RAW + """if not os.fork():
    os.setpgid(0, 0)
    signal.signal(signal.SIGTTOU, signal.SIG_IGN)
    while not os.path.exists(OUT + '.go'):
        time.sleep(0.01)
    os.tcsetpgrp(0, os.getpid())
    open(OUT, 'w').close()
    data = b''
    while select.select([0], [], [], 1)[0]:
        data += os.read(0, 99)
    with open(OUT + '.got', 'wb') as f:
        f.write(data)
else:
    os.wait()""")
        by = one.type("k")["mark"]
        time.sleep(0.2)
        told = one.get()
        open(out + ".go", "w").close()
        assert until(lambda: os.path.exists(out))
        said, now = one.type("x", told["mark"]), one.get()
        self.say("front", "keys on the look from before - changed", said.get("no") == "changed" and now["front"] != told["front"], said, told["front"], now["front"])
        self.say("front", "nothing has been drawn of what was typed before, and that can still be told", told["typed"][1] == told["mark"] == by and now["typed"][1] == now["mark"] > by, told["typed"], told["mark"], now["typed"], now["mark"])
        said = one.type("y", now["mark"])
        self.say("front", "on a new look they go in, and nothing else does", "no" not in said and until(lambda: os.path.exists(out + ".got") and slurp(out + ".got")) == b"ky", said, os.path.exists(out + ".got") and slurp(out + ".got"))
        one.end()

        one = Session()
        out = one.program(RAW + """for n in range(12):
    began = time.monotonic()
    out('\\x1b[?2026h\\x1b[HTOP %d ' % n)
    time.sleep(0.1)
    out('\\x1b[2;1HEND %d \\x1b[?2026l' % n)
    with open(OUT, 'a') as f:
        f.write('%d %f\\n' % (n, time.monotonic() - began))
    time.sleep(0.003)
out('\\x1b[3;1Hdone')""")
        torn, looks, before, began = [], 0, used(one.pid), time.monotonic()
        while "done" not in one.text():
            rows, looks = one.text().split("\n"), looks + 1
            numbers = [re.match(word + r" (\d+)", row) for word, row in zip(("TOP", "END"), rows)]
            if all(numbers) and numbers[0].group(1) != numbers[1].group(1):
                torn.append(numbers[0].group(1))
        share = (used(one.pid) - before) / (time.monotonic() - began)
        self.say("front", "it sleeps as it waits for that", share < 0.2, share)
        took = dict(line.split() for line in slurp(out).decode().split("\n")[:-1])  # one that a busy machine takes longer for is not waited for
        torn = [(n, took[n]) for n in torn if float(took[n]) < 0.14]
        self.say("front", "a picture that a slow machine takes a tenth of a second to draw is told once it is whole", not torn and looks > 5, looks, torn[:3])
        one.end()

        one = Session()
        out = one.program(RAW + """for n in range(6):
    out('\\x1b[?2026h\\x1b[HTOP 0 ')
    for k in range(4):
        time.sleep(0.06)
        out('\\x1b[2;1HEND %d \\x1b[?2026l\\x1b[?2026h\\x1b[HTOP %d ' % (k, k + 1))
    began = time.monotonic()
    open(OUT + '.%d' % n, 'w').close()
    time.sleep(0.06)
    out('\\x1b[2;1HEND 4 \\x1b[?2026l')
    with open(OUT, 'a') as f:
        f.write('%f\\n' % (time.monotonic() - began))
    while not os.path.exists(OUT + '.go%d' % n):
        time.sleep(0.01)""")
        shown = []
        for n in range(6):
            until(lambda: os.path.exists(out + ".%d" % n))
            shown.append(re.findall(r"^(?:TOP|END) \d", one.text(), re.M))
            open(out + ".go%d" % n, "w").close()
        took = list(map(float, slurp(out).decode().split()))
        torn = [(each, seconds) for each, seconds in zip(shown, took) if each != ["TOP 4", "END 4"] and seconds < 0.1]
        self.say("front", "so is one that begins in the same piece of output in which the one before it ends", not torn and len(shown) == 6, torn, shown, took)
        one.end()

        # It takes a hundred letters at a time here, and has time for that.
        install(lambda program: but("(0.25 if self.drawing else 0.06)", "(0.25 if self.drawing else 9)")(but("            data = os.read(self.terminal, 1 << 16)\n", "            data = os.read(self.terminal, 100)\n")(program)))
        one = Session()
        out = one.program(RAW + "while not os.path.exists(OUT + '.go'):\n    time.sleep(0.01)\nout(''.join('row %d\\r\\n' % n for n in range(300)) + 'the last')\nopen(OUT, 'w').close()\ntime.sleep(60)")
        line = connect(one.id)
        line.sendall(b'{"do": "get"}\n'), answer(line)
        os.kill(one.pid, signal.SIGSTOP)
        self.go(out)
        written = until(lambda: os.path.exists(out))
        line.sendall(b'{"do": "read"}\n'), os.kill(one.pid, signal.SIGCONT)
        said = answer(line)
        line.close()
        self.say("front", "a program has written more than comes in one piece, and then somebody looks - he is told all of it", written and said["text"].rstrip().endswith("the last"), written, said["text"].rstrip()[-60:])
        one.end()
        install()

        one = Session()
        one.program(RAW + "out('\\x1b[?2026h')\nwhile True:\n    out('.')\n    time.sleep(0.05)")
        time.sleep(0.5)
        took = []
        for _ in range(11):
            began = time.monotonic()
            one.get()
            took.append(round(time.monotonic() - began, 3))
            time.sleep(0.03)
        self.say("front", "a program begins one, writes on and on and never says that it is whole - after a moment nobody waits for that any more", sorted(took)[5] < 0.1, took)
        one.end()

    def case_beside(self):
        """While the terminal takes no more of what somebody types, others type there too."""
        # It looks who wants something only after a while, and then finds all of them at once.
        install(but("        ready = dict(poll.poll(", "        time.sleep(0.15)\n        ready = dict(poll.poll("))
        for what, first in (("a window that is there", True), ("one that comes with its keys", False)):
            one = Session()
            out = one.program(RAW + """while not os.path.exists(OUT + '.go'):
    time.sleep(0.05)
data = b''
while select.select([0], [], [], 1)[0]:
    data += os.read(0, 1 << 20)
with open(OUT, 'wb') as f:
    f.write(data)""")
            line = connect(one.id)
            one.get()
            window = Window(one) if first else None
            mark = one.get()["mark"]
            line.sendall(json.dumps({"do": "type", "mark": mark, "keys": base64.b64encode(b"k" * 40000).decode()}).encode() + b"\n")
            if first:
                window.type("w" * 50)
            else:
                time.sleep(0.4)
                other = connect(one.id)
                other.sendall(b'{"do": "attach"}\n' + b"w" * 50)
            said = answer(line)
            line.close()
            open(out + ".go", "w").close()
            got = until(lambda: os.path.exists(out) and slurp(out)) or b""
            self.say("beside", "%s - how much of the first went in is told rightly" % what, said["no"] == "full" and said["typed"] == got.count(b"k"), said, got.count(b"k"))
            self.say("beside", "%s - its keys come after that, none is lost, and it stays open" % what, got.endswith(b"w" * 50) and got.count(b"w") == 50 and len(one.get()["windows"]) == 1, got[-60:], one.get()["windows"])
            one.end()
        install(but("                keys.left = keys.left[os.write(self.terminal, keys.left[:4096]):]\n",
                    "                if len(keys.left) < 250000 < len(keys.all):\n                    raise OSError(5, 'no more')\n                keys.left = keys.left[os.write(self.terminal, keys.left[:4096]):]\n"))
        one = Session()
        one.program(READS)
        began, said = time.monotonic(), one.type("k" * 300000)
        self.say("beside", "the system takes no more in the midst of it - told at once, with how much went in", said.get("no") == "full" and 50000 <= said["typed"] < 60000 and time.monotonic() - began < 0.6, said, time.monotonic() - began)
        one.end()
        install()

    def case_read(self):
        one = Session(rows=30, cols=80)
        one.writes("x" * 76 + "한글 and more\r\n\x1b[2mgrey 글\x1b[0;7mx\x1b[m\r\n\x1b[38;5;245;48;2;1;2;3mcoloured\x1b[m\r\n" + "\r\n" * 3)
        told = one.ask(do="read")
        rows = told["text"].split("\n")
        at = next(i for i, row in enumerate(rows) if row.startswith("x" * 76))
        self.say("read", "the rows as they stand, and which goes on in the next", rows[at:at + 2] == ["x" * 76 + "한글", " and more"] and at in told["joined"] and at + 1 not in told["joined"], rows[at:at + 3], told["joined"])
        self.say("read", "how the letters of a row are drawn", told["looks"][at + 2:at + 4] == ["6:2 1:7", "8:38;5;245;48;2;1;2;3"] and told["looks"][at] == "", told["looks"][at:at + 4])
        self.say("read", "the cursor: its row, and behind how many letters", told["cursor"] == [next(i for i in range(len(rows) - 1, 0, -1) if rows[i]), 6] and rows[told["cursor"][0]] == "desk$", told["cursor"])
        self.say("read", "it is told with all the facts", set(KINDS) < set(told))
        one.run("seq 1 200")
        more = one.ask(do="read", lines=50)["text"].split("\n")
        self.say("read", "lines that have gone off over the top", len(more) == 80 and more[50:] == one.text().split("\n") and [str(int(more[0]) + n) for n in range(50)] == more[:50], more[:3])
        one.writes("\x1b[?1049h\x1b[Hwhole", "whole")
        self.say("read", "none where a program has the screen to itself", one.ask(do="read", lines=50)["text"].count("\n") == 29 and 1049 in one.get()["modes"])
        one.writes("\x1b[?1049l\x1b[?2004h\x1b[4h\x1b[>1u\x1b[>4;2m")
        told = one.get()
        self.say("read", "the modes that are on, with a minus those that are no private ones, and the ways to write keys", 2004 in told["modes"] and -4 in told["modes"] and 1049 not in told["modes"] and told["keyboard"] == [1, 2], told["modes"], told["keyboard"])
        one.end()

    def case_words(self):
        one = Session()

        def report(*reports):
            one.writes("".join("\x1b]7501;%s\x1b\\" % each for each in reports))
            return one.get()
        before = int(time.time() * 1000)
        told = report("state=working:app=claude-code", "state=working:app=claude-code", "state=done:app=claude-code:msg=aGVsbG8=:new=thing=x")
        words = told["words"]
        self.say("words", "what a program tells of itself, as it said it, and not twice", [word["said"] for word in words] == [{"state": "working", "app": "claude-code"}, {"state": "done", "app": "claude-code", "msg": "aGVsbG8=", "new": "thing=x"}], words)
        self.say("words", "their numbers are times, and rise", before <= words[0]["n"] < words[1]["n"] <= int(time.time() * 1000) + 5 and all(abs(word["ms"] - word["n"]) < 1000 for word in words), words, before)
        one.program("out('\\x1b]7501;state=idle:app=claude-code\\x07')\ntime.sleep(60)")
        told = until(lambda: one.get() if len(one.get()["words"]) > 2 else None)
        self.say("words", "with who had the terminal then", told["words"][-1]["front"] == told["front"] != told["shell"], told["words"][-1:], told["front"], told["shell"])
        one.type("\x03")
        self.say("words", "the note says who has spoken there", until(lambda: one.note()["app"] == "claude-code"), one.note())
        told = report("state=blocked:id=task/1:kind=permission", "state=working:id=task/2", "state=done:id=task/2", "state=clear:id=task/1", "no state", "app=x", "state", "=:=:")
        first = until(lambda: one.get()["records"].get("task/2"))
        again = report("state=done:id=task/2")["records"].get("task/2")
        self.say("words", "it says the same of a piece once more - that is no other word", first and first == again, first, again)
        self.say("words", "a piece that is done stays known while the program goes on with something else", report("state=idle:app=claude-code", "state=working:app=claude-code")["records"].get("task/2") == first)
        self.say("words", "a piece of its work has the last word on itself", {name: record["said"] for name, record in told["records"].items()} == {"task/2": {"state": "done"}} and len(told["words"]) == 3, told["records"], told["words"])
        told = report(*["state=%s" % ("working" if n % 2 else "idle") for n in range(50)])
        self.say("words", "the last twenty are kept", len(told["words"]) == 20 and told["words"][-1]["said"] == {"state": "working"} and len({word["n"] for word in told["words"]}) == 20, len(told["words"]))
        told = report("state=clear:app=claude-code")
        self.say("words", "it says goodbye - nothing is known of its work any more", told["records"] == {} and told["words"][-1]["said"] == {"state": "clear", "app": "claude-code"} and until(lambda: one.note()["app"] is None), told["records"], one.note())
        told = report(*["state=blocked:id=asks"] + ["state=done:id=%d" % n for n in range(300)] + ["state=blocked:id=asks too"])
        self.say("words", "one piece of work that asks, three hundred that are done, and another that asks - these two are there", {"asks", "asks too", "299"} < set(told["records"]) and len(told["records"]) == 100, sorted(told["records"])[:5], len(told["records"]))
        told = report(*["state=idle:%s=x:%s" % (n, "f%d=%s" % (n, "y" * 9000)) for n in range(25)] + ["state=working:msg=%s:more=%s" % ("m" * 50000, "n" * 50000)])
        self.say("words", "words without measure - some of them, and an answer that is not large", max(len(json.dumps(word)) for word in told["words"]) < 7000 and len(told["words"]) == 20, max(len(json.dumps(word)) for word in told["words"]))
        one.type("printf '\\033]7501;state=working:app=half'; sleep 0.3; printf 'way\\033\\\\'\r")
        self.say("words", "a word that comes in two pieces is one", until(lambda: one.get()["words"][-1]["said"].get("app") == "halfway"), one.get()["words"][-1:])
        one.end()
        install(but("                os.fsync(f.fileno())", "                time.sleep(0.02)"))  # the disk is a slow one
        one, began = Session(), time.monotonic()
        one.writes("".join("\x1b]7501;state=working:app=%d\x07" % n for n in range(3000)))
        self.say("words", "three thousand names, and the note goes to a slow disk - it is not held up, and the last of them stands there", until(lambda: one.note()["app"] == "2999") and time.monotonic() - began < 20, one.note()["app"], time.monotonic() - began)
        one.end()
        install()

    def case_asks(self):
        """What a program asks its terminal."""
        one = Session(rows=24, cols=80)
        code = RAW + "out('\\x1b[5;7H\\x1b[c\\x1b[6n\\x1b]7501;?\\x07\\x1b[>c\\x1b[18t\\x1b[?2004$p\\x1b[?77$p\\x1b[5n\\x1b[?u\\x1b[>7u\\x1b[?u\\x1b[<u')\nsaid = b''\nwhile select.select([0], [], [], 0.3)[0]:\n    said += os.read(0, 9999)\nwith open(OUT, 'wb') as f:\n    f.write(said)\nout('\\r\\nthat was all')"
        out = one.program("time.sleep(0.3)\n" + code)
        by = one.get()["typed"][1]
        until(lambda: "that was all" in one.text())
        right = b"\x1b[?62;22c\x1b[5;7R\x1b]7501;?:states=idle,working,done,blocked,error:kinds=permission,question,auth\x1b\\\x1b[>1;10;0c\x1b[8;24;80t\x1b[?2004;2$y\x1b[?77;0$y\x1b[0n\x1b[?0u\x1b[?7u"
        self.say("asks", "each question is answered once, in their order", slurp(out) == right, slurp(out))
        self.say("asks", "that is nobody's typing", one.get()["typed"][1] == by, one.get()["typed"], by)
        one.run("true")
        # A terminal that shows what is typed, with escapes as they are, shows the answers too: they come back as output.
        one.type("stty -echoctl; printf '\\033]7501;?\\007\\033[>c\\033[c\\033[5n\\033[?2004$p'; sleep 0.2; stty echoctl; clear\r")
        time.sleep(0.6)
        mark = one.get()["mark"]
        time.sleep(0.3)
        self.say("asks", "an answer that is shown there is no new question", one.get()["mark"] == mark, mark, one.get()["mark"])
        one.type("\x15")
        one.program(RAW + "for _ in range(300):\n    out('\\x1b[c' * 1000)\nout('asked enough')\nsaid = b''\nwhile select.select([0], [], [], 1)[0]:\n    said += os.read(0, 1 << 20)\nout(' and got %d answers. ' % said.count(b'62;22c'))\ntime.sleep(60)")
        self.say("asks", "three hundred thousand questions of one that reads no answer - it is not held up, nor is anybody else", until(lambda: "asked enough" in one.text(), 15) and one.get()["faults"] == [0, None] and memory(one.pid) < 10000, one.text()[-200:], memory(one.pid))
        got = until(lambda: re.search(r"and got (\d+) answers", one.text()))
        self.say("asks", "and it gets no more of them than fit in there", got and 0 < int(got.group(1)) < 20000, got)
        one.end()

    def case_label(self):
        one = Session()
        for value in ("right", "a=b, 한글 \u2028 c", "x" * 1000):
            said = one.ask(do="label", name="yorahm.word", value=value)
            self.say("label", "it is kept, and in the note at once: %d letters" % len(value), "no" not in said and one.get()["labels"] == one.note()["labels"] == {"yorahm.word": value}, said, one.note())
        self.say("label", "too long - cannot", one.ask(do="label", name="a", value="x" * 1001)["no"] == one.ask(do="label", name="x" * 101, value="a")["no"] == "cannot" and list(one.get()["labels"]) == ["yorahm.word"])
        for value in ({"value": None}, {}):
            one.ask(do="label", name="yorahm.word", value="x")
            one.ask(do="label", name="yorahm.word", **value)
            self.say("label", "null, or no value - it is taken away", one.get()["labels"] == one.note()["labels"] == {}, one.get()["labels"])
        many = [one.ask(do="label", name="n%d" % n, value="x").get("no") for n in range(80)]
        self.say("label", "there is an end to how many", many[:50] == [None] * 50 and many[-1] == "cannot", many)
        os.chmod(FOLDER, 0o500)
        said, new = one.ask(do="label", name="n1", value="y"), [name for name in self.files() if name.endswith(".new")]
        os.chmod(FOLDER, 0o700)
        self.say("label", "the note cannot be written - it is a label all the same", "no" not in said and one.get()["labels"]["n1"] == "y" and not new and one.get()["faults"] == [0, None], said, new)
        writes = [threading.Thread(target=lambda n=n: [one.ask(do="label", name="t%d" % (n % 3), value=str(k)) for k in range(15)]) for n in range(6)]
        one.ask(do="label", name="n2")
        broken, stop = [], []

        def reads():
            while not stop:
                try:
                    json.loads(slurp(os.path.join(FOLDER, one.id + ".json")).decode("utf-8"))["name"]
                except (OSError, ValueError, KeyError) as trouble:
                    broken.append(repr(trouble))
        reader = threading.Thread(target=reads)
        for each in [reader] + writes:
            each.start()
        for each in writes:
            each.join()
        stop.append(True)
        reader.join()
        self.say("label", "six write at the same time - whoever reads the note finds a whole one", not broken and one.note()["labels"] == one.get()["labels"], broken[:3])
        one.end()

    # --- a person's window

    def case_note(self):
        """Whoever has the terminal can say another name a thousand times in a second, and a disk can be slow."""
        install(but("        self.noted, self.written = self.app, clock()\n", "        self.noted, self.written = self.app, clock()\n        self.faults[0] += 1\n"))
        one = Session()
        before = one.get()["faults"][0]
        one.program("""for n in range(150):
    out('\\x1b]7501;state=working:app=app-%d\\x07' % n)
    time.sleep(0.01)
time.sleep(60)""")
        until(lambda: one.note()["app"] == "app-149", 5)
        self.say("note", "a hundred and fifty names in two seconds - it is written a few times, and has the last one", one.note()["app"] == "app-149" and 1 <= one.get()["faults"][0] - before <= 4, one.get()["faults"][0] - before, one.note()["app"])
        one.ask(do="renew"), one.ask(do="label", name="a", value="b")
        self.say("note", "it has gone on as a newer one, and is told a label - who runs there is noted still", (one.note()["app"], one.note()["labels"]) == ("app-149", {"a": "b"}), one.note())
        one.end()
        full = os.path.join(FOLDER, "full")
        open(full, "w").close()
        install(lambda program: but("                json.dump(note, f)\n", "                json.dump(note, f)\n                if os.path.exists(os.path.join(FOLDER, 'full')):\n                    raise OSError(28, 'no room')\n")(but("PATIENCE = 15", "PATIENCE = 0.7")(program)))
        one = Session()
        none = one.note()
        os.unlink(full)
        self.say("note", "it was begun on a disk that is full - it has a note once there is room", none is None and until(lambda: one.note(), 4) and one.note()["name"] == "one", none, one.note())
        path = os.path.join(FOLDER, one.id + ".json")
        there = os.stat(path).st_mtime_ns
        time.sleep(1.5)
        self.say("note", "and then it is not written again and again", os.stat(path).st_mtime_ns == there)
        for what, renewed in (("", False), (", also if it has gone on as a newer one since", True)):
            open(full, "w").close()
            said = one.ask(do="label", name="talk", value="new%s" % renewed)
            time.sleep(0.3)
            before, there = one.note()["labels"], self.files()
            if renewed:
                one.ask(do="renew")
            os.unlink(full)
            self.say("note", "the disk is full for a moment - what was to be noted is noted later%s" % what, "no" not in said and before.get("talk") != "new%s" % renewed and one.id + ".json.new" not in there and until(lambda: one.note()["labels"] == {"talk": "new%s" % renewed}, 5) and one.get()["faults"] == [0, None], said, before, one.note(), there)
        one.end()
        install()

    def case_windows(self):
        one = Session(rows=50, cols=100)
        one.run("seq 1 90")
        window = Window(one, 30, 90, lines=1000)
        self.say("windows", "it opens: the picture, its number, and all the facts", set(KINDS) < set(window.said) and window.said["windows"] == [window.said["window"]] and (window.said["rows"], window.said["cols"]) == (30, 90), window.said)
        self.say("windows", "the terminal has its size", (one.run("stty size"), "30 90" in one.text())[1])
        shown = window.said["shown"]
        self.say("windows", "the lines over the screen come first", all("%d\r\n" % n in shown for n in range(1, 60)) and "desk$" in shown, shown[:200])
        window.type("echo by the person\r")
        self.say("windows", "what is typed there goes in, and what is written there comes", "by the person" in window.read() and "by the person" in one.text(), window.came[-200:])
        self.say("windows", "and counts as typed", one.get()["typed"][0] < 3000, one.get()["typed"])
        second = Window(one, 30, 90)
        one.run("echo for both")
        self.say("windows", "two of one size show it both", "for both" in window.read() and "for both" in second.read() and one.get()["windows"] == [window.said["window"], second.said["window"]], one.get()["windows"])
        fourth = Window(one, 30, 90)
        fourth.close()
        until(lambda: len(one.get()["windows"]) == 2)
        self.say("windows", "one of three closes - the terminal keeps the size that the others have", (one.get()["rows"], one.get()["cols"]) == (30, 90), one.get()["rows"])
        looks = Window(one)
        third = Window(one, 20, 70)
        window.read(), second.read()
        self.say("windows", "one of another size takes it over: they are let go, and one that only looks stays", not window.open and not second.open and one.get()["windows"] == [looks.said["window"], third.said["window"]] and one.get()["rows"] == 20, one.get()["windows"])
        self.say("windows", "the first can no longer say how large it is - gone, and nothing happens", window.size(40, 100)["no"] == "gone" and one.get()["rows"] == 20)
        self.say("windows", "no size is one - cannot", third.size(0, 0)["no"] == third.size(-1, 5)["no"] == "cannot" and one.get()["rows"] == 20)
        third.read()
        for rows, cols in ((21, 71), (24, 75), (22, 60)):
            third.came = b""
            third.size(rows, cols)
        self.say("windows", "each terminal lays out its rows in its own way at another size, so it gets them as they are here - once it has come to rest", until(lambda: "\x1b[H\x1b[J" in third.read(), 3) and third.came.count(b"\x1b[H\x1b[J") == 1, third.came[:200])
        shown = self.shown(third, 22, 60)
        self.say("windows", "whatever stood in it, then it has what the session has, the cursor too", shown.tell()["text"] == one.text() and shown.tell()["cursor"] == one.ask(do="read")["cursor"], shown.tell(), one.text())
        self.say("windows", "it gets larger - so does the terminal, within reason", "no" not in third.size(25, 75) and one.get()["cols"] == 75 and "no" not in third.size(10 ** 9, 10 ** 9) and (one.get()["rows"], one.get()["cols"]) == (300, 700))
        typed = one.get()["typed"]
        third.close()
        self.say("windows", "the last one leaves - the terminal has its first size again", until(lambda: (one.get()["rows"], one.get()["cols"]) == (50, 100)) and one.get()["windows"] == [looks.said["window"]], one.get()["rows"])
        self.say("windows", "to leave is not to type", one.get()["typed"][1] == typed[1], one.get()["typed"], typed)
        looks.close()
        many = [Window(one) for _ in range(40)]
        self.say("windows", "forty are opened and none is closed - the first of them go", one.get()["windows"] == [each.said["window"] for each in many[-30:]], one.get()["windows"])
        for each in many:
            each.close()

        one.program(RAW + "out('\\x1b[?1049h\\x1b[2J\\x1b[Hhow large')\nwhile not select.select([0], [], [], 0.005)[0]:\n    size = os.get_terminal_size(0)\n    out('\\x1b[2;1H\\x1b[31m%d x %d\\x1b[m  ' % (size.columns, size.lines))\nout('\\x1b[?1049l')")
        goes_on, faults = [True], []

        def dragged():
            while goes_on:
                window = Window(one, 30, 90)
                while goes_on and window.size(random.randint(10, 60), random.randint(40, 150)).get("no") != "gone":
                    pass
                window.close()
        drags = threading.Thread(target=dragged)
        drags.start()
        for _ in range(25):
            Window(one, random.randint(10, 60), random.randint(40, 150)).close()
        goes_on.clear()
        drags.join()
        self.say("windows", "one is dragged larger and smaller without pause while others are opened - it goes on, without a fault", one.get()["faults"] == [0, None] and one.get()["shell"], one.get())
        window = Window(one, 40, 100)
        told = one.ask(do="read")
        self.say("windows", "a program that has the screen draws it for the window's size", "how large" in window.said["shown"] and until(lambda: "100 x 40" in window.read(0.02)) and (told["rows"], told["cols"]) == (40, 100))
        window.close()
        one.end()
        one = Session()  # a window's keys can come right behind its question
        line = connect(one.id)
        line.sendall(b'{"do": "attach"}\necho right behind it\r')
        said = answer(line)
        self.say("windows", "keys that come in one piece with the question are typed", "window" in said and until(lambda: "right behind it" in one.text()), one.text()[-300:])
        line.close()
        one.end()

    @staticmethod
    def shown(window, rows, cols):
        """The terminal of a window after what has come there, if it was full of other things before."""
        spec = importlib.util.spec_from_file_location("program", PROGRAM)
        program = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(program)
        screen = program.Screen(rows, cols)
        screen.feed("\x1b[H" + "z" * (rows * cols) + "\x1b[3;9H\x1b7\x1b[2;5r\x1b[31m\x1b(0" + window.came.decode("utf-8"))
        return screen

    def case_slow_windows(self):
        """A window that reads nothing must hold up neither the agent nor anybody else."""
        one, began = Session(), time.monotonic()
        window = Window(one, 40, 120)
        one.writes(("some more than a hundred letters in each row " * 3 + "\r\n") * 15000)
        self.say("slow windows", "it is a megabyte behind - let go, and the program was not held up", one.get()["windows"] == [] and memory(one.pid) < 10000 and time.monotonic() - began < 20, one.get()["windows"], memory(one.pid), time.monotonic() - began)
        window.close()
        chance = random.Random(4)
        photo = "".join("\x1b[%d;1H" % row + "".join("\x1b[1;2;3;4;5;7;9;53;38;2;%d;%d;%d;48;2;%d;%d;%dm\u2580" % tuple(chance.randrange(100, 256) for _ in range(6)) for _ in range(200)) for row in range(1, 119)) + "\x1b[m\x1b[119;1H"
        one.writes(photo)
        line = connect(one.id)
        line.sendall(b'{"do": "attach"}\n')
        one.run("echo so much more")
        said = answer(line)
        self.say("slow windows", "its first picture is more than a megabyte, a photo as large as the screen - that alone does not make it a slow one", len(json.dumps(said)) > 1 << 20 and "much more" in line.recv(1 << 16).decode("utf-8", "replace"), len(json.dumps(said)))
        line.close()
        one.run("clear")
        window = Window(one, 119, 200)  # its first picture is a small one
        takes = threading.Thread(target=lambda: until(lambda: "drawn it is" in window.read(0.05), 20))
        takes.start(), one.writes(photo + "drawn it is\r\n"), takes.join()
        window.size(120, 200), time.sleep(0.3), one.run("echo and more")
        self.say("slow windows", "nor does the same photo once more, after another size", window.said["window"] in one.get()["windows"], one.get()["windows"])
        window.close()
        first, slowly = connect(one.id), None
        one.get()
        slowly = Window(one, 30, 90)
        one.run("clear; seq 1 100000")  # more than its line takes, and not so much that it is let go for that
        first.sendall(b'{"do": "attach", "rows": 20, "cols": 70}\n')
        said = answer(first)
        self.say("slow windows", "one has not taken all when another of another size is opened - it is let go once", one.get()["windows"] == [said["window"]] and one.get()["faults"] == [0, None], one.get()["windows"], said["window"], one.get()["faults"])
        slowly.close(), first.close()
        slowly = Window(one)
        one.run("clear; seq 1 100000")
        slowly.type("echo I am 'he''re'\r")
        self.say("slow windows", "one that is far behind can type all the same: ctrl+C may be what she wants", until(lambda: "\nI am here\n" in one.text(), 3), one.text()[-200:])
        slowly.close()
        one.end()
        sooner = [("each.since + 10", "each.since + 0.7")]  # so that nobody has to wait ten seconds here
        install(lambda program: program.replace("each.since + 10", "each.since + 2"))
        one = Session()
        slowly, nothing = Window(one), Window(one)
        one.type("clear; seq 1 150000; for i in $(seq 1 60); do echo and more; sleep 0.05; done; echo 'a''ll of it'\r")
        began, gone, came = time.monotonic(), None, b""
        while time.monotonic() - began < 20 and b"all of it" not in came:
            time.sleep(0.01)
            due = int((time.monotonic() - began) * 200000) - len(came)  # so much in a second. The system tells who writes only once three quarters of 200 KB are taken
            try:
                more = slowly.line.recv(due) if due > 0 else None
            except OSError as trouble:
                more = None if isinstance(trouble, BlockingIOError) else b""
            if more == b"":
                break
            came += more or b""
        gone = nothing.said["window"] not in one.get()["windows"]
        self.say("slow windows", "one takes nothing while ever more is written, one takes it slowly - the first is let go, and the other gets all of it", gone and b"all of it" in came, gone, len(came), one.get()["windows"])
        slowly.close(), nothing.close(), one.end()
        install(lambda program: program.replace(*sooner[0]))
        one = Session(rows=40, cols=120)
        window = Window(one, 40, 120)
        one.type("while sleep 0.05; do echo 한글 word word word word word word word word word; done\r")
        quiet = Window(one, 40, 120)
        time.sleep(1)
        self.say("slow windows", "one that takes what comes is no slow one, however long that goes on", quiet.read(0.02) and quiet.open and one.get()["windows"], one.get()["windows"])

        def stopped():  # a person's key needs no mark, and that loop leaves none that holds. One that comes as a sleep has just ended is for nobody
            quiet.type("\x03"), time.sleep(0.3)
            return one.text().rstrip().endswith("desk$")
        until(stopped)
        window.close()
        quiet.read(0.02)
        time.sleep(1)
        one.run("echo after a while")
        self.say("slow windows", "nothing has come for longer than one may be slow, and then something does - it gets that", "after a while" in quiet.read() and quiet.open, quiet.open)
        quiet.close()

        idle = [connect(one.id) for _ in range(200)]
        began = time.monotonic()
        said = one.get()
        self.say("slow windows", "two hundred connections that ask nothing - the next that asks is answered at once", said["shell"] and time.monotonic() - began < 3, time.monotonic() - began)
        held = len(os.listdir("/proc/%d/fd" % one.pid))
        self.say("slow windows", "they are let go, the oldest first, and the rest after a while", held < 50 and until(lambda: len(os.listdir("/proc/%d/fd" % one.pid)) < 12, 4), held, len(os.listdir("/proc/%d/fd" % one.pid)))
        for each in idle:
            each.close()
        one.end()
        install(lambda program: but("        if self.woken in ready:\n", "        time.sleep(0.15 if self.windows() else 0)\n        if self.woken in ready:\n")(program).replace(*sooner[0]))
        one = Session()
        quiet, terminal = Window(one), os.readlink("/proc/%d/fd/0" % one.get()["shell"])
        time.sleep(1)
        line = connect(one.id)
        line.sendall(b'{"do": "get"}\n')
        time.sleep(0.2)  # it is let in by now, and its question is there
        with open(terminal, "wb", 0) as f:
            f.write(b"in the midst of it")
        answer(line)
        line.close()
        self.say("slow windows", "nor is one where something comes in the midst of somebody's question", "in the midst" in quiet.read(1) and quiet.open, quiet.open, quiet.came)
        quiet.close()
        half = connect(one.id)
        half.sendall(b'{"do": "ge')
        half.settimeout(5)
        self.say("slow windows", "a question that does not come to its end is not waited for", half.recv(1) == b"")
        half.close()
        one.end()
        install()

    def case_accounts(self):
        """There is one account on most machines, so here the system says that it is another one who asks."""
        for what, asks, own in (("another account asks - it hears nothing", "os.getuid() + 1", "os.getuid()"), ("one with a number as those of a network have, above two thousand million - so does it", "3000000001", "os.getuid()"),
                                ("the session is of such an account - its own are answered", "3000000000", "3000000000"), ("the administrator asks - he is answered", "0", "os.getuid()")):
            install(lambda program: but("        if uid not in (0, os.getuid()):", "        if uid not in (0, %s):" % own)(but("line.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12)", "struct.pack('iII', os.getpid(), %s, 0)" % asks)(program)) if program else "")
            held = Session.__new__(Session)
            held.id = "y.accounts"
            held.process = subprocess.Popen([PYTHON, "-I", "-S", PROGRAM, "hold", held.id], stdin=subprocess.PIPE, stdout=subprocess.PIPE, start_new_session=True, env=dict(os.environ, SHELL=shutil.which("bash")))
            Session.all.append(held.process)
            held.process.stdin.write(json.dumps({"folder": WORK}).encode() + b"\n"), held.process.stdin.close(), held.process.stdout.readline()
            said = held.quietly(do="get")
            self.say("accounts", what, bool(said and said.get("shell")) == what.endswith("answered"), said)
            held.process.kill(), held.process.wait()
            for name in self.files():
                if name.startswith(held.id):
                    os.unlink(os.path.join(FOLDER, name))
        install()

    def case_sandbox(self):
        """Who is in a sandbox may be let to the socket all the same. What it reaches there is outside of the sandbox."""
        one = Session()
        asks = "import os, socket, sys\ns = socket.socket(socket.AF_UNIX)\nos.chdir(%r)\ns.connect(%r)\ns.sendall(b'{\"do\": \"get\"}\\n')\nprint(s.recv(99999).decode())" % (FOLDER, one.id)
        for what, sandbox in (("as this one", []), ("one that can get no more rights", ["setpriv", "--no-new-privs"]), ("one with processes of its own", ["unshare", "--user", "--map-root-user", "--pid", "--fork"]),
                              ("bubblewrap, as the agents use it", ["bwrap", "--ro-bind", "/", "/", "--unshare-pid", "--unshare-user"])):
            if sandbox and (not shutil.which(sandbox[0]) or subprocess.call(sandbox + ["true"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)):
                continue  # this machine does not have it, or does not let it
            said = json.loads(subprocess.run(sandbox + [sys.executable, "-c", asks], stdout=subprocess.PIPE).stdout.decode() or "{}")
            self.say("sandbox", "%s asks - %s" % (what, "it is told no" if sandbox else "it is answered"), said.get("no") == "sandbox" and "shell" not in said if sandbox else said.get("shell") == one.get()["shell"], said)
            if sandbox:
                line = connect(one.id)
                many = "import os, socket, time\nos.chdir(%r)\nall = []\nfor _ in range(40):\n    s = socket.socket(socket.AF_UNIX)\n    s.connect(%r)\n    s.sendall(b'x' * 9000)\n    all.append(s)\nprint('there', flush=True)\ntime.sleep(30)" % (FOLDER, one.id)
                crowd = subprocess.Popen(sandbox + [sys.executable, "-c", many], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
                crowd.stdout.readline(), one.get(), one.get()
                try:
                    line.sendall(b'{"do": "get"}\n')
                    said = answer(line)
                except OSError as trouble:
                    said = repr(trouble)
                self.say("sandbox", "%s opens forty that say half a question - nobody else is put out for them" % what, said and "shell" in said, said)
                held = lambda: len(os.listdir("/proc/%d/fd" % one.pid))
                self.say("sandbox", "%s - and nobody waits for the rest of a question that is longer than any of his could be" % what, until(lambda: held() < 20, 3), held())
                crowd.kill(), crowd.wait(), line.close()
        inside = ["unshare", "--user", "--map-current-user", "--pid", "--fork", "--mount-proc", "--kill-child"]
        if shutil.which("unshare") and subprocess.call(inside + ["true"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) == 0:
            other = Session.__new__(Session)
            other.id = "y.inside00"
            other.process = subprocess.Popen(inside + [PYTHON, "-I", "-S", PROGRAM, "hold", other.id], stdin=subprocess.PIPE, stdout=subprocess.PIPE, start_new_session=True, env=dict(os.environ, SHELL=shutil.which("bash")))
            Session.all.append(other.process)
            other.process.stdin.write(json.dumps({"folder": WORK}).encode() + b"\n"), other.process.stdin.close(), other.process.stdout.readline()
            said = other.quietly(do="get") or {}
            self.say("sandbox", "it is in one itself, and somebody asks from outside, whom it cannot see - he is answered", "shell" in said, said)
            other.end()
        os.kill(one.pid, signal.SIGSTOP)
        gone = asks.replace("s.sendall", "if os.fork():\n    os._exit(0)\nimport time\ntime.sleep(0.3)\ns.sendall")
        left = subprocess.Popen([sys.executable, "-c", gone], stdout=subprocess.PIPE)
        left.wait(), os.kill(one.pid, signal.SIGCONT)
        said = json.loads(left.stdout.read().decode() or "{}")
        self.say("sandbox", "who has come is gone before it can look at him, and somebody else asks on his line - it is told no", said.get("no") == "sandbox" and one.get()["faults"] == [0, None], said, one.get()["faults"])
        one.end()

    # --- how it ends

    def case_end(self):
        one, other = Session(), Session()
        out = one.program(RAW + "def late(*_):\n    time.sleep(0.5)\n    open(OUT, 'w').close()\n    os._exit(0)\nsignal.signal(signal.SIGHUP, late)\ntime.sleep(60)")
        front = one.get()["front"]
        began = time.monotonic()
        said = one.end()
        self.say("end", "it was asked to - told once what was in front has ended too, though that takes its time", said == {"ended": True, "program": 1, "version": "1"} and os.path.exists(out) and not lives(front) and 0.4 < time.monotonic() - began < 2.9, said, time.monotonic() - began)
        self.say("end", "nothing of it is left, and the other one goes on", self.files() == sorted([other.id, other.id + ".json", "yorahm.py"]) and other.get()["shell"], self.files())
        other.program(RAW + "signal.signal(signal.SIGHUP, signal.SIG_IGN)\nsignal.signal(signal.SIGTERM, signal.SIG_IGN)\ntime.sleep(60)")
        time.sleep(0.2)
        front, shell, line, types = other.get()["front"], other.get()["shell"], connect(other.id), connect(other.id)
        types.sendall(json.dumps({"do": "type", "mark": other.get()["mark"], "keys": base64.b64encode(b"k" * 300000).decode()}).encode() + b"\n")
        time.sleep(0.1)
        began = time.monotonic()
        line.sendall(b'{"do": "end"}\n')
        used, said, his = self.busy(other, 1.5), answer(line), (answer(types), answer(types))
        line.close(), types.close(), other.process.wait(5)
        self.say("end", "somebody still waited for what he had typed - he is told, and once", his == ({"no": "gone", "program": 1, "version": "1"}, None), his)
        self.say("end", "it does not keep the machine busy while it waits for that", used < 0.15, used)
        self.say("end", "one that does not want to is ended after three seconds", said["ended"] and not lives(front) and not lives(shell) and 2.9 < time.monotonic() - began < 9, time.monotonic() - began)
        one = Session()
        one.type("trap '' HUP; cat; while [ -e /proc/$OWN ]; do :; done\r")  # not for longer than this run, whatever becomes of that
        shell = one.get()["shell"]
        until(lambda: one.get()["front"] != shell)
        began, said = time.monotonic(), one.end()
        self.say("end", "what was in front ends at once, but the shell goes on with something of its own - it is ended after three seconds, and nothing is left", said == {"ended": True, "program": 1, "version": "1"} and not lives(shell) and self.files() == ["yorahm.py"]
                 and 2.9 < time.monotonic() - began < 9, said, lives(shell), self.files(), time.monotonic() - began)
        one = Session()
        left = os.path.join(HOME, "left")
        one.run("trap 'sleep 0.4; echo it is all kept > %s' EXIT" % left)
        self.say("end", "the shell has something to do before it ends - it gets the time for that", one.end() and os.path.exists(left) and slurp(left) == b"it is all kept\n")
        one = Session()
        one.program("signal.signal(signal.SIGHUP, signal.SIG_IGN)\ntime.sleep(1)")
        both = [connect(one.id), connect(one.id)]
        for each in both:
            each.sendall(b'{"do": "end"}\n'), time.sleep(0.1)
        said = [answer(each) for each in both]
        self.say("end", "two ask it to - both are told when it is done", said == [{"ended": True, "program": 1, "version": "1"}] * 2, said)
        one = Session()
        line = connect(one.id)
        line.sendall(b'{"do": "attach"}\n')
        answer(line)
        one.type("exit\r")
        line.settimeout(3)
        while line.recv(9999):  # until it is let go
            pass
        said = [one.ask(**each).get("no") for each in ({"do": "get"}, {"do": "read"}, {"do": "type", "keys": "eA==", "mark": 1}, {"do": "end"}, {"do": "attach"}, {"do": "label", "name": "a"}, {"do": "renew"})]
        self.say("end", "its shell has ended - gone, whatever is asked, and its windows are let go", set(said) == {"gone"}, said)
        self.say("end", "and a moment later nothing of it is left", one.process.wait(3) == 0 and self.files() == ["yorahm.py"], self.files())
        one = Session()
        one.type("exec sleep 1\r")
        try:
            how = one.process.wait(6)
        except subprocess.TimeoutExpired:
            how = "it does not hear of it"
        self.say("end", "its shell ends without a word, and nobody asks - it ends too", how == 0, how)
        line.close()

    def case_cut_off(self):
        """It is ended by something else than the person: then its note stays, for only that tells that there was a session, and which."""
        def left(session):
            return [name for name in self.files() if name.startswith(session.id)]
        one = Session()
        shell = one.get()["shell"]
        os.kill(one.pid, signal.SIGKILL)
        one.process.wait()
        self.say("cut off", "the program is ended by force - the note stays, and the shell is hung up on", left(one) == [one.id, one.id + ".json"] and until(lambda: not lives(shell)), left(one))
        one = Session()
        os.kill(one.get()["shell"], signal.SIGKILL)
        one.process.wait(3)
        self.say("cut off", "its shell is, as where a machine has no memory left - the note stays", left(one) == [one.id + ".json"], left(one))
        # Where a login ends all of its programs, or a machine does, they are hit one after the other. Some shells, like zsh, end by themselves then.
        with open(os.path.join(HOME, "ends-itself"), "w") as f:
            f.write("#!/bin/sh\ntrap 'exit 1' HUP TERM\necho 'desk$'\nwhile :; do sleep 0.05; done\n")
            os.chmod(f.name, 0o755)
        for first in ("the shell", "the program"):
            for shells in (shutil.which("bash"), os.path.join(HOME, "ends-itself")):
                one = Session(env={"SHELL": shells})
                pids = [one.get()["shell"], one.pid]
                for pid in pids if first == "the shell" else pids[::-1]:
                    for number in (signal.SIGTERM, signal.SIGHUP):
                        try:
                            os.kill(pid, number)
                        except OSError:
                            pass
                    time.sleep(0.1)
                one.process.wait(5)
                self.say("cut off", "all are ended, %s first (%s) - the note stays" % (first, os.path.basename(shells)), one.id + ".json" in left(one), left(one))
        for name in set(self.files()) - {"yorahm.py"}:
            os.unlink(os.path.join(FOLDER, name))

    # --- how it goes on as a newer one

    def case_renew(self):
        one = Session(name="site", parent="y.aaaaaaaa", labels={"a": "b"}, rows=40, cols=100, env={"LD_LIBRARY_PATH": "/no/such/folder"})
        one.writes("\x1b]7501;state=working:app=claude-code\x1b\\\x1b]7501;state=blocked:id=task/1\x1b\\\x1b]2;a title\x07" + "over the top %d\r\n" * 60 % tuple(range(60)))
        one.program(DRAWS)
        time.sleep(0.1)
        window, before, took, reading = Window(one, 30, 90), one.get(), [], [1]

        def read():  # most systems note when a file was read last. That makes no other file of it
            while reading:
                reading[0] += 1
                os.utime(PROGRAM, ns=(reading[0] * 10 ** 9, os.stat(PROGRAM).st_mtime_ns))
                time.sleep(0.002)
        reader = threading.Thread(target=read)
        reader.start()
        for n in range(20):
            began = time.monotonic()
            said = one.ask(do="renew")
            took.append(round((time.monotonic() - began) * 1000))
            if not said or not said.get("renewed"):
                break
            time.sleep(0.03)
        reading.clear()
        reader.join()
        after = one.get()
        same = ("id", "name", "folder", "parent", "labels", "created_ms", "shell", "front", "words", "records", "title", "keyboard")
        self.say("renew", "twenty times while a program draws - the same process, shell and program in front, and all that was known", len(took) == 20 and said.get("renewed") and one.process.poll() is None and all(before[name] == after[name] for name in same) and after["keyboard"] == [1, 0],
                 said, len(took), {name: (before[name], after[name]) for name in same if before[name] != after[name]})
        self.say("renew", "it is called what it was called", self.named(one), slurp("/proc/%d/cmdline" % one.pid))
        self.say("renew", "its marks go on rising, and there was no fault", after["mark"] > before["mark"] + 20 and after["faults"] == [0, None], before["mark"], after["mark"], after["faults"], took)
        window.read()
        self.say("renew", "a window is let go, and the terminal keeps the size that it had", not window.open and (after["rows"], after["cols"], after["windows"]) == (30, 90, []), after["rows"], after["windows"])
        other = Window(one, 35, 95)
        self.say("renew", "no later window has the number of an earlier one, for one that was let go can still ask by that", other.said["window"] == window.said["window"] + 1, other.said["window"])
        other.close()
        self.say("renew", "after the next window it has its very first size again", until(lambda: (one.get()["rows"], one.get()["cols"]) == (40, 100)), one.get()["rows"])
        one.type("x")
        until(lambda: "it has come to rest" in one.text())
        a, picture = one.ask(do="read"), Window(one)
        one.ask(do="renew")
        b, again = one.ask(do="read"), Window(one)
        self.say("renew", "the screen is the same to the letter, and how each is drawn", all(a[name] == b[name] for name in ("text", "joined", "looks", "cursor", "modes")) and picture.said["shown"] == again.said["shown"], [name for name in ("text", "joined", "looks", "cursor", "modes") if a[name] != b[name]])
        one.quit()
        one.run("true")
        self.say("renew", "the program leaves its screen, and what stood behind it is there, with the lines over it", "over the top 59" in one.ask(do="read", lines=99)["text"] and "over the top 1\n" in one.ask(do="read", lines=99)["text"] and one.get()["keyboard"] == [0, 0], one.text()[:300])
        one.type("printf '\\033[3'; sleep 0.4; printf '1mred\\033[m\\n'\r")
        time.sleep(0.2)
        one.ask(do="renew")
        self.say("renew", "a command that had come only by half comes to its end", until(lambda: "3:31" in one.ask(do="read")["looks"]) and "1mred" not in one.text().split("$ ")[-2], one.text().rstrip()[-200:])
        one.type("printf '\\033[>1u\\033[>7u\\033[?1049h\\033[>3u\\033[>5u'; read -n 1; printf '\\033[<u'; read -n 1; printf '\\033[<u\\033[?1049l'; read -n 1; printf '\\033[<u'; read -n 1; printf '\\033[<u'\r")
        flags = [(until(lambda: one.get()["keyboard"][0] == 5), one.get()["keyboard"][0])[1]]
        one.ask(do="renew")
        for _ in range(4):
            one.type(" ")
            time.sleep(0.15)
            flags.append(one.get()["keyboard"][0])
        self.say("renew", "how keys are written goes back step by step, on each of the two screens", flags == [5, 3, 7, 1, 0], flags)
        one.run("true")
        fds = len(os.listdir("/proc/%d/fd" % one.pid))
        one.type("printf '\\355\\225'; sleep 0.4; printf '\\234 whole\\n'\r")
        time.sleep(0.2)
        one.ask(do="renew")
        self.say("renew", "and so does a letter", until(lambda: "\ud55c whole" in one.text()), one.text().rstrip()[-200:])
        self.say("renew", "of the variables that it was started with it has only what its Python may not begin without", slurp("/proc/%d/environ" % one.pid) == b"LD_LIBRARY_PATH=/no/such/folder\0", slurp("/proc/%d/environ" % one.pid))
        self.say("renew", "nothing is left over: no process that nobody asks about, no open file, and nothing that would be handed on to a process that is started", fds <= 10 and not self.dead(one) and not self.handed(one.pid), fds, self.dead(one), self.handed(one.pid))
        one.end()

    def case_handed_over(self):
        """What a person types meanwhile, and what the picture of its screen has no words for."""
        one = Session(rows=10, cols=40)
        out = one.program(READS)
        letters, typed, goes_on, times = "abcdefghijklmnoprstuvwxyz", [], [True], []  # no q: at that it ends

        def person():
            """She types without a pause, in a window that comes back as often as it is let go, as window.py does."""
            window, text, rest = Window(one), iter(letters * 9999), b""
            while goes_on or rest:
                rest = rest or next(text).encode()
                try:
                    window.line.sendall(rest)
                    typed.append(rest)
                    rest = b""
                except OSError:
                    window.close()
                    window = until(lambda: self.again(one))
                    times.append(1)
                time.sleep(0.001)
            time.sleep(0.3)
            window.close()
        thread = threading.Thread(target=person)
        thread.start()
        for _ in range(12):
            time.sleep(0.15)
            assert one.ask(do="renew").get("renewed")
        goes_on.clear()
        thread.join()
        got = self.got(out, b"".join(typed))
        self.say("handed over", "a person types without a pause while it goes on as a newer one twelve times - no letter is lost, and none comes twice", got == b"".join(typed) and len(times) == 12 and len(got) > 500, len(got), len(typed), len(times))
        one.quit()

        # In the very moment in which her window is let go: it takes longer here.
        install(but("                    if not self.listen(client):\n                        break\n", "                    if not self.listen(client):\n                        break\n                time.sleep(0.3)\n"))
        out = one.program(READS)
        one.ask(do="renew")
        window, typed = Window(one), b""
        renewed = threading.Thread(target=lambda: one.ask(do="renew"))
        renewed.start()
        while renewed.is_alive():
            try:
                typed += b"x"[:window.line.send(b"x")]
            except OSError:
                break
            time.sleep(0.01)
        renewed.join(), window.close()
        got = self.got(out, typed)
        self.say("handed over", "she types as her window is let go - each letter that it took is typed, and from then on it takes none", typed and got == typed, len(typed), len(got))
        install()
        one.ask(do="renew"), one.quit()

        # It writes what is typed, just as it is.
        one.program(RAW + "while True:\n    os.write(1, os.read(0, 9999))")
        by = one.type("x")["mark"]
        one.ask(do="renew")
        typed = one.get()["typed"]
        self.say("handed over", "when the last key was typed, and which mark that made", typed[1] == by and 0 <= typed[0] < 5000, typed, by)
        one.type("\x1b]7501;state=working:app=x\x1b\\")
        before = until(lambda: one.get()["words"])[-1]["n"]
        install(but("    return int(time.time() * 1000)\n", "    return int(time.time() * 1000) - 3600000\n"))
        one.ask(do="renew")
        one.type("\x1b]7501;state=done:app=x\x1b\\")
        words = until(lambda: len(one.get()["words"]) > 1 and one.get()["words"])
        self.say("handed over", "the machine's clock is set back an hour meanwhile - the numbers of the words rise all the same", words and words[-1]["said"]["state"] == "done" and words[-1]["n"] > before, words, before)
        install()
        one.ask(do="renew")
        one.type("\x1b[2J\x1b[H\x1b[3g\x1b[5G\x1bH\r")
        until(lambda: one.ask(do="read")["cursor"] == [0, 0])
        one.ask(do="renew")
        one.type("\ta")
        until(lambda: "a" in one.text())
        one.ask(do="renew")
        one.type("\x1b[3b\tb")
        self.say("handed over", "where its tabs end, and which was the last letter", until(lambda: one.text().split("\n")[0] == "    aaaa" + " " * 31 + "b"), one.text().split("\n")[0])
        one.type("\x1b[20G\x1bH\r\t\tc")
        self.say("handed over", "and one more can be set then", until(lambda: one.text().split("\n")[0][19:20] == "c") and one.get()["faults"] == [0, None], one.text().split("\n")[0], one.get()["faults"])
        line = "".join("%09d " % n for n in range(48))  # twelve rows: two of them have gone off over the top
        one.type("\x1b[2J\x1b[H" + line)
        until(lambda: "%09d" % 47 in one.text())
        one.ask(do="renew")
        window = Window(one, 10, 100)
        told = one.ask(do="read", lines=99)
        rows = told["text"].split("\n")
        at = next((i for i, row in enumerate(rows) if row.startswith(line[:100].rstrip())), None)
        self.say("handed over", "a line that begins over the top of the screen is one still, and parted anew at another size", at is not None and [row.rstrip() for row in rows[at:at + 5]] == [line[n:n + 100].rstrip() for n in range(0, 480, 100)] and {at, at + 1, at + 2, at + 3} <= set(told["joined"]), rows[-8:], told["joined"])
        window.close()
        one.end()
        # Here it waits for a second for the rest of a picture, so that a slow machine has the time.
        install(lambda program: but("clock() < self.drawing + 0.15", "clock() < self.drawing + 1")(but("(0.25 if self.drawing else 0.06)", "(1.2 if self.drawing else 0.06)")(program)) if program else "")
        one = Session()
        out = one.program(RAW + "out('\\x1b[?2026h\\x1b[2J\\x1b[Hone half')\nwhile not os.path.exists(OUT + '.go'):\n    time.sleep(0.01)\nout('\\x1b[2;1Hthe other half\\x1b[?2026l')\nos.read(0, 1)")
        until(lambda: 2026 in one.get()["modes"])
        said = one.ask(do="renew")
        half = threading.Timer(0.2, lambda: self.go(out))
        half.start()
        shown = one.text()
        self.say("handed over", "a program is in the midst of a picture - it is waited for the rest of it still", said.get("renewed") and "one half\nthe other half" in shown, said, shown[:60])
        half.join(), one.end()
        install()

    def again(self, session):
        """A window once more, None while there is no answer."""
        try:
            return Window(session)
        except (OSError, AssertionError):
            return None

    def dead(self, session):
        """Processes that its program has begun and that have ended, but nobody has asked how: they stay until it ends."""
        return [pid for pid in os.listdir("/proc") if pid.isdigit() and self.parent(pid) == session.pid and not lives(int(pid))]

    def parent(self, pid):
        try:
            return int(slurp("/proc/%s/stat" % pid).rpartition(b")")[2].split()[1])
        except OSError:
            return 0

    def case_renew_fails(self):
        """What stands there cannot go on with the session: then this one does, and nobody notices."""
        one = Session()
        one.writes("a line that begins over the top of the screen " * 600)
        one.program(DRAWS.replace("\\x1b[>1u", "\\x1b[>1u\\x1b[>4;2m"))
        front = one.get()["front"]
        quick = but("PATIENCE = 15", "PATIENCE = 0.7")
        install(quick)
        self.say("renew fails", "(it waits less long from here on)", one.ask(do="renew").get("renewed"))
        fds, why = len(os.listdir("/proc/%d/fd" % one.pid)), "what it would go on as cannot do it"
        for what, change in (("is no Python", lambda program: program + "\nthis is no Python\n"), ("needs what this Python does not have", but("import binascii\n", "import binascii\nimport no_such_module\n")), ("ends at once", lambda program: program.replace("import binascii\n", "import binascii\nraise SystemExit(3)\n")),
                             ("breaks down in its first round", but("        due = self.safely(self.times)\n", "        os._exit(3)\n")),
                             ("leaves somebody behind who has its line", lambda program: program.replace("import binascii\n", "import binascii, os, time\nif os.fork():\n    os._exit(3)\ntime.sleep(6)\nos._exit(3)\n")), ("hangs", but("        due = self.safely(self.times)\n", "        time.sleep(60)\n")),
                             ("says it letter by letter", but("client.line.send(client.answer[:1 << 16])", "time.sleep(0.05) or client.line.send(client.answer[:1])")), ("knows less", but('"title": screen.title', '"title": "x"')), ("cannot read what it is given", but('        facts = left["facts"]\n', '        facts = left["other"]\n'))):
            install(lambda program: change(quick(program)))
            mark, began = one.get()["mark"], time.monotonic()
            said = one.ask(do="renew")
            time.sleep(0.05)
            told = one.get()
            self.say("renew fails", "it %s - cannot, and the program in front draws on" % what, (said["no"], said["why"]) == ("cannot", why) and told["front"] == front and lives(front) and told["mark"] > mark and time.monotonic() - began < 4.5 and told["faults"] == [0, None], said, told["mark"], mark)
        install(but("            f.write(data)\n", "            raise OSError(28, 'full')\n"))
        full = Session()
        # The least of some looks: whoever has just asked something is let go a moment later.
        files = lambda: min(len(os.listdir("/proc/%d/fd" % full.pid)) for _ in range(5) if not time.sleep(0.02))
        there = files()
        said = [full.ask(do="renew") for _ in range(5)]
        self.say("renew fails", "there is no room for what it would hand on - cannot, and nothing stays open", all(each["no"] == "cannot" for each in said) and files() == there <= 10, said[0], there, files())
        full.end()
        install()
        slowly = but("def hold(ident, *handed):\n", "def hold(ident, *handed):\n    time.sleep(1)\n")
        patient = Session()  # this one would wait for fifteen seconds
        install(slowly)
        said, later = [patient.ask(do="renew")], threading.Timer(0.5, lambda: install(slowly))
        later.start()
        said.append(patient.ask(do="renew"))
        self.say("renew fails", "another file takes its place while it is tried, which takes this one a second - cannot: nobody knows whether that one can", said[0].get("renewed") and (said[1].get("no"), said[1].get("why")) == ("cannot", why), said)
        install(lambda program: program.replace("import binascii\n", "import binascii\nraise SystemExit(3)\n"))
        began, said = time.monotonic(), patient.ask(do="renew")
        self.say("renew fails", "it ends at once - that is seen at once", said["no"] == "cannot" and time.monotonic() - began < 6, said, time.monotonic() - began)
        patient.end()
        install(quick, 0o722)
        self.say("renew fails", "others can write it - cannot", one.ask(do="renew")["no"] == "cannot")
        os.chmod(PROGRAM, 0o700)
        os.chmod(FOLDER, 0o770)
        self.say("renew fails", "others can put something into the folder - cannot", one.ask(do="renew")["no"] == "cannot")
        os.chmod(FOLDER, 0o700)
        os.rename(PROGRAM, PROGRAM + ".away")
        self.say("renew fails", "it is not there - cannot", one.ask(do="renew")["no"] == "cannot")
        os.symlink(PROGRAM + ".away", PROGRAM)
        self.say("renew fails", "a link to it, which can lead anywhere later - cannot", one.ask(do="renew").get("no") == "cannot")
        os.rename(PROGRAM + ".away", PROGRAM)
        self.say("renew fails", "nothing of all these is left over: no process and no open file", until(lambda: self.called(one.id) == [str(one.pid)]) and len(os.listdir("/proc/%d/fd" % one.pid)) <= fds and not self.dead(one), self.called(one.id), fds, os.listdir("/proc/%d/fd" % one.pid), self.dead(one))
        python = os.path.join(HOME, "python3")
        shutil.copy(os.path.realpath(PYTHON), python)
        # The one that is tried has time for an answer of its own here, if it goes on.
        install(lambda program: quick(program).replace("PYTHON = sys.executable or", "PYTHON = %r or" % python).replace("            os.kill(pid, signal.SIGKILL)\n", "            time.sleep(0.3)\n            os.kill(pid, signal.SIGKILL)\n"))
        other = Session() if subprocess.call([python, "-I", "-S", "-c", ""], stderr=subprocess.DEVNULL) == 0 else None
        os.unlink(python)
        if other and other.said == "ready":
            line = connect(other.id)
            line.sendall(b'{"do": "renew"}\n')
            said = [answer(line)]
            time.sleep(0.5), line.sendall(b'{"do": "get"}\n')
            said.append(answer(line))
            line.close()
            self.say("renew fails", "Python itself is gone - cannot, and there is one of it that goes on, not two that answer", (said[0]["no"], said[0]["why"]) == ("cannot", why) and said[1].get("shell"), said)
            other.end()
            shutil.copy(os.path.realpath(PYTHON), python)
            install(lambda program: quick(program).replace("PYTHON = sys.executable or", "PYTHON = %r or" % python).replace("            good, now = self.rehearsed(path, state), os.lstat(path)", "            good, now = True, os.lstat(path)"))
            other = Session()
            os.unlink(python)
            said = other.ask(do="renew")
            other.run("(exit 7); echo $?", "7")
            handed = self.handed(other.pid)
            self.say("renew fails", "it is gone at the last moment - the same, and nothing would be handed on to the next that is started", said["no"] == "cannot" and other.get()["shell"] and not handed, said, handed)
            other.type("exit\r")
            self.say("renew fails", "and it still notices how its shell ends", other.process.wait(3) == 0 and other.note() is None)
        install(lambda program: quick(program).replace('            self.screen.feed(left["picture"])\n', '            raise KeyError("it knows no such picture")\n'))
        said = one.ask(do="renew")
        self.say("renew fails", "it can do all but read the picture - it goes on, and the program in front draws it anew", said.get("renewed") and until(lambda: "row 5" in one.text()) and one.get()["front"] == front and one.get()["faults"][0] == 1 and 1049 in one.get()["modes"] and one.get()["keyboard"] == [1, 2], said, one.get()["keyboard"], one.get()["faults"], one.text()[:200])
        self.say("renew fails", "with the size that it had", until(lambda: one.get()["rows"] == 120 and one.get()["mark"]) and (time.sleep(0.8), one.get()["rows"])[1] == 120, one.get()["rows"])
        one.end()
        install()

    def case_faults(self):
        """There is a fault in it, put in on purpose. No fault is worth an agent at work."""
        broken = but('        if letter == "7":\n            self.keep_place()\n', '        if letter == "7":\n            del self.grid[2:]\n            raise RuntimeError("secret words")\n')
        install(broken)
        one = Session()
        one.program(DRAWS.replace('while not select', 'out("\\x1b7")\nwhile not select'))
        until(lambda: one.get()["faults"][0])
        told = one.get()
        front = told["front"]
        self.say("faults", "in reading the screen - it is counted, with its place and nothing of what it was about", told["faults"][0] == 1 and re.fullmatch(r"RuntimeError in escape, line \d+", told["faults"][1]), told["faults"])
        self.say("faults", "the program in front runs on and is shown", until(lambda: "row 5" in one.text()) and one.get()["front"] == front and 1049 in one.get()["modes"] and 2004 in one.get()["modes"], one.get()["modes"])
        self.say("faults", "how it takes keys is known still: it says that only once", one.get()["keyboard"] == [1, 0], one.get()["keyboard"])
        one.type("x")
        until(lambda: "come to rest" in one.text())
        one.quit()
        window = Window(one)
        for n in range(3):  # with what is in the same piece of output goes the prompt
            before = one.get()["faults"][0]
            one.type("printf '\\0337'\r")
            until(lambda: one.get()["faults"][0] > before)
        time.sleep(0.7)
        window.read()
        one.run("echo and on")
        self.say("faults", "again and again, with a window open - it goes on, each is one, and the window gets what comes then", one.get()["faults"][0] == 4 and one.get()["shell"] and "and on" in window.read(), one.get()["faults"], window.came[-200:])
        window.close(), one.end()
        one = Session(rows=2)
        one.type("printf '\\0337'\r")
        self.say("faults", "the smallest terminal that there is - it gets a row more for that moment, and not one less", until(lambda: one.get()["rows"] == 3, 3) and until(lambda: one.get()["rows"] == 2), one.get()["rows"])
        one.end()
        install(lambda program: but("        if self.redraw and now >= self.redraw[0][0]:\n", "        if self.redraw and now >= self.redraw[0][0] and self.faults[0] == 1:\n            raise RuntimeError\n        if self.redraw and now >= self.redraw[0][0]:\n")(broken(program)))
        one = Session(rows=40)
        one.type("printf '\\0337'\r")
        time.sleep(2.5)
        told = one.get()
        self.say("faults", "what is due then fails once - it is tried again though nothing else happens", told["faults"][0] == 2 and told["rows"] == 40, told["faults"], told["rows"])
        one.end()
        install(broken)
        one = Session(rows=40)
        one.type("printf '\\0337'\r")
        window = until(lambda: one.get()["rows"] == 39) and Window(one, 25, 80)
        time.sleep(0.6)
        self.say("faults", "a window is opened in the moment in which the terminal has another size, so that all is drawn anew - it has that of the window then", window and one.get()["rows"] == 25, one.get()["rows"])
        window.close(), one.end()
        one = Session(rows=40)
        one.type("printf '\\0337'\r")
        until(lambda: one.get()["rows"] == 39)
        install()
        said = one.ask(do="renew")
        self.say("faults", "it goes on as a version without the fault in just that moment - with the size that it had", said.get("renewed") and (one.get()["rows"], (time.sleep(0.6), one.get()["rows"])[1]) == (40, 40), said, one.get()["rows"])
        one.end()
        install(broken)
        one = Session(rows=40)
        out = one.program(RAW + """def draws(*_):
    with open(OUT, 'a') as f:
        f.write('x')
    out('\\x1b[H\\x1b7a picture of %d rows' % os.get_terminal_size(0).lines)
signal.signal(signal.SIGWINCH, draws)
draws()
while True:
    time.sleep(1)""")
        time.sleep(2.5)
        self.say("faults", "it comes again with all that the program draws - that is asked to draw anew once, and not for ever", len(slurp(out)) == 3 and one.get()["rows"] == 40, slurp(out), one.get()["rows"], one.get()["faults"])
        one.end()
        install(but("        main, whole, moved, up = self.main, self.whole, 0, 0\n", "        main, whole, moved, up = self.no_such_thing\n"))
        one = Session(rows=40)
        window = Window(one, 30, 90)
        one.run("stty size", "30 90")
        self.say("faults", "in giving the screen another size - it has that, and goes on", one.get()["rows"] == 30 and one.get()["faults"][0] == 1 and "30 90" in one.text(), one.get()["faults"], one.text()[-100:])
        window.close(), one.end()
        bad = os.path.join(FOLDER, "bad")
        faulty = "        if os.path.exists(os.path.join(FOLDER, 'bad')):\n            raise RuntimeError\n"
        for what, change in (("in what is due", but("        now, due = clock(), []\n", faulty + "        now, due = clock(), []\n")), ("in taking what programs write", but("        if ready & select.POLLOUT:\n", faulty + "        if ready & select.POLLOUT:\n")),
                             ("in seeing whether it is over", but("        try:\n            pid, how", faulty + "        try:\n            pid, how"))):
            install(change)
            one, window = Session(), None
            shell = one.get()["shell"]
            open(bad, "w").close()
            window = connect(one.id)
            window.sendall(b'{"do": "attach"}\necho typed\r')
            said, faults = one.quietly(do="get"), until(lambda: (one.quietly(do="get") or {"faults": [0]})["faults"][0])
            install()
            said = said, one.quietly(do="renew")
            os.unlink(bad)
            self.say("faults", "%s, each time - whoever asks is heard, and it can go on as a version without it" % what, faults and said[0] and said[1] and said[1].get("renewed") and one.get()["shell"] == shell and until(lambda: "\ntyped\n" in one.text()), said, faults, one.text()[-200:])
            window.close(), one.end()
        for what, change, asked in (("in answering", but('        if do == "label":\n', '        if do == "label":\n            self.no_such_thing\n'), {"do": "label", "name": "a"}),
                                    ("in letting somebody in", but("        line.setblocking(False)\n        pid, uid", "        line.setblocking(False)\n        1 / (len(self.clients) + self.faults[0])\n        pid, uid"), {"do": "get"})):
            install(change)
            one = Session(begin=json.dumps({"folder": WORK}))
            one.quietly(**asked)
            told = until(lambda: one.quietly(do="get"))
            self.say("faults", "%s - it goes on and is counted" % what, told and told["shell"] and told["faults"][0] >= 1, told)
            one.end()
        install(but("    def round(self):\n", "    def round(self):\n        raise OSError\n\n    def around(self):\n"))
        one = Session.__new__(Session)
        one.id = "y.everywh0"
        one.process = subprocess.Popen([PYTHON, "-I", "-S", PROGRAM, "hold", one.id], stdin=subprocess.PIPE, stdout=subprocess.PIPE, start_new_session=True, env=dict(os.environ, SHELL=shutil.which("bash")))
        Session.all.append(one.process)
        one.process.stdin.write(json.dumps({"folder": WORK}).encode() + b"\n"), one.process.stdin.close(), one.process.stdout.readline()
        one.pid = one.process.pid
        time.sleep(2.5)
        used = self.busy(one, 1)
        self.say("faults", "every time and at once - it does not keep the machine busy", used < 0.05, used)
        one.process.kill(), one.process.wait()
        for name in self.files():
            if name.startswith(one.id):
                os.unlink(os.path.join(FOLDER, name))
        install()

    # --- what it takes, and what it leaves

    def case_rest(self):
        one = Session()
        window = Window(one, 120, 200)
        time.sleep(0.5)
        before = wakes(one.pid), slurp("/proc/%d/stat" % one.pid).split()[13:15]
        time.sleep(2.5)
        after = wakes(one.pid), slurp("/proc/%d/stat" % one.pid).split()[13:15]
        self.say("rest", "nothing happens for a while, with a window open too - it is not woken once", before == after, before, after)
        window.close()
        time.sleep(0.2)
        weights = {"new": memory(one.pid)}
        one.writes("\r\n".join("한글 줄 %d 그리고 조금 더 긴 문장이 이 넓은 터미널의 오른쪽 끝까지 이어지도록 여러 낱말을 덧붙여 써 둔다 그래야 무게를 바로 잴 수 있다 가나다라마바사 아자차카타파하 끝까지 간다 정말로 끝까지" % n for n in range(1500)) + "\r\n")
        weights["a thousand lines of Korean"] = memory(one.pid)
        chance = random.Random(1)
        one.writes("".join("\x1b[38;2;%d;%d;%dm%s" % (chance.randrange(256), chance.randrange(256), chance.randrange(256), chance.choice("abcdefgh한글")) for _ in range(40000)) + "\x1b[m\r\n")
        weights["each letter in a colour of its own"] = memory(one.pid)
        one.ask(do="renew")
        time.sleep(0.3)
        weights["renewed"] = memory(one.pid)
        self.say("rest", "it has less than 10 MB for itself, whatever stands there: %s" % ", ".join("%s %.1f" % (name, kb / 1024.0) for name, kb in weights.items()), max(weights.values()) < 10000, weights)
        one.end()

    def case_traces(self):
        """What is typed and shown stays in memory: nothing of it is in any file, nor in what the system tells of the program."""
        before = {each for each in os.listdir("/dev/shm")}
        nameless = subprocess.call([PYTHON, "-I", "-S", "-c", "import os; os.memfd_create"], stderr=subprocess.DEVNULL) == 0  # newer ones too can have been built without that
        for what, change in (("a file without a name, if its Python has such", None), ("an older Python has no such files, and one is only in memory all the same", but("os.memfd_create(", "os.no_such_call("))):
            install(change) if change else install()
            one = Session()
            where = os.path.join(HOME, "where")
            install(lambda program: (change or (lambda same: same))(program).replace('        with os.fdopen(state, "rb") as f:\n', '        with open(%r, "a") as f:\n            f.write(os.readlink("/proc/self/fd/%%d" %% state) + "\\n")\n        with os.fdopen(state, "rb") as f:\n' % where))
            said, lay = one.ask(do="renew"), slurp(where).decode().splitlines()
            self.say("traces", "what is handed over at a renewal: %s" % what, said.get("renewed") and len(lay) == 2 and all(re.match(r"/memfd:yorahm \(deleted\)$" if nameless and not change else r"/dev/shm/yorahm-\w+ \(deleted\)$", each) for each in lay)
                     and {each for each in os.listdir("/dev/shm")} <= before, said, lay, set(os.listdir("/dev/shm")) - before)
            os.unlink(where), one.end()
        install()
        one = Session(env={"SECRET_TOKEN": "tok-7f3a9"})
        one.type("cat\r")
        one.type("typed-9c1e2\r")
        until(lambda: one.text().count("typed-9c1e2") == 2)
        window = Window(one, 40, 100)
        window.type("window-4b8d0\r")
        until(lambda: "window-4b8d0" in one.text())
        one.ask(do="label", name="a", value="b")
        one.ask(do="renew")
        window.close()
        words, found = (b"typed-9c1e2", b"window-4b8d0", b"tok-7f3a9"), []
        for at, _, names in os.walk(HOME):
            for name in names:
                if stat.S_ISREG(os.lstat(os.path.join(at, name)).st_mode) and any(word in slurp(os.path.join(at, name)) for word in words):
                    found.append(name)
        self.say("traces", "nothing of it is in any file", not found, found)
        told = slurp("/proc/%d/cmdline" % one.pid) + slurp("/proc/%d/environ" % one.pid)
        self.say("traces", "nor on the command line, nor, once it was renewed, among the variables", not any(word in told for word in words), told[:300])
        self.say("traces", "and nothing has a name in memory", {each for each in os.listdir("/dev/shm")} <= before, set(os.listdir("/dev/shm")) - before)
        one.type("\x03")
        one.end()
        self.say("traces", "nothing is left but the program", self.files() == ["yorahm.py"], self.files())

    def case_older(self):
        """A machine can have a Python as old as 3.6, and a session can be of an older version of this program."""
        if sys.version_info >= (3, 8):
            ast.parse(slurp(PROGRAM).decode("utf-8"), feature_version=(3, 6))
        self.say("older", "Python 3.6 can read it", True)
        with open(os.path.join(os.path.dirname(os.path.realpath(__file__)), "states.jsonl"), encoding="utf-8") as f:
            states = [json.loads(line) for line in f]
        for left in states:
            told, facts = self.taken_over(left), left["state"]["facts"]
            same = [name for name in ("id", "name", "folder", "parent", "labels", "created_ms", "rows", "cols", "title", "modes", "keyboard", "words", "records") if told.get(name) != facts[name]]
            self.say("older", "what version %s hands over is taken: its facts, its screen and how it is drawn, and the lines over it" % left["version"], not same and {name: told[name] for name in ("text", "joined", "looks", "cursor")} == left["read"], same, told.get("text", told))

    def case_later(self):
        """What a session promises to each version that is ever to go on with it: sessions of this one can be there for years."""
        one = Session(name="site", labels={"a": "b"}, rows=12, cols=40, env={"LD_LIBRARY_PATH": "/no/such/folder"})
        window = Window(one, 20, 60)
        one.program(STANDS)
        front, out = one.get()["front"], os.path.join(HOME, "later")
        window.line.settimeout(0.3)
        try:
            window.line.sendall("가".encode("utf-8") * 100000)  # more than anybody takes
        except OSError:
            pass
        before = until(lambda: one.get()["typed"] and one.get())
        install(lambda program: "OUT = %r\n%s" % (out, LATER) if program else "")
        said, then = one.ask(do="renew"), one.quietly(do="get") or {}
        self.say("later", "a later version has it now, and answers for it", said == {"renewed": True} and then.get("later") == "get", said, then)
        tried, now = [json.loads(line) for line in slurp(out).decode().splitlines()]
        for what, seen in (("it is tried first", tried), ("then in earnest", now)):
            self.say("later", "%s - called with the session, the shell and five open files, and no other is open" % what, seen["called"] == "hold" and seen["id"] == one.id and seen["open"] == seen["handed"], seen)
            self.say("later", "%s - alone with itself: nothing of the folder, the packages or the variables there gets into it" % what, (seen["flags"], seen["names"], seen["folder"]) == ([1, 1], ["LD_LIBRARY_PATH"], "/"), seen)
            self.say("later", "%s - both ends of one terminal, a socket on which it listens, a shell that is its child, and the state from its beginning" % what, seen["ends"][0] == seen["ends"][1] and seen["door"][0] == 1 and seen["its"][1] == str(seen["pid"]) and seen["from"] == 0, seen)
        self.say("later", "nothing that it is tried with is the session's", tried["pid"] != one.pid and tried["shell"] != before["shell"] and tried["ends"] != now["ends"] and tried["door"][1] != now["door"][1] and tried["its"][0] == "S", tried)
        self.say("later", "what it is asked then", json.loads(tried["asked"]) == {"do": "read", "lines": 1000} and tried["asked"].endswith("}\n"), tried["asked"])
        self.say("later", "in earnest it is the same process with the same shell", now["pid"] == one.pid and now["shell"] == before["shell"] and lives(front), now["pid"], now["shell"])
        left = now["state"]
        self.say("later", "the facts, as they were told before", all(left["facts"][name] == before[name] for name in before if name not in ("typed", "mark", "windows", "program", "version")) and set(before) - set(left["facts"]) == {"program", "version"}, left["facts"], before)
        self.say("later", "who hands over, the size that it has with nobody there, and the number of the last window", (left["version"], left["first"], left["count"]) == ("1", [12, 40], window.said["window"]), left["version"], left["first"], left["count"])
        keys = [(each.encode("latin-1"), whose) for each, whose in left["keys"]]
        self.say("later", "what was typed and is not taken yet, byte for byte, and whose it is", keys and set(b"".join(each for each, _ in keys).decode("utf-8", "ignore")) == {"가"} and {whose for _, whose in keys} == {None}, [each[:20] for each, _ in keys], [whose for _, whose in keys])
        with open(os.path.join(os.path.dirname(os.path.realpath(__file__)), "states.jsonl"), encoding="utf-8") as f:
            sample = [each["state"] for each in map(json.loads, f) if each["version"] == left["version"]]
        kinds = lambda state: {name: [type(state[name])] for name in state if name not in ("stops", "goes_on", "app", "last")}
        self.say("later", "the sample that stands for this version has all of that, and nothing else", len(sample) == 1 and set(sample[0]) == set(left) and kinds(sample[0]) == kinds(left) and set(sample[0]["facts"]) == set(left["facts"]), sorted(left), [sorted(each) for each in sample])
        one.ask(do="end"), one.process.wait(5)
        install()

    def taken_over(self, left):
        """What the program says once it has gone on with such a state, in a terminal that nobody uses."""
        ours, theirs = socket.socketpair()
        terminal, inner = os.openpty()
        door = socket.socket(socket.AF_UNIX)
        door.bind("")
        door.listen(1)
        state = os.open(os.path.join(HOME, "state"), os.O_RDWR | os.O_CREAT)
        os.write(state, json.dumps(left["state"]).encode("ascii"))
        handed = [terminal, inner, door.fileno(), theirs.fileno(), state]
        # The shell has to be a child of the process in which the program begins, as it is when it goes on.
        begin = "import os, sys; pid = os.fork() or os.execvp('sleep', ['sleep', '20']); os.execv(sys.argv[1], sys.argv[1:7] + [str(pid)] + sys.argv[7:])"
        held = subprocess.Popen([sys.executable, "-c", begin, PYTHON, "-I", "-S", PROGRAM, "hold", left["state"]["facts"]["id"]] + list(map(str, handed)), pass_fds=handed, start_new_session=True, stdout=subprocess.DEVNULL)
        theirs.close()
        ours.settimeout(10)
        ours.sendall(b'{"do": "read", "lines": 1000}\n')
        try:
            assert answer(ours)["renewed"]
            return answer(ours)
        finally:
            os.killpg(held.pid, signal.SIGKILL), held.wait(), ours.close()
            for each in handed[:2] + handed[4:]:
                os.close(each)


def state():
    """All that there is to hand over, as this version does it."""
    path = os.path.join(HOME, "handed-over")
    install(but('        return in_memory(json.dumps(left).encode("ascii"))\n', '        open(%r, "w").write(json.dumps(left))\n        return in_memory(json.dumps(left).encode("ascii"))\n' % path))
    one = Session(id="y.sample01", name="site", parent="y.sample00", labels={"yorahm.place": "right"}, rows=12, cols=40)
    with open(os.path.join(WORK, "text"), "w", encoding="utf-8") as f:
        f.write("\x1b[3g\x1b[5G\x1bH\r" + "".join("line %d of the text, 한글 줄, and so long that it is broken\r\n" % n for n in range(20)) + "one that begins over the top of the screen and goes on " * 9 + "\r\n\x1b[1;38;5;208mbold \x1b[0;2;48;2;1;2;3mfaint 👍🏽 ✔️\x1b[m\x1b]2;a title\x07\x1b[3;5H\x1b[31m\x1b7\x1b[m\x1b[12;1H")
    with open(os.path.join(WORK, "whole"), "w", encoding="utf-8") as f:
        f.write("\x1b]7501;state=working:app=claude-code\x1b\\\x1b]7501;state=blocked:id=task/1:msg=aGk=\x1b\\\x1b[?1049h\x1b[?2004h\x1b[?1h\x1b[?25l\x1b[>1u\x1b[2;8r\x1b[2;1H\x1b[7minverse\x1b[m e\u0301 "
                "\u1112\u1161\u11ab \x1b(0lqk\x1b(B\x1b[5;30H\x1b[44mto the edge 한\x1b[m")
    one.type("PS1='$ '; clear\r")
    one.type("cat text\r")
    until(lambda: "faint" in one.text())
    one.type("cat whole; sleep 60\r")
    until(lambda: "to the edge" in one.text())
    time.sleep(0.3)
    read = one.ask(do="read", lines=1000)
    assert one.ask(do="renew")["renewed"]
    left = dict(json.loads(slurp(path).decode()), keys=[["keys for a program that did not read them", one.get()["front"]]], unwritten=True)
    print(json.dumps({"version": read["version"], "state": left, "read": {name: read[name] for name in ("text", "joined", "looks", "cursor")}}))
    one.end()


def main(program, *more):
    assert os.path.realpath(program) == PROGRAM and HOME != "/", "the program belongs into the folder of this HOME"
    set_up()
    if more == ("state",):
        return state()
    cases = Cases()
    names = [each[5:].replace("_", "-") for each in dir(cases) if each.startswith("case_")]
    for name in [each for each in names if each in more] or names:
        try:
            getattr(cases, "case_" + name.replace("-", "_"))()
        except Exception:
            cases.say(name.replace("-", " "), "it broke off", False, traceback.format_exc()[-1200:])
        Session.end_all()
    print(json.dumps({"cases": names}))


if __name__ == "__main__":
    main(*sys.argv[1:])

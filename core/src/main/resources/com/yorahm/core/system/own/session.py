# The program that holds one session of Yorahm's own session system, for machines that have neither hc nor the Herdr TUI (D254). Behind
# screen.py, in one file on that machine:
#
#   yorahm.py hold <id>     becomes the session of that id. What it is to be comes on stdin, a line of JSON: folder, and, if there are any,
#                           name, rows, cols, parent, labels. It says ready, or in one line why not, and lets go of its input and output.
#
# It holds the terminal in which the person's login shell runs, keeps what stands on it and what the programs there tell of themselves, and
# answers on a socket beside this file that only this account can open: a line of JSON asked, one answered. What it can be asked is in FORMS.
# It knows no agent and explains nothing: it tells facts, and what they mean is for those who ask, who are always new. For a session keeps the
# program that it was begun with, until it is asked to go on as a newer one (renew). What is wrong here stays wrong until then.
#
# It opens no port, and writes down nothing of what is typed or shown: only a note, of what it takes to open the session again.
import binascii
import codecs
import fcntl
import json
import marshal
import os
import re
import resource
import select
import signal
import socket
import struct
import sys
import termios
import time

VERSION, PROGRAM = "1", 1  # of this file; of what can be asked and what is told. Within one number of that, things are only added
FOLDER = os.path.dirname(os.path.abspath(__file__))
PYTHON = sys.executable or os.readlink("/proc/self/exe")
clock = time.monotonic  # nobody sets this one: some machines get their time from the network, and late
PATIENCE = 15  # seconds in which a newer version has to show that it can go on with a session: a small machine can be slow, and busy

# How a terminal marks a paste, for a program that has asked for that. The program shows nothing of it before its end.
BEGINS, ENDS = b"\x1b[200~", b"\x1b[201~"
# What at the end of a piece of a person's keys waits for the next one: half a mark (but not an escape alone, that is a key); within a paste half a letter
# too, and the mark with which it begins as long as there is no letter: a paste of nothing can have an agent look for a picture in the clipboard.
HALF = re.compile(rb"\x1b\[2(?:0[01]?)?\Z")
HALF_WITHIN = re.compile(rb"(?:\x1b\[200~)?(?:\x1b(?:\[(?:2(?:01?)?)?)?|[\xc0-\xff]|[\xe0-\xff][\x80-\xbf]|[\xf0-\xff][\x80-\xbf]{2})?\Z")
KEY = re.compile(rb"\x1b\[[0-?]*[ -/]*[@-~]|\x1bO?[^\[]|[\xc0-\xff][\x80-\xbf]*")  # a key or a letter of more than one byte


def within(keys, before=False):
    """Whether these keys end in the midst of a paste, if those [before] them have or not."""
    begins, ends = keys.rfind(BEGINS), keys.rfind(ENDS)
    return before if begins == ends else begins > ends


def millis():
    return int(time.time() * 1000)


def slurp(path):
    try:
        with open(path, "rb") as f:
            return f.read()
    except OSError:
        return b""


def given():
    """The variables that this was started with, and not the one that Python adds where there is no language set: that would go on into the shell."""
    return dict(each.split(b"=", 1) for each in slurp("/proc/self/environ").split(b"\0") if b"=" in each)


def own_name():
    """It goes by another name than Python's: whoever ends all Pythons to be rid of a server does not mean the sessions. Its command line is written over
    where the system reads it, because a Python that is started by another name may not find its library."""
    with open("/proc/self/comm", "w") as f:
        f.write("yorahm")
    start, end = map(int, slurp("/proc/self/stat").rpartition(b")")[2].split()[45:47])
    line = b"\0".join([b"yorahm"] + [os.fsencode(each) for each in sys.argv[:3]]) + b"\0"
    if len(line) <= end - start:
        with open("/proc/self/mem", "r+b", 0) as f:
            f.seek(start)
            f.write(line.ljust(end - start, b"\0"))


def no_dump():
    """If it breaks down, its memory goes into no file: typed words are in it. At a limit of 1 the system does not even start what takes such
    dumps, and with this filter nothing would be in them."""
    most = resource.getrlimit(resource.RLIMIT_CORE)[1]
    resource.setrlimit(resource.RLIMIT_CORE, (1 if most else 0, most))
    with open("/proc/self/coredump_filter", "w") as f:
        f.write("0")


def fences(pid):
    """What keeps a process from things, as the system tells everybody: how deep it is in namespaces, whether its calls are filtered, whether it can
    get no more rights. The more of each, the less it may do."""
    said = slurp("/proc/%s/status" % pid)
    deep, filtered, fixed = [re.findall(b"^" + name + rb":(.*)", said, re.M) or [b"0"] for name in (b"NSpid", b"Seccomp", b"NoNewPrivs")]
    return (len(deep[0].split()), int(filtered[0]), int(fixed[0])) if said else (99,)  # it is no more: who can tell what it was


def process_on(terminal, run, say=None):
    """The number of a new process that has this terminal and does [run]. If nothing comes of that, why goes to [say]."""
    pid = os.fork()
    if pid:
        return pid
    try:
        signal.set_wakeup_fd(-1)
        for number in range(1, signal.NSIG):  # one that was ignored where this program was started would be so in there for ever: ctrl+C, for one
            try:
                signal.signal(number, signal.SIG_DFL)
            except (OSError, ValueError):
                pass
        os.setsid()
        fcntl.ioctl(terminal, termios.TIOCSCTTY, 0)
        for each in range(3):
            os.dup2(terminal, each)
        run()
    except Exception as trouble:
        if say is not None:
            os.write(say, (getattr(trouble, "strerror", None) or repr(trouble)).encode("utf-8", "replace"))
    finally:
        os._exit(127)


def in_memory(data):
    """A file that is only in memory, and has no name. What a screen shows goes into no other."""
    try:
        file = os.memfd_create("yorahm")
    except (AttributeError, OSError):  # Python has that since 3.8. Before it, one that has a name no longer than it is empty
        name = "/dev/shm/yorahm-" + os.urandom(8).hex()
        file = os.open(name, os.O_RDWR | os.O_CREAT | os.O_EXCL, 0o600)
        os.unlink(name)
    try:
        with os.fdopen(os.dup(file), "wb") as f:
            f.write(data)
        os.lseek(file, 0, os.SEEK_SET)
    except BaseException:  # there is no room for it
        os.close(file)
        raise
    return file


def lightly(code):
    """Begins once more with what Python has made of this file. To make it takes as much memory as all the rest, and Python does not give that back."""
    file = in_memory(marshal.dumps(code))
    os.set_inheritable(file, True)
    os.execve(PYTHON, [PYTHON, "-I", "-S", "-c", "import marshal, os, sys; __file__ = sys.argv[2]; light = marshal.loads(os.fdopen(int(sys.argv[1]), 'rb').read()); "
                       "del sys.argv[:2]; exec(light)", str(file)] + sys.argv, given())


class Wrong(Exception):
    """It was asked in a form that is none, or for what cannot be. The reason holds nothing of what was sent."""


class Client:
    """Whoever has opened the socket: somebody with questions, or a person's window."""

    def __init__(self, line, fenced=False):
        self.line, self.fenced = line, fenced
        self.asked, self.answer = b"", b""  # what has come of a question, and what is still to be sent
        self.since = clock()  # when something went either way
        self.window = self.size = None  # its number if it is a window, and how large that is if it says so
        self.most = 1 << 20  # of what is still to be sent to a window. More is so far behind that it had better begin anew
        self.anew = None  # when a window gets a picture once more
        self.within = False  # what it types is in the midst of a paste
        self.front = None  # and which group of processes that is for, None: whoever has the terminal

    def put(self, data):
        self.since = self.since if self.answer else clock()
        self.answer += data


class Keys:
    """What somebody has typed at once, until the terminal has taken it all."""

    def __init__(self, all, front=None, asker=None, mark=None):
        self.all = self.left = all  # left: what it has not taken yet
        self.front = front  # the group of processes that they are for, None: whoever has the terminal
        self.asker, self.mark, self.until = asker, mark, clock() + 1  # who waits to hear that they are in, the mark that this made, and until when


class Session:
    # What can be asked: {do: (what it needs, what can go along)}, each with its kind.
    FORMS = {"get": ({}, {}), "read": ({}, {"lines": int}), "type": ({"keys": str, "mark": int}, {}), "label": ({"name": str}, {"value": str}),
             "attach": ({}, {"rows": int, "cols": int, "lines": int, "pasting": bool}), "size": ({"window": int, "rows": int, "cols": int}, {}), "end": ({}, {}), "renew": ({}, {})}

    def __init__(self, ident):
        self.id, self.name, self.folder, self.parent, self.labels, self.created = ident, None, None, None, {}, millis()
        self.first = 120, 200  # rows and columns as long as nobody has it open: few dialogs are cut then
        self.screen, self.decode = Screen(*self.first), codecs.getincrementaldecoder("utf-8")("replace").decode
        self.words, self.records, self.number = [], {}, 0  # what programs tell of themselves, and of their work
        self.app = self.noted = None  # who of them spoke last, and what the note says of that
        self.written, self.unwritten = clock(), 0  # when that was; in how many seconds it is tried again, if it could not be written
        self.mark, self.typed = 0, None  # a number for how it stands now; when the last key was typed, and the mark that this made
        self.ahead = None  # who had the terminal at that mark
        self.keys = []  # [Keys], what the terminal has not taken yet
        self.pasting = None  # who has begun a paste in there that has not come to its end
        self.drawing = None  # since when a program is in the midst of a picture
        self.redraw, self.redrawn = [], clock() - 60  # [(when, rows, cols)]: another size for a moment and back, so that all is drawn anew
        self.clients, self.count, self.faults = [], 0, [0, None]
        self.how = self.until = None  # how the shell has ended; until when is waited for the rest
        self.askers, self.last = [], None  # who has asked it to end, and then the group of processes that was in front, 0 once that has ended
        self.own = fences("self")
        self.beside = os.open(FOLDER, os.O_RDONLY | os.O_DIRECTORY)
        self.woken, self.wake = os.pipe()  # something is in it once a child has ended
        for each in (self.woken, self.wake):
            os.set_blocking(each, False)
        signal.pthread_sigmask(signal.SIG_SETMASK, ())  # whoever has started it may have kept some from itself, and that would hold in here
        for each in (signal.SIGHUP, signal.SIGINT, signal.SIGTERM):  # so would this, and where all of a login is ended this has to end too (over)
            signal.signal(each, signal.SIG_DFL)
        signal.signal(signal.SIGCHLD, lambda *_: None)
        signal.set_wakeup_fd(self.wake)
        os.chdir("/")

    # --- how it begins

    def begin(self, job):
        """Its socket, its terminal, and the person's shell in that."""
        texts = [job.get("folder"), job.get("name") or "", job.get("parent") or ""] + [each for pair in (job.get("labels") or {}).items() for each in pair]
        if not all(type(each) is str for each in texts):
            raise Wrong("folder, name, parent and labels are texts")
        self.name, self.folder, self.parent, self.labels = job.get("name"), job["folder"], job.get("parent"), dict(job.get("labels") or {})
        self.first = self.fitting(job.get("rows") or self.first[0], job.get("cols") or self.first[1])
        self.screen = Screen(*self.first)
        self.door, mask = socket.socket(socket.AF_UNIX), os.umask(0o177)
        try:  # a socket's name can have no more than 107 letters, but over the open folder it is short wherever that is
            self.door.bind("/proc/self/fd/%d/%s" % (self.beside, self.id))
        finally:
            os.umask(mask)
        self.door.listen(64)
        self.door.setblocking(False)
        try:
            self.start()
        except Exception:
            self.unlink(self.id)
            raise
        self.note()

    @staticmethod
    def fitting(rows, cols):
        """A size that a terminal can have. A hundredfold of the usual one would only cost memory."""
        return max(2, min(300, rows)), max(2, min(700, cols))

    def start(self):
        """The shell as a login has it, with the variables that this program was started with."""
        self.terminal, self.inner = os.openpty()  # the inner end stays open here: so the terminal is there whoever uses it, and never hangs up
        fcntl.ioctl(self.inner, termios.TIOCSWINSZ, struct.pack("HHHH", self.first[0], self.first[1], 0, 0))
        how = termios.tcgetattr(self.inner)
        how[0] |= 0o40000  # IUTF8: backspace takes a whole letter, also where no shell looks after the line
        termios.tcsetattr(self.inner, termios.TCSANOW, how)
        env = given()
        env.update({b"TERM": b"xterm-256color", b"COLORTERM": b"truecolor", b"TERM_PROGRAM": b"yorahm", b"YORAHM_SESSION": self.id.encode()})
        shell, folder = env.get(b"SHELL") or b"/bin/sh", self.folder.encode("utf-8", "surrogateescape")
        said, say = os.pipe()

        def run():
            os.chdir(folder)
            os.execve(shell, [b"-" + os.path.basename(shell)], env)
        self.shell = process_on(self.inner, run, say)
        os.close(say)
        with os.fdopen(said, "rb") as f:
            why = f.read()
        if why:
            raise Wrong(why.decode("utf-8", "replace"))
        os.set_blocking(self.terminal, False)

    def note(self):
        """What it takes to open it again, for the day when it is cut off: then it stays. Nobody else writes it. One that cannot be written fails
        nothing, and is tried again: a disk is not full for ever, and nobody else knows that there is something to write."""
        self.noted, self.written = self.app, clock()
        start = [slurp("/proc/sys/kernel/random/boot_id").strip()] + slurp("/proc/1/stat").rpartition(b")")[2].split()[19:20]
        note = {"name": self.name, "folder": self.folder, "parent": self.parent, "labels": self.labels, "app": self.app, "created_ms": self.created,
                "machine": slurp("/etc/machine-id").decode("ascii", "replace").strip(), "start": b" ".join(start).decode("ascii", "replace")}
        new = self.id + ".json.new"
        try:
            with os.fdopen(os.open(new, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600, dir_fd=self.beside), "w") as f:
                json.dump(note, f)
                f.flush()
                os.fsync(f.fileno())  # else a power cut can leave an empty one
            os.replace(new, self.id + ".json", src_dir_fd=self.beside, dst_dir_fd=self.beside)
            self.unwritten = 0
        except OSError:
            self.unlink(new)
            self.unwritten = min(60, 2 * self.unwritten or 1)

    def unlink(self, name):
        try:
            os.unlink(name, dir_fd=self.beside)
        except OSError:
            pass

    # --- the programs' side

    def take(self):
        """Takes a piece of what has been written there: True if there was something."""
        try:
            data = os.read(self.terminal, 1 << 16)
        except OSError:
            data = b""
        if not data:
            return False
        self.mark += 1
        begun = self.screen.wholes
        try:
            passed = self.screen.feed(self.decode(data)).encode("utf-8")
        except Exception as trouble:  # no fault in here is worth an agent at work
            self.fault(trouble)
            self.draw_anew()
            passed = b""
        if WHOLE not in self.screen.modes:
            self.drawing = None
        elif self.screen.wholes != begun:  # one can begin in the piece in which the one before it ends
            self.drawing = clock()
        for each in self.windows():
            each.put(passed)
            if len(each.answer) > each.most:
                self.leave(each)
        told, self.screen.reports = self.screen.reports, []
        for each in told:
            self.hear(each)
        del self.screen.replies[50:]  # a program that asks on and on and takes no answer gets no more
        self.push()
        return True

    def settle(self):
        """Takes all that is written by now, and a picture that a program is in the midst of to its end: by its own word (WHOLE), or until nothing
        comes for a moment. Not for longer than a moment either: some never stop."""
        began = clock()
        while clock() < began + (0.25 if self.drawing else 0.06):
            if self.take():
                wait = 1
            elif self.drawing and clock() < self.drawing + 0.15:
                wait = 20
            else:
                break
            poll = select.poll()
            poll.register(self.terminal, select.POLLIN)
            poll.poll(wait)
        front = self.front()
        if front != self.ahead:  # a mark of its own, though that one may have drawn nothing yet: else what is meant for the one before would reach it
            if self.typed and self.typed[1] == self.mark:  # and nothing has been drawn of what was typed
                self.typed = self.typed[0], self.mark + 1
            self.ahead, self.mark = front, self.mark + 1

    def hear(self, told):
        """What a program tells of itself, or of a piece of its work, which has an id then. It is kept as it was told, with who had the terminal: of
        its own words the last twenty, because what it says now can have begun some words ago."""
        said, room = {}, 6000
        for part in told.split(":", 30)[:30]:
            name, _, value = part.partition("=")
            said[name[:40]] = value[:room]
            room = max(0, room - len(value))
        piece, state = said.pop("id", "")[:100], said.get("state")
        last = self.records.get(piece) if piece else self.words[-1] if self.words else None
        if not state or last and last["said"] == said:
            return
        # Its number is the time, but always a higher one than before: it is compared with times that come from an agent's own files.
        self.number = max(self.number + 1, millis())
        word = {"n": self.number, "ms": millis(), "front": self.front(), "said": said}
        if piece:
            self.records.pop(piece, None)
            if state != "clear":
                self.records[piece] = word
            if len(self.records) > 100:  # the oldest that has come to its end goes, else the oldest
                over = [each for each, word in self.records.items() if word["said"]["state"] not in ("blocked", "working")] or list(self.records)
                del self.records[over[0]]
            return
        self.words = self.words[-19:] + [word]
        if state == "clear":
            self.records = {}
        self.app = None if state == "clear" else said.get("app")

    def front(self):
        """The group of processes that has the terminal."""
        try:
            return os.tcgetpgrp(self.terminal)
        except OSError:
            return None

    # --- what is typed

    def type(self, keys, front=None, asker=None):
        self.mark += 1
        self.typed = clock(), self.mark
        self.keys.append(Keys(keys, front, asker, self.mark))
        self.push()

    def push(self):
        """Gives the terminal what it takes of the keys, and behind them the answers to what a program has asked it. These are nobody's typing."""
        while self.keys or self.screen.replies:
            if not self.keys and self.pasting:  # they would be letters in it
                self.end_paste()
                continue
            if not self.keys:
                self.keys, self.screen.replies = [Keys("".join(self.screen.replies).encode("utf-8"))], []
            keys = self.keys[0]
            if self.gone(keys):  # it has ended in the midst of them. Behind it is a shell, which would run what comes line by line
                self.cut()
                continue
            try:
                keys.left = keys.left[os.write(self.terminal, keys.left[:4096]):]
            except BlockingIOError:
                return
            except OSError:
                self.cut()
                self.keys = []
                return
            if not keys.left:
                del self.keys[0]
                if keys.asker:
                    self.reply(keys.asker, {"mark": keys.mark})

    def gone(self, keys):
        """What these keys were for, or somebody's paste, does not have the terminal any more."""
        return keys.front not in (None, self.front())

    def cut(self):
        """What the terminal has not taken of the first keys does not go in later, and whoever waits for that is told how much has. But a letter comes to
        its end, and a key, and a paste: else all that anybody types from then on would be more of it."""
        keys = self.keys.pop(0)
        at = sent = len(keys.all) - len(keys.left)
        for key in KEY.finditer(keys.all, max(0, sent - 16), sent + 16):
            at = key.end() if key.start() < sent < key.end() else at
        rest = keys.all[sent:at] + ENDS * within(keys.all[:at])
        if rest:
            self.keys.insert(0, Keys(rest, keys.front))
        if keys.asker:
            self.reply(keys.asker, {"no": "full", "typed": at})

    def end_paste(self):
        """Somebody's paste ends here, for nobody goes on with it, or somebody else has something to type: that would be more of it."""
        client, self.pasting = self.pasting, None
        if client:
            self.type(ENDS, client.front)

    def by_hand(self, client, data):
        """A person's keys: they need no look. A paste of hers can come piece by piece, and only whole letters of it go in, for it can have to end at any time."""
        if sum(len(each.left) for each in self.keys) > 1 << 20:  # nobody reads them, and many have come and gone meanwhile: this must not grow without end
            return
        data, client.asked = client.asked + data, b""
        half = (HALF_WITHIN if within(data, client.within) else HALF).search(data)
        if half:
            data, client.asked = data[:half.start()], half.group()
        was, client.within = client.within, within(data, client.within)
        if was and self.gone(client):  # with the program that it was for
            was, data = False, data.partition(ENDS)[2]
        elif was and self.pasting is not client and data:  # it was ended here meanwhile: what comes now is one of its own
            data = data[len(ENDS):] if data.startswith(ENDS) else BEGINS + data
        if not data:
            return
        if self.pasting is not client:
            self.end_paste()
        if BEGINS in data:
            client.front = self.whose()
        self.pasting = client if client.within else None
        self.type(data, client.front if was or BEGINS in data else None)

    def whose(self):
        """Which group of processes a paste is for that begins now. One that comes to the shell is for whoever has the terminal: she has typed ahead."""
        front = self.front()
        return None if front == self.shell else front

    def fit(self, rows, cols):
        """The terminal takes this size."""
        self.redraw = []
        if (rows, cols) == (self.screen.rows, self.screen.cols):
            return
        self.mark += 1
        try:
            self.screen.resize(rows, cols)
        except Exception as trouble:
            self.fault(trouble)
            self.blank(rows, cols)
        fcntl.ioctl(self.terminal, termios.TIOCSWINSZ, struct.pack("HHHH", rows, cols, 0, 0))
        for each in self.windows():  # each terminal parts its lines in a way of its own then. Once it has come to rest it gets them as they are here
            each.anew = clock() + 0.1

    def blank(self, rows, cols):
        """An empty screen in place of the one that is there, with what a program tells its terminal only once."""
        old, self.screen = self.screen, Screen(rows, cols)
        for each in old.modes & SECOND:
            self.screen.mode(each, True)
        self.screen.modes, self.screen.title, self.screen.stops = old.modes, old.title, old.stops
        self.screen.keyboards, self.screen.other_keys = old.keyboards, old.other_keys

    def draw_anew(self):
        """The program in front draws all of it again if its terminal takes another size for a moment."""
        rows, cols = self.screen.rows, self.screen.cols
        self.blank(rows, cols)
        if clock() > self.redrawn + 10:  # what it draws can be what the fault was in
            self.redrawn = clock()
            self.redraw = [(clock() + 0.2, rows + 1 if rows == 2 else rows - 1, cols), (clock() + 0.5, rows, cols)]

    # --- who asks

    def windows(self):
        return [each for each in self.clients if each.window]

    def told(self):
        """The facts."""
        screen = self.screen
        return {"id": self.id, "name": self.name, "folder": self.folder, "parent": self.parent, "labels": self.labels, "created_ms": self.created,
                "shell": self.shell, "front": self.front(), "rows": screen.rows, "cols": screen.cols, "title": screen.title, "modes": sorted(screen.modes),
                "keyboard": screen.keyboard, "mark": self.mark, "typed": self.typed and [int((clock() - self.typed[0]) * 1000), self.typed[1]],
                "words": self.words, "records": self.records, "windows": [each.window for each in self.windows()], "faults": self.faults}

    def ask(self, client, q):
        """The answer to a question, None if it comes later."""
        do = q.get("do") if type(q) is dict else None
        if type(do) is not str or do not in self.FORMS:
            raise Wrong("no such question")
        needs, more = self.FORMS[do]
        if not all(type(q.get(name)) is kind for name, kind in needs.items()) or not all(type(q.get(name)) in (kind, type(None)) for name, kind in more.items()):
            raise Wrong("it needs something else")
        if client.fenced:
            return {"no": "sandbox"}
        if self.until and not (do == "end" and self.askers):
            return {"no": "gone"}
        if do == "end":
            self.askers.append(client)
            return self.end()
        if do == "size":
            own = next((each for each in self.windows() if each.window == q["window"]), None)
            if not own:
                return {"no": "gone"}  # another window has the terminal now
            if min(q["rows"], q["cols"]) < 1:
                raise Wrong("that is no size")
            own.size = self.fitting(q["rows"], q["cols"])
            return self.only(own) or {}
        if do == "label":
            if q.get("value") is None:
                self.labels.pop(q["name"], None)
            elif len(q["name"]) > 100 or len(q["value"]) > 1000 or len(self.labels) > 49 and q["name"] not in self.labels:
                raise Wrong("that is too much for a label")
            else:
                self.labels[q["name"]] = q["value"]
            return self.note() or {}
        self.settle()
        if do == "type":
            keys = binascii.a2b_base64(q["keys"].encode("ascii", "replace"))
            if not keys or binascii.b2a_base64(keys, newline=False) != q["keys"].encode("ascii", "replace"):
                raise Wrong("the keys are no base64")
            if self.pasting not in (None, client) and not self.gone(self.pasting):  # nothing is shown yet of what somebody pastes, so no look at that is right
                if clock() > self.typed[0] + 1:  # nor does it go on
                    self.end_paste()
                return {"no": "changed", "mark": self.mark}
            if q["mark"] != self.mark:
                return {"no": "changed", "mark": self.mark}
            if self.keys:  # somebody else's wait already
                return {"no": "full", "typed": 0}
            client.front, self.pasting = self.ahead, client if within(keys, self.pasting) else None
            return self.type(keys, self.ahead, client)  # it is answered once the terminal has taken them (push)
        if do == "renew":
            return self.renew(client)
        if do == "attach":
            self.count += 1
            client.window = self.count
            if min(q.get("rows") or 0, q.get("cols") or 0) > 0:  # one without a size only looks
                client.size = self.fitting(q["rows"], q["cols"])
                self.only(client)
            client.anew, client.within, client.front = None, bool(q.get("pasting")), self.whose()
            return dict(self.told(), window=client.window, shown=self.screen.picture(q.get("lines") or 0))
        return dict(self.told(), **(self.screen.tell(q.get("lines") or 0) if do == "read" else {}))

    def only(self, client):
        """The terminal gets the size of this window. Those of another size could only show it broken: they have to go."""
        for each in self.windows():
            if each.size and each.size != client.size:
                self.leave(each)
        self.fit(*client.size)

    def reply(self, client, answer):
        client.put(json.dumps(dict(answer, program=PROGRAM, version=VERSION)).encode("ascii") + b"\n")

    def let_in(self):
        """Somebody has opened the socket: False if nobody has. An agent's sandbox may let it do that, but what it could reach over it is outside of
        its sandbox: so whoever is kept from more than this program is told no."""
        try:
            line = self.door.accept()[0]
        except BlockingIOError:
            return False
        line.setblocking(False)
        pid, uid, _ = struct.unpack("iII", line.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))  # accounts of a network have large numbers
        if uid not in (0, os.getuid()):
            line.close()
            return True
        his = fences(pid) if pid else self.own  # who is not to be seen from here stands outside of the sandbox that this program is in
        self.clients.append(Client(line, any(a > b for a, b in zip(his, self.own))))
        return True

    def listen(self, client):
        """Takes what a client has sent. False if it is no more."""
        try:
            data = client.line.recv(1 << 16)
        except BlockingIOError:
            return True
        except OSError:
            return False
        if not data:
            return False
        client.since = clock()
        if client.window:
            self.by_hand(client, data)
        else:
            client.asked += data
        if len(client.asked) > (1 << 12 if client.fenced else 1 << 20):
            self.reply(client, {"no": "cannot", "why": "too long"})
            self.send(client)
            return False
        return True

    def serve(self, client):
        """Answers what a client has asked, one thing after the other: the next only once it has taken the answer to that before it, for else it could ask
        on and on, and this would grow. False if it is no more."""
        while self.send(client):
            if client.answer or client.window or b"\n" not in client.asked or self.keys and self.keys[0].asker is client:
                return True
            line, client.asked = client.asked.split(b"\n", 1)
            try:
                answer = self.ask(client, json.loads(line.decode("utf-8")))
            except Wrong as trouble:
                answer = {"no": "cannot", "why": str(trouble)}
            except Exception as trouble:
                if not isinstance(trouble, (ValueError, RecursionError, OSError)):  # it is no JSON, or the system does not let it
                    self.fault(trouble)
                answer = {"no": "cannot", "why": type(trouble).__name__}
            if answer is not None:
                self.reply(client, answer)
            if client.window:
                self.painted(client)
                self.by_hand(client, b"")  # keys can have come right behind its question
        return False

    def painted(self, client):
        """A window has got a picture. That may be a photo, and its line a slow one: only what comes behind it counts."""
        client.most = (1 << 20) + len(client.answer)

    def send(self, client):
        """Gives a client what it takes of what is to be sent. False if it is no more."""
        try:
            while client.answer:
                client.answer = client.answer[client.line.send(client.answer[:1 << 16]):]
                client.since = clock()
        except BlockingIOError:
            pass
        except OSError:
            return False
        return True

    def leave(self, client):
        if client not in self.clients:
            return
        self.let_go(client)
        if client.size and not self.until and not any(each.size for each in self.clients):
            self.fit(*self.first)

    def let_go(self, client):
        """It is gone, or has to go. What a person has typed in her window until now goes in still: she cannot know that nobody has read it yet. And what she
        types from here on her window keeps, for it may come back (window.py)."""
        self.clients.remove(client)
        try:
            if client.window:
                client.line.shutdown(socket.SHUT_RD)
                for _ in range(99):
                    if not self.listen(client):
                        break
        except OSError:  # there is no more to be had of it
            pass
        finally:
            client.line.close()
        if self.keys and self.keys[0].asker is client:
            self.keys[0].asker = None
            self.cut()
        if self.pasting is client:
            self.end_paste()

    # --- its days

    def run(self):
        bad = 0
        while True:
            self.failed = False
            if self.safely(self.over):
                break
            self.safely(self.round)
            bad = min(10, bad + 1) if self.failed else 0
            if bad:
                time.sleep(0.001 * 2 ** bad)  # it can come again at once, and must not keep the machine busy
        self.finish()

    def safely(self, part, *given):
        """A part of what there is to do. One that fails each time must not keep the others from their turn: whoever asks has to be heard whatever happens, above
        all when it is to go on as a version without that fault."""
        try:
            return part(*given)
        except Exception as trouble:
            self.fault(trouble)
            self.failed = True

    def fault(self, trouble):
        """It goes on in spite of a fault. How many there were is told, and what the last one was: its kind and place, nothing of what it was about."""
        at = trouble.__traceback__
        while at.tb_next:
            at = at.tb_next
        self.faults = [self.faults[0] + 1, "%s in %s, line %d" % (type(trouble).__name__, at.tb_frame.f_code.co_name, at.tb_lineno)]

    def times(self):
        """Does what is due, and says when the next thing is, None if nothing is."""
        now, due = clock(), []
        late = self.unwritten or self.app != self.noted and 1  # a disk can be slow, and a program can say another name a thousand times in a second
        if late and now >= self.written + late:
            self.note()
            late = self.unwritten
        due += [self.written + late] if late else []
        if self.keys and self.keys[0].asker and now >= self.keys[0].until:
            self.cut()
        due += [self.keys[0].until] if self.keys and self.keys[0].asker else []
        if self.redraw and now >= self.redraw[0][0]:
            (_, rows, cols), *then = self.redraw
            self.fit(rows, cols)
            self.redraw = then
        due += [self.redraw[0][0]] if self.redraw else []
        for each in self.windows():
            if each.anew and now >= each.anew:
                each.anew = None
                each.put(self.screen.picture_again().encode("utf-8"))
                self.painted(each)
            due += [each.anew] if each.anew else []
        for some in (self.windows(), [each for each in self.clients if not each.window and not each.fenced], [each for each in self.clients if each.fenced]):
            for each in some[:-30]:  # whoever forgets to close them must not keep others out: the oldest go
                self.leave(each)
        for each in self.clients[:]:
            if each.answer or not each.window:  # one that takes nothing, or asks nothing
                due.append(each.since + 10)
                if now >= each.since + 10:
                    self.leave(each)
        if self.until:
            due.append(now + 0.05 if self.askers else self.until)
        return min(due) if due else None

    def round(self):
        """Waits until something happens or is due, and does what there is to do."""
        due = self.safely(self.times)
        due = clock() + 1 if self.failed else due
        poll = select.poll()
        poll.register(self.door, select.POLLIN)
        poll.register(self.woken, select.POLLIN)
        if not self.until:
            poll.register(self.terminal, select.POLLIN | (select.POLLOUT if self.keys or self.screen.replies else 0))
        for each in self.clients:  # while the terminal takes no more a person's keys wait where they are, and so does the next question. That one is gone is always told
            poll.register(each.line, (0 if (self.keys if each.window else each.answer) else select.POLLIN) | (select.POLLOUT if each.answer else 0))
        ready = dict(poll.poll(None if due is None else max(0, due - clock()) * 1000))
        if self.woken in ready:
            os.read(self.woken, 512)
        if not self.until and self.terminal in ready:
            self.safely(self.programs, ready[self.terminal])
        for each in self.clients[:]:
            if not self.safely(self.attend, each, ready.get(each.line.fileno(), 0)):
                self.safely(self.leave, each)
        for _ in range(50 if self.door.fileno() in ready else 0):
            if not self.safely(self.let_in):
                break

    def programs(self, ready):
        """Their terminal takes keys, or has something of theirs."""
        if ready & select.POLLOUT:
            self.push()
        if not self.take() and ready & ~select.POLLOUT:
            time.sleep(0.02)  # it should not be possible, and then it would come again at once

    def attend(self, client, ready):
        """What a client has sent, and what it is to get. False if it is no more."""
        return (not ready & ~select.POLLOUT or self.listen(client)) and self.serve(client)

    # --- how it ends

    def end(self):
        """It was asked to end. The system hangs up on the shell and on what is in front, and they get three seconds. What the person has put into
        the background goes on if it does not mind that, as when any terminal is closed."""
        if not self.until:
            self.last, self.until = self.front(), clock() + 3
            self.hang_up()

    def hang_up(self):
        for each in self.windows():
            self.leave(each)
        if self.keys and self.keys[0].asker:
            self.reply(self.keys[0].asker, {"no": "gone"})
        self.keys, self.pasting = [], None
        os.close(self.inner)
        os.close(self.terminal)

    def over(self):
        """True once the shell has ended, and with it the session. If nobody has asked for that, a second passes before the note goes: where a
        login or the machine ends all of its programs, the shell can be the first of them and this one the next, and then the note has to stay."""
        try:
            pid, how = os.waitpid(self.shell, os.WNOHANG)
            self.how = how if pid else None
        except ChildProcessError:  # that was seen before
            self.how = self.how or 0
        if self.how is not None and not self.until:
            self.until = clock() + 1
            self.hang_up()
        if not self.until:
            return False
        late = clock() - self.until
        if not self.askers:
            return late > 0
        if late > 0 and self.how is None:
            os.kill(self.shell, signal.SIGKILL)
        try:
            if self.last:
                os.killpg(self.last, signal.SIGKILL if late > 0 else 0)
        except OSError:
            self.last = 0
        # What does not even end by being killed is not waited for: the system has it, or nobody asks how it has ended.
        return self.how is not None and (not self.last or late > 2)

    def finish(self):
        """In this order: a note without a socket is a session that was cut off. It is that too if the shell was ended by force and not from here."""
        if self.askers or not os.WIFSIGNALED(self.how):
            self.unlink(self.id + ".json")
        self.unlink(self.id)
        for each in self.clients:  # who has typed just then, for one, and there may have been no round since
            self.send(each)
        for each in self.askers:
            try:
                each.line.settimeout(1)
                each.line.sendall(json.dumps({"ended": True, "program": PROGRAM, "version": VERSION}).encode("ascii") + b"\n")
            except OSError:
                pass

    # --- how it goes on as a newer one

    def renew(self, client):
        """The program that stands in the folder by now goes on in the place of this one: the same process, with the same terminal and shell. It has to
        show first that it can: with the same state, but with a terminal and a socket that nobody uses. For if it could not, the agent would end."""
        path = os.path.join(FOLDER, "yorahm.py")
        there = os.lstat(path)
        if any(each.st_uid != os.getuid() or each.st_mode & 0o022 for each in (there, os.stat(FOLDER))):
            raise Wrong("others can write what it would go on as")
        if self.keys and self.keys[0].asker:
            raise Wrong("somebody types there just now")
        if self.redraw:
            self.fit(*self.redraw[-1][1:])
        state = self.handed_over()
        try:
            good, now = self.rehearsed(path, state), os.lstat(path)
        finally:
            os.close(state)
        if not good or (now.st_ino, now.st_mtime_ns) != (there.st_ino, there.st_mtime_ns):
            raise Wrong("what it would go on as cannot do it")
        for each in self.windows():  # they come back by themselves
            self.let_go(each)
        self.end_paste()  # and nobody else goes on with one
        state = self.handed_over()
        try:
            self.become(path, self.shell, self.terminal, self.inner, self.door.fileno(), client.line.fileno(), state)
        finally:
            os.close(state)

    def handed_over(self):
        """All that it takes to go on with this session, in a file in memory. Every later version has to understand it. How the screen stands is said in the
        language of terminals, and beside that what they have no words for: so the next one may keep it in quite another way."""
        screen, over = self.screen, (self.screen.gone or [b"\n"])[-1]
        keys = [(each.left, each.front) for each in self.keys] + [("".join(screen.replies).encode("utf-8"), None)] * bool(screen.replies)
        left = {"version": VERSION, "facts": self.told(), "first": self.first, "count": self.count, "app": self.app, "unwritten": bool(self.unwritten),
                "keys": [[each.decode("latin-1"), front] for each, front in keys], "picture": screen.picture(screen.KEPT), "keyboards": screen.keyboards,
                "stops": None if screen.stops is None else sorted(screen.stops), "last": screen.last, "goes_on": None if over.endswith(b"\n") else over.decode("utf-8"),
                "rest": (screen.begun.encode("utf-8") + self.decode.__self__.getstate()[0]).decode("latin-1")}
        return in_memory(json.dumps(left).encode("ascii"))

    def become(self, path, shell, *handed):
        for each in handed:
            os.set_inheritable(each, True)
        env = {name: value for name, value in given().items() if name == b"LD_LIBRARY_PATH"}  # some Pythons do not begin without that
        try:
            os.execve(PYTHON, [PYTHON, "-I", "-S", path, "hold", self.id] + [str(each) for each in (shell,) + handed], env)
        finally:  # still here
            for each in handed:
                os.set_inheritable(each, False)

    def rehearsed(self, path, state):
        """The other program tells the same of this session as this one."""
        ours, theirs = socket.socketpair()
        pid = os.fork()
        if not pid:
            signal.signal(signal.SIGALRM, signal.SIG_DFL)
            signal.setitimer(signal.ITIMER_REAL, PATIENCE)  # it ends then, whatever it has become: nothing else is done here in the meantime
            try:
                terminal, inner = os.openpty()

                def rest():
                    os.closerange(3, 1024)
                    while True:  # until that terminal hangs up
                        signal.pause()
                door = socket.socket(socket.AF_UNIX)
                door.bind("")  # the system names it
                door.listen(1)
                self.become(path, process_on(inner, rest), terminal, inner, door.fileno(), theirs.fileno(), state)
            finally:
                os._exit(1)
        theirs.close()
        try:
            ours.settimeout(PATIENCE + 1)
            ours.sendall(b'{"do": "read", "lines": 1000}\n')
            with ours.makefile("rb") as said:
                greeting, told = [json.loads(said.readline().decode("utf-8")) for _ in range(2)]
            mine = json.loads(json.dumps(self.told()))
            return greeting["renewed"] and all(told[each] == mine[each] for each in (
                "id", "name", "folder", "parent", "labels", "created_ms", "rows", "cols", "title", "modes", "keyboard", "words", "records"))
        except (OSError, ValueError, KeyError, TypeError):
            return False
        finally:
            os.kill(pid, signal.SIGKILL)
            os.waitpid(pid, 0)
            ours.close()

    def again(self, shell, terminal, inner, door, asker, state):
        """The other end of that: what the program before has left."""
        self.shell, self.terminal, self.inner = shell, terminal, inner
        for each in (terminal, inner, door, asker):
            os.set_inheritable(each, False)
        self.door = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM, fileno=door)
        self.clients = [Client(socket.socket(socket.AF_UNIX, socket.SOCK_STREAM, fileno=asker))]
        for each in (terminal, door, asker):
            os.set_blocking(each, False)
        os.lseek(state, 0, os.SEEK_SET)
        with os.fdopen(state, "rb") as f:
            left = json.loads(f.read().decode("ascii"))
        facts = left["facts"]
        self.name, self.folder, self.parent, self.labels, self.created = [facts[each] for each in ("name", "folder", "parent", "labels", "created_ms")]
        self.words, self.records, self.faults, self.mark = facts["words"], facts["records"], facts["faults"], facts["mark"] + 1
        self.app = self.noted = left["app"]
        self.unwritten = PATIENCE + 1 if left["unwritten"] else 0  # not as long as this may be only a rehearsal
        self.number = max([word["n"] for word in self.words + list(self.records.values())] or [0])
        self.typed = facts["typed"] and (clock() - facts["typed"][0] / 1000.0, facts["typed"][1])
        self.keys = [Keys(each.encode("latin-1"), front) for each, front in left["keys"]]
        self.first, self.count, self.screen = tuple(left["first"]), left["count"], Screen(facts["rows"], facts["cols"])
        try:
            self.screen.feed(left["picture"])
            self.screen.feed(self.decode(left["rest"].encode("latin-1")))
        except Exception as trouble:  # then the program in front draws it, and only what it tells its terminal once is taken from here
            self.fault(trouble)
            self.screen.modes = set(facts["modes"])
            self.draw_anew()
        self.screen.modes, self.screen.title, self.screen.other_keys = set(facts["modes"]), facts["title"], facts["keyboard"][1]
        self.screen.keyboards = [list(map(int, each)) for each in left["keyboards"]]  # the picture has only what holds now, and not what is under it
        self.screen.stops, self.screen.last = left["stops"] if left["stops"] is None else set(left["stops"]), left["last"]
        if left["goes_on"] is not None and self.screen.gone:  # the last line over the screen, if it is one with the first there: that would have ended it
            self.screen.gone[-1] = left["goes_on"].encode("utf-8")
        self.drawing = clock() if WHOLE in self.screen.modes else None
        self.reply(self.clients[0], {"renewed": True})


def hold(ident, *handed):
    """Becomes a session, and does not come back."""
    try:
        if not re.fullmatch(r"y\.[a-z0-9]{8}", ident):
            raise Wrong("that is no id")
        session = Session(ident)
        if handed:
            session.again(*map(int, handed))
        else:
            session.begin(json.loads(sys.stdin.buffer.readline().decode("utf-8")))
        why = None
    except Exception as trouble:
        why = str(trouble) if isinstance(trouble, Wrong) else getattr(trouble, "strerror", None) or repr(trouble)
    try:
        os.write(1, (why or "ready").encode("utf-8", "replace") + b"\n")
    except OSError:  # who has begun it is gone, but it is there now
        pass
    if why:
        os._exit(1)
    nothing = os.open(os.devnull, os.O_RDWR)
    for each in range(3):
        os.dup2(nothing, each)
    os.close(nothing)
    for each in (own_name, no_dump):
        try:
            each()
        except (OSError, ValueError):
            pass
    session.run()
    os._exit(0)


if __name__ == "__main__" and sys.argv[1:2] == ["hold"]:
    if "light" not in globals():
        try:
            lightly(sys._getframe().f_code)
        except OSError:  # it needs more memory then, and that is all
            pass
    hold(*sys.argv[2:])

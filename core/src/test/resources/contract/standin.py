"""The agent of the contract's cases, which is no real one: it draws what Claude Code draws, as far as the helpers read that, reports its
state (OSC 7501) where the terminal says that it takes reports, and writes down every byte that it gets, and when.

    standin.py <folder> [JSON of settings]

In the folder it writes log.jsonl, a line for each thing that has happened to it, and listens on ctl: one line of JSON asked, one answered.
That is how a case makes it work, ask or end ([Agent.do])."""
import base64
import json
import os
import re
import select
import signal
import socket
import subprocess
import sys
import termios
import time
import tty

SETTINGS = {
    "name": "claude",      # what Linux calls it
    "app": "claude-code",  # what it calls itself, None: it reports nothing
    "trust": False,        # it asks first of all whether to trust the folder, as Codex does: a piece of its work says so, before any word of its own
    "echo": 0.015,         # so long after a key it draws: the real ones take 2 to 16 ms (measured)
    "lag": 0.02,           # so long after it has said that it asks something it draws what
    "shuts": 0,            # so long it takes to end when its terminal goes, None: it does not end
    "pastes": True,        # it asks the terminal to mark a paste as one
    "arrows": False,       # it asks for the other form of the arrow keys
    "newer": False,        # it asks for keys in the newer form (the kitty keyboard protocol), as Codex does
    "helper": None,        # the name of a program that is at work for it, started by a shell of its own
    "over": "terminal",    # what that one has for its input and its output: this, "pipes", "sockets" (node's pipes are these; it opens the terminal by
                           # itself then), "output" (only what it answers goes into a pipe), "files" (as one that a script has put into the background)
    "hides": False,        # what it has open, and that of the helper: as Codex does if it gets a secret from its terminal
    "aside": False,        # its output goes into a file, and it draws all the same: as Antigravity does
}
KEYS = {b"\r": "enter", b"\t": "tab", b"\x7f": "backspace", b" ": "space", b"\x15": "ctrl+u", b"\x1b": "esc"}
ARROWS = {b"A": "up", b"B": "down", b"C": "right", b"D": "left"}
RULE = "\u2500"
HIDES = "import ctypes; ctypes.CDLL(None).prctl(4, 0, 0, 0, 0)"  # PR_SET_DUMPABLE: then not even its own name can be written any more


def faint(words):
    return "\x1b[2m%s\x1b[22m" % words


def inverse(words):
    """As the letter is drawn on which the cursor stands."""
    return "\x1b[7m%s\x1b[27m" % words


class Agent:
    def __init__(self, folder, settings):
        self.folder, self.set = folder, dict(SETTINGS, **settings)
        self.state, self.box, self.suggestion, self.cursor, self.dialog, self.talk = "idle", "", "", None, None, []
        self.later, self.said, self.pending, self.takes = [], None, b"", False
        os.makedirs(folder, exist_ok=True)
        self.log_file = open(os.path.join(folder, "log.jsonl"), "a", buffering=1, encoding="utf-8")
        with open("/proc/self/comm", "w") as f:
            f.write(self.set["name"])
        self.names = {(b"\x1bO" if self.set["arrows"] else b"\x1b[") + letter: name for letter, name in ARROWS.items()}
        self.names.update(KEYS)
        if self.set["newer"]:
            self.names.update({b"\x1b[27u": "esc", b"\x1b[117;5u": "ctrl+u", b"\x1b": "the older esc", b"\x15": "the older ctrl+u"})
        # Where its input is no terminal it opens that by itself, as Claude Code does.
        self.keys, self.screen = 0 if os.isatty(0) else os.open("/dev/tty", os.O_RDWR), os.dup(1)
        if self.set["aside"]:
            for output in 1, 2:
                os.dup2(self.log_file.fileno(), output)
        if self.set["hides"]:
            exec(HIDES)
        self.before = termios.tcgetattr(self.keys)
        tty.setraw(self.keys)
        signal.signal(signal.SIGHUP, self.hung_up)
        signal.signal(signal.SIGTERM, self.hung_up)
        signal.signal(signal.SIGWINCH, self.resized)
        if self.set["helper"]:
            does = [HIDES] * self.set["hides"] + ["tty = open(\"/dev/tty\")"] * (self.set["over"] == "sockets")
            code = "; ".join(["open(\"/proc/self/comm\", \"w\").write(\"%s\")" % self.set["helper"]] + does + ["import time; time.sleep(60)"])
            pipe, null, (self.line, its) = subprocess.PIPE, open(os.devnull), socket.socketpair()
            to = {"pipes": {"stdin": pipe, "stdout": pipe}, "sockets": {"stdin": its, "stdout": its}, "output": {"stdin": self.keys, "stdout": pipe},
                  "files": {"stdin": null, "stdout": self.log_file}}
            subprocess.Popen(["sh", "-c", "%s -c '%s'; true" % (sys.executable, code)], **to.get(self.set["over"], {"stdin": self.keys, "stdout": self.screen}))
        self.out("\x1b[?1049h\x1b[2J\x1b[H\x1b[?25l" + "\x1b[?2004h" * self.set["pastes"] + "\x1b[?1h" * self.set["arrows"] + "\x1b[>1u" * self.set["newer"])
        self.ask_terminal()
        if self.set["trust"]:
            self.do("ask", title="Do you trust this folder?", kind="permission", id="startup/trust")
        else:
            self.report()
            self.draw()
        self.control, here = socket.socket(socket.AF_UNIX), os.getcwd()
        os.chdir(folder)  # a socket's name can have 107 letters, and a folder is easily longer
        self.control.bind("new")
        self.control.listen(8)
        os.rename("new", "ctl")  # who finds it can ask
        os.chdir(here)

    def log(self, **what):
        self.log_file.write(json.dumps(dict(what, at=round(time.time(), 4)), ensure_ascii=False) + "\n")

    def out(self, text):
        data = text.encode("utf-8", "replace")
        while data:
            data = data[os.write(self.screen, data):]

    def ask_terminal(self):
        """Whether it takes reports. Every terminal answers the second question, so nobody waits long for one that does not."""
        self.out("\x1b]7501;?\x1b\\\x1b[c")
        data, end = b"", time.time() + 2
        while time.time() < end and not data.endswith(b"c"):
            if select.select([self.keys], [], [], 0.05)[0]:
                data += os.read(self.keys, 4096)
        self.takes = b"\x1b]7501;?" in data
        self.log(terminal=data.decode("utf-8", "replace"))

    def report(self, **more):
        said = dict({"state": "blocked" if self.dialog else self.state, "app": self.set["app"]}, **more)
        if self.dialog:
            said.update(kind=self.dialog["kind"], msg=self.dialog["title"], **self.dialog["piece"])
        words = ":".join("%s=%s" % (name, base64.b64encode(value.encode()).decode() if name == "msg" else value) for name, value in said.items())
        if self.takes and self.set["app"] and words != self.said:
            self.said = words
            self.out("\x1b]7501;%s\x1b\\" % words)
            self.log(reported=said)

    # --- its screen

    def lines(self, cols):
        head = [line for who, words in self.talk for line in ("%s %s" % (who, words.replace("\n", "\n  "))).split("\n") + [""]]
        if self.dialog and self.dialog["drawn"]:
            rows = ["%s %d. %s" % ("\u276f" if i == self.dialog["cursor"] else " ", i + 1, row) for i, row in enumerate(self.dialog["rows"])]
            return head, [RULE * cols, " " + self.dialog["title"], ""] + rows + ["", " Enter to select \u00b7 Esc to cancel"]
        if self.state == "working":
            head += ["\u2736 Working\u2026 (esc to interrupt)"]
        words, rule, at = self.box.replace("\n", "\n  "), faint(RULE * cols), self.cursor
        if not words and self.suggestion:
            words = inverse(self.suggestion[0]) + "\x1b[38;5;245m%s\x1b[39m" % faint(self.suggestion[1:])
        elif at is not None:
            words = words[:at] + inverse(words[at:at + 1] or " ") + words[at + 1:]
        return head, [rule] + ("\u276f\u00a0" + words).split("\n") + [rule, faint("  ? for shortcuts")]

    def draw(self):
        cols, rows = os.get_terminal_size(self.screen)
        head, foot = self.lines(cols)
        room = max(0, rows - len(foot))
        head = head[-room:] if room else []
        screen = (head + [""] * (room - len(head)) + foot)[-rows:]
        self.out("\x1b[?2026h" + "".join("\x1b[%d;1H\x1b[2K%s" % (i + 1, line) for i, line in enumerate(screen)) + "\x1b[?2026l")

    def in_a_moment(self, seconds, what):
        self.later.append((time.time() + seconds, what))

    # --- what it is made to do

    def do(self, what, **how):
        """work: until it is done, for [seconds] if given. ask: something, with [rows] to choose from, and with an [id] a piece of its work does.
        say: a [state], and more of a report. suggest: grey [words] in its empty box. put: the cursor [at] a letter of what stands there. title: of
        its terminal. exit: as a person ends it. state: what it knows of itself."""
        if what == "work":
            self.state = "working"
            if how.get("seconds") is not None:
                self.in_a_moment(how["seconds"], self.done)
        elif what == "ask":
            self.dialog = {"title": how["title"], "rows": how.get("rows") or ["Yes", "No"], "kind": how.get("kind", "question"), "cursor": 0, "drawn": False,
                           "piece": {"id": how["id"]} if "id" in how else {}}
            self.in_a_moment(self.set["lag"], self.show)
        elif what == "say":
            self.state = how.pop("state", self.state)
            return self.report(**how)
        elif what == "suggest":
            self.suggestion = how["words"]
        elif what == "put":
            self.cursor = how["at"]
        elif what == "title":
            return self.out("\x1b]0;%s\x07" % how["words"])
        elif what == "exit":
            self.end()
        elif what == "state":
            return {"pid": os.getpid(), "state": self.state, "box": self.box, "dialog": self.dialog}
        else:
            getattr(self, what)(**how)
        self.report()
        self.draw()

    def show(self):
        if self.dialog:
            self.dialog["drawn"] = True
            self.draw()
            self.log(drawn=self.dialog["title"])

    def done(self):
        if self.state == "working":
            self.state = "done"
            self.talk.append(("\u25cf", "All done here."))
            self.report()
            self.draw()

    def close(self, row):
        self.log(answer=row, to=self.dialog["title"])
        piece, self.dialog = self.dialog["piece"], None
        if piece:
            self.report(state="clear", **piece)
        works = row and not piece
        self.state = "working" if works else "idle"
        self.report()
        if works:
            self.in_a_moment(0.1, self.done)

    # --- what is typed

    def paste(self, words):
        self.log(paste=words)
        if not self.dialog:
            self.box += words

    def key(self, name):
        self.log(key=name)
        if self.dialog:
            rows = self.dialog["rows"]
            if name in ("up", "down"):
                self.dialog["cursor"] = max(0, min(len(rows) - 1, self.dialog["cursor"] + (1 if name == "down" else -1)))
            elif name in ("enter", "esc"):
                self.close(self.dialog["cursor"] + 1 if name == "enter" else None)
            elif name.isdigit() and 0 < int(name) <= len(rows):
                self.close(int(name))
        elif name == "enter" and self.box:
            words, self.box = self.box, ""
            self.log(message=words)
            self.talk.append(("\u276f", words))
            self.state = "working"
            self.report()
            self.in_a_moment(0.2, self.done)
        elif name == "esc" and self.state == "working":
            self.state = "idle"
            self.report()
        elif name == "backspace":
            self.box = self.box[:-1]
        elif name == "ctrl+u":
            self.box = self.box.rpartition("\n")[0]
        elif len(name) == 1 or name == "space":
            self.box += " " if name == "space" else name

    def typed(self, data):
        self.log(bytes=data.hex())
        self.pending += data
        while self.pending:
            if self.pending.startswith(b"\x1b[200~"):
                end = self.pending.find(b"\x1b[201~")
                if end < 0:
                    return  # the rest of the paste is still to come
                words, self.pending = self.pending[6:end], self.pending[end + 6:]
                self.paste(words.decode("utf-8", "replace"))
                continue
            sequence = re.match(rb"\x1b[\[O][0-9;?]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)", self.pending)
            letter = self.pending.decode("utf-8", "ignore")[:1]
            if not sequence and not letter:
                return  # a part of a letter
            piece = sequence.group() if sequence else letter.encode()
            self.pending = self.pending[len(piece):]
            self.key(self.names.get(piece) or (repr(piece) if sequence else letter))
        self.in_a_moment(self.set["echo"], self.draw)

    # --- its days

    def resized(self, *_):
        self.log(resized=list(os.get_terminal_size(self.screen)))
        self.in_a_moment(0, self.draw)

    def hung_up(self, *_):
        if self.set["shuts"] is not None:
            time.sleep(self.set["shuts"])
            os._exit(0)

    def end(self, code=0):
        self.out("\x1b]7501;state=clear\x1b\\\x1b[?2004l\x1b[?25h\x1b[?1049l")
        termios.tcsetattr(self.keys, termios.TCSAFLUSH, self.before)
        os._exit(code)

    def answer(self):
        line = self.control.accept()[0]
        asked = line.makefile("rb").readline()
        try:
            said = self.do(**json.loads(asked.decode("utf-8"))) or {}
        except Exception as trouble:  # the case is to see it, not the terminal
            said = {"trouble": repr(trouble)}
        line.sendall(json.dumps(said).encode() + b"\n")
        line.close()

    def run(self):
        while True:
            now = time.time()
            for due in [each for each in self.later if each[0] <= now]:
                self.later.remove(due)
                due[1]()
            wait = min([each[0] for each in self.later] + [now + 30]) - time.time()
            ready = select.select([self.keys, self.control], [], [], max(0.0, wait))[0]
            if self.keys in ready:
                try:
                    data = os.read(self.keys, 1 << 16)
                except OSError:
                    data = b""
                if data:
                    self.typed(data)
                else:  # its terminal is gone
                    self.hung_up()
                    time.sleep(0.1)
            if self.control in ready:
                self.answer()


if __name__ == "__main__":
    Agent(sys.argv[1], json.loads(sys.argv[2]) if len(sys.argv) > 2 else {}).run()

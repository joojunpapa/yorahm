"""The server of the fake hc (fakehc.py): its API, and those of hc's ways that an adapter has to cope with. It keeps real terminals. Its times
can be set as the real one's can: HC_QUIET_MS, HC_DRAFT_MS, HC_SETTLE_MS, HC_FOREGROUND_MS. It ends once its socket is gone, or the process
that FAKEHC_FOR names.

What the real one can and this one cannot: templates, waits, events, other machines, settings, a new shell for one that was lost."""
import base64
import fcntl
import json
import os
import re
import signal
import socket
import struct
import sys
import threading
import time

sys.dont_write_bytecode = True
from terminals import FAINT, INVERSE, PLAIN, Terminal

VERSION, STATE = "0.1.21", os.path.expanduser("~/.local/state/herdr-core")
DATA, CREDIT, CLOSE, RESIZE, FOCUS, FACTS, ANSWER = range(7)  # kinds of frames
SIGNS = "0123456789bcdfghjkmnpqrstvwxyz"
KEYS = {"enter": "\r", "esc": "\x1b", "tab": "\t", "space": " ", "backspace": "\x7f", "up": "A", "down": "B", "right": "C", "left": "D"}


def address(number):
    """t1 to t9, then t10 to t9z, with 30 signs: no vowels, and no l."""
    rest, size, length = number - 1, 9, 0
    while rest >= size:
        rest, size, length = rest - size, size * 30, length + 1
    return "t%d%s" % (rest // 30 ** length + 1, "".join(SIGNS[rest // 30 ** each % 30] for each in reversed(range(length))))


def seconds(name, usual):
    """The real one lets its times be set too, for tests."""
    return int(os.environ.get(name) or usual) / 1000.0


class Refusal(Exception):
    def __init__(self, kind, message, hint=""):
        Exception.__init__(self, kind)
        self.kind, self.message, self.hint = kind, message, hint


class Session:
    """One terminal: hc's record of it, who looks at it, and what a person has typed there."""

    def __init__(self, core, address, name, argv, folder, keep, parent):
        self.core, self.windows, self.queue = core, [], threading.Lock()  # one that types at a time
        self.last_key, self.draft, self.draft_ended, self.held = 0, 0, False, None
        self.record = {
            "address": address, "argv": argv, "cols": 200, "created_ms": int(time.time() * 1000), "cwd": folder, "die_with_parent": False,
            "exit_code": None, "finished_ms": None, "identity": "ghostty", "keep": keep, "labels": {}, "name": name, "notify": True, "parent": parent,
            "pid": None, "reason": None, "reported": False, "rm": False, "rows": 120, "screen": "exact", "signal": None, "state": "live",
            "status": None, "status_ms": None, "template": None, "title": "", "turn": 0}
        self.records = {}
        env = dict(os.environ, TERM="xterm-256color", COLORTERM="truecolor", TERM_PROGRAM="ghostty", HC_TERMINAL_ID=address, PWD=folder)
        self.terminal = Terminal(argv, folder, env, 120, 200, self.heard)
        self.record["pid"] = self.terminal.pid
        self.last_output = time.time()

    @property
    def lives(self):
        return self.record["state"] == "live"

    def told(self):
        return dict(self.record, **({"records": self.records} if self.records else {}))

    def ends(self):
        """With its first program, whatever else still runs there."""
        _, status = os.waitpid(self.terminal.pid, 0)
        killed = os.WTERMSIG(status) if os.WIFSIGNALED(status) else None
        self.reset()
        self.record.pop("foreground", None)
        self.record.update(state="finished", finished_ms=int(time.time() * 1000), exit_code=None if killed else os.WEXITSTATUS(status), signal=killed,
                           reason=self.record["reason"] or "exited")
        for window in self.windows:
            window.send(CLOSE, json.dumps({"reason": self.record["reason"]}).encode())

    def heard(self, data):
        if data is None or not self.lives:
            return
        self.last_output = time.time()
        screen = self.terminal.screen
        self.record["title"] = screen.title
        for report in screen.reports:
            self.report(report)
        screen.reports = []
        for window in self.windows:
            window.show(data)

    # --- what the program says of itself

    def word(self):
        """Its own. For a piece of its work that asks something nothing is held back, and that has no time either."""
        return (self.record["status"] or {}).get("state")

    def report(self, said):
        """A state that is none of the five changes nothing."""
        piece, state = said.get("id"), said.get("state")
        self.record["reported"] = True
        if state == "clear":
            return self.records.pop(piece, None) if piece else self.reset()
        if state not in ("idle", "working", "done", "blocked", "error"):
            return
        status = {k: said[k] for k in ("state", "kind", "app") if said.get(k)}
        status.update({k: base64.b64decode(said[k]).decode("utf-8", "replace") for k in ("title", "msg") if said.get(k)})
        if piece:
            self.records[piece] = status
        else:
            self.says(status)

    def says(self, status):
        """The turn goes up as often as it leaves off working. Its time is that of another state than before, or of none any more."""
        before, self.record["status"] = self.word(), status
        if self.word() != before:
            self.record.update(status_ms=int(time.time() * 1000), turn=self.record["turn"] + (before == "working"))

    def reset(self):
        self.says(None)
        self.records = {}

    def look(self):
        """Which program is in front, asked twice a second: the one that leads the group there. Where that is the shell again, what an agent
        has said of itself is over."""
        leader = self.terminal.leader()
        try:
            with open("/proc/%d/comm" % leader) as name, open("/proc/%d/cmdline" % leader) as argv:
                self.record["foreground"] = {"name": name.read().strip(), "argv": argv.read().split("\0")[:-1], "pid": leader, "cwd": os.readlink("/proc/%d/cwd" % leader)}
        except OSError:
            self.record.pop("foreground", None)
        if leader == self.record["pid"]:
            self.reset()

    # --- what is typed

    def person(self, data):
        """hc counts what stands in the program's input box by the keys: Enter, ctrl+c and ctrl+u empty it."""
        self.last_key = time.time()
        for key in re.sub("\x1b\\[[0-9;?]*[@-~]", "", data.decode("utf-8", "replace")):
            self.draft_ended = key in "\r\x03\x15"
            self.draft = 0 if self.draft_ended else max(0, self.draft - 1) if key == "\x7f" else self.draft + (key >= " ")
        self.window_types(data)

    def fit(self):
        """The terminal has the size of the window that was opened last, as long as there is one that has a size."""
        rows, cols = ([each.size for each in self.windows if each.size] or [(120, 200)])[-1]
        if (rows, cols) != (self.record["rows"], self.record["cols"]):
            self.record.update(rows=rows, cols=cols)
            self.terminal.fit(rows, cols)

    def window_types(self, data):
        if self.held is None:
            self.terminal.type(data)
        else:
            self.held += data

    def wait(self, submits):
        """So long somebody who types here has to have stopped: 3 s, or with unsent words until they are sent or cleared, a minute at most."""
        if submits and self.draft_ended:
            return self.last_key + 0.2 - time.time()
        hold = seconds("HC_QUIET_MS", 3000)
        return self.last_key + (max(hold, seconds("HC_DRAFT_MS", 60000)) if submits and self.draft else hold) - time.time()

    def type(self, pieces, submits=False):
        """What a window types meanwhile comes behind it. A call that nobody waits for any more types all the same."""
        with self.queue:
            while self.lives and self.wait(submits) > 0:
                time.sleep(0.01)
            if not self.lives:
                raise Refusal("finished", "%s has finished" % self.record["address"], "hc read %s" % self.record["address"])
            pieces = pieces()
            self.held = b""
            try:
                for data, pause in pieces:
                    self.terminal.type(data)
                    time.sleep(pause)
            finally:
                held, self.held = self.held, None
                self.terminal.type(held)

    def key(self, name):
        """A key as the program has asked for it."""
        screen = self.terminal.screen
        if name in ("up", "down", "left", "right"):
            return ("\x1bO" if 1 in screen.modes else "\x1b[") + KEYS[name]
        if name == "esc" and screen.keyboard & 1:
            return "\x1b[27u"
        if re.fullmatch("ctrl\\+[a-z]", name):
            return "\x1b[%d;5u" % ord(name[-1]) if screen.keyboard & 1 else chr(ord(name[-1]) - 96)
        if name in KEYS or re.fullmatch(r"[A-Za-z0-9,./;'\[\]\\=`-]", name):
            return KEYS.get(name, name)
        raise Refusal("invalid_params", "unknown key \"%s\" (try enter, esc, up, ctrl+c, alt+x, f5, a)" % name, "see `hc schema`")

    # --- what a window gets

    def paint(self):
        """The main screen, over it the other one if the program has that, and what it has said of itself."""
        screen = self.terminal.screen
        on = "".join("\x1b[?%d%s" % (mode, "h" if mode in screen.modes else "l") for mode in (1, 1000, 1002, 1003, 1006, 2004))
        x, y = (screen.x, screen.y) if screen.lines is screen.main else screen.saved[:2]
        out = "\x18\x1b[!p\x1b[?2026l\x1b[=0;1u\x1b[?1049l\x1b[H\x1b[2J" + on + self.sheet(screen.main, x, y)
        if screen.lines is not screen.main:
            out += "\x1b[?1049h\x1b[!p" + on + self.sheet(screen.lines, screen.x, screen.y)
        out += ("\x1b[=%d;1u" % screen.keyboard if screen.keyboard else "") + ("\x1b]2;%s\x1b\\" % screen.title if screen.title else "") + "\x1b[?9001l"
        for piece, status in [("", self.record["status"])] * bool(self.record["status"]) + sorted(self.records.items()):
            said = [("state", status["state"]), ("id", piece)] + [(k, status.get(k)) for k in ("kind", "app")]
            said += [(k, base64.b64encode(status.get(k, "").encode()).decode()) for k in ("title", "msg")]
            out += "\x1b]7501;%s\x1b\\" % ":".join("%s=%s" % each for each in said if each[1])
        return out.encode("utf-8", "replace")

    @staticmethod
    def sheet(lines, x, y):
        rows = []
        for row in lines:
            out, pen = "", PLAIN
            for letter, look in row if row.text().strip() else ():
                if look != pen:
                    out += "\x1b[0m" + "\x1b[2m" * bool(look[0] & FAINT) + "\x1b[7m" * bool(look[0] & INVERSE) + "\x1b[%sm" % look[1] * bool(look[1])
                    pen = look
                out += letter
            rows.append(out.rstrip(" ") if pen == PLAIN else out + "\x1b[0m")
        while len(rows) > 1 and not rows[-1]:
            rows.pop()
        return "\x1b[3g\x1b[9G\x1bH\x1b[H%s\x1b[%d;%dH\x1b[0m" % ("\r\n".join(rows), y + 1, x + 1)


class Window:
    """What it is sent waits once it is 256 KB more than it has said that it has read. One that only watches has no size of its own, nor one
    that says none. That it is back again does not matter for this."""

    def __init__(self, line, channel, wanted):
        self.line, self.channel, self.watches, self.credit, self.waits = line, channel, bool(wanted.get("observe")), 256 << 10, b""
        self.size = (wanted["rows"], wanted["cols"]) if wanted["rows"] and wanted["cols"] and not self.watches else None

    def send(self, kind, payload=b""):
        self.line.send(self.channel, kind, payload)

    def show(self, data=b"", read=0):
        self.waits, self.credit = self.waits + data, self.credit + read
        while self.waits and self.credit > 0:
            piece, self.waits = self.waits[:min(16 << 10, self.credit)], self.waits[min(16 << 10, self.credit):]
            self.credit -= len(piece)
            self.send(DATA, piece)


class Line:
    """One that asks. After hello it speaks in frames, and its calls run side by side."""

    def __init__(self, core, connection):
        self.core, self.connection, self.file, self.lock = core, connection, connection.makefile("rb"), threading.Lock()
        self.windows = {}  # by their channels: (the session, the window)

    def write(self, data):
        with self.lock:
            try:
                self.connection.sendall(data)
            except OSError:
                pass

    def send(self, channel, kind, payload):
        self.write(struct.pack("<IBI", channel, kind, len(payload)) + payload)

    def serve(self):
        for asked in iter(self.file.readline, b""):
            reply = self.reply(asked)
            self.write(json.dumps(reply, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode("utf-8", "replace") + b"\n")
            if reply.get("result", {}).get("framed"):
                self.frames()
                break
        for session, window in self.windows.values():
            session.windows.remove(window)
            session.fit()
        self.connection.shutdown(socket.SHUT_RDWR)

    def frames(self):
        while True:
            head = self.file.read(9)
            if len(head) < 9:
                return
            channel, kind, size = struct.unpack("<IBI", head)
            payload = self.file.read(size)
            session, window = self.windows.get(channel, (None, None))
            if channel == 0 and kind == DATA:
                threading.Thread(target=lambda asked=payload: self.answer(asked), daemon=True).start()
            elif session and kind == CLOSE:
                session.windows.remove(self.windows.pop(channel)[1])
                session.fit()
                window.send(CLOSE)
            elif session and kind == CREDIT:
                with session.terminal.lock:
                    window.show(read=struct.unpack("<I", payload)[0])
            elif session and not window.watches and kind in (DATA, ANSWER):
                (session.person if kind == DATA else session.window_types)(payload)

    def answer(self, asked):
        reply = self.reply(asked, framed=True)
        opened = reply.pop("opened", None)
        self.send(0, DATA, json.dumps(reply, ensure_ascii=False).encode("utf-8", "replace"))
        if opened:
            session, window = opened
            with session.terminal.lock:
                session.windows.append(window)
                session.fit()
                window.show(session.paint())

    def reply(self, asked, framed=False):
        try:
            asked = json.loads(asked.decode("utf-8", "replace"))
        except ValueError as trouble:
            return self.trouble(None, Refusal("parse_error", str(trouble), "see `hc schema`"), -32700)
        try:
            if asked["method"] == "terminal.attach":
                return self.attach(asked, framed)
            call = getattr(self.core, asked["method"].replace(".", "_"), None)
            if not call:
                raise Refusal("unknown_method", "unknown method \"%s\"" % asked["method"], "see `hc schema`")
            return {"id": asked["id"], "jsonrpc": "2.0", "result": call(**asked["params"])}
        except Refusal as trouble:
            return self.trouble(asked["id"], trouble)

    @staticmethod
    def trouble(number, trouble, code=-32000):
        return {"error": {"code": code, "data": {"hint": trouble.hint, "kind": trouble.kind}, "message": trouble.message}, "id": number, "jsonrpc": "2.0"}

    def attach(self, asked, framed):
        if not framed:
            raise Refusal("needs_framed", "attach needs a framed connection", "send hello with framed: true first, or use `hc attach`")
        session = self.core.find(asked["params"]["terminal"])
        if not session.lives:
            raise Refusal("finished", "%s has finished" % session.record["address"], "read what it left: hc read %s" % session.record["address"])
        window = Window(self, len(self.windows) + 1, asked["params"])
        self.windows[window.channel] = session, window
        result = {"automatic_input": True, "channel": window.channel, "resize_notifications": False, "terminal": session.told()}
        return {"id": asked["id"], "jsonrpc": "2.0", "result": result, "opened": (session, window)}


class Core:
    def __init__(self):
        self.sessions, self.lock, self.count = [], threading.Lock(), 0

    # --- its API

    def hello(self, framed=False, **_):
        return {"framed": framed, "generation": 1, "version": VERSION, "features": ["framed", "attach", "automatic_input"], "core": {"id": "0", "name": "desk"}}

    def find(self, wanted):
        if not wanted:
            raise Refusal("needs_target", "which terminal?", "pass an address like t7 or a name")
        if "/" in wanted:
            raise Refusal("machine_unknown", "unknown machine \"%s\"" % wanted.partition("/")[0], "no machines yet: hc machine add <ssh-target>")
        found = [each for each in self.sessions if wanted in (each.record["address"], each.record["name"])]
        if not found:
            raise Refusal("not_found", "no terminal \"%s\"" % wanted, "see `hc ls --all`")
        return next((each for each in found if each.lives), found[-1])  # of one name the one that lives, else the last

    def terminal_list(self, all=False):
        shown = [each.told() for each in self.sessions if all or each.lives]
        return {"hidden_finished": len(self.sessions) - len(shown), "machines": [], "terminals": shown}

    def terminal_get(self, terminal):
        return self.find(terminal).told()

    def terminal_read(self, terminal, lines=0):
        screen = self.find(terminal).terminal.screen
        return {"complete": True, "how": "history" if lines else "screen", "text": screen.text(lines)}

    def terminal_run(self, name, cwd, keep=False, parent=None, argv=()):
        if not re.fullmatch("[a-z0-9][a-z0-9._-]{0,31}", name) or re.fullmatch("t[1-9][%s]*" % SIGNS, name):
            raise Refusal("invalid_params", "bad name \"%s\": use 1-32 of a-z 0-9 - _ . starting with a letter or digit, not shaped like an id (t7)" % name, "see `hc schema`")
        with self.lock:
            if any(each.lives and each.record["name"] == name for each in self.sessions):
                raise Refusal("name_taken", "a live terminal is already named \"%s\"" % name, "pick another name, or kill the one holding it")
            self.count += 1
            session = Session(self, address(self.count), name, list(argv) or [os.environ.get("SHELL") or "/bin/sh"], cwd, keep, parent)
            if session.terminal.failed:
                os.waitpid(session.terminal.pid, 0)
                why = os.strerror(session.terminal.failed), session.terminal.failed
                raise Refusal("spawn_failed", "cannot start \"%s\": %s (os error %d)" % ((session.record["argv"][0],) + why), "check the program name and cwd")
            self.sessions.append(session)
        for each in (session.terminal.listen, session.ends):
            threading.Thread(target=each, daemon=True).start()
        return session.told()

    def terminal_kill(self, terminal):
        """It hangs up on the shell and on what is in front, and is done once the shell has ended. If that does not want to, it is killed."""
        session = self.find(terminal)
        for number, limit in ((signal.SIGHUP, 0.5), (signal.SIGTERM, 0.5), (signal.SIGKILL, 2)):
            if not session.lives:
                break
            session.record["reason"] = "killed"
            if number == signal.SIGHUP:
                session.terminal.kill(number)
            else:
                os.kill(session.record["pid"], number)
            end = time.time() + limit
            while session.lives and time.time() < end:
                time.sleep(0.005)
        return session.told()

    def terminal_rm(self, terminal):
        session = self.find(terminal)
        if session.lives:
            raise Refusal("live", "%s is still running" % session.record["address"], "kill it first: hc kill %s" % session.record["address"])
        self.sessions.remove(session)
        return {"removed": session.record["address"]}

    def terminal_label(self, terminal, labels):
        session = self.find(terminal)
        session.record["labels"] = {k: v for k, v in dict(session.record["labels"], **labels).items() if v}
        return session.told()

    def terminal_keys(self, terminal, keys):
        session = self.find(terminal)
        session.type(lambda: [(session.key(name).encode(), 0.03) for name in keys])
        return {"status": session.word(), "turn": session.record["turn"]}

    def terminal_send(self, terminal, text, force=False, **more):
        """Enter 0.2 s behind the words. It looks at the state once nobody has a draft there any more."""
        session, wanted, then = self.find(terminal), more.get("if"), {}
        end = time.time() + 5  # a program that is starting is given so long to have done with drawing
        while session.record["created_ms"] / 1000.0 + 10 > time.time() and session.last_output + seconds("HC_SETTLE_MS", 800) > time.time():
            if time.time() > end:
                raise Refusal("unavailable", "%s is still starting: its output has not settled" % session.record["address"], "nothing was typed")
            time.sleep(0.01)

        def pieces():
            word = session.word()
            if word == "blocked" and not force:
                raise Refusal("blocked", "%s is blocked" % session.record["address"], "typing would answer its dialog; read its screen first, or --force")
            if wanted and word != wanted:
                raise Refusal("status_mismatch", "%s is %s, not %s" % (session.record["address"], word or "silent", wanted), "nothing was typed")
            then.update(status=word, turn=session.record["turn"])
            session.draft = 0
            return [((("\x1b[200~%s\x1b[201~" if 2004 in session.terminal.screen.modes else "%s") % text).encode(), 0.2), (b"\r", 0)]
        session.type(pieces, submits=True)
        if not session.record["reported"]:
            return dict(then, started=None)
        end = time.time() + 5
        while session.word() != "working" and session.record["turn"] == then["turn"] and time.time() < end:
            time.sleep(0.005)
        return dict(then, started=session.word() == "working" or session.record["turn"] > then["turn"])

    # --- its days

    def serve(self):
        os.chdir(STATE)  # a socket's name can have 107 letters, and a folder is easily longer
        only = open("core.lock", "w")
        try:
            fcntl.flock(only, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:  # two calls at once have both found none
            return
        listener = socket.socket(socket.AF_UNIX)
        listener.bind("new.sock")
        listener.listen(64)
        os.rename("new.sock", "default.sock")
        threading.Thread(target=self.watch, daemon=True).start()
        while True:
            line = Line(self, listener.accept()[0])
            threading.Thread(target=line.serve, daemon=True).start()

    def watch(self):
        owner = os.environ.get("FAKEHC_FOR")
        while os.path.exists("default.sock") and (not owner or os.path.exists("/proc/" + owner)):
            time.sleep(seconds("HC_FOREGROUND_MS", 500))
            for session in list(self.sessions):
                if session.lives:
                    session.look()
        for session in self.sessions:
            if session.lives:
                session.terminal.kill(signal.SIGHUP)
        os._exit(0)


if __name__ == "__main__":
    Core().serve()

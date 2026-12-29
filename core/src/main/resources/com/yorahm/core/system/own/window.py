# A person's window on a session, in the terminal in which the command was typed. It is painted from the screen that the session's program keeps,
# and from then on gets what the programs there write. How it is asked and what it is told is in session.py, over it in this file.
import fcntl
import json
import os
import re
import select
import signal
import socket
import struct
import sys
import termios
import time
import tty

# ctrl+\ leaves it, as with hc. In the newer ways to write keys that is another text: kitty's, whose second number is 1 and what is held (4: ctrl;
# 64, 128: the locks), with 1 or 2 behind it for a key that goes down or repeats; and xterm's. A paste has a mark on each side.
LEAVES = rb"\x1c|\x1b\[92(?::[\d:]*)?;(?:5|69|133|197)(?::[12])?(?:;[\d:]*)?u|\x1b\[27;5;92~"
MARK = rb"\x1b\[20([01])~"  # 0: a paste begins, 1: it ends
BY_HAND, PASTE = re.compile(MARK + b"|" + LEAVES), re.compile(MARK)
# What a session's program does not type yet at the end of a person's keys, and throws away when her window goes: the two are its own (session.py).
HALF = re.compile(rb"\x1b\[2(?:0[01]?)?\Z")
HALF_WITHIN = re.compile(rb"(?:\x1b\[200~)?(?:\x1b(?:\[(?:2(?:01?)?)?)?|[\xc0-\xff]|[\xe0-\xff][\x80-\xbf]|[\xf0-\xff][\x80-\xbf]{2})?\Z")
MODE = re.compile(rb"\x1b\[\?([\d;]+)([hl])")
# What a program can tell a terminal beside the modes that stays there once it is gone, and how it is taken back: colours (all of them, letters, ground,
# cursor), a link, a bar that says how far something is, the form of the pointer, and that of the cursor. The folder (7) is this command's own again.
STAYS = re.compile(rb"\x1b\](4|7|8|9;4|1[012]|22);|\x1b\[\d*( q)")
BACK = {b"4": "]104", b"10": "]110", b"11": "]111", b"12": "]112", b"8": "]8;;", b"9;4": "]9;4;0", b"22": "]22;"}


class Window:
    """[id]: the session. [told]: its facts as this window last had them. [modes]: what the programs there have asked of this terminal, and [stays] what
    they have told it. [keys]: what was typed here and is not there yet, and [sent] the last of what is. [pasting]: all of it ends in the midst of a
    paste. [before]: its last letters, for a mark or a key that comes in two pieces."""

    def __init__(self, id):
        self.id, self.line, self.told, self.modes, self.stays, self.tail, self.painted = id, None, {}, set(), set(), b"", False
        self.keys, self.sent, self.pasting, self.before = b"", b"", False, b""
        self.changed, self.wake = os.pipe()
        for each in (self.changed, self.wake):
            os.set_blocking(each, False)

    def size(self):
        """Rows and columns of this terminal; nothing if it does not know them itself."""
        rows, cols = struct.unpack("HHHH", fcntl.ioctl(0, termios.TIOCGWINSZ, bytes(8)))[:2]
        return {"rows": max(2, min(300, rows)), "cols": max(2, min(700, cols))} if rows and cols else {}  # as the session's program takes it

    def attach(self, lines):
        """True if it is open, and painted."""
        self.line = socket.socket(socket.AF_UNIX)
        self.line.settimeout(system.LOOK)
        said, folder = b"", os.open(system.FOLDER, os.O_RDONLY)
        try:
            self.line.connect("/proc/self/fd/%d/%s" % (folder, self.id))
            self.line.sendall(json.dumps(dict(self.size(), do="attach", lines=lines, pasting=self.goes_on())).encode() + b"\n")
            while b"\n" not in said:
                more = self.line.recv(1 << 16)
                if not more:
                    return False
                said += more
        except OSError:
            return False
        finally:
            os.close(folder)
        self.line.settimeout(None)
        said, _, rest = said.partition(b"\n")
        try:
            told = json.loads(said.decode("utf-8"))
        except ValueError:
            told = None
        if not isinstance(told, dict) or "shown" not in told:  # it is just ending
            return False
        self.told, self.painted = told, True
        self.out(told["shown"].encode("utf-8") + rest)
        return True

    def facts(self):
        """What the session says of itself now; None where there is none any more, NoAnswer where it says nothing."""
        now = system.ask_all([self.id], system.LOOK, do="get")[self.id]
        if isinstance(now, NoAnswer) and now.args[0] == "output":  # its line has ended without a word: its program was just ending as it was asked, or going on as a newer one
            time.sleep(0.1)
            now = system.ask_all([self.id], system.LOOK, do="get")[self.id]
        return now

    def goes_on(self):
        """This window can be back, in the midst of a paste of which the first part is there: whether that is so. What the program there has not typed of that
        goes once more."""
        next_ = next((each for each in PASTE.finditer(self.sent + self.keys) if each.end() > len(self.sent)), None)
        within = next_.group(1) == b"1" if next_ else self.pasting  # by the mark that comes next, or by how all of it ends
        half = (HALF_WITHIN if within else HALF).search(self.sent)
        if half:
            self.sent, self.keys = self.sent[:half.start()], half.group() + self.keys
            within = within and not PASTE.match(half.group())  # that is how one begins
        return within

    def out(self, data):
        """Writes to this terminal, and keeps what modes that switches on and off there, and what else it tells it."""
        self.tail += data
        for numbers, how in MODE.findall(self.tail):
            for each in map(int, filter(None, numbers.split(b";"))):
                (self.modes.add if how == b"h" else self.modes.discard)(each)
        self.stays.update(words or form for words, form in STAYS.findall(self.tail))
        self.tail = self.tail[-99:]  # what is there may not be whole
        while data:
            data = data[os.write(1, data):]

    def as_before(self):
        """What the programs there have asked of this terminal is taken back. Its two screens each have a keyboard of their own."""
        self.painted = False
        keyboard, off = "\x1b[<16u", "".join("\x1b[?%dl" % each for each in sorted(self.modes - {7, 25}))
        self.out(("\x1b[?2026l" + keyboard + off + keyboard + "\x1b[>4;0m\x1b[!p\x1b[4l\x1b[0m\x1b(B\x1b)B\x0f\x1b>\x1b[?7h\x1b[?25h").encode())

    def as_told(self):
        """So is what they have told it, once this window does not come back, and just what they have: a colour can be set by the person's own start files."""
        back = ["\x1b%s\x1b\\" % BACK[each] for each in sorted(self.stays & set(BACK))] + ["\x1b[0 q"] * (b" q" in self.stays)
        if b"7" in self.stays:
            try:
                path = "".join(chr(each) if re.match(r"[\w/.~-]", chr(each), re.A) else "%%%02X" % each for each in os.getcwdb())
                back.append("\x1b]7;file://%s%s\x1b\\" % (socket.gethostname(), path))
            except OSError:  # it has been deleted
                pass
        return "".join(back).encode()

    def show(self):
        """Shows it until it is left (left), or this window has come to its end: ended; taken, another one of another size has it; silent, its program does
        not answer."""
        before = termios.tcgetattr(0)
        kept = {each: signal.signal(each, how) for each, how in ((signal.SIGWINCH, lambda *_: None), (signal.SIGTERM, lambda *_: sys.exit(143)))}
        waker, lines = signal.set_wakeup_fd(self.wake), 1000  # the lines from over the top, once: this terminal's own wheel finds them then
        os.write(1, b"\x1b[22;2t")  # it keeps its title
        tty.setraw(0)
        try:
            while self.attach(lines):
                how = self.pass_on()
                self.line.close()
                self.as_before()
                if how:
                    return how
                now = self.facts()
                if not isinstance(now, dict):
                    return "silent" if now else "ended"
                if "no" in now:
                    return "ended"
                if now["windows"] and self.size() and self.size() != {"rows": now["rows"], "cols": now["cols"]}:
                    return "taken"
                self.out(b"\x1b]8;;\x1b\\\x1b[H\x1b[2J")  # it was too slow, or the session goes on as a newer program
                lines = 0
                time.sleep(0.02)
            return "silent" if isinstance(self.facts(), NoAnswer) else "ended"
        finally:
            self.line.close()
            if self.painted:  # somebody has ended the command
                self.as_before()
            os.write(1, self.as_told() + b"\x1b[r\x1b[999;1H\r\n\x1b[23;2t")
            termios.tcsetattr(0, termios.TCSADRAIN, before)
            signal.set_wakeup_fd(waker)
            for each, how in kept.items():
                signal.signal(each, how)

    def typed(self, keys):
        """Takes what was typed here. True if the key that leaves is among it, which comes in pieces like all that is typed. Within a paste it is a letter as any
        other, unless it comes all by itself: then somebody has pressed it, and a paste whose end never came must not keep her in here."""
        all, old = self.before + keys, len(self.before)
        self.before = all[-24:]
        for each in BY_HAND.finditer(all):
            if each.end() <= old:
                continue
            if each.group(1):
                self.pasting = each.group(1) == b"0"
            elif not self.pasting or each.group() == keys:
                self.keys += keys[:max(0, each.start() - old)]
                return True
        self.keys += keys
        return not keys  # there is no terminal any more

    def pass_on(self):
        """Passes on what is typed here and what is written there, until somebody leaves (left), or the other end does (None). Where a program takes no
        keys they wait here, and one can leave all the same; and where the session goes on as a newer program they wait until this window is back."""
        quiet = None
        while True:
            poll = select.poll()
            for each in (0, self.line, self.changed):
                poll.register(each, select.POLLIN | (select.POLLOUT if self.keys and each is self.line else 0))
            come = dict(poll.poll(None if quiet is None else max(0, quiet - time.monotonic()) * 1000))
            if self.changed in come:
                os.read(self.changed, 99)
                if self.size():
                    system.ask_all([self.id], system.LOOK, do="size", window=self.told["window"], **self.size())
            try:
                away = 0 in come and self.typed(os.read(0, 4096))
                try:
                    n = self.line.send(self.keys, socket.MSG_DONTWAIT) if self.keys else 0
                    self.sent, self.keys = (self.sent + self.keys[:n])[-12:], self.keys[n:]
                except BlockingIOError:
                    pass
                if away:
                    return "left"
                if come.get(self.line.fileno(), 0) & ~select.POLLOUT:
                    data = self.line.recv(1 << 16)
                    if not data:
                        return None
                    self.out(data)
                    quiet = time.monotonic() + 1
            except OSError:
                return None
            if quiet and time.monotonic() >= quiet:  # what went on there has come to rest, maybe an answer
                quiet = None
                remember(tried(system.get, self.id)[0])

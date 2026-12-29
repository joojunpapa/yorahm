"""Terminals for the session systems that stand in for real ones (fakehc.py, small.py): programs, each with a screen that keeps what it
writes. Of the looks of a letter those are kept that a suggestion has: faint, inverse, and a colour of 256 or more."""
import codecs
import fcntl
import os
import pty
import re
import signal
import struct
import termios
import threading
import unicodedata

FAINT, INVERSE = 1, 2
PLAIN = (0, "")  # a look: those two, and the numbers of the colour
ALTERNATE = (47, 1047, 1049)  # modes in which a program has a second screen to itself
TOKEN = re.compile("([^\x00-\x1f\x7f]+)"                         # 1 letters
                   "|\x1b\\[([?<=>]?)([0-9;:]*)([ -/]*)([@-~])"  # 2-5 a command: its mark, its numbers, more of it, its letter
                   "|\x1b\\]([^\x07\x1b]*)(?:\x07|\x1b\\\\)"     # 6 words for the terminal
                   "|\x1b([PX^_])[^\x1b]*\x1b\\\\"               # 7 more of those, that nobody here reads
                   "|\x1b[()*+#%].|\x1b([0-9A-Za-z=>|}~])"       # 8 a command of one letter
                   "|([\x00-\x1a\x1c-\x1f\x7f])", re.S)          # 9 a control character


def width(letter):
    if unicodedata.combining(letter) or unicodedata.category(letter) in ("Cf", "Me"):
        return 0
    return 2 if unicodedata.east_asian_width(letter) in "WF" else 1


class Row(list):
    """Cells of (letter, look). Behind a wide letter comes a cell with none. [on]: the terminal broke the line here."""
    def __init__(self, cols):
        list.__init__(self, [(" ", PLAIN)] * cols)
        self.on = False

    def text(self):
        return "".join(letter for letter, _ in self)


class Screen:
    def __init__(self, rows, cols):
        self.rows, self.cols, self.title, self.unread = rows, cols, "", ""
        self.modes, self.keyboard = {7, 25}, 0  # what is on, and the flags of the newer way to write keys
        self.gone = []  # lines that have gone off over the main screen
        self.reports, self.answers = [], []  # what the program has told of its state, and what it is to hear of its questions
        self.lines = self.main = [Row(cols) for _ in range(rows)]
        self.x, self.y, self.pen = 0, 0, PLAIN
        self.late = False  # the last cell of a row is written, and the next letter goes on in the next one
        self.top, self.bottom, self.saved = 0, rows - 1, (0, 0, PLAIN)

    def feed(self, text):
        text, at = self.unread + text, 0
        for m in iter(lambda: TOKEN.match(text, at), None):
            at = m.end()
            if m.group(1):
                self.write(m.group(1))
            elif m.group(5):
                self.command(m.group(2), m.group(3), m.group(4), m.group(5))
            elif m.group(6) is not None:
                self.words(m.group(6))
            elif m.group(8):
                self.letter(m.group(8))
            elif m.group(9):
                self.control(m.group(9))
        self.unread = text[at:] if len(text) - at < 1 << 16 else ""

    def write(self, text):
        for letter in text:
            size = width(letter)
            if not size:
                at = max(0, self.x - (not self.late))
                self.lines[self.y][at] = (self.lines[self.y][at][0] + letter, self.pen)
                continue
            if self.late or self.x + size > self.cols:
                self.lines[self.y].on = True
                self.x, self.late = 0, False
                self.down()
            row = self.lines[self.y]
            row[self.x:self.x + size] = [(letter, self.pen), ("", self.pen)][:size]
            self.x, self.late = min(self.x + size, self.cols - 1), self.x + size >= self.cols

    def down(self):
        if self.y == self.bottom:
            self.scroll(1, self.top)
        else:
            self.y = min(self.rows - 1, self.y + 1)

    def scroll(self, count, top):
        """Lines go off over [top], and empty ones come in at the bottom; the other way round if [count] is below 0."""
        for _ in range(abs(count)):
            if count > 0:
                row = self.lines.pop(top)
                if top == 0 and self.lines is self.main:
                    self.gone = self.gone[-999:] + [row]
                self.lines.insert(self.bottom, Row(self.cols))
            else:
                self.lines.pop(self.bottom)
                self.lines.insert(top, Row(self.cols))

    def erase(self, y, start, end):
        row = self.lines[y]
        row[start:end] = [(" ", PLAIN)] * (min(end, self.cols) - start)
        row.on = row.on and end < self.cols

    def control(self, c):
        if c == "\r":
            self.x, self.late = 0, False
        elif c in "\n\x0b\x0c":
            self.late = False
            self.down()
        elif c == "\b":
            self.x, self.late = max(0, self.x - 1), False
        elif c == "\t":
            self.x = min(self.cols - 1, (self.x // 8 + 1) * 8)

    def letter(self, c):
        if c == "7":
            self.saved = self.x, self.y, self.pen
        elif c == "8":
            self.x, self.y, self.pen = self.saved
        elif c in "DE":
            self.down()
            self.x = self.x if c == "D" else 0
        elif c == "M" and self.y == self.top:
            self.scroll(-1, self.top)
        elif c == "M":
            self.y = max(0, self.y - 1)

    def words(self, text):
        kind, _, rest = text.partition(";")
        if kind in ("0", "2"):
            self.title = rest
        elif kind == "7501" and rest.startswith("?"):
            self.answers.append("\x1b]7501;?:states=idle,working,done,blocked,error:kinds=permission,question,auth\x1b\\")
        elif kind == "7501":
            self.reports.append(dict(part.partition("=")[::2] for part in rest.split(":")))

    def mode(self, number, on):
        if number in ALTERNATE and on != (self.lines is not self.main):
            if on:
                self.saved, self.lines = (self.x, self.y, self.pen), [Row(self.cols) for _ in range(self.rows)]
            else:
                self.lines, (self.x, self.y, self.pen) = self.main, self.saved
        (self.modes.add if on else self.modes.discard)(number)

    def command(self, mark, numbers, more, c):
        given = [int(n.partition(":")[0] or 0) for n in numbers.split(";")]
        first, count, second = given[0], given[0] or 1, given[1] if len(given) > 1 else 0
        if c == "u" and mark in ("=", ">", "<"):
            self.keyboard = 0 if mark == "<" else first
        elif c == "c" and mark in ("", ">"):
            self.answers.append("\x1b[>1;10;0c" if mark else "\x1b[?62;22c")
        elif mark == "?" and c in "hl" and not more:
            for number in given:
                self.mode(number, c == "h")
        elif c == "p" and more == "!":
            self.pen, self.top, self.bottom = PLAIN, 0, self.rows - 1
        elif mark or more:
            return
        elif c == "m":
            self.look(numbers)
        elif c == "n":
            self.answers.append("\x1b[%d;%dR" % (self.y + 1, self.x + 1) if first == 6 else "\x1b[0n")
        elif c == "J":
            for y in range(self.y + 1, self.rows) if first == 0 else range(self.y) if first == 1 else range(self.rows):
                self.erase(y, 0, self.cols)
            if first < 2:
                self.erase(self.y, *((self.x, self.cols) if first == 0 else (0, self.x + 1)))
        elif c == "K":
            self.erase(self.y, *((self.x, self.cols) if first == 0 else (0, self.x + 1) if first == 1 else (0, self.cols)))
        elif c == "X":
            self.erase(self.y, self.x, self.x + count)
        elif c in "P@":
            row = self.lines[self.y]
            if c == "P":
                row[self.x:self.x + count] = []
                row += [(" ", PLAIN)] * (self.cols - len(row))
            else:
                row[self.x:self.x] = [(" ", PLAIN)] * count
                del row[self.cols:]
        elif c in "LM":
            self.scroll(count if c == "M" else -count, self.y)
        elif c in "ST":
            self.scroll(count if c == "S" else -count, self.top)
        elif c == "r":
            self.top, self.bottom, self.x, self.y = count - 1, min(self.rows, second or self.rows) - 1, 0, 0
        else:
            self.go(c, count, second or 1)

    def go(self, c, count, second):
        x, y = self.x, self.y
        if c in "Hf":
            x, y = second - 1, count - 1
        elif c in "ABCDEF":
            x += {"C": count, "D": -count}.get(c, 0)
            y += {"A": -count, "F": -count, "B": count, "E": count}.get(c, 0)
            x = 0 if c in "EF" else x
        elif c in "G`":
            x = count - 1
        elif c == "d":
            y = count - 1
        else:
            return
        self.x, self.y, self.late = max(0, min(self.cols - 1, x)), max(0, min(self.rows - 1, y)), False

    def look(self, numbers):
        given, (look, colour) = iter(numbers.split(";")), self.pen
        for n in given:
            if n in ("38", "48", "58"):  # a colour takes the next ones, and a 2 can be among them
                kind = next(given, "")
                of = ";".join([n, kind] + [next(given, "") for _ in range(3 if kind == "2" else 1)])
                colour = of if n == "38" else colour
            elif n in ("", "0"):
                look, colour = PLAIN
            elif n in ("2", "7"):
                look |= FAINT if n == "2" else INVERSE
            elif n in ("22", "27"):
                look &= ~(FAINT if n == "22" else INVERSE)
            elif n == "39":
                colour = ""
        self.pen = look, colour

    def text(self, lines=0):
        """What stands there and so many lines over it. A line that the terminal broke is one."""
        out, begun = [], ""
        for row in (self.gone[-lines:] if lines and self.lines is self.main else []) + self.lines:
            begun += row.text()
            if not row.on:
                out.append(begun.rstrip())
                begun = ""
        return "\n".join(out + [begun.rstrip()]).rstrip("\n")


class Terminal:
    """A program and its screen. What it writes goes to [heard] too, once it is on the screen; that ends with None."""

    def __init__(self, argv, folder, env, rows, cols, heard):
        self.screen, self.heard, self.lock = Screen(rows, cols), heard, threading.RLock()
        begun, begins = os.pipe()  # says nothing if the program began, and why not if it did not
        self.pid, self.fd = pty.fork()
        if self.pid:
            os.set_inheritable(self.fd, False)  # or the programs in the next terminal had it open too
        else:
            try:
                os.close(begun)
                fcntl.ioctl(0, termios.TIOCSWINSZ, struct.pack("HHHH", rows, cols, 0, 0))
                signal.signal(signal.SIGPIPE, signal.SIG_DFL)
                os.chdir(folder)
                os.execvpe(argv[0], argv, env)
            except OSError as trouble:
                os.write(begins, str(trouble.errno).encode())
            finally:
                os._exit(127)
        os.close(begins)
        self.failed = int(os.read(begun, 9) or 0)
        os.close(begun)

    def listen(self):
        decode = codecs.getincrementaldecoder("utf-8")("replace").decode
        while True:
            try:
                data = os.read(self.fd, 1 << 16)
            except OSError:  # nobody has it open any more
                data = b""
            if not data:
                return self.heard(None)
            with self.lock:
                self.screen.feed(decode(data))
                answers, self.screen.answers = "".join(self.screen.answers), []
                self.heard(data)
            self.type(answers.encode())

    def type(self, data):
        while data:
            try:
                data = data[os.write(self.fd, data):]
            except OSError:
                return

    def fit(self, rows, cols):
        """What stood there is gone: a program that has the whole terminal draws it anew."""
        with self.lock:
            before, self.screen = self.screen, Screen(rows, cols)
            self.screen.modes, self.screen.keyboard, self.screen.title = before.modes, before.keyboard, before.title
            fcntl.ioctl(self.fd, termios.TIOCSWINSZ, struct.pack("HHHH", rows, cols, 0, 0))

    def kill(self, number):
        """A signal for the shell and for what is in front."""
        for group in {self.pid, self.leader()}:
            try:
                os.killpg(group, number) if group > 1 else None
            except OSError:  # it has ended
                pass

    def leader(self):
        """The group of processes that has the terminal."""
        try:
            return os.tcgetpgrp(self.fd)
        except OSError:
            return -1

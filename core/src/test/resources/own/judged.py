"""Whether the screen of the program that holds a session shows what the real hc and tmux show, row for row: of TABLE and SIZES (screens.py), of the
recordings, at each of their screens and at places between, and of random output, also with sizes that change.

    judged.py <the program> [seconds for what is random]

It takes bubblewrap, and hc or tmux or both, which run in a sandbox: a home of their own, no network, nothing of the sessions that this machine has.
For each thing that is looked at a line of JSON comes. What each of the two does in a way of its own is said where it is compared."""
import fcntl
import json
import os
import pty
import pwd
import random
import re
import shutil
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import termios
import threading
import time

from screens import C, SIZES, TABLE, Cases, load, recordings

HERE = os.path.dirname(os.path.realpath(__file__))
# Runs in the terminal of a judge: writes what it is given there, and gives back what the terminal says to it. The last question tells when all is drawn.
FEEDER = r"""
import os, select, socket, sys, tty
tty.setraw(0)
line = socket.socket(socket.AF_UNIX)
line.connect(sys.argv[1])
asked = line.makefile("rwb", buffering=0)
for size in asked:
    data, said = b"", b""
    while len(data) < int(size):
        data += asked.read(int(size) - len(data))
    data += b"\x18\x1b[6n\x1b]7501;the end\x07\x1b[5n"
    while data:
        data = data[os.write(1, data[:4096]):]
        while select.select([0], [], [], 0)[0]:
            said += os.read(0, 65536)
    while not said.endswith(b"\x1b[0n") and select.select([0], [], [], 5)[0]:
        said += os.read(0, 65536)
    asked.write(b"%d\n" % len(said) + said)
"""


class Judge:
    """A terminal of another program. [rows] and [cols] are its size now, [nearly] how often it had the same letters but parted its lines elsewhere."""
    nearly = 0

    def __init__(self, rows, cols):
        self.rows, self.cols, self.feeder = rows, cols, "/tmp/%s.py" % self.name
        with open(self.feeder, "w") as f:
            f.write(FEEDER)
        door = socket.socket(socket.AF_UNIX)
        door.bind("/tmp/%s.door" % self.name)
        door.listen(1)
        door.settimeout(20)
        self.begin([sys.executable, "-SE", self.feeder, "/tmp/%s.door" % self.name])
        self.line = door.accept()[0].makefile("rwb", buffering=0)

    def feed(self, text):
        """Writes it, and says where the cursor is then, by row and column, from 1 on."""
        data = text.encode("utf-8")
        self.line.write(b"%d\n" % len(data) + data)
        size, said = int(self.line.readline()), b""
        while len(said) < size:
            said += self.line.read(size - len(said))
        at = re.findall(rb"\x1b\[(\d+);(\d+)R", said)
        return at and (int(at[-1][0]), min(self.cols, int(at[-1][1])))  # tmux counts one more once the last cell is taken

    def anew(self):
        self.feed(C + "?1049l" + C + "!p\x1bc" + C + "3J")


class Hc(Judge):
    """It tells lines, not rows, and of what has gone off as many as the terminal has rows then."""
    name = "hc"

    def ask(self, *args):
        said = subprocess.run(["/opt/hc"] + list(args) + ["--json"], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        return json.loads((said.stdout or said.stderr).decode("utf-8", "replace"))

    def begin(self, argv):
        self.id = json.loads(subprocess.run(["/opt/hc", "run", "--json", "--bg", "--"] + argv, stdout=subprocess.PIPE).stdout.decode())["address"]
        self.window, self.end = pty.fork()  # a person's window gives it its size
        if not self.window:
            os.execv("/opt/hc", ["hc", "attach", self.id])
        threading.Thread(target=self.drain, daemon=True).start()
        self.size(self.rows, self.cols)

    def drain(self):
        while os.read(self.end, 65536):
            pass

    def size(self, rows, cols):
        self.rows, self.cols = rows, cols
        fcntl.ioctl(self.end, termios.TIOCSWINSZ, struct.pack("HHHH", rows, cols, 0, 0))
        os.kill(self.window, signal.SIGWINCH)
        end = time.monotonic() + 10
        while (lambda told: (told.get("rows"), told.get("cols")))(self.ask("get", self.id)) != (rows, cols):
            assert time.monotonic() < end, "hc does not take that size"
            time.sleep(0.01)

    def differs(self, case, screen):
        theirs = [line.rstrip() for line in self.ask("read", self.id)["text"].rstrip().split("\n")]
        ours = [line.rstrip() for line in case.lines(screen, 1000)] or [""]
        told, rows = screen.tell(), screen.tell()["text"].split("\n")
        # The same letters at least, and all that the screen has: hc sees otherwise whether a line goes on in a row that was cleared since, or before a
        # program has drawn its screen anew at another size. And an empty row that goes on in the next it tells in a way of its own.
        letters, all, own = [re.sub(r"\s", "", "".join(each)) for each in (theirs, ours, rows)]
        if theirs != ours[-len(theirs):] and (all.endswith(letters) and len(letters) >= len(own) or any(not rows[i].strip() for i in told["joined"])):
            self.nearly += 1
            return None
        ours = ours[-len(theirs):]
        return theirs != ours and next(((a, b) for a, b in zip(ours, theirs) if a != b), (ours, theirs))


class Tmux(Judge):
    """It tells rows, with tabs in them. It has other widths for colours of skin and what follows them, and breaks lines with wide letters elsewhere at
    another size. Where a wide letter has no room in the last cell it leaves what stood there, and one that is cut in two at the edge stays whole. A place
    that a program keeps is never behind the last cell there, and a mark goes to the letter before that where no line is broken."""
    name = "tmux"
    OTHERWISE = ("half of a wide letter", "a mark for the letter in the last cell", "tabs where a program", "one of them is taken out", "a place is kept behind", "the row was full, and", "the row is full, and the cursor goes up",
                 "so many rows down", "rows come in only among", "a row comes in, and the cursor", "five numbers there", "the same with a number")

    def ask(self, *args):
        return subprocess.run(["tmux", "-u", "-L", "judge", "-f", "/dev/null"] + list(args), stdout=subprocess.PIPE, stderr=subprocess.PIPE).stdout.decode("utf-8", "replace")

    def begin(self, argv):
        self.ask("new-session", "-d", "-s", "judge", "-x", str(self.cols), "-y", str(self.rows), " ".join(argv))
        for option in ("status off", "window-size manual", "history-limit 3000"):
            self.ask("set", "-g", *option.split())
        self.size(self.rows, self.cols)

    def size(self, rows, cols):
        self.rows, self.cols = rows, cols
        self.ask("resize-window", "-t", "judge", "-x", str(cols), "-y", str(rows))

    def differs(self, case, screen):
        def plain(row):  # tabs as blanks
            out, at = "", 0
            for letter in row:
                blanks = 8 - at % 8 if letter == "\t" else 0
                out, at = out + (" " * blanks or letter), at + (blanks or case.p.width(letter))
            return out.rstrip()
        theirs = "\n".join(plain(row) for row in self.ask("capture-pane", "-p", "-t", "judge").split("\n")).rstrip("\n").split("\n")
        ours = "\n".join(row.rstrip() for row in screen.tell()["text"].split("\n")).rstrip("\n").split("\n")
        # Up to a wide letter, or what one had no room for, and a blank before it.
        return len(theirs) != len(ours) and (ours, theirs) or next(((a, b) for a, b in zip(ours, theirs) if a != b and not (b.startswith(a) and sum(map(case.p.width, b[len(a):])) < 4)), False)


OTHER_WIDTHS = re.compile("[\U0001f3fb-\U0001f3ff\ufe0f\u200d\U0001f1e6-\U0001f1ff]")
KINDS = {  # of random output: what usual programs write
    "letters": ["a", "bc", "word ", "x" * 7, "0123456789" * 3, "  ", "end.", "한", "글자", "한글 줄 ", "中文", "가" * 12, "ａ", "e\u0301", "o\u0308u", "\u1112\u1161\u11ab", "─" * 9], "pictures": ["👍", "👍🏽", "👨‍👩‍👧", "⚠️ ", "🟢", "ℹ️ "],
    "lines": ["\r\n", "\r\n", "\n", "\r", "\b", "\t"], "places": [C + "%s;%sH", C + "%sG"], "moves": [C + "%sd", C + "%sA", C + "%sB", C + "%sC", C + "%sD", C + "%sE", C + "%sF"], "clears": [C + "J", C + "1J", C + "2J", C + "K", C + "1K", C + "2K", C + "%sX"],
    "shifts": [C + "%s@", C + "%sP", C + "%sL", C + "%sM", C + "%sS", C + "%sT", "\x1bM", "\x1bD", "\x1bE"], "margins": [C + "2;5r", C + "r", C + "1;4r"], "modes": [C + "4h", C + "4l", "\x1b7", "\x1b8", C + "?1049h", C + "?1049l"], "looks": [C + "1;31m", C + "48;5;4m", C + "m"]}


class Judged(Cases):
    def __init__(self, program, seconds):
        Cases.__init__(self, program)
        self.seconds, self.judges = seconds, [kind(24, 80) for kind, there in ((Hc, os.path.exists("/opt/hc")), (Tmux, shutil.which("tmux"))) if there]
        self.of_sizes = [each for each in self.judges if each.name == "hc"]  # tmux breaks lines with wide letters elsewhere at another size

    def compare(self, screen, judge, at, exactly=True):
        """What differs. The cursor may differ after another size: how many lines come back then is a matter of taste."""
        differs = judge.differs(self, screen)
        place = screen.y + 1, screen.x + 1
        return differs or exactly and at and at != place and (at, place) or None

    def judged(self, judge, case, what, good, there):
        """[say], with how often the lines were parted elsewhere."""
        self.say(case, "%s shows the same of %s" % (judge.name, what) + (", in %d of them with its lines parted elsewhere" % judge.nearly if judge.nearly else ""), good, there)
        judge.nearly = 0

    def case_table(self):
        for judge in self.judges:
            wrong = {}
            for what, rows, cols, text, stands, _ in TABLE:
                screen = self.screen(rows, cols, text)
                judge.anew(), judge.size(rows, cols), judge.anew()
                differs = self.compare(screen, judge, judge.feed(text))
                if differs and not (judge.name == "tmux" and (OTHER_WIDTHS.search(text) or re.search("\x1b[()]0", text) or what.startswith(judge.OTHERWISE))):
                    wrong[what] = differs
            self.judged(judge, "table", "each of %d" % len(TABLE), not wrong, wrong)

    def case_sizes(self):
        for judge in self.of_sizes:
            wrong = {}
            # hc puts the cursor back into its old place on a screen that has another size by now, in the midst of other letters.
            for what, rows, cols, text, size, then, _, _ in [each for each in SIZES if "where it was" not in each[0]]:
                screen = self.screen(rows, cols, text)
                judge.anew(), judge.size(rows, cols), judge.anew(), judge.feed(text)
                screen.resize(*size), judge.size(*size)
                screen.feed(then)
                differs = self.compare(screen, judge, judge.feed(then))
                wrong.update({what: differs} if differs else {})
            self.judged(judge, "sizes", "each size", not wrong, wrong)

    def case_recorded(self):
        for judge in self.judges:
            for name, lines in recordings():
                chance, screens, same, rows, wrong = random.Random(4), 0, 0, 0, []
                judge.anew(), judge.size(lines[0]["rows"], lines[0]["cols"]), judge.anew()
                screen, sized = self.screen(lines[0]["rows"], lines[0]["cols"]), False
                for line in lines[1:]:
                    text = line.get("out", "")
                    starts = [match.start() for match in re.finditer("\x1b\\[", text)]
                    for start, end in self.parts(text, starts, chance):
                        screen.feed(text[start:end])
                        at = judge.feed(text[start:end])
                        differs = self.compare(screen, judge, at, exactly=not sized)
                        screens, same = screens + 1, same + (not differs)
                        rows += screen.rows
                        if differs and not (judge.name == "tmux" and (sized or OTHER_WIDTHS.search("".join(map(str, differs))) or OTHER_WIDTHS.search(screen.tell()["text"]))):
                            wrong.append((line.get("screen"), differs))
                    if "size" in line:
                        screen.resize(*line["size"]), judge.size(*line["size"])
                        sized = True
                    if "screen" in line:
                        sized = False
                self.judged(judge, "recorded", "%s: %d of %d screens, %d rows" % (name, same, screens, rows), not wrong and screens > 20, wrong[:3])

    @staticmethod
    def parts(text, starts, chance):
        """The text in up to four pieces, parted where a command begins."""
        at = [0] + sorted(chance.sample(starts, min(3, len(starts)))) + [len(text)]
        return [(a, b) for a, b in zip(at, at[1:]) if b > a]

    def case_random(self):
        for judge in self.judges:
            chance, runs, wrong, end = random.Random(9), 0, [], time.monotonic() + self.seconds
            while time.monotonic() < end and len(wrong) < 3:
                rows, cols = chance.randint(5, 10), chance.randint(12, 40)
                # Where a line is about to break tmux counts the cursor's place from one further on, and it comes back to other places.
                kinds = ["letters"] + (["places", "looks", "margins"] if judge.name == "tmux" else chance.sample(sorted(KINDS), chance.randint(2, 6)))
                text = "".join(self.one(kinds, rows, cols, chance) for _ in range(chance.randint(3, 40)))
                judge.anew(), judge.size(rows, cols), judge.anew()
                screen, runs = self.screen(rows, cols, text), runs + 1
                differs = self.compare(screen, judge, judge.feed(text))
                wrong += [(text, (rows, cols), differs)] if differs else []
            self.judged(judge, "random", "%d random outputs" % runs, not wrong and runs > self.seconds, wrong)

    def one(self, kinds, rows, cols, chance):
        piece = chance.choice(KINDS[chance.choice(kinds)])
        return piece % tuple(chance.choice(["", "2", "3", str(chance.randint(1, cols)), str(rows)]) for _ in range(piece.count("%s"))) if "%s" in piece else piece

    def case_random_sizes(self):
        """The lines of a shell while its window gets larger and smaller."""
        for judge in self.of_sizes:
            chance, sizes, wrong, end = random.Random(6), 0, [], time.monotonic() + self.seconds
            while time.monotonic() < end and len(wrong) < 3:
                rows, cols, story = chance.randint(5, 40), chance.randint(12, 120), []
                judge.anew(), judge.size(rows, cols), judge.anew()
                screen = self.screen(rows, cols)
                for _ in range(chance.randint(2, 5)):
                    text = "".join("".join(chance.choice(KINDS["letters"]) for _ in range(chance.randint(1, 9))) + "\r\n" * (chance.random() < 0.8) for _ in range(chance.randint(1, 30)))
                    size = chance.randint(5, 40), chance.randint(12, 120)
                    screen.feed(text), judge.feed(text)
                    screen.resize(*size), judge.size(*size)
                    judge.feed("")
                    story, sizes = story + [text, size], sizes + 1
                    differs = self.compare(screen, judge, None, exactly=False)
                    if differs:
                        wrong.append((story, differs))
                        break
            self.judged(judge, "random sizes", "%d other sizes" % sizes, not wrong and sizes > self.seconds, wrong)


def sandbox(program, *more):
    """This once more, with nothing of the machine but its programs."""
    home = pwd.getpwuid(os.getuid()).pw_dir  # HOME is a test's own folder
    hc, run = os.path.realpath(os.path.join(home, ".local/bin/hc")), tempfile.mkdtemp(prefix="judged-")
    with open(os.path.join(run, "passwd"), "w") as f:
        f.write("user:x:%d:%d:user:/home/user:/bin/bash\n" % (os.getuid(), os.getgid()))
    system = [each for name in ("/usr", "/bin", "/lib", "/lib64", "/sbin", "/etc/ld.so.cache", "/etc/alternatives") if os.path.exists(name)
              for each in (["--symlink", os.readlink(name), name] if os.path.islink(name) else ["--ro-bind", name, name])]
    try:
        return subprocess.call(["bwrap", "--unshare-all", "--die-with-parent", "--clearenv", "--setenv", "HOME", "/home/user", "--setenv", "PATH", "/usr/bin:/bin", "--setenv", "LANG", "C.UTF-8", "--setenv", "XDG_RUNTIME_DIR", "/run/user",
                                "--setenv", "TERM", "xterm-256color", "--proc", "/proc", "--dev", "/dev", "--tmpfs", "/tmp", "--tmpfs", "/run", "--dir", "/run/user", "--dir", "/home/user"] + system
                               + ["--ro-bind", os.path.join(run, "passwd"), "/etc/passwd", "--ro-bind", HERE, "/opt/own", "--ro-bind", os.path.realpath(program), "/opt/program.py"] + (["--ro-bind", hc, "/opt/hc"] if os.path.exists(hc) else [])
                               + ["--chdir", "/home/user", os.path.realpath(sys.executable), "-SEB", "/opt/own/judged.py", "/opt/program.py"] + list(more), env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    finally:
        shutil.rmtree(run, ignore_errors=True)


def main(program, seconds="20"):
    if not os.path.exists("/opt/program.py"):
        sys.exit(sandbox(program, seconds))
    os.chmod("/run/user", 0o700)
    cases = Judged(load(program), float(seconds))
    for name in ("table", "sizes", "recorded", "random", "random_sizes"):
        getattr(cases, "case_" + name)()
    if os.path.exists("/opt/hc"):
        subprocess.call(["/opt/hc", "server", "stop"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    print(json.dumps({"cases": []}))


if __name__ == "__main__":
    main(*sys.argv[1:])

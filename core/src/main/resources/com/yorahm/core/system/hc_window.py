# hc's window on a session, for what types words, behind the other three. hc paints a terminal with the looks of its letters for every
# program that shows one, and takes what is typed there (terminal.attach of its API, on a connection in frames: the README of its schema
# folder has it all). Its command line has neither of the two things that are needed here: a reading that parts what is only suggested from
# words, and a paste without an Enter behind it.
#
# What is typed goes in the way a terminal's own answers do, and so for hc it is nobody's typing. In a window as a person has it (hc attach)
# it is, and for 3 s after a paste hc held back all that waits for a quiet terminal, the key that stops the agent too (measured).
import select
import struct


class Hc(Hc):
    ROWS = re.compile("(?:[^\x1b]+|\x1b\\[[0-9;:]*m)*")  # what the rows of a paint consist of: letters, and how the next ones look
    PIECE = re.compile("([^\x1b]+)|\x1b\\[([0-9;:]*)m")
    COLOUR = re.compile("[345]8(?:;5;[0-9]+|;2;[0-9]+;[0-9]+;[0-9]+|:[0-9:]*)")  # in it stand numbers that are no looks

    class Window:
        DATA, CREDIT, CLOSE, ANSWER = 0, 1, 2, 6  # kinds of frames

        def __init__(self, hc, limit):
            self.until, self.came, self.channel = time.monotonic() + limit, b"", 0
            try:
                self.line = subprocess.Popen([hc.HC, "connect"], bufsize=0, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                             stderr=subprocess.DEVNULL)
            except OSError as trouble:
                raise NoAnswer("output", str(trouble))

        def __enter__(self):
            return self

        def __exit__(self, *_):
            self.line.kill()
            self.line.communicate()

        def write(self, data):
            while data:
                if not select.select([], [self.line.stdin], [], max(0, self.until - time.monotonic()))[1]:
                    raise NoAnswer("timeout")
                try:
                    data = data[os.write(self.line.stdin.fileno(), data[:4096]):]  # so much goes into a pipe at once if anything does
                except OSError:
                    raise NoAnswer("output", "its line has ended")

        def send(self, kind, payload=b""):
            self.write(struct.pack("<IBI", self.channel, kind, len(payload)) + payload)

        def take(self, size):
            while len(self.came) < size:
                if not select.select([self.line.stdout], [], [], max(0, self.until - time.monotonic()))[0]:
                    raise NoAnswer("timeout")
                more = os.read(self.line.stdout.fileno(), 1 << 16)
                if not more:
                    raise NoAnswer("output", "its line has ended")
                self.came += more
            taken, self.came = self.came[:size], self.came[size:]
            return taken

        def frame(self, *wanted):
            """(its kind, what is in it) of the next frame of a [wanted] kind for this window."""
            while True:
                channel, kind, size = struct.unpack("<IBI", self.take(9))
                payload = self.take(size)
                if channel == self.channel and kind in wanted:
                    return kind, payload

        def ask(self, id, **how):
            """hc's reply. Without a size, and as one that is back again, a window leaves the terminal the size that it has."""
            hello, attach = ({"jsonrpc": "2.0", "id": 1, "method": method, "params": params} for method, params in (
                ("hello", {"framed": True}), ("terminal.attach", dict({"terminal": id, "cols": 0, "rows": 0, "resumed": True}, **how))))
            self.write(json.dumps(hello).encode() + b"\n")
            self.send(self.DATA, json.dumps(attach).encode())
            while self.take(1) != b"\n":
                pass
            return self.frame(self.DATA)[1]

        def paint(self, opened):
            """All that hc paints as this window opens."""
            if not isinstance(opened, dict) or not isinstance(opened.get("channel"), int):
                raise NoAnswer("output", "no window")
            self.channel, self.typing, painted = opened["channel"], self.ANSWER if opened.get("automatic_input") else self.DATA, b""
            while b"\x1b[?9001" not in painted:  # what it ends with, whether that mode is on or not
                kind, data = self.frame(self.DATA, self.CLOSE)
                if kind == self.CLOSE:
                    raise NoAnswer("output", "it has ended")
                painted += data
                if b"\x1b[?9001" not in painted:
                    self.send(self.CREDIT, struct.pack("<I", len(data)))  # else hc waits once it has sent 256 KB
            return painted.partition(b"\x1b[?9001")[0].decode("utf-8", "replace")

    def read(self, id, lines=0):
        """Both out of one paint, so they are of the same moment. A line that the terminal itself has broken stands here row for row, and is
        whole in what hc reads. The agents break theirs themselves (Claude Code and Codex, seen from 46 to 200 columns)."""
        if lines:
            return super().read(id, lines)
        return self.read_with_style(id, self.LOOK)

    def plain_read(self, id, lines=0):
        return super().read(id, lines)

    def read_with_style(self, id, limit):
        with self.Window(self, limit) as window:
            reply, ok = self.told(window.ask(id, observe=True))
            painted = window.paint(reply.get("result")) if ok else ""
        if not ok:
            return super().read(id)  # one that has ended has a last screen, and no window
        text, solid, faint, inverse = [], [], False, False
        for row in self.ROWS.match(painted.rpartition("\x1b[H")[2]).group().split("\r\n"):
            pieces = []
            for letters, look in self.PIECE.findall(row):
                if letters:
                    pieces.append((letters, faint, inverse))
                    continue
                for each in self.COLOUR.sub("1", look).split(";"):  # hc 0.1.21 writes each by itself, behind the one that takes all others away
                    faint, inverse = each == "2" or faint and each not in ("", "0", "22"), each == "7" or inverse and each not in ("", "0", "27")
            text.append("".join(letters for letters, _, _ in pieces).rstrip())
            # A suggestion is grey, but for its first letter: on that stands the cursor.
            solid.append("".join(" " * len(letters) if grey or under and pieces[i + 1:] and pieces[i + 1][1] else letters
                                 for i, (letters, grey, under) in enumerate(pieces)).rstrip())
        return {"text": "\n".join(text), "solid": "\n".join(solid)}, True

    def paste(self, id, text, mark=None, still=None):
        text = typable(text)
        with self.Window(self, self.TYPE) as window:
            reply, ok = self.told(window.ask(id))
            if not ok:
                return reply, ok
            marked = window.paint(reply.get("result")).rpartition("\x1b[?2004")[2][:1] == "h"  # the program in front has asked for that
            if not marked and "\n" in text:
                return no("cannot", "the program in front takes no pastes: each line would be one of its own")
            if still and not still():
                return no("changed")
            window.send(window.typing, ("\x1b[200~%s\x1b[201~" % text if marked else text).encode("utf-8", "replace"))
            window.send(window.CLOSE)
            window.frame(window.CLOSE)  # by then hc has taken all that came before
        return {}, True

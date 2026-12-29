"""The screen of the program that holds a session: what it makes of what programs write.

    screens.py <the program> [case ...]

For each thing that is looked at a line of JSON comes: its case, what it is, whether it is so, and if not, what was there. That the real hc and
tmux show the same of TABLE, of the recordings and of random output is looked after by judged.py."""
import codecs
import glob
import importlib.util
import json
import os
import random
import re
import resource
import sys
import time
import traceback

HERE = os.path.dirname(os.path.realpath(__file__))
C = "\x1b["
# (what, rows, columns, what is written, the rows that have something then, the cursor: in which row, behind how many letters).
TABLE = [
    ("a line that is too long goes on in the next row", 3, 10, "0123456789abc", ["0123456789", "abc"], (1, 3)),
    ("the last cell is taken, and only the next letter breaks the line", 3, 10, "0123456789\r\nab", ["0123456789", "ab"], (1, 2)),
    ("a wide letter has no room in the last cell", 3, 5, "abcd한e", ["abcd", "한e"], (1, 2)),
    ("the left half of a wide letter is written over, and the right one", 2, 10, "한글끝" + C + "1Gx" + C + "4Gy", ["x  y끝"], (0, 4)),
    ("letters with marks", 2, 10, "e\u0301o\u0308x\u1112\u1161\u11aby", ["e\u0301o\u0308x\u1112\u1161\u11aby"], (0, 9)),
    ("a mark with no letter before it", 2, 10, "\u0301x", ["x"], (0, 1)),
    ("a picture of several letters takes two cells", 2, 30, "👨‍👩‍👧|🇰🇷|✔️|1️⃣|ℹ️|" + C + "17Gx", ["👨‍👩‍👧|🇰🇷|✔️|1️⃣|ℹ️| x"], (0, 21)),
    ("a letter that becomes a picture in the last cell goes into the next row", 3, 5, "abcd✔\ufe0fx", ["abcd", "✔\ufe0fx"], (1, 3)),
    ("two letters are joined only if both are pictures", 2, 10, "a\u200db👍\u200dc", ["a\u200db👍\u200dc"], (0, 6)),
    ("back, a tab, and a tab back", 2, 20, "abc\b\bx\ty" + C + "Zz", ["axc     z"], (0, 9)),
    ("the cursor in its place, and from there", 5, 10, C + "2;3Ha" + C + "Bb" + C + "2Ac" + C + "10D" + C + "2Cd" + C + "99;99He" + C + "2F1" + C + "Ef",
     ["  d c", "  a", "1  b", "f", "         e"], (3, 1)),
    ("the end of a row is cleared, its begin, and all of it", 4, 10,
     "0123456789\r\n0123456789\r\n0123456789" + C + "1;4H" + C + "K" + C + "2;4H" + C + "1K" + C + "3;4H" + C + "2K", ["012", "    456789"], (2, 3)),
    ("the screen is cleared from here on", 3, 4, "aaa\r\nbbb\r\nccc" + C + "2;2H" + C + "J", ["aaa", "b"], (1, 1)),
    ("up to here", 3, 4, "aaa\r\nbbb\r\nccc" + C + "2;2H" + C + "1J", ["", "  b", "ccc"], (1, 1)),
    ("all of it, and the cursor stays", 3, 4, "aaa\r\nbb" + C + "2Jx", ["", "  x"], (1, 3)),
    ("letters go out, and room comes in", 2, 12, "0123456789" + C + "3G" + C + "2P" + C + "6G" + C + "2@ab", ["01456ab789"], (0, 7)),
    ("half of a wide letter goes out", 2, 10, "가나다라" + C + "2G" + C + "2P", ["  다라"], (0, 1)),
    ("cells are emptied", 2, 10, "0123456789" + C + "3G" + C + "4X", ["01    6789"], (0, 2)),
    ("rows come in, and go out", 5, 4, "a\r\nb\r\nc\r\nd\r\ne" + C + "2H" + C + "L" + C + "4H" + C + "M", ["a", "", "b", "d"], (3, 0)),
    ("only some of the rows move", 5, 4, "a\r\nb\r\nc\r\nd\r\ne" + C + "2;4r" + C + "4H\nx" + C + "2H\x1bMy" + C + "r", ["a", "y", "c", "d", "e"], (0, 0)),
    ("all of them move up two, and down one", 4, 4, "a\r\nb\r\nc\r\nd" + C + "2S" + C + "T", ["", "c", "d"], (3, 1)),
    ("a row down, one up, and to the begin of the next", 3, 6, "a\x1bDb\x1bMc\x1bEd", ["a c", "db"], (1, 1)),
    ("the last letter again, without what belongs to it", 2, 14, "ab" + C + "3bc한" + C + "b👍🏽" + C + "b", ["abbbbc한한👍🏽👍"], (0, 11)),
    ("letters come in between the others", 2, 10, "abc" + C + "4h" + C + "2Gxy" + C + "4lz", ["axyzc"], (0, 4)),
    ("no line is broken if a program does not want it", 2, 5, C + "?7l0123456789" + C + "?7h", ["01239"], (0, 4)),
    ("a mark for the letter in the last cell, where no line is broken", 2, 5, C + "?7l0123456e\u0301" + C + "?7h", ["0123e\u0301"], (0, 4)),
    ("a sign that would be a picture has no room for it there", 2, 5, C + "?7l0123✔\ufe0f" + C + "?7h", ["0123✔"], (0, 4)),
    ("a command that nobody knows, and the row is full", 2, 5, "01234" + C + "5Kx", ["01234", "x"], (1, 1)),
    ("what has gone off is cleared, and the row is full", 2, 5, "01234" + C + "3Jx", ["01234", "x"], (1, 1)),
    ("no line is broken for a while, and the row is full", 2, 5, "01234" + C + "?7l" + C + "?7hx", ["01234", "x"], (1, 1)),
    ("a flag comes in between the others", 2, 10, "ab" + C + "4h" + C + "G🇰🇷" + C + "4l", ["🇰🇷ab"], (0, 2)),
    ("tabs where a program has put them", 2, 24, C + "3g\r" + "    \x1bH" * 4 + "\ra\tb\tc\td" + C + "2Zx" + C + "Iy", ["a   b   x   y"], (0, 13)),
    ("one of them is taken out, and all", 2, 24, C + "9G" + C + "g\ra\tb" + C + "3g\tc", ["a               b      c"], (0, 23)),
    ("rows are counted from the first of those that move", 5, 5, C + "2;4r" + C + "?6h" + C + "1;1Ha" + C + "9;1Hb" + C + "?6lc", ["c", "a", "", "b"], (0, 1)),
    ("another screen, and back to where it was", 3, 6, "one" + C + "?1049h" + C + "Htwo" + C + "?1049l!", ["one!"], (0, 4)),
    ("a place is kept", 3, 6, "ab\x1b7" + C + "3;3Hc\x1b8d", ["abd", "", "  c"], (0, 3)),
    ("a place is kept behind the last cell: the letter there stays, and the next breaks the line", 3, 6, "012345\x1b7" + C + "3;1Hz\x1b8x", ["012345", "x", "z"], (1, 1)),
    ("the row is full, and another screen comes", 3, 6, "012345" + C + "?1049hx", [" " * 6, "x"], (1, 1)),
    ("the row was full, and that screen goes again", 3, 6, "012345" + C + "?1049hown" + C + "?1049lx", ["012345", "x"], (1, 1)),
    ("the row is full, and a tab forward", 3, 6, "012345" + C + "Ix", ["012345", "x"], (1, 1)),
    ("the letters that boxes are drawn with", 2, 10, "\x1b(0lqk\x1b(Bq\x1b)0\x0ex\x0fx", ["┌─┐q│x"], (0, 6)),
    ("texts for the terminal, and commands that are broken off", 2, 20, "a\x1b]0;title\x07b\x1bPq#1\x1b\\c\x1b_G\x1b\\d" + C + "3\x18e" + C + "2" + C + "Cf", ["abcde f"], (0, 7)),
    ("commands that nobody knows", 2, 20, "a" + C + "<5Db" + C + "1 Cc" + C + "?1$Jd\x1b%Ge\x1b$(Cf", ["abcdef"], (0, 6)),
    ("all of it begins anew", 3, 6, "abc" + C + "2;3r\x1bcx", ["x"], (0, 1)),
    ("only how letters are written begins anew, and what is there stays", 3, 5, "abc" + C + "4h" + C + "?7l" + C + "2;3r" + C + "?6h\x1b(0" + C + "!p" + C + "Hq" + C + "3;5Hxy", ["", "    x", "y"], (2, 1)),
    ("room comes in, and a wide letter would have only half of it at the edge", 2, 5, "abc한" + C + "G" + C + "@x", ["xabc"], (0, 1)),
    ("a sign that is joined to a picture", 2, 12, "👩\u200d⚕\ufe0fx" + C + "4Gy", ["👩\u200d⚕\ufe0fxy"], (0, 6)),
    ("the right half of a flag is written over", 2, 10, "a🇰🇷b" + C + "3Gx", ["a xb"], (0, 3)),
    ("a flag over other letters", 2, 10, "abcdef" + C + "G🇰🇷", ["🇰🇷cdef"], (0, 2)),
    ("a sign becomes a picture among others: it takes the place of the next", 2, 10, "ab" + C + "4h" + C + "G✔\ufe0f" + C + "4l", ["✔\ufe0fb"], (0, 2)),
    ("a sign becomes a picture where no line is broken", 2, 10, C + "?7l✔\ufe0fx" + C + "3Gy" + C + "?7h", ["✔\ufe0fy"], (0, 3)),
    ("a bell among the letters that boxes are drawn with", 2, 10, "\x1b)0\x0eq\x07q\x0f", ["──"], (0, 2)),
    ("the row is full, and the cursor goes up", 3, 5, "\r\n01234\x1bMx", ["    x", "01234"], (0, 4)),
    ("how number keys are written has nothing to do with tabs", 2, 24, "abc\x1b=\x1b>\r\tx", ["abc     x"], (0, 9)),
    ("another screen in the older way: no place is kept for it", 3, 6, "ab\x1b7" + C + "3H" + C + "?47h" + C + "?47l\x1b8x", ["abx"], (0, 3)),
    ("nor is the cursor taken back", 3, 6, "ab" + C + "?47h" + C + "3;3H" + C + "?47lx", ["ab", "", "  x"], (2, 3)),
    ("that way while there is another screen already", 3, 6, "ab" + C + "?1049h" + C + "Hown" + C + "?47h", ["own"], (0, 3)),
    ("on another screen no place is kept from the last time", 3, 6, C + "?1049h" + C + "3;3H" + C + "?1049l" + C + "?1049h\x1b8x", ["x"], (0, 1)),
    ("the cursor goes to the first of the rows that move once they are counted", 5, 5, C + "2;4r" + C + "?6hx" + C + "?6l", ["", "x"], (0, 0)),
    ("up: among the rows that move no farther than to their first", 5, 5, C + "3;4r" + C + "4H" + C + "9Ax", ["", "", "x"], (2, 1)),
    ("over them to the first of all", 5, 5, C + "3;4r" + C + "2H" + C + "9Ax", ["x"], (0, 1)),
    ("down: no farther than to their last", 5, 5, C + "2;3r" + C + "2H" + C + "9Bx", ["", "", "x"], (2, 1)),
    ("under them to the last of all", 5, 5, C + "2;3r" + C + "4H" + C + "9Bx", ["", "", "", "", "x"], (4, 1)),
    ("in the last row, and other rows move: a line feed does nothing there", 4, 5, C + "1;2r" + C + "4Ha\nb\nc", ["", "", "", "abc"], (3, 3)),
    ("so many rows down", 5, 5, "a" + C + "2eb", ["a", "", " b"], (2, 2)),
    ("rows come in only among those that move", 5, 4, "a\r\nb\r\nc\r\nd\r\ne" + C + "3;4r" + C + "H" + C + "L", ["a", "b", "c", "d", "e"], (0, 0)),
    ("a row comes in, and the cursor is at its begin", 3, 5, "ab" + C + "Lx", ["x", "ab"], (0, 1)),
    ("five numbers there are for something else", 3, 5, "ab" + C + "1;1;1;1;1Tc", ["abc"], (0, 3)),
    ("rows that move, down to the last if none is said", 4, 4, "a\r\nb\r\nc\r\nd" + C + "3;r" + C + "4H\nx", ["a", "b", "d", "x"], (3, 1)),
    ("a place is kept in the other way", 3, 6, "ab" + C + "s" + C + "3;3Hc" + C + "ud", ["abd", "", "  c"], (0, 3)),
    ("the same with a number, which is the way for the edges of the rows that move", 3, 6, "ab" + C + "s" + C + "3;3Hc" + C + "1;5s" + C + "ud", ["abd", "", "  c"], (0, 3)),
    ("back with a number", 3, 6, "ab" + C + "s" + C + "3;3Hc" + C + "5ud", ["abd", "", "  c"], (0, 3)),
    ("four times the last letter again", 2, 10, "ab" + C + "4bc", ["abbbbbc"], (0, 7)),
    ("a mode that has nothing to do with letters between others", 2, 10, "abc" + C + "20h" + C + "2Gx", ["axc"], (0, 2)),
    ("a command like the one for tabs", 2, 24, C + "9G" + C + "1g\r\tx", [" " * 8 + "x"], (0, 9)),
    ("what is cleared takes the colour behind the letters, and has no letter", 3, 6, "abc\r\n" + C + "48;5;4mde" + C + "K\r\n" + C + "mf", ["abc", "de", "f"], (2, 1)),
]
LONG = "가나다라마바사아자차카타파하 and words"  # 38 cells
# (what, the first rows and columns, what is written, then the size that it gets, what is written then, the rows that have something, the cursor).
SIZES = [
    ("narrower", 6, 60, LONG + "\r\nab", (6, 20), "", ["가나다라마바사아자차", "카타파하 and words", "ab"], (2, 2)),
    ("so narrow that a wide letter does not fit at the edge", 6, 60, LONG + "\r\nab", (6, 15), "", ["가나다라마바사", "아자차카타파하 ", "and words", "ab"], (3, 2)),
    ("wider again: what was one line is one", 6, 20, LONG + "\r\nab", (6, 60), "", [LONG, "ab"], (1, 2)),
    ("the cursor stays behind its letter, however the lines before it break", 30, 45, "one 한글\r\n" + "가" * 20 + "bcend.\r\ntwo\r\n" + "0123456789" * 3 + "한ox\r\nend.   ", (10, 33), "",
     ["one 한글", "가" * 16, "가가가가bcend.", "two", "0123456789" * 3 + "한o", "x", "end."], (6, 7)),
    ("lower: what has no room goes off over the top", 5, 10, "a\r\nb\r\nc\r\nd\r\ne", (3, 10), "", ["c", "d", "e"], (2, 1)),
    ("lower with room under the cursor: that goes first", 6, 10, "a\r\nb", (3, 10), "", ["a", "b"], (1, 1)),
    ("higher: it comes back", 3, 10, "a\r\nb\r\nc\r\nd\r\ne", (5, 10), "", ["a", "b", "c", "d", "e"], (4, 1)),
    ("higher in the midst of a line: it is one still", 2, 10, "x\r\n0123456789abcdefghijklmn", (3, 10), "", ["0123456789", "abcdefghij", "klmn"], (2, 4)),
    ("a program that has the screen draws anew: its rows are only cut", 3, 8, C + "?1049h" + C + "Habcd한글\r\nx", (3, 5), "", ["abcd", "x"], (1, 1)),
    ("the row is full, and then there is more room", 5, 20, "0123456789" * 2, (5, 30), "x", ["01234567890123456789x"], (0, 21)),
    ("or less: the letter in the last cell stays", 5, 20, "0123456789" * 2, (5, 10), "x", ["0123456789", "0123456789", "x"], (2, 1)),
    ("the text fills just one row of the new size", 5, 20, "0123456789", (5, 10), "x", ["0123456789", "x"], (1, 1)),
    ("the row is full, and there are more rows", 2, 10, "0123456789", (5, 10), "x", ["0123456789", "x"], (1, 1)),
    ("on a screen of its own: wider", 5, 20, C + "?1049h" + C + "H" + "0123456789" * 2, (5, 30), "x", ["01234567890123456789x"], (0, 21)),
    ("narrower", 5, 20, C + "?1049h" + C + "H" + "0123456789" * 2, (5, 10), "x", ["0123456789", "x"], (1, 1)),
    ("the row behind it is full", 5, 20, "0123456789" * 2 + C + "?1049h", (5, 30), C + "?1049lx", ["01234567890123456789x"], (0, 21)),
    ("a place is kept within a line that is broken anew", 5, 20, "0123456789\x1b7abcde" + C + "3;1Hz", (5, 8), "\x1b8x", ["01234567", "89xbcde", "", "z"], (1, 3)),
    ("a place is kept, and lines come back over it", 3, 20, "a\r\nb\r\nc\r\nd\x1b7\r\ne", (5, 20), "\x1b8x", ["a", "b", "c", "d", "ex"], (4, 2)),
    ("a letter of it is written over: it is one line still", 5, 10, "0123456789abc" + C + "Hx" + C + "2;4H", (5, 20), "", ["x123456789abc"], (0, 13)),
    ("higher, with the cursor not in the last row: rows come in under the others", 3, 10, "a\r\nb\r\nc\r\nd\r\ne" + C + "H", (5, 10), "x", ["x", "d", "e"], (0, 1)),
    ("a line that begins far over the top is broken from its begin on", 2, 10, "".join("%09d " % n for n in range(10)), (2, 12), "", ["00008 000000", "009"], (1, 4)),
    ("the same size once more: the rows that move are the same", 4, 5, "a\r\nb\r\nc\r\nd" + C + "2;3r" + C + "3H", (4, 5), "\nx", ["a", "c", "x", "d"], (2, 1)),
    ("and the lines behind it are broken anew, with the cursor where it was", 4, 20, "0123456789abcdef" + C + "?1049hx", (4, 10), C + "?1049l!", ["0123456789", "abcdef!"], (1, 7)),
]


def load(program):
    spec = importlib.util.spec_from_file_location("program", program)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def recordings():
    """What the real agents and ordinary programs have written, in five sizes: [(their name, its lines)]."""
    for path in sorted(glob.glob(os.path.join(HERE, "recorded", "*.jsonl"))):
        with open(path, encoding="utf-8") as f:
            yield os.path.basename(path)[:-6], [json.loads(line) for line in f]


def pieces(text, chance, most):
    while text:
        n = chance.randint(1, most)
        yield text[:n]
        text = text[n:]


def filled(told):
    """The rows up to the last that has something, and the cursor."""
    return told["text"].rstrip("\n").split("\n"), tuple(told["cursor"])


class Cases:
    def __init__(self, program):
        self.p, self.began = program, time.monotonic()

    def say(self, case, what, good, *there):
        line = {"case": case, "what": what, "ok": bool(good), "at": round(time.monotonic() - self.began, 2)}
        print(json.dumps(line if good else dict(line, there=repr(there)[:1500])), flush=True)

    def screen(self, rows, cols, text=""):
        screen = self.p.Screen(rows, cols)
        screen.feed(text)
        return screen

    def case_table(self):
        for what, rows, cols, text, stands, cursor in TABLE:
            told = filled(self.screen(rows, cols, text).tell())
            self.say("table", what, told == (stands, cursor), told, (stands, cursor))
            wrong = {}
            for i in range(1, len(text)):  # it comes in two pieces, broken anywhere
                screen = self.screen(rows, cols, text[:i])
                screen.feed(text[i:])
                wrong.update({text[:i]: filled(screen.tell())} if filled(screen.tell()) != told else {})
            if wrong:
                self.say("table", what + " - the same if it comes in pieces", False, wrong)

    def case_sizes(self):
        for what, rows, cols, text, size, then, stands, cursor in SIZES:
            screen = self.screen(rows, cols, text)
            screen.resize(*size)
            screen.feed(then)
            told = filled(screen.tell())
            self.say("sizes", what, told == (stands, cursor), told, (stands, cursor))
        screen = self.screen(2, 10, "x\r\n0123456789abcdefghijklmn")
        for size in ((3, 10), (6, 60)):
            screen.resize(*size)
        self.say("sizes", "and as one it comes together when there is room", self.lines(screen, 9) == ["x", "0123456789abcdefghijklmn"], self.lines(screen, 9))
        screen = self.screen(3, 10, "a\r\nb\r\nc" + C + "H" + C + "M")
        self.say("sizes", "a line that is deleted at the top is not among those that have gone off over it", self.lines(screen, 9) == ["b", "c"], self.lines(screen, 9))
        screen = self.screen(3, 10, "a\r\nb\r\nc\r\nd" + C + "?1049h" + C + "3J" + C + "?1049l")
        self.say("sizes", "a program on a screen of its own clears what has gone off: nothing has there, and that of the shell stays", self.lines(screen, 9) == ["a", "b", "c", "d"], self.lines(screen, 9))
        for what, text, stands in (("what has gone off is cleared", "a\r\nb\r\nc\r\nd" + C + "3J", ["b", "c", "d"]), ("a command like that with a number that nobody knows", "a\r\nb\r\nc\r\nd" + C + "7J", ["a", "b", "c", "d"]),
                                   ("rows that move under one that stays do not go off over the top", C + "2;3r" + C + "2Ha\r\nb\r\nc\r\nd", ["", "c", "d"]),
                                   ("nor do those of a program that has a screen of its own", "x" + C + "?1049h" + C + "Ha\r\nb\r\nc\r\nd\r\ne" + C + "?1049l", ["x"])):
            screen = self.screen(3, 10, text)
            self.say("sizes", what, self.lines(screen, 9) == stands, self.lines(screen, 9))
        screen = self.screen(3, 10, C + "31mred red red" + C + "m\r\n")
        screen.resize(3, 5)
        self.say("sizes", "how letters are drawn goes with them", (screen.tell()["text"], screen.tell()["looks"]) == ("ed re\nd\n", ["5:31", "1:31", ""]), screen.tell())
        screen = self.screen(3, 10, C + "?1049h" + C + "H0123456789ab")
        screen.resize(3, 8)
        self.say("sizes", "rows that are only cut do not go on in the next", screen.tell()["joined"] == [], screen.tell())
        chance = random.Random(3)
        screen, lines = self.screen(24, 80), ["%d %s" % (i, chance.choice(["한글 줄 ", "word ", "0123456789", "👍🏽 ✔️ "]) * chance.randint(1, 20)) for i in range(400)]
        screen.feed("\r\n".join(lines))
        for _ in range(60):
            screen.resize(chance.randint(2, 60), chance.randint(12, 150))
        screen.resize(24, 80)
        told = "\n".join(line.rstrip(" ") for line in self.lines(screen, 1000))
        self.say("sizes", "after sixty other sizes each line is as it was", told == "\n".join(line.rstrip(" ") for line in lines)[-len(told):] and told.count("\n") > 300, told[-300:])

    def lines(self, screen, over=0):
        """The lines that stand there, each as one."""
        told, out = screen.tell(over), [""]
        rows = told["text"].split("\n")
        for i, row in enumerate(rows):
            out[-1] += row
            out += [""] * (i not in told["joined"])
        while out and not out[-1].strip():
            out.pop()
        return out

    def case_recorded(self):
        for name, lines in recordings():
            for how, most in (("in pieces of any length", 700), ("letter for letter", 1)):
                chance, wrong, looks = random.Random(1), [], 0
                screen = self.screen(lines[0]["rows"], lines[0]["cols"])
                for line in lines[1:]:
                    for piece in pieces(line.get("out", ""), chance, most):
                        screen.feed(piece)
                    if "size" in line:
                        screen.resize(*line["size"])
                    if "screen" in line:
                        told, looks = filled(screen.tell()), looks + 1
                        if told != (line["text"].split("\n"), tuple(line["cursor"])):
                            wrong.append((line["screen"], told, line["text"]))
                self.say("recorded", "%s, %s: %d screens as hc shows them, in five sizes" % (name, how, looks), not wrong and looks > 10, wrong[:1])

    def same(self, a, b):
        """What two screens have that is not the same."""
        def seen(rows):  # the colour of a blank is not to be seen
            return [[(letter, look & ~self.p.UNUSED & (~self.p.INK if letter == " " else -1)) for letter, look in zip(row, row.looks)] for row in rows]

        def all(s):
            place = s.x, s.y, s.wrap, s.look, s.top, s.bottom, s.sets, s.shifted, s.title, s.keyboard, s.modes - {self.p.WHOLE}
            return {"place": place, "main": seen(s.main), "grid": seen(s.grid), "kept": s.kept[s.whole], "behind it": s.whole and s.kept[False],
                    "gone": b"".join(s.gone).rstrip(b"\n ")[-20000:]}
        a, b = all(a), all(b)
        return {name: (a[name], b[name]) for name in a if a[name] != b[name]}

    def drawn(self, screen):
        other = self.p.Screen(screen.rows, screen.cols)
        other.feed(screen.picture(screen.KEPT))
        assert not other.replies and not other.reports and not other.begun, "it asks for something"
        return other

    def case_picture(self):
        """What a window begins with, and what the next version of the program is given: it draws the same screen, and what comes then does the same."""
        for name, lines in recordings():
            screen, wrong, looks = self.screen(lines[0]["rows"], lines[0]["cols"]), [], 0
            for i, line in enumerate(lines[1:], 2):
                screen.feed(line.get("out", ""))
                if "size" in line:
                    screen.resize(*line["size"])
                if "screen" in line:
                    other, looks = self.drawn(screen), looks + 1
                    wrong += [(line["screen"], self.same(screen, other))] * bool(self.same(screen, other))
                    # A line that goes on over the top of the screen is two of them there: at another size that is to be seen.
                    for later in lines[i:] if looks % 5 == 0 and (not screen.gone or screen.gone[-1].endswith(b"\n")) else ():
                        other.feed(later.get("out", ""))
                        if "size" in later:
                            other.resize(*later["size"])
                        if "screen" in later:
                            wrong += [("from there on", later["screen"], filled(other.tell()))] * (filled(other.tell()) != (later["text"].split("\n"), tuple(later["cursor"])))
                            break
            self.say("picture", "%s: %d screens draw themselves again, and go on" % (name, looks), not wrong and looks > 10, wrong[:1])
        for what, text in (("a line that the terminal has broken, and one before a wide letter", "a" * 12 + "\r\n" + "b" * 9 + "한"), ("the next letter breaks the line", "0123456789"), ("a wide one at the edge", "01234567한"),
                           ("what is told once", C + "?2004h" + C + "?1h\x1b=" + C + "?25l" + C + ">1u" + C + ">4;2m\x1b]2;a title\x07"), ("rows that move, counted from there", C + "2;4r" + C + "?6h" + C + "2;3Hx"),
                           ("a place that is kept, and how letters are drawn", C + "2;3H" + C + "1;31m\x1b7" + C + "3;2H" + C + "44mx"), ("other letters", "\x1b(0q\x1b)0\x0e"), ("letters that come in between", C + "4h"),
                           ("colours behind cleared cells", C + "48;2;9;8;7m" + C + "2J" + C + "mx"), ("no line is broken", C + "?7l"), ("the screen behind the one that a program has", "one\r\ntwo" + C + "31m" + C + "?1049h" + C + "3;3H" + C + "mthree")):
            screen = self.screen(5, 10, text)
            self.say("picture", what, not self.same(screen, self.drawn(screen)), self.same(screen, self.drawn(screen)))
        screen = self.screen(3, 10, "".join("line %d\r\n" % i for i in range(9)))
        window = self.p.Screen(3, 10)
        window.feed("before\r\n$ open\r\n" + screen.picture(4))
        other = self.drawn(self.screen(5, 10, "b" * 9 + "한"))
        other.resize(5, 30)
        self.say("picture", "a line that is broken one cell before the edge, for a wide letter - it is one there too, with nothing between", self.lines(other) == ["b" * 9 + "한"], self.lines(other))
        self.say("picture", "what stood in a window goes off over its top, and so many lines after it", self.lines(window, 99) == ["before", "$ open"] + ["line %d" % i for i in range(3, 9)] or
                 self.lines(window, 99) == ["before", "$ open", ""] + ["line %d" % i for i in range(3, 9)], self.lines(window, 99))

    def case_looks(self):
        for numbers, looks in (("1", "1"), ("2;3", "2;3"), ("1;22;4", "4"), ("4:3", "4"), ("4:0", ""), ("21", "4"), ("6;7;8;9;53", "5;7;8;9;53"), ("7;27", ""), ("31;42", "31;42"), ("97;100", "97;100"), ("38;5;245", "38;5;245"),
                               ("48;2;1;2;3", "48;2;1;2;3"), ("38:2::1:2:3", "38;2;1;2;3"), ("38:2:1:2:3", "38;2;1;2;3"), ("48:5:7;1", "1;48;5;7"), ("58;2;1;2;3;31", "31"), ("58:5:1;32", "32"), ("38;5", "38;5;0"), ("31;39", ""), ("41;49", ""), ("1;31;0", ""),
                               ("1;", ""), ("999;1", "1"), ("1 ", ""), ("38;2;300;1;9999999999", "38;2;255;1;255"), ("38;9;1", "1"), ("38;2;4:3;5;6", "38;2;4;5;6")):
            screen = self.screen(2, 9, C + numbers + "mab" + C + "mc")
            told = screen.tell()["looks"][0]
            again = self.screen(2, 9, C + looks + "ma")
            self.say("looks", "%s - drawn as 「%s」" % (numbers, looks), told == ("2:%s 1:" % looks if looks else "") and again.main[0].looks[0] == screen.main[0].looks[0], told)
        screen = self.screen(2, 9, C + "1;31m\x1b7" + C + "mb\x1b8a")
        self.say("looks", "a place is kept with how letters are drawn there", screen.tell()["looks"][0] == "1:1;31", screen.tell()["looks"])
        screen = self.screen(3, 20, C + "2m  한글 e\u0301" + C + "7mx" + C + "m y   \r\n" + C + "41m  ")
        self.say("looks", "so many letters of the row, by the letters of the text", screen.tell()["looks"] == ["7:2 1:2;7 2:", "", ""] and screen.tell()["text"].split("\n")[0] == "  한글 e\u0301x y", screen.tell())

    def case_windows(self):
        """A person's window gets what is drawn. What the program asks its terminal is answered here, and the window's terminal must not answer it too."""
        asked = [C + "c", C + "0c", C + ">c", C + "5n", C + "6n", C + "18t", C + "?2026$p", C + "4$p", C + "?u", "\x1b]7501;?\x07"]
        others = ["\x1b]22;?pointer,wait\x1b\\", C + "=c", C + "?6n", C + ">q", C + ">0q", C + "?1u", C + "14t", C + "21t", C + "18x", C + "1c", C + "8;50;90t", C + "?1$r", "\x1b]11;?\x07", "\x1b]4;1;?\x1b\\", "\x1b]52;c;?\x07", "\x1bP$qm\x1b\\", "\x1bP+q544e\x1b\\", "\x1b_Ga=q;\x1b\\", "\x05", "\x1bZ",
                  C + "?3h", C + "5i", "\x1b]7501;state=working\x07", "\x1b]1337;ReportCellSize\x07", C + "1;1:3u", "\x1b]99;i=1:p=?;\x1b\\"]
        for question in asked + others:
            screen = self.p.Screen(5, 20)
            passed = screen.feed("a" + question + "b")
            replies = list(screen.replies)
            self.say("windows", "%r - %s, and no window gets it" % (question, "answered once" if question in asked else "nobody answers"), passed == "ab" and len(replies) == (question in asked), passed, replies)
            passed = "".join(screen.feed(letter) for letter in "a" + question + "b")
            self.say("windows", "%r - the same if it comes letter for letter" % question, passed == "ab" and len(screen.replies) == 2 * (question in asked), passed)
            for reply in replies:
                again = self.p.Screen(5, 20)
                again.feed(reply)
                self.say("windows", "%r - its answer is no question: a terminal that shows what is typed would never come to rest" % question, not again.replies, again.replies)
        # A text for the terminal that is broken off by something else, or has something in it that is no letter. Terminals go on with it, each in its own
        # way: so none of it may pass, or what comes behind makes it a question.
        for text in ("\x1b]52;c;\x1b_x\x1b\\?\x07", "\x1b]52;c;\x1bPx\x1b\\?\x07", "\x1b]11;" + C + "m?\x07", "\x1b]10;\x1b7?\x1b\\", "\x1b]4;1;\x1b(B?\x07", "\x1b]52;c;\x18?\x07", "\x1b]12;\x1a?\x1b\\", "\x1b]11;\0?\x07", "\x1b]52;c;?\r\x07", "\x1b]11;\x85?\x07",
                     "\x1b]22;\0?a\x07", "\x1b]52;c;\x7f?\x1b\\", "\x1b]2;a\x1b]11;?\x07", "\x1b]52;c;" + "x" * 300000 + "\x18;?\x07"):
            for how, given in (("", ["a" + text + "b"]), (", letter for letter", "a" + text + "b"))[:2 if len(text) < 99 else 1]:
                passed = "".join(map(self.p.Screen(5, 20).feed, given))
                self.say("windows", "%r - broken off, and no question comes of it%s" % (text[:30], how), not self.asked(passed), passed[-60:])
        # What an answer says is what a program goes by.
        for question, answer in ((C + "c", C + "?62;22c"), (C + ">c", C + ">1;10;0c"), (C + "5n", C + "0n"), ("\r\nab" + C + "6n", C + "2;3R"), (C + "2;4r" + C + "3;3H" + C + "6n", C + "3;3R"), (C + "2;4r" + C + "?6h" + C + "2;3H" + C + "6n", C + "2;3R"),
                                 (C + "18t", C + "8;5;20t"), (C + "?2026$p", C + "?2026;2$y"), (C + "?2026h" + C + "?2026$p", C + "?2026;1$y"), (C + "?7$p", C + "?7;1$y"), (C + "?9999$p", C + "?9999;0$y"), (C + "?4$p", C + "?4;0$y"), (C + "4$p", C + "4;2$y"),
                                 (C + "4h" + C + "4$p", C + "4;1$y"), (C + "7$p", C + "7;0$y"), (C + "?u", C + "?0u"), (C + ">5u" + C + "?u", C + "?5u")):
            screen = self.screen(5, 20, question)
            self.say("windows", "%r - what is answered" % question, screen.replies == [answer], screen.replies)
        # What a program has asked for once, by the numbers of its modes and the ways to write keys.
        for text, modes, keyboard in (("\x1b=", {66}, [0, 0]), ("\x1b=\x1b6", {66}, [0, 0]), ("\x1b=\x1b>", set(), [0, 0]), (C + "?h", set(), [0, 0]), (C + "?47h" + C + "?1049h", {1049}, [0, 0]), (C + "?47h" + C + "?1049h" + C + "?1049l", set(), [0, 0]), (C + "?1;2004h" + C + "?1l", {2004}, [0, 0]),
                                      (C + ">4;2m" + C + "4 q", set(), [0, 2]), (C + ">1;2m", set(), [0, 0]), (C + ">4;2m" + C + ">4m", set(), [0, 0]), (C + ">7u" + C + "=1;3u", set(), [6, 0]), (C + ">7u" + C + "=8u", set(), [8, 0]), (C + ">1u" + C + "=4;2u", set(), [5, 0]),
                                      (C + ">1u" + C + ">2u" + C + "<u", set(), [1, 0]), (C + "?7l" + C + "?25l" + C + "!p", set(), [0, 0])):
            screen = self.screen(5, 20, text)
            self.say("windows", "%r - which modes hold then, and how keys are written" % text, (screen.modes - {7, 25}, screen.keyboard) == (modes, keyboard), screen.modes, screen.keyboard)
        screen = self.screen(5, 20, "\x1b]9;state=working\x07\x1b]777;state=done\x07\x1b]52;c;aGk=\x07")
        self.say("windows", "what is told somebody else is no word of an agent", not screen.reports and not screen.title, screen.reports, screen.title)
        shown = self.screen(3, 20, "".join("line %d\r\n" % n for n in range(9))).picture()
        self.say("windows", "it is shown the screen, and nothing that is not asked for or not there: no line over it, no title, no way to write keys", "line 7" in shown and "line 6" not in shown and "\x1b]2;" not in shown and C + ">" not in shown, shown)
        for text, clean in (("\x1b]0;two\nwords\x07", "\x1b]0;twowords\x07"), ("\x1b]2;a\x9b6n\x1b\\", "\x1b]2;a6n\x07"), ("\x1b]52;c;aGVs\nbG8=\x07", "\x1b]52;c;aGVsbG8=\x07"), ("\x1b]0;Is it so?\x07", "\x1b]0;Is it so?\x07"), ("\x1b]8;;http://a.b/?c=d\x1b\\", "\x1b]8;;http://a.b/?c=d\x1b\\")):
            screen = self.p.Screen(5, 20)
            passed = screen.feed(text)
            self.say("windows", "%r - it gets the letters of that" % text, passed == clean, passed)
        screen = self.screen(5, 20, "\x1b]0;before\x07\x1b]0;half" + C + "1m\x1b]7501;state=wor\x18")
        self.say("windows", "a title that was broken off is none, nor is a report", screen.title == "before" and not screen.reports, screen.title, screen.reports)
        screen = self.screen(5, 30, C + "3g\r    \x1bH")
        self.say("windows", "where a program has put tabs of its own it gets all other commands as they are", screen.feed(C + "2;4Ha" + C + "A\r") == C + "2;4Ha" + C + "A\r")
        screen = self.screen(5, 30, C + "3g\r    \x1bHa")
        self.say("windows", "its terminal keeps its own tab stops: where a program has put others it gets what comes of a tab", [screen.feed(piece) for piece in ("\x1bH", C + "3g", "\r\t", "\r    \x1bH", "\r\tx", C + "Z", "\t" + C + "2I", "x\t")] ==
                 ["", "", "\r" + C + "30G", "\r    ", "\r" + C + "5Gx", C + "5G", C + "30G" + C + "30G", "x"], screen.tell())
        screen.feed(C + "3g\r" + ("        \x1bH" * 3))
        self.say("windows", "all are as usual again - it gets the tab itself", screen.feed("\r\t") == "\r\t")
        screen = self.screen(5, 30, "a한")
        self.say("windows", "the last letter again - it gets letters: it may not have seen that one", [screen.feed(C + "2b"), screen.feed("z" + C + "3b"), screen.feed("\x1bc" + C + "3b")] == ["한한", "zzzz", "\x1bc"], screen.tell()["text"])
        screen = self.screen(5, 30, C + "?1049h")
        self.say("windows", "a program on its own screen clears what has gone off - that of this terminal is not its", screen.feed(C + "3J" + C + "?1049l" + C + "3J") == C + "?1049l" + C + "3J")
        drawing = ["한글", C + "3;4H", C + "2K", C + "38;2;1;2;3m", C + "?2004h", C + "?1000;1006h", C + ">1u", C + "<u", C + "u", C + ">4;2m", C + "2 q", "\x1b7", "\x1b]0;title\x07", "\x1b]8;;http://a.b\x1b\\", "\x1b]52;c;aGk=\x07", "\x07", "\x1b(0", C + "!p", C + "?2026h"]
        for piece in drawing:
            screen = self.p.Screen(5, 20)
            self.say("windows", "%r - it gets that" % piece, screen.feed("a" + piece + "b") == "a" + piece + "b")
        screen = self.p.Screen(5, 20)
        screen.feed("\x1b]0;a\nb" + "x" * 1000 + "\x07" + C + ">5u" + C + ">9u" + C + "<u" + C + "=2;2u" + C + ">4;1m\x1b]7501;state=done:app=x\x1b\\")
        self.say("windows", "a title without what is no letter in it, and not too long", screen.title == "ab" + "x" * 298, screen.title)
        self.say("windows", "the newer ways to write keys, and what a program tells of itself", screen.keyboard == [7, 1] and screen.reports == ["state=done:app=x"], screen.keyboard, screen.reports)

    @staticmethod
    def asked(passed):
        """What a terminal would take for a question, one that goes on with a text for it over all but its end, and passes over what is no letter there."""
        texts = re.findall("\x1b\\](.*?)(?:\x07|\x1b\\\\|\\Z)", passed, re.S)
        return [text for text in (re.sub("\x1b\\[[0-9;?]*[@-~]|\x1b[()][0-~]|\x1b[^\\[]|[\0-\x1f\x7f-\x9f]", "", each) for each in texts) if re.match(r"(?:4|1[012]|22|52);", text) and "?" in text]

    def case_widths(self):
        width = self.p.width
        for letters, cells in (("a€─▀│é가ａ", None), ("한글가ａ中、🟢👍🫠", 2), ("a─▀│éｱ▶✔ℹ©\xad\u0600", 1), ("\u0301\u200d\ufe0f\u1161\u11ab\ud7b0\ud7fb\u3164\uffa0\u200b\u202e\ufeff", 0)):
            if cells is not None:
                self.say("widths", "%d cells: %s" % (cells, ascii(letters)), all(width(letter) == cells for letter in letters), {letter: width(letter) for letter in letters})
        screen = self.screen(2, 9, "a" + "\u0301" * 1000 + "b")
        self.say("widths", "a thousand marks on one letter - it has some of them", len(screen.main[0][0]) == 16 and screen.main[0][1] == "b", len(screen.main[0][0]))
        self.p.unicodedata = type("Older", (), {"category": lambda letter: "Cn", "east_asian_width": lambda letter: "N"})
        self.say("widths", "a picture that is newer than this Python takes two cells too", width("\U0001fae0") == width("\U0001f7e2") == 2 and width("\U0001f8ff") == 1)
        import unicodedata
        self.p.unicodedata = unicodedata

    def case_random(self):
        """Anything at all: it never breaks down, answers nothing that was not asked, and does not grow."""
        chance, faults, runs = random.Random(11), [], 0
        letters = ["a", "word ", "x" * 50, "한", "글자", "가" * 30, " ", "\u0301", "\u200d", "\ufe0f", "👍", "🏽", "👨‍👩‍👧", "✔️", "1️⃣", "🇰🇷", "🇰", "\u1112\u1161\u11ab", "─" * 25, "\xad", "\x85", "\x9b", "\ufffd", "\U0010ffff"]
        controls = ["\r", "\n", "\t", "\b", "\x0e", "\x0f", "\x0b", "\0", "\x05", "\x7f", "\x18", "\x1b", "\x1b7", "\x1b8", "\x1bM", "\x1bD", "\x1bE", "\x1bc", "\x1b(0", "\x1b(B", "\x1b)0", "\x1b=", "\x1b#8", "\x1bN", "\x1b\\"]
        numbers = ["", "", "0", "1", "2", "3", "5", "7", "12", "38", "48", "255", "999999", "4:3", "38:2:1:2:3", "1049", "47", "25", "2026", "6", "-1", "::", "0" * 40 + "7", "9" * 5000, "22", ":", "58"]
        question = re.compile(r"\x1b\[(?:[;0-9]*c|>[;0-9]*c|[;0-9]*n|[;0-9]*t|\??[;0-9]*\$p|\?u)|\x1b\]7501;\0?\?(?:[\x07\x18\x1a]|(?=\x1b))")

        def one():
            r = chance.random()
            if r < 0.5:
                return chance.choice(letters if r < 0.35 else controls)
            if r < 0.6:
                return "\x1b]%s;%s%s" % (chance.choice(["0", "7501", "8", "", "52", "11", "22"]), chance.choice(["?", "?", "state=working", "a:b=:=", "", "c;", "x\ny", "\0?", "한 제목", "?:states=idle"]), chance.choice(["\x07", "\x1b\\", "", "\x18", C]))
            if r < 0.64:
                return "\x1b" + chance.choice("P_^X") + chance.choice(["", "q#1", "x" * 200]) + chance.choice(["\x1b\\", "", "\x07", "\x18"])
            return C + chance.choice(["", "", "", "?", ">", "<", "="]) + ";".join(chance.choice(numbers) for _ in range(chance.randint(0, 5))) + chance.choice(["", "", "", "$", "!", " ", "\n"]) + chance.choice(
                "ABCDEFGHIJKLMPSTXZ@`abcdefghilmnpqrstuxyz~")
        end = time.monotonic() + 3
        while time.monotonic() < end and not faults:
            runs, screen, written, passed = runs + 1, self.p.Screen(chance.randint(2, 12), chance.randint(2, 40)), [], ""
            try:
                for _ in range(chance.randint(5, 80)):
                    written.append("".join(one() for _ in range(chance.randint(1, 6))))
                    before = screen.begun
                    window = screen.feed(written[-1])
                    assert len(screen.replies) <= len(question.findall(before + written[-1])), "answers %r" % screen.replies
                    assert not question.search(window), "a window is asked: %r" % window
                    passed += window
                    screen.replies, screen.reports = [], []
                    if chance.random() < 0.1:
                        written.append((chance.randint(2, 12), chance.randint(2, 40)))
                        screen.resize(*written[-1])
                    self.whole(screen)
                assert not self.asked(passed), "a window is asked, in pieces: %r" % self.asked(passed)
                self.whole(self.drawn(screen))
                screen.tell(50)
            except Exception:
                faults.append((traceback.format_exc()[-700:], written[-3:]))
        self.say("random", "it never breaks down, whatever comes", not faults and runs > 50, runs, faults[:1])

    def whole(self, screen):
        """It is as it has to be in itself, and has no more than it may."""
        for grid in (screen.main, screen.grid):
            assert len(grid) == screen.rows, "rows"
            for row in grid:
                assert len(row) == len(row.looks) == screen.cols, "cells"
                assert all(len(cell) < 18 for cell in row) and row[0] and all(row[x] or row[x - 1] for x in range(1, screen.cols)), "a cell: %r" % row
        assert 0 <= screen.x < screen.cols and 0 <= screen.y < screen.rows and 0 <= screen.top < screen.bottom < screen.rows, "the cursor"
        assert len(screen.gone) <= 1000 and len(screen.known) < 2100 and len(screen.modes) <= 100 and len(screen.begun) < (300000 if screen.begun[1:2] in "[]" else 9) and all(len(stack) < 17 for stack in screen.keyboards), "too much"

    def case_random_drawn(self):
        """Random output of the usual kind draws itself again to the letter."""
        chance, wrong, runs = random.Random(5), [], 0
        letters = ["a", "word ", "x" * 50, "한", "글자 ", "가" * 30, "  ", "e\u0301", "👍🏽", "✔️", "1️⃣", "🇰🇷 ", "─" * 25, "\r\n", "\r\n", "\r", "\t", "\b"]
        end = time.monotonic() + 2
        while time.monotonic() < end and not wrong:
            runs, screen = runs + 1, self.p.Screen(chance.randint(3, 12), chance.randint(5, 40))
            for _ in range(chance.randint(5, 60)):
                screen.feed(chance.choice(letters) if chance.random() < 0.6 else C + "%s%s" % (chance.choice(["", "2", "3;5", "7"]), chance.choice("HABCDGKJXPLMSTdr")) if chance.random() < 0.7 else
                            C + chance.choice(["1", "2;7", "38;5;245", "48;2;1;2;3", ""]) + "m" if chance.random() < 0.8 else chance.choice(["\x1b7", "\x1b8", "\x1bM", C + "?1049h", C + "?1049l", C + "?25l", C + "?2004h"]))
                if chance.random() < 0.05:
                    screen.resize(chance.randint(3, 12), chance.randint(5, 40))
            differs = self.same(screen, self.drawn(screen))
            differs.pop("gone", None)
            wrong += [differs] * bool(differs)
        self.say("random drawn", "random output of the usual kind draws itself again to the letter", not wrong and runs > 50, runs, wrong[:1])

    def case_worst(self):
        """The dearest that a program can write. Others are answered in the meantime, because it is taken in pieces of 4 KB: none of these may take long,
        nor leave much."""
        chance = random.Random(2)
        photo = "".join(C + "38;2;%d;%d;%d;48;2;%d;%d;%dm▀" % tuple(chance.randrange(256) for _ in range(6)) for _ in range(24000))
        longest, before = {}, resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
        for what, text in (("a photo as large as the screen", photo), ("the whole screen moves up", C + "999S"), ("all is cleared", C + "2J"), ("begun anew", "\x1bc"), ("another screen and back", C + "?1049h" + C + "?1049l"), ("a letter a million times", "한" + C + "999999b"), ("twenty thousand letters, each another one", "".join(map(chr, range(0x4e00, 0x9c00)))),
                           ("line feeds", "\n"), ("marks", "\u0301"), ("the last letter again", "x" + C + "999b"), ("a text without end", "\x1b]0;" + "x" * 600000), ("another one", "\x1bP" + "x" * 600000), ("a command without end", C + "1;" * 200000), ("a number without end", C + "9" * 100000 + "m"),
                           ("modes", "".join(C + "?%dh" % i for i in range(3000))), ("keyboards", C + ">1u"), ("questions", C + "c"), ("escapes", "\x1b")):
            screen, text = self.p.Screen(120, 200), text * (1 if len(text) > 8000 else 16000 // len(text))
            screen.feed("x\r\n" * 1200)
            longest[what] = 0
            for i in range(0, len(text), 4096):
                began = time.process_time()  # the machine may be busy with other things
                screen.feed(text[i:i + 4096])
                longest[what] = max(longest[what], round(time.process_time() - began, 3))
                screen.replies, screen.reports = [], []
            self.whole(screen)
        grown = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss - before
        self.say("worst", "none of it keeps the screen from anything else for long, and it does not grow", max(longest.values()) < 1.5 and grown < 30000, longest, grown)
        screen = self.p.Screen(120, 200)
        screen.feed(" " * 220000 + "\r\nx")
        began = time.process_time()
        for size in ((119, 199), (5, 3), (120, 200)):
            screen.resize(*size)
        self.say("worst", "one line of a thousand rows, all of it blanks, gets another size", time.process_time() - began < 4, time.process_time() - began)


def main(program, *more):
    cases = Cases(load(program))
    names = [each[5:].replace("_", "-") for each in dir(cases) if each.startswith("case_")]
    for name in [each for each in names if each in more] or names:
        try:
            getattr(cases, "case_" + name.replace("-", "_"))()
        except Exception:
            cases.say(name, "it broke off", False, traceback.format_exc()[-1200:])
    print(json.dumps({"cases": names}))


if __name__ == "__main__":
    main(*sys.argv[1:])

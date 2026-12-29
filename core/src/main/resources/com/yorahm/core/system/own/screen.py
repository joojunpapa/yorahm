# The screen of a terminal, kept as letters and how each is drawn, for the program that holds a session (session.py) and has no screen to look
# at. It does what the usual terminals do with what a program writes, as far as agents and ordinary programs go. What it does not know it
# leaves out, and a person's window does not get that either: so both show the same, and nothing that a program asks its terminal is answered
# twice.
import re
import unicodedata
from array import array
from collections import deque
from itertools import groupby

# What a program writes, piece by piece. A command and a text for the terminal are broken off where the next escape begins, or at CAN or SUB.
PIECE = re.compile(
    "(?P<plain>[ -~]+)"
    "|(?P<letters>[^\0-\x1f\x7f-\x9f]+)"
    "|\x1b\\[(?P<mark>[<-?]?)(?P<numbers>[0-9;:]*)(?P<more>[ -/]*)(?P<command>[@-~])"
    "|\x1b\\](?P<words>[^\x07\x18\x1a\x1b]*)(?:\x07|\x1b\\\\)"
    "|\x1b(?P<side>[()])(?P<set>[0-~])"
    "|\x1b(?P<escape>[0-OQ-WYZ\\\\`-~])"
    # One that has not come to its end by now waits for the rest.
    "|(?P<begun>\x1b(?:\\[[^@-~\x18\x1a\x1b]*|\\][^\x07\x18\x1a\x1b]*\x1b?|[PX^_][^\x18\x1a\x1b]*\x1b?|[ -/]*)\\Z)"
    # Texts for the terminal that nobody here reads, or that were broken off, and commands with something in them that does not belong there.
    "|(?P<unread>\x1b(?:[PX^_][^\x18\x1a\x1b]*(?:[\x18\x1a]|\x1b\\\\)?|\\][^\x07\x18\x1a\x1b]*[\x18\x1a]?|\\[[^@-~\x18\x1a\x1b]*[@-~\x18\x1a]?|[ -/]+[0-~]))"
    "|(?P<control>[\0-\x1f\x7f-\x9f])", re.S)
LONGEST = 1 << 18  # letters of one that is waited with. What comes after them belongs to it still, but nobody hears of it any more

# How a letter is drawn, in one number: 26 bits for its colour, 26 for the one behind it, and one for each of LOOKS, which are named as a
# program names them. A colour has two bits for its kind (1: the first sixteen, 2: the 256, 3: red, green and blue) and 24 for which.
INK, BEHIND = (1 << 26) - 1, 26
LOOKS = {name: 1 << 52 + i for i, name in enumerate(("1", "2", "3", "4", "5", "7", "8", "9", "53"))}
UNUSED = 1 << 63  # the last cell of a row, where a wide letter has had no room
# What each number that a program gives does to that: (what of it stays, what comes to it).
DRESS = {"": (0, 0), "0": (0, 0), "39": (~INK, 0), "49": (~(INK << BEHIND), 0), "22": (~(LOOKS["1"] | LOOKS["2"]), 0)}
DRESS.update({name: (-1, look) for name, look in LOOKS.items()})
DRESS.update({off: (~LOOKS[name], 0) for off, name in (("23", "3"), ("24", "4"), ("25", "5"), ("27", "7"), ("28", "8"), ("29", "9"), ("55", "53"))})
DRESS.update({"6": DRESS["5"], "21": DRESS["4"]})
DRESS.update({str(first + which): (~(INK << at), (1 << 24 | which + more) << at)
              for first, more, at in ((30, 0, 0), (90, 8, 0), (40, 0, BEHIND), (100, 8, BEHIND)) for which in range(8)})

# The terminal's modes that mean something here. Of those that are no private ones the number has a minus.
ORIGIN, WRAPS, SHOWN, KEYPAD, WHOLE, INSERTS = 6, 7, 25, 66, 2026, -4
SECOND = {47, 1047, 1049}  # a screen that a program has to itself, beside the main one
# Words for the terminal that a window may have, by their number: titles, the folder, links, notes, colours, the clipboard, marks of a shell. With
# some of them a program can ask for what is set there, or for what the person has copied.
FOR_WINDOWS = {"0", "1", "2", "4", "7", "8", "9", "10", "11", "12", "22", "52", "104", "110", "111", "112", "133", "777"}
CAN_ASK, CONTROLS = {"4", "10", "11", "12", "22", "52"}, re.compile("[\0-\x1f\x7f-\x9f]")

LINES = str.maketrans("_`abcdefghijklmnopqrstuvwxyz{|}~", " ◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·")  # the letters of the other set
JOINER, PICTURE = "\u200d", "\ufe0f"  # the next picture belongs to the one before · the letter before is meant as a picture
# Letters that are wide only as pictures: those of Unicode's emoji-variation-sequences.txt that are not wide anyway.
PICTURES = re.compile("[#*0-9©®‼⁉™ℹ↔-↙↩↪⌨⏏⏭-⏯⏱⏲⏸-⏺Ⓜ▪▫▶◀◻◼☀-☄☎☑☘☝☠☢☣☦☪☮☯☸-☺♀♂♟♠♣♥♦♨♻♾⚒⚔-⚗⚙⚛⚜⚠⚧⚰⚱⛈⛏⛑⛓⛩⛰⛱⛴⛷-⛹✂✈✉✌✍✏✒✔✖✝✡✳✴❄❇❣❤➡⤴⤵⬅-⬇"
                      "🅰🅱🅾🅿🌡🌤-🌬🌶🍽🎖🎗🎙-🎛🎞🎟🏋-🏎🏔-🏟🏳🏵🏷🐿👁📽🕉🕊🕯🕰🕳-🕹🖇🖊-🖍🖐🖥🖨🖱🖲🖼🗂-🗄🗑-🗓🗜-🗞🗡🗣🗨🗯🗳🗺🛋🛍-🛏🛠-🛥🛩🛰🛳]")
FLAG = re.compile("[\U0001f1e6-\U0001f1ff]{2}")
# To these new ones come each year, all of them wide, and an older Python does not know them.
NEW_PICTURES = re.compile("[\U0001f300-\U0001f6ff\U0001f7d9-\U0001f7ff\U0001f900-\U0001faff]")
NUMBER_SIGNS = re.compile("[\u0600-\u0605\u06dd\u070f\u0890\u0891\u08e2\ufff9-\ufffb\U000110bd\U000110cd\U00013430-\U0001343f]")


def width(letter):
    """How many cells a letter takes."""
    kind = unicodedata.category(letter)
    if "\u1160" <= letter <= "\u11ff" or "\ud7b0" <= letter <= "\ud7ff" or letter in "\u3164\uffa0":
        return 0  # the later parts of a Korean syllable that is written in parts
    if kind in ("Mn", "Me", "Cf") and letter != "\xad" and not NUMBER_SIGNS.match(letter):
        return 0
    return 2 if unicodedata.east_asian_width(letter) in "WF" or kind == "Cn" and NEW_PICTURES.match(letter) else 1


def written(look):
    """How a letter is drawn, in the numbers that a terminal is told it by: what has no colour, the colour of the letter, the one behind it."""
    out = [name for name, bit in LOOKS.items() if look & bit]
    for first, colour in ((30, look & INK), (40, look >> BEHIND & INK)):
        kind, which = colour >> 24, colour & 0xffffff
        if kind == 1:
            out.append(str(first + which if which < 8 else first + 52 + which))
        elif kind == 2:
            out.append("%d;5;%d" % (first + 8, which))
        elif kind == 3:
            out.append("%d;2;%d;%d;%d" % (first + 8, which >> 16, which >> 8 & 255, which & 255))
    return ";".join(out)


class Row(list):
    """The cells of a row: a letter with the marks that belong to it, and behind a wide one an empty text. [looks]: how each is drawn. [on]:
    the terminal has broken the line here, and it goes on in the next row."""
    __slots__ = ("looks", "on")

    def __init__(self, cells, looks=None):
        list.__init__(self, cells)
        self.looks, self.on = array("Q", (0,)) * len(self) if looks is None else looks, False

    def part(self, x):
        """A wide letter that has a half on each side of [x] is gone."""
        if 0 < x < len(self) and self[x] == "":
            self[x - 1] = self[x] = " "

    def put(self, x, cells, look):
        end = x + len(cells)
        self.part(x)
        self.part(end)
        self[x:end] = cells
        self.looks[x:end] = array("Q", (look,)) * len(cells)
        if end == len(self):
            self.on = False

    def shift(self, x, n, look):
        """[n] empty cells come in at [x], or with a minus as many go out there, and what is behind moves."""
        cols = len(self)
        n = max(x - cols, min(n, cols - x))
        blank = array("Q", (look,)) * abs(n)
        self.part(x)
        if n > 0:
            self[x:x], self.looks[x:x] = [" "] * n, blank
            self.part(cols)
            del self[cols:], self.looks[cols:]
        else:
            self.part(x - n)
            del self[x:x - n], self.looks[x:x - n]
            self.extend(" " * -n)
            self.looks.extend(blank)

    def fit(self, cols):
        self.part(cols)
        del self[cols:], self.looks[cols:]
        self.extend(" " * (cols - len(self)))
        self.looks.extend(array("Q", (0,)) * (cols - len(self.looks)))

    def letters(self):
        """What stands in it: all of it, if the line goes on."""
        if self.on:
            return "".join(self[:-1] if self.looks[-1] & UNUSED else self)
        return "".join(self).rstrip(" ")

    def runs(self, end):
        """Its letters up to the cell [end], in pieces that are drawn alike: (how, letters)."""
        x = 0
        for look, same in groupby(self.looks[:end]):
            n = len(list(same))
            yield look & ~UNUSED, "".join(self[x:x + n])
            x += n


class Screen:
    KEPT = 1000  # lines that have gone off over the top: bytes, with their end if they do not go on in the next one, and without looks

    def __init__(self, rows, cols):
        self.rows, self.cols, self.title, self.begun = rows, cols, "", ""
        self.replies, self.reports = [], []  # what the program is to be answered, and what it has told of itself. Whoever takes them empties them
        self.gone, self.known = deque(maxlen=self.KEPT), {}
        self.wholes = 0  # how many pictures a program has begun that are to be shown only once they are whole
        self.reset()

    def reset(self):
        self.modes, self.keyboards, self.other_keys = {WRAPS, SHOWN}, ([], []), 0
        self.grid = self.main = [Row(" " * self.cols) for _ in range(self.rows)]  # grid: that of the two screens which is shown
        self.x = self.y = self.look = 0
        self.wrap = False  # the cursor is behind the last cell: the next letter goes into the next row, or into that cell once more where no line is broken
        self.top, self.bottom = 0, self.rows - 1  # of the rows that move when there is no more room
        self.sets, self.shifted = (False, False), False
        self.last, self.glued = "", False  # the last letter with a cell of its own; whether the next belongs to it if both are pictures
        self.kept = [(0, 0, False, 0, self.sets, False)] * 2  # where a program can come back to, on each screen: x, y, wrap, look, sets, shifted
        self.stops = None  # the cells where a tab ends, if a program has put them elsewhere than at each eighth

    @property
    def whole(self):
        """A program has a screen to itself."""
        return self.grid is not self.main

    @property
    def keyboard(self):
        """The newer ways to write keys that a program has asked for: the flags of kitty's, and the level of xterm's."""
        return [(self.keyboards[self.whole] or [0])[-1], self.other_keys]

    # --- what a program writes

    def feed(self, text):
        """Takes what a program has written, and says what of that a person's window may have."""
        text, passed, start, end = self.begun + text, [], 0, 0
        self.begun = ""
        for m in PIECE.finditer(text):
            kind, passes = m.lastgroup, True
            if kind == "plain":
                self.plain(m.group())
            elif kind == "letters":
                self.letters(m.group())
            elif kind == "command":
                passes = self.command(*m.group("mark", "numbers", "more", "command"))
            elif kind == "control":
                passes = self.control(m.group())
            elif kind == "words":
                passes = self.words(m.group("words"))
            elif kind == "set":
                self.sets = (m.group("set") == "0", self.sets[1]) if m.group("side") == "(" else (self.sets[0], m.group("set") == "0")
            elif kind == "escape":
                passes = self.escape(m.group("escape"))
            else:
                passes = False
                if kind == "begun":
                    self.begun = m.group()
                    if len(self.begun) > (2 if self.begun[1:2] in "PX^_" else LONGEST):  # it goes on as one that nobody knows
                        self.begun = self.begun[:2] + "<<" + "\x1b" * self.begun.endswith("\x1b")
            end = m.end()
            if passes is not True:  # nothing of it, or something else in its place
                passed += [text[start:m.start()], passes or ""]
                start = end
        passed.append(text[start:end])
        return "".join(passed)

    def plain(self, text):
        """Letters that take a cell each, and none of them belongs to the one before."""
        if self.sets[self.shifted] or INSERTS in self.modes or WRAPS not in self.modes:
            return self.letters(text)
        self.last = text[-1]
        while text:
            if self.wrap:
                self.next_row()
            part = text[:self.cols - self.x]
            self.grid[self.y].put(self.x, part, self.look)
            self.forward(len(part))
            text = text[len(part):]

    def letters(self, text):
        if self.sets[self.shifted]:
            text = text.translate(LINES)
        for letter in text:
            cells = self.known.get(letter)
            if cells is None:
                if len(self.known) > 2000:
                    self.known.clear()
                cells = self.known[letter] = (letter, "")[:width(letter)]  # one object for all that are the same: a screen can have 12,000
            if (not cells or self.glued or letter > "\U0001f000") and self.joined(letter, cells):
                self.glued = letter == JOINER
                continue
            self.last, self.glued = letter, False
            if WRAPS in self.modes and (self.wrap or self.x + len(cells) > self.cols):
                self.next_row()
            elif self.x + len(cells) > self.cols:
                continue
            row = self.grid[self.y]
            if INSERTS in self.modes:
                row.shift(self.x, len(cells), 0)
            row.put(self.x, cells, self.look)
            self.forward(len(cells))

    def joined(self, letter, cells):
        """True if a letter has no cell of its own but belongs to the one before the cursor, and is there now: a mark, the second half of a
        flag, the next of several that make one picture, a colour of skin."""
        row, at = self.grid[self.y], self.x if self.wrap else self.x - 1
        if row[at] == "":
            at -= 1
        before = row[at] if at >= 0 else ""
        wider = letter == PICTURE and PICTURES.fullmatch(before) or FLAG.fullmatch(before + letter)
        if cells and not wider and not (before and unicodedata.category(before[0]) in ("So", "Sm") and (
                "\U0001f3fb" <= letter <= "\U0001f3ff" or before.endswith(JOINER) and unicodedata.category(letter) in ("So", "Sm"))):
            return False
        if wider and at + 1 == self.cols and WRAPS not in self.modes:  # there is no room for it, and none is made: it stays what it was
            return True
        if before and len(before) < 16:  # the longest picture is of ten
            row[at] += letter
        if wider:
            whole, look = (row[at], ""), row.looks[at]
            if self.wrap:  # there is no room for it any more
                self.wrap, at = False, 0
                self.next_row()
            if INSERTS in self.modes and letter != PICTURE:  # the usual terminals make room for the rest of a flag, but not for a sign that grows
                self.grid[self.y].shift(at + 1, 1, 0)
            self.grid[self.y].put(at, whole, look)
            self.x = at
            self.forward(2)
        return True

    def forward(self, n):
        self.x += n
        if self.x >= self.cols:
            self.x, self.wrap = self.cols - 1, True

    def next_row(self):
        """The terminal breaks the line."""
        row = self.grid[self.y]
        if not self.wrap:  # a wide letter has no room in the last cell
            row.put(self.cols - 1, " ", UNUSED)
        row.on = True
        self.x = 0
        self.line_feed()

    def line_feed(self):
        self.wrap = False
        if self.y == self.bottom:
            self.up(1, self.top)
        elif self.y < self.rows - 1:
            self.y += 1

    def up(self, n, top, kept=True):
        """The rows from [top] on move up. Those that leave the main screen over its top are kept."""
        n = min(n, self.bottom + 1 - top)
        if kept and top == 0 and not self.whole:
            self.keep_lines(self.grid[:n])
        del self.grid[top:top + n]
        self.grid[self.bottom + 1 - n:self.bottom + 1 - n] = self.blank(n)

    def down(self, n, top):
        n = min(n, self.bottom + 1 - top)
        del self.grid[self.bottom + 1 - n:self.bottom + 1]
        self.grid[top:top] = self.blank(n)

    def keep_lines(self, rows):
        self.gone.extend((row.letters() + "\n" * (not row.on)).encode("utf-8") for row in rows)

    def blank(self, n):
        return [Row(" " * self.cols, array("Q", (self.behind(),)) * self.cols) for _ in range(n)]

    def behind(self):
        """What is cleared takes the colour that a program has set behind its letters."""
        return self.look & INK << BEHIND

    def clear(self, start, end):
        """From one cell of the screen to another, counted from its top."""
        for y in range(start // self.cols, (end + self.cols - 1) // self.cols):
            x = max(0, start - y * self.cols)
            self.grid[y].put(x, " " * (min(self.cols, end - y * self.cols) - x), self.behind())

    def tab(self, n):
        """The cell so many tab stops further, or with a minus back."""
        stops = range(8, self.cols, 8) if self.stops is None else sorted(self.stops)
        stops = [x for x in stops if (self.x < x < self.cols if n > 0 else x < self.x)]
        return stops[n - 1 if n > 0 else n] if len(stops) >= abs(n) else self.cols - 1 if n > 0 else 0

    def tabbed(self):
        """What a window gets for a tab: that itself, or where it ends. Its terminal does not get to know of other stops, for it would have them still
        once the window is closed."""
        return self.stops is None or "\x1b[%dG" % (self.x + 1) * (not self.wrap)

    def stop(self, there):
        """A program puts a tab stop here, or takes it away, or takes all away (None)."""
        stops = set(range(8, 700, 8)) if self.stops is None else self.stops
        self.stops = set() if there is None else stops | {self.x} - {0} if there else stops - {self.x}
        if {x for x in self.stops if x < self.cols} == set(range(8, self.cols, 8)):  # all are as usual again
            self.stops = None

    # What each of these gives back: whether a person's window may have it too, or what it gets in its place.

    def control(self, letter):
        if letter == "\r":
            self.x, self.wrap = 0, False
        elif letter in "\n\x0b\x0c":
            self.line_feed()
        elif letter == "\b":
            self.x, self.wrap = max(0, self.x - 1), False
        elif letter == "\t":
            self.x = self.tab(1)
            return self.tabbed()
        elif letter in "\x0e\x0f":
            self.shifted = letter == "\x0e"
        return letter in "\r\n\x0b\x0c\b\x0e\x0f\x07"

    def words(self, words):
        """The title, and what a program tells of itself. It asks first whether somebody listens to that. A terminal passes over what is no letter in such
        a text. So does this, and a window gets it without: else a question could look like none."""
        clean = CONTROLS.sub("", words)
        kind, _, rest = clean.partition(";")
        if kind in ("0", "2"):
            self.title = rest[:300]
        elif kind == "7501" and rest == "?":
            self.replies.append("\x1b]7501;?:states=idle,working,done,blocked,error:kinds=permission,question,auth\x1b\\")
        elif kind == "7501":
            self.reports.append(rest)
        if kind not in FOR_WINDOWS or "?" in (rest if kind in CAN_ASK else rest.split(";")):  # none that asks for something
            return False
        return clean == words or "\x1b]%s\x07" % clean

    def escape(self, letter):
        if letter == "7":
            self.keep_place()
        elif letter == "8":
            self.come_back()
        elif letter in "DE":
            self.x = 0 if letter == "E" else self.x
            self.line_feed()
        elif letter == "M":
            self.wrap = False
            if self.y == self.top:
                self.down(1, self.top)
            else:
                self.y = max(0, self.y - 1)
        elif letter == "c":
            self.reset()
        elif letter == "H":
            self.stop(True)
        elif letter in "=>":
            self.mode(KEYPAD, letter == "=")
        return letter in "78DEMc=>"

    def keep_place(self):
        self.kept[self.whole] = self.x, self.y, self.wrap, self.look, self.sets, self.shifted

    def come_back(self):
        self.x, self.y, self.wrap, self.look, self.sets, self.shifted = self.kept[self.whole]

    def mode(self, n, on):
        if n in SECOND:
            if on and n == 1049:
                self.keep_place()
            if on and (n == 1049 or not self.whole):
                self.grid = self.blank(self.rows)
            elif not on:
                self.grid = self.main
                if n == 1049:
                    self.come_back()
            self.modes = self.modes - SECOND
        elif n == ORIGIN:
            self.x, self.y, self.wrap = 0, self.top if on else 0, False
        if not on:
            self.modes.discard(n)
        elif n and len(self.modes) < 100:
            self.modes.add(n)
            self.wholes += n == WHOLE

    def command(self, mark, numbers, more, letter):
        if letter == "m" and not mark and not more:
            return self.dress(numbers)
        if ":" in numbers:
            return False
        if mark + numbers + more + letter == "?u":  # whoever gets no answer to that uses none of the newer ways to write keys. The answer has a number
            self.replies.append("\x1b[?%du" % self.keyboard[0])
            return False
        p = [int(n.lstrip("0")[:6] or 0) for n in numbers.split(";")]
        if mark or more:
            return self.marked(mark, p, more, letter)
        n, x, y = max(1, p[0]), self.x, self.y
        if letter in "Hf":
            x, y = max(1, p[1] if len(p) > 1 else 1) - 1, self.row(n)
        elif letter in "AF":
            y = max(self.top if y >= self.top else 0, y - n)
        elif letter in "BE":
            y = min(self.bottom if y <= self.bottom else self.rows, y + n)
        elif letter == "e":
            y += n
        elif letter == "d":
            y = self.row(n)
        elif letter in "Ca":
            x += n
        elif letter == "D":
            x -= n
        elif letter in "G`":
            x = n - 1
        elif letter in "IZ":
            x = self.tab(n if letter == "I" else -n)
        else:
            return self.change(letter, p, n)
        x = 0 if letter in "EF" else x
        self.x, self.y, self.wrap = max(0, min(x, self.cols - 1)), max(0, min(y, self.rows - 1)), self.wrap and letter == "I"
        return self.tabbed() if letter in "IZ" else True

    def row(self, n):
        """The [n]th row, as the program counts them now."""
        return min(self.bottom, self.top + n - 1) if ORIGIN in self.modes else n - 1

    def change(self, letter, p, n):
        """The commands that change what stands there, and the questions."""
        row, first = self.y * self.cols, p[0]
        here = row + self.x
        if letter == "J" and first < 3:
            self.clear(here if first == 0 else 0, here + 1 if first == 1 else self.rows * self.cols)
        elif letter == "J" and first == 3:  # over a screen that a program has to itself nothing has gone off, and what has over the main one is not its
            if self.whole:
                return False
            self.gone.clear()
            return True
        elif letter == "K" and first < 3:
            self.clear(here if first == 0 else row, here + 1 if first == 1 else row + self.cols)
        elif letter == "X":
            self.clear(here, min(here + n, row + self.cols))
        elif letter in "@P":
            self.grid[self.y].shift(self.x, n if letter == "@" else -n, self.behind())
        elif letter in "LM":
            if self.top <= self.y <= self.bottom:
                self.x = 0
                if letter == "L":
                    self.down(n, self.y)
                else:
                    self.up(n, self.y, kept=False)
        elif letter == "S":
            self.up(n, self.top)
        elif letter == "T" and len(p) == 1:
            self.down(n, self.top)
        elif letter == "r":
            top, bottom = n - 1, min(self.rows, p[1] if len(p) > 1 and p[1] else self.rows) - 1
            if top < bottom:
                self.top, self.bottom = top, bottom
                self.x, self.y = 0, self.row(1)
        elif letter == "s" and p == [0]:  # with numbers it is something else
            self.keep_place()
        elif letter == "u":
            self.come_back()
        elif letter in "hl" and p == [4]:
            self.mode(INSERTS, letter == "h")
        elif letter == "b":  # the last letter again. A window gets letters, for it can have come after that one
            again = self.last * min(n, self.cols)
            (self.plain if " " <= self.last <= "~" else self.letters)(again)
            return again
        elif letter == "g" and first in (0, 3):
            self.stop(False if first == 0 else None)
            return False
        else:
            if letter == "c" and first == 0:
                self.replies.append("\x1b[?62;22c")
            elif letter == "n" and first == 5:
                self.replies.append("\x1b[0n")
            elif letter == "n" and first == 6:
                self.replies.append("\x1b[%d;%dR" % (self.y + 1 - (self.top if ORIGIN in self.modes else 0), self.x + 1))
            elif letter == "t" and first == 18:
                self.replies.append("\x1b[8;%d;%dt" % (self.rows, self.cols))
            return False
        self.wrap = self.wrap and letter not in "JKX@PLMr"
        return True

    def marked(self, mark, p, more, letter):
        """Commands with more marks than their letter: the private modes, the keyboard, and the questions about them."""
        first, how = p[0], mark + more + letter
        if how in ("?h", "?l"):
            for n in p:
                self.mode(n, letter == "h")
            return 3 not in p  # that would change the size of a person's window
        if how in ("?$p", "$p"):
            known = first in (1, ORIGIN, WRAPS, SHOWN, 1049, 2004, WHOLE) if mark else first == 4
            on = (first if mark else -first) in self.modes
            self.replies.append("\x1b[%s%d;%d$y" % (mark, first, 0 if not known else 1 if on else 2))
        elif how == ">c" and first == 0:
            self.replies.append("\x1b[>1;10;0c")
        elif how == "!p":
            self.modes = self.modes - {ORIGIN, INSERTS, KEYPAD, 1} | {WRAPS, SHOWN}
            self.top, self.bottom, self.look, self.sets, self.shifted = 0, self.rows - 1, 0, (False, False), False
            return True
        elif how in ("<u", "=u", ">u"):
            self.keys(mark, first, p[1] if len(p) > 1 else 1)
            return True
        elif how == ">m" and first == 4:
            self.other_keys = min(3, p[1]) if len(p) > 1 else 0
            return True
        return how == " q"  # the form of the cursor

    def keys(self, mark, flags, how):
        """The newer ways to write keys: a program puts its flags on top of those before, takes them away again, or changes them."""
        stack = self.keyboards[self.whole]
        if mark == ">":
            stack.append(flags & 31)
            del stack[:-16]
        elif mark == "<":
            del stack[-max(1, flags):]
        else:
            now = stack.pop() if stack else 0
            stack.append((flags if how == 1 else now | flags if how == 2 else now & ~flags) & 31)

    def dress(self, numbers):
        """How the letters are drawn from here on."""
        each = iter(numbers.split(";"))
        for name in each:
            name, _, parts = name.partition(":")
            if name in ("38", "48", "58"):  # a colour, in the numbers that follow, or in this one behind colons
                parts = parts.split(":") if parts else [next(each, "")]
                if len(parts) == 1:
                    parts += [next(each, "") for _ in range({"2": 3, "5": 1}.get(parts[0], 0))]
                which = [min(255, int(n.partition(":")[0][:4] or 0)) for n in parts[1:][-3:]] + [0, 0, 0]
                at = {"38": 0, "48": BEHIND}.get(name)
                if at is not None and parts[0] in ("2", "5"):
                    colour = 2 << 24 | which[0] if parts[0] == "5" else 3 << 24 | which[0] << 16 | which[1] << 8 | which[2]
                    self.look = self.look & ~(INK << at) | colour << at
            else:
                stays, comes = DRESS.get("24" if name == "4" and parts == "0" else name, (-1, 0))
                self.look = self.look & stays | comes
        return True

    # --- what is asked of it

    def tell(self, lines=0):
        """How it stands: its rows as text, with so many [lines] over them; the numbers of those that go on in the next; for each how its letters
        are drawn, as in "6:2 1:7 5:", so many of them in this way and then so many in that; and where the cursor is: in which row, before which
        letter of it."""
        over = [line.decode("utf-8") for line in list(self.gone)[-lines:]] if lines > 0 and not self.whole else []
        text, joined = [line.rstrip("\n") for line in over], [i for i, line in enumerate(over) if not line.endswith("\n")]
        looks = [""] * len(over)
        for row in self.grid:
            letters, looked = row.letters(), []
            left = len(letters)
            for look, piece in row.runs(self.cols) if row.looks.count(0) < self.cols else ():
                looked += ["%d:%s" % (len(piece[:left]), written(look))] if left else []
                left -= len(piece[:left])
            joined += [len(text)] * row.on
            text.append(letters)
            looks.append(" ".join(looked))
        return {"text": "\n".join(text), "joined": joined, "looks": looks, "cursor": [len(over) + self.y, sum(map(len, self.grid[self.y][:self.x]))]}

    def picture(self, lines=0):
        """What draws all of this in another terminal of its size, in the language of terminals. A person's window begins with it, and to the
        next version of this program it says how things stand. What stands in that terminal goes off over its top, and as many [lines] after
        it. Behind the screen that a program has to itself is the main one."""
        over = b"".join(list(self.gone)[-lines:] if lines > 0 else []).decode("utf-8")
        out = [over[:len(over) - over.endswith("\n")].replace("\n", "\r\n"), "\r\n" * (self.rows - (not over)), self.drawn(self.main)]
        if self.whole:
            out += [self.place(self.main, *self.kept[False]), "\x1b[?1049h\x1b[0m\x1b(B\x1b)B\x0f\x1b[2J", self.drawn(self.grid)]
        out += [self.cursor()]
        out += ["\x1b[?%dh" % n for n in sorted(self.modes - SECOND - {ORIGIN, WRAPS, SHOWN, KEYPAD, WHOLE}) if n > 0]
        flags, level = self.keyboard
        out += ["\x1b=" * (KEYPAD in self.modes), "\x1b[>%du" % flags if flags else "", "\x1b[>4;%dm" % level if level else ""]
        out += ["\x1b]2;%s\x07" % self.title if self.title else "", "\x1b[?25h" if SHOWN in self.modes else "\x1b[?25l"]
        return "".join(out)

    def picture_again(self):
        """The same for a terminal that has had all of it, but has laid it out anew in a way of its own, as at another size: only what stands there. What
        the program has told it once it has still, and a link that has begun there would go on over all of this."""
        return "\x1b]8;;\x1b\\\x1b[?6l\x1b[?7h\x1b[4l\x1b[0m\x1b(B\x1b)B\x0f\x1b[r\x1b[H\x1b[J" + self.drawn(self.grid) + self.cursor()

    def cursor(self):
        """Where a program can come back to, which rows move, where the cursor is, and what becomes of letters at the end of a row or among others."""
        within = ORIGIN in self.modes
        return "".join([self.place(self.grid, *self.kept[self.whole]), "\x1b7\x1b[%d;%dr" % (self.top + 1, self.bottom + 1), "\x1b[?6h" * within,
                        self.place(self.grid, self.x, self.y, self.wrap, self.look, self.sets, self.shifted, self.top * within),
                        "\x1b[4h" * (INSERTS in self.modes), "\x1b[?7l" * (WRAPS not in self.modes)])

    def place(self, rows, x, y, wrap, look, sets, shifted, over=0):
        """The cursor there, and what the program has set for the letters that come. [over]: so many of the rows are not counted."""
        letter = ""
        if wrap:  # it is behind the last cell. Only the letter in there, once more, brings it there
            x -= rows[y][x] == ""
            letter = "\x1b(B\x0f\x1b[0;%sm%s" % (written(rows[y].looks[x]), rows[y][x])
        return "\x1b[%d;%dH%s\x1b[0;%sm\x1b(%s\x1b)%s%s" % (y + 1 - over, x + 1, letter, written(look), "B0"[sets[0]], "B0"[sets[1]], "\x0f\x0e"[shifted])

    def drawn(self, rows):
        """Each line in its place, for that terminal may take some letter to be wider or narrower; but a line that goes on in the next row does
        so by itself, for then that terminal knows it too."""
        out, came = [], False  # came: the line has come from the row before
        for y, row in enumerate(rows):
            below, end = rows[y + 1] if y + 1 < len(rows) else None, self.cols
            on = row.on and below is not None
            if on and row.looks[-1] & UNUSED and below[1] == "":
                end -= 1  # it is broken there because the next letter is a wide one
            while not on and end > came and row[end - 1] == " " and not row.looks[end - 1] & ~INK:
                end -= 1
            out.append("\x1b[%dH" % (y + 1) if end and not came else "")
            out.append("".join("\x1b[%sm%s\x1b[0m" % (written(look), letters) if look else letters for look, letters in row.runs(end)))
            came = on
        return "".join(out)

    # --- another size

    def resize(self, rows, cols):
        """A program that has a screen to itself draws it anew. On the main one the lines that the terminal has broken are put together and broken
        again at this width. What has no room goes off over the top, and comes back when there is room again."""
        if (rows, cols) == (self.rows, self.cols):
            return
        main, whole, moved, up = self.main, self.whole, 0, 0
        # The places on it that move with its letters: the cursor's, if it is there, and the one that a program keeps. One behind the last cell has a cell
        # more than there are. While another screen is shown the kept one is where the cursor comes back to.
        places = [(x + wrap, y) for x, y, wrap in [(self.x, self.y, self.wrap)] * (not whole) + [self.kept[False][:3]]]
        if cols != self.cols:
            over = self.back(rows * (cols // self.cols + 1))
            while self.gone and not self.gone[-1].endswith(b"\n"):  # to where that line begins
                over = self.back(1) + over
            main, places = flowed(over + main, cols, [(x, y + len(over)) for x, y in places])
        elif places[0][1] == self.rows - 1 and rows > self.rows:
            over = flowed(self.back(rows - self.rows), cols, [])[0]  # some may be of a time when it was wider
            main, moved = over + main, len(over)
        self.cols = cols
        gone = self.room(main, rows, places[0][1] + moved)
        self.keep_lines(gone)
        if whole:
            for row in self.grid:
                row.fit(cols)
                row.on = False
            up = len(self.room(self.grid, rows, self.y))

        def there(x, y, wrap):
            return (min(x, cols - 1), min(y, rows - 1), wrap) if y >= 0 else (0, 0, False)
        places = [there(x, y + moved - len(gone), x >= cols) for x, y in places]
        own = [there(x + wrap, y - up, wrap and x + wrap >= cols) for x, y, wrap in [(self.x, self.y, self.wrap)] * whole + [self.kept[True][:3]]]
        self.x, self.y, self.wrap = own[0] if whole else places[0]
        self.kept = [place + kept[3:] for place, kept in zip((places[-1], own[-1]), self.kept)]
        self.grid = self.grid if whole else main
        self.main, self.rows, self.top, self.bottom = main, rows, 0, rows - 1

    def back(self, n):
        """The last [n] lines that have gone off, or as many as there are, as rows again, each of its own length."""
        out = []
        while self.gone and len(out) < n:
            line = self.gone.pop().decode("utf-8")
            page = Screen(1, 2 * len(line) + 2)
            page.letters(line.rstrip("\n"))
            row = page.main[0]
            row.fit(page.x)
            row.on = not line.endswith("\n")
            out.append(row)
        return out[::-1]

    def room(self, screen, rows, y):
        """Makes a screen that high: empty rows under the cursor go first, then those at the top, which it gives back."""
        while len(screen) > max(rows, y + 1) and not "".join(screen[-1]).strip(" "):
            screen.pop()
        over = screen[:max(0, len(screen) - rows)]
        del screen[:len(over)]
        screen += [Row(" " * self.cols) for _ in range(rows - len(screen))]
        return over


def flowed(rows, cols, places):
    """The lines that stand in these rows, broken at another width, and where each of the [places] is then: (cell, row), the cell one more than there are
    if it is behind the last. The first is the cursor's: blanks before that are no end of a line."""
    out, line, looks, at, now = [], [], array("Q"), {}, list(places)  # at: the cells within the line, by which place it is
    for i, row in enumerate(rows):
        at.update({which: len(line) + x for which, (x, y) in enumerate(places) if y == i})
        end = len(row) - bool(row.on and row.looks[-1:] and row.looks[-1] & UNUSED)
        line += row[:end]
        looks += row.looks[:end]
        if row.on and i < len(rows) - 1:
            continue
        while len(line) > at.get(0, 0) and line[-1] == " " and not row.on:
            line.pop()
        start, more = 0, True
        while more:
            end = min(start + cols, len(line))
            end -= line[end:end + 1] == [""]  # a wide letter is not parted
            more = end < len(line)
            new = Row(line[start:end], looks[start:end])
            new.fit(cols)
            new.on = more or row.on  # the last of these rows can go on in one that is not among them
            if new.on and end - start < cols:
                new.looks[-1] = UNUSED
            for which in [which for which in at if at[which] < end or not more]:
                x = at.pop(which) - start
                now[which] = x if x <= end - start else min(x, cols - 1), len(out)  # one that was farther from any letter than there is room for
            out.append(new)
            start = end
        line, looks = [], array("Q")
    return out, now

# Yorahm's own session system (D254), for machines that have neither hc nor the Herdr TUI: how the program of a session is asked, and what
# stands on its terminal. Each session is a process of the one file that the app has put there (own/session.py), and listens on a socket beside
# it. It only tells facts. What they mean is said here, by the phone or the command, which are never older than what they were installed with:
# so a session that has run for weeks is understood as well as a new one.
#
# In pieces, as hc's adapter is and for the same reason: yorahm_records.py, one of its sessions; yorahm_here.py, all of them, and whether it is
# there; yorahm_acts.py, what does something.
import json
import os
import re
import select
import socket
import time


class Yorahm(System):
    name, letter = "yorahm", "y"
    FOLDER = os.path.join(HOME, ".yorahm")
    ID = re.compile(r"y\.[a-z0-9]{8}")
    KNOWN = 1  # the highest number of what a program can be asked, and tells (PROGRAM there), that is understood here
    mine = None  # the mark that the last key of this call has made

    def ask_all(self, ids, limit, **asked):
        """{id: what the program of that session says, None where there is none, NoAnswer where it says nothing in time or nothing that can be
        read}. That a session has ended is the last that its program says."""
        said, lines, until = {}, {}, time.monotonic() + limit
        try:
            folder = os.open(self.FOLDER, os.O_RDONLY)
        except (FileNotFoundError, NotADirectoryError):
            return dict.fromkeys(ids)
        except OSError as trouble:  # it is there, and nobody can look: that is no end of anything
            return {id: NoAnswer("output", str(trouble)) for id in ids}
        for id in ids:
            try:
                line = socket.socket(socket.AF_UNIX)
                line.settimeout(limit)
                line.connect("/proc/self/fd/%d/%s" % (folder, id))  # a socket's name can have 107 letters, and a folder is easily longer
                line.sendall(json.dumps(asked).encode() + b"\n")
                lines[line] = [id, b""]
            except (FileNotFoundError, ConnectionRefusedError):
                said[id] = None
            except PermissionError:  # an agent's sandbox does not even let it to the socket
                said[id] = {"no": "sandbox"}
            except OSError as trouble:
                said[id] = NoAnswer("output", str(trouble))
        os.close(folder)
        while lines:
            ready = select.select(list(lines), [], [], max(0, until - time.monotonic()))[0]
            for line in ready or list(lines):
                try:
                    more = line.recv(1 << 20) if ready else b""
                except OSError:
                    more = b""
                lines[line][1] += more
                if more and not more.endswith(b"\n"):
                    continue
                id, data = lines.pop(line)
                line.close()
                try:
                    said[id] = json.loads(data.decode("utf-8"))
                    if not isinstance(said[id], dict):
                        raise ValueError
                except ValueError:  # one that has just ended has closed its line without a word
                    ended = ready and not os.path.exists(os.path.join(self.FOLDER, id))
                    said[id] = None if ended else NoAnswer("output" if ready else "timeout")
        return said

    def ask(self, id, limit, **asked):
        """What the program of one session says, or its no."""
        return self.answer(self.ask_all([id], limit, **asked)[id] if self.ID.fullmatch(id) else None, asked["do"])

    def answer(self, said, do):
        if isinstance(said, NoAnswer):
            raise said
        kind = "gone" if said is None else said.get("no")
        if kind == "sandbox":
            return no("cannot", "this is asked from inside of a sandbox", said=kind)
        if kind in ("gone", "changed", "cannot"):
            return no(kind, (said or {}).get("why") or "")
        if kind or not isinstance(said.get("program"), int):  # full: some of what was to be typed can be in
            raise NoAnswer("unconfirmed" if kind == "full" else "output", kind)
        if do not in ("get", "end") and not self.known(said):
            return no("cannot", "a newer Yorahm has begun this session")
        return said, True

    def known(self, said):
        return said.get("program") in range(1, self.KNOWN + 1)

    def read(self, id, lines=0):
        """Whole lines: one that the terminal itself has broken is one again. ours: nobody has typed there since the last key of this call."""
        told, ok = self.ask(id, self.LOOK, do="read", lines=lines)
        if not ok:
            return told, ok
        try:
            text, solid, rows = "", "", list(zip(told["text"].split("\n"), told["looks"]))
            for i, (row, looks) in enumerate(rows):
                pieces, at, words = [each.partition(":")[::2] for each in looks.split()], 0, ""  # (how many letters, how they are drawn)
                for k, (n, look) in enumerate(pieces):
                    letters, at = row[at:at + int(n)], at + int(n)
                    # A suggestion is grey, but for its first letter: on that stands the cursor.
                    under = re.match("(?:[1-5];)*7(?:;|$)", look) and self.grey(pieces[k + 1][1] if pieces[k + 1:] else "")
                    words += " " * len(letters) if self.grey(look) or under else letters
                goes_on = i in told["joined"] or i + 1 == len(rows)
                text, solid = text + row + "\n" * (not goes_on), solid + words + row[at:] + "\n" * (not goes_on)
            return {"text": self.trimmed(text), "solid": self.trimmed(solid), "mark": self.mark(told),
                    "ours": not told["typed"] or told["typed"][1] == self.mine}, True
        except (KeyError, TypeError, ValueError, AttributeError):
            raise NoAnswer("output")

    @staticmethod
    def grey(look):
        return re.match("(?:1;)?2(?:;|$)", look)

    @staticmethod
    def trimmed(text):
        return "\n".join(row.rstrip() for row in text.split("\n"))

    def mark(self, told):
        """How it stood: the program's own number for that, which holds as long as nothing is drawn, said or typed there, and how it takes pastes, the
        arrows, esc and ctrl, which cannot change without it. What somebody else has typed a moment ago can be in and not be drawn yet: the mark
        of such a look never holds."""
        ago, by = told["typed"] or (1000, None)
        number = -1 if ago < 300 and by != self.mine else told["mark"]
        return "%d.%d%d%d" % (number, 2004 in told["modes"], 1 in told["modes"], told["keyboard"][0] & 1)

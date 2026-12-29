# Typing a command into a shell once it waits at its prompt, and Enter once the command stands on that line.
# Shared by the phone's launch/restart helpers (hc/launch.py) and Yorahm's own system (system/own/words.py, again.py, command.py).
import os
import re
import termios
import time

PROMPTS = ("$", "#", ">", "%", "\u276f", "\u279c", "\u03bb")  # how the prompt of a shell ends
ASKS = ("?", ":")  # and how a question does: one with line editing reads as a prompt would
AROUND = ("tmux", "screen", "zellij")  # a start file can open one of these, whose shell nobody sees from outside


class No(Exception):
    """A no of whatever was asked, on its way up."""
    pass  # the words over this stay at home


def done(answer):
    """What came of a call, if it did as asked."""
    if not answer[1]:
        raise No(answer[0]["error"])
    return answer[0]


def bare(text):
    return "".join(text.split())


def went(answer, end=float("inf")):
    """Whether it went in: it stood as it was looked at. Any other no is the end of it, and so is that one once the time is up."""
    if not answer[1] and (answer[0]["error"]["kind"] != "changed" or time.monotonic() > end):
        raise No(answer[0]["error"])
    return answer[1]


class ShellLook:
    """A terminal as seen for typing a shell command: text, optional mark/ours, foreground program, and whether a shell is in front."""

    def __init__(self, id):
        shown, self.now = done(system.read(id)), done(system.get(id))
        self.text = shown["text"]
        self.mark = shown.get("mark")
        self.ours = shown.get("ours", True)
        self.front = self.now.get("foreground") or {}
        self.agent = "shell" if not agent_of(self.now) and self.front.get("name") in SHELLS else None
        self.around = not self.agent and str(self.front.get("name")).split(":")[0].lower() in AROUND

    def ends(self):
        return self.text.rstrip()[-1:]

    def shows(self, words):
        """These words stand on the line that takes them, not somewhere over it: at the foot, where a prompt can have more behind or under it. One that
        has the whole terminal can have them anywhere."""
        rows = self.text.rstrip().split("\n")
        return bare(words)[-300:] in bare("\n".join(rows if self.around else rows[-(len(words) // 40 + 4):]))


def at_prompt(look, rest, stands=None):
    """The shell in front waits for a command: it has its terminal to itself, and reads letter by letter. A question of its start files does not. dash
    never does: there it is what a prompt looks like, once nothing new has come for a second ([rest])."""
    pid = look.front.get("pid")
    if look.front.get("name") in ("dash", "sh"):
        return rest > 1 and (look.ends() in PROMPTS or rest > 2 and look.ends() not in ASKS)
    if not pid:
        return bool(look.text.strip()) and (bool(stands) or look.ends() in PROMPTS)
    stat = stat_of(pid)
    try:
        file = os.open("/proc/%d/fd/0" % pid, os.O_RDWR | os.O_NOCTTY | os.O_NONBLOCK)
        try:
            return bool(stat) and stat[2] == stat[3] and not termios.tcgetattr(file)[3] & termios.ICANON
        finally:
            os.close(file)
    except (OSError, termios.error):
        return False


def quoted(word, shell):
    """A word as this shell takes it for one, whatever is in it. None for a shell that nobody here knows, if it is one of any moment."""
    if re.fullmatch("[A-Za-z0-9_./:-][A-Za-z0-9_@%+=:,./-]*", word):
        return word
    if shell not in SHELLS and re.search(r"['\\!\n\t]", word):
        return None
    return "'%s'" % (word.replace("\\", "\\\\").replace("'", "\\'") if shell == "fish" else word.replace("'", "'\\''"))


def goes_to(front, folder):
    """What a command needs in front of it, so that it runs in this folder: a start file can have gone to another. None if nobody knows how to write it."""
    pid = front.get("pid")
    if not folder or not pid:
        return ""
    try:
        if os.path.realpath(folder) == os.readlink("/proc/%d/cwd" % pid):
            return ""
    except OSError:
        return ""
    way = quoted(folder, front.get("name", ""))
    return way and "cd %s && " % way


def clear(look, alone):
    """Nothing stands at the prompt of a new shell: nobody has typed there yet, or the prompt has nothing behind it. [alone]: it is so new that nobody can
    have typed there, for a system that does not know who types. People have prompts that end in any sign, but for those of a question."""
    return look.ends() in PROMPTS or (look.mark is not None and look.ours or alone) and look.ends() not in ASKS


def run(id, words, folder=None, limit=12, still=None, new=False, only=None):
    """Types a command into a new session as soon as its shell waits for one, and Enter once it stands on that line: a start file that asks something
    would have the first letters. [words]: its words, or a whole line as somebody has written it. [folder]: where it is to run. {typed}: False if it did
    not come to that; then nothing of it stands there, or {left} says that it does, for somebody else has typed there by then. [still]: is asked last of all
    before Enter, and may raise what it finds. [new]: this session has just been made. [only]: the shell that it is for, by its number."""
    end, before, since, stands, was = time.monotonic() + limit, None, time.monotonic(), None, None

    def same(look, good):
        """Asked right before a key, where no mark of the terminal's tells that it is as it was."""
        def ask():
            fresh = ShellLook(id)
            return (fresh.agent, fresh.front.get("pid")) == (look.agent, look.front.get("pid")) and good(fresh)
        return None if look.mark is not None else ask
    while time.monotonic() < end:
        look = ShellLook(id)
        if only and look.front.get("pid") != only:
            raise No({"kind": "changed", "message": "another program is in front there by now"})
        if look.text != before:
            before, since = look.text, time.monotonic()
        rest = time.monotonic() - since
        if not stands and rest > 5 and look.agent == "shell" and look.ends() in ASKS:
            break  # it asks, and whoever has tapped does not have to wait to hear of it
        ready = look.agent == "shell" and (at_prompt(look, rest, stands) or stands and rest > 1) or new and look.around and rest > 2
        # A shell reads letter by letter a moment before its prompt stands there, with which it says how it takes a paste.
        if ready and (look.text.strip() or rest > 3):
            if stands and look.ours and look.shows(stands):
                check = still if look.mark is not None else same(look, lambda fresh: fresh.shows(stands) and (still() if still else True))
                if went(system.keys(id, ["enter"], look.mark, check)):
                    return {"typed": True}, True
            elif stands and look.mark is None and look.text != was and rest > 1:
                return {"typed": False, "left": True}, True  # something else stands there, and nobody knows whose it is
            elif not stands and (look.around or clear(look, new and rest > 1)) or stands and look.ours and rest > 1:
                if stands and look.mark is not None:
                    system.keys(id, ["ctrl+u"], look.mark)
                line = [goes_to(look.front, folder) if look.agent else ""] + ([words] if isinstance(words, str) else [quoted(word, look.front["name"]) for word in words])
                if None in line:
                    return no("cannot", "nobody here knows how %s takes quotes and line breaks: put the task into a file, and name that" % look.front["name"])
                # A blank keeps it out of the shell's history, where that is set so. In hc's sessions people go back to it with the arrow up.
                line = ("" if look.mark is None else " ") + line[0] + " ".join(line[1:])
                said, ok = system.paste(id, line, look.mark, same(look, lambda fresh: fresh.text == look.text))
                if not ok and said["error"]["kind"] == "cannot":
                    if rest > 1:
                        return no("cannot", "this shell takes one line at a time: put the task into a file, and name that")
                elif went((said, ok)):
                    stands, was, since = line, look.text, time.monotonic()
        time.sleep(0.02)
    while stands:
        look = ShellLook(id)
        if not look.ours or look.agent != "shell" or time.monotonic() > end + 2 or look.mark is None and not look.shows(stands):
            return {"typed": False, "left": True}, True
        stands = not system.keys(id, ["ctrl+u"], look.mark, same(look, lambda fresh: fresh.shows(stands)))[1] and stands
    return {"typed": False}, True

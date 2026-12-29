# What the phone does to a session. Runs on the machine that hosts the session; the app sends it over SSH on every call like
# transcript.py (D17·D18·D23·D25·D98). Text a person typed arrives base64-encoded and reaches hc as one argv element —
# never through a shell. Python 3.6+ standard library only.
#
# A command goes out with only the files it needs, joined in this order: common.py, system.py and the session system's adapter with
# programs.py in it, replies.py, this one, those that its own file leans on, its own, entry.py (ActionCommands says which,
# CommandPartsTest finds a name that is missing). A terminal is read every second or two, and what is sent for that costs time on the way.
# Comments and docstrings stay at home.
# By hand: cat hc/common.py system/system.py system/hc.py hc/replies.py hc/session.py hc/claude_screen.py hc/entry.py | python3 - read t5
#
# One output line: {"sct":"done","ok":true|false,"why":…,"address":…,"hc":<hc's JSON>}
import base64

# The commands by name, and what each does with its words: every file adds its own.
MODES = {}
system = this_system()
system.LOOK = 30  # somebody has tapped, and would sooner wait than tap again


def text(arg):
    return base64.b64decode(arg).decode("utf-8")


def screen_and_record(terminal):
    """(what stands on a terminal, the record of it), for all that is typed or pressed there next. None once it has said why one of
    them is not to be had: without them nobody knows which program has the keys, or whether it asks something. The screen comes first,
    because a dialog is reported before it is drawn: the record is then never the older of the two."""
    screen, ok = system.read(terminal)
    now, ok = system.get(terminal) if ok else (screen, False)
    return (screen["text"], now) if ok else emit(False, why(now))


def screen_lines(screen):
    return [line.rstrip() for line in screen.split("\n")]

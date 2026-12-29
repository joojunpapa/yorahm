# What claude.py, codex.py and agy.py have in common: each finds out which conversation the agent in front of a terminal is in. And what the
# last two have: they read a page of its record, one JSON object a line. On 「empty」 the phone drops the conversation that it shows, on
# 「unavailable」 it keeps it.
import hashlib
import json
import os
import subprocess

RECENT_BYTES = 262144
# The commands by name, and what each does with its words: every file adds its own.
COMMANDS = {}
system = this_system()


def main(args):
    try:
        COMMANDS[args[0]](args)
    except (OSError, LookupError, ValueError, subprocess.SubprocessError, NoAnswer):
        say({"state": "unavailable"})


def state_of(terminal):
    """The record of a terminal, an empty one where the system says no."""
    reply, ok = system.get(terminal)
    return reply if ok else {}


def program_of(state, agent):
    """The program in front of a terminal, by the record of that; an empty one unless it is this agent itself. What has started it, or
    brings it here from another machine, has not got the agent's files."""
    program = state.get("foreground") or {}
    pid = program.get("pid")
    return program if program.get("name") == agent and isinstance(pid, int) and pid > 0 else {}


def tells_who(state):
    """Whether a record says who is in front of its terminal: a program, or nobody, as in a session that has ended. What it leaves out nobody
    knows: hc cannot tell between two programs, or of one that hides itself."""
    front = state.get("foreground", {})
    return state.get("state") != "live" or front is None or isinstance(front.get("pid"), int)


def agent_at(terminal, agent):
    """(the record of a terminal, the program in front of it) for a page of this agent's, None once it has said why there is no page:
    「empty」 where that record has another program there or none. Without a record, whatever is said instead, nobody knows."""
    state, ok = system.get(terminal)
    program = program_of(state, agent) if ok else {}
    return (state, program) if program else say({"state": "empty" if ok and tells_who(state) else "unavailable"})


def digest(parts):
    return hashlib.sha256(json.dumps(parts, sort_keys=True).encode()).hexdigest()


def say_page(path, identity, known, start, end, rows_of, **more):
    """The lines of a record from [start] on; the last ones before [end] where that is below 0, or where the phone knows another
    conversation than this one. [rows_of] says what it gets of a line."""
    recent = start < 0 or known != identity
    with path.open("rb") as stream:
        size = os.fstat(stream.fileno()).st_size
        if start > size:
            recent = True
        stop = min(end, size) if end >= 0 and known == identity else size
        # Even a busy or exceptionally large turn has bounded SSH output. A later read resumes at the next line.
        if recent:
            start = max(0, stop - RECENT_BYTES)
        stream.seek(start)
        if recent and start:
            stream.seek(start - 1)
            if stream.read(1) != b"\n":
                stream.readline()
        begin = stream.tell()
        page = {"state": "ready", **more, "id": identity}
        if end >= 0 and recent and start > 0 and begin >= stop:
            return say({**page, "from": start, "to": stop, "rows": []})
        rows = []
        while stream.tell() < min(stop, begin + RECENT_BYTES):
            offset = stream.tell()
            raw = stream.readline()
            if not raw.endswith(b"\n"):
                stream.seek(offset)
                break
            try:
                rows += [dict(row, offset=offset) for row in rows_of(json.loads(raw))]
            except (ValueError, KeyError, TypeError, AttributeError, RecursionError):
                continue
        say({**page, "from": begin, "to": stream.tell(), "reset": recent and end < 0, "rows": rows})

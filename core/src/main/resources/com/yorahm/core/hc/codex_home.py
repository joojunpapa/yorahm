# Which conversations a Codex writes: for the request that it makes (agent_front.py) and for the talk on the phone (codex.py). It has the
# records of them open. One that gets a secret from its terminal (OSC7577_TOKEN: seen with hc 0.1.23, Codex from 0.177.3 on) hides that,
# and its variables, from every other program (2026-12-23). It holds a lock on each conversation all the same, and whose locks there are
# the system tells everyone.
import glob
import os
import re
from pathlib import Path


def home_of(pid=None):
    """Where Codex's process [pid] keeps its things, or one that is started here would."""
    def home(env):
        path = Path(env.get("CODEX_HOME") or "")
        return path if path.is_absolute() else Path.home() / ".codex"
    try:
        return home(process_env(pid) if pid else os.environ)
    except PermissionError:
        pass
    # Beside the login's and the usual one, what started it and what it has started can say which homes there are. Its own is the one
    # where it holds a lock.
    homes = [home(os.environ), home({})]
    for each in [(stat_of(pid) or "--")[1]] + b" ".join(map(slurp, glob.glob("/proc/%s/task/*/children" % pid))).decode().split():
        try:
            homes.append(home(process_env(each)))
        except OSError:
            continue
    # Someone who keeps it elsewhere often has a link to it in the usual place: that is one home, with two names.
    own = {each.resolve() for each in homes if written(pid, each)}
    if not own and locked(pid):
        # Where the shell's settings or a script have named its home, none of those knows the name before it has run a tool. What it
        # holds a lock on lies in there (2026-12-24: the first answer of a new talk did not come to the phone).
        own = {each.parent.resolve() for deep in ("*", "*/*") for each in Path.home().glob(deep + "/thread-writer-locks") if written(pid, each.parent)}
    if len(own) > 1:
        raise ValueError("more than one home")
    return own.pop() if own else homes[0]


def locked(pid):
    """The files, by their numbers, that process [pid] holds a lock on."""
    with open("/proc/locks") as f:
        return {line.split()[5].rsplit(":", 1)[1] for line in f if re.match(r"\d+: FLOCK +\w+ +WRITE +%s " % pid, line)}


def written(pid, home):
    """The conversations that Codex's process [pid] writes in this home."""
    held = locked(pid)
    return [lock.stem for lock in (home / "thread-writer-locks").glob("*.lock") if str(lock.stat().st_ino) in held]

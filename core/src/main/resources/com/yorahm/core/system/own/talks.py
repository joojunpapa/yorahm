# Which conversation stands in front of a session, kept with it as a label for the day when it is cut off: its program has the labels in its note.
# Behind the adapter, hc/claude_home.py, hc/codex_home.py and hc/agent_front.py.
import glob
import json
import os
import re

CODEX_ID = re.compile(r"/rollout-.*-([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\.jsonl$")
AGY_ID = re.compile(r"/(?:conversations|presence)/([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\.(?:db|lock)")


def talk_of(now):
    """(whose, its id, the folder in which it is, the file of its record) of the conversation in front of a session. None where there is none, or nobody
    can tell."""
    agent, pid = agent_of(now), (now.get("foreground") or {}).get("pid")
    try:
        if agent == "claude":
            told = session_of(pid, bool(now.get("status"))) or {}
            return ("claude-code", told["sessionId"], told.get("cwd"), transcript(told["sessionId"])) if told.get("sessionId") else None
        if agent == "codex":
            for path in sorted(codex_records(pid)):
                with open(path, "rb") as f:
                    told = json.loads(f.readline().decode("utf-8"))["payload"]
                if isinstance(told.get("source"), str) and told.get("thread_source") in (None, "user"):  # no helper's, and no side talk
                    return "codex", CODEX_ID.search(path).group(1), told.get("cwd"), path
        if agent == "agy":
            found = agy_talks(pid)
            return ("antigravity", found.pop(), os.readlink("/proc/%d/cwd" % pid), None) if len(found) == 1 else None
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        pass
    return None


def agy_talks(pid):
    """The conversations that this Antigravity has open."""
    return set(AGY_ID.findall("\n".join(line.partition(" ")[2] for line in (files_of(pid) or "").splitlines())))


def agents():
    """The numbers of all agents' programs that run here."""
    return [int(pid) for pid in filter(str.isdigit, os.listdir("/proc")) if (stat_of(pid) or [None])[0] in AGENTS]


def remember(now):
    """Keeps the conversation of a session with it, given its record."""
    try:
        talk, label = talk_of(now), now.get("labels", {}).get(system.TALK)
        kept = "%s %s %s" % (talk[0], talk[1], talk[2] if talk[2] and len(talk[2]) < 900 else "") if talk else None  # a label has 1000 letters
        if kept and label != kept:
            system.label(now["address"], system.TALK, kept)
        elif label and now.get("status", 0) is None and not any(os.getsid(pid) == os.getsid(now["foreground"]["pid"]) for pid in agents()):
            told, ok = system.ask(now["address"], system.LOOK, do="get")
            if ok and told["words"]:  # its agent has ended: only a shell is left to open. If nobody has said a word there it never came up, and is still to come
                system.label(now["address"], system.TALK, None)
    except (NoAnswer, OSError, KeyError, TypeError):  # it is for another day
        pass


if "system" in globals():
    type(system).stopped = lambda self, now: remember(now)  # it is done at each stop while the phone listens

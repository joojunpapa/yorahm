# How a key gets in while someone may be typing at the terminal, or on another phone: the wait for them, a look at what stands there then, one more
# right before the key. Seen before that wait it is old news by the time it goes in: 1 for one command allowed the next one, an answer to a question
# turned auto mode on for a command (measured). hc presses nothing until nobody has typed for 3 s, and does not look again then: hc_acts.py tells
# by the time that it took.
import errno
import socket
import time
from contextlib import contextmanager


@contextmanager
def held(terminal, kind="key"):
    """Whether this one has the terminal (or machine, for launch) for itself: two phones must not look at it and type over each other's work. An abstract socket leaves
    nothing behind."""
    address = "\0yorahm.%s.%d.%s" % (kind, os.getuid(), ids(" ".join((os.path.realpath(HOME), system.name if terminal else "", terminal)), "")[:16])
    until = time.monotonic() + 10
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as lock:
        free = None
        while free is None:
            try:
                lock.bind(address)
                free = True
            except OSError as trouble:
                if trouble.errno != errno.EADDRINUSE:
                    raise
                if time.monotonic() >= until:
                    free = False
                else:
                    time.sleep(0.025)
        yield free


def hand(terminal, action, *args):
    with held(terminal) as free:
        return action(terminal, *args) if free else emit(False, "busy")


def quiet(terminal):
    return tried(system.quiet, terminal)


def settled(terminal, look):
    reply, ok = quiet(terminal)
    return look() if ok else emit(False, why(reply), hc=reply)


def key_matches(now):
    target = getattr(system, "key_target", {})
    if not target:
        return True
    front = now.get("foreground") or {}
    return all(target.get(name) in (None, value) for name, value in
               (("name", front.get("name")), ("pid", front.get("pid")), ("start", key_owner(now)[2]),
                ("conversation", key_talk(now)[1])))


def key_view(terminal, report=True):
    """Read in this order because an agent can report its next request before drawing it."""
    screen, ok = system.read(terminal)
    now, ok = system.get(terminal) if ok else (screen, False)
    if not ok:
        return emit(False, why(now)) if report else None
    if not key_matches(now):
        return emit(False, "changed") if report else None
    return screen, now


def key_owner(now):
    front = now.get("foreground") or {}
    pid = front.get("pid")
    stamp = (stat_of(pid) or (None,) * 5)[4] if pid else None
    return front.get("name"), pid, stamp, now.get("created_ms")


def key_stop(now):
    """Which request waits, if one does. What an agent says of itself besides goes on while a menu of its own stands there."""
    status = now.get("status") or {}
    waits = status.get("state") == "blocked"
    return (now.get("state"), waits) + ((now.get("turn"), status.get("kind"), status.get("msg"), status.get("id")) if waits else ())


def key_talk(now):
    conversation = now.get("conversation") or {}
    agent = agent_of(now)
    pid = (now.get("foreground") or {}).get("pid")
    identity = conversation.get("id")
    claude_session = globals().get("session_of")
    codex_paths = globals().get("codex_records")
    if not identity and pid and agent == "claude" and claude_session:
        identity = (claude_session(pid) or {}).get("sessionId")
    elif not identity and pid and agent in ("codex", "agy"):
        if agent == "codex" and codex_paths:
            paths = " ".join(codex_paths(pid))
            pattern = r"rollout-.*?-([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\.jsonl"
        elif agent == "agy":
            paths = files_of(pid) or ""
            pattern = r"/(?:conversations|presence)/([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\.(?:db|lock)"
        else:
            paths, pattern = "", r"(.)"
        found = set(re.findall(pattern, paths))
        identity = found.pop() if len(found) == 1 else None
    return agent, identity, (now.get("labels") or {}).get("yorahm.conversation")


def observe_key(terminal, before):
    """Wait for a redraw without making a successful key depend on a second reply from the session."""
    until, old = time.monotonic() + 0.5, system.LOOK
    try:
        while time.monotonic() < until:
            system.LOOK = min(old, max(0.001, until - time.monotonic()))
            screen, ok = tried(system.read, terminal)
            if not ok or screen["text"] != before:
                break
            time.sleep(min(0.025, max(0, until - time.monotonic())))
    finally:
        system.LOOK = old


def press(terminal, names, seen, accept=None, wait=True, report=True):
    """Use the adapter's mark where available and check again next to the write. Accept can compare a moving screen by meaning."""
    screen, now = seen
    owner, talk = key_owner(now), key_talk(now)

    def still():
        fresh = key_view(terminal, report=False)
        if fresh is None:
            return False
        drawn, record = fresh
        return (owner == key_owner(record) and talk == key_talk(record)
                and (accept(fresh) if accept else key_stop(now) == key_stop(record) and screen["text"] == drawn["text"]))

    reply, ok = tried(system.keys, terminal, names, screen.get("mark"), still)
    if not ok:
        return emit(False, why(reply), hc=reply) if report else None
    if wait:
        observe_key(terminal, screen["text"])
    return reply


# These two pick or tick what the cursor is on: for them the terminal has to stand just as the phone shows it. For the
# other keys it is enough that it is the same dialog, or some menu — several can be tapped before the phone reads again.
PICKS = ("enter", "space")

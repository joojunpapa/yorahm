# What goes on in a session system that has no stream of its own, told for as long as the phone listens: its sessions are listed once a second,
# and what has changed since is one line of JSON for each. It goes behind the system's adapter.
#
#   {"system":"herdr","version":"0.9.5","can":["read"],"running":true,"terminals":[...]}   all of them: first, and when it stops or runs again
#   {"session":{...}}                one that is new or has changed, whole: a state never comes without the number of its stop
#   {"removed":"h.term_1"}           one that has left the list
#
# all: everything that is told of them. back: only what may ring or take an alert away. The app is closed then, and each line wakes the phone.
#
# While the phone takes nothing this waits, and goes on with how it stands then. It ends when the system gives no answer: no list is an empty one
# unless the system has said so. The phone begins it again after a while.
import sys
import time

TICK = 1


def state_of(session):
    """Its word for what the agent does: unknown where nobody knows, None without an agent. An answer is one whether work goes on behind it or not."""
    status = session.get("status", {})
    state = None if status is None else status.get("state", "unknown")
    return "done" if state == "background" else state


def matters(now, last):
    """Whether a phone that was told [last] of a session has to hear of this at once: it has ended, does something else, or has stopped once more.
    That nobody knows just now what it does is no news. What was known holds until something else is."""
    state = state_of(now)
    if now["state"] != last["state"]:
        return True
    if state == state_of(last):
        return state in ("blocked", "done") and (now.get("turn") or 0) > (last.get("turn") or 0)
    return state != "unknown"


def sessions_of(system):
    """By their addresses."""
    return {each["address"]: each for each in system.list()[0]["terminals"]}


def listen(system, back):
    runs, told = None, {}
    while True:
        begun, now = time.monotonic(), sessions_of(system)
        if not (now and runs):  # without any it may be that it does not run
            about, ok = system.here()
            if not ok:
                if about["error"]["kind"] != "not_here":
                    raise NoAnswer(about["error"]["kind"])  # no is not none
                about = {"running": False}  # taken off the machine meanwhile
            if about["running"] != runs:
                runs = about["running"]
                now = sessions_of(system) if runs else {}  # the list from before it ran was none
                told = dict(now)
                say(dict(about, system=system.name, can=system.can, terminals=list(now.values())), ensure_ascii=False)
        for each, session in now.items():
            last = told.get(each)
            if last is None or (matters(session, last) if back else session != last):
                say({"session": session}, ensure_ascii=False)
                told[each] = session
                if hasattr(system, "stopped") and state_of(session) in ("blocked", "done", "idle"):  # it wants to know that (own/talks.py)
                    system.stopped(session)
        for each in [each for each in told if each not in now]:
            say({"removed": each})
            del told[each]
        time.sleep(max(0, begun + TICK - time.monotonic()))


if __name__ == "__main__":
    try:
        listen(this_system(), sys.argv[-1] == "back")
    except NoAnswer:
        sys.exit(1)

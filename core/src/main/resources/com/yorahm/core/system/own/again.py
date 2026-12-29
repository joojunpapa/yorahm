# Opening a session again that was cut off, as by a restart of the machine. Behind talks.py and words.py. Nothing opens by itself: an agent that goes
# on on its own would use the person's plan without her knowing.
#
#   own_again <session>               opens it under a new id, which comes back as its address, with its conversation where that is known (typed)
import os
import re

RESUME = {"claude-code": ["claude", "--resume"], "codex": ["codex", "--no-daemon", "resume"], "antigravity": ["agy", "--no-server", "--conversation"]}
WAS = "yorahm.was"  # the label with the ids that a session had before: its children know those


def open_already(app, talk):
    """A conversation is open in some program: Claude Code would open it once more, and both write into it."""
    if app == "claude-code":
        return any((session_file(pid) or {}).get("sessionId") == talk for pid in agents())
    if app == "antigravity":
        return any(talk in agy_talks(pid) for pid in agents())
    return app == "codex" and any(CODEX_ID.search(path).group(1) == talk for pid in agents() for path in codex_records(pid))


def another_first(id, talk):
    """Two sessions that were cut off can have had one conversation, and be opened in one moment: whether the other one was first. Each of the two is there
    before it asks this, so not both can think so."""
    began = lambda each: (each.get("created_ms") or 0, each["address"])
    same = [each for each in done(system.list())["terminals"] if each["state"] == "live" and each.get("labels", {}).get(system.TALK, "").split(" ")[:2] == talk]
    own = next((began(each) for each in same if each["address"] == id), None)
    return own is not None and any(own[0] - 30000 < began(each)[0] and began(each) < own for each in same)


def again(id):
    """Opens a session that was cut off once more: a new one with its name, its place beside another, and its conversation, where that is known;
    else only its folder. Without a prompt, and by the person's own defaults. The old one leaves the list."""
    old, ok = system.get(id)
    if not ok or old["state"] == "live":
        return no("live") if ok else (old, ok)
    labels = dict(old.get("labels") or {})
    app, talk, folder = (labels.get(system.TALK, "").split(" ", 2) + ["", "", ""])[:3]
    if talk and open_already(app, talk):
        return no("exists", "that conversation is open already in another terminal")
    note = system.kept(id)
    try:
        os.rename(note, note + ".new")  # two can ask for it in one moment, and only one of them gets it
    except FileNotFoundError:
        return no("gone")
    opened, new = False, {}
    try:
        folder = next((each for each in (folder, old.get("cwd"), HOME) if each and os.path.isdir(each)), "/")
        labels[WAS] = " ".join(([id] + labels.get(WAS, "").split())[:20])
        for _ in range(9):
            new, ok = system.begin(free_name(old.get("name") or os.path.basename(folder)), folder, parent=old.get("parent"), labels=labels)
            if ok or new["error"]["kind"] != "exists":  # somebody else has just taken that name
                break
        opened = ok and not (talk and another_first(new["address"], [app, talk]))
    finally:
        if not opened:  # however it has come to that: else nobody would hear of it again
            os.rename(note + ".new", note)
            if new.get("address"):
                tried(system.kill, new["address"])
    if not opened:
        return no("exists", "that conversation is just being opened in another session") if ok else (new, ok)
    system.drop(id)
    try:
        new["typed"] = bool(app in RESUME and re.fullmatch(r"[\w-]+", talk) and run(new["address"], RESUME[app] + [talk], folder)[0].get("typed"))
    except No:  # it has ended already
        new["typed"] = False
    return new, ok


def free_name(name):
    """A name that no session has: this one, or with a number behind it. What a name cannot have in it is left out."""
    name = re.sub(r"[^\w .-]", "", name).strip(" .-")[:36]
    name = name if system.NAME.fullmatch(name) else "shell"
    taken = {str(each.get("name")).lower() for each in done(system.list())["terminals"] if each["state"] == "live"}
    return next(each for each in [name] + ["%s-%d" % (name, i) for i in range(2, 1000)] if each.lower() not in taken)


def own_again(id):
    reply, ok = again(id)
    emit(ok, None if ok else why(reply), **(reply if ok else {"message": reply["error"]["message"]}))


MODES.update({"own_again": lambda args: own_again(args[1])})

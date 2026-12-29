# Puts Yorahm's own system on a machine, brings it up to date, and takes it away. The app sends this when the person has asked for it, and only
# there: it writes nothing without that. Behind the adapters of the other systems, for whether they are there, and of this one.
#
#   own_look                          what is there: {python, others: systems that keep sessions already, version: of ours, free: nothing of somebody
#                                     else's is in its places, command: linked, free, taken or nowhere (~/.local/bin is not there), runs: a file there
#                                     can be run as it is, ends: sessions end with the last login, lingers, answer: what was said to that, sessions,
#                                     unreachable: those that run though their folder is gone, or what they listen on}
#   own_install                       < zlib: the program
#                                     puts it there, or a newer one in its place, once that has shown that it can hold a session here
#   own_renew [id ...]                sessions that run go on as the program that is there now
#   own_linger <on|off|no>            the account's programs outlive its logins, or not any more; no: the person leaves it as it is
#   own_remove [off] [checked <version|-> <id ...>]
#                                     ends all of its sessions and takes away all that it has put there; off: lingering too, where it is Yorahm's;
#                                     checked: but nothing if there is another version by now, or a session that runs and is not among these
#
# What the system itself refuses is a no as any other: system, and in message what it was.
import shutil
import sys
import time
import zlib

MARK = b"# This file is Yorahm's."  # its second line
OURS = re.compile(r"lock|lingering|limits\.[A-Za-z0-9._-]+|y\.[a-z0-9]{8}(\.json(\.new)?)?")  # all else that is there but for the program and a trial
PROGRAM, LINK = os.path.join(system.FOLDER, "yorahm.py"), os.path.join(HOME, ".local/bin/yorahm")


def in_own_session():
    """This is asked from inside of one of its sessions: an agent there would loosen its own limits (D282). All between it and that session's program is of
    this account, so it can be read. What cannot be is somebody else's, like the server of a login on a machine that hides those: nothing of ours is over
    that. No wall, the account is the same."""
    if os.environ.get("YORAHM_SESSION"):
        return True
    pid, seen = os.getpid(), set()
    while pid > 1 and pid not in seen:
        seen.add(pid)
        try:
            if os.stat("/proc/%d" % pid).st_uid != os.getuid():
                return False
        except OSError:
            return False
        parts = slurp("/proc/%d/cmdline" % pid).decode("utf-8", "replace").split("\0")
        if "hold" in parts and any(os.path.basename(part) == "yorahm.py" for part in parts):
            return True
        stat = stat_of(pid)
        if not stat:
            return True  # it is ours and cannot be read
        pid = int(stat[1])
    return False


def tui():
    """The Herdr TUI is here: a server of it listens, or its folder and its program are there. One that was removed leaves its folder behind."""
    for line in slurp("/proc/net/unix").decode("utf-8", "replace").splitlines():
        path = line.split(None, 7)[-1]
        try:
            if path.endswith("/herdr.sock") and os.stat(path).st_uid == os.getuid():
                return True
        except OSError:
            continue
    folder = os.path.join(os.environ.get("XDG_CONFIG_HOME") or os.path.join(HOME, ".config"), "herdr")
    return os.path.isdir(folder) and bool(shutil.which("herdr") or os.path.exists(os.path.join(HOME, ".local/bin/herdr")))


def others():
    """The systems that keep sessions here already. One that is there and gives no answer is there."""
    found = ["herdr"] * tui()
    for each in map(this_system, System.__subclasses__()):
        try:
            found += [each.name] * (each.name != system.name and each.here()[1])
        except NoAnswer:
            found.append(each.name)
    return found


def version_of(program):
    found = re.search(rb'^VERSION, PROGRAM = "([0-9.]+)"', program, re.M)
    return found.group(1).decode() if found and MARK in program[:300] else None


def newer(a, b):
    return [int(each) for each in a.split(".")] > [int(each) for each in b.split(".")]


def ours():
    """Whether its folder and its file are its own, or not there yet: nothing of somebody else's is written over. A file with nothing in it, or that cannot
    be read, is its own if that shows by what is beside it."""
    folder, there = system.FOLDER, slurp(PROGRAM)
    if not os.path.lexists(folder):
        return True
    if not os.path.isdir(folder) or os.path.islink(folder) or os.stat(folder).st_uid != os.getuid():
        return False
    return not os.path.lexists(PROGRAM) or MARK in there[:300] or not there and any(OURS.fullmatch(each) for each in os.listdir(folder))


def link():
    if os.path.islink(LINK) and os.path.realpath(LINK) == os.path.realpath(PROGRAM):
        return "linked"
    return "taken" if os.path.lexists(LINK) else "free" if os.path.isdir(os.path.dirname(LINK)) else "nowhere"


def state():
    ends, _ = system.login()
    told = system.list()[0]["terminals"] if os.path.isdir(system.FOLDER) else []
    return {"python": "%d.%d.%d" % sys.version_info[:3], "others": others(), "version": version_of(slurp(PROGRAM)), "free": ours(), "command": link(), "runs": not os.statvfs(HOME).f_flag & os.ST_NOEXEC,
            "ends": ends, "lingers": system.lingers(), "answer": system.answer_given(), "limits_relaxed": system.limits_relaxed(),
            "sessions": [{name: each.get(name) for name in ("address", "name", "state")} for each in told],
            "unreachable": sorted({id for id, trial in system.programs().values() if not trial} - {each["address"] for each in told})}


def tried_out(folder):
    """The program in this folder holds a session here: somebody can type into it, and it ends. Without the person's start files."""
    trial, before = type(system)(), dict(os.environ)
    trial.FOLDER = folder
    try:
        os.environ.update(HOME=folder, SHELL="/bin/sh")
        id = done(trial.begin("trial", folder))["address"]
        try:
            done(trial.paste(id, "echo $((40+2))"))
            done(trial.keys(id, ["enter"]))
            end = time.monotonic() + 10
            while "42" not in done(trial.read(id))["text"]:
                if time.monotonic() > end:
                    raise NoAnswer("nothing came of what was typed")
                time.sleep(0.02)
        finally:
            trial.kill(id)
    finally:
        os.environ.clear()
        os.environ.update(before)


class No(Exception):
    pass


def done(answer):
    if not answer[1]:
        raise No(answer[0]["error"]["message"] or answer[0]["error"]["kind"])
    return answer[0]


def refused(new):
    """Why a program of this version is not put there, None if it may be."""
    there = version_of(slurp(PROGRAM))
    if sys.version_info < (3, 6):
        return {"why": "python"}
    if others() and not there:  # those keep the sessions
        return {"why": "others", "others": others()}
    if not ours() or not new:
        return {"why": "taken" if new else "input"}
    return {"why": "newer", "version": there} if there and newer(there, new) else None  # by a newer app: it is not put back


def install(program):
    """One at a time: of two apps the newer one's stays, whichever comes last."""
    if in_own_session():
        return emit(False, "system", message="this is asked from inside of one of its sessions")
    why = refused(version_of(program))
    if why:
        return emit(False, **why)
    said = None
    while not said:
        os.makedirs(system.FOLDER, 0o700, exist_ok=True)
        os.chmod(system.FOLDER, 0o700)
        with system.alone(limit=60) as mine:
            if mine and not os.path.isdir(system.FOLDER):  # it was just taken away, and with it whose turn it is
                continue
            why = refused(version_of(program)) if mine else {"why": "busy"}
            try:
                if not why:
                    sweep()
                    why = put(program)
                if not why and link() == "free":
                    with contextlib.suppress(OSError):  # it goes by its full name too
                        os.symlink(PROGRAM, LINK)
                said = dict(why or state(), ok=not why)
            finally:
                if mine:
                    system.vanish()
    emit(**said)


def sweep():
    """What an install that was broken off has left: its trial, and the session of that. Nobody else has one just now."""
    for pid, (_, trial) in system.programs().items():
        if trial:
            end_by_force(pid)
    for name in os.listdir(system.FOLDER):
        if re.fullmatch("new\\.[0-9a-f]{8}", name):
            shutil.rmtree(os.path.join(system.FOLDER, name), ignore_errors=True)


def end_by_force(pid):
    with contextlib.suppress(ProcessLookupError):
        os.kill(pid, signal.SIGKILL)


def put(program):
    """The file is there, once it has shown that it works; else why not."""
    trial = os.path.join(system.FOLDER, "new.%s" % os.urandom(4).hex())
    os.mkdir(trial, 0o700)
    try:
        path = os.path.join(trial, "yorahm.py")
        with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o700), "wb") as f:
            f.write(program)
            f.flush()
            os.fsync(f.fileno())
        try:
            tried_out(trial)
        except (No, NoAnswer, OSError) as trouble:
            return {"why": "trial", "message": " ".join(map(str, trouble.args))}
        os.replace(path, PROGRAM)
    finally:
        shutil.rmtree(trial, ignore_errors=True)


def renew(ids):
    """{id: renewed, or why it went on as it was}"""
    if in_own_session():
        return emit(False, "system", message="this is asked from inside of one of its sessions")
    out = {}
    for id in ids or [each["address"] for each in system.list()[0]["terminals"] if each["state"] == "live"]:
        said, ok = tried(system.ask, id, system.END, do="renew")
        out[id] = "renewed" if ok and said.get("renewed") else said.get("error", {}).get("message") or said.get("error", {}).get("kind") or "output"
    emit(True, sessions=out)


def linger(word):
    if in_own_session():
        return emit(False, "system", message="this is asked from inside of one of its sessions")
    if not ours():
        return emit(False, "taken")
    os.makedirs(system.FOLDER, 0o700, exist_ok=True)  # it can be asked before there is anything
    if word == "no":
        system.answered("no")
    elif not system.linger(word == "on"):
        with contextlib.suppress(OSError):
            os.rmdir(system.FOLDER)
        return emit(False, "refused", lingers=system.lingers())
    emit(True, lingers=system.lingers())


def limits(word):
    """D282: toggle whether agents may pass known permission/settings options and folder settings when opening child sessions."""
    if in_own_session():
        return emit(False, "system", message="this is asked from inside of one of its sessions")
    if word not in ("on", "off"):
        return emit(False, "input")
    if not ours():
        return emit(False, "taken")
    if not version_of(slurp(PROGRAM)):
        return emit(False, "not_here")
    with system.alone(limit=60) as mine:
        if not mine:
            return emit(False, "busy")
        if not ours():
            return emit(False, "taken")
        if not version_of(slurp(PROGRAM)):
            return emit(False, "not_here")
        system.set_limits(word == "on")
        if system.limits_relaxed() != (word == "on"):
            return emit(False, "system", message="nothing tells this machine from others that share this home" if not system.machine() else "its file for that cannot be written")
        emit(True, limits_relaxed=word == "on")


def remove(off, seen=None):
    """Nobody starts one meanwhile, or he would have a session that nobody finds."""
    if in_own_session():
        return emit(False, "system", message="this is asked from inside of one of its sessions")
    if not ours():
        return emit(False, "taken")
    with system.alone(limit=60) as mine:
        why = {"why": "busy"} if not mine else {"why": "changed"} if seen and more_than(seen) else take_away(off)
    emit(not why.get("why"), **why)


def more_than(seen):
    """There is something that the person was not told of when she agreed: another phone, or she herself at the machine, has been there since."""
    version, *ids = seen
    runs = {each["address"] for each in system.list()[0]["terminals"] if each["state"] == "live"} | {id for id, trial in system.programs().values() if not trial}
    return (version_of(slurp(PROGRAM)) or "-") != version or bool(runs - set(ids))


def take_away(off):
    """Nothing but its own goes: the conversations are the agents', and files of somebody else's in that folder stay, and the folder with them."""
    said = system.ask_all(system.ids(), system.END, do="end")
    ended = {id for id, each in said.items() if isinstance(each, dict) and each.get("ended")}
    end, left = time.monotonic() + 5, system.programs()
    while left and time.monotonic() < end:  # one that does not answer, or whose folder somebody has deleted, or whose line was not to be seen in that moment
        for pid, (id, trial) in left.items():
            end_by_force(pid)
            ended |= set() if trial else {id}
        time.sleep(0.05)
        left = system.programs()
    if left:
        return {"why": "running", "sessions": sorted(id for id, _ in left.values())}
    # Several machines can share one home: what the sessions of another one have there stays.
    others = tuple(id for id in system.ids() if system.note(id).get("machine", system.machine()) != system.machine())
    ours_ = system.answer_given() == "on"
    if ours_ and off:
        system.linger(False)
    lingers = ours_ and system.lingers()  # somebody can have switched it off since, or have had it on before
    if link() == "linked":
        with contextlib.suppress(OSError):
            os.unlink(LINK)
    mine_limits = system.limits_name()
    for name in os.listdir(system.FOLDER) if os.path.isdir(system.FOLDER) else ():
        path = os.path.join(system.FOLDER, name)
        if name.startswith(others):
            continue
        if name.startswith("limits.") and not (mine_limits and (name == mine_limits or name.startswith(mine_limits + ".new."))):
            continue
        if name.startswith("limits") and not os.path.isfile(path) and not os.path.islink(path):
            continue  # nothing that was written here
        if name == "yorahm.py" or name != "lock" and OURS.fullmatch(name):
            os.unlink(path)
        elif re.fullmatch("new\\.[0-9a-f]{8}", name):
            shutil.rmtree(path, ignore_errors=True)
    system.vanish()
    left = sorted(set(os.listdir(system.FOLDER)) - {"lock"}) if os.path.isdir(system.FOLDER) else []
    return {"ended": len(ended), "left": left + [LINK] * (link() == "linked"), "lingers": lingers}


def unpacked(sent):
    """The program as it was sent; nothing of one that has not come whole."""
    try:
        return zlib.decompress(sent)
    except zlib.error:
        return b""


def told(does, *words):
    try:
        does(*words)
    except OSError as trouble:
        emit(False, "system", message=": ".join(str(each) for each in (trouble.strerror, trouble.filename) if each))


MODES.update({
    "own_look": lambda args: told(lambda: emit(True, **state())),
    "own_install": lambda args: told(lambda: install(unpacked(sys.stdin.buffer.read()))),
    "own_renew": lambda args: told(renew, args[1:]),
    "own_linger": lambda args: told(linger, args[1]),
    "own_limits": lambda args: told(limits, args[1]),
    "own_remove": lambda args: told(remove, "off" in args[1:2], args[args.index("checked") + 1:] if "checked" in args else None),
})

# Yorahm's own system: what does something. Behind yorahm_here.py and yorahm_stays.py.
import base64
import contextlib
import fcntl
import pwd
import signal
import subprocess
import sys


class Yorahm(Yorahm):
    KEYS = {"enter": "\r", "esc": "\x1b", "tab": "\t", "space": " ", "backspace": "\x7f", "ctrl+u": "\x15"}
    ARROWS = {"up": "A", "down": "B", "right": "C", "left": "D"}
    NAME = re.compile(r"(?!parent$|[0-9 ]*$|y\.[a-z0-9]{8}$)\w[\w .-]{0,39}", re.I)
    # A session's shell gets these variables of whoever starts it, and the rest from its own start files: no token goes along, nor what an agent
    # has set for its own commands. Where the bus and the display are is only known from outside.
    HANDED = {"HOME", "SHELL", "USER", "LOGNAME", "PATH", "LANG", "LANGUAGE", "TZ", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS"}
    DESK = {"SSH_AUTH_SOCK", "DISPLAY", "WAYLAND_DISPLAY", "XAUTHORITY"}  # these too, of a person's own terminal
    KEPT = 30 * 86400  # so many seconds the note of a session that was cut off stays
    before_start = None  # what the new program does first of all, still as this one: to undo what this has kept itself from

    @contextlib.contextmanager
    def alone(self, id=None, limit=10):
        """One at a time types into a session, or starts one if [id] is None, whoever that is: a phone, another, somebody at the machine. False
        when it did not come to its turn in time. It is a byte of an empty file that only this account can open: a name that is no file any other
        could take. The system gives it back with the process. Not one within another: to close the file gives both back."""
        path, end = os.path.join(self.FOLDER, "lock"), time.monotonic() + limit
        while True:
            try:
                file = os.open(path, os.O_RDWR | os.O_CREAT, 0o600)
            except FileNotFoundError:  # without the folder there is no session, and nobody who could type into one
                yield True
                return
            try:
                mine = self.turn(file, int(id[2:], 36) + 1 if id else 0, end)
                try:
                    if mine and not os.path.samestat(os.fstat(file), os.stat(path)):
                        continue
                except FileNotFoundError:  # all of it was taken away meanwhile (own/setup.py), and whoever comes next would have another file
                    continue
                yield mine
                return
            finally:
                os.close(file)

    def vanish(self):
        """The lock goes where there is no program, and the folder if nothing else is in it: for whoever has the turn ([alone]). It is the last of all that goes,
        for who comes then makes another one, and has a turn of his own. If he is quick enough the folder is his."""
        with contextlib.suppress(OSError):
            if not os.path.lexists(os.path.join(self.FOLDER, "yorahm.py")):
                os.unlink(os.path.join(self.FOLDER, "lock"))
                os.rmdir(self.FOLDER)

    @staticmethod
    def turn(file, byte, end):
        while True:
            try:
                fcntl.lockf(file, fcntl.LOCK_EX | fcntl.LOCK_NB, 1, byte)
                return True
            except OSError:
                if time.monotonic() > end:
                    return False
                time.sleep(0.01)

    # --- typing

    def quiet(self, id, timeout=None):
        end = time.monotonic() + (self.TYPE if timeout is None else timeout)
        while True:
            told, ok = self.ask(id, self.LOOK, do="get")
            if not ok:
                return told, ok
            if not self.known(told):
                return no("cannot", "a newer Yorahm has begun this session")
            if not self.mark(told).startswith("-"):
                return {}, True
            if time.monotonic() >= end:
                return no("busy")
            time.sleep(0.03)

    def how(self, id, mark):
        """(the number that has to hold, None for none; whether pastes are marked there; the arrows in their other form; esc and ctrl in the newer one)"""
        if not mark:
            told, ok = self.ask(id, self.LOOK, do="get")
            if ok and not self.known(told):
                return no("cannot", "a newer Yorahm has begun this session")
            if not ok:
                return told, ok
        try:
            number, _, forms = (mark or self.mark(told)).partition(".")
        except (KeyError, TypeError):
            raise NoAnswer("output")
        return [int(number) if mark else None] + [each == "1" for each in forms], True

    def type(self, id, letters, number=None):
        """Types them if [number] still holds. Without one they go in whatever has been drawn since, as a person's own keys do."""
        keys, end = base64.b64encode(letters.encode("utf-8", "replace")).decode(), time.monotonic() + 2
        now = -1 if number is None else number
        while True:
            told = self.ask_all([id], self.TYPE, do="type", keys=keys, mark=now)[id]
            said, ok = self.answer(told, "type")
            if (ok or said["error"]["kind"] == "changed") and not isinstance(told.get("mark"), int):
                raise NoAnswer("output")
            if ok:
                self.mine = told["mark"]
                return {}, True
            if number is not None or said["error"]["kind"] != "changed":
                return said, ok
            if time.monotonic() > end:
                return no("cannot", "the program there writes without a pause")
            now = told["mark"]

    def keys(self, id, names, mark=None, still=None):
        how, ok = self.how(id, mark)
        if not ok:
            return how, ok
        number, _, arrows, newer = how
        keys = dict(self.KEYS, **{name: ("\x1bO" if arrows else "\x1b[") + letter for name, letter in self.ARROWS.items()})
        keys.update({"esc": "\x1b[27u", "ctrl+u": "\x1b[117;5u"} if newer else {})
        if not all(name in keys or len(name) == 1 and name.isprintable() for name in names):
            return no("cannot", "there is no such key")
        if still and not still():
            return no("changed")
        for i, name in enumerate(names):
            time.sleep(0.03 * bool(i))  # in one piece esc and a letter are another key
            said, ok = self.type(id, keys.get(name, name), None if i else number)
            if not ok and i and said["error"]["kind"] != "gone":
                raise NoAnswer("unconfirmed", "some of the keys are in")
            if not ok:
                return said, ok
        return {}, True

    def paste(self, id, text, mark=None, still=None):
        text, (how, ok) = typable(text), self.how(id, mark)
        if not ok:
            return how, ok
        if not how[1] and "\n" in text:
            return no("cannot", "the program in front takes no pastes: each line would be one of its own")
        if still and not still():
            return no("changed")
        return self.type(id, "\x1b[200~%s\x1b[201~" % text if how[1] else text, how[0])

    def label(self, id, name, value):
        said, ok = self.ask(id, self.LOOK, do="label", name=name, value=value)
        return ({}, True) if ok else (said, ok)

    # --- starting and ending

    def named(self, name):
        """The first live session of this name, None without one: here two can have the same."""
        found, ok = self.list()
        return next((each for each in found["terminals"] if each["state"] == "live" and (each.get("name") or "").lower() == name), None) if ok else None

    def start(self, name, folder):
        return self.begin(name, folder)

    def begin(self, name, folder, desk=False, around=None, **job):
        """[job]: parent and labels of the new one. [desk]: it is started in a person's own terminal, and may use what that can. [around]: the variables
        out of which it gets its own, if not this call's."""
        if not os.path.exists(os.path.join(self.FOLDER, "yorahm.py")):
            return no("not_here")
        if not self.NAME.fullmatch(name):
            return no("cannot", "a name has letters, digits, blanks and ._- only, 40 at most, and is no number")
        if not folder.startswith("/") or not os.path.isdir(folder) or not os.access(folder, os.X_OK):
            return no("no_folder", folder)
        with self.alone() as mine:
            if not mine:
                return no("busy", "somebody else is starting one")
            if not os.path.exists(os.path.join(self.FOLDER, "yorahm.py")):  # it was just taken away
                self.vanish()
                return no("not_here")
            for id, called in self.names().items():
                if called.lower() == name.lower():
                    return no("exists", address=id)
            id = "y." + "".join("abcdefghijklmnopqrstuvwxyz0123456789"[each % 36] for each in os.urandom(8))
            return self.hold(id, dict(job, name=name, folder=folder), desk, os.environ if around is None else around)

    def names(self):
        """Of those that live, by their ids. Notes that nobody has opened for a month go. Whoever asks has the turn to start one ([alone])."""
        found = {}
        for id, told in self.ask_all(self.ids(), 1, do="get").items():
            if isinstance(told, dict) and told.get("no") == "gone":  # it is just ending
                continue
            if told is not None:
                found[id] = str((told if isinstance(told, dict) and "name" in told else self.note(id)).get("name") or "")
            elif self.note(id).get("machine") == self.machine():
                with contextlib.suppress(OSError):
                    self.fade(id)
        return found

    def fade(self, id):
        """The month begins when a session is first seen without its program, for it can have run for longer than that. Its socket says whether that was
        already: it stays behind where a program was cut off, and goes here."""
        note, door = self.kept(id), os.path.join(self.FOLDER, id)
        if os.path.lexists(door):
            os.utime(note)
            os.unlink(door)
        elif time.time() - os.path.getmtime(note) > self.KEPT:
            self.drop(id)

    def hold(self, id, job, desk, around):
        """The program of the new session is a process of its own, which outlives this call; and the login too, where it can."""
        account = pwd.getpwuid(os.getuid())
        env = {"HOME": account.pw_dir, "SHELL": account.pw_shell or "/bin/sh", "USER": account.pw_name, "LOGNAME": account.pw_name, "PATH": os.defpath}
        env.update({name: value for name, value in around.items() if name in self.HANDED or name.startswith("LC_") or desk and name in self.DESK})
        run = [sys.executable or "python3", "-I", "-S", os.path.join(self.FOLDER, "yorahm.py"), "hold", id]
        for way in self.ways():
            try:
                program = subprocess.Popen(way + run, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, start_new_session=True, cwd="/", env=env,
                                           preexec_fn=self.before_start)
            except OSError:
                continue
            with program.stdin, program.stdout:
                try:
                    program.stdin.write(json.dumps(job).encode() + b"\n")
                    program.stdin.close()
                except OSError:  # it has ended already
                    pass
                said = program.stdout.readline().decode("utf-8", "replace").rstrip("\n") if select.select([program.stdout], [], [], self.END / 3)[0] else ""
            if said == "ready":
                return {"address": id}, True
            program.kill()
            program.wait()
            if said:
                return no("cannot", said)
        raise NoAnswer("output", "it did not start")

    def kill(self, id):
        said, ok = self.ask(id, self.END, do="end")
        if ok and not said.get("ended"):
            raise NoAnswer("output")
        return ({}, True) if ok else (said, ok)

    def force(self, id):
        """Ends one whose program does not answer: that is known by its command line. Its terminal is gone with it, which hangs up on what runs there."""
        for pid, (each, trial) in self.programs().items():
            if each == id and not trial:
                with contextlib.suppress(ProcessLookupError):
                    os.kill(pid, signal.SIGKILL)
        self.drop(id)

    def programs(self):
        """{the number of each program that holds a session: (its id, whether it is only one of a trial (own/setup.py))}. By their command lines, so also where
        somebody has deleted the folder, or the home folder has two names. Of this account only: anybody can write such a line."""
        found, folder = {}, os.path.realpath(self.FOLDER)
        for pid in filter(str.isdigit, os.listdir("/proc")):
            line = [os.fsdecode(each) for each in slurp("/proc/%s/cmdline" % pid).rstrip(b"\0").split(b"\0")]
            if line[-2:-1] != ["hold"] or not self.ID.fullmatch(line[-1]) or os.path.basename(line[-3]) != "yorahm.py":
                continue
            at = os.path.realpath(os.path.dirname(line[-3]))
            trial = os.path.dirname(at) == folder and os.path.basename(at).startswith("new.")
            if (trial or at == folder) and re.search(br"^Uid:\s+%d\s" % os.getuid(), slurp("/proc/%s/status" % pid), re.M):
                found[int(pid)] = line[-1], trial
        return found

    def remove(self, id):
        now, ok = self.get(id)
        if ok and now["state"] == "live":
            return no("live")
        if ok:
            self.drop(id)
        return ({}, True) if ok else (now, ok)

    def drop(self, id):
        for name in (id + ".json", id + ".json.new", id):
            with contextlib.suppress(FileNotFoundError):
                os.unlink(os.path.join(self.FOLDER, name))

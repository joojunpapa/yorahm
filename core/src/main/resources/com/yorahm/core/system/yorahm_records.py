# Yorahm's own system: one of its sessions, and who runs there. Behind yorahm.py, with programs.py and spoken.py.
import stat


class Yorahm(Yorahm):
    TALK = "yorahm.conversation"  # the label with the conversation that was last seen there: whose, its id, and the folder where it is
    NOTED = {"name": str, "folder": str, "parent": str, "labels": dict, "app": str, "created_ms": int, "machine": str, "start": str}

    def get(self, id):
        said = self.ask_all([id], self.LOOK, do="get")[id] if self.ID.fullmatch(id) else None
        left = self.left(id) if said is None and self.ID.fullmatch(id) else None
        told, ok = (left, True) if left else self.answer(said, "get")
        return (told if left else self.record(id, told), True) if ok else (told, ok)

    def record(self, id, told):
        """What the facts of a program mean."""
        if not self.known(told):
            return dict(self.silent(id), **({"name": told["name"]} if isinstance(told.get("name"), str) else {}))
        try:
            out = {"address": id, "name": told["name"], "state": "live", "cwd": told["folder"], "title": told["title"] or None, "rows": told["rows"], "cols": told["cols"],
                   "parent": told["parent"], "labels": told["labels"], "created_ms": told["created_ms"]}
            front = in_front(told["shell"], who_spoke(told))
            return dict(out, foreground=front, **spoken(told, front)) if front else out
        except (KeyError, TypeError, AttributeError, IndexError):
            raise NoAnswer("output")

    def silent(self, id):
        """One that is there and that nobody can say more of: its program does not answer, or is newer than this."""
        name = self.note(id).get("name")
        return dict({"address": id, "state": "live", "status": {"state": "unknown"}, "can": []}, **({"name": name} if isinstance(name, str) else {}))

    def kept(self, id):
        """The file of its note. Whoever opens a session again has that in his hands meanwhile, under another name (own/again.py). One that was
        broken off there is put back after a while: else nobody would ever hear of its conversation again."""
        note = os.path.join(self.FOLDER, id + ".json")
        try:
            if not os.path.exists(note) and time.time() - os.lstat(note + ".new").st_ctime > 60:
                os.rename(note + ".new", note)
        except OSError:  # there is none
            pass
        return note

    def note(self, id):
        """What a session has written down of itself for the day when it is cut off. An empty one where that cannot be read. Of what is no file of a
        session's nothing is taken, and for a pipe of that name nobody waits."""
        try:
            with open(os.open(self.kept(id), os.O_RDONLY | os.O_NONBLOCK), "rb") as f:
                note = json.loads(f.read(1 << 20).decode("utf-8")) if stat.S_ISREG(os.fstat(f.fileno()).st_mode) else {}
        except (OSError, ValueError, RecursionError):
            return {}
        note = {name: value for name, value in note.items() if type(value) is self.NOTED.get(name)} if isinstance(note, dict) else {}
        note["labels"] = {name: value for name, value in note.get("labels", {}).items() if isinstance(value, str)}
        return note if len(note) > 1 else {}

    def left(self, id):
        """The record of a session whose program is no more: it was cut off if its note is still there, as by a restart of the machine, and stands as
        ended with what it takes to open it again. None where there is nothing to open: only a shell was in it, or it is another machine's
        that shares this home."""
        note = self.note(id)
        labels = note.get("labels", {})
        if not os.path.exists(self.kept(id)) or note.get("machine", self.machine()) != self.machine():
            return None
        if note and not note.get("app") and self.TALK not in labels:
            return None
        out = {"address": id, "state": "finished", "status": None, "foreground": None, "labels": labels}
        out.update({field: note[name] for field, name in (("name", "name"), ("cwd", "folder"), ("parent", "parent"), ("created_ms", "created_ms")) if note.get(name)})
        out.update({"cut_off": "restart" if note.get("start") != self.booted() else "outside"} if note else {})
        app, _, rest = labels.get(self.TALK, "").partition(" ")
        return dict(out, conversation={"agent": app, "id": rest.partition(" ")[0]}) if rest else out

    @staticmethod
    def machine():
        return slurp("/etc/machine-id").decode("ascii", "replace").strip()

    @staticmethod
    def booted():
        """When this machine was started, as a session has it in its note: that is another one after a restart, and in another container."""
        return b" ".join([slurp("/proc/sys/kernel/random/boot_id").strip()] + slurp("/proc/1/stat").rpartition(b")")[2].split()[19:20]).decode("ascii", "replace")

# A second session system, for the tests: it lists its sessions, tells their state and takes what is typed, and no more. With it the cases
# of the contract are known not to be about hc: of each system they ask what it says it can. Its sessions are kept by keeper.py.
import base64
import json
import os
import socket
import time


class Small(System):
    name, letter = "small", "s"
    can = ["type"]
    tested = ("1",)
    FOLDER = os.path.join(HOME, ".small")
    KEYS = {"enter": "\r", "esc": "\x1b", "tab": "\t", "space": " ", "backspace": "\x7f", "ctrl+u": "\x15"}
    ARROWS = {"up": "A", "down": "B", "right": "C", "left": "D"}

    def ask(self, limit, **asked):
        """What the keeper says, None where none listens."""
        line, folder = socket.socket(socket.AF_UNIX), os.open(self.FOLDER, os.O_RDONLY)
        line.settimeout(limit)
        try:
            line.connect("/proc/self/fd/%d/door" % folder)  # a socket's name can have 107 letters, and a folder is easily longer
            line.sendall(json.dumps(asked).encode() + b"\n")
            reply = json.loads(line.makefile("rb").readline().decode("utf-8"))
        except (ConnectionRefusedError, FileNotFoundError):
            return None
        except (OSError, ValueError) as trouble:
            raise NoAnswer(str(trouble))
        finally:
            line.close()
            os.close(folder)
        if not isinstance(reply, dict):
            raise NoAnswer("no reply of its")
        return reply

    def here(self):
        """One that is removed leaves its folder behind, one that is off its program too."""
        if not os.path.exists(os.path.join(self.FOLDER, "keeper")):
            return no("not_here")
        told = self.ask(self.LOOK, do="version")
        if told is not None and not isinstance(told.get("version"), str):
            raise NoAnswer("no version")
        return ({"version": told["version"], "running": True} if told else {"running": False}), True

    def sessions(self):
        """The ids of all that the keeper knows, none while it is off."""
        told = self.ask(self.LOOK, do="all")
        if told is not None and not isinstance(told.get("sessions"), list):
            raise NoAnswer("no list")
        return told["sessions"] if told else []

    def list(self):
        """Each session speaks for itself. One that does not is there all the same."""
        found = []
        for id in self.sessions():
            try:
                told = self.ask(1, do="one", id=id) or {}  # it can go off in the middle
                found += [self.record(told)] if "id" in told else []
            except NoAnswer:
                found.append({"address": "s." + id, "state": "live", "status": {"state": "unknown"}})
        return {"terminals": found}, True

    def find(self, id):
        told = id[2:] in self.sessions() and self.ask(self.LOOK, do="one", id=id[2:]) or {}
        return (told, True) if "id" in told else no("gone")

    def get(self, id):
        told, ok = self.find(id)
        return (self.record(told), True) if ok else (told, ok)

    def record(self, told):
        out = {"address": "s." + told["id"], "show": told["place"], "name": told["name"], "state": "live", "cwd": told["folder"], "rows": told["rows"], "cols": told["cols"]}
        said = told["said"]
        front = in_front(told["pid"], said.get("app") if said else "")
        if front:
            out["foreground"] = front
        # A shell in front says nothing, unless its script has the agent in another terminal. Of a program that is none of the three nobody knows who
        # it is that reports: the script itself can.
        if front and front["name"] in SHELLS and (not said or said.get("app") in AGENTS.values() and not still_there(told["pid"], said["ms"])):
            out["status"] = None
        elif front and said and said["leader"] == told["leader"]:
            msg = base64.b64decode(said["msg"]).decode("utf-8", "replace") if said.get("msg") else None
            out["status"] = reported({k: v for k, v in (("app", said.get("app")), ("state", said["state"]), ("id", said.get("id")), ("kind", said.get("kind")), ("msg", msg)) if v})
        return out

    def type(self, id, keys, still):
        """[keys] says what to type into it as it is known to the keeper, or a no."""
        told, ok = self.find(id)
        if not ok:
            return told, ok
        typed, ok = keys(told)
        if not ok:
            return typed, ok
        if still and not still():
            return no("changed")
        for i, each in enumerate(typed):
            time.sleep(0.03 * bool(i))  # in one piece esc and a letter are another key
            if not self.ask(self.TYPE, do="type", id=told["id"], typed=each).get("done"):
                return no("gone")
        return {}, True

    def keys(self, id, names, mark=None, still=None):
        def typed(told):
            keys = dict(self.KEYS, **{name: ("\x1bO" if 1 in told["modes"] else "\x1b[") + letter for name, letter in self.ARROWS.items()})
            keys.update({"esc": "\x1b[27u", "ctrl+u": "\x1b[117;5u"} if told["keyboard"] & 1 else {})
            known = all(len(name) == 1 or name in keys for name in names)
            return ([keys.get(name, name) for name in names], True) if known else no("cannot", "no such key")
        return self.type(id, typed, still)

    def paste(self, id, text, mark=None, still=None):
        text = typable(text)

        def typed(told):
            marked = 2004 in told["modes"]
            return (["\x1b[200~%s\x1b[201~" % text if marked else text], True) if marked or "\n" not in text else no("cannot", "the program in front takes no pastes")
        return self.type(id, typed, still)

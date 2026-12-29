# hc: one of its sessions, and who runs there. Behind hc.py, and with programs.py.


class Hc(Hc):
    def call(self, method, limit=None, **params):
        """A function of its API, where that tells more or can do more than its command line."""
        request = {"jsonrpc": "2.0", "id": 1, "method": method, "params": params}
        ran = self.run(["connect"], limit, json.dumps(request).encode() + b"\n")
        reply, ok = self.told(ran.stdout, ran.returncode)
        return (reply.get("result"), True) if ok else (reply, ok)

    def get(self, id):
        told, ok = self.ask("get", id)
        try:
            return (self.record(dict({"address": id}, **told)), True) if ok else (told, ok)
        except (KeyError, TypeError, AttributeError, ValueError):
            raise NoAnswer("output", "no record")

    def lives(self, told):
        """The session of this record of hc's has not ended."""
        if told.get("state") not in ("live", "finished"):
            raise NoAnswer("output", "no record")
        return told["state"] == "live"

    def shell(self, told):
        """The process that a session has begun with, None where its terminal is not to be seen from here: another machine's session has a
        number of that machine's own, which is any other program's here."""
        pid = told.get("pid") if "/" not in told.get("address", "") else None
        return pid if int((stat_of(pid) or "0000")[3]) > 0 else None

    def record(self, told):
        same = ("address", "state", "name", "cwd", "title", "rows", "cols", "parent", "labels", "turn", "status_ms", "created_ms", "records")
        out = {field: None if told[field] == "" else told[field] for field in same if field in told}
        if not self.lives(told):
            return dict(out, foreground=None, status=None)
        status = told.get("status")
        if not status:
            # Before its first word of its own Codex asks whether to trust the folder, as a piece of work with a state of its own. hc has no time for
            # that: what it gives is the time of an agent's own word, null where there never was one (measured).
            status = next((dict(each, id=piece) for piece, each in (told.get("records") or {}).items() if each.get("state") == "blocked"), None)
            if status:
                out.pop("status_ms", None)
        shell, app = self.shell(told), (status or {}).get("app", "")
        front = in_front(shell, app) if shell else told.get("foreground")
        if front:
            out["foreground"] = front
        # That an agent has ended without a word hc hears half a second later, and never while its script goes on. Of any other program nobody
        # knows who it is that reports.
        if front and front.get("name") in SHELLS and (not status or shell and app in AGENTS.values() and not still_there(shell, out.get("status_ms"))):
            out["status"] = None
        elif status:
            out["status"] = reported(status)
        return out

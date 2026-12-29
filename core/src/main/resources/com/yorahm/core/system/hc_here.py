# hc: whether it is there, for which hc.py is enough before it, what it can, and, behind hc_records.py, all of its sessions.
import re


class Hc(Hc):
    can = ["read", "type", "start", "kill", "remove", "label", "relay"]  # relay: it passes on the sessions of other machines (server/t1f)
    tested = ("0.1.21",)

    def here(self):
        """Its server starts with the first call: hc is never there and not running."""
        if not os.path.exists(self.HC):
            return no("not_here")
        said = re.match(rb"hc (\S+)", self.run(["--version"]).stdout)
        if not said:
            raise NoAnswer("output", "no version")
        return {"version": said.group(1).decode(), "running": True}, True

    def list(self):
        """By the API: of a list its command line leaves out who is in front, and most of what an agent has said."""
        reply, ok = self.call("terminal.list", all=True)
        try:
            return {"terminals": [self.listed(each) for each in reply["terminals"]]}, True
        except (KeyError, TypeError, AttributeError):  # its no, or something that is no list
            raise NoAnswer("output", "no list")

    def listed(self, told):
        """One of them. Where something in it cannot be read its state is unknown, and with it comes only what can be: without this one the list
        would say that it has gone, and it must not take the others away."""
        try:
            return self.record(told)
        except (NoAnswer, KeyError, TypeError, AttributeError, ValueError):
            out = {field: told[field] for field in ("address", "name", "cwd") if isinstance(told.get(field), str)}
            return dict(out, address=out["address"], state="live", status={"state": "unknown"})

# hc: what does something. Behind hc_records.py.
import time


class Hc(Hc):
    # It presses nothing until nobody has typed at the terminal for 3 s, and does not look again then. A key typed there after our own look
    # makes a call last at least that long; without one it takes some hundredths of a second, on a small busy machine a good deal more.
    HELD = 2.5

    def keys(self, id, names, mark=None, still=None):
        """hc writes each as the program in front wants it, and some hundredths of a second apart."""
        if still and not still():
            return no("changed")
        began = time.monotonic()
        try:
            reply, ok = self.ask("keys", id, *names, limit=self.TYPE)
        except NoAnswer as trouble:
            if trouble.args[0] == "timeout":
                raise NoAnswer("unconfirmed")
            raise
        if time.monotonic() - began > self.HELD + len(names) * 0.03:
            raise NoAnswer("unconfirmed", "held back: they may have gone into something else")
        return ({}, True) if ok else (reply, ok)

    def quiet(self, id):
        """hc's own wait before a key, without a key: only its API takes an empty list of them."""
        try:
            reply, ok = self.call("terminal.keys", self.TYPE, terminal=id, keys=[])
        except NoAnswer as trouble:
            if trouble.args[0] != "timeout":
                raise
            reply, ok = self.get(id)  # is it hc that is silent? Then this is, too
            return no("busy", "somebody goes on typing there") if ok else (reply, ok)
        return ({}, True) if ok else (reply, ok)

    def named(self, name):
        """The live session of this name, None without one."""
        now, ok = self.get(name)
        return now if ok and now.get("state") == "live" else None

    def start(self, name, folder):
        """Of the sessions that live no two have the same name, and it has only small letters."""
        name = name.lower()
        if not folder.startswith("/") or not os.path.isdir(folder) or not os.access(folder, os.X_OK):
            return no("no_folder", folder)
        reply, ok = self.ask("run", "--bg", "--name", name, "--cwd", folder, "--keep", "--no-parent", limit=self.END)
        if ok and not reply.get("address"):
            raise NoAnswer("output", "no address")
        if ok:
            return {"address": reply["address"]}, True
        if reply["error"]["kind"] == "exists":
            try:
                its = self.ask("get", name)[0].get("address")
            except NoAnswer:  # that there is one of this name is known all the same
                its = None
            reply["error"].update({"address": its} if its else {})
        return reply, ok

    def kill(self, id):
        """For hc it has ended once the shell is gone. An agent takes longer to go, and one that does not want to stays."""
        now, ok = self.ask("get", id)
        if not ok or not self.lives(now):
            return no("gone") if ok else (now, ok)
        end, front = time.monotonic() + self.END, int((stat_of(self.shell(now)) or "0000")[3])
        now, ok = self.ask("kill", id, limit=self.END)
        if not ok:
            return now, ok
        while ok and self.lives(now) or front > 0 and group_of(front):
            if time.monotonic() > end:
                raise NoAnswer("timeout", "it has not ended")
            time.sleep(0.02)
            now, ok = self.ask("get", id)
        return ({}, True) if ok or now["error"]["kind"] == "gone" else (now, ok)

    def remove(self, id):
        reply, ok = self.ask("rm", id)
        return ({}, True) if ok else (reply, ok)

    def label(self, id, name, value):
        reply, ok = self.ask("label", id, "%s=%s" % (name, "" if value is None else value))
        return ({}, True) if ok else (reply, ok)

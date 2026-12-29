"""Keeps the sessions of the second system (small.py). On ~/.small/door it is asked a line of JSON and answers one. A person who opens, types and
ends does so over it too. It ends with the process that KEEPER_FOR names."""
import json
import os
import signal
import socket
import sys
import threading
import time

sys.dont_write_bytecode = True
from terminals import Terminal

FOLDER = os.path.expanduser("~/.small")


class Session:
    def __init__(self, keeper, id, name, folder):
        self.keeper, self.id, self.name, self.folder, self.said = keeper, id, name, folder, None
        self.speaks = threading.Event()  # it has nothing to say of itself while this is not set
        self.speaks.set()
        self.terminal = Terminal([os.environ["SHELL"]], folder, dict(os.environ, TERM="xterm-256color"), 40, 120, self.heard)

    def heard(self, data):
        if data is None:
            os.waitpid(self.terminal.pid, 0)
            self.keeper.sessions.pop(self.id)
            return
        for report in self.terminal.screen.reports:
            speaks = self.said and not self.said.get("id")
            if not report.get("id") or report["state"] == "blocked" and not speaks:  # of a piece of its work only that it asks something, before its own first word
                self.said = dict(report, leader=self.terminal.leader(), ms=int(time.time() * 1000)) if report["state"] != "clear" else None
        self.terminal.screen.reports = []

    def end(self):
        """A shell can miss the first of these, if it begins to wait for a key just then."""
        for number in (signal.SIGHUP, signal.SIGKILL):
            self.terminal.kill(number)
            end = time.time() + 0.5
            while self.id in self.keeper.sessions and time.time() < end:
                time.sleep(0.01)

    def told(self):
        screen = self.terminal.screen
        return {"id": self.id, "place": "window %s" % self.id, "name": self.name, "folder": self.folder, "pid": self.terminal.pid, "leader": self.terminal.leader(),
                "rows": screen.rows, "cols": screen.cols, "modes": sorted(screen.modes), "keyboard": screen.keyboard, "said": self.said}


class Keeper:
    def __init__(self):
        self.sessions, self.count = {}, 0

    def answer(self, do, **asked):
        session = self.sessions.get(asked.get("id"))
        if do == "version":
            return {"version": "1"}
        if do == "all":
            return {"sessions": sorted(self.sessions, key=int)}
        if do == "one" and session:
            session.speaks.wait()
            return session.told()
        if do == "mute" and session:
            (session.speaks.clear if asked["on"] else session.speaks.set)()
        if do == "open":
            self.count += 1
            session = self.sessions[str(self.count)] = Session(self, str(self.count), asked["name"], asked["folder"])
            threading.Thread(target=session.terminal.listen, daemon=True).start()
            return session.told()
        if do == "type" and session:
            session.terminal.type(asked["typed"].encode("utf-8", "replace"))
        if do == "end" and session:
            session.end()
        return {"done": bool(session)}

    def serve(self):
        os.chdir(FOLDER)  # a socket's name can have 107 letters, and a folder is easily longer
        door = socket.socket(socket.AF_UNIX)
        door.bind("door")
        door.listen(32)
        threading.Thread(target=self.watch, daemon=True).start()
        while True:
            threading.Thread(target=self.hear, args=(door.accept()[0],), daemon=True).start()

    def hear(self, line):
        for asked in line.makefile("rb"):
            try:
                line.sendall(json.dumps(self.answer(**json.loads(asked.decode("utf-8")))).encode() + b"\n")
            except OSError:
                break  # whoever asked has waited long enough
        line.close()

    def watch(self):
        while os.path.exists("/proc/" + os.environ["KEEPER_FOR"]):
            time.sleep(0.5)
        for session in list(self.sessions.values()):
            session.end()
        os._exit(0)


if __name__ == "__main__":
    Keeper().serve()

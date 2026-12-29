"""hc (herdr-core) as far as Yorahm asks it: its command line. The first call starts its server (fakecore.py), which has its ways. They are
those of the real one, 0.1.21: cases.py runs the same over both."""
import json
import os
import socket
import subprocess
import sys
import threading
import time

VERSION, STATE = "0.1.21", os.path.expanduser("~/.local/state/herdr-core")
CORE = os.path.join(os.path.dirname(os.path.realpath(__file__)), "fakecore.py")
EXITS = {"usage": 2, "not_found": 3, "machine_unknown": 4, "unavailable": 5, "invalid_params": 6, "needs_target": 7, "config": 8, "blocked": 9,
         "status_mismatch": 10, "finished": 11}


class Refusal(Exception):
    def __init__(self, kind, message, hint=""):
        Exception.__init__(self, kind)
        self.kind, self.message, self.hint = kind, message, hint


def line_to_core():
    os.makedirs(STATE, exist_ok=True)
    os.chdir(STATE)  # a socket's name can have 107 letters, and a folder is easily longer
    started = False
    while True:
        line = socket.socket(socket.AF_UNIX)
        try:
            line.connect("default.sock")
            return line
        except OSError:
            line.close()
        if not started:  # it must not hold what this call says its answer through, or nobody would know that this is all of it
            subprocess.Popen([sys.executable, CORE], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
            started = True
        time.sleep(0.005)


def connect():
    line = line_to_core()

    def up():
        for data in iter(lambda: os.read(0, 1 << 16), b""):
            line.sendall(data)
        line.shutdown(socket.SHUT_WR)
    threading.Thread(target=up, daemon=True).start()
    for data in iter(lambda: line.recv(1 << 16), b""):
        os.write(1, data)


def short(record):
    """What a list tells of a session on the command line."""
    out = {k: record[k] for k in ("address", "name", "state", "turn", "exit_code", "signal", "reason", "cwd") if record.get(k) is not None}
    status = record["status"] or {}
    return dict(out, agent=status.get("app") or os.path.basename(record["argv"][0]), **({"status": status["state"]} if status else {}))


def asked(args):
    """The API's function and its parameters for a command."""
    def option(name, takes=True):
        if name in rest:
            at = rest.index(name)
            found = rest[at:at + 1 + takes]
            del rest[at:at + 1 + takes]
            return found[-1]
    command, rest = args[0], [each for each in args[1:] if each != "--json"]
    if command == "ls":
        return "terminal.list", {"all": bool(option("--all", False))}
    if command == "run":
        waits, keep, own = not option("--bg", False), bool(option("--keep", False)), bool(option("--no-parent", False))
        if waits:
            raise Refusal("usage", "the real one would wait for its end", "--bg")
        return "terminal.run", {"name": option("--name"), "cwd": option("--cwd"), "keep": keep, "parent": None if own else os.environ.get("HC_TERMINAL_ID"), "argv": rest}
    if command == "read":
        return "terminal.read", {"lines": int(option("--lines") or 0), "terminal": rest[0]}
    if command == "send":
        more = {k: v for k, v in (("if", option("--if")), ("force", bool(option("--force", False)))) if v}
        return "terminal.send", dict(more, terminal=rest[0], text=rest[1])
    if command == "keys" and rest[1:]:
        return "terminal.keys", {"terminal": rest[0], "keys": rest[1:]}
    if command == "label" and rest[1].partition("=")[0]:
        return "terminal.label", {"terminal": rest[0], "labels": dict([rest[1].split("=", 1)])}
    if command in ("get", "kill", "rm"):
        return "terminal." + command, {"terminal": rest[0]}
    raise Refusal("usage", "unrecognized: " + " ".join(args), "see `hc --help`")


def main(args):
    if args[:1] == ["--version"]:
        return print("hc " + VERSION)
    if args == ["connect"]:
        return connect()
    try:
        method, params = asked(args)
        line = line_to_core()
        line.sendall(json.dumps({"jsonrpc": "2.0", "id": 1, "method": method, "params": params}).encode() + b"\n")
        said = json.loads(line.makefile("rb").readline().decode("utf-8", "replace"))
        if "error" in said:
            raise Refusal(said["error"]["data"]["kind"], said["error"]["message"], said["error"]["data"]["hint"])
        result = said["result"]
        if method == "terminal.list":
            result = {"hidden_finished": result["hidden_finished"], "terminals": [short(each) for each in result["terminals"]]}
        sys.stdout.buffer.write(json.dumps(short(result) if method == "terminal.run" else result, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode("utf-8", "replace") + b"\n")
    except Refusal as trouble:
        error = {"error": {"hint": trouble.hint, "kind": trouble.kind, "message": trouble.message}}
        sys.stderr.write(json.dumps(error, separators=(",", ":")) + "\n")
        sys.exit(EXITS.get(trouble.kind, 1))


if __name__ == "__main__":
    main(sys.argv[1:])

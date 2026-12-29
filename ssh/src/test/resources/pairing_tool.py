"""Runs tools/yorahm_pair.py from its start to its end for the tests of both sides, on one PC and with machines that are made up: nothing asks a real one,
and nothing is written outside the test's folder.

    python3 -I pairing_tool.py TOOLS FOLDER [--answer TEXT] [the tool's own arguments]

    FOLDER/home/.config/yorahm/pair.json    as a person has it
    FOLDER/machines.json                    for each machine, by name: "said" = what it says of itself (pair_on_machine.look), "settings" = what ssh -G says,
                                            "known" = its keys in this PC's known_hosts, "trouble" = instead, why it can't be asked, "slow" = seconds until it
                                            answers, "add", "phones", "remove", "logins" = its answer to that, whatever it is; "names" = what this PC's name
                                            server knows; "patience" = seconds that the person has to answer; "code" = the code that is drawn
    FOLDER/NAME/.ssh/authorized_keys        where there is one, pair_on_machine.py itself looks after it
    FOLDER/registered.jsonl                 what the machines were asked to write

--answer puts a person at the terminal who types that to every question. Without it the tool has this program's own stdin.
"""

import json
import os
import pty
import subprocess
import sys
import threading
import time

NOTHING = {"user": "me", "came": [], "port": 22, "keys": [], "links": [], "routes": [], "devices": [], "tailscale": [], "outward": None, "masks": {}, "sources": {}, "answers": {}}


def person(answer):
    """The tool asks only at a terminal. Everything on it goes on to stdout."""
    child, screen = pty.fork()
    if child == 0:
        return
    seen = b""
    while True:
        try:
            shown = os.read(screen, 4096)
        except OSError:   # how a terminal says that nobody is there any more
            shown = b""
        if not shown:
            break
        os.write(1, shown.replace(b"\r\n", b"\n"))
        seen += shown
        if seen.endswith(b"(y/n) "):
            os.write(screen, answer.encode() + b"\n")
            seen = b""
    sys.exit(os.waitstatus_to_exitcode(os.waitpid(child, 0)[1]))


def main(tools, folder, *args):
    if args[:1] == ("--answer",):
        person(args[1])
        args = args[2:]
    os.environ["HOME"] = os.path.join(folder, "home")
    sys.dont_write_bytecode = True
    sys.path.insert(0, tools)
    import pair_setup as setup
    import yorahm_pair
    with open(os.path.join(folder, "machines.json"), encoding="utf-8") as f:
        machines = json.load(f)
    lock = threading.Lock()

    def ask(host, question, seconds=30):
        m = machines.get(host["name"], {})
        if question["do"] == "look":
            time.sleep(m.get("slow", 0))
            if "trouble" in m:
                raise setup.Trouble(m["trouble"])
            return setup.checked(question, {**NOTHING, **m.get("said", {})})
        with lock, open(os.path.join(folder, "registered.jsonl"), "a", encoding="utf-8") as f:
            f.write(json.dumps({"machine": host["name"], **question}) + "\n")
        if "refuses" in m or "trouble" in m:
            raise setup.Trouble(m.get("refuses") or m["trouble"])
        if question["do"] not in m and os.path.isdir(os.path.join(folder, host["name"])):
            return setup.checked(question, really(host["name"], question))
        usual = {"add": {"looser": []}, "logins": {"logins": []}, "phones": {"phones": []}, "remove": {"gone": len(question.get("lines", []))}}
        return setup.checked(question, m.get(question["do"], usual[question["do"]]))

    def really(name, question):
        with open(os.path.join(tools, "pair_on_machine.py"), encoding="utf-8") as f:
            script = f"ASK = {json.dumps(json.dumps(question))}\n" + f.read()
        r = subprocess.run([sys.executable, "-I", "-"], input=script, capture_output=True, text=True, env={"HOME": os.path.join(folder, name), "PATH": "/nonexistent"})
        return json.loads(r.stdout.splitlines()[-1].partition(": ")[2])
    aliases = {name: m for name, m in machines.items() if isinstance(m, dict)}
    setup.ask = ask
    setup.ssh_settings = lambda target: aliases[target].get("settings", {"hostname": target})
    setup.known_keys = lambda target, settings: set(aliases[target].get("known", aliases[target].get("said", {}).get("keys", [])))
    setup.look_up = lambda name: machines.get("names", {}).get(name, [])
    yorahm_pair.ANSWER_SEC = machines.get("patience", yorahm_pair.ANSWER_SEC)
    if "code" in machines:
        yorahm_pair.exchange.new_code = lambda: machines["code"]
    sys.argv = ["yorahm_pair.py", *args]
    sys.exit(yorahm_pair.main())


if __name__ == "__main__":
    main(*sys.argv[1:])

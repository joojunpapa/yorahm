"""What the phone does, by the commands that it sends, to an agent that a person's script has on another machine, as by ssh -t: hc sees the script
then, and nobody here the agent (programs.py).

    phone.py <folder of the helpers> <JSON file: the commands by name, for the terminal t1>

A line of JSON comes for each: what the helper has said, and what has come to the agent."""
import json
import subprocess
import sys
import time

from benches import Agent, HcBench, set_up, until
from cases import AROUND


def main(helpers, commands):
    with open(commands, encoding="utf-8") as f:
        commands = json.load(f)
    set_up()
    bench = HcBench(helpers, False, False)
    a = Agent(bench, around=AROUND + "ssh connects", script=Agent.SCRIPT)
    state = lambda: (bench.ask("get", a.id)[0]["status"] or {}).get("state")

    def phone(name, *kinds):
        before = len(a.got(*kinds))
        said = json.loads(subprocess.run(["bash", "-c", commands[name]], stdout=subprocess.PIPE).stdout.decode("utf-8"))
        print(json.dumps({"command": name, "ok": said["ok"], "why": said.get("why"), "came": a.got(*kinds)[before:]}), flush=True)
    until(lambda: state() == "idle")
    a.do("ask", title="approve Bash: ls", kind="permission")
    until(lambda: a.log("drawn"))
    phone("allow", "answer")
    until(lambda: state() == "done")
    bench.person(a.id, "!")
    until(lambda: a.log("key")[-1]["key"] == "!")
    time.sleep(0.1)
    phone("send", "message")
    bench.person(a.id, "\x15")
    until(lambda: a.log("key")[-1]["key"] == "ctrl+u")
    time.sleep(0.1)
    phone("send", "message")
    a.close()
    bench.stop()


if __name__ == "__main__":
    main(*sys.argv[1:])

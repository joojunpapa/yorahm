"""The agent of the command's cases (desk.py): the stand-in of the contract's (../contract/standin.py), which also has a record of its conversation as
Claude Code or Codex keeps one, takes a task from its command line, and types commands itself.

    agent.py <its name> [the words that it was started with]

It keeps what the stand-in keeps in a folder of its own, $AGENTS/<the id of its session>."""
import json
import os
import subprocess
import sys
import threading
import textwrap
import time
import uuid

HERE = os.path.dirname(os.path.realpath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), "contract"))
import standin


class Agent(standin.Agent):
    def __init__(self, name, words):
        self.home, self.keeps = os.path.expanduser("~"), name in ("claude", "codex")
        self.app, self.begun = {"claude": "claude-code", "codex": "codex", "agy": "antigravity"}[name], time.time()
        known = [words[i + 1] for i, word in enumerate(words[:-1]) if word in ("--resume", "resume")]
        self.which, self.path, self.file = known[0] if known else str(uuid.uuid4()), None, None
        super().__init__(os.path.join(os.environ["AGENTS"], os.environ.get("YORAHM_SESSION", "none")), {"name": name, "app": self.app})
        self.log(started=words, variables=sorted(os.environ))
        self.conversation(self.which)
        task = [word for i, word in enumerate(words) if word[:1] != "-" and words[i - 1:i] not in (["--model"], ["--effort"], ["-c"], ["--resume"], ["resume"]) and word != "resume"]
        if task:
            self.box = task[-1]
            self.key("enter")

    def conversation(self, id):
        """Another one is opened there."""
        self.which = id
        self.log(conversation=id)
        if self.app == "claude-code":
            folder = os.path.join(self.home, ".claude/projects/here")
            for each in (folder, os.path.join(self.home, ".claude/sessions")):
                os.makedirs(each, exist_ok=True)
            with open("/proc/self/stat") as f:
                start = f.read().rpartition(")")[2].split()[19]
            with open(os.path.join(self.home, ".claude/sessions/%d.json" % os.getpid()), "w") as f:
                json.dump({"pid": os.getpid(), "sessionId": id, "cwd": os.getcwd(), "procStart": start, "status": "idle"}, f)
            self.path = os.path.join(folder, id + ".jsonl")
        elif self.app == "codex":
            folder = os.path.join(self.home, ".codex/sessions/2026/12/24")
            os.makedirs(folder, exist_ok=True)
            self.path = os.path.join(folder, "rollout-2026-12-24T10-00-00-%s.jsonl" % id)
            self.file = open(self.path, "a", buffering=1)  # it has it open: by that it is found
            if not os.path.getsize(self.path):
                self.file.write(json.dumps({"type": "session_meta", "payload": {"id": id, "cwd": os.getcwd(), "source": "cli"}}) + "\n")
            aside = str(uuid.uuid4())  # and a side talk, which is a person's too, but not the one that is meant
            self.aside = open(os.path.join(folder, "rollout-2026-12-24T08-00-00-%s.jsonl" % aside), "a", buffering=1)
            self.aside.write(json.dumps({"type": "session_meta", "payload": {"id": aside, "cwd": "/", "source": "cli", "thread_source": "side"}}) + "\n")
            helper = str(uuid.uuid4())  # it has a helper at work, whose record it writes too
            self.helper = open(os.path.join(folder, "rollout-2026-12-24T09-00-00-%s.jsonl" % helper), "a", buffering=1)
            self.helper.write(json.dumps({"type": "session_meta", "payload": {"id": helper, "cwd": "/", "source": {"subagent": "review"}}}) + "\n")

    def log(self, **what):
        super().log(**what)
        if "message" in what and self.path and not self.keeps:
            with open(self.path, "a") as f:
                f.write('{"type": "assistant"}\n')
        if "message" in what and self.path and self.keeps:
            row = {"type": "user", "message": {"role": "user", "content": what["message"]}} if self.app == "claude-code" else \
                {"type": "response_item", "payload": {"type": "message", "role": "user", "content": [{"type": "input_text", "text": what["message"]}]}}
            with open(self.path, "a") as f:
                f.write(json.dumps(row) + "\n")

    def opens(self, path):
        """It has this file open from now on."""
        self.opened = getattr(self, "opened", []) + [open(path)]

    def forget(self):
        """From here on nothing is on its record."""
        self.keeps = False

    def slow(self, seconds):
        """What it gets next it draws so much later."""
        self.usual, self.set["echo"] = self.set["echo"], seconds

    def free_answer(self, kind, rows, initial="", number=None, clear_row=False):
        self.do("ask", title="What should change?", rows=rows, kind=kind)
        self.dialog["free"] = number or len(rows)
        self.dialog["clear_row"] = clear_row
        self.dialog["field"] = initial
        self.dialog["editing"] = bool(initial)
        if initial:
            self.dialog["cursor"] = self.dialog["free"] - 1

    def codex_request(self):
        self.file.write(json.dumps({"type": "response_item", "payload": {"type": "function_call", "name": "exec_command",
                        "call_id": "sample-approval", "arguments": json.dumps({"cmd": "ls"})}}, separators=(",", ":")) + "\n")
        self.do("ask", title="Would you like to run the following command?", kind="permission")
        self.dialog["codex_request"] = True

    def lines(self, cols):
        head, foot = super().lines(cols)
        if self.dialog and self.dialog.get("codex_request") and self.dialog["drawn"]:
            return head, ["  Would you like to run the following command?", "", "  $ ls", "",
                          "› 1. Yes, proceed (y)", "  2. No, and tell Codex what to do differently (esc)", "",
                          "  Press enter to confirm or esc to cancel"]
        if self.dialog and self.dialog.get("editing") and self.dialog["field"]:
            number = self.dialog["free"]
            label = self.dialog["rows"][number - 1]
            prefix = "❯ %d. " % number
            if label.startswith("[ ] "):
                prefix += "[x] "
            width = cols - len(prefix)
            if any(ord(letter) > 127 for letter in self.dialog["field"]):
                width //= 2
            rows = textwrap.wrap(self.dialog["field"], width=max(1, width), break_on_hyphens=False)
            at = foot.index("❯ %d. %s" % (number, label))
            foot[at:at + 1] = [prefix + rows[0]] + [" " * len(prefix) + row for row in rows[1:]]
        if not self.dialog and getattr(self, "menu_open", False):
            foot = [standin.RULE * cols, " Pick a theme", " Enter to select · Esc to cancel"]
        return head, foot

    def menu(self):
        self.menu_open = True
        self.draw()

    def paste(self, words):
        if self.dialog and self.dialog.get("editing"):
            self.dialog["field"] += words
            return
        if words == "/tmp/sample.png" and not self.dialog:
            self.log(paste=words)
            self.box += "[Image #1]"
        else:
            super().paste(words)

    def typed(self, data):
        super().typed(data)
        self.set["echo"] = getattr(self, "usual", self.set["echo"])

    def lazy(self):
        """The next words are on its record at once, and it says that it works two thirds of a second later."""
        self.waits = True

    def key(self, name):
        if self.dialog and self.dialog.get("codex_request") and name in ("y", "1"):
            return self.close(1)
        if not self.dialog and getattr(self, "menu_open", False) and name == "esc":
            self.menu_open = False
            self.log(key=name)
            self.draw()
            return
        if self.dialog and self.dialog.get("free") == (int(name) if name.isdigit() else None) and self.dialog.get("free"):
            self.dialog["cursor"] = int(name) - 1
            self.dialog["editing"] = True
            self.draw()
            return
        if self.dialog and self.dialog.get("editing"):
            if name == "ctrl+u":
                if self.dialog["clear_row"] and len(self.dialog["field"]) > 30:
                    self.dialog["field"] = self.dialog["field"][:-30]
                else:
                    self.dialog["field"] = ""
                self.draw()
                return
            if name == "enter":
                self.log(feedback=self.dialog["field"])
                return self.close(self.dialog["free"])
        if name == "enter" and self.box and getattr(self, "waits", False):
            words, self.box, self.waits = self.box, "", False
            self.log(message=words)
            return self.in_a_moment(0.7, lambda: (self.do("work", seconds=0.5)))
        came = super().key(name)
        if self.dialog and self.dialog.get("free") and self.dialog["cursor"] == self.dialog["free"] - 1 and name in ("up", "down"):
            self.dialog["editing"] = True  # the row for words of one's own takes them as soon as the cursor stands in it
            self.draw()
        return came

    def hand_over(self, line):
        """Its session goes on in a process of its own, which no terminal has started, and that one types a command: so Claude Code does it once somebody has
        opened its list of agents."""
        own = os.path.join(self.home, ".claude/sessions/%d.json" % os.getpid())
        with open(own) as f:
            told = json.load(f)
        with open(own, "w") as f:
            json.dump(dict(told, parkedJobId="job1"), f)
        if not os.fork():
            os.setsid()
            if os.fork():
                os._exit(0)
            with open("/proc/self/comm", "w") as f:
                f.write("claude")
            with open("/proc/self/stat") as f:
                start = f.read().rpartition(")")[2].split()[19]
            with open(os.path.join(self.home, ".claude/sessions/%d.json" % os.getpid()), "w") as f:
                json.dump(dict(told, pid=os.getpid(), procStart=start, jobId="job1"), f)
            ran = subprocess.run(["bash", "-c", line], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            self.log(ran=line, said=ran.stdout.decode("utf-8", "replace"), code=ran.returncode, took=0)
            os._exit(0)
        os.wait()

    def shell(self, line, env=None):
        """It types a command, as its tool does: without a terminal, and with more variables than it has itself."""
        def run():
            began = time.time()
            ran = subprocess.run(["bash", "-c", line], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, start_new_session=True,
                                 env=dict(os.environ, **dict({"CLAUDECODE": "1"} if self.app == "claude-code" else {}, **(env or {}))))
            super(Agent, self).log(ran=line, said=ran.stdout.decode("utf-8", "replace"), code=ran.returncode, took=time.time() - began)
        threading.Thread(target=run, daemon=True).start()


if __name__ == "__main__":
    Agent(sys.argv[1], sys.argv[2:]).run()

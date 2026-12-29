# hc (herdr-core): how it is asked, and what stands on a terminal. How it behaves is measured on 0.1.21, and read in its source for 0.1.23.
#
# A terminal is read every second or two, and what is sent for that costs time on the way. So the rest is in files of their own: hc_records.py,
# one of its sessions; hc_here.py, all of them, and what hc is; hc_acts.py, what does something; hc_window.py, what types words. Each makes the
# class larger, goes behind those before it that it leans on, and only with what needs it.
import json
import os
import subprocess


class Hc(System):
    """By its command line. The stream of its events is its own: the phone reads that as it is."""
    name = "hc"
    HC = os.path.join(HOME, ".local/bin/hc")
    # Its words for a no. Any other is no answer. So is unavailable: hc says that of a session that waits for its new shell, but also when its
    # server was lost in the midst of a call, and then it may well have done as asked. And spawn_failed: the session can come all the same.
    WORDS = {"not_found": "gone", "machine_unknown": "gone", "finished": "gone", "live": "live", "name_taken": "exists",
             "invalid_params": "cannot", "config": "cannot", "usage": "cannot"}

    def run(self, args, limit=None, stdin=None):
        try:
            return subprocess.run([self.HC] + args, input=stdin, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=limit or self.LOOK)
        except subprocess.TimeoutExpired:
            raise NoAnswer("timeout")
        except OSError as trouble:
            raise NoAnswer("output", str(trouble))

    def ask(self, *args, limit=None):
        ran = self.run(list(args) + ["--json"], limit)
        # Its errors are JSON too, on stderr and with an exit code.
        return self.told(ran.stdout or (ran.stderr if ran.returncode else b""), ran.returncode)

    def told(self, said, failed=False):
        """Its reply, or its no in the words of [no]."""
        try:
            reply = json.loads(said.decode("utf-8", "replace"))
            error = reply.get("error")
            if error is None and not failed:
                return reply, True
            kind, message = (error.get("data") or error).get("kind"), error.get("message")  # the API has the one deeper than the command line
        except (ValueError, AttributeError):
            raise NoAnswer("output")
        if kind not in self.WORDS:
            raise NoAnswer(kind or "output", message)
        return no(self.WORDS[kind], message or "")

    def read(self, id, lines=0):
        """For lines that have gone off a program that has the whole terminal, hc scrolls that and puts it back, for which it gives itself 25 s.
        So long as something moves there it goes on trying: with the logo that Codex begins with it took 16 (measured)."""
        reply, ok = self.ask("read", id, *(["--lines", str(lines)] if lines else []), limit=self.END if lines else None)
        if ok and not isinstance(reply.get("text"), str):
            raise NoAnswer("output")
        return ({"text": reply["text"]}, True) if ok else (reply, ok)

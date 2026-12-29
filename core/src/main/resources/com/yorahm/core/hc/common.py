# What every helper begins with, whatever it does and whichever system has the sessions: a way to say something to the phone.
import json
import os
import sys

HOME = os.path.expanduser("~")


def say(value, **form):
    """One line for the phone, which reads UTF-8. Python would write in the letters that the login is set to: with one byte for each
    there are none for what a terminal shows, and no screen came at all."""
    sys.stdout.buffer.write(json.dumps(value, separators=(",", ":"), **form).encode("utf-8", "replace") + b"\n")
    sys.stdout.buffer.flush()

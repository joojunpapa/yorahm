"""What can stand around the agent of the contract's cases: between it and the terminal in front of which a person sits.

    around.py <name> <way> <command...>

Linux calls it <name>. The ways: passes (it has a terminal for the command and passes on all of it, as script does) · connects (the same, but it has
only a connection, and that terminal is at the other end, as with ssh -t and docker exec) · hides (as passes, and it hides what it has open, as
sudo) · swallows (like tmux: nothing that is told to its terminal comes any further) · waits (as npm's launcher does) · parts (as a sandbox can: it
waits for the command, which has the terminal, but in a session of its own)."""
import ctypes
import fcntl
import os
import pty
import select
import signal
import socket
import subprocess
import sys
import termios
import tty


def pass_on(ways, swallows=False):
    """What comes out of one goes into the other, until nobody has one of them open any more."""
    try:
        while True:
            for each in select.select(list(ways), [], [])[0]:
                data = os.read(each, 1 << 16)
                if not data:
                    return
                if not swallows:
                    os.write(ways[each], data)
                elif data.endswith(b"\x1b[c"):
                    os.write(each, b"\x1b[?62;22c")
    except OSError:
        pass


def terminal(command, size):
    """One of its own for the command: where that writes to and reads from."""
    pid, inner = pty.fork()
    if not pid:
        fcntl.ioctl(0, termios.TIOCSWINSZ, size)
        os.execvp(command[0], command)
    return inner


def connection(command, size):
    """The same at the other end of a connection. There a server has that terminal, which has nothing to do with the one here."""
    ours, its = socket.socketpair()
    if os.fork():
        its.close()
        return ours.detach()
    os.setsid()
    ours.close()
    for each in 0, 1, 2:
        os.dup2(its.fileno(), each)
    inner = terminal(command, size)
    pass_on({0: inner, inner: 1})
    os._exit(0)


def between(way, command):
    size, before = fcntl.ioctl(0, termios.TIOCGWINSZ, b"\0" * 8), termios.tcgetattr(0)
    inner = (connection if way == "connects" else terminal)(command, size)
    tty.setraw(0)
    try:
        pass_on({0: inner, inner: 1}, way == "swallows")
    finally:
        termios.tcsetattr(0, termios.TCSANOW, before)


if __name__ == "__main__":
    with open("/proc/self/comm", "w") as f:
        f.write(sys.argv[1])
    way, command = sys.argv[2], sys.argv[3:]
    if way == "hides":
        ctypes.CDLL(None).prctl(4, 0, 0, 0, 0)  # PR_SET_DUMPABLE
    if way in ("waits", "parts"):
        child = subprocess.Popen(command, start_new_session=way == "parts")
        signal.signal(signal.SIGHUP, lambda *_: child.kill())  # one in a session of its own hears nothing of the terminal's end
        child.wait()
    else:
        between(way, command)

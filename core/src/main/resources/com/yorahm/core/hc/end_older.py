# Ends what a change of networks has left behind here of one command (RemoteCommand.newest): every older one with the same mark, whole.
#
#   <mark>    the last argument of the shell that leads it, and of nothing else
#
# Runs beside the new one, which waits for nothing. Only Linux tells enough of its programs; elsewhere all stays as it is.
import os
import signal
import sys


def born(pid):
    with open("/proc/%s/stat" % pid) as f:
        return int(f.read().rpartition(")")[2].split()[19])


def older_ones(mark, me):
    """By age, since of two that begin together the older one may come to look last. And only a group that its own shell leads: sshd makes one for each
    command, and where it does not, that number belongs to the whole connection, with the file that is on its way over it."""
    for pid in os.listdir("/proc"):
        try:
            with open("/proc/%s/cmdline" % int(pid), "rb") as f:
                words = f.read().split(b"\0")
            if words[:2] == [b"sh", b"-c"] and words[3:] == [mark.encode(), b""] and os.getpgid(int(pid)) == int(pid) and born(pid) < born(me):
                yield int(pid)
        except (OSError, ValueError):
            pass


for group in list(older_ones(sys.argv[-1], os.getpgrp())) if os.path.isdir("/proc/self") else []:
    try:
        os.killpg(group, signal.SIGTERM)
    except OSError:
        pass  # it has just ended by itself, or belongs to another login

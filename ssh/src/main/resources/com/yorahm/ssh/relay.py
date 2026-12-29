# The way in (D180): runs on a machine that the phone is linked with, and takes a connection on to one that only this machine reaches. What passes here is
# SSH from the phone to that machine, so it can be held up or cut off here, and neither read nor changed. Nothing listens, and nothing stays: it ends with
# either side, and when the phone has been silent for so long that it must be gone, which sshd by itself notices after hours.
import os
import select
import socket
import sys
import time


def told():
    """Where to, and how long the phone may be silent, in seconds. On stdin, since everybody who has a login here can read arguments."""
    line = b""
    while not line.endswith(b"\n"):
        byte = os.read(0, 1)  # not a byte more: what comes after it is for that machine
        if not byte:
            sys.exit()
        line += byte
    host, port, patience = line.decode().split()
    return host, int(port), float(patience)


def say(word):
    os.write(1, ("\nyorahm-relay: " + word + "\n").encode())  # after whatever the login's own scripts have said


def connected(host, port):
    """A name is called at its IPv4 addresses first: the line of the phone's key there names those networks, and would refuse it at the others."""
    found = sorted(socket.getaddrinfo(host, port, type=socket.SOCK_STREAM), key=lambda a: a[0] != socket.AF_INET)
    for family, kind, proto, _, address in found:
        s = socket.socket(family, kind, proto)
        s.settimeout(10 / len(found))
        try:
            s.connect(address)
            return s
        except OSError as e:
            s.close()
            why = e
    raise why


def main():
    host, port, patience = told()
    try:
        s = connected(host, port)
    except OSError as e:
        say("no way, " + (e.strerror or str(e)))
        return
    s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    say("open")
    net = s.fileno()
    for f in (0, 1, net):
        os.set_blocking(f, False)
    on = {0: (net, bytearray()), net: (1, bytearray())}  # from each to the other, and what has not gone out yet: until it has, no more is taken in
    end = time.monotonic() + patience
    while time.monotonic() < end:
        full = [to for to, left in on.values() if left]
        ready, room, _ = select.select([f for f in on if not on[f][1]], full, [], max(0, end - time.monotonic()))
        for f in ready:
            came = os.read(f, 65536)
            if not came:
                return
            on[f][1].extend(came)
            if f == 0:
                end = time.monotonic() + patience
        for to, left in on.values():
            if left:
                try:
                    del left[:os.write(to, left)]
                except BlockingIOError:
                    pass


try:
    main()
except OSError:
    pass  # one of the two has gone in the middle of it

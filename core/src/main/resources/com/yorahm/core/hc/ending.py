# Ending a session, and taking one that has ended off the list: a live one is ended first.
#
#   kill <terminal> <rm 0|1>
#   rm <terminal>
def kill(terminal, remove):
    reply, ok = tried(system.kill, terminal)
    if ok and remove:
        reply, ok = tried(system.remove, terminal)
        ok = ok or reply.get("error", {}).get("kind") == "gone"
    emit(ok, None if ok else why(reply), hc=reply)


def rm(terminal):
    reply, ok = tried(system.remove, terminal)
    emit(ok, None if ok else why(reply), hc=reply)


MODES.update({
    "kill": lambda args: hand(args[1], kill, args[2] == "1"),
    "rm": lambda args: hand(args[1], rm),
})

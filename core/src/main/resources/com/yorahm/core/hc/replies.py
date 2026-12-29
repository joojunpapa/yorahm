# What every action has to say, and how it takes a no. Apart from session.py because linking a conversation of Codex's goes by it too, with
# another file's own system and text in front of it.
import hashlib


def emit(ok, why=None, **extra):
    out = {"sct": "done", "ok": ok}
    if why:
        out["why"] = why
    out.update(extra)
    say(out, ensure_ascii=False)


def tried(call, *args, **more):
    """What comes of a call, for one who goes on either way: that nobody knows is a no then. Whoever cannot leaves it to entry.py, which has
    a word for the phone."""
    try:
        return call(*args, **more)
    except NoAnswer as trouble:
        return {"error": dict(zip(("kind", "message"), trouble.args))}, False


def why(reply):
    """The contract word for a no, or output where the reply had none."""
    err = reply.get("error") if isinstance(reply, dict) else None
    return (err or {}).get("kind") or "output"


def ids(which, exactly):
    return ".".join(hashlib.sha256("".join(part.split()).encode("utf-8", "replace")).hexdigest()[:16] for part in (which, exactly))

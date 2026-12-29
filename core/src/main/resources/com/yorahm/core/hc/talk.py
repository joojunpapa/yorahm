# Words for a session: a message, files, a / command. They go into its input box, and only while that has the keys, whichever
# agent runs there.
#
#   send <terminal> <b64 text>                into an empty input box, outside a menu or picker
#   send_files <terminal> <b64 paths json> <b64 text|->
#                                             D233: pictures with words, as a person gives them in the terminal — each
#                                             path pasted alone, then the words, then Enter — so every agent takes them
#                                             as attachments; same guards as send, and never onto a draft. The path of any
#                                             other file goes in with the words
#   command <terminal> <b64 /command>         a / command that starts no turn (/model·/effort): typed as keys, only into an
#                                             empty input box (hc send would wait 5 s for a turn that never starts)
#   codex_command <terminal> <b64 /command>   /model, /status or /permissions typed into an empty input box
#   agy_command <terminal> <b64 /command>     /model or /effort of Antigravity (D240)
import base64
import json
import re
import time


def refuse_over(reason, screen, now):
    """Nothing done, and the screen that says why goes along: the phone shows it, with keys that belong to it."""
    agent = agent_of(now)
    return emit(False, reason, **(Front(agent, screen, now).fields() if agent in ("codex", "agy") else {"text": screen, "dialog": dialog_id(screen)}))


def send(terminal, b64):
    """Sends words to the session via the adapter (paste -> verify -> Enter), without hc send (D264 step 10a)."""
    words = text(b64)
    try:
        reply, ok = send_words(terminal, words, limit=20, allow_bang=True, allow_other=True, check_arrived=False)
    except NoAnswer as trouble:
        return emit(False, why(no(*trouble.args[:2])[0]))
    return emit_send(reply, ok)


def emit_send(reply, ok, picture=False):
    if ok:
        return emit(True, hc=reply)
    err = reply.get("error") or {}
    kind = err.get("kind")
    extra = {"left": True} if err.get("left") else {}
    if kind == "dialog":
        screen, now = err.get("screen", ""), err.get("now") or {}
        agent = agent_of(now)
        if agent in ("codex", "agy"):
            front = Front(agent, screen, now)
            if not front.takes:
                return emit(False, "menu", **front.fields(), **extra)
            return emit(False, "blocked", **extra)
        if err.get("blocked"):
            return emit(False, "blocked", **extra)
        return emit(False, "menu", text=screen, dialog=dialog_id(screen), **extra)
    if kind == "draft" and (picture or err.get("runs")):
        return emit(False, "input", **extra)
    emit(False, why(reply), hc=reply, **extra)


def claude_box(screen):
    screen += "\n" + "\u2500" * 4
    return box_words(screen) if input_box(screen_lines(screen)) else None


IMAGE = re.compile(r"\[Image #\d+\]")
PICTURE = re.compile(r"\.(png|jpe?g|gif|webp)$", re.I)


def picture_box(look):
    """Separate only the leading image marks from the words that follow them."""
    image_marks = []
    words = look.box
    if words is not None:
        image = IMAGE.match(words)
        while image:
            image_marks.append(image[0])
            words = words[image.end():].lstrip()
            image = IMAGE.match(words)
    return image_marks, words


def tail_holds(look, tail, words):
    """Look.holds, for what stands behind the pictures."""
    before, look.box = look.box, tail
    try:
        return look.holds(words)
    finally:
        look.box = before


def barred(look):
    """Look.refuses, but that a box which is to be seen says enough where nobody hears how the agent is."""
    issue = look.refuses(None)
    return None if issue and issue["kind"] == "unknown" and look.box is not None else issue


def pictures_out(id, belongs, marks, tails):
    """Takes out again what went in, as long as it is that and nothing else: these [marks] of pictures, and behind them one of the [tails], the last things
    that were pasted. True once the box is empty. Left there it would keep every other message out."""
    end, stood, rest = time.monotonic() + 3, None, None
    while time.monotonic() < end:
        try:
            look = Look(id)
            if (key_owner(look.now), key_talk(look.now)) != belongs or not look.ours or look.box is None or barred(look):
                return False
            if not look.box:
                return True
            there, tail = picture_box(look)
            # Antigravity shows why it did not take a file where the path stands.
            whole = any(tail_holds(look, tail, each) or tail.startswith("couldn't attach %s:" % each.rpartition("/")[2]) for each in tails)
            # The beginning of it alone is ours if nobody has typed since, or our own keys have left it: "/" is the beginning of every path.
            begun = [rest] if rest is not None else [bare(each) for each in tails] if look.mark is not None else []
            known = there == (marks if stood is None else marks[:len(there)])
            if not known or tail and not whole and not any(each.startswith(bare(tail)) for each in begun):
                return False
            if FOLDED.fullmatch(tail):
                rest = next((bare(each) for each in tails if tail_holds(look, tail, each)), "")
            else:
                rest = bare(tail)
            if look.agent == "agy" and not tail:
                # Only Esc takes them away, and that would stop its work. hc can hold a key back for seconds, and it may have begun some by then.
                if look.mark is None or look.state not in ("idle", "done", "error"):
                    return False
                key = "esc"
            else:
                key = "backspace" if stood == look.box else "ctrl+u"  # some take a picture's mark for a letter of its own, which only backspace takes away

            def same():
                try:
                    fresh = Look(id)
                except (No, NoAnswer):
                    return False
                return fresh.box == look.box and fresh.state == look.state and (key_owner(fresh.now), key_talk(fresh.now)) == belongs and not barred(fresh)
            system.keys(id, [key], look.mark, None if look.mark is not None else same)
            stood, drawn = look.box, time.monotonic() + (1 if key == "esc" else 0.05)
            while time.monotonic() < drawn and Look(id).box == look.box:
                time.sleep(0.03)
        except (No, NoAnswer):  # a key without an answer may be in: it is not pressed again
            return False
    return False


def send_pictures(id, paths, words):
    alone = getattr(system, "alone", None)
    with (alone(id) if alone else held(id)) as mine:
        if not mine:
            return no("busy")
        pasted, writing, marks, tails = False, False, [], []
        try:
            done(system.quiet(id))
            look = Look(id)
            issue = key_target_issue(look.now)
            if issue:
                return no(issue)
            owner, conversation = key_owner(look.now), key_talk(look.now)

            def guard(view):
                if key_owner(view.now) != owner or key_talk(view.now) != conversation:
                    raise No({"kind": "changed"})
                issue = barred(view)
                if issue:
                    # Keep the blocked response for a reported question even while its screen is drawing.
                    if issue["kind"] == "dialog" and issue.get("blocked"):
                        raise No({"kind": "blocked"})
                    raise No(issue)

            deadline = time.monotonic() + 20
            while (look.agent in ("claude", "codex", "agy") and look.box is None and
                   not look.waits and not look.runs and time.monotonic() < deadline):
                time.sleep(0.05)
                look = Look(id)
                if key_owner(look.now) != owner or key_talk(look.now) != conversation:
                    raise No({"kind": "changed"})
            if look.waits and asks(look.now):
                raise No({"kind": "blocked"})
            if look.agent not in ("claude", "codex", "agy") and not look.waits:
                raise No({"kind": "input"})
            guard(look)
            if look.box:
                raise No({"kind": "draft"})
            agent = look.agent

            def same_input(view, expected):
                if not view.ours or view.agent != agent:
                    return False
                actual, tail = picture_box(view)
                if actual != marks or tail is None:
                    return False
                return tail_holds(view, tail, expected) if expected else not tail

            def still(expected):
                """Asked right before a key, where no mark of the terminal's says that it is as it was."""
                return None if look.mark is not None else lambda: stays(expected)

            def stays(expected):
                try:
                    fresh = Look(id)
                    guard(fresh)
                    return same_input(fresh, expected)
                except No:
                    return False

            def put(call, given, expected):
                """While it works the terminal is drawn anew all the time, so a look that does not hold any more is followed by the next."""
                nonlocal look
                end = time.monotonic() + 5
                while not went(sure(call, id, given, look.mark, still(expected)), end):
                    time.sleep(0.02)
                    look = Look(id)
                    guard(look)
                    if not same_input(look, expected):
                        raise No({"kind": "changed"})

            last_paste = 0
            for path in paths:
                writing = True
                tails = [path]
                put(system.paste, path, "")
                pasted, writing = True, False
                last_paste = time.monotonic()
                # They show one once they have made it smaller, which takes a small machine a while with a photo of a phone's. Its path can stand there first.
                while True:
                    look = Look(id)
                    guard(look)
                    if not look.ours:
                        raise No({"kind": "changed"})
                    actual, tail = picture_box(look)
                    if actual[:-1] == marks and len(actual) == len(marks) + 1 and not tail:
                        marks, tails = actual, []
                        break
                    patience = 8 if not tail else 0.5 if bare(path).startswith(bare(tail)) else 0
                    if actual != marks or time.monotonic() >= last_paste + patience:
                        raise No({"kind": "input"})
                    time.sleep(0.02)

            if words:
                tails = [words]
                put(system.paste, words, "")
                last_paste = time.monotonic()
            until = time.monotonic() + 5
            while True:
                look = Look(id)
                guard(look)
                # Codex can interpret an Enter immediately after a paste as part of that paste.
                if same_input(look, words) and (agent != "codex" or time.monotonic() - last_paste >= 0.15):
                    break
                if time.monotonic() >= until:
                    raise No({"kind": "changed"})
                time.sleep(0.02)
            put(system.keys, ["enter"], words)
            if not taken(id, words, look, owner, holds=lambda view: same_input(view, words)):
                return no("unconfirmed", left=True)
            return {"arrived": "unknown"}, True
        except No as trouble:
            error = dict(trouble.args[0])
            if pasted and error["kind"] != "gone" and not pictures_out(id, (owner, conversation), marks, tails):
                error["left"] = True
            return {"error": error}, False
        except NoAnswer as trouble:
            return no("unconfirmed", left=True) if pasted or writing else no(*trouble.args[:2])


def send_files(terminal, b64paths, b64):
    paths = json.loads(text(b64paths))
    words = "" if b64 == "-" else text(b64).strip()
    if not paths or not all(isinstance(p, str) and p.startswith("/") and p == typable(p) and
                            "\n" not in p and "\t" not in p for p in paths):
        return emit(False, "input")
    words = "\n".join([words] * bool(words) + [p for p in paths if not PICTURE.search(p)])
    paths = [p for p in paths if PICTURE.search(p)]
    if not paths:
        return send(terminal, base64.b64encode(words.encode("utf-8")).decode())
    reply, ok = send_pictures(terminal, paths, typable(words))
    return emit_send(reply, ok, picture=True)


def _send_slash(terminal, cmd, check_look):
    """Shared guarded key-by-key / command sender for Claude, Codex and Antigravity (D103·D240)."""
    alone = getattr(system, "alone", None)
    locker = alone(terminal) if alone else held(terminal)
    with locker as mine:
        if not mine:
            return emit(False, "busy")
        reply, ok = quiet(terminal)
        if not ok:
            return emit(False, why(reply), hc=reply)
        try:
            look = Look(terminal)
        except No as trouble:
            return emit(False, why({"error": trouble.args[0]}))
        except NoAnswer as trouble:
            return emit(False, why(no(*trouble.args[:2])[0]))
        issue = key_target_issue(look.now)
        if issue:
            return emit(False, issue)
        bad = check_look(look)
        if bad is not None:
            reason, extra = bad
            return refuse_over(reason, look.text, look.now) if extra == "over" else emit(False, reason, **(extra or {}))
        owner = key_owner(look.now)

        def same():
            try:
                fresh = Look(terminal)
            except (No, NoAnswer):
                return False
            return key_owner(fresh.now) == owner and key_matches(fresh.now) and check_look(fresh) is None

        reply, ok = tried(system.keys, terminal, list(cmd) + ["enter"], look.mark, None if look.mark is not None else same)
        emit(ok, None if ok else why(reply), hc=reply)


def command(terminal, b64):
    cmd = text(b64)
    if not re.fullmatch(r"/[a-z][a-z0-9-]{0,30}", cmd):
        return emit(False, "input")

    def check(look):
        if look.state == "blocked":
            return "blocked", None
        if look.waits:
            return "menu", "over"
        box = look.box if look.agent == "claude" else claude_box(look.solid)
        if look.runs or box != "":
            return "input", None
        return None

    _send_slash(terminal, cmd, check)


def codex_command(terminal, b64):
    cmd = text(b64)

    def check(look):
        if look.waits:
            return "menu", "over"
        if (cmd not in ("/model", "/status", "/permissions") or look.agent != "codex"
                or look.state in ("working", "background", "blocked") or look.runs or look.box != ""):
            return "input", None
        return None

    _send_slash(terminal, cmd, check)


def agy_command(terminal, b64):
    """Open /model or /effort inside an idle agy session only when no menu is open (D240)."""
    cmd = text(b64)
    if cmd not in ("/model", "/effort"):
        return emit(False, "input")

    def check(look):
        if look.agent != "agy" or look.state not in ("idle", "done"):
            return "input", None
        if agy_front(screen_lines(look.text))[1]:
            return "menu", {"text": look.text}
        if look.runs or look.box not in ("", None):
            return "input", None
        return None

    _send_slash(terminal, cmd, check)


MODES.update({
    "send": lambda args: send(args[1], args[2]),
    "send_files": lambda args: send_files(args[1], args[2], args[3]),
    "command": lambda args: command(args[1], args[2]),
    "codex_command": lambda args: codex_command(args[1], args[2]),
    "agy_command": lambda args: agy_command(args[1], args[2]),
})

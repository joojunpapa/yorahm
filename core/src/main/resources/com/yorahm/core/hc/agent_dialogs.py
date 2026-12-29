# Answers and keys for what `look` showed the phone of Codex or Antigravity: only while it stands there.
#
#   codex_keys · agy_keys <terminal> <dialog|-> <key>...
#                                             the key pad over what `look` showed, with the rule of menu_key and answer; no
#                                             esc where it makes a choice, no enter or space where a part of a request may be
#                                             missing
#   codex_answer · agy_answer <terminal> <dialog> <yes|no|pick> [<b64 choice>]
#                                             only while it asks for the very thing `look` said it does; pick: one of the choices that came
#                                             with that, only while it stands there in these very words (D279)
#   codex_pick <terminal> <b64 heading> <b64 row>
#                                             a row of Codex's list, for this session alone
import re
import time

# Codex keeps a model or an effort for every new session on 「enter default」, and for this one alone on s (D199).
S_SESSION = re.compile(r"(?:^|· )s session(?: ·|$)")
# Where Esc makes a choice as well: 「enter/esc confirm」 takes the new model and keeps it as the default.
ESC_PICKS = re.compile(r"\besc (?:confirm|continue|use session|LM Studio)\b")


def agent_view(terminal, agent):
    seen = key_view(terminal)
    if seen is not None:
        if agent_of(seen[1]) != agent:
            return emit(False, "changed")
        return Front(agent, seen[0]["text"], seen[1]), seen


def agent_press(terminal, names, found):
    shown, seen = found
    def still(fresh):
        new = Front(shown.agent, fresh[0]["text"], fresh[1])
        return (agent_of(fresh[1]) == shown.agent and key_stop(fresh[1]) == key_stop(seen[1])
                and new.dialog() == shown.dialog() and new.takes == shown.takes
                and new.hidden == shown.hidden and new.choices() == shown.choices() and new.yes == shown.yes)
    if "enter" in names[1:]:
        # Navigation can change what Enter means. Only a freshly read pad can authorize that selection.
        return emit(False, "changed")
    return press(terminal, names, seen, still)


def agent_answer(terminal, agent, dialog, answer, choice=None):
    """The phone's Allow and Deny, or a choice of the terminal's own, while that asks for the very thing on its card (D181)."""
    def asks():
        found = agent_view(terminal, agent)
        seen = found[0] if found else None
        if seen is not None and (not seen.card or dialog.split(".")[0] != seen.dialog().split(".")[0]):
            return emit(False, "stale")
        if seen is not None and answer == "pick" and text(choice) not in dict(seen.choices()):
            return emit(False, "changed")
        return found
    if answer not in ("yes", "no") and (answer != "pick" or choice is None):
        return emit(False, "stale")
    found = settled(terminal, asks)
    if found is not None:
        seen = found[0]
        # The first choice, for this once ([ONCE]): Antigravity's 3 would keep it in settings.json (D236).
        key = {"yes": seen.yes, "no": "esc"}.get(answer) or dict(seen.choices())[text(choice)]
        reply = agent_press(terminal, [key], found)
        if reply is not None:
            emit(True, hc=reply)


def agent_keys(terminal, agent, dialog, names):
    """Keys of the pad, over what `look` showed the phone: the same rule as for Claude Code. OK and Pick only while it stands
    there just so, and never for a request of which a part may be missing; any key for a request only while it is the same one,
    the others over a menu as long as one is open."""
    picks = any(name in PICKS for name in names)

    def stands():
        found = agent_view(terminal, agent)
        seen = found[0] if found else None
        # Where the input box has the keys OK would send what someone typed there; a request that is reported is not drawn yet.
        if seen is not None and (seen.takes or (picks or seen.asked) and (
                dialog == "-" or dialog.split(".")[picks] != seen.dialog().split(".")[picks])):
            return emit(False, "changed")
        return found
    found = settled(terminal, stands)
    if found is None:
        return
    seen = found[0]
    if picks and seen.hidden:
        return emit(False, "hidden")
    if "esc" in names and ESC_PICKS.search(seen.hints):
        return emit(False, "no-cancel")
    # OK is Enter, but where Codex would keep the choice as a default. Its pages close on q, there Esc does something else.
    ok, cancel = "s" if S_SESSION.search(seen.hints) else "enter", "q" if re.search(r"\bq close\b", seen.hints) else "esc"
    reply = agent_press(terminal, [{"enter": ok, "esc": cancel}.get(name, name) for name in names], found)
    if reply is not None:
        emit(True, hc=reply)


def codex_pick(terminal, heading64, row64):
    """The cursor goes to the row first: what Enter does there the foot says only then. On the effort in use it changes this
    session, on another one it saves a default (0.178), and 「More reasoning…」 opens another list."""
    heading, wanted = text(heading64), text(row64)

    def listed():
        found = agent_view(terminal, "codex")
        if found is None:
            return None
        picker = found[0].picker()
        if not picker or picker["heading"] != heading or wanted not in picker["rows"]:
            return emit(False, "changed")
        return picker["rows"].index(wanted) - picker["at"], found
    for moved in (False, True):
        found = settled(terminal, listed)
        if found is None:
            return
        steps, view = found
        seen = view[0]
        if steps == 0:
            key = "s" if S_SESSION.search(seen.hints) else "enter" if re.search(r"\benter (?:select|session)\b", seen.hints) else None
            reply = agent_press(terminal, [key], view) if key else emit(False, "menu", **seen.fields())
            return None if reply is None else emit(True, hc=reply)
        if moved or agent_press(terminal, ["down" if steps > 0 else "up"] * abs(steps), view) is None:
            break
        for _ in range(20):  # the program redraws a moment after the key
            time.sleep(0.1)
            screen, ok = tried(system.read, terminal)
            picker = Front("codex", screen["text"], {}).picker() if ok else None
            if picker and picker["rows"][picker["at"]] == wanted:
                break
    if moved:
        emit(False, "changed")


MODES.update({
    "codex_keys": lambda args: hand(args[1], agent_keys, "codex", args[2], args[3:]),
    "agy_keys": lambda args: hand(args[1], agent_keys, "agy", args[2], args[3:]),
    "codex_answer": lambda args: hand(args[1], agent_answer, "codex", *args[2:5]),
    "agy_answer": lambda args: hand(args[1], agent_answer, "agy", *args[2:5]),
    "codex_pick": lambda args: hand(args[1], codex_pick, args[2], args[3]),
})

# What the programs of a terminal have said there of themselves, and of pieces of their work (OSC 7501), as the record of a session has it:
# for a system that passes on what was said, word by word, and does not explain it. Goes behind system.py and programs.py.
import base64


def heard(word):
    """What was said once. Its texts are sent in base64, and one that was very long can have been cut anywhere."""
    said = dict(word["said"])
    for name in ("msg", "title"):
        if name in said:
            letters = said.pop(name)
            try:
                said[name] = base64.b64decode(letters[:len(letters) - (len(letters) % 4 == 1)] + "==").decode("utf-8", "replace")
            except ValueError:
                pass
    return said


def of_those_in_front(told):
    """(what they have said of themselves, the pieces of their work, the word that counts as their last: None if they have taken it back or never
    said one). Before its first word of its own Codex asks whether to trust the folder, as a piece of work with a state of its own."""
    words = [each for each in told["words"] if each["front"] == told["front"]]
    work = {piece: each for piece, each in told["records"].items() if each["front"] == told["front"]}
    if words and words[-1]["said"].get("state") != "clear":
        return words, work, words[-1]
    return words, work, next((each for each in work.values() if each["said"].get("state") == "blocked"), None)


def who_spoke(told):
    """By which name an agent has reported a state there, "" if none has: for [in_front]."""
    last = of_those_in_front(told)[2]
    return last["said"].get("app") or "" if last else ""


def spoken(told, front):
    """status, turn, status_ms and records of a session whose program in front is [front]. [told] has words, the last twenty or so that were said
    there of oneself, and records, the last one of each piece of work; each with its number n, its time ms, front, the group of processes that
    had the terminal then, and said, as it was; and front, the group that has it now. What another one has said does not count any more.

    The number of a stop is that of the word with which it began, for as long as it lasts: an agent says some things twice, and the work that
    goes on behind an answer ends later, or by hand. Two requests are two, also one right behind the other."""
    words, work, last = of_those_in_front(told)
    # A shell waits for a command, or its script goes on. But one can have an agent at work elsewhere, and of any other program nobody knows who it is.
    if front["name"] in SHELLS and (not last or last["said"].get("app") in AGENTS.values() and not still_there(told["shell"], last["ms"])):
        return {"status": None}
    out = {"records": {piece: heard(each) for piece, each in work.items()}}

    def state(word):
        return reported(heard(word))["state"].replace("background", "done")
    if not last:
        return out
    begun, status = last, reported(heard(last))
    if last in words:
        for each in words[-2::-1]:
            if status["state"] == "blocked" or state(each) != state(begun):
                break
            begun = each
    else:
        status["id"] = next(piece for piece, each in work.items() if each is last)
    return dict(out, status=status, turn=begun["n"], status_ms=begun["ms"])

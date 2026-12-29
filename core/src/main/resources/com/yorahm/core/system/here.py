# Which session systems this machine has. The phone asks when it is connected and when somebody opens the app. The adapters of all that it knows
# stand in front of this, and they answer in one line, in any order:
#
#   {"systems":[{"system":"hc","version":"0.1.21","running":true},{"system":"herdr","no_answer":"timeout"}]}
#
# One that is not on the machine is left out. One that is there and gives no answer is told all the same: the phone must neither say that there
# is nothing here nor begin new sessions somewhere else.
from concurrent.futures import ThreadPoolExecutor


def told(system):
    """What the phone hears of one of them, None of one that is not here."""
    try:
        reply, ok = system.here()
        if ok:
            return dict(reply, system=system.name)
        trouble = reply["error"]["kind"]
    except NoAnswer as silent:
        trouble = silent.args[0]
    except Exception as fault:  # in one adapter: the others can answer all the same
        trouble = type(fault).__name__
    return None if trouble == "not_here" else {"system": system.name, "no_answer": trouble}


if __name__ == "__main__":
    systems = [this_system(kind) for kind in System.__subclasses__()]
    with ThreadPoolExecutor(len(systems)) as pool:  # nobody waits for one that is silent before he is asked
        say({"systems": [each for each in pool.map(told, systems) if each]})

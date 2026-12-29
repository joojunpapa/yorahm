# The end of every script: by now each of its files has added its commands.
import json
import sys


def main(args):
    if args[-1].startswith("to:"):
        try:
            target = json.loads(text(args.pop()[3:]))
            if not isinstance(target, dict):
                return emit(False, "input")
            system.key_target = target
        except (ValueError, TypeError):
            return emit(False, "input")
    run = MODES.get(args[0])
    try:
        return run(args) if run else emit(False, "usage")
    except NoAnswer as trouble:
        emit(False, trouble.args[0])


if __name__ == "__main__":
    main(sys.argv[2:] if sys.argv[0] == "-c" else sys.argv[1:])

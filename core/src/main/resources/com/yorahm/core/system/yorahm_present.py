import os
import re


class Yorahm(System):
    name = "yorahm"

    def here(self):
        folder = os.path.join(HOME, ".yorahm")
        try:
            names = os.listdir(folder)
            if any(re.fullmatch(r"y\.[a-z0-9]{8}(\.json(\.new)?)?", name) for name in names):
                return {"running": True}, True
            if "yorahm.py" in names and os.path.getsize(os.path.join(folder, "yorahm.py")):
                return {"running": True}, True
        except (FileNotFoundError, NotADirectoryError):
            pass
        except OSError as trouble:
            raise NoAnswer("output", str(trouble))
        return no("not_here")

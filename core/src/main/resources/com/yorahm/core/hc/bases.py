# Where projects are looked for when the app names no folder: where the maintainer keeps them (/opt/stacks is also Dockge's). For launch.py and
# machine.py, of which neither leans on the other.
import os

DEFAULT_BASES = (os.path.join(HOME, "project"), "/opt/stacks")

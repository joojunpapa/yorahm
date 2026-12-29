#!/usr/bin/env python3
"""Renamed to tools/yorahm_pair.py (D249, 0.3.0). This name stays for a release so older instructions still work:
it says so and runs the new one with the same arguments."""

import os
import sys

if __name__ == "__main__":
    here = os.path.dirname(os.path.abspath(__file__))
    print("tools/sct_pair.py is now tools/yorahm_pair.py — running that.", file=sys.stderr)
    os.execv(sys.executable, [sys.executable, os.path.join(here, "yorahm_pair.py")] + sys.argv[1:])

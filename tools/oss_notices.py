#!/usr/bin/env python3
"""Writes the app's open-source notice (app/src/main/res/raw/open_source.txt, shown in Settings).

What ships in the app is the release runtime classpath in app/gradle.lockfile. For each of those libraries the
licence is the one its Maven POM declares (following parent POMs), and the licence texts come from the libraries'
own archives (META-INF/LICENSE*), so the notice carries the copyright lines they ship with. The app's own licence
(LICENSE, Apache-2.0) supplies the standard Apache license text for the app and its Apache-licensed libraries.

A licence name not in KINDS stops the run: a new kind of licence has to be read by a person before it ships.
Needs the libraries in the Gradle cache (any build fetches them). Run after changing dependencies:

    python3 tools/oss_notices.py          # write
    python3 tools/oss_notices.py --check  # exit 1 if the file is not what it would write
Standard library only.
"""

import argparse
import glob
import os
import re
import sys
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOCKFILE = ROOT / "app/gradle.lockfile"
OUT = ROOT / "app/src/main/res/raw/open_source.txt"
CONFIGURATION = "releaseRuntimeClasspath"
CACHE = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"

# POM licence name -> the kind shown. Each known license has been reviewed for distribution with the app.
KINDS = {
    "The Apache Software License, Version 2.0": "Apache License 2.0",
    "The Apache License, Version 2.0": "Apache License 2.0",
    "Apache-2.0": "Apache License 2.0",
    "Bouncy Castle Licence": "Bouncy Castle Licence",
    "MIT": "MIT License",
}
APP_LICENSE_KIND = "Apache License 2.0"
LICENSE_FILE = re.compile(r"(^|/)LICEN[CS]E(\.txt|\.md)?$", re.I)


def runtime_libraries():
    lines = LOCKFILE.read_text(encoding="utf-8").splitlines()
    return sorted(l.split("=")[0] for l in lines if "=" in l and CONFIGURATION in l.split("=")[1].split(","))


def artifact_files(coordinate, suffixes):
    group, name, version = coordinate.split(":")
    return sorted(f for f in glob.glob(f"{CACHE}/{group}/{name}/{version}/*/{name}-{version}.*") if f.endswith(suffixes))


def tag(element):
    return element.tag.split("}", 1)[-1]


def declared(coordinate, depth=0):
    """Licence names the POM declares, or its parent's when it declares none."""
    poms = artifact_files(coordinate, (".pom",))
    if not poms:
        sys.exit(f"no POM in the Gradle cache for {coordinate} — build once, then run again")
    names, parent = [], None
    for e in ET.parse(poms[0]).getroot():
        if tag(e) == "licenses":
            names += [(x.text or "").strip() for lic in e for x in lic if tag(x) == "name"]
        elif tag(e) == "parent":
            p = {tag(x): (x.text or "").strip() for x in e}
            parent = f"{p['groupId']}:{p['artifactId']}:{p['version']}"
    if not names and parent and depth < 5:
        return declared(parent, depth + 1)
    return names


def texts(coordinate):
    found = []
    for archive in artifact_files(coordinate, (".jar", ".aar")):
        with zipfile.ZipFile(archive) as z:
            for n in sorted(z.namelist()):
                if LICENSE_FILE.search(n):
                    # Line ends as the file is read back (slf4j ships CRLF), so --check compares like with like.
                    found.append(z.read(n).decode("utf-8", "replace").replace("\r\n", "\n").replace("\r", "\n").strip())
    return found


def notice():
    by_kind, kind_texts = {}, {}
    for c in runtime_libraries():
        names = declared(c)
        unknown = [n for n in names if n not in KINDS]
        if not names or unknown:
            sys.exit(f"{c}: licence {unknown or 'not declared'} — read it, then add it to KINDS if it may ship")
        kind = KINDS[names[0]]
        by_kind.setdefault(kind, []).append(c)
        if kind == APP_LICENSE_KIND:
            continue
        for t in texts(c):
            seen = kind_texts.setdefault(kind, [])
            if " ".join(t.split()) not in [" ".join(s.split()) for s in seen]:
                seen.append(t)
    missing = [k for k in by_kind if k != APP_LICENSE_KIND and not kind_texts.get(k)]
    if missing:
        sys.exit(f"no licence text found in the archives for: {', '.join(missing)}")

    own = (ROOT / "LICENSE").read_text(encoding="utf-8")
    out = [
        "Yorahm",
        "Copyright (C) 2026 the Yorahm authors",
        "",
        "Yorahm is licensed under the Apache License, Version 2.0 (Apache-2.0). The full license text is at the end.",
        "",
        "Yorahm includes the following open-source libraries, each under its own license.",
    ]
    for kind in sorted(by_kind):
        out += ["", kind] + [f"  {c}" for c in by_kind[kind]]
    # Preserve each distinct copyright notice from libraries under other licenses.
    for kind in sorted(by_kind.keys() - {APP_LICENSE_KIND}):
        for t in kind_texts[kind]:
            out += ["", "", f"==== {kind} ====", "", t]
    out += ["", "", f"==== {APP_LICENSE_KIND} ====", "", own.rstrip()]
    return "\n".join(out) + "\n"


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--check", action="store_true", help="compare with the file instead of writing it")
    text = notice()
    if ap.parse_args().check:
        same = OUT.is_file() and OUT.read_text(encoding="utf-8") == text
        print("open_source.txt is current" if same else "open_source.txt is out of date: run python3 tools/oss_notices.py")
        return 0 if same else 1
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(text, encoding="utf-8")
    print(f"wrote {OUT.relative_to(ROOT)}: {len(runtime_libraries())} libraries")
    return 0


if __name__ == "__main__":
    sys.exit(main())

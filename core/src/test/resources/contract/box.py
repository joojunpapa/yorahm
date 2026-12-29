"""The cases (cases.py) on the real hc, in a sandbox: a home of its own, no network, nothing of the sessions that this machine has. It takes
bubblewrap, and hc at its usual place, which is only read.

    box.py <folder of the helpers> [lab] [case ...]"""
import os
import pwd
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.realpath(__file__))


def box(helpers, *more):
    hc = os.path.realpath(os.path.join(pwd.getpwuid(os.getuid()).pw_dir, ".local/bin/hc"))  # HOME is a test's own folder
    run = tempfile.mkdtemp(prefix="contract-")
    for name in ("home/.local/bin", "etc"):
        os.makedirs(os.path.join(run, name))
    os.symlink("/opt/hc", os.path.join(run, "home/.local/bin/hc"))
    with open(os.path.join(run, "etc/passwd"), "w") as f:
        f.write("user:x:%d:%d:user:/home/user:/bin/bash\n" % (os.getuid(), os.getgid()))
    system = [each for name in ("/usr", "/bin", "/lib", "/lib64", "/sbin", "/etc/ld.so.cache", "/etc/alternatives") if os.path.exists(name)
              for each in (["--symlink", os.readlink(name), name] if os.path.islink(name) else ["--ro-bind", name, name])]
    try:
        return subprocess.call(
            ["bwrap", "--unshare-all", "--hostname", "desk", "--die-with-parent", "--clearenv", "--setenv", "HOME", "/home/user", "--setenv", "PATH", "/usr/bin:/bin",
             "--setenv", "XDG_RUNTIME_DIR", "/run/user", "--setenv", "TERM", "xterm-256color", "--proc", "/proc", "--dev", "/dev", "--tmpfs", "/tmp", "--tmpfs", "/run", "--dir", "/run/user"]
            + system + ["--ro-bind", os.path.join(run, "etc/passwd"), "/etc/passwd", "--bind", os.path.join(run, "home"), "/home/user",
                        "--ro-bind", hc, "/opt/hc", "--ro-bind", os.path.realpath(helpers), "/opt/helpers", "--ro-bind", HERE, "/opt/contract",
                        "--chdir", "/home/user", os.path.realpath(sys.executable), "-SEB", "/opt/contract/cases.py", "/opt/helpers", "hc"] + list(more))
    finally:
        shutil.rmtree(run, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(box(*sys.argv[1:]))

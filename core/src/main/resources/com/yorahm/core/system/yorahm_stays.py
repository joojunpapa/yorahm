# Yorahm's own system: whether what is started here outlives the login. Behind yorahm_here.py.
#
# Where Linux ends the programs of a login it goes by where they live. One that was started from ssh or a console lives in a group of that
# login, which is ended with it only if the machine is set so (KillUserProcesses). One from a terminal of the desktop lives under the account's
# own manager, and that is stopped some seconds after the last login has ended, unless the account lingers. Read in the manuals of systemd.
import contextlib
import pwd
import stat
import subprocess


class Yorahm(Yorahm):
    GROUP, LINGER = "/proc/self/cgroup", "/var/lib/systemd/linger"
    ANSWER = os.path.join(Yorahm.FOLDER, "lingering")  # what the person has said to it: on, and then it is Yorahm's to switch off again, or no
    LIMITS_BODY = b"relaxed\n"  # D282: exact file content; same account, so a guardrail rather than a hard wall

    def lingers(self):
        return os.path.exists(os.path.join(self.LINGER, pwd.getpwuid(os.getuid()).pw_name))

    def linger(self, on):
        """Switches that on or off. An account may do so for itself, unless the machine is set otherwise: True if it is so then."""
        try:
            subprocess.run(["loginctl", "enable-linger" if on else "disable-linger", pwd.getpwuid(os.getuid()).pw_name], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL, timeout=self.TYPE)
        except (OSError, subprocess.TimeoutExpired):
            pass
        if self.lingers() == on:
            self.answered("on" if on else None)
        return self.lingers() == on

    def answered(self, word=None):
        """What the person has said to the question about it, or that word from now on (on, no), or none (None)."""
        if word:
            with open(self.ANSWER, "w") as f:
                f.write(word + "\n")
        elif os.path.exists(self.ANSWER):
            os.unlink(self.ANSWER)

    def answer_given(self):
        return slurp(self.ANSWER).decode("ascii", "replace").strip() or None

    def limits_name(self):
        """Of this machine alone: a home can be shared by several (D282). None where nothing tells it from the others, and then it stays strict."""
        mid = re.sub(r"[^A-Za-z0-9._-]", "", self.machine())
        return "limits." + mid if mid else None

    def limits_path(self):
        return os.path.join(self.FOLDER, self.limits_name() or "")  # a folder is no such file

    def limits_relaxed(self):
        """D282: only a regular file with the exact written marker relaxes child-session options; anything else stays strict."""
        flags = os.O_RDONLY | os.O_NONBLOCK | getattr(os, "O_NOFOLLOW", 0)
        try:
            fd = os.open(self.limits_path(), flags)
        except OSError:
            return False
        try:
            if not stat.S_ISREG(os.fstat(fd).st_mode):
                return False
            return os.read(fd, 64) == self.LIMITS_BODY
        except OSError:
            return False
        finally:
            os.close(fd)

    def set_limits(self, relaxed):
        target = self.limits_path()
        if not self.limits_name():
            return
        if relaxed:
            tmp = "%s.new.%s" % (target, os.urandom(4).hex())
            fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            try:
                with os.fdopen(fd, "wb") as out:
                    out.write(self.LIMITS_BODY)
                    out.flush()
                    os.fsync(out.fileno())
                os.replace(tmp, target)
            except BaseException:
                with contextlib.suppress(OSError):
                    os.unlink(tmp)
                raise
        else:
            with contextlib.suppress(FileNotFoundError, IsADirectoryError, PermissionError):  # a folder there is strict as it is
                os.unlink(target)

    def login(self):
        """(whether sessions that are started from here end with the last login; whether each needs a group of its own under the account's manager)"""
        under = b"/user@" in slurp(self.GROUP)
        ends = under or self.ended_with_login()
        return ends and not self.lingers(), ends and (under or self.lingers())

    def ended_with_login(self):
        """What the machine is set to, as its login manager itself decides. False where there is none that could be asked."""
        name = pwd.getpwuid(os.getuid()).pw_name
        try:
            said = subprocess.run(["busctl", "get-property", "org.freedesktop.login1", "/org/freedesktop/login1", "org.freedesktop.login1.Manager",
                                   "KillUserProcesses", "KillOnlyUsers", "KillExcludeUsers"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=self.LOOK)
            every, only, never = (line.split()[1:] for line in said.stdout.decode("utf-8", "replace").splitlines())
        except (OSError, ValueError, subprocess.TimeoutExpired):
            return False
        only, never = [each.strip('"') for each in only[1:]], [each.strip('"') for each in never[1:]] or ["root"]
        return name not in never and (name in only if only else every == ["true"])

    def ways(self):
        """What the program of a session is started with. In a group that ends when one of its programs is killed for want of memory it would end
        too: OOMPolicy, which systemd knows since 253."""
        own = ["systemd-run", "--user", "--scope", "--quiet", "--collect"]
        return ([own + ["-p", "OOMPolicy=continue", "--"], own + ["--"]] if self.login()[1] else []) + [[]]

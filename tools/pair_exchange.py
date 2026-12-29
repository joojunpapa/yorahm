"""The PC's side of what goes over the network while a phone is paired, version 2 (D94, D180). tools/yorahm_pair.py uses it.

Phone and PC both have the six digits. J-PAKE (RFC 8236) lets each prove that to the other, and gives them a key that nobody else has: whoever only
listens learns nothing to try codes against, and whoever sits in between can try one code for each call. Both have proven themselves before the phone
says who it is. The rest is sealed with keys drawn from the shared one, and so is the number on both screens.

    1  phone  its two values            3  phone  its half with the code in it, and its proof    5  phone  sealed: its name, its key
    2  PC     the same, and its half    4  PC     its proof                                      6  PC     sealed: the machines, or that it was declined

One JSON object a line. The phone's side is ssh/src/main/kotlin/com/yorahm/ssh/PairExchange.kt, on BouncyCastle; what numbers look like inside a hash is
BouncyCastle's way. Both test suites check the exchange kept in ssh/src/test/resources/pairing.json. Standard library only.
"""

import base64
import hashlib
import hmac
import json
import secrets
import select
import socket
import struct
import time

# NIST's group for a 3072-bit modulus and an order of 256 bits (BouncyCastle: JPAKEPrimeOrderGroups.NIST_3072).
P = int(
    "90066455b5cfc38f9caa4a48b4281f292c260feef01fd61037e56258a7795a1c7ad46076982ce6bb956936c6ab4dcfe05e6784586940ca544b9b2140e1eb523f"
    "009d20a7e7880e4e5bfa690f1b9004a27811cd9904af70420eefd6ea11ef7da129f58835ff56b89faa637bc9ac2efaab903402229f491d8d3485261cd068699b"
    "6ba58a1ddbbef6db51e8fe34e8a78e542d7ba351c21ea8d8f1d29f5d5d15939487e27f4416b0ca632c59efd1b1eb66511a5a0fbf615b766c5862d0bd8a3fe7a0"
    "e0da0fb2fe1fcb19e8f9996a8ea0fccde538175238fc8b0ee6f29af7f642773ebe8cd5402415a01451a840476b2fceb0e388d30d4b376c37fe401c2a2c2f941d"
    "ad179c540c1c8ce030d460c4d983be9ab0b20f69144c1ae13f9383ea1c08504fb0bf321503efe43488310dd8dc77ec5b8349b8bfe97c2c560ea878de87c11e3d"
    "597f1fea742d73eec7f37be43949ef1a0d15c3f3e3fc0a8335617055ac91328ec22b50fc15b941d3d1624cd88bc25f3e941fddc6200689581bfec416b4b2cb73", 16)
Q = int("cfa0478a54717b08ce64805b76e5b14249a77a4838469df7f7dc987efccfb11d", 16)
G = int(
    "5e5cba992e0a680d885eb903aea78e4a45a469103d448ede3b7accc54d521e37f84a4bdd5b06b0970cc2d2bbb715f7b82846f9a0c393914c792e6a923e2117ab"
    "805276a975aadb5261d91673ea9aaffeecbfa6183dfcb5d3b7332aa19275afa1f8ec0b60fb6f66cc23ae4870791d5982aad1aa9485fd8f4a60126feb2cf05db8"
    "a7f0f09b3397f3937f2e90b9e5b9c9b6efef642bc48351c46fb171b9bfa9ef17a961ce96c7e7a7cc3d3d03dfad1078ba21da425198f07d2481622bce45969d9c"
    "4d6063d72ab7a0f08b2f49a7cc6af335e08c4720e31476b67299e231f8bd90b39ac3ae3be0c6b6cacef8289a2e2873d58e51e029cafbd55e6841489ab66b5b4b"
    "9ba6e2f784660896aff387d92844ccb8b69475496de19da2e58259b090489ac8e62363cdf82cfd8ef2a427abcd65750b506f56dde3b988567a88126b914d7828"
    "e2b63a6d7ed0747ec59e0e0a23ce7d8a74c1d2c2a7afb6a29799620f00e11c33787f7ded3b30e1a22d09f1fbda1abbbfbf25cae05a13f812e34563f99410e73b", 16)

# Who says it is part of every proof, so neither side's words can be sent back to it.
PHONE, PC = "yorahm-pair-2/phone", "yorahm-pair-2/pc"

TRIES = 3
WINDOW = 120       # until a phone has shown that it knows the code
FIRST = 5          # for a caller's first line
NEXT = 20          # for each line of an exchange that has begun
MOST_WAITING = 64  # callers without a first line yet
LINE = 16 * 1024


class Unfit(ValueError):
    """A line that is not what it should be."""


class Gone(Exception):
    """The caller hung up, or took too long."""


# ── J-PAKE ───────────────────────────────────────────────────────────────────────────────────────────────────────
def new_code() -> str:
    """Six digits. Whoever is on the way may try three of them."""
    return f"{secrets.randbelow(10**6):06d}"


def below_q() -> int:
    return 1 + secrets.randbelow(Q - 1)


def _short(n: int) -> bytes:
    """A number as BouncyCastle puts it into a hash: without leading zeros."""
    return n.to_bytes(max(1, (n.bit_length() + 7) // 8), "big")


def _challenge(base: int, v: int, x: int, who: str) -> int:
    parts = (_short(base), _short(v), _short(x), who.encode())
    told = b"".join(struct.pack(">I", len(p)) + p for p in parts)
    return int.from_bytes(hashlib.sha256(told).digest(), "big", signed=True)


def prove(base: int, x: int, secret: int, who: str, draw=below_q) -> tuple[int, int]:
    """Shows that [who] knows the secret in x = base^secret, and nothing else about it."""
    v = draw()
    big = pow(base, v, P)
    return big, (v - secret * _challenge(base, big, x, who)) % Q


def check(base: int, x: int, proof: tuple[int, int], who: str) -> None:
    """x lies in the group, is not 1, and [who] knows its exponent."""
    big, r = proof
    if base == 1 or not 1 < x < P or pow(x, Q, P) != 1 or big != pow(base, r, P) * pow(x, _challenge(base, big, x, who), P) % P:
        raise Unfit("proof")


def tag(k: int, me: str, other: str, *values: int) -> bytes:
    """Shows that [me] has come to the same key. values = my two and the other's two."""
    key = hashlib.sha256(_short(k) + b"JPAKE_KC").digest()
    return hmac.new(key, b"KC_1_U" + me.encode() + other.encode() + b"".join(map(_short, values)), hashlib.sha256).digest()


# ── how it is written ────────────────────────────────────────────────────────────────────────────────────────────
ELEMENT, EXPONENT = 768, 64   # hex digits


def element(n: int) -> str:
    return f"{n:0{ELEMENT}x}"


def proof_text(proof: tuple[int, int]) -> list[str]:
    return [element(proof[0]), f"{proof[1]:0{EXPONENT}x}"]


def read_number(text, digits: int, below: int) -> int:
    """Exactly so many small hex digits: anything else that Python would take for a number has no business here."""
    if not (isinstance(text, str) and len(text) == digits and set(text) <= set("0123456789abcdef")):
        raise Unfit("not a number of that length")
    n = int(text, 16)
    if n >= below:
        raise Unfit("too large")
    return n


def proof_of(pair) -> tuple[int, int]:
    if not (isinstance(pair, list) and len(pair) == 2):
        raise Unfit("not a proof")
    return read_number(pair[0], ELEMENT, P), read_number(pair[1], EXPONENT, Q)


def fields(line: bytes) -> dict:
    try:
        o = json.loads(line.decode())
    except (ValueError, RecursionError):   # the latter from Python 3.10 and 3.11, for a line that is all brackets
        raise Unfit("not JSON") from None
    if not isinstance(o, dict):
        raise Unfit("not an object")
    return o


def text(value) -> str:
    """A text that can be written down. JSON may hold half a letter, which nothing here can encode, and one such line from a stranger ended the tool."""
    return value.encode(errors="replace").decode() if isinstance(value, str) else ""


def line_of(message: dict) -> bytes:
    return json.dumps(message, separators=(",", ":")).encode()


# ── keys ─────────────────────────────────────────────────────────────────────────────────────────────────────────
class Keys:
    """What the shared number gives (HKDF with SHA-256): a key for each purpose. The four lines go into them as they were on the wire, so a line that was
    changed on the way, though it says the same, leaves the two sides with different keys."""

    def __init__(self, k: int, lines: list[bytes]):
        self._k = k.to_bytes(ELEMENT // 2, "big")
        told = hashlib.sha256(b"".join(struct.pack(">I", len(l)) + l for l in lines)).digest()
        self._root = hmac.new(told, self._k, hashlib.sha256).digest()
        self._used: set[str] = set()

    def key(self, purpose: str) -> bytes:
        return hmac.new(self._root, f"yorahm-pair-2 {purpose}".encode() + b"\x01", hashlib.sha256).digest()

    def number(self) -> int:
        """The two digits on both screens. From the shared number alone, which nobody can change once line 2 is out: were the lines in it too, somebody who
        knows the code could word line 3 in other ways until both screens agree."""
        return int.from_bytes(hmac.new(b"yorahm-pair-2 number", self._k, hashlib.sha256).digest()[:8], "big") % 100

    def _cipher(self, who: str, text: bytes) -> bytes:
        return bytes(a ^ b for a, b in zip(text, hashlib.shake_256(self.key(who + " cipher")).digest(len(text))))

    def _mac(self, who: str, text: bytes) -> bytes:
        return hmac.new(self.key(who + " mac"), text, hashlib.sha256).digest()

    def seal(self, who: str, message: dict) -> bytes:
        """who = "phone" or "pc", who says it."""
        if who in self._used:
            raise AssertionError("one line for each key: a second one would give away both")
        self._used.add(who)
        hidden = self._cipher(who, line_of(message))
        return line_of({"sealed": base64.b64encode(hidden + self._mac(who, hidden)).decode()})

    def open(self, who: str, line: bytes) -> dict:
        try:
            raw = base64.b64decode(fields(line)["sealed"], validate=True)
        except (KeyError, TypeError, ValueError):
            raise Unfit("not sealed") from None
        hidden, shown = raw[:-32], raw[-32:]
        if not hmac.compare_digest(shown, self._mac(who, hidden)):
            raise Unfit("not sealed with this key")
        return fields(self._cipher(who, hidden))


class Exchange:
    """The PC's side of one call. draw gives the secret numbers; tests give their own."""

    def __init__(self, code: str, draw=below_q):
        self._s = int.from_bytes(code.encode("ascii"), "big")
        self._draw, self.keys = draw, None

    def line2(self, line1: bytes) -> bytes:
        """The answer to the first line. Everything in it is checked before anything is made of it."""
        o = fields(line1)
        self._g1, self._g2 = read_number(o.get("g1"), ELEMENT, P), read_number(o.get("g2"), ELEMENT, P)
        check(G, self._g1, proof_of(o.get("p1")), PHONE)
        check(G, self._g2, proof_of(o.get("p2")), PHONE)
        x3, self._x4 = self._draw(), self._draw()
        self._g3, self._g4 = pow(G, x3, P), pow(G, self._x4, P)
        p3, p4 = prove(G, self._g3, x3, PC, self._draw), prove(G, self._g4, self._x4, PC, self._draw)
        base, secret = self._g1 * self._g2 * self._g3 % P, self._x4 * self._s % Q
        if base == 1:
            raise Unfit("base")
        b = pow(base, secret, P)
        pb = prove(base, b, secret, PC, self._draw)
        self._lines = [line1, line_of({"g3": element(self._g3), "g4": element(self._g4), "p3": proof_text(p3), "p4": proof_text(p4),
                                       "b": element(b), "pb": proof_text(pb)})]
        return self._lines[1]

    def line4(self, line3: bytes) -> bytes | None:
        """The PC's own proof, once the phone's holds; from then on there are [keys]. None = the phone has another code."""
        o = fields(line3)
        a, theirs = read_number(o.get("a"), ELEMENT, P), o.get("tag")
        read_number(theirs, EXPONENT, 1 << 256)
        check(self._g1 * self._g3 * self._g4 % P, a, proof_of(o.get("pa")), PHONE)
        k = pow(a * pow(self._g2, -self._x4 * self._s % Q, P), self._x4, P)
        if not hmac.compare_digest(bytes.fromhex(theirs), tag(k, PHONE, PC, self._g1, self._g2, self._g3, self._g4)):
            return None
        self._lines += [line3, line_of({"tag": tag(k, PC, PHONE, self._g3, self._g4, self._g1, self._g2).hex()})]
        self.keys = Keys(k, self._lines)
        return self._lines[3]


# ── the app of 0.2.x ─────────────────────────────────────────────────────────────────────────────────────────────
# Not JSON on purpose: that app has no words for this, but it shows what it could not read.
OLD_APP = b"Update the Yorahm app on this phone, then pair again"


def old_code_fits(o: dict, code: str) -> bool:
    """Its first line carried a MAC keyed by the code itself, so whoever sees that line finds the code within a second."""
    nonce, key, mac = (text(o.get(name)).encode() for name in ("nonce", "publicKey", "mac"))
    return hmac.compare_digest(mac, hmac.new(code.encode(), b"|".join((b"phone", nonce, key)), hashlib.sha256).hexdigest().encode())


# ── callers ──────────────────────────────────────────────────────────────────────────────────────────────────────
class Caller:
    """Somebody who has called. What takes too long counts as gone, however steadily it trickles in."""

    def __init__(self, conn: socket.socket):
        self._conn, self._held = conn, bytearray()
        self.peer, self.dialled = conn.getpeername()[0], conn.getsockname()[0]

    def fileno(self) -> int:
        return self._conn.fileno()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self._conn.close()

    def more(self) -> bytes | None:
        """Takes in what is there; a line, once it is whole."""
        try:
            came = self._conn.recv(65536)
        except OSError:
            raise Gone("lost") from None
        if not came:
            raise Gone("hung up")
        self._held += came
        return self._line()

    def _line(self) -> bytes | None:
        line, end, rest = self._held.partition(b"\n")
        if len(line) > LINE:
            raise Gone("too long")
        if not end:
            return None
        self._held = rest
        return bytes(line)

    def line(self, seconds: float) -> bytes:
        until, line = time.monotonic() + seconds, self._line()
        while line is None:
            left = until - time.monotonic()
            if left <= 0:
                raise Gone("too slow")
            self._conn.settimeout(left)
            line = self.more()
        return line

    def say(self, line: bytes) -> None:
        try:
            self._conn.settimeout(NEXT)
            self._conn.sendall(line + b"\n")
        except OSError:
            raise Gone("lost") from None

    def say_if_there(self, line: bytes) -> None:
        try:
            self.say(line)
        except Gone:
            pass

    def gone(self) -> bool:
        """Has hung up already, or goes on talking although it is not its turn. Asked before anything is told or done for it. What has come is taken in: the
        end stands behind it, and would not be seen."""
        try:
            while len(self._held) <= LINE and select.select([self._conn], [], [], 0)[0]:
                came = self._conn.recv(65536)
                if not came:
                    return True
                self._held += came
        except OSError:
            return True
        return len(self._held) > LINE


class _Queue:
    """Everybody who has called and not said a whole first line yet. They are heard side by side, so one who says nothing keeps nobody waiting."""

    def __init__(self, listening: list[socket.socket]):
        self._listening, self._until = listening, {}

    def next(self, end: float) -> tuple[Caller, bytes] | None:
        """The next one who has; None when it is too late."""
        while (now := time.monotonic()) < end:
            patience = max(0.0, min([end, *self._until.values()]) - now)
            for ready in select.select([*self._listening, *self._until], [], [], patience)[0]:
                if ready in self._listening:
                    self._let_in(ready)
                    continue
                if ready not in self._until:   # it has made room for the one that was let in just now
                    continue
                try:
                    line = ready.more()
                except Gone:
                    self._drop(ready)
                    continue
                if line is not None:
                    del self._until[ready]
                    return ready, line
            # Only now: while another call was going on nobody listened to these, and what they said meanwhile has just been taken in.
            for late in [c for c, until in self._until.items() if until <= time.monotonic()]:
                self._drop(late)
        return None

    def _let_in(self, door: socket.socket) -> None:
        try:
            conn = door.accept()[0]
        except OSError:
            return
        try:
            caller = Caller(conn)
        except OSError:   # it has left again
            conn.close()
            return
        # The oldest makes room: a phone speaks at once.
        if len(self._until) >= MOST_WAITING:
            self._drop(next(iter(self._until)))
        self._until[caller] = time.monotonic() + FIRST

    def _drop(self, caller: Caller) -> None:
        del self._until[caller]
        caller.__exit__()

    def close(self) -> None:
        """Nobody else is let in or listened to."""
        for door in self._listening:
            door.close()
        for c in list(self._until):
            self._drop(c)


# ── one pairing ──────────────────────────────────────────────────────────────────────────────────────────────────
# Why it is over. What [serve]'s meet returns is one of the person's reasons, and serve hands it on.
TIME, NO_TRIES, OLD, LEFT = "time", "tries", "old app", "left"


class Phone:
    """A caller that has shown that it knows the code."""

    def __init__(self, told: dict, number: int, caller: Caller):
        self.device, self.key, self.number, self.caller = text(told.get("device")), text(told.get("publicKey")), number, caller


def serve(listening: list[socket.socket], code: str, meet, say=print, window: float = WINDOW) -> str:
    """One pairing: one code, one count of tries and one window, whatever number of sockets it is offered on; they are closed as soon as the code is used up.
    meet(phone) asks the person and registers the phone; it returns why the pairing is over and what the phone is told about it."""
    end, tries = time.monotonic() + window, 0
    queue = _Queue(listening)
    try:
        while tries < TRIES:
            called = queue.next(end)
            if called is None:
                return TIME
            caller, line1 = called
            with caller:
                try:
                    o = fields(line1)
                    if o.get("op") == "pair":
                        fits = old_code_fits(o, code)
                        caller.say_if_there(OLD_APP)
                        if fits:
                            return OLD
                        # A guess like any other. Were it free, somebody on the way could try every code here in half a minute (measured), and then
                        # speak to the phone as if it were this PC.
                        tries += 1
                        say(f"A call from an app that is too old, with another code ({tries}/{TRIES})")
                        continue
                    if o.get("yorahm-pair") != 2:
                        if "yorahm-pair" in o:
                            caller.say_if_there(line_of({"error": "version", "speaks": 2}))
                        continue
                    exchange = Exchange(code)
                    line2 = exchange.line2(line1)
                except Unfit:
                    continue
                if caller.gone():   # while it waited for its turn; it has learned nothing
                    continue
                # Counted as soon as it can have learned something, however it ends: one who knows the code could otherwise hang up and call again until
                # the numbers agree.
                tries += 1
                try:
                    caller.say(line2)
                    line4 = exchange.line4(caller.line(NEXT))
                except Gone:
                    say(f"A call that broke off ({tries}/{TRIES})")
                    continue
                except Unfit:
                    line4 = None
                if line4 is None:
                    caller.say_if_there(line_of({"error": "code"}))
                    say(f"A call with the wrong code ({tries}/{TRIES})")
                    continue
                queue.close()   # the code is used up, however it goes on
                return _met(caller, line4, exchange.keys, meet)
        return NO_TRIES
    finally:
        queue.close()


def _met(caller: Caller, line4: bytes, keys: Keys, meet) -> str:
    try:
        caller.say(line4)
        phone = Phone(keys.open("phone", caller.line(NEXT)), keys.number(), caller)
    except (Gone, Unfit):
        return LEFT
    why, answer = meet(phone)
    try:
        caller.say(keys.seal("pc", answer))
    except Gone:
        return LEFT
    return why

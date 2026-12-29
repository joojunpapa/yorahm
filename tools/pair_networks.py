"""A machine's addresses: how they are written, which of its own count, and from where its key line lets the phone in (D180). For tools/yorahm_pair.py and
tools/pair_setup.py. Nothing here asks a machine or a name server: what they say comes in as it is.

How an address is written and what kind it is, the app knows by lists of its own (ssh/src/main/kotlin/com/yorahm/ssh/Address.kt); the tests of both sides
read ssh/src/test/resources/addresses.json. Standard library only.
"""

import ipaddress
import re
from typing import NamedTuple

# ── as text ──────────────────────────────────────────────────────────────────────────────────────────────────────
VPN, PRIVATE, PUBLIC, LOOPBACK, NEVER = "vpn", "private", "public", "this phone", "never"
VPN_NAME, HOME_NAME, NAME = "vpn name", "home name", "name"
SSH_PORT, MOST = 22, 8


def _nets(*texts: str) -> list:
    return [ipaddress.ip_network(t) for t in texts]


VPN_RANGES = _nets("100.64.0.0/10", "fd7a:115c:a1e0::/48")   # Tailscale's; Headscale and NetBird use them as well
PRIVATE_RANGES = _nets("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "fc00::/7")
# In order: the first range that has an address decides. Python's own is_private and the like draw other lines, and not the same in every version.
_KINDS = [(NEVER, _nets("0.0.0.0/8", "169.254.0.0/16", "224.0.0.0/3", "::/128", "::ffff:0:0/96", "fe80::/10", "ff00::/8")),
          (LOOPBACK, _nets("127.0.0.0/8", "::1/128")), (VPN, VPN_RANGES), (PRIVATE, PRIVATE_RANGES)]
_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9.-]{0,252}")
_HOME_ENDINGS = (".local", ".lan", ".home", ".internal", ".home.arpa")


class Unreadable(ValueError):
    """part = the piece that is no address; None when there is none at all, or more than [MOST]."""

    def __init__(self, part: str | None):
        super().__init__(part)
        self.part = part


class Address(NamedTuple):
    host: str
    port: int = SSH_PORT

    def __str__(self) -> str:
        return self.host if self.port == SSH_PORT else f"[{self.host}]:{self.port}" if ":" in self.host else f"{self.host}:{self.port}"

    @property
    def kind(self) -> str:
        return kind(self.host)


def ip(text: str):
    """An IP address, or None. One with a zone (fe80::1%eth0) means something on one machine only."""
    try:
        return None if "%" in text else ipaddress.ip_address(text)
    except ValueError:
        return None


def bare(text: str) -> str:
    """The same address always in the same words, and without the zone: one end of a cable calls it eth0 and the other wlan0."""
    return str(ip(text.partition("%")[0]) or text)


def _within(a, nets) -> bool:
    return any(a.version == n.version and a in n for n in nets)


def kind(host: str) -> str:
    a = ip(host)
    if a is not None:
        return next((k for k, nets in _KINDS if _within(a, nets)), PUBLIC)
    if not _NAME.fullmatch(host) or re.fullmatch(r"[0-9.]+", host):
        return NEVER
    name = host.lower().rstrip(".")
    return VPN_NAME if name.endswith(".ts.net") else HOME_NAME if "." not in name or name.endswith(_HOME_ENDINGS) else NAME


def _one(text: str) -> Address:
    m = re.fullmatch(r"\[([^\[\]]*:[^\[\]]*)\](?::([0-9]{1,5}))?", text) if text.startswith("[") else \
        re.fullmatch(r"([^:]+):([0-9]{1,5})", text) if text.count(":") == 1 else None
    a = Address(m[1], int(m[2] or SSH_PORT)) if m else Address(text)
    if not 1 <= a.port <= 65535 or a.kind == NEVER:
        raise Unreadable(text)
    return a


def read(text: str) -> list[Address]:
    """Several, separated by commas or spaces. One bad part refuses all of them, so that nothing goes missing without a word."""
    found = list(dict.fromkeys(_one(part) for part in re.split(r"[,\s]+", text) if part))
    if not 1 <= len(found) <= MOST:
        raise Unreadable(None)
    return found


def show(addresses: list[Address]) -> str:
    return ", ".join(map(str, addresses))


# ── a machine's own ──────────────────────────────────────────────────────────────────────────────────────────────
class Own(NamedTuple):
    """An address that a machine has on one of its interfaces, where others can reach it."""
    address: str
    device: str
    tunnel: bool       # a VPN of whatever kind
    networks: tuple    # who else is there; for a tunnel also what lies behind it
    changes: bool      # from DHCP
    assumed: bool = False   # how large that network is, the machine could not say

    @property
    def kind(self) -> str:
        return kind(self.address)

    @property
    def providers(self) -> bool:
        """In Tailscale's range and on an ordinary card: a carrier's or a cloud's own address, which looks like a VPN's and is none."""
        return self.kind == VPN and not self.tunnel


def near(address: str):
    """The network around an address of which no more is known."""
    return ipaddress.ip_network(f"{address}/{24 if '.' in address else 64}", strict=False)


def _behind(routes: list, device: str, version: int) -> list:
    """The private networks that a tunnel leads to, of the same family as the addresses that they are for."""
    to = [ipaddress.ip_network(r["dst"], strict=False) for r in routes
          if r.get("dev") == device and r.get("type", "unicast") == "unicast" and r.get("dst", "default") != "default"]
    return [n for n in to if n.version == version and any(n.subnet_of(p) for p in PRIVATE_RANGES if p.version == version)]


def _without_ip(said: dict) -> list[Own]:
    """A Mac, or a very small system. What there is to know: Tailscale's own word, and the address on the way out."""
    found = [Own(a, "", True, (VPN_RANGES[0],), False) for a in said.get("tailscale") or [] if kind(a) == VPN]
    out, length = said.get("outward"), (said.get("masks") or {}).get(said.get("outward"), 32)
    if not out or out in [f.address for f in found]:
        return found
    if kind(out) != PRIVATE:
        return [*found, Own(out, "", False, (), False)]
    known = length < 31
    return [*found, Own(out, "", False, (ipaddress.ip_network(f"{out}/{length}", strict=False) if known else near(out),), False, assumed=not known)]


def own_addresses(said: dict, version: int = 4) -> list[Own]:
    """Those of a machine's addresses at which a phone may find it, the VPN's first: they are the ones that survive leaving the house (D85). IPv4: a person
    who wants an IPv6 address writes it, and version = 6 tells whether the machine has it. Left out is what containers and virtual machines have among
    themselves, and a tunnel that only leads to the internet. said = what the machine said of itself (pair_on_machine.look)."""
    links, routes, cards = said.get("links") or [], said.get("routes") or [], set(said.get("devices") or [])
    vpn = next(r for r in VPN_RANGES if r.version == version)
    if not links:
        return _without_ip(said) if version == 4 else []

    def made(link) -> str | None:
        return (link.get("linkinfo") or {}).get("info_kind")

    def card(link) -> bool:
        """A real one, or a virtual machine's: only those have a device behind them. VirtualBox's and VMware's own networks have neither device nor kind."""
        return link["ifname"] in cards or made(link) in ("bond", "team", "vlan")

    out = {hop.get("dev") for r in routes if r.get("dst") == "default" and r.get("type", "unicast") == "unicast" for hop in [r, *r.get("nexthops", [])]}
    found = []
    for link in links:
        name, kind_of = link["ifname"], made(link)
        if "UP" not in link.get("flags", []) or link.get("link_type") == "loopback" or link.get("master"):
            continue
        # A modem has no address on its wire either (none, ppp); it is told from a tunnel by being a card, or by being the way out.
        tunnel = not card(link) and (kind_of in ("tun", "wireguard") or link.get("link_type") == "none" or link.get("link_type") == "ppp" and name not in out)
        if not (tunnel or card(link) or name in out or kind_of == "bridge" and any(p.get("master") == name and card(p) for p in links)):
            continue
        for a in link.get("addr_info", []):
            if a.get("family") != ("inet" if version == 4 else "inet6") or a.get("scope", "global") != "global" or kind(a["local"]) == NEVER:
                continue
            here = ipaddress.ip_interface(f"{a['local']}/{a['prefixlen']}").network
            if tunnel and kind(a["local"]) == VPN:
                nets = [vpn]
            else:
                nets = ([here] if here.num_addresses > 2 and kind(a["local"]) != PUBLIC else []) + (_behind(routes, name, version) if tunnel else [])
            if tunnel and not nets:
                continue
            found.append((0 if tunnel and kind(a["local"]) == VPN else 1 if tunnel else 2 if name in out else 3,
                          Own(a["local"], name, tunnel, tuple(ipaddress.collapse_addresses(nets)), bool(a.get("dynamic")))))
    return [o for _, o in sorted(found, key=lambda f: f[0])]


# ── the key line ─────────────────────────────────────────────────────────────────────────────────────────────────
class Machine:
    """One of the person's machines: what pair.json says of it, and what it says of itself."""

    def __init__(self, name: str, addresses: list[Address], own: list[Own] | None = None, names: dict | None = None, sources: dict | None = None,
                 hidden: str | None = None):
        self.name, self.addresses = name, addresses
        self.own = own                  # None: it could not be asked
        self.names = names or {}        # what this PC finds for the names among its addresses
        self.sources = sources or {}    # another's host -> the addresses that this machine calls it from
        self.hidden = hidden            # every caller looks like this one to its sshd, whoever it is

    def ips(self, a: Address) -> list[str]:
        return [bare(a.host)] if ip(a.host) is not None else self.names.get(a.host, [])


def also_from(entries) -> list:
    """pair.json's alsoFrom: networks that a phone comes from and that no machine knows of. ValueError says what is wrong with an entry."""
    if not isinstance(entries, list) or not all(isinstance(e, str) for e in entries):
        raise ValueError('alsoFrom is a list of networks, like ["192.168.20.0/24"]')
    found = []
    for e in entries:
        try:
            net = ipaddress.ip_network(e)
        except ValueError:
            try:
                meant = ipaddress.ip_network(e, strict=False)
            except ValueError:
                raise ValueError(f'alsoFrom: "{e}" is no network; one looks like 192.168.20.0/24') from None
            raise ValueError(f'alsoFrom: "{e}" is one address in a network; the network is {meant}') from None
        if not any(net.version == r.version and net.subnet_of(r) for r in VPN_RANGES + PRIVATE_RANGES):
            raise ValueError(f"alsoFrom: {net} is not a network of a home, an office or a VPN")
        found.append(net)
    return found


class KeyLines:
    """The options of the phone's key on each machine. from= is one list for all of them, because a phone that comes through one machine has to be let in by
    the others. So every network in it is a door on every machine, and what a machine says of its own is not taken as it is: it may be wrong, or in other
    hands. yes(question) asks the person."""

    def __init__(self, machines: list[Machine], also=(), yes=lambda question: False):
        self._yes = yes
        self.doors: dict = {}               # network -> who brought it in
        self.open: dict[str, str] = {}      # a machine whose line can name no networks -> why
        self.notes: list[str] = []
        self._assumed: list = []            # (machine, network) where it could not say how large that is
        for net in also:
            if net in VPN_RANGES or self._narrow(net) or yes(f"alsoFrom in pair.json has {net}, which is {_size(net)}. Let this phone's key in from all of it?"):
                self._door(net, "alsoFrom")
        for m in machines:
            for a in m.addresses:
                self._way(m, a)
        for m in machines:
            for o in machines:
                if o is not m:
                    self._between(m, o)
        for name, net in self._assumed:
            if not any(net != door and net.version == door.version and net.subnet_of(door) for door in self.doors):
                self.notes.append(f"{name} can't say how large its network is, so only {net} was taken. If yours is larger, write it into pair.json as alsoFrom.")
        for m in machines:
            if m.name not in self.open and not self.doors:
                self.open[m.name] = f"nothing is known of the network that {m.name} is in"

    @property
    def only_vpn(self) -> bool:
        """Nothing but Tailscale's range, as it always was: there is nothing to tell."""
        return not self.open and not self.notes and list(self.doors) == [VPN_RANGES[0]]

    def options(self, name: str) -> str:
        """Networks as they are, never an address in one: sshd refuses the whole list for a single entry of that sort."""
        nets = ",".join(str(n) for v in (4, 6) for n in ipaddress.collapse_addresses(n for n in self.doors if n.version == v))
        return "restrict" if name in self.open else f'restrict,from="{nets}"'

    def phone(self, came: str, dialled: str, machines: list[Machine]) -> str | None:
        """The phone pairs from a network that is not in the list yet: a VPN that ends on the router, say, which no machine knows. It is let in from there
        too, if it called an address that it will call later as well."""
        if kind(came) not in (VPN, PRIVATE) or self._covered(came) or not any(dialled in m.ips(a) for m in machines for a in m.addresses):
            return None
        net = near(came)
        self._door(net, "this phone now")
        return str(net)

    def shown(self) -> list[str]:
        """The doors, each with whoever brought it in."""
        return [f"{net}  ({', '.join(who)})" for net, who in sorted(self.doors.items(), key=lambda d: (d[0].version, d[0]))]

    # ── one address ──
    def _way(self, m: Machine, a: Address) -> None:
        if m.hidden:
            self.open.setdefault(m.name, f"{m.name} sees every caller as {m.hidden}: something in front of its SSH server, "
                                         "a container or a proxy, hides where they come from")
            return
        what, ips = a.kind, m.ips(a)
        at_home = [i for i in ips if kind(i) in (VPN, PRIVATE)]
        # IPv4 as everywhere else: a name for both is called at the one when the other is refused.
        at_home = [i for i in at_home if "." in i] or at_home
        # Only an address at home can be the inside of an opened port. One in a VPN is used from outside as well, through the VPN, and whoever is asked says so.
        inside = [i for i in at_home if kind(i) == PRIVATE and not any(o.address == i and o.tunnel for o in m.own or [])]
        if what == PUBLIC or what in (NAME, HOME_NAME) and not at_home and any(kind(i) == PUBLIC and "." in i for i in ips):
            self.open.setdefault(m.name, f"{m.name} can be reached from the internet ({a})")
        elif what == NAME and not at_home:
            self.open.setdefault(m.name, f"{m.name} counts as reachable from the internet, because this PC doesn't know {a.host}")
        elif what == NAME and inside and self._yes(f"{a.host} is {inside[0]} here. Does that name also lead to {m.name} from the internet without a VPN, through a port that you opened?"):
            self.open.setdefault(m.name, f"{m.name} can be reached from the internet ({a})")
        elif at_home:
            for i in at_home:
                self._address(m, i)
        else:   # a name for the home or the VPN that this PC does not know: it stands for one of the machine's own addresses
            own = [o for o in m.own or [] if (o.kind == VPN) == (what == VPN_NAME) and o.kind in (VPN, PRIVATE) and not o.providers]
            for o in own:
                self._address(m, o.address)
            if not own and what == VPN_NAME:
                self._door(VPN_RANGES[0], m.name)
            elif not own:
                self.notes.append(f"{m.name}: this PC doesn't know {a.host}, so the network it is in isn't known. Write its address, or the network as alsoFrom.")

    def _address(self, m: Machine, address: str) -> None:
        here = next((o for o in m.own or [] if o.address == address), None)
        if kind(address) == VPN and not (here and here.providers):
            nets = [next(r for r in VPN_RANGES if _within(ip(address), [r]))]
        else:
            nets = self._bounded(m, address, list(here.networks)) if here else []
        if here and here.assumed:
            self._assumed += [(m.name, net) for net in nets]
        for net in nets or [near(address)]:
            self._door(net, m.name)

    def _bounded(self, m: Machine, address: str, nets: list) -> list:
        """Half the internet would be no limit at all, on every machine; and neither would it be in many small pieces, so they are measured together. None
        that count = the network around the address."""
        wrong = [n for n in nets if not any(n.version == r.version and n.subnet_of(r) for r in VPN_RANGES + PRIVATE_RANGES)]
        if wrong:
            self.notes.append(f"{m.name} says that {address} is in {_several(wrong)}, which can't be right. Counted as {near(address)}.")
            return []
        if self._narrow(*nets) or self._yes(f"{m.name} says that {address} is in {_several(nets)}, which is {_size(*nets)}. Let this phone's key in from all of it? "
                                            f"(n = only from {near(address)})"):
            return nets
        return []

    @staticmethod
    def _narrow(*nets) -> bool:
        """No more than a /16, or a /48 of IPv6, in all."""
        return all(sum(n.num_addresses for n in nets if n.version == v) <= most for v, most in ((4, 1 << 16), (6, 1 << 80)))

    # ── from machine to machine ──
    def _between(self, m: Machine, o: Machine) -> None:
        """Any machine can be the one that the phone goes through, and then the others see that one's address. It need not be in a network of theirs: two
        houses may have a tunnel between them that nobody lists."""
        if o.name in self.open:
            return
        providers = [own.address for own in m.own or [] if own.providers]
        for a in o.addresses:
            # On a machine whose VPN is off just now, the way to a VPN address leads out into the internet.
            through_vpn = a.kind == VPN_NAME or VPN in map(kind, o.ips(a))
            for source in m.sources.get(a.host, [])[:2]:   # one of each family is all that there can be
                if source not in providers and kind(source) in ((VPN,) if through_vpn else (VPN, PRIVATE)) and not self._covered(source):
                    self._door(ipaddress.ip_network(source), f"{m.name} on its way to {o.name}")

    def _covered(self, address: str) -> bool:
        return _within(ip(address), self.doors)

    def _door(self, net, who: str) -> None:
        names = self.doors.setdefault(net, [])
        if who not in names:
            names.append(who)


def _size(*nets) -> str:
    return f"{sum(n.num_addresses for n in nets):,} addresses" if all(n.version == 4 for n in nets) else "a very large network"


def _several(nets: list) -> str:
    return ", ".join(map(str, nets[:4])) + (f" and {len(nets) - 4} more" if len(nets) > 4 else "")

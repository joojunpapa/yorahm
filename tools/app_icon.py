#!/usr/bin/env python3
"""The app icon (D166): a Newton's cradle drawn from shapes in code — the one chosen (APP), the candidates
before it, and the Android files made from APP.

Run on the PC:  python3 tools/app_icon.py          (writes APP into app/src/main/res: launcher layers, themed-icon
                                                    layer, status-bar icon, background colour)
                python3 tools/app_icon.py --check   (exit 1 if those files are not what APP makes)
Previews need Pillow and are drawn by a separate tool.

Method: shapes in code, not an image
model, so every size, the themed-icon layer and the status-bar silhouette come from the same numbers.
Every candidate is drawn on the adaptive icon's 108-unit grid; the mark must stay inside the 66-unit safe circle
(checked in code below, not by eye). Standard library only: the ledger's app_icon check loads this file.
"""
import math
import sys
from dataclasses import dataclass
from pathlib import Path

# Colours are the app's own: Theme.kt Cream tokens. Change them there and here together.
CREAM = "#F5EFE3"      # Cream.background — the signature colour (D165)
INK = "#2B2620"        # Cream.text
BLUE = "#2F6DB5"       # Cream.working

GRID = 108             # adaptive icon layer
SAFE_R = 33            # the 66-unit circle every launcher mask keeps
VIEW = 72              # what a launcher shows of the layer (centre 72 of 108)
SS = 4                 # supersampling, for anti-aliased circles


@dataclass
class Ball:
    x: float
    y: float
    r: float
    colour: str


@dataclass
class Stroke:
    x1: float
    y1: float
    x2: float
    y2: float
    w: float
    colour: str


@dataclass
class Curve:
    """A string bent by hand: a quadratic Bézier from (x1, y1) to (x2, y2), pulled towards (cx, cy)."""
    x1: float
    y1: float
    cx: float
    cy: float
    x2: float
    y2: float
    w: float
    colour: str


@dataclass
class Blob:
    """A filled shape with holes: polys[0] is the outline, the rest are holes (even-odd, so they must not overlap).
    The outline is also stroked w wide with round joins, which rounds its sharp corners as a stroked bubble's are."""
    polys: list
    w: float
    colour: str


def points(s, steps=48):
    """The line a stroke or curve draws, as points (48 keeps the sharpest bend smooth at 340 px); a blob's outline."""
    if isinstance(s, Blob):
        return s.polys[0] + s.polys[0][:1]
    if isinstance(s, Stroke):
        return [(s.x1, s.y1), (s.x2, s.y2)]
    return [((1 - t) ** 2 * s.x1 + 2 * (1 - t) * t * s.cx + t * t * s.x2, (1 - t) ** 2 * s.y1 + 2 * (1 - t) * t * s.cy + t * t * s.y2)
            for t in (i / steps for i in range(steps + 1))]


@dataclass
class Candidate:
    key: str
    title: str
    background: str
    shapes: list
    status: list


# ── checks (code, not eyes) ───────────────────────────────────────────────────────────────────────────────
def reach(shape):
    """The farthest point of a shape from the centre of the layer."""
    c = GRID / 2
    if isinstance(shape, Ball):
        return math.hypot(shape.x - c, shape.y - c) + shape.r
    return max(math.hypot(x - c, y - c) for x, y in points(shape)) + shape.w / 2


def check(c):
    far = max(reach(s) for s in c.shapes)
    assert far <= SAFE_R, f"{c.key}: mark reaches {far:.1f} > safe {SAFE_R}"
    return far


def cradle(n, r, swing_deg, ink, swing_colour=None, bar_w=3.2, string_w=1.3, frame=False, strings="all", length_r=7,
           placed=None):
    """Front view: n touching balls, the leftmost lifted to the left. Any units — fit() places it.
    strings: "all" = a top bar and every string · "lifted" = only the lifted ball's string, no bar · "none" = balls
    only, and then the lifted one is placed rather than swung: on a real arc it is either barely raised or far from
    the row, and both read as a stray dot without a string. Close and a diameter up reads as lifted.
    placed: that placement with strings too (it then hangs from a short string, not on its arc)."""
    length = length_r * r
    xs = [(i - (n - 1) / 2) * 2 * r for i in range(n)]
    a = math.radians(swing_deg)
    placed = strings == "none" if placed is None else placed
    lifted = (xs[0] - 1.2 * r, length - 2.2 * r) if placed else (xs[0] - length * math.sin(a), length * math.cos(a))
    shapes = []
    if frame:   # posts and a base, wide enough that the lifted ball swings inside
        left, right, base = lifted[0] - r - 2.2 * bar_w, xs[-1] + r + 2.2 * bar_w + (xs[0] - lifted[0]), length + r + 2.5 * bar_w
        shapes += [Stroke(left, 0, left, base, bar_w, ink), Stroke(right, 0, right, base, bar_w, ink),
                   Stroke(left - bar_w, base, right + bar_w, base, bar_w, ink), Stroke(left, 0, right, 0, bar_w, ink)]
    elif strings == "all":
        shapes.append(Stroke(xs[0] - r * 0.6, 0, xs[-1] + r * 0.6, 0, bar_w, ink))
    for i, x in enumerate(xs):
        bx, by = lifted if i == 0 else (x, length)
        colour = swing_colour if (i == 0 and swing_colour) else ink
        strung = strings == "all" or (strings == "lifted" and i == 0)
        shapes += ([Stroke(x, 0, bx, by, string_w, ink)] if strung else []) + [Ball(bx, by, r, colour)]
    return shapes


def bounds(shapes):
    def edges(s, axis):
        if isinstance(s, Ball):
            c = s.x if axis == 0 else s.y
            return c - s.r, c + s.r
        v = [p[axis] for p in points(s)]
        return min(v) - s.w / 2, max(v) + s.w / 2
    xs = [v for s in shapes for v in edges(s, 0)]
    ys = [v for s in shapes for v in edges(s, 1)]
    return min(xs), min(ys), max(xs), max(ys)


def moved(shapes, k, dx, dy):
    """Scaled by k about the origin, then shifted."""
    def one(s):
        if isinstance(s, Ball):
            return Ball(s.x * k + dx, s.y * k + dy, s.r * k, s.colour)
        if isinstance(s, Blob):
            return Blob([[(x * k + dx, y * k + dy) for x, y in poly] for poly in s.polys], s.w * k, s.colour)
        if isinstance(s, Curve):
            return Curve(s.x1 * k + dx, s.y1 * k + dy, s.cx * k + dx, s.cy * k + dy, s.x2 * k + dx, s.y2 * k + dy, s.w * k, s.colour)
        return Stroke(s.x1 * k + dx, s.y1 * k + dy, s.x2 * k + dx, s.y2 * k + dy, s.w * k, s.colour)
    return [one(s) for s in shapes]


def fit(shapes, radius=SAFE_R - 0.5, ball=None):
    """Centres the mark's box on the layer, then grows it until its farthest point touches the safe circle — or,
    with ball, until the balls have that radius."""
    x0, y0, x1, y1 = bounds(shapes)
    centred = moved(shapes, 1, GRID / 2 - (x0 + x1) / 2, GRID / 2 - (y0 + y1) / 2)
    k = ball / next(s.r for s in centred if isinstance(s, Ball)) if ball else radius / max(reach(s) for s in centred)
    return moved(centred, k, GRID / 2 * (1 - k), GRID / 2 * (1 - k))


def classic(n, ink, **style):
    """The launcher mark, and a three-ball version for the status bar (five balls blur into a comb at 24 dp)."""
    return cradle(n, 4.2, ink=ink, **style), cradle(min(n, 3), 4.2, ink=ink, **{**style, "string_w": 2.2, "bar_w": 3.6})


def candidate(key, title, background, marks, ball=None, placed=False):
    """placed: the mark is already in layer coordinates (drawn to a sketch), so it is not re-fitted."""
    mark, status = marks
    return Candidate(key, title, background, mark if placed else fit(mark, ball=ball), fit(status))


def sketch(ink, r, row=4, bow=0.0, at=0.5):
    """The sketch (2026-12-04, drawn over N): the row low, the lifted ball high on the left, and one long string
    from it to the top middle. Layer coordinates, measured from the sketch and then moved as asked (everything
    lower, the left ball higher) — it does not hang from a real pivot, and is not meant to (the mismatch catches the eye).
    bow bends the string sideways, for a hand-drawn line; at moves where it bends most along the string
    (0 = at the ball, 1 = at the top, 0.5 = the middle)."""
    row_y, first_x = 70.0, 47.3
    (bx, by), (tx, ty) = (31.9, 55.0), (56.0, 30.0)
    mx, my = bx + (tx - bx) * at, by + (ty - by) * at
    nx, ny = ty - by, bx - tx
    k = 2 * bow / math.hypot(nx, ny)
    string = Curve(bx, by, mx + nx * k, my + ny * k, tx, ty, 1.5, ink)
    return [string, Ball(bx, by, r, ink)] + [Ball(first_x + 2 * r * i, row_y, r, ink) for i in range(row)]


def ball_radius(c):
    return max(s.r for s in c.shapes if isinstance(s, Ball))


CLASSIC = candidate("A", "A 클래식", CREAM, classic(5, INK, swing_deg=38))
BEADS = ball_radius(CLASSIC) * 1.2    # 2026-12-04: balls only, a little bigger than A's

# Colours to try beyond the app's palette (2026-12-04: other colours than cream too). Picking one that is
# not in Theme.kt means choosing it for the app too (D165 made cream the signature colour).
GROUNDS = [("검정", "#000000"), ("남보라 #09003d", "#09003D"), ("잉크 (앱 글자색)", INK), ("남색 (옛 아이콘)", "#13294B"),
           ("숲", "#1E3A2F"), ("와인", "#4A1D24")]
BALLS = [("크림", CREAM), ("황동", "#D8B46A"), ("강철", "#C7CDD4"), ("주황", "#F0874A")]


def prompt_lines(x, y, h):
    """A terminal prompt 「>_」 with its top-left at (x, y), h tall, as two polylines: the 「>」 and the 「_」."""
    return [[(x, y), (x + 0.55 * h, y + h / 2), (x, y + h)], [(x + 0.85 * h, y + h), (x + 1.5 * h, y + h)]]


def prompt(x, y, h, colour, w=2.6):
    """The prompt drawn in strokes like the string."""
    return [Stroke(*a, *b, w, colour) for line in prompt_lines(x, y, h) for a, b in zip(line, line[1:])]


def arc(cx, cy, r, start, sweep=90, steps=6):
    return [(cx + r * math.cos(math.radians(start + sweep * i / steps)), cy + r * math.sin(math.radians(start + sweep * i / steps)))
            for i in range(steps + 1)]


def outline(line, w, steps=8):
    """The outline of a polyline stroked w wide with round caps and joins, as one polygon — a hole is cut with it,
    since an Android vector cannot erase with a stroke."""
    r = w / 2

    def angle(a, b):
        return math.degrees(math.atan2(b[1] - a[1], b[0] - a[0]))

    def side(pts):
        """One side, going along pts, then the cap round its end."""
        out = []
        for i in range(len(pts) - 1):
            a, b = pts[i], pts[i + 1]
            n = math.radians(angle(a, b) - 90)
            ox, oy = r * math.cos(n), r * math.sin(n)
            if i == 0:
                out.append((a[0] + ox, a[1] + oy))
            if i + 2 < len(pts):
                turn = (angle(b, pts[i + 2]) - angle(a, b) + 180) % 360 - 180
                if turn > 0:    # this side is outside the bend: round join
                    out += arc(*b, r, angle(a, b) - 90, turn, steps)
                else:           # inside the bend: where the two offset edges meet, on the normals' bisector
                    m = n + math.radians(turn / 2)
                    out.append((b[0] + r * math.cos(m) / math.cos(math.radians(turn / 2)),
                                b[1] + r * math.sin(m) / math.cos(math.radians(turn / 2))))
        a, b = pts[-2], pts[-1]
        return out + arc(*b, r, angle(a, b) - 90, 180, steps)
    return side(line) + side(line[::-1])


def bubble(x, y, w, h, colour, line=1.9, corner=3.2):
    """A speech bubble outline, its tail at the bottom left pointing down towards the cradle."""
    pts = ([(x + corner + 3.2, y + h), (x + 1.0, y + h + 3.4), (x + corner, y + h)]
           + arc(x + corner, y + h - corner, corner, 90) + arc(x + corner, y + corner, corner, 180)
           + arc(x + w - corner, y + corner, corner, 270) + arc(x + w - corner, y + h - corner, corner, 0) + [(x + corner + 3.2, y + h)])
    return [Stroke(*a, *b, line, colour) for a, b in zip(pts, pts[1:])]


def flush_bubble(x, y, w, h, corner, drop, tail_w):
    """A bubble whose tail is its left side running straight on down (drop below the body) to a point, then back
    up on a slant to the bottom edge tail_w in — a tail that sticks out is lost at status-bar size anyway."""
    return ([(x, y + h + drop), (x + tail_w, y + h)] + arc(x + w - corner, y + h - corner, corner, 90, -90)
            + arc(x + w - corner, y + corner, corner, 0, -90) + arc(x + corner, y + corner, corner, 270, -90))


def bubble_prompt(colour):
    """2026-12-05 (trial ZI of 2026-12-04): a thin speech bubble in the top-right corner with a small ">_" inside —
    the sessions are terminals, the app shows them as a conversation. As far right as the safe circle lets it."""
    return bubble(61.5, 31.0, 14.0, 10.0, colour, line=1.3, corner=3.0) + prompt(65.05, 33.7, 4.6, colour, w=1.3)


def filled_bubble_prompt(colour):
    """2026-12-05 (round 20, trial 3): the same bubble filled, the ">_" cut out of it a little
    bolder (1.8), and the status bar's tail — the left side running straight on down — so the two icons match."""
    x, y, w, h = 61.5, 31.0, 14.0, 10.0
    ph = h * 0.52
    holes = [outline(line, 1.8) for line in prompt_lines(x + (w - 1.5 * ph) / 2, y + (h - ph) / 2, ph)]
    return [Blob([flush_bubble(x, y, w, h, 3.0, 3.0, 3.0)] + holes, 1.3, colour)]


def status_bubble(colour):
    """2026-12-05 (round 19): on the status bar the row's balls give way to a filled bubble with
    the ">_" cut out of it — two balls blur into a dot at 24 dp, a bubble keeps its shape. Its tail tip sits at (51, 70),
    just below where the row was, and the bubble is 0.9 of the one first tried (21 × 15)."""
    k = 0.9
    x, w, h, drop = 51.0, 21.0 * k, 15.0 * k, 3.6 * k
    y = 70.0 - drop - h
    ph = h * 0.5
    holes = [outline(line, 2.6 * k) for line in prompt_lines(x + (w - 1.5 * ph) / 2, y + (h - ph) / 2, ph)]
    return [Blob([flush_bubble(x, y, w, h, 4.0 * k, drop, 4.0 * k)] + holes, 1.6 * k, colour)]


# The mark over the row, by name, so the ledger's app_icon check can pin which one ships. The trials that lost
# (「>_」 alone, hanja, apple, moon, moustache, butterfly, jellyfish, seahorse, notes, sprout, 「>_」 beside a bubble)
# are in git: commits 5aae068, 2dd1608, 2b648c6, 15bfa15, 5147442.
# Each also says what stands under the string on the status bar: the bubble's 1.3-unit line would be 2.5% of the icon's
# width there, a hairline, so the status bar does not get the corner mark itself.
CORNER = {"none": ("", lambda colour: [], 2, lambda colour: []),
          "bubble-prompt": (" · 말풍선 안 >_", bubble_prompt, 0, status_bubble),
          "filled-bubble-prompt": (" · 색칠 말풍선", filled_bubble_prompt, 0, status_bubble)}


def app_mark(background, balls, bow, at, corner):
    """The icon as chosen (D166): the sketch on one ground, its string bent bow at at, a corner mark in the balls'
    colour. The status bar keeps the lifted ball and its string over the corner's own status mark (or two balls in the
    row without one — four blur together at 24 dp)."""
    bend = dict(bow=bow, at=at)
    label, draw, status_row, draw_status = CORNER[corner]
    return candidate("Z", f"Z 앱 · 휨 {-bow:g} · {at:g}{label}", background,
                     (sketch(balls, BEADS, **bend) + draw(balls), sketch(balls, BEADS, row=status_row, **bend) + draw_status(balls)),
                     placed=True)


# 2026-12-04: bend 6 at 0.3 towards the ball, on ink · 2026-12-05: the prompt inside a bubble, then the bubble filled
# with the status bar's tail (trial 3 of round 20) — what the app ships. The ledger's app_icon check holds the same values.
APP = app_mark(INK, CREAM, bow=-6.0, at=0.3, corner="filled-bubble-prompt")
SHIPPED_1205 = app_mark(INK, CREAM, bow=-6.0, at=0.3, corner="bubble-prompt")
SHIPPED_1204 = app_mark(INK, CREAM, bow=-6.0, at=0.3, corner="none")


CANDIDATES = [
    APP,
    Candidate("Z1", "Z1 12-05 판 (선 말풍선)", SHIPPED_1205.background, SHIPPED_1205.shapes, SHIPPED_1205.status),
    Candidate("Z0", "Z0 12-04 판 (말풍선 없이)", SHIPPED_1204.background, SHIPPED_1204.shapes, SHIPPED_1204.status),
    CLASSIC,
    candidate("B", "B 파란 공", CREAM, classic(5, INK, swing_deg=38, swing_colour=BLUE)),
    candidate("C", "C 공 셋 크게", CREAM, classic(3, INK, swing_deg=40, bar_w=4.2, string_w=1.8)),
    candidate("D", "D 반전", INK, classic(5, CREAM, swing_deg=38, swing_colour="#7CA9E0")),
    candidate("E", "E 틀 있는", CREAM, classic(5, INK, swing_deg=34, swing_colour=BLUE, frame=True)),
    candidate("R", "R 스케치 · 곧은 줄", CREAM, (sketch(INK, BEADS), sketch(INK, BEADS, row=2)), placed=True),
    candidate("S", "S 스케치 · 살짝 휜 줄", CREAM, (sketch(INK, BEADS, bow=-2.0), sketch(INK, BEADS, row=2)), placed=True),
    candidate("T", "R · 크림 구슬", INK, (sketch(CREAM, BEADS), sketch(CREAM, BEADS, row=2)), placed=True),
    *[candidate(key, f"S · {g} · 구슬 {b}", dict(GROUNDS)[g], (sketch(dict(BALLS)[b], BEADS, bow=-2.0), sketch(dict(BALLS)[b], BEADS, row=2, bow=-2.0)), placed=True)
      for key, g, b in (("U", "검정", "크림"), ("V", "남보라 #09003d", "크림"), ("W", "잉크 (앱 글자색)", "크림"),
                        ("X", "남보라 #09003d", "황동"), ("Y", "숲", "크림"))],
    candidate("F", "F 구슬 · 크림 바탕", CREAM, classic(5, INK, swing_deg=0, strings="none"), ball=BEADS),
    candidate("G", "G 구슬 · 크림 구슬", INK, classic(5, CREAM, swing_deg=0, strings="none"), ball=BEADS),
    candidate("O", "O 호 따라 + 줄 · 크림 바탕", CREAM, classic(5, INK, swing_deg=38, strings="lifted", length_r=5)),
    candidate("Q", "O 호 따라 + 줄 · 크림 구슬", INK, classic(5, CREAM, swing_deg=38, strings="lifted", length_r=5)),
    candidate("N", "N 그대로 + 줄 · 크림 바탕", CREAM, classic(5, INK, swing_deg=0, strings="lifted", length_r=5, placed=True), ball=BEADS),
    candidate("P", "N 그대로 + 줄 · 크림 구슬", INK, classic(5, CREAM, swing_deg=0, strings="lifted", length_r=5, placed=True), ball=BEADS),
]


# ── Android files ────────────────────────────────────────────────────────────────────────────────────────────
RES = Path(__file__).resolve().parent.parent / "app/src/main/res"
GENERATED = "<!-- Made by tools/app_icon.py from APP (D166): change the drawing there and run it, not this file. -->"


def num(v):
    text = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if text == "-0" else text


def path(s, colour):
    if isinstance(s, Blob):
        def rings(polys):
            return "".join("M" + "L".join(f"{num(x)},{num(y)}" for x, y in poly) + "z" for poly in polys)
        return (f'<path android:strokeColor="{colour}" android:strokeWidth="{num(s.w)}" android:strokeLineJoin="round" '
                f'android:pathData="{rings(s.polys[:1])}" />\n        '
                f'<path android:fillColor="{colour}" android:fillType="evenOdd" android:pathData="{rings(s.polys)}" />')
    if isinstance(s, Ball):
        r = num(s.r)
        return (f'<path android:fillColor="{colour}" android:pathData="M{num(s.x - s.r)},{num(s.y)}'
                f'a{r},{r} 0 1,0 {num(2 * s.r)},0a{r},{r} 0 1,0 {num(-2 * s.r)},0z" />')
    line = (f"M{num(s.x1)},{num(s.y1)}Q{num(s.cx)},{num(s.cy)} {num(s.x2)},{num(s.y2)}" if isinstance(s, Curve)
            else f"M{num(s.x1)},{num(s.y1)}L{num(s.x2)},{num(s.y2)}")
    return (f'<path android:strokeColor="{colour}" android:strokeWidth="{num(s.w)}" android:strokeLineCap="round" '
            f'android:pathData="{line}" />')


def vector(shapes, dp, viewport, colour=None, shift=(0.0, 0.0)):
    body = "\n".join("        " + path(s, colour or s.colour) for s in shapes)
    return (f'<?xml version="1.0" encoding="utf-8"?>\n{GENERATED}\n'
            f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            f'    android:width="{dp}dp" android:height="{dp}dp" android:viewportWidth="{num(viewport)}" android:viewportHeight="{num(viewport)}">\n'
            f'    <group android:translateX="{num(shift[0])}" android:translateY="{num(shift[1])}">\n{body}\n    </group>\n</vector>\n')


def android_files(c=APP):
    """Paths under app/src/main/res and their text. The status-bar icon is alpha only, so it is the mark alone,
    cropped to its own box as the preview's status_icon does; the themed-icon layer is the same mark in white."""
    x0, y0, x1, y1 = bounds(c.status)
    box = max(x1 - x0, y1 - y0) * 1.04
    return {
        "values/ic_launcher_background.xml": f'<?xml version="1.0" encoding="utf-8"?>\n{GENERATED}\n<resources>\n'
                                             f'    <color name="ic_launcher_background">{c.background}</color>\n</resources>\n',
        "drawable/ic_launcher_foreground.xml": vector(c.shapes, GRID, GRID),
        "drawable/ic_launcher_monochrome.xml": vector(c.shapes, GRID, GRID, colour="#FFFFFF"),
        "drawable/ic_stat_sct.xml": vector(c.status, 24, box, colour="#FFFFFF", shift=(-(x0 + x1 - box) / 2, -(y0 + y1 - box) / 2)),
    }


def stale(files, res):
    return [p for p, text in files.items() if not (res / p).is_file() or (res / p).read_text(encoding="utf-8") != text]


def main():
    check(APP)
    files = android_files()
    if "--check" in sys.argv[1:]:
        old = stale(files, RES)
        print("stale: " + ", ".join(old) if old else "icon files = APP")
        sys.exit(1 if old else 0)
    for p, text in files.items():
        (RES / p).write_text(text, encoding="utf-8")
        print("wrote", RES / p)


if __name__ == "__main__":
    main()

"""Draws assets/icon.png and assets/icon.ico: the Sumika mark on its dark tile. Needs only Python."""
import math, struct, zlib


def arc(cx, cy, r, a0, a1):
    return [(cx + r * math.cos(math.radians(a0 + (a1 - a0) * i / 24)), cy + r * math.sin(math.radians(a0 + (a1 - a0) * i / 24))) for i in range(25)]


MARK = [(26, 11), (89, 11), (89, 28), (38, 40), (38, 49), (89, 37), (89, 74)] + arc(74, 74, 15, 0, 90) + \
    [(11, 89), (11, 72), (62, 60), (62, 51), (11, 63), (11, 26)] + arc(26, 26, 15, 180, 270)
MARK = [(x * .6 + 20, y * .6 + 20) for x, y in MARK]


def in_mark(x, y):
    inside = False
    for (x1, y1), (x2, y2) in zip(MARK, MARK[1:] + MARK[:1]):
        if (y1 > y) != (y2 > y) and x < (x2 - x1) * (y - y1) / (y2 - y1) + x1:
            inside = not inside
    return inside


def in_tile(x, y, r=22):
    dx, dy = max(r - x, x - (100 - r), 0), max(r - y, y - (100 - r), 0)
    return dx * dx + dy * dy <= r * r


def png(n, k=4):
    rows = b""
    for py in range(n):
        row = b"\0"
        for px in range(n):
            tile = mark = 0
            for s in range(k * k):
                x, y = (px + (s % k + .5) / k) * 100 / n, (py + (s // k + .5) / k) * 100 / n
                if in_tile(x, y):
                    tile += 1
                    mark += in_mark(x, y)
            c = mark / tile if tile else 0
            row += bytes([round(24 + 231 * c), round(24 + 231 * c), round(26 + 229 * c), round(255 * tile / (k * k))])
        rows += row
    chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">2I5B", n, n, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b"")


sizes = [16, 24, 32, 48, 64, 256]
images = [png(n) for n in sizes]
open("assets/icon.png", "wb").write(images[-1])
at = 6 + 16 * len(sizes)
head = struct.pack("<3H", 0, 1, len(sizes))
for n, d in zip(sizes, images):
    head += struct.pack("<4B2H2I", n % 256, n % 256, 0, 0, 1, 32, len(d), at)
    at += len(d)
open("assets/icon.ico", "wb").write(head + b"".join(images))

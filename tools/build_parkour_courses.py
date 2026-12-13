#!/usr/bin/env python3
"""Generate the three bundled 26.2 sky-parkour courses from scratch.

This replaces the old ``import_parkour_maps.py`` Hielke-world cropper.  The
old maps broke in-game because they were cropped from huge survival worlds:
edge liquids spilled, command blocks vanished, checkpoint pads ended up on
floating gravel, and interior "hollowing" deleted surface blocks under
flowers.  Instead of cropping, this tool deterministically *authors* three
complete, uncropped, architecturally rich courses directly as 26.2
``StructureTemplate`` NBT files plus the ``courses.json`` manifest.

Courses
-------
* ``spiral``   -- Sky Spiral Spire (quartz/deepslate/tinted-glass tower with
                  five themed spiral tiers and a gilded summit crown).
* ``volcano``  -- Inferno Caldera (basalt/blackstone crater around a fully
                  basin-contained lava pool, with a rim-gauntlet route).
* ``paradise`` -- Biome Sky Gauntlet (six sculpted floating islands linked by
                  jump bridges: plains, cherry, desert, glacier, nether, end).

Design guarantees enforced before a file is written
---------------------------------------------------
* ``DataVersion: 4903``, no command/structure/jigsaw blocks, no structure void.
* Every palette block id exists in the MC 26.2 merged jar, and every emitted
  ``Properties`` set is validated against the jar's blockstate JSON (plus a
  tiny allow-list for state-only properties such as leaves ``persistent``).
* No gravity blocks (sand/gravel/anvil/concrete powder) are emitted at all.
* Attached blocks (ladders, lanterns, chains, fences, walls, panes, bars,
  carpets, flowers, grass, end rods) must have their real support block.
* No water/lava may touch any of the six outer bbox faces, and every liquid
  must be horizontally enclosed at its own level and have a solid floor.
* Every marker pad (spawn, CP1..CP5, finish) has a solid surface block,
  passable feet/head space, at least three blocks of headroom, and a solid
  stone/deepslate sub-foundation at least two blocks thick.
* A built-in jump-physics verifier walks the full authored waypoint sequence
  (spawn -> ... -> CP1 -> ... -> CP5 -> ... -> finish) using vanilla sprint
  jump limits, including the special ``+2/+3`` rules for Jump Boost II pads
  (``lime_concrete``), ``slime_block`` and connected ``ladder`` transitions.
* Yaw at spawn/checkpoints points at the *very next jump pad* rather than a
  far-away later checkpoint.

The script needs only the Python standard library.  It never edits any other
resource; run ``python3 tools/build_parkour_courses.py`` from the repo root.
"""
from __future__ import annotations

import argparse
import glob
import gzip
import io
import json
import math
import os
import struct
import sys
import zipfile
from dataclasses import dataclass, field

# --------------------------------------------------------------------------- #
# Constants
# --------------------------------------------------------------------------- #
TARGET_DATA_VERSION = 4903
MAX_SIZE_X = 140
MAX_SIZE_Z = 140
MAX_SIZE_Y = 130

DEFAULT_OUT = os.path.join(
    os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
    "src", "main", "resources", "data", "relicbound",
)

TECHNICAL_BLOCKS = {
    "minecraft:command_block",
    "minecraft:chain_command_block",
    "minecraft:repeating_command_block",
    "minecraft:structure_block",
    "minecraft:jigsaw",
    "minecraft:structure_void",
    "minecraft:moving_piston",
}

# Blocks that must never be emitted because they fall / need a special holder.
GRAVITY_BLOCKS = {
    "minecraft:sand", "minecraft:red_sand", "minecraft:gravel",
    "minecraft:suspicious_sand", "minecraft:suspicious_gravel",
    "minecraft:anvil", "minecraft:chipped_anvil", "minecraft:damaged_anvil",
}
GRAVITY_SUFFIXES = ("_concrete_powder",)

# Blocks a player can occupy for marker / headroom checks.
PASSABLE = {
    "minecraft:air", "minecraft:cave_air", "minecraft:void_air",
    "minecraft:water", "minecraft:lava", "minecraft:light",
    "minecraft:short_grass", "minecraft:fern", "minecraft:dead_bush",
    "minecraft:torch", "minecraft:wall_torch", "minecraft:soul_torch",
    "minecraft:redstone_wire", "minecraft:tripwire", "minecraft:ladder",
    "minecraft:rail", "minecraft:powered_rail", "minecraft:detector_rail",
    "minecraft:activator_rail", "minecraft:lever", "minecraft:stone_button",
    "minecraft:oak_button", "minecraft:vine", "minecraft:snow",
    "minecraft:string", "minecraft:end_rod",
    "minecraft:iron_bars", "minecraft:glass_pane",
}
# Invisible but solid blocks that none the less count as occupied for paths.
SOLID_OVERRIDES = {
    "minecraft:barrier", "minecraft:iron_bars", "minecraft:glass_pane",
    "minecraft:end_rod",
}

# Extra state-only properties that vanilla blockstate JSON does not list.
EXTRA_PROPS = {
    "minecraft:oak_leaves": {"persistent": {"true", "false"}, "distance": {str(i) for i in range(1, 8)}},
    "minecraft:cherry_leaves": {"persistent": {"true", "false"}, "distance": {str(i) for i in range(1, 8)}},
    "minecraft:azalea_leaves": {"persistent": {"true", "false"}, "distance": {str(i) for i in range(1, 8)}},
}

# Attached / fragile decorations and their support rule.
FACING_VEC = {
    "north": (0, 0, -1), "south": (0, 0, 1),
    "east": (1, 0, 0), "west": (-1, 0, 0),
    "up": (0, 1, 0), "down": (0, -1, 0),
}


# --------------------------------------------------------------------------- #
# NBT (stdlib only)
# --------------------------------------------------------------------------- #
class ListTag:
    """A typed NBT list (needed for an explicit empty ``entities`` list)."""

    __slots__ = ("elem_type", "items")

    def __init__(self, elem_type, items=None):
        self.elem_type = elem_type
        self.items = list(items or [])


def _read_tag(f, tag):
    if tag == 1:
        return struct.unpack(">b", f.read(1))[0]
    if tag == 2:
        return struct.unpack(">h", f.read(2))[0]
    if tag == 3:
        return struct.unpack(">i", f.read(4))[0]
    if tag == 4:
        return struct.unpack(">q", f.read(8))[0]
    if tag == 5:
        return struct.unpack(">f", f.read(4))[0]
    if tag == 6:
        return struct.unpack(">d", f.read(8))[0]
    if tag == 7:
        n = struct.unpack(">i", f.read(4))[0]
        return f.read(n)
    if tag == 8:
        n = struct.unpack(">H", f.read(2))[0]
        return f.read(n).decode("utf-8", "replace")
    if tag == 9:
        elem = f.read(1)[0]
        n = struct.unpack(">i", f.read(4))[0]
        return [_read_tag(f, elem) for _ in range(n)]
    if tag == 10:
        out = {}
        while True:
            child = f.read(1)[0]
            if child == 0:
                return out
            n = struct.unpack(">H", f.read(2))[0]
            name = f.read(n).decode("utf-8", "replace")
            out[name] = _read_tag(f, child)
    if tag == 11:
        n = struct.unpack(">i", f.read(4))[0]
        return list(struct.unpack(">%di" % n, f.read(4 * n)))
    if tag == 12:
        n = struct.unpack(">i", f.read(4))[0]
        return list(struct.unpack(">%dq" % n, f.read(8 * n)))
    raise ValueError("bad NBT tag %d" % tag)


def read_nbt_bytes(data):
    f = io.BytesIO(data)
    tag = f.read(1)[0]
    if tag == 0:
        return None
    n = struct.unpack(">H", f.read(2))[0]
    f.read(n)
    return _read_tag(f, tag)


def read_nbt_file(path):
    with gzip.open(path, "rb") as f:
        return read_nbt_bytes(f.read())


def _write_payload(out, value):
    if isinstance(value, ListTag):
        out.append(struct.pack(">bi", value.elem_type, len(value.items)))
        for item in value.items:
            if value.elem_type == 10:
                for k, v in item.items():
                    _write_named(out, k, v)
                out.append(b"\x00")
            elif value.elem_type == 8:
                b = item.encode()
                out.append(struct.pack(">H", len(b)) + b)
            elif value.elem_type == 3:
                out.append(struct.pack(">i", item))
            else:
                raise TypeError("unsupported ListTag element %d" % value.elem_type)
        return
    if isinstance(value, bool):
        out.append(struct.pack(">b", int(value)))
    elif isinstance(value, int):
        out.append(struct.pack(">i", value))
    elif isinstance(value, float):
        out.append(struct.pack(">d", value))
    elif isinstance(value, str):
        b = value.encode()
        out.append(struct.pack(">H", len(b)) + b)
    elif isinstance(value, dict):
        for k, v in value.items():
            _write_named(out, k, v)
        out.append(b"\x00")
    elif isinstance(value, list):
        if not value:
            out.append(struct.pack(">bi", 3, 0))
        elif isinstance(value[0], dict):
            out.append(struct.pack(">bi", 10, len(value)))
            for item in value:
                for k, v in item.items():
                    _write_named(out, k, v)
                out.append(b"\x00")
        elif isinstance(value[0], str):
            out.append(struct.pack(">bi", 8, len(value)))
            for item in value:
                b = item.encode()
                out.append(struct.pack(">H", len(b)) + b)
        else:
            out.append(struct.pack(">bi", 3, len(value)))
            for item in value:
                out.append(struct.pack(">i", item))
    else:
        raise TypeError("cannot write %r" % (type(value),))


def _write_named(out, name, value):
    if isinstance(value, ListTag):
        tag = 9
    elif isinstance(value, bool):
        tag = 1
    elif isinstance(value, int):
        tag = 3
    elif isinstance(value, float):
        tag = 6
    elif isinstance(value, str):
        tag = 8
    elif isinstance(value, dict):
        tag = 10
    elif isinstance(value, list):
        tag = 9
    else:
        raise TypeError("cannot write %r" % (type(value),))
    b = name.encode()
    out.append(struct.pack(">bh", tag, len(b)) + b)
    _write_payload(out, value)


def write_nbt_gz(path, root):
    out = [b"\x0a\x00\x00"]
    for k, v in root.items():
        _write_named(out, k, v)
    out.append(b"\x00")
    raw = b"".join(out)
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    with open(path, "wb") as f:
        with gzip.GzipFile(fileobj=f, mode="wb", mtime=0) as gz:
            gz.write(raw)


# --------------------------------------------------------------------------- #
# Block states
# --------------------------------------------------------------------------- #
def bs(name, **props):
    """Build a palette state; Python bools become NBT ``true``/``false``."""
    if ":" not in name:
        name = "minecraft:" + name
    state = {"Name": name}
    clean = {}
    for key, value in props.items():
        if value is None:
            continue
        if isinstance(value, bool):
            clean[key] = "true" if value else "false"
        else:
            clean[key] = str(value)
    if clean:
        state["Properties"] = dict(sorted(clean.items()))
    return state


def stairs(name, facing, half="bottom", shape="straight"):
    return bs(name, facing=facing, half=half, shape=shape)


def slab(name, kind="bottom"):
    return bs(name, type=kind)


def wall(name, up=True, north="none", east="none", south="none", west="none"):
    return bs(name, up=up, north=north, east=east, south=south, west=west)


def fence(name, north=False, east=False, south=False, west=False):
    return bs(name, north=north, east=east, south=south, west=west)


def pane(name, north=False, east=False, south=False, west=False):
    return bs(name, north=north, east=east, south=south, west=west)


def chain(axis="y"):
    return bs("minecraft:iron_chain", axis=axis)


def lantern(hanging=False):
    return bs("minecraft:lantern", hanging=hanging)


def ladder(facing):
    return bs("minecraft:ladder", facing=facing)


def end_rod(facing="up"):
    return bs("minecraft:end_rod", facing=facing)


def leaves(name):
    return bs(name, persistent=True)


# --------------------------------------------------------------------------- #
# Block registry / validation
# --------------------------------------------------------------------------- #
def find_mc_jar(explicit=None):
    if explicit:
        return explicit
    gradle_home = os.environ.get("GRADLE_USER_HOME", os.path.expanduser("~/.gradle"))
    candidates = [
        os.path.join(gradle_home, "caches", "fabric-loom", "26.2", "minecraft-merged.jar"),
    ]
    candidates += glob.glob(
        os.path.join(gradle_home, "caches", "fabric-loom", "*", "minecraft-merged.jar"))
    candidates += glob.glob(
        os.path.join(os.getcwd(), ".gradle", "loom-cache", "minecraftMaven",
                     "**", "minecraft-merged-*.jar"), recursive=True)
    candidates += glob.glob(
        os.path.join(gradle_home, "caches", "fabric-loom", "minecraftMaven", "**",
                     "minecraft-merged-*.jar"), recursive=True)
    for path in candidates:
        if path and os.path.isfile(path):
            return path
    return None


def _collect_when(node, out):
    if isinstance(node, dict):
        for key, value in node.items():
            if key in ("OR", "AND"):
                _collect_when(value, out)
            elif isinstance(value, str):
                out.setdefault(key, set()).add(value)
            elif isinstance(value, (dict, list)):
                _collect_when(value, out)
    elif isinstance(node, list):
        for item in node:
            _collect_when(item, out)


class BlockRegistry:
    """MC 26.2 block ids + the properties their blockstate JSON can describe."""

    def __init__(self, jar_path):
        self.jar_path = jar_path
        self.ids = set()
        self.props = {}
        with zipfile.ZipFile(jar_path) as jar:
            prefix = "assets/minecraft/blockstates/"
            for name in jar.namelist():
                if not (name.startswith(prefix) and name.endswith(".json")):
                    continue
                block = "minecraft:" + name[len(prefix):-5]
                self.ids.add(block)
                try:
                    data = json.loads(jar.read(name).decode("utf-8"))
                except Exception:
                    continue
                allowed = {}
                for key, value in (data.get("variants") or {}).items():
                    if key:
                        for pair in key.split(","):
                            if "=" in pair:
                                k, v = pair.split("=", 1)
                                allowed.setdefault(k, set()).add(v)
                    _collect_when(value, allowed)
                for part in (data.get("multipart") or []):
                    _collect_when(part.get("when"), allowed)
                self.props[block] = allowed

    def validate(self, state):
        name = state["Name"]
        if name not in self.ids:
            raise ValueError("unknown block id %s" % name)
        props = state.get("Properties") or {}
        allowed = dict(self.props.get(name, {}))
        allowed.update(EXTRA_PROPS.get(name, {}))
        for key, value in props.items():
            if key not in allowed:
                raise ValueError("%s has no property %s=%s" % (name, key, value))
            if value not in allowed[key]:
                raise ValueError("%s property %s=%s not in %s"
                                 % (name, key, value, sorted(allowed[key])))


# --------------------------------------------------------------------------- #
# Geometry helpers
# --------------------------------------------------------------------------- #
def h3(x, y, z, salt=0):
    """Deterministic 0..1 hash for texture variation."""
    n = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791) ^ (salt * 2654435761)
    n &= 0xFFFFFFFF
    n = (n ^ (n >> 13)) * 1274126177 & 0xFFFFFFFF
    return n / 0xFFFFFFFF


def square(radius):
    for dx in range(-radius, radius + 1):
        for dz in range(-radius, radius + 1):
            yield dx, dz


def chebyshev_radius(dx, dz):
    return max(abs(dx), abs(dz))


class CourseBuilder:
    def __init__(self):
        self.blocks = {}

    def put(self, x, y, z, state):
        if isinstance(state, str):
            state = bs(state)
        self.blocks[(x, y, z)] = state

    def get(self, x, y, z):
        return self.blocks.get((x, y, z))

    def has(self, x, y, z):
        return (x, y, z) in self.blocks

    def remove(self, x, y, z):
        self.blocks.pop((x, y, z), None)

    def fill(self, x0, y0, z0, x1, y1, z1, state):
        for x in range(min(x0, x1), max(x0, x1) + 1):
            for y in range(min(y0, y1), max(y0, y1) + 1):
                for z in range(min(z0, z1), max(z0, z1) + 1):
                    if callable(state):
                        value = state(x, y, z)
                        if value is not None:
                            self.put(x, y, z, value)
                    else:
                        self.put(x, y, z, state)

    def disc(self, cx, cz, y, radius, state):
        for dx in range(-radius, radius + 1):
            for dz in range(-radius, radius + 1):
                if dx * dx + dz * dz <= radius * radius + radius:
                    if callable(state):
                        value = state(cx + dx, y, cz + dz)
                        if value is not None:
                            self.put(cx + dx, y, cz + dz, value)
                    else:
                        self.put(cx + dx, y, cz + dz, state)

    def ring(self, cx, cz, y, radius, state, thickness=1):
        for dx in range(-radius - thickness, radius + thickness + 1):
            for dz in range(-radius - thickness, radius + thickness + 1):
                dist = math.hypot(dx, dz)
                if radius - thickness + 0.01 <= dist <= radius + 0.01:
                    self.put(cx + dx, y, cz + dz, state)

    def carve_column(self, x, z, y_feet, height=3):
        for dx, dz in square(1):
            for dy in range(height):
                self.remove(x + dx, y_feet + dy, z + dz)


# --------------------------------------------------------------------------- #
# Pads and routes
# --------------------------------------------------------------------------- #
@dataclass
class Pad:
    x: int
    z: int
    surface: int
    half: int = 1
    kind: str = "jump"          # spawn | jump | cp | finish
    top: str = "minecraft:quartz_block"
    edge: str = "minecraft:smooth_quartz"
    base: str = "minecraft:deepslate_tiles"
    special: str | None = None  # lime | slime | ladder
    label: str = ""
    stage: int = 0
    # filled by normalize()
    lx: int = 0
    ly: int = 0
    lz: int = 0
    yaw: float = 0.0
    fall_below: int = 0

    @property
    def feet(self):
        return self.surface + 1


def build_pad_floor(b, pad):
    """Top layer + solid sub-foundation (no decorations; those come later)."""
    if pad.kind in ("spawn", "cp"):
        for dx, dz in square(pad.half):
            border = chebyshev_radius(dx, dz) == pad.half
            b.put(pad.x + dx, pad.surface, pad.z + dz,
                  bs("minecraft:gold_block") if border else bs("minecraft:quartz_block"))
        for dy in (1, 2, 3):
            for dx, dz in square(pad.half):
                b.put(pad.x + dx, pad.surface - dy, pad.z + dz, bs(pad.base))
    elif pad.kind == "finish":
        for dx, dz in square(pad.half):
            border = chebyshev_radius(dx, dz) == pad.half
            b.put(pad.x + dx, pad.surface, pad.z + dz,
                  bs("minecraft:emerald_block") if border else bs("minecraft:diamond_block"))
        for dy in (1, 2, 3):
            for dx, dz in square(pad.half):
                b.put(pad.x + dx, pad.surface - dy, pad.z + dz, bs(pad.base))
    else:
        for dx, dz in square(pad.half):
            border = chebyshev_radius(dx, dz) == pad.half
            b.put(pad.x + dx, pad.surface, pad.z + dz,
                  bs(pad.edge if border else pad.top))
        for dy in (1, 2):
            for dx, dz in square(pad.half):
                b.put(pad.x + dx, pad.surface - dy, pad.z + dz, bs(pad.base))
        # Decorative stub under the pad so it reads as a floating platform.
        b.put(pad.x, pad.surface - 3, pad.z, bs(pad.base))
        if h3(pad.x, pad.surface, pad.z, 7) < 0.45:
            b.put(pad.x, pad.surface - 4, pad.z, bs(pad.base))


def decorate_pad(b, pad, pads=None, index=None):
    """Corner lantern posts for 5x5 pads, victory arch for the finish.

    Corners that sit under an adjacent jump pad are skipped so a checkpoint
    post can never become an invisible mid-jump headhitter.
    """
    neighbours = []
    if pads is not None and index is not None:
        for j in (index - 1, index + 1):
            if 0 <= j < len(pads):
                neighbours.append(pads[j])
    if pad.kind in ("spawn", "cp") and pad.half >= 2:
        for sx in (-pad.half, pad.half):
            for sz in (-pad.half, pad.half):
                px, pz = pad.x + sx, pad.z + sz
                blocked = False
                for other in neighbours:
                    if abs(other.x - px) <= 1 and abs(other.z - pz) <= 1:
                        blocked = True
                        break
                if blocked:
                    continue
                b.put(px, pad.surface + 1, pz, bs("minecraft:deepslate_bricks"))
                b.put(px, pad.surface + 2, pz, lantern(False))
    if pad.kind == "finish":
        # Golden victory arch above the 5x5 pad; feet/head stay clear.
        for sx in (-2, 2):
            for sz in (-2, 2):
                for dy in (1, 2, 3):
                    b.put(pad.x + sx, pad.surface + dy, pad.z + sz,
                          bs("minecraft:gold_block"))
                b.put(pad.x + sx, pad.surface + 4, pad.z + sz, lantern(False))
        for dx in range(-2, 3):
            for dy in (4, 5):
                b.put(pad.x + dx, pad.surface + dy, pad.z - 2, bs("minecraft:gold_block"))
        b.put(pad.x, pad.surface + 5, pad.z - 2, bs("minecraft:diamond_block"))


def densify_pads(pads):
    """Insert stepping stones wherever an authored chord exceeds jump limits."""
    out = []
    for p in pads:
        if out:
            a = out[-1]
            dist = math.hypot(p.x - a.x, p.z - a.z)
            dy = p.feet - a.feet
            limit = 3.1 if dy >= 1 else 3.8
            if dist > limit:
                n = max(2, int(math.ceil(dist / 2.7)))
                for k in range(1, n):
                    t = k / n
                    x = round(a.x + (p.x - a.x) * t)
                    z = round(a.z + (p.z - a.z) * t)
                    if x == a.x and z == a.z:
                        continue
                    if p.surface >= a.surface:
                        surface = a.surface
                    else:
                        surface = round(a.surface + (p.surface - a.surface) * t)
                    out.append(Pad(x=x, z=z, surface=surface, kind="jump",
                                   top=a.top, edge=a.edge, base=a.base))
        out.append(p)
    return out


def merge_close_pads(pads, min_d=2.0):
    """Drop redundant stepping stones that rounded too close to the previous pad."""
    out = [pads[0]]
    for p in pads[1:]:
        d = math.hypot(p.x - out[-1].x, p.z - out[-1].z)
        if d < min_d and p.kind not in ("spawn", "cp", "finish"):
            continue
        out.append(p)
    return out


def flatten_long_rises(pads, max_plus_one=3.1):
    """Turn an un-splittable 3.1..4.0 +1 hop into a flat hop.

    Splitting such a chord would put two 3x3 pads closer than 2 blocks, so the
    destination (and the rest of the route) is lowered one block instead.
    """
    delta = 0
    for i, pad in enumerate(pads):
        pad.surface += delta
        if i == 0:
            continue
        previous = pads[i - 1]
        dist = math.hypot(pad.x - previous.x, pad.z - previous.z)
        if pad.feet - previous.feet == 1 and dist > max_plus_one:
            pad.surface -= 1
            delta -= 1


def flatten_marker_approaches(pads, marker_indices):
    """Make every 5x5 marker pad flush with the pad before it.

    A raised 5x5 checkpoint rim would occupy the approach pad's feet.  Flatten
    the marker (and shift the rest of the route down with it) so the 5x5 floor
    merges with the incoming 3x3 platform instead of headhitting it.
    """
    delta = 0
    markers = set(marker_indices)
    for i, pad in enumerate(pads):
        pad.surface += delta
        if i in markers and i > 0 and pad.surface > pads[i - 1].surface:
            shift = pad.surface - pads[i - 1].surface
            pad.surface -= shift
            delta -= shift


def trim_raised_pads(b, pads):
    """Remove 5x5 pad top corners that would be a headhitter over a lower pad.

    A checkpoint/finish pad is one block higher than the pad you jump from; its
    5x5 rim can therefore occupy the approach pad's feet.  Notch those cells
    out so the marker pad itself remains solid and the race line stays clear.
    """
    for i, pad in enumerate(pads):
        if pad.half < 2:
            continue
        for j, other in enumerate(pads):
            if i == j:
                continue
            # Only a big pad *above* the other pad can block its feet/head.
            if other.surface >= pad.surface:
                continue
            if pad.surface > other.surface + 3:
                continue
            if (abs(other.x - pad.x) > pad.half + other.half
                    or abs(other.z - pad.z) > pad.half + other.half):
                continue
            for dx, dz in square(other.half):
                # Never carve away the marker pad's own landing centre.
                if abs(pad.x - (other.x + dx)) <= 1 and abs(pad.z - (other.z + dz)) <= 1:
                    continue
                b.blocks.pop((other.x + dx, pad.surface, other.z + dz), None)


def carve_route(b, pads):
    """Carve three blocks of headroom above every pad and along every jump.

    The surfaces of *all* pads are protected: carving a rising jump at the
    lower source height must never delete the destination pad's top block.
    """
    protected = set()
    for pad in pads:
        for dx, dz in square(pad.half):
            protected.add((pad.x + dx, pad.surface, pad.z + dz))
    for pad in pads:
        clear_half = 1 if pad.kind in ("spawn", "cp", "finish") else pad.half
        for dx, dz in square(clear_half):
            for dy in (1, 2, 3):
                pos = (pad.x + dx, pad.surface + dy, pad.z + dz)
                if pos not in protected:
                    b.blocks.pop(pos, None)
    for a, c in zip(pads, pads[1:]):
        dist = math.hypot(c.x - a.x, c.z - a.z)
        steps = max(2, int(dist * 4))
        lowest = min(a.feet, c.feet)
        for i in range(steps + 1):
            t = i / steps
            x = round(a.x + (c.x - a.x) * t)
            z = round(a.z + (c.z - a.z) * t)
            for dx, dz in square(1):
                for dy in (0, 1, 2, 3):
                    pos = (x + dx, lowest + dy, z + dz)
                    if pos not in protected:
                        b.blocks.pop(pos, None)


def greedy_route(samples, min_d=2.2, max_d=3.0):
    """Pick a subsequence of dense samples with a controlled chord length."""
    if not samples:
        return []
    route = [samples[0]]
    i = 0
    while i < len(samples) - 1:
        best = None
        j = i + 1
        while j < len(samples):
            d = math.hypot(samples[j][0] - route[-1][0], samples[j][1] - route[-1][1])
            if d > max_d:
                break
            if d >= min_d:
                best = j
            j += 1
        if best is None:
            # The tail of a dense curve can end closer than min_d.  Skip
            # forward until a legal chord exists; if the only remaining
            # samples are too close, stop rather than emit a 1-block hop.
            j = i + 1
            while j < len(samples) - 1 and math.hypot(
                    samples[j][0] - route[-1][0],
                    samples[j][1] - route[-1][1]) < min_d:
                j += 1
            if math.hypot(samples[j][0] - route[-1][0],
                          samples[j][1] - route[-1][1]) < min_d:
                break
            best = j
        if best == i:
            break
        route.append(samples[best])
        i = best
    return route


def bridge_interior(x0, z0, x1, z1, min_d=2.2, max_d=3.0):
    """Interior stepping stones ending at least min_d away from the endpoint."""
    pts = greedy_route(line_samples(x0, z0, x1, z1, 0.2), min_d, max_d)
    interior = pts[1:]
    while interior and math.hypot(interior[-1][0] - x1, interior[-1][1] - z1) < min_d:
        interior.pop()
    return interior


def line_samples(x0, z0, x1, z1, step=0.4):
    dist = math.hypot(x1 - x0, z1 - z0)
    n = max(1, int(dist / step))
    out = []
    for i in range(n + 1):
        t = i / n
        out.append((round(x0 + (x1 - x0) * t), round(z0 + (z1 - z0) * t)))
    # remove consecutive duplicates
    dedup = []
    for p in out:
        if not dedup or p != dedup[-1]:
            dedup.append(p)
    return dedup


def arc_samples(cx, cz, r0, r1, a0_deg, a1_deg, step_deg=0.5):
    out = []
    steps = max(1, int(abs(a1_deg - a0_deg) / step_deg))
    for i in range(steps + 1):
        t = i / steps
        a = math.radians(a0_deg + (a1_deg - a0_deg) * t)
        r = r0 + (r1 - r0) * t
        out.append((round(cx + r * math.cos(a)), round(cz + r * math.sin(a))))
    dedup = []
    for p in out:
        if not dedup or p != dedup[-1]:
            dedup.append(p)
    return dedup


def asset_heights(n, y0, y1, allow_drop=False):
    """Integer surface per pad: +1 rises, flats, and optional controlled drops."""
    if n <= 1:
        return [y0]
    delta = y1 - y0
    out = [y0]
    acc = 0.0
    for i in range(1, n):
        target = y0 + delta * (i / (n - 1))
        prev = out[-1]
        value = round(target)
        if value > prev + 1:
            value = prev + 1
        if value < prev and not allow_drop:
            value = prev
        out.append(value)
    return out


def make_pads_from_route(route, heights, kind_at=None, palette=None, special_at=None):
    pads = []
    for i, (x, z) in enumerate(route):
        surface = heights[i] if i < len(heights) else heights[-1]
        kind = "jump"
        if kind_at and i in kind_at:
            kind = kind_at[i]
        top = "minecraft:quartz_block"
        edge = "minecraft:smooth_quartz"
        base = "minecraft:deepslate_tiles"
        if palette:
            value = palette(i, surface)
            if value:
                top, edge, base = value
        special = special_at.get(i) if special_at else None
        pads.append(Pad(x=x, z=z, surface=surface, kind=kind,
                        top=top, edge=edge, base=base, special=special))
    return pads


# --------------------------------------------------------------------------- #
# Course assembly / normalization
# --------------------------------------------------------------------------- #
@dataclass
class Course:
    cid: str
    name: str
    builder: CourseBuilder
    pads: list[Pad]
    checkpoint_indices: list[int]
    finish_index: int
    global_fall: int = 0
    reset_on_lava: bool = True
    reset_on_water: bool = False
    # filled by normalize()
    size: tuple = (0, 0, 0)
    palette: list = field(default_factory=list)
    serialized_blocks: list = field(default_factory=list)
    manifest: dict = field(default_factory=dict)


def normalize_course(course):
    b = course.builder
    if not b.blocks:
        raise ValueError("course %s has no blocks" % course.cid)
    xs = [p[0] for p in b.blocks]
    ys = [p[1] for p in b.blocks]
    zs = [p[2] for p in b.blocks]
    minx, miny, minz = min(xs), min(ys), min(zs)
    maxx, maxy, maxz = max(xs), max(ys), max(zs)
    size_x, size_y, size_z = maxx - minx + 1, maxy - miny + 1, maxz - minz + 1
    if size_x > MAX_SIZE_X or size_z > MAX_SIZE_Z or size_y > MAX_SIZE_Y:
        raise ValueError("%s too large: %dx%dx%d" % (course.cid, size_x, size_y, size_z))

    shifted = {}
    for (x, y, z), state in b.blocks.items():
        shifted[(x - minx, y - miny, z - minz)] = state
    b.blocks = shifted
    course.size = (size_x, size_y, size_z)

    for pad in course.pads:
        pad.lx = pad.x - minx
        pad.ly = pad.feet - miny
        pad.lz = pad.z - minz
        pad.surface -= miny
        pad.x -= minx
        pad.z -= minz

    # Yaw at each marker toward the very next jump pad.
    for i, pad in enumerate(course.pads):
        nxt = course.pads[i + 1] if i + 1 < len(course.pads) else None
        pad.yaw = round(yaw_to((pad.x, pad.z), (nxt.x, nxt.z)), 1) if nxt else 0.0

    # Tight per-checkpoint fall thresholds from the lowest stage surface.
    cp_set = set(course.checkpoint_indices)
    finish = course.finish_index
    stage_min = min(p.surface for p in course.pads[:1]) if course.pads else 0
    next_boundary = 0
    for idx, pad in enumerate(course.pads):
        stage_min = min(stage_min, pad.surface)
        if idx in cp_set:
            pad.fall_below = max(course.global_fall, stage_min - 6)
            stage_min = pad.surface
        elif idx == finish:
            break
    for idx in cp_set:
        pad = course.pads[idx]
        pad.fall_below = max(course.global_fall, pad.fall_below)

    # Palette grouped by state then position for good compression.
    sanitized = {}
    for pos, state in b.blocks.items():
        props = state.get("Properties")
        key = (state["Name"], tuple(sorted(props.items())) if props else ())
        sanitized[pos] = key
    palette = []
    palette_index = {}
    serialized = []
    for pos in sorted(sanitized, key=lambda p: (sanitized[p], p[0], p[1], p[2])):
        key = sanitized[pos]
        if key not in palette_index:
            palette_index[key] = len(palette)
            state = {"Name": key[0]}
            if key[1]:
                state["Properties"] = dict(key[1])
            palette.append(state)
        serialized.append({"pos": [pos[0], pos[1], pos[2]],
                           "state": palette_index[key]})
    course.palette = palette
    course.serialized_blocks = serialized

    spawn_pad = course.pads[0]
    finish_pad = course.pads[finish]
    checkpoints = []
    for idx in course.checkpoint_indices:
        pad = course.pads[idx]
        checkpoints.append({
            "x": pad.lx, "y": pad.ly, "z": pad.lz,
            "yaw": pad.yaw, "fallBelowY": pad.fall_below,
        })
    course.manifest = {
        "id": course.cid,
        "name": course.name,
        "structure": "relicbound:parkour/%s" % course.cid,
        "spawn": {"x": spawn_pad.lx, "y": spawn_pad.ly, "z": spawn_pad.lz,
                  "yaw": spawn_pad.yaw},
        "checkpoints": checkpoints,
        "finish": {"x": finish_pad.lx, "y": finish_pad.ly, "z": finish_pad.lz,
                   "radius": 3.0},
        "globalFallBelowY": course.global_fall,
        "resetOnLava": course.reset_on_lava,
        "resetOnWater": course.reset_on_water,
    }
    return course


def yaw_to(src, dst):
    """Minecraft yaw facing src -> dst (0=+Z, 90=-X, 180=-Z, -90=+X)."""
    dx = dst[0] - src[0]
    dz = dst[1] - src[1]
    yaw = math.degrees(math.atan2(-dx, dz))
    if yaw <= -180:
        yaw += 360
    if yaw > 180:
        yaw -= 360
    return yaw


# --------------------------------------------------------------------------- #
# Verification
# --------------------------------------------------------------------------- #
def is_passable(name):
    if name in SOLID_OVERRIDES:
        return False
    return name in PASSABLE


def is_gravity(name):
    return name in GRAVITY_BLOCKS or name.endswith(GRAVITY_SUFFIXES)


def is_fragile(name):
    short = name.split(":", 1)[1]
    return (short.endswith("_pressure_plate") or short.endswith("_carpet")
            or short in ("ladder", "torch", "wall_torch", "soul_torch",
                         "lantern", "soul_lantern", "iron_chain", "end_rod",
                         "poppy", "dandelion", "blue_orchid", "allium",
                         "azure_bluet", "oxeye_daisy", "cornflower",
                         "lily_of_the_valley", "short_grass", "fern",
                         "oak_fence", "nether_brick_fence", "cherry_fence",
                         "iron_bars", "glass_pane", "vine")
            or short.endswith("_fence") or short.endswith("_wall")
            or short.endswith("_bars") or short.endswith("_pane"))


def solid_below(blocks, x, y, z):
    state = blocks.get((x, y - 1, z))
    if not state:
        return False
    name = state["Name"]
    return not is_passable(name) or name in SOLID_OVERRIDES


def has_support(blocks, pos, state):
    x, y, z = pos
    name = state["Name"]
    short = name.split(":", 1)[1]
    props = state.get("Properties") or {}
    if short.endswith("_pressure_plate") or short.endswith("_carpet"):
        return solid_below(blocks, x, y, z)
    if short in ("poppy", "dandelion", "blue_orchid", "allium", "azure_bluet",
                 "oxeye_daisy", "cornflower", "lily_of_the_valley",
                 "short_grass", "fern"):
        below = blocks.get((x, y - 1, z))
        return bool(below) and below["Name"] in {
            "minecraft:grass_block", "minecraft:dirt", "minecraft:coarse_dirt",
            "minecraft:podzol", "minecraft:moss_block",
        }
    if short == "ladder":
        facing = props.get("facing", "north")
        dx, dy, dz = FACING_VEC[facing]
        behind = blocks.get((x - dx, y - dy, z - dz))
        return bool(behind) and not is_passable(behind["Name"])
    if short in ("lantern", "soul_lantern"):
        hanging = props.get("hanging", "false") == "true"
        support = (x, y + 1, z) if hanging else (x, y - 1, z)
        return bool(blocks.get(support)) and not is_passable(blocks[support]["Name"])
    if short == "iron_chain":
        above = blocks.get((x, y + 1, z))
        below = blocks.get((x, y - 1, z))
        return ((bool(above) and not is_passable(above["Name"]))
                or (bool(below) and not is_passable(below["Name"])))
    if short == "end_rod":
        facing = props.get("facing", "up")
        dx, dy, dz = FACING_VEC[facing]
        behind = blocks.get((x - dx, y - dy, z - dz))
        return bool(behind) and not is_passable(behind["Name"])
    if short.endswith("_fence") or short.endswith("_wall") or short.endswith("_bars") or short.endswith("_pane"):
        return solid_below(blocks, x, y, z)
    if short == "vine":
        # A vine needs one supported face; generated vines are only used on walls.
        return any(blocks.get((x + dx, y + dy, z + dz)) for dx, dy, dz in
                   ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, 0, 1), (0, 0, -1)))
    return True


def prune_unsupported(b):
    """Drop decorations whose support was carved away by the final safety pass."""
    changed = True
    while changed:
        changed = False
        for pos in list(b.blocks):
            state = b.blocks[pos]
            if is_fragile(state["Name"]) and not has_support(b.blocks, pos, state):
                del b.blocks[pos]
                changed = True


def verify_course(course, registry):
    errors = []
    b = course.builder
    sx, sy, sz = course.size
    if sx > MAX_SIZE_X or sz > MAX_SIZE_Z or sy > MAX_SIZE_Y:
        errors.append("size %dx%dx%d exceeds limits" % (sx, sy, sz))
    if course.manifest.get("id") != course.cid:
        errors.append("manifest id mismatch")
    if len(course.checkpoint_indices) != 5:
        errors.append("expected 5 checkpoints, found %d" % len(course.checkpoint_indices))

    # Palette validation.
    for state in course.palette:
        try:
            registry.validate(state)
        except ValueError as exc:
            errors.append("palette: %s" % exc)

    # Technical blocks.
    for pos, state in b.blocks.items():
        if state["Name"] in TECHNICAL_BLOCKS:
            errors.append("technical block %s at %s" % (state["Name"], pos))

    # Gravity blocks must have a solid, non-gravity block directly below.
    for pos, state in b.blocks.items():
        if not is_gravity(state["Name"]):
            continue
        below = b.get(pos[0], pos[1] - 1, pos[2])
        if (below is None or is_gravity(below["Name"])
                or is_passable(below["Name"])):
            errors.append("floating gravity block %s at %s" % (state["Name"], pos))

    # Attached blocks need valid support.
    for pos, state in b.blocks.items():
        if is_fragile(state["Name"]) and not has_support(b.blocks, pos, state):
            errors.append("unsupported fragile block %s at %s" % (state["Name"], pos))

    # Liquids: never on an outer face, always horizontally enclosed + floored.
    for pos, state in b.blocks.items():
        name = state["Name"]
        if name not in ("minecraft:water", "minecraft:lava"):
            continue
        x, y, z = pos
        if x in (0, sx - 1) or y in (0, sy - 1) or z in (0, sz - 1):
            errors.append("liquid on outer face at %s" % (pos,))
        floor = b.get(x, y - 1, z)
        if floor is None or floor["Name"] in ("minecraft:water", "minecraft:lava"):
            errors.append("unfloored liquid at %s" % (pos,))
        for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            nb = b.get(x + dx, y, z + dz)
            if nb is None or nb["Name"] in ("minecraft:air", "minecraft:cave_air", "minecraft:void_air"):
                errors.append("exposed liquid at %s" % (pos,))
                break

    # Marker checks.
    markers = [("spawn", course.pads[0])]
    markers += [("cp%d" % (i + 1), course.pads[idx])
                for i, idx in enumerate(course.checkpoint_indices)]
    markers.append(("finish", course.pads[course.finish_index]))
    for label, pad in markers:
        x, y, z = pad.lx, pad.ly, pad.lz
        if not (0 <= x < sx and 1 <= y <= sy - 2 and 0 <= z < sz):
            errors.append("%s marker %s out of bounds in %dx%dx%d"
                          % (label, (x, y, z), sx, sy, sz))
            continue
        under = b.get(x, y - 1, z)
        if under is None or is_passable(under["Name"]):
            errors.append("%s has no solid surface at %s" % (label, (x, y - 1, z)))
        feet = b.get(x, y, z)
        if feet is not None and not is_passable(feet["Name"]):
            errors.append("%s feet blocked at %s" % (label, (x, y, z)))
        head = b.get(x, y + 1, z)
        if head is not None and not is_passable(head["Name"]):
            errors.append("%s head blocked at %s" % (label, (x, y + 1, z)))
        for dy in (2, 3):
            above = b.get(x, y + dy, z)
            if above is not None and not is_passable(above["Name"]):
                errors.append("%s headroom blocked at +%d %s" % (label, dy, (x, y + dy, z)))
        if label.startswith("cp") and pad.fall_below >= pad.ly:
            errors.append("%s fallBelowY %d >= y %d" % (label, pad.fall_below, pad.ly))

    # Jump physics along the full authored sequence.
    errors.extend(verify_jumps(course))
    return errors


def verify_jumps(course):
    errors = []
    b = course.builder
    pads = course.pads
    for i in range(len(pads) - 1):
        a, c = pads[i], pads[i + 1]
        dist = math.hypot(c.x - a.x, c.z - a.z)
        dy = c.feet - a.feet
        from_state = b.get(a.x, a.surface, a.z)
        from_name = from_state["Name"] if from_state else ""
        special = from_name in ("minecraft:lime_concrete", "minecraft:slime_block")
        ladder_ok = a.special == "ladder" or from_name == "minecraft:ladder"
        if dy > 3:
            errors.append("jump %d->%d rise +%d is too high" % (i, i + 1, dy))
        elif dy == 3:
            if not (special or ladder_ok):
                errors.append("jump %d->%d +3 without jump-boost/slime/ladder" % (i, i + 1))
            if dist > 2.5:
                errors.append("jump %d->%d +3 dist %.2f > 2.5" % (i, i + 1, dist))
        elif dy == 2:
            if not (special or ladder_ok):
                errors.append("jump %d->%d +2 without jump-boost/slime/ladder" % (i, i + 1))
            if dist > 3.1:
                errors.append("jump %d->%d +2 dist %.2f > 3.1" % (i, i + 1, dist))
        elif dy == 1:
            if dist > 3.1:
                errors.append("jump %d->%d +1 dist %.2f > 3.1" % (i, i + 1, dist))
        else:
            if dist > 3.8:
                errors.append("jump %d->%d flat/drop dist %.2f > 3.8" % (i, i + 1, dist))
            if dy < -10:
                errors.append("jump %d->%d drop %d is too deep" % (i, i + 1, dy))
        # Gap between pad extents (center distance minus both half-widths).
        gap = dist - (a.half + c.half)
        if a.kind == "jump" and c.kind == "jump":
            if gap < 0.0 or gap > 3.0:
                errors.append("jump %d->%d empty gap %.2f outside [0..3]" % (i, i + 1, gap))
        # Headroom at both pads and at the arc midpoint.
        for label, pad in (("src", a), ("dst", c)):
            for dy2 in (1, 2, 3):
                st = b.get(pad.x, pad.surface + dy2, pad.z)
                if st is not None and not is_passable(st["Name"]):
                    errors.append("jump %d->%d %s headroom blocked at +%d"
                                  % (i, i + 1, label, dy2))
        mx = round((a.x + c.x) / 2)
        mz = round((a.z + c.z) / 2)
        # The apex of a short sprint jump is above the higher of the two pads;
        # checking from there avoids treating an adjacent pad top as an obstacle.
        mfeet = max(a.feet, c.feet)
        for dy2 in (0, 1, 2):
            st = b.get(mx, mfeet + dy2, mz)
            if st is not None and not is_passable(st["Name"]):
                errors.append("jump %d->%d midpoint blocked at %s"
                              % (i, i + 1, (mx, mfeet + dy2, mz)))
        # Ladder transitions must actually have a connected ladder column.
        if dy >= 2 and ladder_ok and not special:
            if not ladder_climb_present(b, a):
                errors.append("jump %d->%d claims ladder but none is connected" % (i, i + 1))
    return errors


def ladder_climb_present(b, pad):
    for dy in (1, 2, 3, 4):
        st = b.get(pad.x, pad.surface + dy, pad.z)
        if st and st["Name"] == "minecraft:ladder":
            return True
    return False


# --------------------------------------------------------------------------- #
# Spiral course
# --------------------------------------------------------------------------- #
def decorate_spiral_tiers(b, pads, cp_indices, fin):
    """Add the tier-specific silhouette: lantern ruins, pergola, ice, glass, crown."""
    cx, cz = 30, 30
    for i, pad in enumerate(pads):
        if pad.kind in ("spawn", "cp", "finish") or pad.half >= 2:
            continue
        if i < cp_indices[0]:
            if i % 3 == 0:
                sx = 1 if pad.x >= cx else -1
                sz = 1 if pad.z >= cz else -1
                px, pz = pad.x + sx * 3, pad.z + sz * 3
                b.put(px, pad.surface, pz, bs("minecraft:stone_bricks"))
                b.put(px, pad.surface + 1, pz, bs("minecraft:mossy_stone_bricks"))
                b.put(px, pad.surface + 2, pz, lantern(False))
        elif i < cp_indices[1]:
            if i % 4 == 0:
                for dx, dz in ((-2, -2), (2, -2), (-2, 2), (2, 2)):
                    for dy in (0, 1, 2, 3):
                        b.put(pad.x + dx, pad.surface + dy, pad.z + dz,
                              bs("minecraft:cherry_log", axis="y"))
                for dx in range(-2, 3):
                    for dz in range(-2, 3):
                        if abs(dx) + abs(dz) <= 3:
                            b.put(pad.x + dx, pad.surface + 4, pad.z + dz,
                                  leaves("minecraft:cherry_leaves"))
        elif i < cp_indices[2]:
            if i % 4 == 0:
                for sx, sz in ((-3, 0), (3, 0), (0, -3), (0, 3)):
                    b.put(pad.x + sx, pad.surface, pad.z + sz, bs("minecraft:packed_ice"))
                    b.put(pad.x + sx, pad.surface + 1, pad.z + sz,
                          bs("minecraft:quartz_pillar"))
                    b.put(pad.x + sx, pad.surface + 2, pad.z + sz,
                          bs("minecraft:smooth_quartz"))
        elif i < cp_indices[3]:
            if i % 4 == 0:
                for sx, sz in ((-3, 0), (3, 0), (0, -3), (0, 3)):
                    for dy in (0, 1, 2):
                        b.put(pad.x + sx, pad.surface + dy, pad.z + sz,
                              bs("minecraft:tinted_glass"))
                    b.put(pad.x + sx, pad.surface + 3, pad.z + sz,
                          bs("minecraft:sea_lantern"))
        else:
            if i % 3 == 0:
                for sx, sz in ((-3, 0), (3, 0), (0, -3), (0, 3)):
                    b.put(pad.x + sx, pad.surface, pad.z + sz,
                          bs("minecraft:gilded_blackstone"))
                    b.put(pad.x + sx, pad.surface + 1, pad.z + sz,
                          bs("minecraft:gold_block"))
                    b.put(pad.x + sx, pad.surface + 2, pad.z + sz,
                          pane("minecraft:iron_bars"))
                    b.put(pad.x + sx, pad.surface + 3, pad.z + sz, chain("y"))
    # Gilded summit crown: chains hanging from the victory arch.
    crown = pads[fin]
    for dx in (-2, 2):
        b.put(crown.x + dx, crown.surface + 3, crown.z - 2, chain("y"))


def build_spiral(registry):
    b = CourseBuilder()
    cx, cz = 30, 30
    radius = 18

    samples = arc_samples(cx, cz, radius, radius, -90.0, -90.0 + 396.0, 0.5)
    route = greedy_route(samples, 2.2, 3.0)
    # Main spiral pads (spawn is route[0]).
    main = list(route)
    # Summit bridge inward from the spiral end to the tower centre.  The final
    # 1-block step onto the 5x5 finish pad is legal and is trimmed later.
    last = main[-1]
    bridge = greedy_route(line_samples(last[0], last[1], cx, cz, 0.2), 2.2, 3.0)
    if bridge and bridge[0] == last:
        main.extend(bridge[1:])
    elif bridge:
        main.extend(bridge)
    if main[-1] != (cx, cz):
        main.append((cx, cz))
    # Drop a duplicate if the bridge started on the spiral end.
    dedup = []
    for p in main:
        if not dedup or p != dedup[-1]:
            dedup.append(p)
    main = dedup

    n = len(main)
    cp_indices = [
        max(2, round(n * 0.18)),
        max(4, round(n * 0.36)),
        max(6, round(n * 0.54)),
        max(8, round(n * 0.72)),
        max(10, round(n * 0.86)),
    ]
    cp_indices = sorted(set(cp_indices))
    while len(cp_indices) < 5:
        cp_indices.append(min(n - 1, cp_indices[-1] + 1))
    fin = n - 1
    cp_set = set(cp_indices)

    # Surfaces: one block per jump, with a few Jump-Boost II / slime +2 boosts.
    boosts = set()
    for idx in cp_indices:
        if 0 < idx < n - 2 and len(boosts) < 3:
            boosts.add(idx + 1)
    heights = []
    y = 4
    for i in range(n):
        heights.append(y)
        y += 1
        if i in boosts:
            y += 1
    # Ensure the final pad is not left below the rest by a trailing boost.
    while heights[-1] < heights[-2]:
        heights[-1] = heights[-2]

    def palette(i, surface):
        if i in cp_set or i == fin or i == 0:
            return ("minecraft:quartz_block", "minecraft:gold_block", "minecraft:deepslate_tiles")
        if i <= cp_indices[0]:
            return ("minecraft:stone_bricks", "minecraft:mossy_stone_bricks", "minecraft:deepslate_tiles")
        if i <= cp_indices[1]:
            return ("minecraft:cherry_planks", "minecraft:mossy_cobblestone", "minecraft:cherry_planks")
        if i <= cp_indices[2]:
            return ("minecraft:packed_ice", "minecraft:quartz_block", "minecraft:blue_ice")
        if i <= cp_indices[3]:
            return ("minecraft:tinted_glass", "minecraft:lime_concrete", "minecraft:glass")
        if i <= cp_indices[4]:
            return ("minecraft:gold_block", "minecraft:gilded_blackstone", "minecraft:polished_blackstone")
        return ("minecraft:smooth_quartz", "minecraft:gold_block", "minecraft:quartz_block")

    kind_at = {0: "spawn", fin: "finish"}
    for idx in cp_indices:
        kind_at[idx] = "cp"
    special_at = {idx: "lime" for idx in boosts if idx < n}
    pads = make_pads_from_route(main, heights, kind_at=kind_at, palette=palette,
                                special_at=special_at)
    for idx in cp_indices:
        pads[idx].half = 2
    pads[0].half = 2
    pads[fin].half = 2
    pads[0].top = "minecraft:quartz_block"
    pads[fin].top = "minecraft:diamond_block"
    flatten_marker_approaches(pads, [0, fin] + cp_indices)

    # Speed pads on tier 3 (light_blue_concrete gives Speed II).
    for idx in range(cp_indices[1] + 1, cp_indices[2]):
        if idx % 3 == 0 and pads[idx].kind == "jump":
            pads[idx].top = "minecraft:light_blue_concrete"
    # Slime ascent pads on tier 4.
    for idx in range(cp_indices[2] + 1, cp_indices[3]):
        if idx % 5 == 0 and pads[idx].kind == "jump":
            pads[idx].top = "minecraft:slime_block"
    # Jump Boost II launch pads must stay special even after the theme pass:
    # the very next jump is a +2 rise and is only legal from these blocks.
    for idx in boosts:
        if idx < n and pads[idx].kind == "jump":
            pads[idx].top = "minecraft:lime_concrete"

    # Central tapered tower.  Built *before* the pads so the course floor wins
    # where the summit bridge crosses the spire, then carved again below.
    top_surface = pads[fin].surface
    for yy in range(0, top_surface):
        t = yy / max(1, top_surface)
        rad = round(6 - 2.5 * t)
        for dx, dz in square(rad):
            if dx * dx + dz * dz > rad * rad + rad:
                continue
            edge = chebyshev_radius(dx, dz) == rad
            ring = yy % 9
            if edge:
                if ring in (0, 1):
                    state = bs("minecraft:quartz_block")
                elif ring in (2, 3):
                    state = bs("minecraft:tinted_glass")
                elif ring in (4, 5):
                    state = bs("minecraft:stone_bricks")
                elif ring in (6, 7):
                    state = bs("minecraft:polished_deepslate")
                else:
                    state = bs("minecraft:amethyst_block")
            else:
                if ring in (2, 3):
                    state = bs("minecraft:tinted_glass")
                elif ring in (4, 5):
                    state = bs("minecraft:deepslate_tiles")
                else:
                    state = bs("minecraft:quartz_block")
            b.put(cx + dx, yy, cz + dz, state)
        # Sea-lantern / amethyst accents at the cardinal points.
        if yy % 4 == 0:
            for dx, dz in ((rad, 0), (-rad, 0), (0, rad), (0, -rad)):
                b.put(cx + dx, yy, cz + dz,
                      bs("minecraft:sea_lantern") if (yy // 4) % 2 == 0 else bs("minecraft:amethyst_block"))

    # Stone-brick arches buttressing the tower at each tier.
    for tier_y in (10, 22, 34, 46):
        for ang in (0, 90, 180, 270):
            a = math.radians(ang)
            for rr in range(7, 11):
                x = round(cx + rr * math.cos(a))
                z = round(cz + rr * math.sin(a))
                b.put(x, tier_y, z, stairs("minecraft:stone_brick_stairs", "south"))
                if rr == 10:
                    b.put(x, tier_y + 1, z, bs("minecraft:chiseled_stone_bricks"))

    # Floating halo rings.
    for hy in (18, 38, 56):
        for ang in range(0, 360, 24):
            a = math.radians(ang)
            x = round(cx + 22 * math.cos(a))
            z = round(cz + 22 * math.sin(a))
            b.put(x, hy, z, bs("minecraft:smooth_quartz"))
            if ang % 72 == 0:
                b.put(x, hy + 1, z, bs("minecraft:sea_lantern"))

    # Contained fountain between the tower and the first spiral tier.
    fx, fz = cx + 11, cz
    for dx, dz in square(3):
        b.put(fx + dx, 3, fz + dz, bs("minecraft:quartz_block"))
    for dx, dz in square(3):
        if chebyshev_radius(dx, dz) == 3:
            b.put(fx + dx, 4, fz + dz, bs("minecraft:quartz_block"))
        else:
            b.put(fx + dx, 4, fz + dz, bs("minecraft:water"))
    b.put(fx, 4, fz, bs("minecraft:quartz_pillar"))
    b.put(fx, 5, fz, bs("minecraft:quartz_pillar"))
    b.put(fx, 6, fz, bs("minecraft:sea_lantern"))

    # Course pads on top of the authored scenery.
    for pad in pads:
        build_pad_floor(b, pad)
    trim_raised_pads(b, pads)
    carve_route(b, pads)
    # Decorative end rods under a few pads (never in the jump corridor).
    for pad in pads[2:]:
        if h3(pad.x, pad.surface, pad.z, 11) < 0.22:
            b.put(pad.x, pad.surface - 4, pad.z, end_rod("down"))
    decorate_spiral_tiers(b, pads, cp_indices, fin)
    # Final safety carve: scenery must never intrude on the race line.
    carve_route(b, pads)
    prune_unsupported(b)
    for idx, pad in enumerate(pads):
        decorate_pad(b, pad, pads, idx)

    return Course(cid="spiral", name="Sky Spiral Spire", builder=b, pads=pads,
                  checkpoint_indices=cp_indices, finish_index=fin,
                  global_fall=0, reset_on_lava=True, reset_on_water=False)


# --------------------------------------------------------------------------- #
# Volcano course
# --------------------------------------------------------------------------- #
def decorate_volcano_stage3(b, pads, cp_indices):
    """Iron-bar / chain silhouette beside the blackstone neo-jumps."""
    for i in range(cp_indices[1] + 1, cp_indices[2]):
        pad = pads[i]
        if i % 3 != 0 or pad.kind != "jump":
            continue
        px = pad.x + (2 if i % 2 == 0 else -2)
        pz = pad.z
        b.put(px, pad.surface, pz, bs("minecraft:polished_blackstone"))
        b.put(px, pad.surface + 1, pz, pane("minecraft:iron_bars"))
        b.put(px, pad.surface + 2, pz, chain("y"))


def build_volcano(registry):
    b = CourseBuilder()
    cx, cz = 40, 40

    # Caldera: solid base, outer cone, inner bowl, contained lava pool.
    outer_base, rim_radius, inner_bottom = 26, 22, 13
    for yy in range(0, 35):
        if yy < 4:
            r_out = outer_base
            r_in = inner_bottom
        else:
            r_out = outer_base - (outer_base - rim_radius) * min(1.0, (yy - 4) / 30.0)
            r_in = inner_bottom + (rim_radius - inner_bottom) * min(1.0, max(0.0, (yy - 6) / 28.0))
        for dx in range(-outer_base, outer_base + 1):
            for dz in range(-outer_base, outer_base + 1):
                dist = math.hypot(dx, dz)
                if dist > r_out:
                    continue
                if yy >= 6 and dist < r_in:
                    continue
                if yy < 4:
                    state = volcano_basalt(dx, yy, dz)
                elif dist >= r_out - 1.2:
                    state = volcano_basalt(dx, yy, dz)
                elif dist <= r_in + 1.2:
                    state = volcano_inner_wall(dx, yy, dz)
                else:
                    state = volcano_basalt(dx, yy, dz)
                b.put(cx + dx, yy, cz + dz, state)
    # Solid caldera floor and the lava lake (inset far from every bbox face).
    for dx, dz in square(inner_bottom):
        if math.hypot(dx, dz) <= inner_bottom:
            b.put(cx + dx, 4, cz + dz, bs("minecraft:blackstone"))
    for dx, dz in square(12):
        if math.hypot(dx, dz) <= 12:
            if math.hypot(dx, dz) > 11.2:
                b.put(cx + dx, 5, cz + dz, bs("minecraft:magma_block"))
            else:
                b.put(cx + dx, 5, cz + dz, bs("minecraft:lava"))

    # None of the liquid may touch an outer bbox face.
    # (The normalized bbox is much larger than the 12-radius lake.)

    # Rim decoration: crimson/warped stems, nether wart, shroomlight.
    for ang in range(0, 360, 14):
        a = math.radians(ang)
        rr = rim_radius
        x = round(cx + rr * math.cos(a))
        z = round(cz + rr * math.sin(a))
        if h3(x, 34, z, 3) < 0.30:
            b.put(x, 34, z, bs("minecraft:crimson_stem", axis="y"))
            b.put(x, 35, z, bs("minecraft:crimson_stem", axis="y"))
            b.put(x, 36, z, bs("minecraft:nether_wart_block"))
        elif h3(x, 34, z, 5) < 0.22:
            b.put(x, 34, z, bs("minecraft:warped_stem", axis="y"))
            b.put(x, 35, z, bs("minecraft:warped_wart_block"))
        elif h3(x, 34, z, 9) < 0.12:
            b.put(x, 34, z, bs("minecraft:shroomlight"))

    # Stage routes -----------------------------------------------------------
    def stage(start, end, r0, r1, a0, a1, y0, y1, allow_drop=False):
        samples = arc_samples(cx, cz, r0, r1, a0, a1, 0.4)
        route = greedy_route(samples, 2.2, 3.0)
        # Always finish on the authored stage endpoint so the next stage
        # starts exactly where this one ended (and the checkpoint sits there).
        if route and samples and route[-1] != samples[-1]:
            route.append(samples[-1])
        heights = asset_heights(len(route), y0, y1, allow_drop=allow_drop)
        return route, heights

    all_pads = []
    cp_indices = []
    step = 0

    # Stage 1: high southern approach bridge above the rim -> CP1.
    # It is deliberately above the stage-5 rim gauntlet so the two route
    # layers never share a headroom column.
    s1, h1 = stage((40, 15), (40, 24), 24, 16, 90, 270, 44, 46)
    p1 = make_pads_from_route(s1, h1, kind_at={0: "spawn"},
                              palette=lambda i, y: ("minecraft:blackstone", "minecraft:polished_blackstone", "minecraft:basalt"))
    p1[0].half = 2
    p1[0].top = "minecraft:quartz_block"
    all_pads.extend(p1[:])
    cp_indices.append(len(all_pads) - 1)
    all_pads[-1].kind = "cp"
    all_pads[-1].half = 2
    all_pads[-1].top = "minecraft:gold_block"

    # Stage 2: descend over the contained magma pool -> CP2.
    s2, h2 = stage((40, 56), (40, 37), 16, 3, 270, 630, 46, 10, allow_drop=True)
    p2 = make_pads_from_route(s2, h2,
                              palette=lambda i, y: ("minecraft:basalt", "minecraft:polished_blackstone", "minecraft:blackstone"))
    all_pads.extend(p2[1:])
    cp_indices.append(len(all_pads) - 1)
    all_pads[-1].kind = "cp"
    all_pads[-1].half = 2
    all_pads[-1].top = "minecraft:gold_block"

    # Stage 3: iron-bar / chain blackstone neo-hops up the inner wall -> CP3.
    s3, h3r = stage((40, 58), (40, 22), 3, 18, 630, 810, 10, 20)
    p3 = make_pads_from_route(s3, h3r,
                              palette=lambda i, y: ("minecraft:polished_blackstone_bricks", "minecraft:blackstone", "minecraft:polished_blackstone"))
    all_pads.extend(p3[1:])
    cp_indices.append(len(all_pads) - 1)
    all_pads[-1].kind = "cp"
    all_pads[-1].half = 2
    all_pads[-1].top = "minecraft:gold_block"

    # Stage 4: magma boost ascent -> CP4.  Sprinkle Jump Boost II pads.
    s4, h4 = stage((40, 22), (40, 17), 18, 23, 810, 990, 20, 32)
    p4 = make_pads_from_route(s4, h4,
                              palette=lambda i, y: ("minecraft:blackstone", "minecraft:gilded_blackstone", "minecraft:polished_blackstone"))
    for i in range(len(p4)):
        if i % 4 == 0 and i < len(p4) - 1:
            p4[i].top = "minecraft:lime_concrete"
        elif i % 4 == 2:
            p4[i].top = "minecraft:light_blue_concrete"
        elif i % 4 == 3:
            p4[i].top = "minecraft:slime_block"
    all_pads.extend(p4[1:])
    cp_indices.append(len(all_pads) - 1)
    all_pads[-1].kind = "cp"
    all_pads[-1].half = 2
    all_pads[-1].top = "minecraft:gold_block"

    # Stage 5: crimson rim gauntlet -> CP5.
    s5, h5 = stage((40, 17), (16, 40), 23, 24, 990, 1260, 32, 42)
    p5 = make_pads_from_route(s5, h5,
                              palette=lambda i, y: ("minecraft:polished_blackstone_bricks", "minecraft:crimson_planks", "minecraft:blackstone"))
    all_pads.extend(p5[1:])
    cp_indices.append(len(all_pads) - 1)
    all_pads[-1].kind = "cp"
    all_pads[-1].half = 2
    all_pads[-1].top = "minecraft:gold_block"

    # Final ascent along the rim to the summit shrine above the south rim.
    s6, h6 = stage((16, 40), (40, 16), 24, 24, 180, 270, 42, 54)
    p6 = make_pads_from_route(s6, h6,
                              palette=lambda i, y: ("minecraft:blackstone", "minecraft:gilded_blackstone", "minecraft:polished_blackstone"))
    all_pads.extend(p6[1:])
    fin = len(all_pads) - 1
    all_pads[-1].kind = "finish"
    all_pads[-1].half = 2
    all_pads[-1].top = "minecraft:diamond_block"
    all_pads[-1].base = "minecraft:polished_blackstone_bricks"

    # Cap duplicate checkpoints that share a pad with a stage boundary.
    cp_indices = sorted(set(cp_indices))
    while len(cp_indices) < 5:
        cp_indices.append(min(fin - 1, cp_indices[-1] + 1))

    flatten_marker_approaches(all_pads, [fin] + cp_indices)

    # Build pads + carve the race line before the heavy scenery is added.
    for pad in all_pads:
        build_pad_floor(b, pad)
    trim_raised_pads(b, all_pads)
    carve_route(b, all_pads)

    # Nether-brick gate near spawn / CP1.
    gx, gz = 40, 19
    for dx in (-3, 3):
        for dy in range(1, 5):
            b.put(gx + dx, 38 + dy, gz, bs("minecraft:nether_bricks"))
    for dx in range(-3, 4):
        b.put(gx + dx, 42, gz, bs("minecraft:nether_bricks"))
    for dx in (-2, 2):
        b.put(gx + dx, 43, gz, bs("minecraft:nether_brick_fence"))
    b.put(gx, 44, gz, bs("minecraft:shroomlight"))

    # Basalt columns under the stage-2 pads that cross the lava lake.
    for pad in all_pads:
        rr = math.hypot(pad.x - cx, pad.z - cz)
        if rr <= 13.5:
            for yy in range(6, pad.surface - 1):
                b.put(pad.x, yy, pad.z, volcano_basalt(pad.x - cx, yy, pad.z - cz))
            b.put(pad.x, 5, pad.z, bs("minecraft:basalt"))
        elif rr <= 22.5 and pad.surface <= 34:
            for yy in range(max(6, pad.surface - 6), pad.surface - 1):
                b.put(pad.x, yy, pad.z, volcano_basalt(pad.x - cx, yy, pad.z - cz))

    # Hazard pads over the lake (not on the route): red concrete / magma.
    for ang, block in ((280, "minecraft:red_concrete"), (300, "minecraft:magma_block"),
                       (320, "minecraft:red_concrete"), (340, "minecraft:magma_block")):
        a = math.radians(ang)
        hx = round(cx + 11 * math.cos(a))
        hz = round(cz + 11 * math.sin(a))
        b.put(hx, 8, hz, bs(block))
        for yy in range(6, 8):
            b.put(hx, yy, hz, bs("minecraft:basalt"))

    # Summit shrine support pillar from the rim to the finish platform.
    fx, fz = all_pads[fin].x, all_pads[fin].z
    for yy in range(34, all_pads[fin].surface - 2):
        for dx, dz in square(1):
            b.put(fx + dx, yy, fz + dz, bs("minecraft:polished_blackstone_bricks"))

    # Decorative iron bars / chains around the rim walkway.  Keep them one
    # block inside the rim so the wall block always has solid basalt below.
    for ang in range(0, 360, 18):
        a = math.radians(ang)
        x = round(cx + rim_radius * math.cos(a))
        z = round(cz + rim_radius * math.sin(a))
        b.put(x, 34, z, bs("minecraft:polished_blackstone_bricks"))
        if h3(x, 34, z, 17) < 0.35:
            b.put(x, 35, z, bs("minecraft:polished_blackstone_brick_wall"))
            b.put(x, 36, z, chain("y"))
        elif h3(x, 34, z, 19) < 0.20:
            b.put(x, 35, z, bs("minecraft:polished_blackstone_brick_wall"))
            b.put(x, 36, z, bs("minecraft:iron_bars"))

    decorate_volcano_stage3(b, all_pads, cp_indices)
    # Final safety carve, then re-add pad-adjacent decorations.
    carve_route(b, all_pads)
    prune_unsupported(b)
    for idx, pad in enumerate(all_pads):
        decorate_pad(b, pad, all_pads, idx)

    return Course(cid="volcano", name="Inferno Caldera", builder=b, pads=all_pads,
                  checkpoint_indices=cp_indices, finish_index=fin,
                  global_fall=0, reset_on_lava=True, reset_on_water=False)


def volcano_basalt(dx, yy, dz):
    n = h3(dx, yy, dz, 41)
    if n < 0.16:
        return bs("minecraft:basalt", axis="y")
    if n < 0.30:
        return bs("minecraft:blackstone")
    if n < 0.40:
        return bs("minecraft:deepslate")
    if n < 0.44:
        return bs("minecraft:magma_block")
    return bs("minecraft:smooth_basalt")


def volcano_inner_wall(dx, yy, dz):
    n = h3(dx, yy, dz, 73)
    if n < 0.10:
        return bs("minecraft:magma_block")
    if n < 0.20:
        return bs("minecraft:shroomlight")
    if n < 0.45:
        return bs("minecraft:deepslate")
    if n < 0.70:
        return bs("minecraft:blackstone")
    return bs("minecraft:basalt", axis="y")


# --------------------------------------------------------------------------- #
# Paradise course
# --------------------------------------------------------------------------- #
def build_paradise(registry):
    b = CourseBuilder()

    route_points = []
    heights = []
    kind_at = {}
    palette_specs = []

    def add(x, z, surface, theme, kind="jump", special=None):
        route_points.append((x, z))
        heights.append(surface)
        palette_specs.append(theme)
        if kind != "jump":
            kind_at[len(route_points) - 1] = kind
        if special:
            kind_set[len(route_points) - 1] = special

    kind_set = {}

    # Island 1: Plains Timber Outpost.
    add(8, 44, 11, "plains", "spawn")
    add(11, 43, 11, "plains")
    add(13, 41, 12, "plains")
    add(16, 39, 12, "plains", "cp")
    cp1 = len(route_points) - 1
    # Bridge to island 2.
    for x, z in bridge_interior(16, 39, 24, 17):
        add(x, z, 0, "bridge")
    add(24, 17, 15, "cherry")
    add(26, 14, 15, "cherry")
    add(28, 12, 16, "cherry", "cp")
    cp2 = len(route_points) - 1
    # Bridge to island 3.
    for x, z in bridge_interior(28, 12, 36, 31):
        add(x, z, 0, "bridge")
    add(36, 31, 19, "desert")
    add(39, 34, 19, "desert")
    add(40, 37, 20, "desert", "cp")
    cp3 = len(route_points) - 1
    # Bridge to island 4.
    for x, z in bridge_interior(40, 37, 51, 16):
        add(x, z, 0, "bridge")
    add(51, 16, 23, "ice")
    add(54, 13, 23, "ice")
    add(54, 10, 24, "ice", "cp")
    cp4 = len(route_points) - 1
    # Bridge to island 5.
    for x, z in bridge_interior(54, 10, 63, 27):
        add(x, z, 0, "bridge")
    add(63, 27, 27, "nether")
    add(66, 31, 27, "nether")
    add(67, 34, 28, "nether", "cp")
    cp5 = len(route_points) - 1
    # Bridge to island 6.  Approach it from the east so the route never
    # doubles back over the island-5 checkpoint approach.
    for x, z in bridge_interior(67, 34, 72, 27):
        add(x, z, 0, "bridge")
    add(72, 27, 31, "end")
    add(72, 23, 32, "end")
    add(71, 19, 32, "end")
    add(70, 15, 33, "end", "finish")
    fin = len(route_points) - 1

    # Fill bridge heights by interpolating between the surrounding island pads.
    known = [i for i in range(len(route_points)) if heights[i] != 0]
    for a, c in zip(known, known[1:]):
        if c - a <= 1:
            continue
        y0, y1 = heights[a], heights[c]
        for k in range(1, c - a):
            heights[a + k] = round(y0 + (y1 - y0) * (k / (c - a)))
            # Bridge signs are +1/flat only.
            if heights[a + k] > heights[a + k - 1] + 1:
                heights[a + k] = heights[a + k - 1] + 1

    themes = {
        "plains": ("minecraft:oak_planks", "minecraft:cobblestone", "minecraft:oak_log"),
        "cherry": ("minecraft:cherry_planks", "minecraft:mossy_cobblestone", "minecraft:cherry_log"),
        "desert": ("minecraft:smooth_sandstone", "minecraft:cut_sandstone", "minecraft:sandstone"),
        "ice": ("minecraft:packed_ice", "minecraft:blue_ice", "minecraft:blue_ice"),
        "nether": ("minecraft:polished_blackstone_bricks", "minecraft:blackstone", "minecraft:blackstone"),
        "end": ("minecraft:purpur_block", "minecraft:obsidian", "minecraft:end_stone_bricks"),
        "bridge": ("minecraft:smooth_quartz", "minecraft:quartz_block", "minecraft:deepslate_tiles"),
    }

    def palette(i, surface):
        return themes[palette_specs[i]]

    pads = make_pads_from_route(route_points, heights, kind_at=kind_at,
                                palette=palette, special_at=kind_set)
    cp_indices = [cp1, cp2, cp3, cp4, cp5]
    for idx in (cp1, cp2, cp3, cp4, cp5):
        pads[idx].kind = "cp"
        pads[idx].half = 2
        pads[idx].top = "minecraft:gold_block"
        pads[idx].base = "minecraft:deepslate_tiles"
    pads[0].half = 2
    pads[0].top = "minecraft:quartz_block"
    pads[fin].half = 2
    pads[fin].kind = "finish"
    pads[fin].top = "minecraft:diamond_block"
    pads[fin].base = "minecraft:obsidian"

    # Speed / jump pads on the themed islands.
    for idx, pad in enumerate(pads):
        theme = palette_specs[idx]
        if theme == "cherry" and pad.kind == "jump" and idx % 2 == 0:
            pad.top = "minecraft:lime_concrete"
        if theme == "ice" and pad.kind == "jump":
            pad.top = "minecraft:light_blue_concrete" if idx % 2 == 0 else "minecraft:packed_ice"
        if theme == "nether" and pad.kind == "jump" and idx % 2 == 0:
            pad.top = "minecraft:gilded_blackstone"

    # Any hand-authored island chord that is a hair too long gets one or two
    # stepping stones inserted before the marker indices are finalised.
    pads = merge_close_pads(densify_pads(pads))
    flatten_long_rises(pads)
    cp_indices = [i for i, pad in enumerate(pads) if pad.kind == "cp"]
    fin = next(i for i, pad in enumerate(pads) if pad.kind == "finish")

    flatten_marker_approaches(pads, [fin] + cp_indices)
    for pad in pads:
        build_pad_floor(b, pad)
    trim_raised_pads(b, pads)
    carve_route(b, pads)

    # Six floating islands with sculpted undersides and themed architecture.
    build_island(b, 12, 40, 10, 8, "plains")
    decorate_plains(b, 12, 40, 10)
    build_island(b, 26, 14, 14, 7, "cherry")
    decorate_cherry(b, 26, 14, 14)
    build_island(b, 40, 38, 18, 8, "desert")
    decorate_desert(b, 40, 38, 18)
    build_island(b, 54, 12, 22, 8, "ice")
    decorate_ice(b, 54, 12, 22)
    build_island(b, 66, 36, 26, 7, "nether")
    decorate_nether(b, 66, 36, 26)
    build_island(b, 70, 16, 31, 7, "end")
    decorate_end(b, 70, 16, 31)

    # Final safety carve, then restore pad-adjacent decorations.
    carve_route(b, pads)
    prune_unsupported(b)
    for idx, pad in enumerate(pads):
        decorate_pad(b, pad, pads, idx)

    return Course(cid="paradise", name="Biome Sky Gauntlet", builder=b, pads=pads,
                  checkpoint_indices=cp_indices, finish_index=fin,
                  global_fall=0, reset_on_lava=True, reset_on_water=False)


def build_island(b, cx, cz, top_y, radius, theme):
    top_block = {
        "plains": "minecraft:grass_block",
        "cherry": "minecraft:grass_block",
        "desert": "minecraft:sandstone",
        "ice": "minecraft:snow_block",
        "nether": "minecraft:nether_wart_block",
        "end": "minecraft:end_stone",
    }[theme]
    sub_block = {
        "plains": "minecraft:dirt",
        "cherry": "minecraft:dirt",
        "desert": "minecraft:sandstone",
        "ice": "minecraft:packed_ice",
        "nether": "minecraft:blackstone",
        "end": "minecraft:end_stone_bricks",
    }[theme]
    depth = radius + 2
    for dy in range(depth + 1):
        r = max(0, radius - dy)
        if r == 0:
            b.put(cx, top_y - dy, cz, bs(sub_block))
            continue
        for dx, dz in square(r):
            if dx * dx + dz * dz > r * r + r:
                continue
            if dy == 0:
                state = bs(top_block)
            else:
                state = bs(sub_block if h3(cx + dx, top_y - dy, cz + dz, 5) < 0.72
                           else "minecraft:stone")
            b.put(cx + dx, top_y - dy, cz + dz, state)


def decorate_plains(b, cx, cz, top):
    y = top + 1
    # Timber outpost cabin.
    ox, oz = cx - 5, cz - 3
    for dx in range(0, 5):
        for dz in range(0, 4):
            b.put(ox + dx, y, oz + dz, bs("minecraft:oak_planks"))
    for dx, dz in ((0, 0), (4, 0), (0, 3), (4, 3)):
        for dy in range(1, 4):
            b.put(ox + dx, y + dy, oz + dz, bs("minecraft:oak_log", axis="y"))
    for dx in range(0, 5):
        for dz in range(0, 4):
            b.put(ox + dx, y + 4, oz + dz, bs("minecraft:oak_planks"))
    for dx, dz in ((1, 1), (3, 2)):
        b.put(ox + dx, y + 1, oz + dz, pane("minecraft:glass_pane"))
    b.put(ox + 2, y + 1, oz, bs("minecraft:oak_door"))
    b.put(ox + 2, y + 2, oz, bs("minecraft:oak_door", half="upper", hinge="left"))
    b.put(ox + 2, y + 3, oz + 1, lantern(True))
    # Oak-leaf canopy with log supports.
    for (lx, lz) in ((cx + 4, cz + 5), (cx + 6, cz + 2), (cx + 2, cz + 7)):
        for dy in range(0, 4):
            b.put(lx, y + dy, lz, bs("minecraft:oak_log", axis="y"))
        for dx, dz in square(2):
            if abs(dx) + abs(dz) <= 3:
                b.put(lx + dx, y + 4, lz + dz, leaves("minecraft:oak_leaves"))
                if abs(dx) + abs(dz) <= 1:
                    b.put(lx + dx, y + 5, lz + dz, leaves("minecraft:oak_leaves"))
    # Cobble bridge along the route.
    for dx in range(-1, 2):
        for dz in range(-1, 2):
            b.put(cx + dx, top, cz + 9 + dz, bs("minecraft:cobblestone"))
    for dz in (7, 10):
        b.put(cx - 2, y, cz + dz, bs("minecraft:cobblestone_wall"))
        b.put(cx + 2, y, cz + dz, bs("minecraft:cobblestone_wall"))
    for dx, dz in ((-2, 7), (2, 10)):
        b.put(cx + dx, y + 1, cz + dz, lantern(False))
    # Grass tufts on supported grass.
    for dx, dz in ((cx - 2, cz + 2), (cx + 3, cz - 1), (cx + 1, cz + 5)):
        b.put(dx, y, dz, bs("minecraft:short_grass"))
        b.put(dx, top, dz, bs("minecraft:grass_block"))


def decorate_cherry(b, cx, cz, top):
    y = top + 1
    # Cherry shrine terrace.
    for dx, dz in square(4):
        if chebyshev_radius(dx, dz) <= 4:
            b.put(cx + dx, top, cz + dz, bs("minecraft:cherry_planks"))
    for sx in (-3, 3):
        for sz in (-3, 3):
            for dy in range(1, 5):
                b.put(cx + sx, y + dy - 1, cz + sz, bs("minecraft:cherry_log", axis="y"))
    for dx in range(-3, 4):
        b.put(cx + dx, y + 4, cz - 3, bs("minecraft:cherry_planks"))
        b.put(cx + dx, y + 4, cz + 3, bs("minecraft:cherry_planks"))
    for dz in range(-3, 4):
        b.put(cx - 3, y + 4, cz + dz, bs("minecraft:cherry_planks"))
        b.put(cx + 3, y + 4, cz + dz, bs("minecraft:cherry_planks"))
    b.put(cx, y + 5, cz, bs("minecraft:chiseled_quartz_block"))
    b.put(cx, y + 6, cz, bs("minecraft:gold_block"))
    # Cherry blossom canopy.
    for dx, dz in square(5):
        if 2 <= abs(dx) + abs(dz) <= 6 and h3(cx + dx, y + 4, cz + dz, 21) < 0.62:
            b.put(cx + dx, y + 4, cz + dz, leaves("minecraft:cherry_leaves"))
            if abs(dx) + abs(dz) <= 4:
                b.put(cx + dx, y + 5, cz + dz, leaves("minecraft:cherry_leaves"))
    # Moss and lanterns.
    for dx, dz in ((-2, 0), (2, 0), (0, 2), (0, -2)):
        b.put(cx + dx, y, cz + dz, bs("minecraft:moss_carpet"))
        b.put(cx + dx, top, cz + dz, bs("minecraft:moss_block"))
    for dx, dz in ((-3, 0), (3, 0)):
        b.put(cx + dx, y + 3, cz + dz, lantern(True))
    b.put(cx + 2, y, cz + 4, bs("minecraft:short_grass"))
    b.put(cx + 2, top, cz + 4, bs("minecraft:grass_block"))


def decorate_desert(b, cx, cz, top):
    y = top + 1
    # Sandstone temple platform and chiseled arches (no sand!).
    for dx, dz in square(4):
        if chebyshev_radius(dx, dz) <= 4:
            b.put(cx + dx, top, cz + dz, bs("minecraft:smooth_sandstone"))
    for sx in (-3, 3):
        for sz in (-3, 3):
            for dy in range(1, 5):
                b.put(cx + sx, y + dy - 1, cz + sz, bs("minecraft:chiseled_sandstone"))
    for dx in range(-3, 4):
        b.put(cx + dx, y + 4, cz - 3, bs("minecraft:cut_sandstone"))
        b.put(cx + dx, y + 4, cz + 3, bs("minecraft:cut_sandstone"))
    for dz in range(-3, 4):
        b.put(cx - 3, y + 4, cz + dz, bs("minecraft:cut_sandstone"))
        b.put(cx + 3, y + 4, cz + dz, bs("minecraft:cut_sandstone"))
    for dx, dz in ((-2, -2), (2, -2), (-2, 2), (2, 2)):
        b.put(cx + dx, y, cz + dz, stairs("minecraft:sandstone_stairs", "south"))
    # Stepped pyramid silhouette.
    for layer in range(1, 4):
        r = 4 - layer
        for dx, dz in square(max(0, r)):
            if chebyshev_radius(dx, dz) <= max(0, r):
                b.put(cx + dx, y + layer + 3, cz + dz, bs("minecraft:cut_sandstone"))
    b.put(cx, y + 7, cz, bs("minecraft:gold_block"))
    # Sandstone arch over the route.
    for dz in (-1, 1):
        b.put(cx + 2, y + 1, cz + dz, bs("minecraft:sandstone_wall"))
        b.put(cx + 2, y + 2, cz + dz, bs("minecraft:sandstone_wall"))
    b.put(cx + 2, y + 3, cz, bs("minecraft:chiseled_sandstone"))
    b.put(cx + 2, y + 4, cz, bs("minecraft:gold_block"))


def decorate_ice(b, cx, cz, top):
    y = top + 1
    # Frozen glacier ridges.
    for i, (dx, dz) in enumerate(((4, 0), (0, 4), (-4, 0), (0, -4))):
        for dy in range(0, 4 + (i % 2)):
            b.put(cx + dx, top + dy, cz + dz, bs("minecraft:blue_ice"))
    for dx, dz in square(3):
        if chebyshev_radius(dx, dz) == 3:
            b.put(cx + dx, y, cz + dz, bs("minecraft:packed_ice"))
    # Ice arch.
    for dz in (-2, 2):
        for dy in range(1, 4):
            b.put(cx + 3, y + dy - 1, cz + dz, bs("minecraft:packed_ice"))
    b.put(cx + 3, y + 3, cz, bs("minecraft:blue_ice"))
    b.put(cx + 3, y + 4, cz, bs("minecraft:sea_lantern"))
    # Snow-covered rocks.
    for dx, dz in ((-2, -2), (2, 2), (-1, 3)):
        b.put(cx + dx, y, cz + dz, bs("minecraft:snow_block"))
        b.put(cx + dx, y + 1, cz + dz, bs("minecraft:packed_ice"))


def decorate_nether(b, cx, cz, top):
    y = top + 1
    # Bastion wall segments (never on the route).
    for dx in range(-5, 6):
        for dy in range(0, 3):
            if abs(dx) % 2 == 0:
                b.put(cx + dx, y + dy, cz - 5, bs("minecraft:polished_blackstone_bricks"))
                b.put(cx + dx, y + dy, cz + 5, bs("minecraft:polished_blackstone_bricks"))
    for dx in range(-5, 6, 2):
        b.put(cx + dx, y + 3, cz - 5, bs("minecraft:polished_blackstone_brick_wall"))
        b.put(cx + dx, y + 4, cz - 5, bs("minecraft:iron_bars"))
    # Crimson stems + wart canopy.
    for (sx, sz) in ((cx - 4, cz + 2), (cx + 4, cz - 2), (cx + 1, cz + 4)):
        for dy in range(0, 4):
            b.put(sx, y + dy, sz, bs("minecraft:crimson_stem", axis="y"))
        for dx, dz in square(2):
            if abs(dx) + abs(dz) <= 2:
                b.put(sx + dx, y + 4, sz + dz, bs("minecraft:nether_wart_block"))
    # Hanging chains and shroomlights.
    for dx, dz in ((-3, 0), (3, 0), (0, -3)):
        b.put(cx + dx, y + 3, cz + dz, chain("y"))
        b.put(cx + dx, y + 2, cz + dz, bs("minecraft:shroomlight"))
    for dx, dz in ((-4, -4), (4, 4)):
        b.put(cx + dx, y, cz + dz, bs("minecraft:gilded_blackstone"))


def decorate_end(b, cx, cz, top):
    y = top + 1
    # Purpur sanctuary pillars and stained-glass walls.
    for sx in (-4, 4):
        for sz in (-4, 4):
            for dy in range(0, 6):
                b.put(cx + sx, y + dy, cz + sz, bs("minecraft:purpur_pillar", axis="y"))
            b.put(cx + sx, y + 6, cz + sz, bs("minecraft:purpur_block"))
    for dx in range(-4, 5):
        for dy in (2, 4):
            b.put(cx + dx, y + dy, cz - 4, bs("minecraft:magenta_stained_glass"))
            b.put(cx + dx, y + dy, cz + 4, bs("minecraft:purple_stained_glass"))
    for dz in range(-4, 5):
        b.put(cx - 4, y + 3, cz + dz, bs("minecraft:cyan_stained_glass"))
        b.put(cx + 4, y + 3, cz + dz, bs("minecraft:white_stained_glass"))
    # Ladder column against a solid obsidian wall.
    for dy in range(0, 5):
        b.put(cx - 4, y + dy, cz, ladder("east"))
        b.put(cx - 5, y + dy, cz, bs("minecraft:obsidian"))
    # End rods and finish shrine crown.
    for dx, dz in ((-2, -2), (2, -2), (-2, 2), (2, 2)):
        b.put(cx + dx, y + 5, cz + dz, end_rod("up"))
    b.put(cx, y + 7, cz, bs("minecraft:purpur_pillar", axis="y"))
    b.put(cx, y + 8, cz, bs("minecraft:end_rod"))
    for dx, dz in square(2):
        if chebyshev_radius(dx, dz) == 2:
            b.put(cx + dx, top, cz + dz, bs("minecraft:obsidian"))
    # A few supported end-stone rocks.
    for dx, dz in ((-2, 3), (3, -2)):
        b.put(cx + dx, y, cz + dz, bs("minecraft:end_stone_bricks"))
        b.put(cx + dx, y + 1, cz + dz, bs("minecraft:purpur_block"))


# We need a deterministic seed for volcano_basalt noise: h3 covers it.
# --------------------------------------------------------------------------- #
# Build / verify / write
# --------------------------------------------------------------------------- #
def build_course(cid, registry):
    if cid == "spiral":
        return build_spiral(registry)
    if cid == "volcano":
        return build_volcano(registry)
    if cid == "paradise":
        return build_paradise(registry)
    raise ValueError("unknown course %s" % cid)


def commit_course(course, registry, out_dir):
    normalize_course(course)
    errors = verify_course(course, registry)
    if errors:
        print("[%s] VERIFY FAILED" % course.cid, file=sys.stderr)
        for error in errors[:40]:
            print("  ERROR:", error, file=sys.stderr)
        if len(errors) > 40:
            print("  ... %d more" % (len(errors) - 40), file=sys.stderr)
        raise SystemExit(1)
    sx, sy, sz = course.size
    root = {
        "DataVersion": TARGET_DATA_VERSION,
        "size": [sx, sy, sz],
        "palette": course.palette,
        "blocks": course.serialized_blocks,
        "entities": ListTag(10, []),
    }
    path = os.path.join(out_dir, "structure", "parkour", "%s.nbt" % course.cid)
    write_nbt_gz(path, root)
    print("[%-8s] %3dx%3dx%3d  blocks=%6d  palette=%3d  cps=%d  %.1f KB"
          % (course.cid, sx, sy, sz, len(course.serialized_blocks),
             len(course.palette), len(course.checkpoint_indices),
             os.path.getsize(path) / 1024.0))
    return course.manifest


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", nargs="?", default="build",
                        choices=["build", "verify", "list"])
    parser.add_argument("--out", default=DEFAULT_OUT,
                        help="data/relicbound directory")
    parser.add_argument("--mc-jar", default=None, help="MC 26.2 merged jar")
    parser.add_argument("--ids", default=None, help="comma-separated subset")
    args = parser.parse_args(argv)

    if args.command == "list":
        for cid in ("spiral", "volcano", "paradise"):
            print(cid)
        return 0

    jar = find_mc_jar(args.mc_jar)
    if not jar:
        raise SystemExit("MC 26.2 merged jar not found; pass --mc-jar")
    registry = BlockRegistry(jar)
    print("MC jar: %s (%d block ids)" % (os.path.basename(jar), len(registry.ids)))

    ids = [v.strip() for v in args.ids.split(",")] if args.ids else ["spiral", "volcano", "paradise"]
    if args.command == "verify":
        ok = True
        manifest_path = os.path.join(args.out, "parkour", "courses.json")
        with open(manifest_path, encoding="utf-8") as f:
            manifest = json.load(f)
        by_id = {c["id"]: c for c in manifest.get("courses", [])}
        for cid in ids:
            if cid not in by_id:
                print("missing course", cid, file=sys.stderr)
                ok = False
                continue
            course = build_course(cid, registry)
            normalize_course(course)
            errors = verify_course(course, registry)
            # Cross-check the committed manifest against the rebuilt markers.
            if course.manifest != by_id[cid]:
                errors.append("committed manifest differs from rebuilt manifest")
            if errors:
                ok = False
                print("[%s] FAIL" % cid)
                for error in errors[:30]:
                    print("  ERROR:", error)
            else:
                print("[%s] OK" % cid)
        return 0 if ok else 1

    courses = []
    for cid in ids:
        courses.append(build_course(cid, registry))
    manifests = []
    for course in courses:
        manifests.append(commit_course(course, registry, args.out))
    manifest = {"courses": manifests}
    path = os.path.join(args.out, "parkour", "courses.json")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2)
        f.write("\n")
    print("wrote %s" % path)
    return 0


if __name__ == "__main__":
    sys.exit(main())

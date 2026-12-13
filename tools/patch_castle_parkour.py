#!/usr/bin/env python3
"""Make the bundled Castle parkour route race-safe.

The original Castle map was built with Create/Adorn/Stoneworks and command
blocks. After conversion to a 26.2 structure, parts of the race route have
holes or closed doors. This script follows the walkable route from the prison
spawn to the emerald escape gate, lays a one-wide stone-brick race path (with
head room), and adds checkpoint pads. The rest of the castle is untouched.

Usage:
    python3 tools/patch_castle_parkour.py <castle.nbt> <castle_patched.nbt>
"""
import collections
import sys

import nbtlib

START = (59, 15, 42)       # relative to the structure origin
FINISH = (147, 24, 67)
CHECKPOINTS = [(59, 15, 42), (86, 24, 39), (103, 24, 53),
               (121, 24, 64), (139, 22, 64)]

PASS_KEYS = (
    "air", "water", "short_grass", "tall_grass", "fern", "vine", "snow",
    "seagrass", "lily_pad", "light", "tripwire", "redstone_wire", "torch",
    "button", "lever", "pressure_plate", "rail", "flower", "sapling", "crop",
    "sign", "banner", "carpet", "ladder", "door", "trapdoor", "gate", "web",
    "scaffolding", "moss_carpet", "roots", "sprouts", "azalea", "bud",
    "amethyst", "pointed_dripstone",
)


def name_of(state):
    n = state.get("Name") if hasattr(state, "get") else state
    return str(n.value) if hasattr(n, "value") else str(n)


def short(name):
    return name.split(":", 1)[1] if ":" in name else name


def passable(name):
    if not name:
        return True
    return any(k in short(name) for k in PASS_KEYS)


def solid(name):
    return bool(name) and not passable(name)


def make(name):
    return nbtlib.Compound({"Name": nbtlib.String(name)})


def main(in_path, out_path):
    src = nbtlib.load(in_path)
    sx, sy, sz = (int(v) for v in src["size"])
    palette = list(src["palette"])
    state_to_name = {i: name_of(p) for i, p in enumerate(palette)}
    grid = {}
    for b in src["blocks"]:
        x, y, z = (int(v) for v in b["pos"])
        grid[(x, y, z)] = state_to_name[int(b["state"])]

    def at(p):
        return grid.get(p)

    def set_block(p, name):
        if 0 <= p[0] < sx and 0 <= p[1] < sy and 0 <= p[2] < sz:
            grid[p] = name

    def clear(p):
        if p in grid and solid(grid[p]):
            del grid[p]
        else:
            grid.pop(p, None)

    def standable(p):
        x, y, z = p
        if not (0 <= x < sx and 1 <= y < sy - 1 and 0 <= z < sz):
            return False
        feet, head = at((x, y, z)), at((x, y + 1, z))
        below = at((x, y - 1, z))
        if feet and not passable(feet):
            return False
        if head and not passable(head):
            return False
        return solid(below) or (feet and "ladder" in short(feet)) or (feet and "vine" in short(feet))

    dirs = [(dx, dz) for dx in (-1, 0, 1) for dz in (-1, 0, 1)
            if not (dx == 0 and dz == 0)]

    def bfs(allow_jumps=True):
        q = collections.deque([START])
        prev = {START: None}
        while q:
            x, y, z = q.popleft()
            if abs(x - FINISH[0]) <= 3 and abs(y - FINISH[1]) <= 3 and abs(z - FINISH[2]) <= 3:
                path = []
                c = (x, y, z)
                while c is not None:
                    path.append(c)
                    c = prev[c]
                path.reverse()
                return path
            for dx, dz in dirs:
                for dy in range(1, -7, -1):
                    t = (x + dx, y + dy, z + dz)
                    if not standable(t):
                        continue
                    if dy > 0 and not all(passable(at((x + dx, y + yy, z + dz)))
                                         for yy in range(1, dy + 1)):
                        continue
                    if t not in prev:
                        prev[t] = (x, y, z)
                        q.append(t)
            if allow_jumps:
                for d in range(2, 4):
                    for dx, dz in dirs:
                        for dy in range(1, -5, -1):
                            t = (x + dx * d, y + dy, z + dz * d)
                            if not standable(t):
                                continue
                            if not all(passable(at((x + dx * s, y, z + dz * s)))
                                       and passable(at((x + dx * s, y + 1, z + dz * s)))
                                       for s in range(1, d)):
                                continue
                            if t not in prev:
                                prev[t] = (x, y, z)
                                q.append(t)
        return None

    floor = "minecraft:stone_bricks"

    def bridge(a, b):
        low = min(a[1], b[1])
        steps = max(abs(b[0] - a[0]), abs(b[2] - a[2]))
        if steps <= 1:
            return
        for i in range(1, steps):
            x = round(a[0] + (b[0] - a[0]) * i / steps)
            z = round(a[2] + (b[2] - a[2]) * i / steps)
            fp = (x, low - 1, z)
            if not solid(at(fp)):
                set_block(fp, floor)
            clear((x, low, z))
            clear((x, low + 1, z))

    def carve(path):
        for (x, y, z) in path:
            fp = (x, y - 1, z)
            if not solid(at(fp)):
                set_block(fp, floor)
            clear((x, y, z))
            clear((x, y + 1, z))
        for a, b in zip(path, path[1:]):
            bridge(a, b)

    # Iterate: find a route, carve it, then require a strict walkable route.
    path = None
    for _ in range(5):
        path = bfs(allow_jumps=True)
        if path is None:
            raise SystemExit("no route to finish")
        carve(path)
        strict = bfs(allow_jumps=False)
        if strict is not None:
            path = strict
            carve(path)
            break
    else:
        strict = bfs(allow_jumps=False)
        if strict is None:
            raise SystemExit("carved route is still not walkable")
        path = strict
        carve(path)

    # Checkpoint pads (gold edge, quartz centre, sea-lantern corners).
    for (cx, cy, cz) in CHECKPOINTS:
        for dx in range(-2, 3):
            for dz in range(-2, 3):
                edge = abs(dx) == 2 or abs(dz) == 2
                block = "minecraft:gold_block" if edge else "minecraft:quartz_block"
                set_block((cx + dx, cy - 1, cz + dz), block)
                clear((cx + dx, cy, cz + dz))
                clear((cx + dx, cy + 1, cz + dz))
                if abs(dx) == 2 and abs(dz) == 2:
                    set_block((cx + dx, cy + 2, cz + dz), "minecraft:sea_lantern")

    # Finish pad and gate.
    fx, fy, fz = FINISH
    for dx in range(-2, 3):
        for dz in range(-2, 3):
            edge = abs(dx) == 2 or abs(dz) == 2
            set_block((fx + dx, fy - 1, fz + dz),
                      "minecraft:emerald_block" if edge else "minecraft:diamond_block")
            clear((fx + dx, fy, fz + dz))
            clear((fx + dx, fy + 1, fz + dz))
    for dx in (-2, 2):
        for dy in range(1, 4):
            set_block((fx + dx, fy + dy, fz + 2), "minecraft:gold_block")
    for dx in range(-2, 3):
        set_block((fx + dx, fy + 4, fz + 2), "minecraft:gold_block")

    # Re-carve the path in case a pad or the gate touched it.
    strict = bfs(allow_jumps=False)
    if strict is None:
        path = bfs(allow_jumps=True)
        if path is None:
            raise SystemExit("finish pads blocked the route")
        carve(path)
        strict = bfs(allow_jumps=False)
        if strict is None:
            raise SystemExit("finish pads blocked the route")
    carve(strict)

    # Rebuild the NBT palette and block list.
    new_palette = []
    index = {}

    def idx_for(name):
        if name not in index:
            index[name] = len(new_palette)
            new_palette.append(make(name))
        return index[name]

    blocks = nbtlib.List[nbtlib.Compound]([])
    for (x, y, z) in sorted(grid):
        blocks.append(nbtlib.Compound({
            "pos": nbtlib.List[nbtlib.Int]([nbtlib.Int(x), nbtlib.Int(y), nbtlib.Int(z)]),
            "state": nbtlib.Int(idx_for(grid[(x, y, z)])),
        }))

    out = nbtlib.File({})
    out["DataVersion"] = nbtlib.Int(4903)
    out["size"] = nbtlib.List[nbtlib.Int]([nbtlib.Int(sx), nbtlib.Int(sy), nbtlib.Int(sz)])
    out["palette"] = nbtlib.List[nbtlib.Compound](new_palette)
    out["blocks"] = blocks
    out["entities"] = nbtlib.List[nbtlib.Compound]([])
    out.save(out_path, gzipped=True)

    print(f"route {len(path)} steps")
    print(f"patched structure: {len(blocks)} blocks, {len(new_palette)} palette entries")
    print(f"saved {out_path}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: patch_castle_parkour.py <castle.nbt> <castle_patched.nbt>")
    main(sys.argv[1], sys.argv[2])

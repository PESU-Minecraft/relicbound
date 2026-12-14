#!/usr/bin/env python3
"""Import 3D weapon models/textures from Blades of War 2 into Relicbound.

Private-server use only. Source pack: Zerotekz's Blades of War 2 v2.1
(https://modrinth.com/resourcepack/zerotekzs-blades-of-war-2), 26.2-compatible.

Usage:
    python3 tools/import_weapon_models.py /path/to/extracted/pack
    python3 tools/import_weapon_models.py /path/to/extracted/pack --reskins-only
    python3 tools/import_weapon_models.py --textures-only

The default run regenerates the base relic weapons. ``--reskins-only`` imports
only the secret Anvil cosmetic reskins (``reskin_*``), which is what the 26.2
``minecraft:custom_model_data`` item definitions select:

* Yamato, Gorehowl, Sulfuras, Ginrei Kojaku, Gae Bolg, Deep Silk,
  Terraspark Boots, Crescent Rose, and Radiance.

Every reskin color transform lives in ``RECOLORS`` below and every extra
geometry pass in ``REFINEMENTS``, so the whole set is reproducible from the
upstream pack and the local relicbound base textures:

* Ginrei Kojaku is a fully generated true-3D voxel reishi bow: a 64x64 opaque
  glowing energy atlas, a 3D cross hub, an octagonal inner ring, four long
  cardinal lances, four shorter diagonal spokes and eight concave web arcs,
  plus a 3D Heilig Pfeil arrow on the pulling states.
* Radiance is imported from ``swords/excalibur`` with five sun-crown rays.
* Sulfuras gets five tapered 3D molten spikes.
* Gorehowl is pruned to a single-sided crescent with howling holes and an
  iron back-spike.

Asset sanity is checked with ``python3 tools/validate_assets.py``.
"""
import colorsys
import json
import math
import shutil
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "src/main/resources/assets/relicbound"
MODELS = ASSETS / "models/item"
TEXTURES = ASSETS / "textures/item"
ITEMS = ASSETS / "items"
EQUIPMENT = ASSETS / "equipment"
ARMOR_HUMANOID = ASSETS / "textures/entity/equipment/humanoid"


# ---------------------------------------------------------------------------
# Texture recoloring helpers
# ---------------------------------------------------------------------------

def _clamp(value):
    return max(0, min(255, round(value)))


def hue_shift(path: Path, ranges, target_degrees):
    """Shift hue for saturated pixels whose hue falls inside any (lo, hi) range."""
    img = Image.open(path).convert("RGBA")
    px = img.load()
    for y in range(img.height):
        for x in range(img.width):
            r, g, b, a = px[x, y]
            if a == 0:
                continue
            h, s, v = colorsys.rgb_to_hsv(r / 255.0, g / 255.0, b / 255.0)
            deg = h * 360.0
            if s < 0.18:
                continue
            if any(lo <= deg <= hi or (lo > hi and (deg >= lo or deg <= hi)) for lo, hi in ranges):
                nh = (target_degrees % 360) / 360.0
                nr, ng, nb = colorsys.hsv_to_rgb(nh, s, v)
                px[x, y] = (round(nr * 255), round(ng * 255), round(nb * 255), a)
    img.save(path)


def _recolor(path: Path, transform):
    """Apply an HSV transform ``fn(h, s, v) -> (h, s, v)`` to every opaque pixel."""
    img = Image.open(path).convert("RGBA")
    px = img.load()
    for y in range(img.height):
        for x in range(img.width):
            r, g, b, a = px[x, y]
            if a == 0:
                continue
            h, s, v = colorsys.rgb_to_hsv(r / 255.0, g / 255.0, b / 255.0)
            h, s, v = transform(h * 360.0, s, v)
            nr, ng, nb = colorsys.hsv_to_rgb((h % 360.0) / 360.0, max(0.0, min(1.0, s)),
                                             max(0.0, min(1.0, v)))
            px[x, y] = (_clamp(nr * 255), _clamp(ng * 255), _clamp(nb * 255), a)
    img.save(path)


def _recolor_xy(path: Path, fn):
    """Apply ``fn(x, y, r, g, b, h, s, v) -> (h, s, v)`` to opaque pixels."""
    img = Image.open(path).convert("RGBA")
    px = img.load()
    for y in range(img.height):
        for x in range(img.width):
            r, g, b, a = px[x, y]
            if a == 0:
                continue
            h, s, v = colorsys.rgb_to_hsv(r / 255.0, g / 255.0, b / 255.0)
            h, s, v = fn(x, y, r, g, b, h * 360.0, s, v)
            nr, ng, nb = colorsys.hsv_to_rgb((h % 360.0) / 360.0,
                                             max(0.0, min(1.0, s)),
                                             max(0.0, min(1.0, v)))
            px[x, y] = (_clamp(nr * 255), _clamp(ng * 255), _clamp(nb * 255), a)
    img.save(path)


def _luma(r, g, b):
    return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0


def _mix(c1, c2, t):
    t = max(0.0, min(1.0, t))
    return tuple(_clamp(c1[i] + (c2[i] - c1[i]) * t) for i in range(3))


def gorehowl_recolor(path: Path):
    """Weathered Warcraft Gorehowl: gunmetal crescents, charcoal iron, leather haft.

    The source ``swords/greataxe`` is a dark blue-grey double-crescent axe. We
    neutralise the blue cast into gunmetal, lift the cutting edges to steel,
    and turn the central haft strip into stained dark-crimson leather with bone
    ferrules. No lava tones remain.
    """
    def fn(x, y, r, g, b, h, s, v):
        in_haft = 55 <= x <= 71 and 52 <= y <= 100
        if in_haft:
            # Deep leather / stained crimson wrap, with pale bone ferrules.
            if v > 0.42:
                return 40.0, 0.22, min(1.0, 0.55 + v * 0.35)      # bone
            wrap = ((y - 52) // 5) % 3 == 0
            if wrap:
                return 352.0, 0.52, 0.10 + v * 0.55              # stained crimson
            return 24.0, 0.46, 0.09 + v * 0.55                  # dark leather
        # Blade: neutral gunmetal with brighter steel edges.
        if v > 0.50:
            return 210.0, 0.04, min(1.0, 0.54 + (v - 0.50) * 1.6)
        return 210.0, 0.055, min(1.0, v * 1.22 + 0.005)

    _recolor_xy(path, fn)


def _sulfuras_head_data(size):
    """Texel mask + guaranteed molten-vein texels for the mace head elements."""
    data = json.loads((MODELS / "bloodfang_mace.json").read_text())
    tw = data.get("texture_size", [size, size])[0]
    mask = set()
    veins = set()
    for el in data["elements"][:3]:
        for fv in el.get("faces", {}).values():
            u1, v1, u2, v2 = (c / 16.0 * tw for c in fv["uv"])
            x0, x1 = sorted((int(min(u1, u2)), int(max(u1, u2))))
            y0, y1 = sorted((int(min(v1, v2)), int(max(v1, v2))))
            for yy in range(max(0, y0), min(size, y1 + 1)):
                for xx in range(max(0, x0), min(size, x1 + 1)):
                    mask.add((xx, yy))
            # One diagonal fissure per mapped face so every visible plate glows.
            steps = max(x1 - x0, y1 - y0)
            for t in range(steps + 1):
                xx = x0 + round(t * (x1 - x0) / max(1, steps))
                yy = y0 + round(t * (y1 - y0) / max(1, steps))
                if 0 <= xx < size and 0 <= yy < size:
                    veins.add((xx, yy))
            if x1 - x0 >= 7 and y1 - y0 >= 7:
                for t in range(steps + 1):
                    xx = x0 + round(t * (x1 - x0) / max(1, steps))
                    yy = y1 - round(t * (y1 - y0) / max(1, steps))
                    if 0 <= xx < size and 0 <= yy < size and (xx + yy) % 2 == 0:
                        veins.add((xx, yy))
    return mask, veins


def sulfuras_recolor(path: Path):
    """Obsidian Sulfuras head with molten red-orange -> yellow-white lava veins."""
    img = Image.open(path).convert("RGBA")
    mask, veins = _sulfuras_head_data(img.width)

    def fn(x, y, r, g, b, h, s, v):
        if (x, y) in mask:
            if (x, y) in veins:
                t = 0.30 + 0.70 * (((x * 7 + y * 13) % 5) / 4.0)
                c = _mix((255, 44, 0), (255, 212, 54), t)
                if t > 0.88:
                    c = (255, 246, 198)
                nh, ns, nv = colorsys.rgb_to_hsv(c[0] / 255.0, c[1] / 255.0, c[2] / 255.0)
                return nh * 360.0, ns, nv
            # Cold, near-black obsidian with a faint warm-iron cast.
            return 250.0, 0.13, 0.045 + (1.0 - _luma(r, g, b)) * 0.075
        # Haft and crossguard: dark iron, but warm runes stay white-hot.
        if s > 0.30 and 0.0 <= h <= 70.0 and v > 0.45:
            return 34.0, 1.0, min(1.0, 0.82 + v * 0.20)
        return 250.0, 0.10, 0.035 + v * 0.34

    px = img.load()
    for yy in range(img.height):
        for xx in range(img.width):
            r, g, b, a = px[xx, yy]
            if a == 0:
                continue
            h, s, v = colorsys.rgb_to_hsv(r / 255.0, g / 255.0, b / 255.0)
            nh, ns, nv = fn(xx, yy, r, g, b, h * 360.0, s, v)
            nr, ng, nb = colorsys.hsv_to_rgb((nh % 360.0) / 360.0, ns, nv)
            px[xx, yy] = (_clamp(nr * 255), _clamp(ng * 255), _clamp(nb * 255), a)
    img.save(path)


def terraspark_recolor(path: Path):
    """Hand-painted Terraspark Boots palette over the Zephyr boots silhouette.

    Emerald/cyan-teal upper, fiery orange-amber lava sole, bright gold buckles
    and wing tips. Alpha is never touched, so the 16x16 silhouette is identical.
    """
    deep_green = (27, 107, 69)
    emerald = (47, 174, 96)
    teal = (51, 198, 176)
    cyan = (74, 224, 216)
    dark_teal = (23, 111, 99)
    gold = (255, 216, 74)
    bright_gold = (255, 227, 107)
    amber = (255, 176, 32)
    orange = (249, 115, 22)
    deep_orange = (194, 65, 12)

    left = {
        (3, 6): deep_green, (4, 6): emerald, (5, 6): emerald,
        (3, 7): deep_green, (4, 7): teal, (5, 7): gold, (6, 7): deep_green,
        (3, 8): teal, (4, 8): teal, (5, 8): gold, (6, 8): teal,
        (2, 9): bright_gold, (3, 9): gold, (4, 9): cyan, (5, 9): gold, (6, 9): dark_teal,
        (1, 10): emerald, (2, 10): teal, (3, 10): amber, (4, 10): amber,
        (5, 10): cyan, (6, 10): teal,
        (1, 11): deep_orange, (2, 11): orange, (3, 11): orange, (4, 11): amber,
        (5, 11): amber, (6, 11): deep_orange,
        (1, 12): orange, (2, 12): orange, (3, 12): deep_orange,
        (4, 12): bright_gold, (5, 12): bright_gold,
    }
    palette = {}
    for (x, y), c in left.items():
        palette[(x, y)] = c
        palette[(15 - x, y)] = c

    img = Image.open(path).convert("RGBA")
    px = img.load()
    for (x, y), (r, g, b) in palette.items():
        if px[x, y][3]:
            px[x, y] = (r, g, b, px[x, y][3])

    # Crisp white-gold wing-tip highlights on the outer ankle edges. Alpha is
    # untouched, so the Zephyr silhouette is byte-identical.
    white_gold = (255, 249, 220)
    warm_gold = (255, 232, 138)
    tips = {
        (3, 6): white_gold, (2, 9): white_gold, (1, 10): white_gold,
        (1, 11): warm_gold,
    }
    for (x, y), c in tips.items():
        for sx in (x, 15 - x):
            if px[sx, y][3]:
                px[sx, y] = (*c, px[sx, y][3])
    img.save(path)


# ---------------------------------------------------------------------------
# Worn boot armor: 64x32 humanoid equipment textures (MC 26.2 layout)
# ---------------------------------------------------------------------------

# Vanilla ``textures/entity/equipment/humanoid/*.png`` boot UVs (64x32):
#   * leg side faces: x 0..15, y 26..31
#       outer x 0..3 | front x 4..7 | inner x 8..11 | back x 12..15
#   * leg sole/bottom face: x 8..11, y 16..19
# Every other texel must stay fully transparent or the boots grow stray plates.
BOOT_SIDE = (range(0, 16), range(26, 32))
BOOT_SOLE = (range(8, 12), range(16, 20))
BOOT_TEXEL_COUNT = len(BOOT_SIDE[0]) * len(BOOT_SIDE[1]) + len(BOOT_SOLE[0]) * len(BOOT_SOLE[1])

ZEPHYR_PALETTE = {
    "upper": (46, 214, 255),      # #2ed6ff sky cyan
    "frost": (140, 244, 255),     # #8cf4ff frost highlight
    "white": (255, 255, 255),
    "silver": (219, 236, 255),
    "slate": (26, 53, 80),        # #1a3550 storm slate sole
}

TERRASPARK_PALETTE = {
    "emerald": (20, 200, 108),    # #14c86c
    "jade": (46, 240, 156),       # #2ef09c
    "icy": (124, 245, 255),       # #7cf5ff toe accent
    "gold": (255, 216, 69),       # #ffd845
    "gold_light": (255, 242, 156),  # #fff29c
    "orange": (255, 84, 0),       # #ff5400 lava
    "amber": (255, 153, 0),       # #ff9900
    "lava": (255, 225, 74),       # #ffe14a
}


def _boot_face(x: int) -> str:
    if x < 4:
        return "outer"
    if x < 8:
        return "front"
    if x < 12:
        return "inner"
    return "back"


def _zephyr_boot_pixel(x: int, y: int):
    p = ZEPHYR_PALETTE
    face = _boot_face(x)
    row = y - 26
    if face == "outer":
        # Crisp white-silver ankle wing sweeping up the outside of the boot.
        wing = [
            (p["white"], p["silver"], p["silver"], p["frost"]),
            (p["silver"], p["white"], p["frost"], p["upper"]),
            (p["white"], p["frost"], p["upper"], p["upper"]),
            (p["silver"], p["upper"], p["upper"], p["upper"]),
            (p["upper"], p["upper"], p["upper"], p["upper"]),
            (p["slate"], p["upper"], p["upper"], p["slate"]),
        ]
        return wing[row][x]
    if face == "front":
        # Frost-white toe cap over sky cyan.
        toe = [p["frost"], p["white"], p["white"], p["frost"]]
        if row < 2:
            return toe[x - 4]
        return p["frost"] if row == 2 else p["upper"]
    if face == "back":
        if row in (0, 1):
            return p["frost"]
        if row >= 4:
            return p["slate"]
        return p["upper"]
    # inner face
    if row == 0:
        return p["frost"]
    if row >= 4:
        return p["slate"]
    return p["upper"]


def _terraspark_boot_pixel(x: int, y: int):
    p = TERRASPARK_PALETTE
    face = _boot_face(x)
    row = y - 26
    if face == "outer":
        # Iconic golden-yellow Terraspark wings on the outer ankle.
        wing = [
            (p["gold_light"], p["gold"], p["gold"], p["gold_light"]),
            (p["gold"], p["gold_light"], p["gold"], p["jade"]),
            (p["gold_light"], p["gold"], p["jade"], p["emerald"]),
            (p["gold"], p["jade"], p["emerald"], p["emerald"]),
            (p["amber"], p["amber"], p["orange"], p["amber"]),
            (p["orange"], p["lava"], p["orange"], p["orange"]),
        ]
        return wing[row][x]
    if face == "front":
        # Icy-cyan toe accent above the lava sole.
        if row <= 1:
            return p["jade"] if (x + row) % 2 else p["icy"]
        if row == 2:
            return p["icy"] if x in (4, 5) else p["jade"]
        if row == 3:
            return p["icy"] if x in (6, 7) else p["jade"]
        return p["orange"] if row == 4 else p["lava"]
    if face == "back":
        if row <= 1:
            return p["jade"]
        if row == 2:
            return p["emerald"]
        if row == 3:
            return p["jade"]
        return p["amber"] if row == 4 else p["orange"]
    # inner face: luminous emerald with a molten lower band.
    inner = [p["jade"], p["emerald"], p["emerald"], p["jade"],
             p["amber"], p["orange"]]
    return inner[row]


def _sole_pixel(x: int, y: int, palette_name: str):
    p = ZEPHYR_PALETTE if palette_name == "zephyr" else TERRASPARK_PALETTE
    ix, iy = x - 8, y - 16
    if palette_name == "zephyr":
        # Dark storm-slate sole with one frost edge for readability.
        if ix == 0 and iy in (0, 3):
            return p["frost"]
        if iy == 3:
            return p["upper"]
        return p["slate"]
    # Fiery Terraspark sole: lava cracks radiating through orange/gold.
    cracks = {(0, 0), (3, 0), (1, 1), (2, 1), (0, 2), (3, 2), (1, 3), (2, 3)}
    if (ix, iy) in cracks:
        return p["lava"]
    if (ix + iy) % 2 == 0:
        return p["amber"]
    return p["orange"]


def build_armor_texture(name: str, palette_name: str) -> Path:
    """Write a deterministic 64x32 humanoid boot-armor texture.

    Only the vanilla boot UV islands are painted; every other texel is left
    exactly ``(0, 0, 0, 0)`` so no stray armor plates render on the legs.
    """
    ARMOR_HUMANOID.mkdir(parents=True, exist_ok=True)
    img = Image.new("RGBA", (64, 32), (0, 0, 0, 0))
    px = img.load()
    for y in BOOT_SIDE[1]:
        for x in BOOT_SIDE[0]:
            if palette_name == "zephyr":
                color = _zephyr_boot_pixel(x, y)
            else:
                color = _terraspark_boot_pixel(x, y)
            px[x, y] = (*color, 255)
    for y in BOOT_SOLE[1]:
        for x in BOOT_SOLE[0]:
            px[x, y] = (*_sole_pixel(x, y, palette_name), 255)
    path = ARMOR_HUMANOID / (name + ".png")
    img.save(path)
    # Deterministic guard: exactly the boot islands, nothing else.
    opaque = [(x, y) for y in range(32) for x in range(64) if px[x, y][3] > 0]
    assert len(opaque) == BOOT_TEXEL_COUNT, (name, len(opaque))
    outside = [coord for coord in opaque
               if not ((coord[0] < 16 and 26 <= coord[1] <= 31)
                       or (8 <= coord[0] <= 11 and 16 <= coord[1] <= 19))]
    assert not outside, (name, outside[:4])
    return path


def write_equipment(name: str):
    """MC 26.2 equipment asset pointing the humanoid layer at our boot texture."""
    EQUIPMENT.mkdir(parents=True, exist_ok=True)
    data = {"layers": {"humanoid": [{"texture": "relicbound:" + name}]}}
    (EQUIPMENT / (name + ".json")).write_text(json.dumps(data, indent=2) + "\n")


TERRASPARK_ICON_PALETTE = (
    (20, 120, 80),
    TERRASPARK_PALETTE["emerald"],
    TERRASPARK_PALETTE["jade"],
    TERRASPARK_PALETTE["icy"],
    TERRASPARK_PALETTE["gold"],
    TERRASPARK_PALETTE["gold_light"],
    TERRASPARK_PALETTE["amber"],
    TERRASPARK_PALETTE["orange"],
    TERRASPARK_PALETTE["lava"],
)


def terraspark_icon_polish(path: Path):
    """Snap the 16x16 inventory icon onto the vivid Terraspark armor palette.

    Alpha is preserved byte-for-byte, so the silhouette never changes; only the
    hue ramp is nudged toward the emerald / lava-orange / gold set worn on feet.
    """
    img = Image.open(path).convert("RGBA")
    px = img.load()
    for y in range(img.height):
        for x in range(img.width):
            r, g, b, a = px[x, y]
            if a == 0:
                continue
            best = min(
                TERRASPARK_ICON_PALETTE,
                key=lambda c: (c[0] - r) ** 2 + (c[1] - g) ** 2 + (c[2] - b) ** 2,
            )
            px[x, y] = (*best, a)
    img.save(path)


def build_armor_textures():
    """Generate both worn-boot textures, equipment assets, and reskin icon."""
    build_armor_texture("zephyr_boots", "zephyr")
    build_armor_texture("terraspark_boots", "terraspark")
    write_equipment("zephyr_boots")
    write_equipment("terraspark_boots")
    icon = TEXTURES / "reskin_terraspark.png"
    if icon.exists():
        terraspark_icon_polish(icon)


def spirit_recolor(path: Path):
    """Quincy spirit-cyan / ice-blue tint for Ginrei Kojaku (keeps white bright)."""
    def transform(h, s, v):
        if s < 0.12:
            return 195.0, 0.13, 1.0      # whites become crisp ice-white
        return 195.0, min(1.0, s * 0.85 + 0.18), min(1.0, v * 1.04 + 0.02)

    _recolor(path, transform)


def yamato_recolor(path: Path):
    """Vergil's Yamato: polished silver blade, near-black navy wrap, gold tsuba.

    Animated energy sheets (taller than one 128 px frame) keep their blade glow
    and only get a colder, brighter polish; frame counts/mcmeta are untouched.
    """
    animated = Image.open(path).height > 128

    def fn(x, y, r, g, b, h, s, v):
        if animated:
            if s < 0.18:
                return 210.0, 0.10, min(1.0, v * 1.08 + 0.03)
            return 200.0, min(1.0, s * 1.05 + 0.08), min(1.0, v * 1.15 + 0.04)
        is_gold = 30.0 <= h <= 62.0 and s > 0.35
        if is_gold:
            return 45.0, 0.78, min(1.0, 0.62 + v * 0.35)
        in_grip = y >= 96 and 58 <= x <= 72
        if in_grip:
            # Deep black/navy tsuka-ito wrap.
            return 226.0, 0.62, 0.055 + v * 0.20
        # Blade and fittings: polished silver-white steel.
        return 214.0, s * 0.22, min(1.0, 0.42 + v * 0.72)

    _recolor_xy(path, fn)


def gae_bolg_recolor(path: Path):
    """Cu Chulainn's Gae Bolg: blood-crimson haft, charcoal collars, silver trim.

    The spear head keeps its jagged crimson barbs and silver fittings. The long
    shaft strip of the atlas (the only 3-px-wide column mapped by the haft
    element) is repainted from near-black to a woven deep blood-crimson ramp,
    while the iron collar rows above/below it stay charcoal/silver.
    """
    def fn(x, y, r, g, b, h, s, v):
        # Gold fittings become dark iron with bright silver edges.
        if 28.0 <= h <= 70.0 and s > 0.28:
            if v > 0.62:
                return 210.0, 0.035, min(1.0, 0.72 + (v - 0.62) * 0.65)
            if v > 0.38:
                return 215.0, 0.06, 0.30 + v * 0.35
            return 225.0, 0.10, 0.10 + v * 0.30
        # Crimson/red -> deep vivid blood red, removing orange highlights.
        if (h < 32.0 or h > 328.0) and s > 0.25:
            return 350.0, min(1.0, max(0.82, s)), min(1.0, v * 1.02 + 0.01)
        # Dark blue-grey shaft / collars -> charcoal iron.
        if v < 0.42:
            return 225.0, 0.12, v * 0.72
        return 225.0, 0.10, 0.42 + (v - 0.42) * 0.55

    _recolor_xy(path, fn)

    # Repaint the haft strip (atlas column x 62..64, rows 60..105) as woven
    # deep blood-crimson (#a81428 -> #c81e34), keeping the source's banding.
    img = Image.open(path).convert("RGBA")
    px = img.load()
    shadow, base, lit = (138, 15, 33), (168, 20, 40), (200, 30, 52)
    for y in range(60, 106):
        for x in range(62, 65):
            r, g, b, a = px[x, y]
            if a == 0:
                continue
            t = max(0.0, min(1.0, (r + g + b) / 270.0))
            if t < 0.5:
                c = _mix(shadow, base, t * 2.0)
            else:
                c = _mix(base, lit, (t - 0.5) * 2.0)
            px[x, y] = (*c, a)
    img.save(path)


def crescent_rose_recolor(path: Path):
    """Ruby's Crescent Rose: vivid rose-red frame, matte black chassis, silver edge."""
    def fn(x, y, r, g, b, h, s, v):
        # Crimson / magenta body.
        if (h < 24.0 or h > 318.0) and s > 0.25:
            return 348.0, min(1.0, max(0.88, s * 1.02)), min(1.0, v * 1.03)
        # Blue-grey steel -> bright silver cutting edge.
        if 185.0 <= h <= 255.0 and v > 0.22:
            return 210.0, min(0.20, s * 0.45), min(1.0, 0.52 + v * 0.60)
        # Dark purple/charcoal shaft -> matte black chassis.
        return 240.0, 0.06, v * 0.55 + 0.035

    _recolor_xy(path, fn)


def radiance_recolor(path: Path):
    """Absolute Radiance: luminous ivory blade, blazing pale-gold sun core.

    The slender ``excalibur`` blade is neutral blue-grey steel in the source; it
    becomes pure luminous ivory (``#fffdf4`` / ``#fff6d6``). The gold crossguard
    and hilt fittings keep their hue but are pushed to blazing pale gold /
    warm amber (``#ffd859`` / ``#ffaa22``). The leather grip and dark recesses
    become warm amber-bronze: no muddy brown or dark grey steel survives.
    """
    def fn(x, y, r, g, b, h, s, v):
        lum = _luma(r, g, b)
        is_gold = 28.0 <= h <= 68.0 and s > 0.22
        if is_gold:
            if v >= 0.72:
                return 46.0, 0.30, 1.0       # pale-gold highlight
            return 44.0, min(1.0, 0.62 + s * 0.55), min(1.0, 0.78 + v * 0.30)
        if s < 0.22 or 175.0 <= h <= 255.0:
            # Blade steel -> warm ivory white, brighter along the edge.
            return 50.0, 0.03 + s * 0.12, min(1.0, 0.90 + lum * 0.12)
        if v < 0.32:
            return 38.0, 0.80, 0.80          # dark leather -> warm amber
        return 39.0, min(1.0, 0.72 + s * 0.25), min(1.0, 0.72 + v * 0.42)

    _recolor_xy(path, fn)


def deep_silk_recolor(path: Path):
    """Deep Dark sculk: obsidian body, glowing amethyst core, cyan edge veins."""
    def fn(x, y, r, g, b, h, s, v):
        # Amethyst / violet crystal -> vivid glowing purple.
        if 245.0 <= h <= 305.0 and s > 0.15:
            return 275.0, min(1.0, 0.68 + s * 0.32), min(1.0, 0.68 + v * 0.32)
        # Emerald vines -> sculk teal (dark, still faintly luminous).
        if 85.0 <= h <= 175.0 and s > 0.20:
            return 172.0, min(1.0, 0.55 + s * 0.40), min(1.0, 0.34 + v * 0.60)
        # Pale bone handle / bright neutral -> dark teal-charcoal.
        if s < 0.20 and v > 0.35:
            return 188.0, 0.28, 0.10 + v * 0.20
        # Grey steel -> dark teal-tinted obsidian.
        return 186.0, 0.34, 0.035 + v * 0.38

    _recolor_xy(path, fn)

    # Lift the sculk veins to a crisp #14d6c8 and add a thin glowing rim on the
    # silhouette so the obsidian body reads against dark backgrounds. The
    # violet amethyst core keeps its saturation and stays dominant.
    img = Image.open(path).convert("RGBA")
    px = img.load()
    vein = (20, 214, 200)
    src = img.copy()
    sp = src.load()
    for y in range(img.height):
        for x in range(img.width):
            r, g, b, a = px[x, y]
            if a == 0:
                continue
            h, s, v = colorsys.rgb_to_hsv(r / 255.0, g / 255.0, b / 255.0)
            deg = h * 360.0
            if 150.0 <= deg <= 205.0 and s > 0.35 and v > 0.40:
                px[x, y] = (*_mix((r, g, b), vein, 0.55), a)
                continue
            if v < 0.16 and 245.0 <= deg <= 305.0:
                continue  # never dull the amethyst core
            if v < 0.16:
                edge = any(
                    0 <= x + dx < img.width and 0 <= y + dy < img.height
                    and sp[x + dx, y + dy][3] == 0
                    for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1))
                )
                if edge:
                    px[x, y] = (*_mix((r, g, b), vein, 0.30), a)
    img.save(path)


RECOLORS = {
    "sulfuras": sulfuras_recolor,
    "terraspark": terraspark_recolor,
    "spirit": spirit_recolor,
    "yamato": yamato_recolor,
    "gae_bolg": gae_bolg_recolor,
    "crescent_rose": crescent_rose_recolor,
    "radiance": radiance_recolor,
    "deep_silk": deep_silk_recolor,
    "gorehowl": gorehowl_recolor,
}


# ---------------------------------------------------------------------------
# Import helpers
# ---------------------------------------------------------------------------

def copy_texture(src_rel: str, dest_name: str, recolor):
    """Copy a model-referenced texture, optionally recolor/rename it."""
    source_root = SOURCE / "assets/minecraft"
    src_png = source_root / "textures" / (src_rel + ".png")
    if not src_png.exists():
        raise FileNotFoundError(src_png)
    dest_png = TEXTURES / (dest_name + ".png")
    shutil.copyfile(src_png, dest_png)
    mcmeta = src_png.with_suffix(".png.mcmeta")
    if mcmeta.exists():
        shutil.copyfile(mcmeta, TEXTURES / (dest_name + ".png.mcmeta"))
    if recolor:
        if isinstance(recolor, tuple):
            ranges, target = recolor
            hue_shift(dest_png, ranges, target)
        else:
            apply_recolor = RECOLORS[recolor] if isinstance(recolor, str) else recolor
            apply_recolor(dest_png)
    return dest_name


def _texture_suffix(source_value: str, base: str) -> str:
    """``item/yamato3`` relative to ``yamato`` -> ``_3``."""
    name = source_value.split("/")[-1]
    if name == base:
        return ""
    if name.startswith(base):
        return "_" + name[len(base):]
    return "_" + name


def import_model(src_model: str, dest_model: str, recolor=None, variants=()):
    source_root = SOURCE / "assets/minecraft"
    model_src = source_root / "models/item" / (src_model + ".json")
    data = json.loads(model_src.read_text())

    # Build a stable source->destination texture mapping for the base model and
    # every pulling variant (bows share one texture across all three states).
    models = [data]
    for variant in variants:
        models.append(json.loads(
            (source_root / "models/item" / f"{src_model}_pulling_{variant}.json").read_text()))

    texture_map = {}
    base = src_model.split("/")[-1]
    for model in models:
        for value in model.get("textures", {}).values():
            if value in texture_map or not value.startswith("item/"):
                continue
            texture_map[value] = copy_texture(
                value, dest_model + _texture_suffix(value, base), recolor)

    def remap(model_json):
        model_json["textures"] = {
            key: "relicbound:item/" + texture_map[value]
            for key, value in model_json.get("textures", {}).items()
        }
        model_json.pop("credit", None)
        model_json.pop("overrides", None)
        return model_json

    remap(data)
    (MODELS / (dest_model + ".json")).write_text(json.dumps(data, indent="\t") + "\n")

    for i, variant in enumerate(variants):
        vdata = remap(models[i + 1])
        (MODELS / f"{dest_model}_pulling_{variant}.json").write_text(
            json.dumps(vdata, indent="\t") + "\n")

    return dest_model


def clone_model(src_model: str, dest_model: str, recolor):
    """Clone a local relicbound model, swapping in a recolored reskin texture."""
    data = json.loads((MODELS / (src_model + ".json")).read_text())
    src_png = TEXTURES / (src_model + ".png")
    dest_png = TEXTURES / (dest_model + ".png")
    shutil.copyfile(src_png, dest_png)
    mcmeta = src_png.with_suffix(".png.mcmeta")
    if mcmeta.exists():
        shutil.copyfile(mcmeta, TEXTURES / (dest_model + ".png.mcmeta"))
    apply_recolor = RECOLORS[recolor] if isinstance(recolor, str) else recolor
    apply_recolor(dest_png)
    data["textures"] = {
        key: "relicbound:item/" + dest_model for key in data.get("textures", {})
    }
    (MODELS / (dest_model + ".json")).write_text(json.dumps(data, indent="\t") + "\n")


# ---------------------------------------------------------------------------
# Model refinements: emblem planes and extra 3D geometry
# ---------------------------------------------------------------------------

def _load_model(dest_model: str) -> dict:
    return json.loads((MODELS / (dest_model + ".json")).read_text())


def _save_model(dest_model: str, data: dict):
    (MODELS / (dest_model + ".json")).write_text(json.dumps(data, indent="\t") + "\n")


def _uv_px(x, y, w=1, h=1, size=128):
    """Pixel rect -> 0-16 model UV rect."""
    k = 16.0 / size
    return [round(x * k, 4), round(y * k, 4), round((x + w) * k, 4), round((y + h) * k, 4)]


def _box(frm, to, uv, texture="#0", shade=None, name=None):
    element = {
        "from": [min(a, b) for a, b in zip(frm, to)],
        "to": [max(a, b) for a, b in zip(frm, to)],
        "faces": {
            face: {"uv": list(uv), "texture": texture}
            for face in ("north", "east", "south", "west", "up", "down")
        },
    }
    if shade is not None:
        for face in element["faces"].values():
            face["shade"] = shade
    if name:
        element["name"] = name
    return element


def _find_texel(img: Image.Image, predicate):
    """First opaque pixel matching ``predicate``, as a 1x1 UV rect."""
    for y in range(img.height):
        for x in range(img.width):
            r, g, b, a = img.getpixel((x, y))
            if a == 255 and predicate(r, g, b):
                return _uv_px(x, y, 1, 1, img.width)
    return _uv_px(img.width // 2, img.height // 2, 1, 1, img.width)


# --- Ginrei Kojaku: true 3D cuboid reishi bow ------------------------------

GINREI_NAME = "reskin_ginrei_kojaku"
GINREI_R_OUTER = 13.5
# The bow construct stays almost completely flat while drawing (<= 0.08 px of
# inward flex); only the Heilig Pfeil arrow nocks back inside the web.
GINREI_PULL_DEPTHS = {"": 0.0, "_pulling_0": 0.0,
                      "_pulling_1": 0.04, "_pulling_2": 0.08}
GINREI_ARROW_PULL = {"": 0.0, "_pulling_0": 0.4,
                     "_pulling_1": 0.9, "_pulling_2": 1.4}

# 64x64 fully opaque energy atlas: four 32x32 quadrants, each a 2x2 block of
# crisp 16x16 tiles.  The UV rects below sample the flat interior of a tile.
GINREI_CORE_UV = [1.0, 1.0, 7.0, 7.0]      # #ffffff / #c8fdff white-hot core
GINREI_ICE_UV = [9.0, 1.0, 15.0, 7.0]      # #66f8ff ice-cyan beam
GINREI_GLOW_UV = [1.0, 9.0, 7.0, 15.0]     # #00dcff electric-cyan glow
GINREI_BEVEL_UV = [9.0, 9.0, 15.0, 15.0]   # #00a8ff bevel accent


def ginrei_kojaku_texture(path: Path):
    """Build a 64x64, 100% opaque glowing-energy atlas (no alpha, no dark rim).

    Four bright quadrants keep the palette vivid under mipmapping: white-hot
    core, ice-cyan beam, electric-cyan glow and a saturated bevel accent.  The
    centre of every 16x16 tile carries a crisp diamond highlight, so the 3D
    cuboids read as faceted reishi energy rather than flat colour.
    """
    size = 64
    img = Image.new("RGBA", (size, size), (255, 255, 255, 255))
    draw = ImageDraw.Draw(img)
    quads = (
        ((0, 0), (255, 255, 255), (200, 253, 255)),   # white-hot + ice border
        ((32, 0), (102, 248, 255), (255, 255, 255)),  # #66f8ff beam
        ((0, 32), (0, 220, 255), (102, 248, 255)),    # #00dcff glow
        ((32, 32), (0, 168, 255), (0, 220, 255)),     # #00a8ff bevel
    )
    for (ox, oy), base, edge in quads:
        for ty in range(2):
            for tx in range(2):
                x0, y0 = ox + tx * 16, oy + ty * 16
                tile = base if (tx + ty) % 2 == 0 else edge
                inner = edge if tile == base else base
                draw.rectangle([x0, y0, x0 + 15, y0 + 15], fill=(*tile, 255))
                draw.rectangle([x0, y0, x0 + 15, y0 + 1], fill=(*edge, 255))
                draw.rectangle([x0, y0, x0 + 1, y0 + 15], fill=(*edge, 255))
                draw.polygon([(x0 + 8, y0 + 3), (x0 + 13, y0 + 8),
                              (x0 + 8, y0 + 13), (x0 + 3, y0 + 8)],
                             fill=(*inner, 255))

    px = img.load()
    for y in range(size):
        for x in range(size):
            r, g, b, a = px[x, y]
            assert a == 255, f"non-opaque texel at {x},{y}"
            assert max(r, g, b) >= 168, f"dark texel at {x},{y}: {(r, g, b)}"
    img.save(path)


def _ginrei_z(r_outer: float, pull: float) -> float:
    """Elastic bowstring funnel: 0 at the anchored tips, ``pull`` at the hub."""
    t = max(0.0, min(1.0, r_outer / GINREI_R_OUTER))
    return 8.0 + pull * (1.0 - t) ** 1.35


def _ginrei_cuboid(frm, to, uv, name, rotation=None):
    box = _box(frm, to, uv, shade=False, name=name)
    box["shade"] = False
    box["light_emission"] = 15
    if rotation is not None:
        origin, angle = rotation
        box["rotation"] = {"origin": list(origin), "angle": angle, "axis": "z"}
    return box


def _ginrei_pair(cx, cy, zmid, half_w, half_h, name, rotation=None, z_half=0.32):
    """Electric-cyan glow prism with a white-hot core slab proud of the front."""
    glow = _ginrei_cuboid(
        [cx - half_w - 0.18, cy - half_h - 0.18, zmid - z_half],
        [cx + half_w + 0.18, cy + half_h + 0.18, zmid + z_half],
        GINREI_GLOW_UV, name + "_glow", rotation)
    core = _ginrei_cuboid(
        [cx - half_w, cy - half_h, zmid - z_half - 0.16],
        [cx + half_w, cy + half_h, zmid + z_half - 0.08],
        GINREI_CORE_UV, name + "_core", rotation)
    return [glow, core]


def _ginrei_hub(pull: float):
    """White-hot 3D cross hub at (8, 8), the anchor of the whole web."""
    z = _ginrei_z(0.0, pull)
    out = _ginrei_pair(8, 8, z, 2.15, 0.44, "hub_horizontal")
    out += _ginrei_pair(8, 8, z, 0.44, 2.15, "hub_vertical")
    out += _ginrei_pair(8, 8, z, 0.92, 0.92, "hub_center")
    for k in range(4):
        a = math.radians(45 + k * 90)
        out += _ginrei_pair(8 + 1.45 * math.cos(a), 8 + 1.45 * math.sin(a),
                            z, 0.38, 0.38, f"hub_stud_{k}")
    return out


def _ginrei_inner_ring(pull: float):
    """Hollow octagonal 3D ring, radius ~3.2 px, made of 8 glowing bars."""
    out = []
    radius = 3.2
    length = 2.35
    r_outer = math.hypot(radius + 0.46, length * 0.5)
    z = _ginrei_z(r_outer, pull)
    for k in range(8):
        a = math.radians(k * 45.0)
        cx = 8 + radius * math.cos(a)
        cy = 8 + radius * math.sin(a)
        rot = ((cx, cy, z), k * 45.0 + 90.0)
        out += _ginrei_pair(cx, cy, z, length * 0.5, 0.27,
                            f"inner_ring_{k}", rotation=rot)
    return out


CARDINAL_SEGMENTS = (
    (3.4, 6.2, 0.72, "spoke_inner"),
    (6.2, 8.8, 0.60, "spoke_inner"),
    (8.8, 11.4, 0.48, "spoke_mid"),
    (11.4, 12.8, 0.34, "lance_tip"),
    (12.8, 13.5, 0.17, "lance_tip"),
)
DIAGONAL_SEGMENTS = (
    (3.6, 5.4, 0.64, "spoke_inner"),
    (5.4, 7.1, 0.53, "spoke_inner"),
    (7.1, 8.7, 0.42, "spoke_mid"),
    (8.7, 9.7, 0.30, "lance_tip"),
    (9.7, 10.0, 0.15, "lance_tip"),
)


def _ginrei_cardinal(pull: float):
    """Four long cardinal lances: +Y, +X, -Y, -X (each four stepped beams)."""
    out = []
    for k in range(4):
        along_y = (k % 2 == 0)
        sign = 1 if k in (0, 1) else -1
        for r0, r1, half, group in CARDINAL_SEGMENTS:
            mid = sign * (r0 + r1) * 0.5
            span = (r1 - r0) * 0.5 + 0.06
            cx = 8 if along_y else 8 + mid
            cy = 8 + mid if along_y else 8
            hx, hy = (half, span) if along_y else (span, half)
            z = _ginrei_z(r1, pull)
            out += _ginrei_pair(cx, cy, z, hx, hy,
                                f"cardinal_{k}_{group}")
    return out


def _ginrei_diagonals(pull: float):
    """Four shorter 45-degree lances built from stepped voxel beams."""
    out = []
    for k in range(4):
        a = math.radians(45 + k * 90)
        ca, sa = math.cos(a), math.sin(a)
        for r0, r1, half, group in DIAGONAL_SEGMENTS:
            mid = (r0 + r1) * 0.5
            z = _ginrei_z(r1, pull)
            out += _ginrei_pair(8 + ca * mid, 8 + sa * mid, z,
                                half, half, f"diagonal_{k}_{group}")
    return out


WEB_SAMPLES = (0.0, 0.2, 0.4, 0.6, 0.8, 1.0)


def _ginrei_web(pull: float):
    """Eight concave spiderweb arcs, dipping to r~6.5 between the spokes."""
    out = []
    r_card, r_diag, r_dip = 8.5, 7.2, 6.5
    a_mid = math.radians(22.5)
    ctrl_r = (r_dip - 0.25 * (r_card + r_diag) * math.cos(a_mid)) / 0.5
    shrink = 1.0
    for k in range(8):
        a0 = math.radians(k * 45.0)
        a1 = math.radians(k * 45.0 + 45.0)
        r_start, r_end = (r_card, r_diag) if k % 2 == 0 else (r_diag, r_card)
        p0 = (r_start * math.cos(a0), r_start * math.sin(a0))
        p2 = (r_end * math.cos(a1), r_end * math.sin(a1))
        ctrl = (ctrl_r * math.cos(a_mid + a0), ctrl_r * math.sin(a_mid + a0))
        for i in range(len(WEB_SAMPLES) - 1):
            t0, t1 = WEB_SAMPLES[i], WEB_SAMPLES[i + 1]
            p = _ginrei_bezier_xy(p0, ctrl, p2, t0)
            q = _ginrei_bezier_xy(p0, ctrl, p2, t1)
            p = (p[0] * shrink, p[1] * shrink)
            q = (q[0] * shrink, q[1] * shrink)
            mx, my = (p[0] + q[0]) * 0.5 + 8, (p[1] + q[1]) * 0.5 + 8
            length = math.hypot(q[0] - p[0], q[1] - p[1])
            angle = math.degrees(math.atan2(q[1] - p[1], q[0] - p[0]))
            r_outer = max(math.hypot(*p), math.hypot(*q))
            z = _ginrei_z(r_outer, pull)
            out += _ginrei_pair(mx, my, z, length * 0.5 + 0.12, 0.30,
                                f"web_{k}_{i}", rotation=((mx, my, z), angle))
    return out


def _ginrei_bezier_xy(p0, c, p2, t):
    u = 1.0 - t
    return (u * u * p0[0] + 2 * u * t * c[0] + t * t * p2[0],
            u * u * p0[1] + 2 * u * t * c[1] + t * t * p2[1])


def _heilig_pfeil(arrow_pull: float, full_draw: bool):
    """3D Heilig Pfeil: white-hot core shaft, cyan prisms, stepped arrowhead."""
    z_start = 8.0 + arrow_pull    # decoupled nock pullback inside the flat web
    z_tip = -7.5                  # projects straight out the front (-Z)
    z_neck = z_tip + 2.6
    boxes = [
        _ginrei_cuboid([7.82, 7.82, z_neck], [8.18, 8.18, z_start],
                       GINREI_CORE_UV, "heilig_pfeil_shaft"),
    ]
    for name, frm, to in (
        ("west", [7.54, 7.82, z_neck + 0.5], [7.80, 8.18, z_start]),
        ("east", [8.20, 7.82, z_neck + 0.5], [8.46, 8.18, z_start]),
        ("down", [7.82, 7.54, z_neck + 0.5], [8.18, 7.80, z_start]),
        ("up", [7.82, 8.20, z_neck + 0.5], [8.18, 8.46, z_start]),
    ):
        boxes.append(_ginrei_cuboid(frm, to, GINREI_GLOW_UV,
                                    "heilig_pfeil_prism_" + name))
    # Tapered 3D arrowhead, built from shrinking cuboid steps.
    for i, half in enumerate((0.62, 0.46, 0.30, 0.15)):
        t0 = z_tip + (z_neck - z_tip) * i / 4.0
        t1 = z_tip + (z_neck - z_tip) * (i + 1) / 4.0
        boxes.append(_ginrei_cuboid([8.0 - half, 8.0 - half, t0],
                                   [8.0 + half, 8.0 + half, t1],
                                   GINREI_CORE_UV if i % 2 == 0 else GINREI_ICE_UV,
                                   f"heilig_pfeil_head_{i}"))
    if full_draw:
        for name, frm, to in (
            ("up", [7.92, 8.18, z_start - 1.25], [8.08, 8.78, z_start - 0.15]),
            ("down", [7.92, 7.22, z_start - 1.25], [8.08, 7.82, z_start - 0.15]),
            ("east", [8.18, 7.92, z_start - 1.25], [8.78, 8.08, z_start - 0.15]),
            ("west", [7.22, 7.92, z_start - 1.25], [7.82, 8.08, z_start - 0.15]),
        ):
            boxes.append(_ginrei_cuboid(frm, to, GINREI_GLOW_UV,
                                        "heilig_pfeil_fletching_" + name))
    return boxes


GINREI_DISPLAY = {
    "thirdperson_righthand": {
        "rotation": [0, 0, 0],
        "translation": [0, 0, 0],
        "scale": [1.15, 1.15, 1.15],
    },
    "thirdperson_lefthand": {
        "rotation": [0, 0, 0],
        "translation": [0, 0, 0],
        "scale": [1.15, 1.15, 1.15],
    },
    "firstperson_righthand": {
        "rotation": [0, 0, 0],
        "translation": [0, -1.5, -3.0],
        "scale": [0.85, 0.85, 0.85],
    },
    "firstperson_lefthand": {
        "rotation": [0, 0, 0],
        "translation": [0, -1.5, -3.0],
        "scale": [0.85, 0.85, 0.85],
    },
    "gui": {
        "rotation": [0, 0, 0],
        "translation": [0, 0, 0],
        "scale": [0.95, 0.95, 0.95],
    },
    "ground": {
        "rotation": [0, 0, 0],
        "translation": [0, 0, 0],
        "scale": [0.80, 0.80, 0.80],
    },
    "fixed": {
        "rotation": [0, 0, 0],
        "translation": [0, 0, 0],
        "scale": [0.95, 0.95, 0.95],
    },
}


def build_ginrei_kojaku():
    """Regenerate the whole 3D Ginrei Kojaku set from scratch (idempotent)."""
    # Earlier revisions shipped separate pulling atlases; this build uses one.
    for stale in TEXTURES.glob(GINREI_NAME + "_*.png"):
        stale.unlink()
    ginrei_kojaku_texture(TEXTURES / (GINREI_NAME + ".png"))

    for suffix, pull in GINREI_PULL_DEPTHS.items():
        elements = (_ginrei_hub(pull) + _ginrei_inner_ring(pull)
                    + _ginrei_cardinal(pull) + _ginrei_diagonals(pull)
                    + _ginrei_web(pull))
        if suffix:
            elements += _heilig_pfeil(GINREI_ARROW_PULL.get(suffix, 0.0),
                                      full_draw=(suffix == "_pulling_2"))
        data = {
            "textures": {
                "0": "relicbound:item/" + GINREI_NAME,
                "particle": "relicbound:item/" + GINREI_NAME,
            },
            "elements": elements,
            "display": GINREI_DISPLAY,
        }
        _save_model(GINREI_NAME + suffix, data)


# --- Radiance: five golden sun-crown rays behind the crossguard ------------

def add_radiance_sun_rays(dest_model: str):
    png = TEXTURES / (dest_model + ".png")
    img = Image.open(png).convert("RGBA")
    gold = _find_texel(img, lambda r, g, b: r >= 205 and 140 <= g <= 225 and b <= 120)
    bright = _find_texel(img, lambda r, g, b: r >= 235 and g >= 195 and b <= 150)

    data = _load_model(dest_model)
    origin = [8.0, 0.05, 7.72]
    for angle in (-74, -38, 0, 38, 74):
        shaft = _box([7.90, 0.02, 7.64], [8.10, 1.52, 7.80], gold, shade=False,
                     name="sun_crown_ray")
        shaft["rotation"] = {"angle": angle, "axis": "z", "origin": origin}
        tip = _box([7.935, 1.52, 7.66], [8.065, 2.28, 7.78], bright, shade=False,
                   name="sun_crown_tip")
        tip["rotation"] = {"angle": angle, "axis": "z", "origin": origin}
        data["elements"].extend([shaft, tip])
    _save_model(dest_model, data)


# --- Sulfuras: five tapered molten spikes ---------------------------------

def add_sulfuras_spikes(dest_model: str):
    png = TEXTURES / (dest_model + ".png")
    img = Image.open(png).convert("RGBA")
    hot = _find_texel(img, lambda r, g, b: r >= 245 and g >= 200 and b >= 110)
    orange = _find_texel(img, lambda r, g, b: r >= 225 and 90 <= g <= 185 and b <= 95)
    red = _find_texel(img, lambda r, g, b: r >= 170 and g <= 95 and b <= 80)

    data = _load_model(dest_model)

    def spike(boxes):
        """Three tapered cubes: red base, orange middle, white-hot tip."""
        for (frm, to), uv, shade in zip(boxes, (red, orange, hot), (None, False, False)):
            data["elements"].append(_box(frm, to, uv, shade=shade, name="molten_spike"))

    # Head bounds are x 4.5..11.5, y 13.1..22.1, z 1..15 (centre 8 / 17.6 / 8).
    spike((((7.25, 16.85, 14.95), (8.75, 18.35, 16.15)),
           ((7.55, 17.15, 16.15), (8.45, 18.05, 16.75)),
           ((7.82, 17.42, 16.75), (8.18, 17.78, 17.25))))          # front (+z)
    spike((((7.25, 16.85, 0.05), (8.75, 18.35, 1.05)),
           ((7.55, 17.15, -0.55), (8.45, 18.05, 0.05)),
           ((7.82, 17.42, -1.05), (8.18, 17.78, -0.55))))          # back (-z)
    spike((((11.45, 16.85, 7.25), (12.75, 18.35, 8.75)),
           ((12.75, 17.15, 7.55), (13.35, 18.05, 8.45)),
           ((13.35, 17.42, 7.82), (13.85, 17.78, 8.18))))          # right (+x)
    spike((((3.25, 16.85, 7.25), (4.55, 18.35, 8.75)),
           ((2.65, 17.15, 7.55), (3.25, 18.05, 8.45)),
           ((2.15, 17.42, 7.82), (2.65, 17.78, 8.18))))            # left (-x)
    spike((((7.25, 22.05, 7.25), (8.75, 23.25, 8.75)),
           ((7.55, 23.25, 7.55), (8.45, 23.85, 8.45)),
           ((7.82, 23.85, 7.82), (8.18, 24.35, 8.18))))            # top crown (+y)
    _save_model(dest_model, data)


# --- Gorehowl: single-sided crescent, back-spike, howling holes -----------

def _punch_hole(px, w, h, cx, cy, radius, rim):
    """Transparent through-hole + charred rim on the crescent atlas."""
    for y in range(int(cy - rim), int(cy + rim) + 1):
        for x in range(int(cx - rim), int(cx + rim) + 1):
            if not (0 <= x < w and 0 <= y < h):
                continue
            d = math.hypot(x + 0.5 - cx, y + 0.5 - cy)
            r, g, b, a = px[x, y]
            if a == 0:
                continue
            if d <= radius:
                px[x, y] = (0, 0, 0, 0)
            elif d <= rim:
                px[x, y] = (max(0, int(r * 0.28)), max(0, int(g * 0.28)),
                            max(0, int(b * 0.30)), a)


def refine_gorehowl(dest_model: str):
    data = _load_model(dest_model)
    kept = []
    index_map = {}
    for old_index, element in enumerate(data["elements"]):
        cx = (element["from"][0] + element["to"][0]) / 2.0
        cy = (element["from"][1] + element["to"][1]) / 2.0
        if cx < 7.3 and cy > 9.5:
            continue  # prune the mirrored left crescent
        index_map[old_index] = len(kept)
        kept.append(element)
    data["elements"] = kept
    # Keep Blockbench groups consistent with the pruned element indices.
    groups = []
    for group in data.get("groups", []):
        if not isinstance(group, dict):
            continue
        children = [index_map[c] for c in group.get("children", []) if c in index_map]
        if children:
            groups.append({**group, "children": children})
    data["groups"] = groups

    png = TEXTURES / (dest_model + ".png")
    img = Image.open(png).convert("RGBA")
    px = img.load()
    # Three acoustic "howling" holes through the solid mid-band of the blade,
    # stepping along the spine (model x -> atlas x, 16 - y -> atlas y).
    for mx, my, radius in ((9.55, 11.50, 3.0), (9.80, 11.10, 3.0), (9.55, 10.70, 3.0)):
        _punch_hole(px, img.width, img.height, mx * 8.0, (16.0 - my) * 8.0, radius, radius + 2.2)
    img.save(png)

    steel = _find_texel(img, lambda r, g, b: 45 <= r <= 95 and abs(r - g) < 8 and abs(g - b) < 10)
    # Compact jagged iron back-spike counterbalance on the haft side.
    for frm, to in (
        ((7.20, 10.95, 7.90), (6.82, 11.90, 8.14)),
        ((6.82, 11.10, 7.92), (6.42, 11.75, 8.12)),
        ((6.42, 11.25, 7.94), (6.02, 11.55, 8.10)),
        ((6.78, 11.75, 7.92), (6.98, 12.55, 8.12)),
        ((6.78, 10.35, 7.92), (6.98, 11.10, 8.12)),
    ):
        data["elements"].append(_box(frm, to, steel, name="back_spike"))
    _save_model(dest_model, data)


# ---------------------------------------------------------------------------
# Item definitions (26.2 minecraft:select on custom_model_data index 0)
# ---------------------------------------------------------------------------

def model_ref(path: str) -> dict:
    return {"type": "minecraft:model", "model": path}


def select_model(when: str, case_model: dict, fallback: dict, index: int = 0) -> dict:
    return {
        "model": {
            "type": "minecraft:select",
            "property": "minecraft:custom_model_data",
            "index": index,
            "cases": [{"when": when, "model": case_model}],
            "fallback": fallback,
        }
    }


def write_item(item: str, case_when: str, case_model: dict, fallback: dict):
    path = ITEMS / (item + ".json")
    path.write_text(json.dumps(select_model(case_when, case_model, fallback), indent=2) + "\n")


def wire_simple_reskin(item: str, when: str, existing_model: str, reskin_model: str):
    write_item(item, when, model_ref(reskin_model), model_ref(existing_model))


def bow_pull_tree(model_id: str) -> dict:
    return {
        "type": "minecraft:condition",
        "property": "minecraft:using_item",
        "on_false": model_ref(model_id),
        "on_true": {
            "type": "minecraft:range_dispatch",
            "property": "minecraft:use_duration",
            "scale": 0.05,
            "fallback": model_ref(model_id + "_pulling_0"),
            "entries": [
                {"threshold": 0.65, "model": model_ref(model_id + "_pulling_1")},
                {"threshold": 0.9, "model": model_ref(model_id + "_pulling_2")},
            ],
        },
    }


def wire_bow_reskin(item: str, when: str, reskin_model: str):
    path = ITEMS / (item + ".json")
    existing = json.loads(path.read_text())["model"]
    # Idempotent: re-running must not nest select inside select.
    fallback = existing.get("fallback") if existing.get("type") == "minecraft:select" else existing
    write_item(item, when, bow_pull_tree("relicbound:item/" + reskin_model), fallback)


# ---------------------------------------------------------------------------
# Job tables
# ---------------------------------------------------------------------------

# (source model, destination id, optional recolor spec, pulling variants)
JOBS = [
    ("tools/deep_dark_axe", "stormcaller_axe", None, ()),
    ("swords/murasama", "phantom_blade", (((330, 360), (0, 25)), 285), ()),
    ("bows/corrupted_bow", "soulreaper_bow", (((70, 175),), 285), (0, 1, 2)),
    ("swords/mjolnier", "dawnbreaker", None, ()),
    ("swords/death_knight_spear", "whisperwind", None, ()),
    ("swords/crimson_scythe", "blight_scythe", (((330, 360), (0, 25)), 125), ()),
    ("tools/deep_silk_pickaxe", "forgeheart", (((245, 330),), 28), ()),
]

# Secret Anvil cosmetic reskins. Models/textures are imported untouched unless a
# recolor is given; item definitions select them via custom_model_data string 0.
RESKIN_JOBS = [
    # Yamato: katana with animated blades (yamato3/yamato5 keep their .mcmeta).
    ("swords/yamato", "reskin_yamato", "yamato", ()),
    # Gorehowl: greataxe is the massive double-crescent Orcish silhouette.
    ("swords/greataxe", "reskin_gorehowl", "gorehowl", ()),
    # Gae Bolg: scarlet_piercer spear (verified present in the 26.2 pack).
    ("swords/scarlet_piercer", "reskin_gae_bolg", "gae_bolg", ()),
    # Crescent Rose: the original, un-recolored crimson scythe geometry.
    ("swords/crimson_scythe", "reskin_crescent_rose", "crescent_rose", ()),
    # Deep Silk: original pickaxe look, pushed to Deep Dark sculk/amethyst.
    ("tools/deep_silk_pickaxe", "reskin_deep_silk", "deep_silk", ()),
    # Radiance: a real slender 3D sword (excalibur), not the Dawnbreaker hammer.
    ("swords/excalibur", "reskin_radiance", "radiance", ()),
]

# Local clones that keep the existing relicbound geometry/UVs.
CLONE_JOBS = [
    ("bloodfang_mace", "reskin_sulfuras", "sulfuras"),
    ("zephyr_boots", "reskin_terraspark", "terraspark"),
]

# Extra geometry/emblem passes applied after the fresh import/clone above.
REFINEMENTS = {
    "reskin_radiance": add_radiance_sun_rays,
    "reskin_sulfuras": add_sulfuras_spikes,
    "reskin_gorehowl": refine_gorehowl,
}

# item definition -> (custom_model_data string, existing model, reskin model)
SIMPLE_WIRING = [
    ("phantom_blade", "yamato", "relicbound:item/phantom_blade", "relicbound:item/reskin_yamato"),
    ("mythic_phantom_blade", "yamato", "relicbound:item/mythic_phantom_blade",
     "relicbound:item/reskin_yamato"),
    ("stormcaller_axe", "gorehowl", "relicbound:item/stormcaller_axe",
     "relicbound:item/reskin_gorehowl"),
    ("mythic_arcanite_reaper", "gorehowl", "relicbound:item/mythic_arcanite_reaper",
     "relicbound:item/reskin_gorehowl"),
    ("bloodfang_mace", "sulfuras", "relicbound:item/bloodfang_mace",
     "relicbound:item/reskin_sulfuras"),
    ("mythic_blackhand", "sulfuras", "relicbound:item/mythic_blackhand",
     "relicbound:item/reskin_sulfuras"),
    ("whisperwind", "gae_bolg", "relicbound:item/whisperwind", "relicbound:item/reskin_gae_bolg"),
    ("forgeheart", "deep_silk", "relicbound:item/forgeheart", "relicbound:item/reskin_deep_silk"),
    ("zephyr_boots", "terraspark", "relicbound:item/zephyr_boots",
     "relicbound:item/reskin_terraspark"),
    ("blight_scythe", "crescent_rose", "relicbound:item/blight_scythe",
     "relicbound:item/reskin_crescent_rose"),
    ("dawnbreaker", "radiance", "relicbound:item/dawnbreaker",
     "relicbound:item/reskin_radiance"),
]

BOW_WIRING = [
    ("soulreaper_bow", "ginrei_kojaku", "reskin_ginrei_kojaku"),
    ("mythic_soulreaper_bow", "ginrei_kojaku", "reskin_ginrei_kojaku"),
]


def import_reskins():
    for job in RESKIN_JOBS:
        import_model(*job)
        print("imported", job[1])
    for job in CLONE_JOBS:
        clone_model(*job)
        print("cloned", job[1])

    build_armor_textures()
    print("built worn-boot armor textures + equipment assets")

    build_ginrei_kojaku()
    print("built", GINREI_NAME)

    for dest, refine in REFINEMENTS.items():
        refine(dest)
        print("refined", dest)

    for item, when, existing, reskin in SIMPLE_WIRING:
        wire_simple_reskin(item, when, existing, reskin)
    for item, when, reskin in BOW_WIRING:
        wire_bow_reskin(item, when, reskin)

    # The WorldEdit wand reskin uses the vanilla wooden axe item model directly.
    write_item("architects_scepter", "worldedit_wand",
               model_ref("minecraft:item/wooden_axe"),
               model_ref("relicbound:item/architects_scepter"))
    print("wired items")


def main():
    global SOURCE
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    reskins_only = "--reskins-only" in sys.argv
    textures_only = "--textures-only" in sys.argv
    if textures_only:
        # Reproducible asset pass with no upstream pack required.
        MODELS.mkdir(parents=True, exist_ok=True)
        TEXTURES.mkdir(parents=True, exist_ok=True)
        ITEMS.mkdir(parents=True, exist_ok=True)
        build_armor_textures()
        print("generated worn-boot armor textures + equipment assets")
        build_ginrei_kojaku()
        print("built", GINREI_NAME)
        return
    if len(args) != 1:
        raise SystemExit(__doc__)
    SOURCE = Path(args[0]).resolve()
    MODELS.mkdir(parents=True, exist_ok=True)
    TEXTURES.mkdir(parents=True, exist_ok=True)
    ITEMS.mkdir(parents=True, exist_ok=True)
    if not reskins_only:
        for job in JOBS:
            import_model(*job)
            print("imported", job[1])
    import_reskins()


if __name__ == "__main__":
    main()

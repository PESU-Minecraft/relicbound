#!/usr/bin/env python3
"""Import 3D weapon models/textures from Blades of War 2 into Relicbound.

Private-server use only. Source pack: Zerotekz's Blades of War 2 v2.1
(https://modrinth.com/resourcepack/zerotekzs-blades-of-war-2), 26.2-compatible.

Usage:
    python3 tools/import_weapon_models.py /path/to/extracted/pack
    python3 tools/import_weapon_models.py /path/to/extracted/pack --reskins-only

The default run regenerates the base relic weapons. ``--reskins-only`` imports
only the secret Anvil cosmetic reskins (``reskin_*``), which is what the 26.2
``minecraft:custom_model_data`` item definitions select:

* Yamato, Gorehowl, Sulfuras, Ginrei Kojaku, Gae Bolg, Deep Silk,
  Terraspark Boots, Crescent Rose, and Radiance.

Every reskin color transform lives in ``RECOLORS`` below and every extra
geometry pass in ``REFINEMENTS``, so the whole set is reproducible from the
upstream pack and the local relicbound base textures:

* Ginrei Kojaku gets a generated Quincy-cross / reishi-web emblem plane.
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


# --- Ginrei Kojaku: Quincy cross + reishi spiderweb emblem -----------------

def ginrei_emblem_texture(path: Path):
    """Crisp 128x128 transparent Quincy-cross / reishi-web emblem."""
    s = 512
    cx = cy = s // 2
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))

    deep = (56, 214, 255, 235)
    mid = (126, 240, 255, 245)
    white = (255, 255, 255, 255)

    glow = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)

    def spoke(draw, ang, r0, r1, width, fill):
        a = math.radians(ang)
        ca, sa = math.cos(a), math.sin(a)
        p0 = (cx + ca * r0, cy + sa * r0)
        p1 = (cx + ca * r1, cy + sa * r1)
        ox, oy = -sa * width / 2.0, ca * width / 2.0
        draw.polygon([
            (p0[0] - ox, p0[1] - oy), (p0[0] + ox, p0[1] + oy),
            (p1[0] + ox * 0.30, p1[1] + oy * 0.30),
            (p1[0] - ox * 0.30, p1[1] - oy * 0.30),
        ], fill=fill)

    # Soft blue glow behind the whole web.
    for radius, width in ((52, 8), (38, 7), (24, 7)):
        r = radius * 4
        gd.ellipse([cx - r, cy - r, cx + r, cy + r], outline=(56, 214, 255, 130), width=width * 4)
    for ang in range(0, 360, 30):
        spoke(gd, ang, 40, 236, 14, (56, 214, 255, 120))
    glow = glow.filter(ImageFilter.GaussianBlur(9))
    img.alpha_composite(glow)

    web = ImageDraw.Draw(img)
    # Radial reishi spokes.
    for ang in range(0, 360, 30):
        spoke(web, ang, 44, 228, 5, deep)
        spoke(web, ang, 60, 224, 2, mid)
    # Geometric spiderweb rings, broken at every spoke so they read as arcs.
    for radius, width in ((96, 4), (152, 4), (208, 4)):
        r = radius
        for k in range(12):
            start = k * 30 + 7
            web.arc([cx - r, cy - r, cx + r, cy + r], start=start, end=start + 16,
                    fill=deep if radius != 152 else mid, width=width)

    # --- Quincy cross (5-point star-cross), white core with cyan halo -------
    arm, bar, tip, core = 158, 38, 30, 54

    cross_glow = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    cd = ImageDraw.Draw(cross_glow)

    def cross(draw, grow, fill):
        w = bar + grow
        a = arm + grow
        draw.rectangle([cx - w // 2, cy - a, cx + w // 2, cy + a], fill=fill)
        draw.rectangle([cx - a, cy - w // 2, cx + a, cy + w // 2], fill=fill)
        # Pointed tips.
        draw.polygon([(cx - w // 2, cy - a), (cx + w // 2, cy - a), (cx, cy - a - tip)], fill=fill)
        draw.polygon([(cx - w // 2, cy + a), (cx + w // 2, cy + a), (cx, cy + a + tip)], fill=fill)
        draw.polygon([(cx - a, cy - w // 2), (cx - a, cy + w // 2), (cx - a - tip, cy)], fill=fill)
        draw.polygon([(cx + a, cy - w // 2), (cx + a, cy + w // 2), (cx + a + tip, cy)], fill=fill)
        # Fifth point: bright centre diamond.
        draw.polygon([(cx, cy - core), (cx + core, cy), (cx, cy + core), (cx - core, cy)], fill=fill)

    cross(cd, 30, (56, 214, 255, 210))
    cross_glow = cross_glow.filter(ImageFilter.GaussianBlur(10))
    img.alpha_composite(cross_glow)

    cross(web, 0, white)
    # Ice-blue inner edging so the white core reads as glowing.
    cross(web, -10, (126, 240, 255, 255))
    cross(web, -22, white)

    img = img.resize((128, 128), Image.LANCZOS)
    img.save(path)


EMBLEM_PLANE = (6.35, 6.6, 9.45, 9.7)  # x0, y0, x1, y1: over the bow grip / arch


def add_ginrei_emblem(dest_model: str):
    name = "reskin_ginrei_kojaku_emblem"
    ginrei_emblem_texture(TEXTURES / (name + ".png"))
    x0, y0, x1, y1 = EMBLEM_PLANE
    uv = [0, 0, 16, 16]
    for suffix in ("", "_pulling_0", "_pulling_1", "_pulling_2"):
        data = _load_model(dest_model + suffix)
        data.setdefault("textures", {})["1"] = "relicbound:item/" + name
        planes = [
            _box([x0, y0, 7.75], [x1, y1, 7.775], uv, texture="#1", shade=False,
                 name="reishi_emblem_back"),
            _box([x0, y0, 8.225], [x1, y1, 8.25], uv, texture="#1", shade=False,
                 name="reishi_emblem_front"),
        ]
        data["elements"].extend(planes)
        _save_model(dest_model + suffix, data)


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
    # Ginrei Kojaku: angelic bow + pulling states, tinted spirit-cyan.
    ("bows/angelic_bow", "reskin_ginrei_kojaku", "spirit", (0, 1, 2)),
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
    "reskin_ginrei_kojaku": add_ginrei_emblem,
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

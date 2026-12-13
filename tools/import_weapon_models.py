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

Every reskin color transform lives in ``RECOLORS`` below, so the whole set is
reproducible from the upstream pack and the local relicbound base textures.
"""
import colorsys
import json
import math
import shutil
import sys
from pathlib import Path

from PIL import Image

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
    """Cu Chulainn's Gae Bolg: blood-crimson barbs, charcoal collars, silver edges."""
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
        # Dark blue-grey shaft / collars -> near-black charcoal.
        if v < 0.42:
            return 225.0, 0.12, v * 0.72
        return 225.0, 0.10, 0.42 + (v - 0.42) * 0.55

    _recolor_xy(path, fn)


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
    """Absolute Radiance: luminous ivory blade with a pale-gold / amber sun core.

    Every texel is remapped onto a warm ivory->gold ramp, so the source's grey
    steel and muddy brown handle cannot survive; the result is much brighter
    than the regular Dawnbreaker.
    """
    def fn(x, y, r, g, b, h, s, v):
        lum = _luma(r, g, b)
        nh = 43.0
        if lum >= 0.48:
            return nh, 0.05, 0.99            # luminous ivory-white
        if lum >= 0.36:
            return nh, 0.38, 0.96            # pale sunlight gold
        if lum >= 0.24:
            return nh, 0.50, 0.88            # warm amber
        return nh, 0.55, 0.78                # deep amber recesses

    _recolor_xy(path, fn)


def deep_silk_recolor(path: Path):
    """Deep Dark sculk: dark teal obsidian body with a glowing amethyst core."""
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
]

# Local clones that keep the existing relicbound geometry/UVs.
CLONE_JOBS = [
    ("bloodfang_mace", "reskin_sulfuras", "sulfuras"),
    ("zephyr_boots", "reskin_terraspark", "terraspark"),
    ("dawnbreaker", "reskin_radiance", "radiance"),
]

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

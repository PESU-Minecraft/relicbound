#!/usr/bin/env python3
"""Import 3D weapon models/textures from Blades of War 2 into Relicbound.

Private-server use only. Source pack: Zerotekz's Blades of War 2 v2.1
(https://modrinth.com/resourcepack/zerotekzs-blades-of-war-2), 26.2-compatible.

Usage:
    python3 tools/import_weapon_models.py /path/to/extracted/pack
"""
import colorsys
import json
import shutil
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "src/main/resources/assets/relicbound"
MODELS = ASSETS / "models/item"
TEXTURES = ASSETS / "textures/item"
ITEMS = ASSETS / "items"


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
        hue_shift(dest_png, *recolor)


def import_model(src_model: str, dest_model: str, recolor=None, variants=()):
    source_root = SOURCE / "assets/minecraft"
    model_src = source_root / "models/item" / (src_model + ".json")
    data = json.loads(model_src.read_text())

    old_textures = data.get("textures", {})
    new_textures = {}
    used = {}
    for key, value in old_textures.items():
        if value not in used:
            base = value.split("/")[-1]
            if value in old_textures.values() and value == old_textures.get("particle"):
                new_name = dest_model
            else:
                suffix = base.replace(dest_model, "")
                new_name = dest_model + (("_" + suffix) if suffix else "")
            if not used:
                new_name = dest_model
            used[value] = new_name
            copy_texture(value, new_name, recolor)
        new_textures[key] = "relicbound:item/" + used[value]
    data["textures"] = new_textures
    data.pop("credit", None)
    (MODELS / (dest_model + ".json")).write_text(json.dumps(data, indent="\t") + "\n")

    for variant in variants:
        variant_src = source_root / "models/item" / f"{src_model}_pulling_{variant}.json"
        vdata = json.loads(variant_src.read_text())
        vdata["textures"] = {k: "relicbound:item/" + used[v] for k, v in vdata.get("textures", {}).items()}
        vdata.pop("credit", None)
        (MODELS / f"{dest_model}_pulling_{variant}.json").write_text(
            json.dumps(vdata, indent="\t") + "\n")

    item_def = {"model": {"type": "minecraft:model", "model": f"relicbound:item/{dest_model}"}}
    # The bow item definition is a hand-written condition/range_dispatch chain.
    if dest_model != "soulreaper_bow":
        (ITEMS / (dest_model + ".json")).write_text(json.dumps(item_def, indent=2) + "\n")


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


def main():
    global SOURCE
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    SOURCE = Path(sys.argv[1]).resolve()
    MODELS.mkdir(parents=True, exist_ok=True)
    TEXTURES.mkdir(parents=True, exist_ok=True)
    ITEMS.mkdir(parents=True, exist_ok=True)
    for job in JOBS:
        import_model(*job)
        print("imported", job[1])


if __name__ == "__main__":
    main()

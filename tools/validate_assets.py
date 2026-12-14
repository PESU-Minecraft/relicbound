#!/usr/bin/env python3
"""Validate Relicbound resource assets (item models + textures).

Checks every ``assets/relicbound/**/*.json`` document for well-formed JSON and,
for item models, that elements have sane geometry, UVs stay inside the 0-16
atlas space, every referenced ``relicbound:item/*`` texture exists as a
readable PNG, display translations stay within one block (|t| <= 16), and
``light_emission`` is an integer in 0..15. Every PNG under
``assets/relicbound`` is decoded as well.

Equipment assets are checked against the MC 26.2 64x32 humanoid boot UV
islands, the Ginrei Kojaku atlas is checked as a bright 64x64 opaque energy
atlas, and the warhammers are guarded against the perpendicular-cross
(``abs(rotation[1]) == 90``) hand regression.

Usage: python3 tools/validate_assets.py
Exit code 0 = clean, 1 = errors (warnings alone do not fail the run).
"""
import json
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "src/main/resources/assets/relicbound"
FACES = {"north", "east", "south", "west", "up", "down"}

# Display slots whose translations are sanity-checked. Minecraft clamps the
# raw value to +/-5 blocks, but anything past one block is a hand/grip mistake.
MAX_TRANSLATION = 16.0


def checked_translation_slot(slot: str) -> bool:
    return (slot in {"ground", "gui"}
            or slot.startswith("thirdperson_")
            or slot.startswith("firstperson_"))


# MC 26.2 64x32 humanoid boot UV islands (vanilla netherite/diamond/iron layout).
BOOT_SIDE_X = range(0, 16)
BOOT_SIDE_Y = range(26, 32)
BOOT_SOLE_X = range(8, 12)
BOOT_SOLE_Y = range(16, 20)
GINREI_TEXTURE = ASSETS / "textures/item/reskin_ginrei_kojaku.png"
GINREI_MODELS = ASSETS / "models/item"
GINREI_BASES = {
    "": 0.0,
    "_pulling_0": 0.4,
    "_pulling_1": 0.9,
    "_pulling_2": 1.4,
}
GINREI_PULLING_2 = GINREI_MODELS / "reskin_ginrei_kojaku_pulling_2.json"
WARHAMMER_MODELS = {"bloodfang_mace", "mythic_blackhand", "reskin_sulfuras"}
HAND_SLOTS = {"thirdperson_righthand", "thirdperson_lefthand",
              "firstperson_righthand", "firstperson_lefthand"}

errors: list[str] = []
warnings: list[str] = []


def _display_path(path: Path) -> Path:
    try:
        return path.resolve().relative_to(ROOT)
    except ValueError:
        return path


def err(path: Path, message: str):
    errors.append(f"{_display_path(path)}: {message}")


def warn(path: Path, message: str):
    warnings.append(f"{_display_path(path)}: {message}")


def texture_path(ref: str):
    if ref.startswith("relicbound:"):
        rel = ref.split(":", 1)[1]
        return ASSETS / "textures" / (rel + ".png")
    return None


def validate_model(path: Path, data: dict):
    textures = data.get("textures", {})
    if not isinstance(textures, dict):
        err(path, "textures is not an object")
        return
    for key, ref in textures.items():
        png = texture_path(ref)
        if png is not None and not png.exists():
            err(path, f"missing texture {ref} ({png.name})")
    elements = data.get("elements", [])
    if not isinstance(elements, list):
        err(path, "elements is not a list")
        return
    for index, element in enumerate(elements):
        where = f"elements[{index}]"
        emission = element.get("light_emission")
        if emission is not None and (
            isinstance(emission, bool)
            or not isinstance(emission, int)
            or not (0 <= emission <= 15)
        ):
            err(path, f"{where} light_emission must be an integer in 0..15, got {emission!r}")
        try:
            frm, to = element["from"], element["to"]
        except (KeyError, TypeError):
            err(path, f"{where} has no from/to")
            continue
        if len(frm) != 3 or len(to) != 3:
            err(path, f"{where} from/to must have 3 components")
            continue
        for axis in range(3):
            if frm[axis] > to[axis]:
                err(path, f"{where} from>{to} on axis {axis}")
            if not (-64 <= frm[axis] <= 64 and -64 <= to[axis] <= 64):
                warn(path, f"{where} far outside the item box on axis {axis}")
        faces = element.get("faces", {})
        if not faces:
            warn(path, f"{where} has no faces")
        for face, face_data in faces.items():
            if face not in FACES:
                err(path, f"{where} unknown face {face}")
            uv = face_data.get("uv")
            if not (isinstance(uv, list) and len(uv) == 4):
                err(path, f"{where}.{face} uv must have 4 values")
                continue
            if any(not (0.0 <= value <= 16.0) for value in uv):
                err(path, f"{where}.{face} uv outside 0-16: {uv}")
            tex = face_data.get("texture")
            if isinstance(tex, str) and tex.startswith("#"):
                if tex[1:] not in textures:
                    err(path, f"{where}.{face} references unknown texture {tex}")
    display = data.get("display", {})
    if not isinstance(display, dict):
        err(path, "display is not an object")
    else:
        for slot, transform in display.items():
            if not checked_translation_slot(slot) or not isinstance(transform, dict):
                continue
            translation = transform.get("translation", [0, 0, 0])
            if not (isinstance(translation, list) and len(translation) == 3):
                err(path, f"display.{slot}.translation must have 3 values")
                continue
            for axis, value in enumerate(translation):
                if not isinstance(value, (int, float)) or isinstance(value, bool):
                    err(path, f"display.{slot}.translation[{axis}] is not numeric")
                elif abs(value) > MAX_TRANSLATION:
                    err(path, f"display.{slot}.translation[{axis}]={value} exceeds "
                              f"|{MAX_TRANSLATION:g}| (broken grip/hand placement)")

        if path.stem in WARHAMMER_MODELS:
            # Regression guard: the Z-aligned hammer head must never be yawed
            # 90 degrees across X in hand, which produced the perpendicular
            # "cross" silhouette instead of a forward-striking warhammer.
            for slot in HAND_SLOTS:
                transform = display.get(slot, {})
                rotation = transform.get("rotation", [0, 0, 0])
                if (isinstance(rotation, list) and len(rotation) == 3
                        and abs(rotation[1]) == 90):
                    err(path, f"display.{slot}.rotation[1]={rotation[1]} "
                              f"yaws the hammer head 90 degrees across X "
                              f"(perpendicular-cross regression)")

    for group in data.get("groups", []):
        if not isinstance(group, dict):
            continue
        for child in group.get("children", []):
            if not (0 <= child < len(elements)):
                err(path, f"group {group.get('name')} child {child} out of range")


def validate_equipment(path: Path, data: dict) -> None:
    layers = data.get("layers")
    if not isinstance(layers, dict):
        err(path, "layers is not an object")
        return
    humanoid_entries = layers.get("humanoid")
    if not isinstance(humanoid_entries, list) or not humanoid_entries:
        err(path, "equipment must define a non-empty humanoid layer")
        return
    for entry in humanoid_entries:
        if not isinstance(entry, dict):
            err(path, "humanoid layer entry is not an object")
            continue
        ref = entry.get("texture")
        if not isinstance(ref, str) or ":" not in ref:
            err(path, f"humanoid layer has invalid texture reference {ref!r}")
            continue
        namespace, texture_name = ref.split(":", 1)
        if namespace != "relicbound":
            err(path, f"humanoid layer texture must be relicbound:*, got {ref!r}")
            continue
        png = ASSETS / "textures/entity/equipment/humanoid" / (texture_name + ".png")
        if not png.exists():
            err(path, f"missing humanoid equipment texture {ref} ({png.name})")
            continue
        try:
            with Image.open(png) as img:
                img.load()
                if img.size != (64, 32):
                    err(png, f"humanoid armor texture must be 64x32, got {img.width}x{img.height}")
                    continue
                rgba = img.convert("RGBA")
                px = rgba.load()
                boot_rows = 0
                outside = []
                for y in range(img.height):
                    for x in range(img.width):
                        if px[x, y][3] == 0:
                            continue
                        in_side = x in BOOT_SIDE_X and y in BOOT_SIDE_Y
                        in_sole = x in BOOT_SOLE_X and y in BOOT_SOLE_Y
                        if y in BOOT_SIDE_Y:
                            boot_rows += 1
                        if not (in_side or in_sole):
                            outside.append((x, y))
                if not boot_rows:
                    err(png, "has no non-empty boot pixels in y=26..31")
                if outside:
                    err(png, f"{len(outside)} non-transparent pixels outside boot UVs, "
                             f"first {outside[:3]}")
        except Exception as exc:  # noqa: BLE001
            err(png, f"invalid humanoid armor texture: {exc}")


def validate_ginrei_texture(path: Path) -> None:
    """The Ginrei atlas must be a 64x64, 100% opaque, bright energy palette."""
    if not path.exists():
        err(path, "missing Ginrei Kojaku texture")
        return
    try:
        with Image.open(path) as img:
            img.load()
            rgba = img.convert("RGBA")
    except Exception as exc:  # noqa: BLE001
        err(path, f"invalid Ginrei Kojaku texture: {exc}")
        return
    if rgba.size != (64, 64):
        err(path, f"Ginrei Kojaku energy atlas must be 64x64, got {rgba.width}x{rgba.height}")
    px = rgba.load()
    dark = 0
    clear = 0
    worst = 255
    for y in range(rgba.height):
        for x in range(rgba.width):
            r, g, b, a = px[x, y]
            if a != 255:
                clear += 1
            peak = max(r, g, b)
            worst = min(worst, peak)
            if a and peak < 150:
                dark += 1
    if clear:
        err(path, f"{clear} non-opaque pixels; the energy atlas must be fully opaque")
    if dark:
        err(path, f"{dark} visible pixels have max(R,G,B) < 150 (worst {worst}); "
                  f"dark/muddy energy texel")


def validate_ginrei_geometry(path: Path) -> None:
    """Validate the flat-web bow plus decoupled Heilig Pfeil arrow pullback.

    Wave B2 keeps the construct nearly flat while drawing: the hub flexes at
    most 0.25 px (0.00 -> 0.04 -> 0.08 px) so the web never collapses inward,
    while the Heilig Pfeil arrow nock pulls monotonically backward inside it
    (0.40 -> 0.90 -> 1.40 px across the pulling states).
    """
    suffixes = ("", "_pulling_0", "_pulling_1", "_pulling_2")
    pullbacks: list[tuple[str, float]] = []
    arrow_nocks: list[tuple[str, float]] = []
    for suffix in suffixes:
        model_path = GINREI_MODELS / f"reskin_ginrei_kojaku{suffix}.json"
        if not model_path.exists():
            err(model_path, f"missing Ginrei Kojaku model ({model_path.name})")
            continue
        try:
            data = json.loads(model_path.read_text())
        except Exception as exc:  # noqa: BLE001
            err(model_path, f"invalid Ginrei Kojaku JSON: {exc}")
            continue
        elements = data.get("elements", [])
        if not isinstance(elements, list) or len(elements) <= 40:
            err(model_path, f"{model_path.stem} has only {len(elements) if isinstance(elements, list) else 0} "
                            f"cuboid elements; expected > 40 for the 3D voxel bow")
            elements = elements if isinstance(elements, list) else []
        hub_z: list[float] = []
        arrow_z: list[float] = []
        zs: list[float] = []
        for element in elements:
            try:
                frm, to = element["from"], element["to"]
                if len(frm) != 3 or len(to) != 3:
                    raise ValueError
            except (KeyError, TypeError, ValueError):
                continue
            for axis in range(3):
                for value in (frm[axis], to[axis]):
                    if not isinstance(value, (int, float)) or isinstance(value, bool):
                        err(model_path, f"element coordinate on axis {axis} is not numeric")
                    elif not (-16.0 <= value <= 32.0):
                        err(model_path, f"element coordinate {value} on axis {axis} "
                                        f"outside [-16, 32]")
            zs.extend((frm[2], to[2]))
            name = str(element.get("name", ""))
            if name.startswith("hub_"):
                hub_z.append((frm[2] + to[2]) / 2.0)
            if name.startswith("heilig_pfeil_"):
                arrow_z.extend((frm[2], to[2]))
        if not hub_z:
            err(model_path, f"{model_path.stem} has no named hub_* cuboids; "
                            f"cannot measure draw pullback")
            continue
        pullback = max(hub_z) - 8.0
        if pullback < -0.05 or pullback > 0.25:
            err(model_path, f"{model_path.stem} hub pullback is {pullback:.2f} px; "
                            f"expected <= 0.25 px flat-web flex")
        pullbacks.append((suffix, max(0.0, pullback)))

        expected_arrow = GINREI_BASES[suffix]
        if expected_arrow > 0:
            if not arrow_z:
                err(model_path, f"{model_path.stem} has no heilig_pfeil_* cuboids")
            else:
                # The nock is the rearmost point of the arrow shaft/prisms in
                # model +Z (the arrow projects forward toward -Z).
                nock = max(arrow_z)
                expected_nock = 8.0 + expected_arrow
                if abs(nock - expected_nock) > 0.12:
                    err(model_path, f"{model_path.stem} arrow nock z is {nock:.2f}; "
                                    f"expected ~{expected_nock:.2f} (decoupled pullback "
                                    f"{expected_arrow:.2f} px)")
                arrow_nocks.append((suffix, nock))

        if suffix == "_pulling_2":
            span = (max(zs) - min(zs)) if zs else 0.0
            if span < 15.0:
                err(model_path, f"pulling_2 total depth span is {span:.2f} px; the hub "
                                f"plus the forward Heilig Pfeil arrow must span at least 15 px")

    if len(pullbacks) == len(suffixes):
        for (prev_suffix, prev_pull), (next_suffix, next_pull) in zip(pullbacks, pullbacks[1:]):
            if next_pull + 1e-6 < prev_pull:
                err(path, f"hub pullback regresses from {prev_suffix or 'base'} "
                          f"({prev_pull:.2f} px) to {next_suffix} ({next_pull:.2f} px)")
        if max(p for _, p in pullbacks) < 0.04:
            err(path, "Ginrei hub pullback never reaches the ~0.08 px draw flex; "
                      "all pulling states are fully rigid")
    if len(arrow_nocks) == 3:
        for (prev_suffix, prev_nock), (next_suffix, next_nock) in zip(
                arrow_nocks, arrow_nocks[1:]):
            if next_nock + 1e-6 < prev_nock:
                err(path, f"Heilig Pfeil arrow nock does not pull backward monotonically "
                          f"from {prev_suffix} ({prev_nock:.2f}) to {next_suffix} ({next_nock:.2f})")


def main() -> int:
    json_count = 0
    png_count = 0
    for path in sorted(ASSETS.rglob("*.json")):
        json_count += 1
        try:
            data = json.loads(path.read_text())
        except Exception as exc:  # noqa: BLE001 - report any parse failure
            err(path, f"invalid JSON: {exc}")
            continue
        if path.parent.name == "item" and "elements" in data:
            validate_model(path, data)
        elif path.parent.name == "equipment":
            validate_equipment(path, data)
        elif not isinstance(data, (dict, list)):
            err(path, "root must be an object or array")

    for path in sorted(ASSETS.rglob("*.png")):
        png_count += 1
        try:
            with Image.open(path) as img:
                img.load()
                if img.mode not in ("RGBA", "RGB", "P", "LA"):
                    warn(path, f"unexpected mode {img.mode}")
                animated = path.with_suffix(".png.mcmeta").exists()
                if not animated and (img.width > 1024 or img.height > 1024):
                    warn(path, f"unusually large {img.width}x{img.height}")
        except Exception as exc:  # noqa: BLE001
            err(path, f"invalid PNG: {exc}")

    validate_ginrei_texture(GINREI_TEXTURE)
    validate_ginrei_geometry(GINREI_PULLING_2)

    print(f"validated {json_count} JSON files, {png_count} PNG files")
    for line in warnings:
        print("WARN ", line)
    for line in errors:
        print("ERROR", line)
    print(f"{len(errors)} errors, {len(warnings)} warnings")
    return 0 if not errors else 1


if __name__ == "__main__":
    sys.exit(main())

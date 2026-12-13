#!/usr/bin/env python3
"""Validate Relicbound resource assets (item models + textures).

Checks every ``assets/relicbound/**/*.json`` document for well-formed JSON and,
for item models, that elements have sane geometry, UVs stay inside the 0-16
atlas space, and every referenced ``relicbound:item/*`` texture exists as a
readable PNG. Every PNG under ``assets/relicbound`` is decoded as well.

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

errors: list[str] = []
warnings: list[str] = []


def err(path: Path, message: str):
    errors.append(f"{path.relative_to(ROOT)}: {message}")


def warn(path: Path, message: str):
    warnings.append(f"{path.relative_to(ROOT)}: {message}")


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
    for group in data.get("groups", []):
        if not isinstance(group, dict):
            continue
        for child in group.get("children", []):
            if not (0 <= child < len(elements)):
                err(path, f"group {group.get('name')} child {child} out of range")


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

    print(f"validated {json_count} JSON files, {png_count} PNG files")
    for line in warnings:
        print("WARN ", line)
    for line in errors:
        print("ERROR", line)
    print(f"{len(errors)} errors, {len(warnings)} warnings")
    return 0 if not errors else 1


if __name__ == "__main__":
    sys.exit(main())

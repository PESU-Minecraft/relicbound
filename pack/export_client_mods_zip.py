#!/usr/bin/env python3
"""Build the flat client-mods zip for Lunar / manual Fabric installs.

Reads ``pack/extracted/modrinth.index.json``, reuses (or downloads) every
client-compatible ``mods/*.jar`` in ``pack/cache/verify/`` after verifying its
size, SHA-512/SHA-1 and JAR integrity, adds every override JAR from
``overrides/mods/*.jar``, and atomically writes
``dist/PESU-MC-S4-26.2-client-mods.zip`` with all JARs at the zip root so
Lunar Fabric players can drop them straight into ``mods/``.

Usage: python3 pack/export_client_mods_zip.py
Exit code 0 = zip written and verified.
"""
from __future__ import annotations

import glob
import hashlib
import io
import json
import os
import shutil
import sys
import urllib.request
import zipfile

PACK = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(PACK)
INDEX = os.path.join(PACK, "extracted", "modrinth.index.json")
MRPACK = os.path.join(PACK, "PESU-MC-S4-26.2.mrpack")
MRPACK_DIST = os.path.join(ROOT, "dist", "PESU-MC-S4-26.2.mrpack")
EXTRACTED = os.path.join(PACK, "extracted")
CACHE = os.path.join(PACK, "cache", "verify")
OVERRIDE_MODS = os.path.join(PACK, "extracted", "overrides", "mods")
OUT = os.path.join(ROOT, "dist", "PESU-MC-S4-26.2-client-mods.zip")
UA = "pesu-mc-pack-export/1.0 (packaging; contact: pack maintainer)"
RELICBOUND_NAME = "relicbound-1.0.0.jar"


def unlink_quiet(path: str) -> None:
    try:
        os.unlink(path)
    except OSError:
        pass


def hashes_file(path: str) -> tuple[int, str, str]:
    h1 = hashlib.sha1()
    h512 = hashlib.sha512()
    size = 0
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h1.update(chunk)
            h512.update(chunk)
            size += len(chunk)
    return size, h1.hexdigest(), h512.hexdigest()


def validate_jar(source, *, require_fabric: bool = True,
                 require_classes: bool = False) -> list[str]:
    """Validate a JAR at ``source`` (path or file-like) via ZipFile."""
    problems: list[str] = []
    try:
        with zipfile.ZipFile(source) as zf:
            bad = zf.testzip()
            if bad is not None:
                problems.append(f"corrupt zip entry: {bad}")
            names = zf.namelist()
            if require_fabric:
                if "fabric.mod.json" not in names:
                    problems.append("missing fabric.mod.json")
                else:
                    try:
                        raw = zf.read("fabric.mod.json")
                        meta = json.loads(raw.decode("utf-8-sig"), strict=False)
                        if (not isinstance(meta, dict)
                                or not isinstance(meta.get("id"), str)
                                or not meta.get("id")):
                            problems.append("fabric.mod.json has no valid id")
                    except Exception as e:  # noqa: BLE001
                        problems.append(f"invalid fabric.mod.json: "
                                        f"{type(e).__name__}: {e}")
            if require_classes and not any(n.endswith(".class") for n in names):
                problems.append("missing .class files")
    except Exception as e:  # noqa: BLE001
        problems.append(f"invalid JAR: {type(e).__name__}: {e}")
    return problems


def entry_metadata(entry: dict) -> tuple[str, int, str | None]:
    """Return (sha512, fileSize, sha1-or-None), or raise ValueError."""
    errors: list[str] = []
    hashes = entry.get("hashes")
    if not isinstance(hashes, dict):
        hashes = {}
    expected_sha512 = hashes.get("sha512")
    expected_size = entry.get("fileSize")
    expected_sha1 = hashes.get("sha1")
    if not isinstance(expected_sha512, str) or not expected_sha512:
        errors.append("missing hashes.sha512")
    if (not isinstance(expected_size, int) or isinstance(expected_size, bool)
            or expected_size < 0):
        errors.append("missing fileSize")
    downloads = entry.get("downloads")
    if (not isinstance(downloads, list) or not downloads
            or not isinstance(downloads[0], str) or not downloads[0]):
        errors.append("missing downloads[0]")
    if errors:
        raise ValueError("; ".join(errors))
    sha1 = expected_sha1 if isinstance(expected_sha1, str) and expected_sha1 else None
    return expected_sha512, expected_size, sha1


def cache_path(entry: dict) -> str:
    return os.path.join(CACHE, entry["path"].replace("/", "__"))


def fetch(entry: dict) -> str:
    """Return a verified cache path for one index entry, downloading if needed."""
    expected_sha512, expected_size, expected_sha1 = entry_metadata(entry)
    is_jar = str(entry["path"]).lower().endswith(".jar")
    out = cache_path(entry)

    def check_file(path: str) -> list[str]:
        try:
            size, sha1, sha512 = hashes_file(path)
        except OSError as e:
            return [f"read: {type(e).__name__}: {e}"]
        problems: list[str] = []
        if size != expected_size:
            problems.append(f"size {size} != {expected_size}")
        if sha512 != expected_sha512:
            problems.append("sha512 mismatch")
        if expected_sha1 and sha1 != expected_sha1:
            problems.append("sha1 mismatch")
        if is_jar:
            problems.extend(validate_jar(path, require_fabric=True))
        return problems

    if os.path.isfile(out):
        stale = check_file(out)
        if not stale:
            return out
        print(f"  stale cache, re-downloading {entry['path']} "
              f"({'; '.join(stale)})", flush=True)
        unlink_quiet(out)

    os.makedirs(CACHE, exist_ok=True)
    url = entry["downloads"][0]
    print(f"  get {entry['path']}", flush=True)
    tmp = f"{out}.tmp.{os.getpid()}"
    try:
        req = urllib.request.Request(url, headers={"User-Agent": UA})
        h1 = hashlib.sha1()
        h512 = hashlib.sha512()
        size = 0
        with urllib.request.urlopen(req, timeout=120) as r, open(tmp, "wb") as f:
            while True:
                chunk = r.read(1 << 20)
                if not chunk:
                    break
                f.write(chunk)
                h1.update(chunk)
                h512.update(chunk)
                size += len(chunk)
        problems: list[str] = []
        if size != expected_size:
            problems.append(f"size {size} != {expected_size}")
        if h512.hexdigest() != expected_sha512:
            problems.append(f"sha512 {h512.hexdigest()} != {expected_sha512}")
        if expected_sha1 and h1.hexdigest() != expected_sha1:
            problems.append(f"sha1 {h1.hexdigest()} != {expected_sha1}")
        if is_jar:
            problems.extend(validate_jar(tmp, require_fabric=True))
        if problems:
            raise RuntimeError(
                f"{entry['path']} verification failed: " + "; ".join(problems))
        os.replace(tmp, out)
        return out
    except BaseException:
        unlink_quiet(tmp)
        raise


def ensure_pack_extracted() -> None:
    """Fallback for clean checkouts: materialize pack/extracted from tracked .mrpack."""
    if os.path.isfile(INDEX) and os.path.isdir(OVERRIDE_MODS):
        return
    source = MRPACK if os.path.isfile(MRPACK) else MRPACK_DIST
    if not os.path.isfile(source):
        raise SystemExit(
            f"ERROR: missing {INDEX} and no tracked .mrpack to extract "
            f"({MRPACK} or {MRPACK_DIST})"
        )
    print(f"  extracting {os.path.relpath(source, ROOT)} -> "
          f"{os.path.relpath(EXTRACTED, ROOT)}", flush=True)
    root = os.path.abspath(EXTRACTED)
    try:
        with zipfile.ZipFile(source) as zf:
            bad = zf.testzip()
            if bad is not None:
                raise SystemExit(f"ERROR: corrupt .mrpack entry: {bad}")
            os.makedirs(root, exist_ok=True)
            for info in zf.infolist():
                dest = os.path.abspath(os.path.join(root, info.filename))
                if dest != root and not dest.startswith(root + os.sep):
                    raise SystemExit(
                        f"ERROR: unsafe path in .mrpack: {info.filename}"
                    )
                if info.is_dir():
                    os.makedirs(dest, exist_ok=True)
                    continue
                os.makedirs(os.path.dirname(dest), exist_ok=True)
                with zf.open(info) as src, open(dest, "wb") as out:
                    shutil.copyfileobj(src, out)
    except SystemExit:
        raise
    except Exception as e:  # noqa: BLE001
        raise SystemExit(
            f"ERROR: cannot extract {source}: {type(e).__name__}: {e}"
        )


def main() -> int:
    ensure_pack_extracted()
    with open(INDEX, encoding="utf-8") as f:
        index = json.load(f)
    all_entries = index.get("files")
    if not isinstance(all_entries, list):
        raise SystemExit("ERROR: modrinth.index.json has no files list")

    # Require sha512 + fileSize on every modrinth.index.json entry.
    for entry in all_entries:
        if not isinstance(entry, dict):
            raise SystemExit("ERROR: invalid entry in modrinth.index.json")
        try:
            entry_metadata(entry)
        except ValueError as e:
            raise SystemExit(f"ERROR: {entry.get('path', '<unknown>')}: {e}")

    mods = [f for f in all_entries
            if isinstance(f, dict)
            and str(f.get("path", "")).startswith("mods/")
            and str(f.get("path", "")).lower().endswith(".jar")
            and (f.get("env") or {}).get("client", "required") != "unsupported"]
    if not mods:
        raise SystemExit(
            "ERROR: no client-compatible mods/*.jar entries in modrinth.index.json")

    entries: list[tuple[str, str, str]] = []  # (source, zip name, expected sha512)
    seen: set[str] = set()
    for entry in mods:
        try:
            src = fetch(entry)
        except SystemExit:
            raise
        except Exception as e:  # noqa: BLE001
            raise SystemExit(f"ERROR: {entry['path']}: {type(e).__name__}: {e}")
        name = os.path.basename(entry["path"])
        if name in seen:
            raise SystemExit(f"ERROR: duplicate JAR filename at zip root: {name}")
        seen.add(name)
        expected_sha512 = entry["hashes"]["sha512"]
        entries.append((src, name, expected_sha512))

    override_paths = sorted(
        p for p in glob.glob(os.path.join(OVERRIDE_MODS, "*.jar"))
        if os.path.isfile(p))
    relicbound = os.path.join(OVERRIDE_MODS, RELICBOUND_NAME)
    if not os.path.isfile(relicbound):
        raise SystemExit(f"ERROR: missing Relicbound override JAR: {relicbound}")
    if not override_paths:
        raise SystemExit(f"ERROR: no override JARs found in {OVERRIDE_MODS}")

    for path in override_paths:
        name = os.path.basename(path)
        if name in seen:
            raise SystemExit(f"ERROR: duplicate JAR filename at zip root: {name}")
        try:
            size = os.path.getsize(path)
        except OSError as e:
            raise SystemExit(f"ERROR: cannot stat override JAR {path}: {e}")
        if size <= 0:
            raise SystemExit(f"ERROR: override JAR is empty: {path}")
        problems = validate_jar(
            path, require_fabric=True,
            require_classes=(name == RELICBOUND_NAME))
        if problems:
            raise SystemExit(f"ERROR: invalid override JAR {path}: "
                             + "; ".join(problems))
        try:
            expected_sha512 = hashes_file(path)[2]
        except OSError as e:
            raise SystemExit(f"ERROR: cannot read override JAR {path}: {e}")
        seen.add(name)
        entries.append((path, name, expected_sha512))

    expected_names = {name for _, name, _ in entries}
    expected_sha = {name: digest for _, name, digest in entries}
    expected_sha_by_name = expected_sha

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    tmp = f"{OUT}.tmp.{os.getpid()}"
    try:
        with zipfile.ZipFile(tmp, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for src, name, _ in sorted(entries, key=lambda e: e[1]):
                zf.write(src, arcname=name)

        errors: list[str] = []
        with zipfile.ZipFile(tmp) as zf:
            bad = zf.testzip()
            if bad is not None:
                errors.append(f"outer zip corrupt entry: {bad}")
            jar_infos = [info for info in zf.infolist()
                         if not info.is_dir()
                         and info.filename.lower().endswith(".jar")]
            jar_names = [info.filename for info in jar_infos]
            if len(jar_infos) != len(entries):
                errors.append(f"expected {len(entries)} JARs, got {len(jar_infos)}")
            if len(jar_names) != len(set(jar_names)):
                errors.append("duplicate JAR entries in zip")
            missing = sorted(expected_names - set(jar_names))
            extra = sorted(set(jar_names) - expected_names)
            if missing:
                errors.append("missing JAR entries: " + ", ".join(missing))
            if extra:
                errors.append("unexpected JAR entries: " + ", ".join(extra))
            for info in sorted(jar_infos, key=lambda i: i.filename):
                name = info.filename
                if info.file_size <= 0:
                    errors.append(f"{name}: zero-sized entry")
                try:
                    data = zf.read(info)
                except Exception as e:  # noqa: BLE001
                    errors.append(f"{name}: cannot read: {type(e).__name__}: {e}")
                    continue
                if len(data) <= 0:
                    errors.append(f"{name}: empty payload")
                    continue
                if len(data) != info.file_size:
                    errors.append(f"{name}: payload size {len(data)} != "
                                  f"{info.file_size}")
                actual_sha = hashlib.sha512(data).hexdigest()
                expected = expected_sha_by_name.get(name)
                if expected is None:
                    errors.append(f"{name}: unexpected JAR entry")
                elif actual_sha != expected:
                    errors.append(f"{name}: SHA-512 mismatch "
                                  f"(got {actual_sha}, want {expected})")
                for problem in validate_jar(
                        io.BytesIO(data), require_fabric=True,
                        require_classes=False):
                    errors.append(f"{name}: {problem}")
        if errors:
            for err in errors:
                print(f"ERROR: {err}", file=sys.stderr)
            raise SystemExit(
                f"ERROR: built client zip failed verification "
                f"({len(errors)} problem(s))")
        os.replace(tmp, OUT)
    finally:
        if os.path.exists(tmp):
            unlink_quiet(tmp)

    modrinth_count = len(mods)
    override_count = len(entries) - modrinth_count
    print(f"Wrote {OUT}")
    print(f"  {len(entries)} client JARs "
          f"({modrinth_count} Modrinth client-compatible + "
          f"{override_count} override)")
    print(f"  size {os.path.getsize(OUT)} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())

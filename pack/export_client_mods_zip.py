#!/usr/bin/env python3
"""Build the flat client-mods zip for Lunar / manual Fabric installs.

Reads ``pack/extracted/modrinth.index.json``, reuses (or downloads) every
client ``mods/*.jar`` in ``pack/cache/verify/`` after verifying its SHA-512,
adds the Relicbound override JAR, and writes
``dist/PESU-MC-S4-26.2-client-mods.zip`` with all 78 JARs at the zip root so
Lunar Fabric players can drop them straight into ``mods/``.

Usage: python3 pack/export_client_mods_zip.py
Exit code 0 = zip written and verified.
"""
from __future__ import annotations

import hashlib
import json
import os
import sys
import urllib.request
import zipfile

PACK = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(PACK)
INDEX = os.path.join(PACK, "extracted", "modrinth.index.json")
CACHE = os.path.join(PACK, "cache", "verify")
OVERRIDE_MODS = os.path.join(PACK, "extracted", "overrides", "mods")
OUT = os.path.join(ROOT, "dist", "PESU-MC-S4-26.2-client-mods.zip")
UA = "pesu-mc-pack-export/1.0 (packaging; contact: pack maintainer)"


def sha512(path: str) -> str:
    h = hashlib.sha512()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def cache_path(entry) -> str:
    return os.path.join(CACHE, entry["path"].replace("/", "__"))


def fetch(entry) -> str:
    """Return a verified cache path for one index entry, downloading if needed."""
    expected = (entry.get("hashes") or {}).get("sha512")
    out = cache_path(entry)
    if os.path.isfile(out) and expected:
        if sha512(out) == expected:
            return out
        print(f"  stale cache, re-downloading {entry['path']}", flush=True)
        os.unlink(out)
    if not expected:
        raise SystemExit(f"ERROR: {entry['path']} has no SHA-512 in modrinth.index.json")
    os.makedirs(CACHE, exist_ok=True)
    url = entry["downloads"][0]
    print(f"  get {entry['path']}", flush=True)
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=120) as r, open(out, "wb") as f:
        for chunk in iter(lambda: r.read(1 << 20), b""):
            f.write(chunk)
    actual = sha512(out)
    if actual != expected:
        os.unlink(out)
        raise SystemExit(
            f"ERROR: {entry['path']} SHA-512 mismatch (got {actual}, want {expected})")
    return out


def main() -> int:
    index = json.load(open(INDEX))
    mods = [f for f in index["files"]
            if f["path"].startswith("mods/") and f["path"].endswith(".jar")]
    if not mods:
        raise SystemExit("ERROR: no mods/*.jar entries in modrinth.index.json")

    entries: list[tuple[str, str]] = []
    seen: set[str] = set()
    for entry in mods:
        src = fetch(entry)
        name = os.path.basename(entry["path"])
        if name in seen:
            raise SystemExit(f"ERROR: duplicate JAR filename at zip root: {name}")
        seen.add(name)
        entries.append((src, name))

    relicbound = os.path.join(OVERRIDE_MODS, "relicbound-1.0.0.jar")
    if not os.path.isfile(relicbound):
        raise SystemExit(f"ERROR: missing Relicbound override JAR: {relicbound}")
    if "relicbound-1.0.0.jar" in seen:
        raise SystemExit("ERROR: modrinth.index.json already ships relicbound-1.0.0.jar")
    entries.append((relicbound, "relicbound-1.0.0.jar"))
    seen.add("relicbound-1.0.0.jar")

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    tmp = OUT + ".tmp"
    with zipfile.ZipFile(tmp, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for src, name in sorted(entries, key=lambda e: e[1]):
            zf.write(src, arcname=name)

    with zipfile.ZipFile(tmp) as zf:
        jars = [n for n in zf.namelist() if n.lower().endswith(".jar")]
        if len(jars) != 78:
            os.unlink(tmp)
            raise SystemExit(f"ERROR: expected 78 JARs, got {len(jars)}")
        bad = zf.testzip()
        if bad is not None:
            os.unlink(tmp)
            raise SystemExit(f"ERROR: corrupt zip entry: {bad}")
    os.replace(tmp, OUT)

    print(f"Wrote {OUT}")
    print(f"  {len(entries)} client JARs (77 Modrinth mods + relicbound-1.0.0.jar)")
    print(f"  size {os.path.getsize(OUT)} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())

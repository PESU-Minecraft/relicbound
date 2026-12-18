#!/usr/bin/env python3
"""Stamp a Minecraft 26.2 server entry into the PESU MC S4 client pack.

Usage:
    python3 tools/set-pack-server.py "<Server Name>" "<host[:port]>" \
        [--dry-run] [--no-repack] [--no-sync-dist] [--allow-placeholder] \
        [--out-dat <path>]

What it writes:
    * If ``pack/extracted/`` is missing (fresh git clone; the directory is
      git-ignored), it is extracted automatically from the tracked
      ``dist/<mrpack>`` (or ``pack/<mrpack>`` as fallback) first.
    * ``pack/extracted/overrides/servers.dat`` (or ``--out-dat``) as **raw,
      uncompressed NBT** -- the first two bytes are ``0a 00`` (TAG_Compound
      with a zero-length root name), never gzip ``1f 8b``.
    * Unless ``--dry-run`` or ``--no-repack`` is given, a clean ``.mrpack``
      repacked from ``pack/extracted/`` into ``pack/``, then synced atomically
      to ``dist/`` as well (skip the dist copy with ``--no-sync-dist``).

Minecraft 26.2's ``ServerList.load()`` does::

    CompoundTag root = NbtIo.read(gameDirectory.resolve("servers.dat"));
    root.getListOrEmpty("servers").compoundStream()
        .forEach(tag -> add(ServerData.read(tag), false));

``ServerData.read`` reads ``name`` (String) and ``ip`` (String). The
``acceptTextures`` byte is kept for compatibility with the 26.2 client list
format even though the current reader ignores unknown/redundant tags.

The tool is intentionally dependency-free (stdlib only) and never touches
``server/``, the live server, or any client allowlist file.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import shutil
import struct
import sys
import tempfile
import zipfile
from pathlib import Path, PurePosixPath

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_EXTRACTED = REPO_ROOT / "pack" / "extracted"
DEFAULT_DAT = DEFAULT_EXTRACTED / "overrides" / "servers.dat"
DEFAULT_MRPACK_DIR = REPO_ROOT / "pack"
DEFAULT_DIST_DIR = REPO_ROOT / "dist"
FALLBACK_MRPACK_NAME = "PESU-MC-S4-26.2.mrpack"

TAG_END = 0x00
TAG_BYTE = 0x01
TAG_STRING = 0x08
TAG_LIST = 0x09
TAG_COMPOUND = 0x0A

MAX_JAVA_UTF_BYTES = 0xFFFF


def java_modified_utf8(value: str) -> bytes:
    """Encode a Python str exactly like Java's DataOutput.writeUTF.

    NBT strings are Java modified UTF-8: UTF-16 code units are encoded
    separately, U+0000 is C0 80, and supplementary characters become a
    surrogate pair (two 3-byte sequences), not a 4-byte UTF-8 sequence.
    ASCII -- all server names/addresses in practice -- is identical.
    """
    out = bytearray()
    raw = value.encode("utf-16-be", "surrogatepass")
    for i in range(0, len(raw), 2):
        code = (raw[i] << 8) | raw[i + 1]
        if 0x0001 <= code <= 0x007F:
            out.append(code)
        elif code == 0x0000 or 0x0080 <= code <= 0x07FF:
            out.append(0xC0 | (code >> 6))
            out.append(0x80 | (code & 0x3F))
        elif 0x0800 <= code <= 0xFFFF:
            out.append(0xE0 | (code >> 12))
            out.append(0x80 | ((code >> 6) & 0x3F))
            out.append(0x80 | (code & 0x3F))
        else:  # pragma: no cover - str cannot contain > U+FFFF here
            raise ValueError("invalid UTF-16 code unit: %r" % code)
    return bytes(out)


def write_utf(value: str) -> bytes:
    data = java_modified_utf8(value)
    if len(data) > MAX_JAVA_UTF_BYTES:
        raise ValueError(
            "NBT string is %d bytes; Minecraft's DataOutput.writeUTF limit is %d"
            % (len(data), MAX_JAVA_UTF_BYTES)
        )
    return struct.pack(">H", len(data)) + data


def named_tag(tag_type: int, name: str, payload: bytes = b"") -> bytes:
    return bytes([tag_type]) + write_utf(name) + payload


def address_host(address: str) -> str:
    """Return the lower-cased host part of a host[:port] or [ipv6]:port."""
    host = address.strip().lower()
    if host.startswith("["):
        end = host.find("]")
        if end != -1:
            return host[1:end]
    if host.count(":") == 1:
        return host.rsplit(":", 1)[0]
    return host


def is_placeholder_address(address: str) -> bool:
    """True for reserved .invalid hosts such as play.example.invalid."""
    host = address_host(address).rstrip(".")
    return host == "play.example.invalid" or host == "invalid" or host.endswith(".invalid")


def build_servers_dat(server_name: str, address: str, *,
                      allow_placeholder: bool = False) -> bytes:
    """Return the exact raw NBT bytes for a one-entry 26.2 servers.dat."""
    if not server_name:
        raise ValueError("server name must not be empty")
    if not address:
        raise ValueError("server address must not be empty")
    if any(ch in server_name for ch in "\x00\r\n"):
        raise ValueError("server name must not contain NUL/CR/LF")
    if any(ch in address for ch in "\x00\r\n\t "):
        raise ValueError("server address must not contain whitespace/control characters")
    if "/" in address:
        raise ValueError("server address must be host[:port], not a URL/path")
    if not allow_placeholder and is_placeholder_address(address):
        raise ValueError(
            "placeholder server address %r is not allowed (.invalid); "
            "pass --allow-placeholder to override" % address
        )

    out = bytearray()
    # Root TAG_Compound with empty name (Java writes 0a 00 00).
    out += bytes([TAG_COMPOUND]) + write_utf("")
    # servers: ListTag<CompoundTag>, one entry. List elements do not repeat the
    # element type byte: the list header's TAG_COMPOUND declares it, then the
    # compound payload is written directly (named tags + TAG_End).
    out += named_tag(TAG_LIST, "servers", bytes([TAG_COMPOUND]) + struct.pack(">i", 1))
    out += named_tag(TAG_STRING, "name", write_utf(server_name))
    out += named_tag(TAG_STRING, "ip", write_utf(address))
    out += named_tag(TAG_BYTE, "acceptTextures", b"\x01")
    out += bytes([TAG_END])  # end entry compound
    out += bytes([TAG_END])  # end root compound
    return bytes(out)


def find_mrpack_name() -> str:
    """Match the shipped pack's basename, falling back to the S4 name."""
    for directory in (DEFAULT_DIST_DIR, DEFAULT_MRPACK_DIR):
        preferred = directory / FALLBACK_MRPACK_NAME
        if preferred.is_file():
            return preferred.name
        candidates = sorted(directory.glob("*.mrpack"))
        if candidates:
            return candidates[0].name
    return FALLBACK_MRPACK_NAME


def find_extracted_source(mrpack_name: str) -> Path | None:
    """Find the tracked .mrpack to seed pack/extracted/: dist first, then pack."""
    for candidate in (DEFAULT_DIST_DIR / mrpack_name,
                      DEFAULT_MRPACK_DIR / mrpack_name):
        if candidate.is_file():
            return candidate
    return None


def extracted_is_ready() -> bool:
    return (
        DEFAULT_EXTRACTED.is_dir()
        and (DEFAULT_EXTRACTED / "modrinth.index.json").is_file()
        and (DEFAULT_EXTRACTED / "overrides").is_dir()
    )


def extract_mrpack(source: Path, destination: Path) -> None:
    """Safely extract a tracked .mrpack into destination (atomically)."""
    destination.parent.mkdir(parents=True, exist_ok=True)
    tmp_dir = Path(tempfile.mkdtemp(prefix=".extracted.", dir=str(destination.parent)))
    try:
        tmp_root = tmp_dir.resolve()
        with zipfile.ZipFile(source) as zf:
            for info in zf.infolist():
                rel = PurePosixPath(info.filename)
                if not rel.parts:
                    continue
                if rel.is_absolute() or any(part == ".." for part in rel.parts):
                    raise ValueError("unsafe path in mrpack: %r" % info.filename)
                target = tmp_dir.joinpath(*rel.parts)
                resolved = target.resolve()
                if os.path.commonpath([str(tmp_root), str(resolved)]) != str(tmp_root):
                    raise ValueError("path escapes extraction dir: %r" % info.filename)
                if info.is_dir():
                    target.mkdir(parents=True, exist_ok=True)
                    continue
                target.parent.mkdir(parents=True, exist_ok=True)
                with zf.open(info) as src, open(target, "wb") as dst:
                    shutil.copyfileobj(src, dst)
        if not (tmp_dir / "modrinth.index.json").is_file() or not (tmp_dir / "overrides").is_dir():
            raise ValueError("%s is not a valid .mrpack (missing index or overrides)" % source)
        os.replace(tmp_dir, destination)
    finally:
        if tmp_dir.exists():
            shutil.rmtree(tmp_dir, ignore_errors=True)


def ensure_extracted(mrpack_name: str) -> Path:
    """Extract pack/extracted/ from the tracked .mrpack when absent."""
    if extracted_is_ready():
        return DEFAULT_EXTRACTED
    if DEFAULT_EXTRACTED.exists():
        raise FileNotFoundError(
            "%s exists but is incomplete (missing modrinth.index.json or overrides); "
            "remove it and retry" % DEFAULT_EXTRACTED
        )
    source = find_extracted_source(mrpack_name)
    if source is None:
        raise FileNotFoundError(
            "pack/extracted/ is missing and no .mrpack was found in dist/ or pack/"
        )
    extract_mrpack(source, DEFAULT_EXTRACTED)
    return DEFAULT_EXTRACTED


def repack_mrpack(destination: Path, overlay_dat: bytes | None = None) -> None:
    """Repack ``pack/extracted/`` into ``destination`` with the mrpack layout.

    Layout matches ``dist/PESU-MC-S4-26.2.mrpack``: ``modrinth.index.json`` at
    the archive root, then every file under ``overrides/``. If ``overlay_dat``
    is supplied it replaces ``overrides/servers.dat`` without mutating the
    extracted work tree (used when ``--out-dat`` points outside the pack).
    """
    extracted = DEFAULT_EXTRACTED
    index = extracted / "modrinth.index.json"
    overrides = extracted / "overrides"
    if not index.is_file():
        raise FileNotFoundError("missing %s" % index)
    if not overrides.is_dir():
        raise FileNotFoundError("missing %s" % overrides)

    destination.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(
        prefix=destination.name + ".", suffix=".tmp", dir=str(destination.parent)
    )
    os.close(fd)
    tmp_path = Path(tmp_name)
    try:
        with zipfile.ZipFile(tmp_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
            zf.write(index, "modrinth.index.json")
            skipped_dat = overlay_dat is not None
            for path in sorted(overrides.rglob("*")):
                if not path.is_file():
                    continue
                rel = path.relative_to(extracted).as_posix()
                if skipped_dat and rel == "overrides/servers.dat":
                    continue
                zf.write(path, rel)
            if overlay_dat is not None:
                zf.writestr("overrides/servers.dat", overlay_dat)
        os.replace(tmp_path, destination)
    finally:
        if tmp_path.exists():
            tmp_path.unlink()


def atomic_write(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=path.name + ".", suffix=".tmp", dir=str(path.parent))
    try:
        with os.fdopen(fd, "wb") as fh:
            fh.write(data)
            fh.flush()
            os.fsync(fh.fileno())
        os.replace(tmp_name, path)
    finally:
        try:
            os.unlink(tmp_name)
        except FileNotFoundError:
            pass


def sync_file_atomic(source: Path, destination: Path) -> None:
    """Atomically copy source over destination (temp file + os.replace)."""
    destination.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(
        prefix=destination.name + ".", suffix=".tmp", dir=str(destination.parent)
    )
    try:
        with open(source, "rb") as src, os.fdopen(fd, "wb") as dst:
            shutil.copyfileobj(src, dst)
            dst.flush()
            os.fsync(dst.fileno())
        os.replace(tmp_name, destination)
    finally:
        try:
            os.unlink(tmp_name)
        except FileNotFoundError:
            pass


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        prog="set-pack-server.py",
        description="Write a raw-NBT Minecraft 26.2 servers.dat and repack the S4 .mrpack.",
    )
    parser.add_argument("name", help='server list name, e.g. "PESU MC S4"')
    parser.add_argument("address", help='server address, e.g. "play.example.org:25565"')
    parser.add_argument("--dry-run", action="store_true", help="show what would change; write nothing")
    parser.add_argument("--no-repack", action="store_true", help="write servers.dat only; do not rebuild the .mrpack")
    parser.add_argument(
        "--no-sync-dist",
        action="store_true",
        help="repack pack/<mrpack> only; do not sync dist/<mrpack>",
    )
    parser.add_argument(
        "--allow-placeholder",
        action="store_true",
        help="allow reserved placeholder addresses such as play.example.invalid",
    )
    parser.add_argument("--out-dat", type=Path, help="servers.dat output path (default: pack/extracted/overrides/servers.dat)")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(sys.argv[1:] if argv is None else argv)
    dat_path = (args.out_dat or DEFAULT_DAT).expanduser()
    if not dat_path.is_absolute():
        dat_path = (Path.cwd() / dat_path).resolve()

    try:
        dat = build_servers_dat(args.name, args.address,
                                allow_placeholder=args.allow_placeholder)
    except ValueError as exc:
        print("error: %s" % exc, file=sys.stderr)
        return 2

    mrpack_name = find_mrpack_name()
    mrpack_path = (DEFAULT_MRPACK_DIR / mrpack_name).resolve()
    dist_mrpack_path = (DEFAULT_DIST_DIR / mrpack_name).resolve()
    digest = hashlib.sha256(dat).hexdigest()
    magic = dat[:2]

    extracted_ok = extracted_is_ready()
    needs_extracted = (
        not extracted_ok
        and (not args.no_repack or dat_path == DEFAULT_DAT.resolve())
    )
    extract_source = find_extracted_source(mrpack_name) if needs_extracted else None
    if needs_extracted and extract_source is None:
        print(
            "error: pack/extracted/ is missing and no .mrpack was found in dist/ or pack/",
            file=sys.stderr,
        )
        return 4

    print("PESU MC S4 server-address stamper")
    print("  name     : %s" % args.name)
    print("  address  : %s" % args.address)
    print("  servers.dat: %s" % dat_path)
    print("  bytes    : %d" % len(dat))
    print("  magic    : %s (raw uncompressed NBT)" % magic.hex(" "))
    print("  sha256   : %s" % digest)
    if magic != b"\x0a\x00":
        print("error: internal NBT writer produced a non-0a00 header", file=sys.stderr)
        return 3

    if args.dry_run:
        if needs_extracted:
            print("  extracted: %s (would extract from %s)" % (DEFAULT_EXTRACTED, extract_source))
        elif extracted_ok:
            print("  extracted: %s (exists)" % DEFAULT_EXTRACTED)
        else:
            print("  extracted: skipped (not needed)")
        if args.no_repack:
            print("  mrpack   : skipped (--no-repack)")
            print("  dist sync: skipped (--no-repack)")
        else:
            print("  mrpack   : %s (would repack)" % mrpack_path)
            if args.no_sync_dist:
                print("  dist sync: skipped (--no-sync-dist)")
            else:
                print("  dist sync: %s (would sync)" % dist_mrpack_path)
        print("dry-run: no files written")
        return 0

    if needs_extracted:
        try:
            extract_mrpack(extract_source, DEFAULT_EXTRACTED)
        except Exception as exc:  # noqa: BLE001 - CLI surface
            print("error: extracting %s failed: %s" % (extract_source, exc), file=sys.stderr)
            return 4
        print("extracted: %s (from %s)" % (DEFAULT_EXTRACTED, extract_source))

    atomic_write(dat_path, dat)
    print("wrote    : %s" % dat_path)

    if args.no_repack:
        print("repack   : skipped (--no-repack)")
        return 0

    # If --out-dat points outside the extracted overrides, overlay the new
    # bytes into the archive without rewriting the protected extracted file.
    extracted_dat = DEFAULT_DAT.resolve()
    overlay = None if dat_path == extracted_dat else dat
    try:
        repack_mrpack(mrpack_path, overlay_dat=overlay)
    except Exception as exc:  # noqa: BLE001 - CLI surface
        print("error: repack failed: %s" % exc, file=sys.stderr)
        return 4
    print("repacked : %s" % mrpack_path)

    if args.no_sync_dist:
        print("dist sync: skipped (--no-sync-dist)")
        return 0
    try:
        sync_file_atomic(mrpack_path, dist_mrpack_path)
    except Exception as exc:  # noqa: BLE001 - CLI surface
        print("error: dist sync failed: %s" % exc, file=sys.stderr)
        return 4
    print("synced   : %s" % dist_mrpack_path)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

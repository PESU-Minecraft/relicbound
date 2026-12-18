#!/usr/bin/env python3
"""Download every modrinth.index.json file, verify hashes/sizes/JAR integrity,
and verify the packaged client/server artifacts."""
from __future__ import annotations

import argparse
import concurrent.futures
import glob
import hashlib
import io
import json
import os
import re
import sys
import urllib.error
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(ROOT)
INDEX = os.path.join(ROOT, "extracted", "modrinth.index.json")
CACHE = os.path.join(ROOT, "cache", "verify")
OVERRIDES_MODS = os.path.join(ROOT, "extracted", "overrides", "mods")
VERIFICATION = os.path.join(ROOT, "verification.json")
CLIENT_ZIP = os.path.join(REPO, "dist", "PESU-MC-S4-26.2-client-mods.zip")
MRPACK_PACK = os.path.join(ROOT, "PESU-MC-S4-26.2.mrpack")
MRPACK_DIST = os.path.join(REPO, "dist", "PESU-MC-S4-26.2.mrpack")
RELICBOUND_DIST = os.path.join(REPO, "dist", "relicbound-1.0.0.jar")
RELICBOUND_BUILD = os.path.join(REPO, "build", "libs", "relicbound-1.0.0.jar")
SERVER_DIR = os.path.join(REPO, "server")
SERVER_MODS = os.path.join(SERVER_DIR, "mods")
MODS_MANIFEST = os.path.join(SERVER_DIR, "mods-manifest.tsv")
CLIENT_ALLOWLIST_TSV = os.path.join(SERVER_DIR, "client-allowlist-sha256.tsv")
RELICBOUND_CONFIG = os.path.join(SERVER_DIR, "config", "relicbound.json")
SERVER_PROPERTIES = os.path.join(SERVER_DIR, "server.properties")
UA = "pesu-mc-pack-verifier/1.0 (packaging; contact: pack maintainer)"
BUILTIN_MOD_IDS = {
    "minecraft",
    "java",
    "fabric",
    "fabric-api",
    "fabricloader",
    "fabric-loader",
    "mixinextras",
    "relicbound",
}


def unlink_quiet(path: str) -> None:
    try:
        os.unlink(path)
    except OSError:
        pass


def sha512_file(path: str) -> str:
    h = hashlib.sha512()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def file_hashes(path: str) -> tuple[int, str, str]:
    h1 = hashlib.sha1()
    h512 = hashlib.sha512()
    size = 0
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h1.update(chunk)
            h512.update(chunk)
            size += len(chunk)
    return size, h1.hexdigest(), h512.hexdigest()


def zip_problems(path: str, *, require_fabric: bool = False,
                 require_class: bool = False) -> list[str]:
    problems: list[str] = []
    try:
        with zipfile.ZipFile(path) as zf:
            bad = zf.testzip()
            if bad is not None:
                problems.append(f"jar-testzip:{bad}")
            names = zf.namelist()
            if require_fabric and "fabric.mod.json" not in names:
                problems.append("missing-fabric.mod.json")
            if require_class and not any(n.endswith(".class") for n in names):
                problems.append("missing-.class")
    except Exception as e:  # noqa: BLE001
        problems.append(f"jar-open:{type(e).__name__}:{e}")
    return problems


def metadata_problems(entry: dict) -> list[str]:
    problems: list[str] = []
    hashes = entry.get("hashes")
    if not isinstance(hashes, dict):
        hashes = {}
    sha512 = hashes.get("sha512")
    if not isinstance(sha512, str) or not sha512:
        problems.append("missing-sha512")
    size = entry.get("fileSize")
    if (not isinstance(size, int) or isinstance(size, bool) or size < 0):
        problems.append("missing-fileSize")
    downloads = entry.get("downloads")
    if (not isinstance(downloads, list) or not downloads
            or not isinstance(downloads[0], str) or not downloads[0]):
        problems.append("missing-downloads")
    return problems


def validate_file(path: str, entry: dict) -> list[str]:
    """Validate an existing downloaded file against its index entry."""
    hashes = entry.get("hashes") or {}
    want512 = hashes.get("sha512")
    want1 = hashes.get("sha1")
    want_size = entry.get("fileSize")
    if not os.path.isfile(path):
        return ["missing"]
    try:
        size, sha1, sha512 = file_hashes(path)
    except OSError as e:
        return [f"read:{type(e).__name__}:{e}"]
    problems: list[str] = []
    if size != want_size:
        problems.append("size")
    if sha512 != want512:
        problems.append("sha512")
    if want1 and sha1 != want1:
        problems.append("sha1")
    if str(entry.get("path", "")).lower().endswith(".jar"):
        problems.extend(zip_problems(path))
    return problems


def download(entry: dict) -> dict:
    path = entry.get("path", "<unknown>")
    downloads = entry.get("downloads")
    url = downloads[0] if isinstance(downloads, list) and downloads else ""
    expected = entry.get("hashes") or {}
    want512 = expected.get("sha512") if isinstance(expected, dict) else None
    want1 = expected.get("sha1") if isinstance(expected, dict) else None
    want_size = entry.get("fileSize")
    rec = {"path": path, "url": url, "expected": expected,
           "expectedSize": want_size, "ok": False}
    pre = metadata_problems(entry)
    if pre:
        rec["problems"] = pre
        rec["error"] = "invalid index metadata: " + ",".join(pre)
        return rec

    os.makedirs(CACHE, exist_ok=True)
    out = os.path.join(CACHE, str(path).replace("/", "__"))
    tmp = f"{out}.tmp.{os.getpid()}"
    try:
        # Never leave a corrupt stale cache file behind.
        if os.path.exists(out):
            stale = validate_file(out, entry)
            if stale:
                unlink_quiet(out)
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
        rec["sha1"] = h1.hexdigest()
        rec["sha512"] = h512.hexdigest()
        rec["size"] = size
        problems: list[str] = []
        if rec["sha1"] != want1 and want1:
            problems.append("sha1")
        if rec["sha512"] != want512:
            problems.append("sha512")
        if size != want_size:
            problems.append("size")
        if str(path).lower().endswith(".jar"):
            problems.extend(zip_problems(tmp))
        rec["problems"] = problems
        if problems:
            rec["error"] = "mismatch: " + ",".join(problems)
            unlink_quiet(tmp)
        else:
            os.replace(tmp, out)
            rec["ok"] = True
    except Exception as e:  # noqa: BLE001
        rec["error"] = f"{type(e).__name__}: {e}"
        rec.setdefault("problems", [])
        unlink_quiet(tmp)
    return rec


def write_json_atomic(path: str, data: dict) -> None:
    tmp = f"{path}.tmp.{os.getpid()}"
    try:
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(data, f, indent=2)
            f.write("\n")
        os.replace(tmp, path)
    finally:
        if os.path.exists(tmp):
            unlink_quiet(tmp)


def client_required_mod_entries(index: dict) -> list[dict]:
    entries = []
    for entry in index.get("files", []):
        if not isinstance(entry, dict):
            continue
        path = str(entry.get("path", ""))
        env = entry.get("env") or {}
        if (path.startswith("mods/") and path.lower().endswith(".jar")
                and env.get("client", "required") != "unsupported"):
            entries.append(entry)
    return entries


def override_jar_paths() -> list[str]:
    return sorted(p for p in glob.glob(os.path.join(OVERRIDES_MODS, "*.jar"))
                  if os.path.isfile(p))


def build_expected_client_artifacts(index: dict) -> tuple[dict, list[str]]:
    artifacts: dict[str, dict] = {}
    errors: list[str] = []
    for entry in client_required_mod_entries(index):
        path = str(entry["path"])
        name = os.path.basename(path)
        want = (entry.get("hashes") or {}).get("sha512")
        if not isinstance(want, str) or not want:
            errors.append(f"{path}: missing hashes.sha512")
            continue
        if name in artifacts:
            errors.append(f"duplicate client JAR name: {name}")
            continue
        artifacts[name] = {
            "sha512": want,
            "source": os.path.join(CACHE, path.replace("/", "__")),
            "origin": "index",
        }
    for jar in override_jar_paths():
        name = os.path.basename(jar)
        if name in artifacts:
            errors.append(f"duplicate client JAR name: {name}")
            continue
        try:
            artifacts[name] = {
                "sha512": sha512_file(jar),
                "source": jar,
                "origin": "override",
            }
        except OSError as e:
            errors.append(f"{jar}: unreadable: {type(e).__name__}: {e}")
    return artifacts, errors


def check_override_mods() -> dict:
    jars = override_jar_paths()
    errors: list[str] = []
    if not jars:
        errors.append("no override JARs found under overrides/mods")
    relicbound = os.path.join(OVERRIDES_MODS, "relicbound-1.0.0.jar")
    if not os.path.isfile(relicbound):
        errors.append("missing overrides/mods/relicbound-1.0.0.jar")
    for jar in jars:
        name = os.path.basename(jar)
        try:
            size = os.path.getsize(jar)
        except OSError as e:
            errors.append(f"{name}: stat failed: {e}")
            continue
        if size <= 0:
            errors.append(f"{name}: empty file")
            continue
        require_class = name == "relicbound-1.0.0.jar"
        for problem in zip_problems(jar, require_fabric=True,
                                    require_class=require_class):
            errors.append(f"{name}: {problem}")
        try:
            with zipfile.ZipFile(jar) as zf:
                meta = json.loads(zf.read("fabric.mod.json").decode("utf-8-sig"),
                                  strict=False)
                if (not isinstance(meta, dict) or not isinstance(meta.get("id"), str)
                        or not meta.get("id")):
                    errors.append(f"{name}: fabric.mod.json has no valid id")
        except Exception as e:  # noqa: BLE001
            errors.append(f"{name}: invalid fabric.mod.json: {type(e).__name__}: {e}")
    return {
        "name": "override_mods",
        "ok": not errors,
        "detail": f"{len(jars)} override JAR(s) checked",
        "errors": errors,
    }


def check_client_zip(artifacts: dict, build_errors: list[str]) -> dict:
    if not os.path.isfile(CLIENT_ZIP):
        return {
            "name": "dist_client_mods_zip",
            "ok": True,
            "detail": "not present",
            "errors": [],
        }
    errors = list(build_errors)
    found = 0
    try:
        with zipfile.ZipFile(CLIENT_ZIP) as zf:
            outer_bad = zf.testzip()
            if outer_bad is not None:
                errors.append(f"outer zip corrupt entry: {outer_bad}")
            jar_infos = [info for info in zf.infolist()
                         if not info.is_dir() and info.filename.lower().endswith(".jar")]
            found = len(jar_infos)
            jar_names = [info.filename for info in jar_infos]
            actual_names = set(jar_names)
            expected_names = set(artifacts)
            if len(jar_names) != len(actual_names):
                errors.append("duplicate JAR entries in client zip")
            missing = sorted(expected_names - actual_names)
            extra = sorted(actual_names - expected_names)
            if missing:
                errors.append("missing JARs: " + ", ".join(missing))
            if extra:
                errors.append("unexpected JARs: " + ", ".join(extra))
            for info in sorted(jar_infos, key=lambda i: i.filename):
                name = info.filename
                if info.file_size <= 0:
                    errors.append(f"{name}: zero file_size")
                try:
                    data = zf.read(info)
                except Exception as e:  # noqa: BLE001
                    errors.append(f"{name}: unreadable: {type(e).__name__}: {e}")
                    continue
                if len(data) <= 0:
                    errors.append(f"{name}: empty payload")
                    continue
                expected = artifacts.get(name)
                if expected is not None:
                    actual_sha = hashlib.sha512(data).hexdigest()
                    if actual_sha != expected["sha512"]:
                        errors.append(f"{name}: SHA-512 mismatch")
                inner_errors: list[str] = []
                try:
                    with zipfile.ZipFile(io.BytesIO(data)) as inner:
                        bad = inner.testzip()
                        if bad is not None:
                            inner_errors.append(f"inner corrupt entry: {bad}")
                        if "fabric.mod.json" not in inner.namelist():
                            inner_errors.append("missing fabric.mod.json")
                except Exception as e:  # noqa: BLE001
                    inner_errors.append(f"invalid inner JAR: {type(e).__name__}: {e}")
                for problem in inner_errors:
                    errors.append(f"{name}: {problem}")
    except Exception as e:  # noqa: BLE001
        errors.append(f"cannot open client zip: {type(e).__name__}: {e}")
    return {
        "name": "dist_client_mods_zip",
        "ok": not errors,
        "detail": f"{len(artifacts)} expected JAR(s), {found} found",
        "errors": errors,
    }


def servers_dat_problems(data: bytes) -> list[str]:
    problems: list[str] = []
    if not data.startswith(b"\x0a\x00"):
        magic = data[:2].hex(" ") if data else "<empty>"
        problems.append(f"invalid raw NBT magic {magic} (expected 0a 00)")
    if b"pesumc.top" not in data:
        problems.append("missing server host 'pesumc.top'")
    if b"play.example.invalid" in data:
        problems.append("contains placeholder 'play.example.invalid'")
    return problems


def check_mrpack_servers_dat() -> dict:
    errors: list[str] = []
    if not os.path.isfile(MRPACK_DIST):
        errors.append(f"missing {MRPACK_DIST}")
    else:
        try:
            with zipfile.ZipFile(MRPACK_DIST) as zf:
                names = zf.namelist()
                if "overrides/servers.dat" not in names:
                    errors.append("missing overrides/servers.dat in .mrpack")
                else:
                    errors.extend(servers_dat_problems(zf.read("overrides/servers.dat")))
        except Exception as e:  # noqa: BLE001
            errors.append(f"cannot read .mrpack: {type(e).__name__}: {e}")
    return {
        "name": "mrpack_servers_dat",
        "ok": not errors,
        "detail": "overrides/servers.dat inside dist .mrpack",
        "errors": errors,
    }


def check_mrpack_match() -> dict:
    pack_present = os.path.isfile(MRPACK_PACK)
    dist_present = os.path.isfile(MRPACK_DIST)
    errors: list[str] = []
    if not pack_present and not dist_present:
        return {
            "name": "mrpack_match",
            "ok": True,
            "detail": "neither mrpack present",
            "errors": [],
        }
    if pack_present and dist_present:
        try:
            size_pack = os.path.getsize(MRPACK_PACK)
            size_dist = os.path.getsize(MRPACK_DIST)
            hash_pack = sha512_file(MRPACK_PACK)
            hash_dist = sha512_file(MRPACK_DIST)
            if size_pack != size_dist:
                errors.append(f"size differs: {MRPACK_PACK}={size_pack}, "
                              f"{MRPACK_DIST}={size_dist}")
            if hash_pack != hash_dist:
                errors.append(f"SHA-512 differs: {hash_pack} != {hash_dist}")
            detail = (f"both present ({size_pack}/{size_dist} bytes); "
                      f"SHA-512 {'match' if hash_pack == hash_dist else 'differ'}")
        except OSError as e:
            errors.append(f"cannot read mrpack: {type(e).__name__}: {e}")
            detail = "both present, read failed"
        return {"name": "mrpack_match", "ok": not errors,
                "detail": detail, "errors": errors}
    present = MRPACK_PACK if pack_present else MRPACK_DIST
    return {
        "name": "mrpack_match",
        "ok": True,
        "detail": f"only {present} present",
        "errors": [],
    }


def check_server_mods(index: dict) -> dict:
    errors: list[str] = []
    expected: dict[str, dict] = {}
    for entry in index.get("files", []):
        if not isinstance(entry, dict):
            continue
        path = str(entry.get("path", ""))
        env = entry.get("env") or {}
        if not (path.startswith("mods/") and path.lower().endswith(".jar")
                and env.get("server") == "required"):
            continue
        name = os.path.basename(path)
        hashes = entry.get("hashes") or {}
        want512 = hashes.get("sha512")
        if not isinstance(want512, str) or not want512:
            errors.append(f"{path}: missing hashes.sha512")
            continue
        if name in expected:
            errors.append(f"duplicate server-required JAR name: {name}")
            continue
        expected[name] = {
            "sha512": want512,
            "fileSize": entry.get("fileSize"),
            "sha1": hashes.get("sha1"),
        }
    for jar in override_jar_paths():
        name = os.path.basename(jar)
        try:
            size = os.path.getsize(jar)
            sha512 = sha512_file(jar)
        except OSError as e:
            errors.append(f"{jar}: unreadable: {type(e).__name__}: {e}")
            continue
        if name in expected:
            errors.append(f"duplicate server JAR expectation: {name}")
            continue
        expected[name] = {"sha512": sha512, "fileSize": size, "sha1": None}

    checked = 0
    for name, info in sorted(expected.items()):
        path = os.path.join(SERVER_MODS, name)
        if not os.path.isfile(path):
            errors.append(f"missing server/mods/{name}")
            continue
        try:
            size, sha1, sha512 = file_hashes(path)
        except OSError as e:
            errors.append(f"server/mods/{name}: unreadable: {type(e).__name__}: {e}")
            continue
        checked += 1
        if info["fileSize"] is not None and size != info["fileSize"]:
            errors.append(f"server/mods/{name}: size {size} != {info['fileSize']}")
        if sha512 != info["sha512"]:
            errors.append(f"server/mods/{name}: SHA-512 mismatch")
        if info["sha1"] and sha1 != info["sha1"]:
            errors.append(f"server/mods/{name}: SHA-1 mismatch")
        for problem in zip_problems(path):
            errors.append(f"server/mods/{name}: {problem}")
    return {
        "name": "server_mods",
        "ok": not errors,
        "detail": f"{checked}/{len(expected)} required/override JAR(s) checked",
        "errors": errors,
    }


def check_client_mod_ids(artifacts: dict, build_errors: list[str]) -> dict:
    errors = list(build_errors)
    try:
        with open(RELICBOUND_CONFIG, encoding="utf-8") as f:
            config = json.load(f)
        allowed_raw = config.get("allowedModIds")
        if (not isinstance(allowed_raw, list)
                or not all(isinstance(v, str) for v in allowed_raw)):
            raise ValueError("allowedModIds missing or not a list of strings")
        allowed = set(allowed_raw)
    except Exception as e:  # noqa: BLE001
        return {
            "name": "client_mod_ids_allowed",
            "ok": False,
            "detail": "cannot load allowedModIds",
            "errors": [f"server/config/relicbound.json: {type(e).__name__}: {e}"],
        }

    found: dict[str, str] = {}

    def scan_zip(source, origin: str, depth: int, is_root: bool) -> None:
        if depth > 8:
            errors.append(f"{origin}: nested JAR depth exceeded")
            return
        try:
            zf_context = zipfile.ZipFile(source)
        except Exception as e:  # noqa: BLE001
            errors.append(f"{origin}: cannot open JAR: {type(e).__name__}: {e}")
            return
        with zf_context as zf:
            try:
                names = zf.namelist()
            except Exception as e:  # noqa: BLE001
                errors.append(f"{origin}: cannot list JAR: {type(e).__name__}: {e}")
                return
            if "fabric.mod.json" in names:
                try:
                    raw = zf.read("fabric.mod.json")
                    meta = json.loads(raw.decode("utf-8-sig"), strict=False)
                    if not isinstance(meta, dict):
                        raise ValueError("fabric.mod.json is not an object")
                    mod_id = meta.get("id")
                    if not isinstance(mod_id, str) or not mod_id:
                        raise ValueError("fabric.mod.json has no valid id")
                    found.setdefault(mod_id, origin)
                except Exception as e:  # noqa: BLE001
                    errors.append(f"{origin}: invalid fabric.mod.json: "
                                  f"{type(e).__name__}: {e}")
            elif is_root:
                errors.append(f"{origin}: missing fabric.mod.json")
            for name in names:
                if name.startswith("META-INF/jars/") and name.lower().endswith(".jar"):
                    try:
                        nested = zf.read(name)
                    except Exception as e:  # noqa: BLE001
                        errors.append(f"{origin}!{name}: unreadable: "
                                      f"{type(e).__name__}: {e}")
                        continue
                    scan_zip(io.BytesIO(nested), f"{origin}!{name}", depth + 1, False)

    roots_checked = 0
    for name, info in sorted(artifacts.items()):
        source = info["source"]
        if not os.path.isfile(source):
            errors.append(f"{name}: source missing ({source})")
            continue
        try:
            if os.path.getsize(source) <= 0:
                errors.append(f"{name}: source empty ({source})")
                continue
        except OSError as e:
            errors.append(f"{name}: stat failed: {type(e).__name__}: {e}")
            continue
        roots_checked += 1
        scan_zip(source, name, 0, True)

    def is_allowed(mod_id: str) -> bool:
        if mod_id in allowed or mod_id in BUILTIN_MOD_IDS:
            return True
        return mod_id.startswith("fabric-")

    for mod_id in sorted(mid for mid in found if not is_allowed(mid)):
        errors.append(f"disallowed mod id '{mod_id}' (from {found[mod_id]})")
    return {
        "name": "client_mod_ids_allowed",
        "ok": not errors,
        "detail": f"{len(found)} mod id(s) across {roots_checked} client JAR(s) checked",
        "errors": errors,
    }


def check_server_level_type() -> dict:
    try:
        with open(SERVER_PROPERTIES, encoding="utf-8", errors="replace") as f:
            lines = f.readlines()
    except OSError as e:
        return {
            "name": "server_level_type",
            "ok": False,
            "detail": "cannot read server.properties",
            "errors": [f"server/server.properties: {type(e).__name__}: {e}"],
        }
    value = None
    for line in lines:
        stripped = line.strip()
        if not stripped or stripped[0] in "#!":
            continue
        if stripped.startswith("level-type="):
            value = stripped.split("=", 1)[1].strip()
    if value in {"wover\\:normal", "wover:normal"}:
        return {
            "name": "server_level_type",
            "ok": True,
            "detail": f"level-type={value}",
            "errors": [],
        }
    return {
        "name": "server_level_type",
        "ok": False,
        "detail": f"found level-type={value!r}",
        "errors": [
            "server/server.properties must contain level-type=wover\\:normal "
            f"(or wover:normal), found {value!r}"
        ],
    }


def run_artifact_checks(index: dict) -> list[dict]:
    artifacts, build_errors = build_expected_client_artifacts(index)
    return [
        check_override_mods(),
        check_client_zip(artifacts, build_errors),
        check_mrpack_match(),
        check_mrpack_servers_dat(),
        check_server_mods(index),
        check_client_mod_ids(artifacts, build_errors),
        check_server_level_type(),
    ]


def ci_check_mrpack_hash() -> dict:
    errors: list[str] = []
    if not os.path.isfile(MRPACK_PACK):
        errors.append(f"missing {MRPACK_PACK}")
    if not os.path.isfile(MRPACK_DIST):
        errors.append(f"missing {MRPACK_DIST}")
    detail = "pack/ and dist/ .mrpack match"
    if not errors:
        try:
            pack_hash = sha256_file(MRPACK_PACK)
            dist_hash = sha256_file(MRPACK_DIST)
            if pack_hash != dist_hash:
                errors.append(
                    f"SHA-256 differs: pack={pack_hash}, dist={dist_hash}"
                )
                detail = "SHA-256 differs"
            else:
                detail = f"SHA-256 match ({pack_hash})"
        except OSError as e:
            errors.append(f"cannot read .mrpack: {type(e).__name__}: {e}")
            detail = "read failed"
    return {
        "name": "mrpack_sha256_match",
        "ok": not errors,
        "detail": detail,
        "errors": errors,
    }


def ci_check_mrpack_index() -> dict:
    errors: list[str] = []
    total = 0
    mod_jars = 0
    detail = "modrinth.index.json inside dist .mrpack"
    try:
        with zipfile.ZipFile(MRPACK_DIST) as zf:
            raw = zf.read("modrinth.index.json")
        index = json.loads(raw.decode("utf-8"))
        if not isinstance(index, dict):
            raise ValueError("index root is not a JSON object")
        entries = index.get("files")
        if not isinstance(entries, list):
            errors.append("files is missing or not a list")
            entries = []
        total = len(entries)
        for idx, entry in enumerate(entries):
            if not isinstance(entry, dict):
                errors.append(f"entry {idx}: not an object")
                continue
            path = entry.get("path")
            label = path if isinstance(path, str) and path else f"entry {idx}"
            hashes = entry.get("hashes")
            sha512 = hashes.get("sha512") if isinstance(hashes, dict) else None
            if not isinstance(sha512, str) or not sha512:
                errors.append(f"{label}: missing hashes.sha512")
            size = entry.get("fileSize")
            if not isinstance(size, int) or isinstance(size, bool) or size < 0:
                errors.append(f"{label}: missing/invalid fileSize")
            if (isinstance(path, str) and path.startswith("mods/")
                    and path.lower().endswith(".jar")):
                mod_jars += 1
        if mod_jars != 77:
            errors.append(
                f"expected 77 client mods/*.jar entries, found {mod_jars}"
            )
        detail = f"{total} index entries, {mod_jars} mods/*.jar"
    except Exception as e:  # noqa: BLE001
        errors.append(f"cannot read modrinth.index.json: {type(e).__name__}: {e}")
        detail = "invalid index"
    return {
        "name": "mrpack_index",
        "ok": not errors,
        "detail": detail,
        "errors": errors,
    }


def ci_check_mrpack_relicbound() -> dict:
    errors: list[str] = []
    detail = "overrides/mods/relicbound-1.0.0.jar inside dist .mrpack"
    if not os.path.isfile(RELICBOUND_DIST):
        errors.append(f"missing {RELICBOUND_DIST}")
    try:
        with zipfile.ZipFile(MRPACK_DIST) as zf:
            names = zf.namelist()
            if "overrides/mods/relicbound-1.0.0.jar" not in names:
                errors.append("missing overrides/mods/relicbound-1.0.0.jar in .mrpack")
            else:
                data = zf.read("overrides/mods/relicbound-1.0.0.jar")
                try:
                    with zipfile.ZipFile(io.BytesIO(data)) as inner:
                        bad = inner.testzip()
                        if bad is not None:
                            errors.append(f"relicbound JAR corrupt entry: {bad}")
                except Exception as e:  # noqa: BLE001
                    errors.append(
                        f"invalid relicbound JAR: {type(e).__name__}: {e}"
                    )
                if os.path.isfile(RELICBOUND_DIST):
                    try:
                        want = sha256_file(RELICBOUND_DIST)
                        got = hashlib.sha256(data).hexdigest()
                        if got != want:
                            errors.append(
                                f"relicbound SHA-256 mismatch: mrpack={got}, dist={want}"
                            )
                        else:
                            detail = f"zip OK; SHA-256 match ({got})"
                    except OSError as e:
                        errors.append(
                            f"cannot read {RELICBOUND_DIST}: {type(e).__name__}: {e}"
                        )
    except Exception as e:  # noqa: BLE001
        errors.append(f"cannot read dist .mrpack: {type(e).__name__}: {e}")
        detail = "read failed"
    return {
        "name": "mrpack_relicbound_jar",
        "ok": not errors,
        "detail": detail,
        "errors": errors,
    }


def ci_check_server_manifest() -> dict:
    errors: list[str] = []
    detail = "relicbound-1.0.0.jar manifest row"
    try:
        dist_size = os.path.getsize(RELICBOUND_DIST)
        dist_sha512 = sha512_file(RELICBOUND_DIST)
    except OSError as e:
        errors.append(f"cannot read {RELICBOUND_DIST}: {type(e).__name__}: {e}")
        return {
            "name": "server_mods_manifest",
            "ok": False,
            "detail": "dist relicbound JAR unreadable",
            "errors": errors,
        }
    found = 0
    try:
        with open(MODS_MANIFEST, encoding="utf-8") as f:
            for lineno, line in enumerate(f, 1):
                stripped = line.strip()
                if not stripped or stripped.startswith("#"):
                    continue
                cols = line.rstrip("\r\n").split("\t")
                if not cols or cols[0] != "relicbound-1.0.0.jar":
                    continue
                found += 1
                if len(cols) < 3:
                    errors.append(f"line {lineno}: malformed manifest row")
                    continue
                try:
                    size = int(cols[1])
                except ValueError:
                    errors.append(f"line {lineno}: invalid size {cols[1]!r}")
                    continue
                if size != dist_size:
                    errors.append(
                        f"line {lineno}: size {size} != dist size {dist_size}"
                    )
                if cols[2].strip().lower() != dist_sha512:
                    errors.append(f"line {lineno}: SHA-512 mismatch with dist JAR")
    except OSError as e:
        errors.append(
            f"cannot read {MODS_MANIFEST}: {type(e).__name__}: {e}"
        )
    if found == 0:
        errors.append("relicbound-1.0.0.jar not listed in server/mods-manifest.tsv")
    else:
        detail = (
            f"relicbound-1.0.0.jar size={dist_size}, "
            f"{found} manifest row(s) checked"
        )
    return {
        "name": "server_mods_manifest",
        "ok": not errors,
        "detail": detail,
        "errors": errors,
    }


def parse_client_allowlist_tsv() -> tuple[set[str], int, list[str]]:
    """Parse server/client-allowlist-sha256.tsv into (hash set, count, errors)."""
    errors: list[str] = []
    hashes: set[str] = set()
    seen_names: set[str] = set()
    seen_hashes: set[str] = set()
    count = 0
    try:
        with open(CLIENT_ALLOWLIST_TSV, encoding="utf-8") as f:
            for lineno, raw in enumerate(f, 1):
                line = raw.rstrip("\r\n")
                stripped = line.strip()
                if not stripped or stripped.startswith("#"):
                    continue
                cols = line.split("\t")
                if len(cols) != 2:
                    errors.append(
                        f"server/client-allowlist-sha256.tsv:{lineno}: "
                        f"malformed row (expected 2 tab-separated columns, "
                        f"got {len(cols)})"
                    )
                    continue
                name = cols[0].strip()
                digest = cols[1].strip().lower()
                if not name:
                    errors.append(
                        f"server/client-allowlist-sha256.tsv:{lineno}: "
                        "malformed row (empty filename)"
                    )
                    continue
                if not re.fullmatch(r"[0-9a-f]{64}", digest):
                    errors.append(
                        f"server/client-allowlist-sha256.tsv:{lineno}: "
                        f"malformed SHA-256 {cols[1]!r}"
                    )
                    continue
                if name in seen_names:
                    errors.append(
                        f"server/client-allowlist-sha256.tsv:{lineno}: "
                        f"duplicate filename {name}"
                    )
                    continue
                if digest in seen_hashes:
                    errors.append(
                        f"server/client-allowlist-sha256.tsv:{lineno}: "
                        f"duplicate hash {digest}"
                    )
                    continue
                seen_names.add(name)
                seen_hashes.add(digest)
                hashes.add(digest)
                count += 1
    except OSError as e:
        errors.append(
            f"cannot read server/client-allowlist-sha256.tsv: "
            f"{type(e).__name__}: {e}"
        )
    return hashes, count, errors


def ci_check_allowed_jar_hashes() -> dict:
    errors: list[str] = []
    detail = "allowedJarHashes vs client-allowlist-sha256.tsv"
    try:
        relicbound_sha256 = sha256_file(RELICBOUND_DIST)
    except OSError as e:
        relicbound_sha256 = None
        errors.append(f"cannot read {RELICBOUND_DIST}: {type(e).__name__}: {e}")
    tsv_hashes, tsv_count, tsv_errors = parse_client_allowlist_tsv()
    errors.extend(tsv_errors)
    if tsv_count != 78:
        errors.append(
            f"expected 78 rows in client-allowlist-sha256.tsv, "
            f"parsed {tsv_count}"
        )
    try:
        with open(RELICBOUND_CONFIG, encoding="utf-8") as f:
            config = json.load(f)
        allowed = config.get("allowedJarHashes") if isinstance(config, dict) else None
        if (not isinstance(allowed, list)
                or not all(isinstance(v, str) for v in allowed)):
            errors.append("allowedJarHashes missing or not a list of strings")
            detail = "allowedJarHashes invalid; TSV rows=" + str(tsv_count)
        else:
            if len(allowed) != 78:
                errors.append(
                    f"expected 78 allowedJarHashes, found {len(allowed)}"
                )
            seen_allowed: set[str] = set()
            duplicates: set[str] = set()
            for value in allowed:
                if value in seen_allowed:
                    duplicates.add(value)
                seen_allowed.add(value)
            if duplicates:
                errors.append(
                    "duplicate allowedJarHashes entries: "
                    + ", ".join(sorted(duplicates))
                )
            allowed_set = set(allowed)
            if relicbound_sha256 is not None and relicbound_sha256 not in allowed_set:
                errors.append(
                    "allowedJarHashes does not include relicbound SHA-256 "
                    f"{relicbound_sha256}"
                )
            only_in_tsv = tsv_hashes - allowed_set
            only_in_config = allowed_set - tsv_hashes
            if only_in_tsv:
                errors.append(
                    "hashes in client-allowlist-sha256.tsv missing from "
                    "allowedJarHashes: " + ", ".join(sorted(only_in_tsv))
                )
            if only_in_config:
                errors.append(
                    "hashes in allowedJarHashes missing from "
                    "client-allowlist-sha256.tsv: " + ", ".join(sorted(only_in_config))
                )
            sets_match = allowed_set == tsv_hashes
            detail = (
                f"{len(allowed)} allowedJarHashes, {tsv_count} TSV rows; "
                f"hash sets {'match' if sets_match else 'differ'}; "
                + ("relicbound included"
                   if relicbound_sha256 in allowed_set
                   else "relicbound missing")
            )
    except Exception as e:  # noqa: BLE001
        errors.append(
            f"server/config/relicbound.json: {type(e).__name__}: {e}"
        )
    return {
        "name": "relicbound_allowed_jar_hashes",
        "ok": not errors,
        "detail": detail,
        "errors": errors,
    }


def ci_check_build_jar() -> dict:
    errors: list[str] = []
    detail = "build/libs/relicbound-1.0.0.jar matches dist/relicbound-1.0.0.jar"
    build_exists = os.path.isfile(RELICBOUND_BUILD)
    dist_exists = os.path.isfile(RELICBOUND_DIST)
    if not build_exists:
        errors.append(
            "missing build/libs/relicbound-1.0.0.jar "
            "(run ./gradlew build before --ci)"
        )
    if not dist_exists:
        errors.append("missing dist/relicbound-1.0.0.jar")
    if build_exists and dist_exists:
        try:
            build_size = os.path.getsize(RELICBOUND_BUILD)
            dist_size = os.path.getsize(RELICBOUND_DIST)
            build_sha256 = sha256_file(RELICBOUND_BUILD)
            dist_sha256 = sha256_file(RELICBOUND_DIST)
            build_sha512 = sha512_file(RELICBOUND_BUILD)
            dist_sha512 = sha512_file(RELICBOUND_DIST)
            if build_size != dist_size:
                errors.append(
                    f"size mismatch: build/libs/relicbound-1.0.0.jar={build_size}, "
                    f"dist/relicbound-1.0.0.jar={dist_size}"
                )
            if build_sha256 != dist_sha256:
                errors.append(
                    f"SHA-256 mismatch: build={build_sha256}, dist={dist_sha256}"
                )
            if build_sha512 != dist_sha512:
                errors.append(
                    f"SHA-512 mismatch: build={build_sha512}, dist={dist_sha512}"
                )
            if not errors:
                detail = (
                    f"size={build_size}, SHA-256={build_sha256}, "
                    "SHA-512 match"
                )
        except OSError as e:
            errors.append(f"cannot read relicbound JAR: {type(e).__name__}: {e}")
            detail = "read failed"
    else:
        detail = "missing JAR(s)"
    return {
        "name": "build_jar_matches_dist",
        "ok": not errors,
        "detail": detail,
        "errors": errors,
    }


def run_ci_checks() -> list[dict]:
    return [
        ci_check_mrpack_hash(),
        ci_check_mrpack_index(),
        ci_check_mrpack_relicbound(),
        check_mrpack_servers_dat(),
        ci_check_server_manifest(),
        ci_check_allowed_jar_hashes(),
        ci_check_build_jar(),
        check_server_level_type(),
    ]


def run_ci() -> int:
    checks = run_ci_checks()
    for check in checks:
        print(("PASS " if check["ok"] else "FAIL ") + "CHECK "
              + check["name"] + f"  ({check['detail']})", flush=True)
        for err in check.get("errors", [])[:20]:
            print(f"    - {err}", flush=True)
        if len(check.get("errors", [])) > 20:
            print(f"    - ... and {len(check['errors']) - 20} more", flush=True)
    passed = sum(1 for c in checks if c["ok"])
    failed = len(checks) - passed
    print(f"\n{passed}/{len(checks)} offline CI checks passed, "
          f"{failed} failed", flush=True)
    return 0 if failed == 0 else 1


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--ci",
        action="store_true",
        help="verify tracked pack/server artifacts offline (no downloads)",
    )
    args = parser.parse_args(argv)
    if args.ci:
        return run_ci()
    os.makedirs(CACHE, exist_ok=True)
    with open(INDEX, encoding="utf-8") as f:
        index = json.load(f)
    entries = index.get("files")
    if not isinstance(entries, list):
        raise SystemExit("ERROR: modrinth.index.json has no files list")

    metadata_failures: list[tuple[str, list[str]]] = []
    seen_paths: set[str] = set()
    for idx, entry in enumerate(entries):
        if not isinstance(entry, dict):
            metadata_failures.append((f"<entry {idx}>", ["invalid-entry"]))
            continue
        path = entry.get("path")
        problems = metadata_problems(entry)
        if not isinstance(path, str) or not path:
            problems.append("missing-path")
            label = f"<entry {idx}>"
        else:
            label = path
            if path in seen_paths:
                problems.append("duplicate-path")
            seen_paths.add(path)
        if problems:
            metadata_failures.append((label, problems))

    if metadata_failures:
        print("FAIL invalid modrinth.index.json metadata; aborting before download:",
              flush=True)
        failure_map: dict[str, list[str]] = {}
        for label, problems in metadata_failures:
            failure_map.setdefault(label, []).extend(problems)
            print(f"FAIL {label}  -> invalid index metadata: {','.join(problems)}",
                  flush=True)
        results = []
        for idx, entry in enumerate(entries):
            if isinstance(entry, dict) and isinstance(entry.get("path"), str):
                label = entry["path"]
            else:
                label = f"<entry {idx}>"
            problems = failure_map.get(label)
            if problems is None:
                problems = ["aborted-invalid-index-metadata"]
            else:
                problems = list(dict.fromkeys(problems))
            rec = {
                "path": label,
                "ok": False,
                "problems": problems,
                "error": "invalid index metadata: " + ",".join(problems),
            }
            results.append(rec)
        results.sort(key=lambda r: str(r["path"]))
        summary = {
            "indexVersion": index.get("versionId"),
            "total": len(results),
            "passed": 0,
            "failed": len(results),
            "results": results,
            "checks": [],
            "checksPassed": 0,
            "checksFailed": 0,
            "ok": False,
        }
        write_json_atomic(VERIFICATION, summary)
        print(f"\n0/{len(results)} index files passed, {len(results)} failed "
              "(invalid index metadata)", flush=True)
        return 1

    results = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as ex:
        for rec in ex.map(download, entries):
            results.append(rec)
            print(("PASS " if rec["ok"] else "FAIL ") + str(rec["path"]) +
                  ("" if rec["ok"] else "  -> " + rec.get("error", "?")), flush=True)
    results.sort(key=lambda r: str(r["path"]))

    checks = run_artifact_checks(index)
    for check in checks:
        print(("PASS " if check["ok"] else "FAIL ") + "CHECK " + check["name"] +
              f"  ({check['detail']})", flush=True)
        for err in check.get("errors", [])[:20]:
            print(f"    - {err}", flush=True)
        if len(check.get("errors", [])) > 20:
            print(f"    - ... and {len(check['errors']) - 20} more", flush=True)

    checks_passed = sum(1 for c in checks if c["ok"])
    checks_failed = len(checks) - checks_passed
    failed = sum(1 for r in results if not r["ok"])
    summary = {
        "indexVersion": index.get("versionId"),
        "total": len(results),
        "passed": len(results) - failed,
        "failed": failed,
        "results": results,
        "checks": checks,
        "checksPassed": checks_passed,
        "checksFailed": checks_failed,
        "ok": failed == 0 and checks_failed == 0,
    }
    write_json_atomic(VERIFICATION, summary)
    print(f"\n{summary['passed']}/{summary['total']} index files passed, "
          f"{failed} failed; {checks_passed}/{len(checks)} artifact checks passed, "
          f"{checks_failed} failed", flush=True)
    return 0 if summary["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())

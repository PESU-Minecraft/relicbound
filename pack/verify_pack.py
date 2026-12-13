#!/usr/bin/env python3
"""Download every modrinth.index.json file and verify sha1/sha512/size."""
import concurrent.futures
import hashlib
import json
import os
import sys
import urllib.error
import urllib.request

ROOT = os.path.dirname(os.path.abspath(__file__))
INDEX = os.path.join(ROOT, "extracted", "modrinth.index.json")
CACHE = os.path.join(ROOT, "cache", "verify")
UA = "pesu-mc-pack-verifier/1.0 (packaging; contact: pack maintainer)"
os.makedirs(CACHE, exist_ok=True)


def download(entry):
    path = entry["path"]
    url = entry["downloads"][0]
    out = os.path.join(CACHE, path.replace("/", "__"))
    rec = {"path": path, "url": url, "expected": entry.get("hashes", {}),
           "expectedSize": entry.get("fileSize"), "ok": False}
    try:
        req = urllib.request.Request(url, headers={"User-Agent": UA})
        h1 = hashlib.sha1()
        h512 = hashlib.sha512()
        size = 0
        with urllib.request.urlopen(req, timeout=120) as r, open(out, "wb") as f:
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
        problems = []
        if rec["expected"].get("sha1") and rec["sha1"] != rec["expected"]["sha1"]:
            problems.append("sha1")
        if rec["expected"].get("sha512") and rec["sha512"] != rec["expected"]["sha512"]:
            problems.append("sha512")
        if rec["expectedSize"] is not None and size != rec["expectedSize"]:
            problems.append("size")
        rec["problems"] = problems
        rec["ok"] = not problems
        if not rec["ok"]:
            rec["error"] = "mismatch: " + ",".join(problems)
    except Exception as e:  # noqa: BLE001
        rec["error"] = f"{type(e).__name__}: {e}"
        try:
            os.unlink(out)
        except OSError:
            pass
    return rec


def main():
    index = json.load(open(INDEX))
    entries = index["files"]
    results = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as ex:
        for rec in ex.map(download, entries):
            results.append(rec)
            print(("PASS " if rec["ok"] else "FAIL ") + rec["path"] +
                  ("" if rec["ok"] else "  -> " + rec.get("error", "?")), flush=True)
    results.sort(key=lambda r: r["path"])
    summary = {
        "indexVersion": index.get("versionId"),
        "total": len(results),
        "passed": sum(1 for r in results if r["ok"]),
        "failed": sum(1 for r in results if not r["ok"]),
        "results": results,
    }
    with open(os.path.join(ROOT, "verification.json"), "w") as f:
        json.dump(summary, f, indent=2)
        f.write("\n")
    print(f"\n{summary['passed']}/{summary['total']} passed, {summary['failed']} failed")
    return 0 if summary["failed"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())

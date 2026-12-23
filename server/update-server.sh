#!/bin/sh
# Update ONLY the mods, mod-check hash metadata, and the generated default
# Styled Player List tab style of an existing Relicbound server checkout.
# Safe to run even when the target working tree has local edits: it fetches the
# latest repo commit into Git objects and copies only mod-related files (plus a
# presentation-only styledplayerlist default style when it is still the
# unmodified "Styled Player List" template) into the server folder.
#
# It does NOT touch server.properties, voicechat settings, gameplay configs,
# relic tuning, ops.json, whitelist.json, eula.txt, world/, EasyAuth/ or logs.
# Stop the server before running, then start it again with your own method.
#
# Usage (from a clone of the repo):
#   ./server/update-server.sh
#   ./server/update-server.sh --target /path/to/server-folder
#   ./server/update-server.sh --local        # use the current checkout's HEAD
#   ./server/update-server.sh --dry-run
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
TARGET=$SCRIPT_DIR
SOURCE_REPO=""
REMOTE=origin
BRANCH=main
LOCAL=0
DRY_RUN=0

usage() {
    cat <<'EOF'
Usage: update-server.sh [options]

Updates mods, ModCheck hash metadata and the generated default Styled Player
List tab style ONLY in an existing Relicbound server folder. Leaves all other
server/gameplay settings, configs, world, ops, whitelist and disabled-mod state
untouched. Does not restart the server.

Options:
  --target DIR       Server folder to update (default: folder containing this script).
  --branch NAME      Remote branch to fetch (default: main).
  --remote NAME      Git remote to fetch (default: origin).
  --source DIR       Repo clone to read mod artifacts from (default: this script's repo).
  --local            Use the source repo's current HEAD instead of fetching.
  --dry-run          Show what would change without writing anything.
  -h, --help         Show this help.

Run from a clone of the repo to update its server/ directory, or pass
--target to update a separate live server folder. Stop the server before
running, then restart it with your own launcher/panel.
EOF
}

info() { printf '[update-server] %s\n' "$*"; }
die() { printf '[update-server] ERROR: %s\n' "$*" >&2; exit 1; }

while [ "$#" -gt 0 ]; do
    case "$1" in
        -h|--help) usage; exit 0 ;;
        --target)
            [ "$#" -ge 2 ] || die "--target requires a directory"
            TARGET=$2; shift
            ;;
        --target=*) TARGET=${1#*=} ;;
        --branch)
            [ "$#" -ge 2 ] || die "--branch requires a name"
            BRANCH=$2; shift
            ;;
        --branch=*) BRANCH=${1#*=} ;;
        --remote)
            [ "$#" -ge 2 ] || die "--remote requires a name"
            REMOTE=$2; shift
            ;;
        --remote=*) REMOTE=${1#*=} ;;
        --source)
            [ "$#" -ge 2 ] || die "--source requires a directory"
            SOURCE_REPO=$2; shift
            ;;
        --source=*) SOURCE_REPO=${1#*=} ;;
        --local) LOCAL=1 ;;
        --dry-run) DRY_RUN=1 ;;
        *) usage >&2; die "unknown option: $1" ;;
    esac
    shift
done

command -v git >/dev/null 2>&1 || die "git is required"
command -v python3 >/dev/null 2>&1 || die "python3 is required"

if [ -z "$SOURCE_REPO" ]; then
    SOURCE_REPO=$(git -C "$SCRIPT_DIR" rev-parse --show-toplevel 2>/dev/null) \
        || die "not inside a git clone; pass --source /path/to/repo"
fi
[ -d "$SOURCE_REPO" ] || die "source repo not found: $SOURCE_REPO"
SOURCE_REPO=$(CDPATH= cd -- "$SOURCE_REPO" && pwd)

[ -d "$TARGET" ] || die "target folder not found: $TARGET"
TARGET=$(CDPATH= cd -- "$TARGET" && pwd)
[ -f "$TARGET/config/relicbound.json" ] \
    || die "target does not look like a Relicbound server folder (missing config/relicbound.json): $TARGET"

sha256_file() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    else
        shasum -a 256 "$1" | awk '{print $1}'
    fi
}

if [ "$LOCAL" = 1 ]; then
    COMMIT=$(git -C "$SOURCE_REPO" rev-parse HEAD)
    info "Using local source commit $COMMIT"
else
    git -C "$SOURCE_REPO" fetch --quiet --no-tags "$REMOTE" "$BRANCH" \
        || die "git fetch $REMOTE $BRANCH failed (use --local or check remote/branch)"
    COMMIT=$(git -C "$SOURCE_REPO" rev-parse FETCH_HEAD)
    info "Using $REMOTE/$BRANCH at $COMMIT"
fi

# Locate the project root inside the commit (PESU root or HarelKC nested subtree).
if git -C "$SOURCE_REPO" cat-file -e "${COMMIT}:dist/relicbound-1.0.0.jar" 2>/dev/null; then
    PREFIX=""
elif git -C "$SOURCE_REPO" cat-file -e "${COMMIT}:chaos-protocol-26.2/dist/relicbound-1.0.0.jar" 2>/dev/null; then
    PREFIX="chaos-protocol-26.2/"
else
    PREFIX=$(git -C "$SOURCE_REPO" ls-tree -r --name-only "$COMMIT" \
        | awk '/\/dist\/relicbound-1\.0\.0\.jar$/ { sub(/dist\/relicbound-1\.0\.0\.jar$/, "", $0); print; exit }')
    [ -n "$PREFIX" ] || die "cannot find dist/relicbound-1.0.0.jar in commit $COMMIT"
fi

TMP=$(mktemp -d "${TMPDIR:-/tmp}/relicbound-update.XXXXXX") || die "mktemp failed"
trap 'rm -rf "$TMP"' EXIT INT TERM

fetch_file() {
    rel=$1
    out=$2
    git -C "$SOURCE_REPO" show "${COMMIT}:${PREFIX}${rel}" > "$out" \
        || die "missing ${PREFIX}${rel} in commit $COMMIT"
}

fetch_optional_file() {
    rel=$1
    out=$2
    if git -C "$SOURCE_REPO" cat-file -e "${COMMIT}:${PREFIX}${rel}" 2>/dev/null; then
        git -C "$SOURCE_REPO" show "${COMMIT}:${PREFIX}${rel}" > "$out"
    else
        : > "$out"
    fi
}

fetch_file "dist/relicbound-1.0.0.jar" "$TMP/relicbound.jar"
fetch_file "server/mods-manifest.tsv" "$TMP/mods-manifest.tsv"
fetch_file "server/sync-mods.sh" "$TMP/sync-mods.sh"
fetch_file "server/config/relicbound.json" "$TMP/relicbound.json"
fetch_file "server/client-allowlist-sha256.tsv" "$TMP/client-allowlist-sha256.tsv"
fetch_optional_file "server/config/styledplayerlist/config.json" "$TMP/spl-config.json"
fetch_optional_file "server/config/styledplayerlist/styles/default.json" "$TMP/spl-default.json"

NEW_JAR_SHA=$(sha256_file "$TMP/relicbound.jar")
OLD_JAR_SHA=""
if [ -f "$TARGET/mods/relicbound-1.0.0.jar" ]; then
    OLD_JAR_SHA=$(sha256_file "$TARGET/mods/relicbound-1.0.0.jar")
fi

# Patch ONLY the allowedJarHashes array from the new config; preserve every
# other byte of the live config/relicbound.json (gameplay/relic settings).
python3 - "$TARGET/config/relicbound.json" "$TMP/relicbound.json" "$TMP/relicbound.patched.json" "$NEW_JAR_SHA" <<'PY'
import json
import re
import sys

target_path, remote_path, out_path, new_hash = sys.argv[1:5]
with open(target_path, encoding="utf-8") as f:
    target = f.read()
with open(remote_path, encoding="utf-8") as f:
    remote = f.read()

pattern = re.compile(r'("allowedJarHashes"\s*:\s*\[)(.*?)(\])', re.S)
mt = pattern.search(target)
mr = pattern.search(remote)
if not mt or not mr:
    sys.stderr.write("could not locate allowedJarHashes array in config/relicbound.json\n")
    sys.exit(1)

patched = target[:mt.start(2)] + mr.group(2) + target[mt.end(2):]
try:
    cfg = json.loads(patched)
except Exception as exc:
    sys.stderr.write("patched config/relicbound.json is not valid JSON: %s\n" % exc)
    sys.exit(1)
if new_hash not in cfg.get("allowedJarHashes", []):
    sys.stderr.write("new relicbound hash is not present in upstream allowedJarHashes\n")
    sys.exit(1)
with open(out_path, "w", encoding="utf-8") as f:
    f.write(patched)
PY

info "Jar:        ${OLD_JAR_SHA:-<none>} -> $NEW_JAR_SHA"
info "Target:     $TARGET"
info "Changed:    mods/relicbound-1.0.0.jar, mods-manifest.tsv, client-allowlist-sha256.tsv, sync-mods.sh, config/relicbound.json (allowedJarHashes only), generated styledplayerlist default header (if unmodified)"
info "Untouched:  server.properties, ops.json, whitelist.json, eula.txt, world/, EasyAuth/, mods-disabled/, other configs"

if [ "$DRY_RUN" = 1 ]; then
    info "Dry run complete; no files were written."
    exit 0
fi

DISABLED_LIST="$TMP/disabled.txt"
: > "$DISABLED_LIST"
if [ -d "$TARGET/mods-disabled" ]; then
    for f in "$TARGET"/mods-disabled/*.jar; do
        [ -f "$f" ] || continue
        basename "$f" >> "$DISABLED_LIST"
    done
fi

mkdir -p "$TARGET/mods"
if [ -s "$DISABLED_LIST" ]; then
    # Seed disabled jars back into mods/ before sync so sync-mods verifies them
    # locally instead of downloading a copy only to disable it again below.
    while IFS= read -r name; do
        [ -n "$name" ] || continue
        if [ ! -f "$TARGET/mods/$name" ] && [ -f "$TARGET/mods-disabled/$name" ]; then
            cp "$TARGET/mods-disabled/$name" "$TARGET/mods/$name"
        fi
    done < "$DISABLED_LIST"
fi
cp "$TMP/relicbound.jar" "$TARGET/mods/relicbound-1.0.0.jar"
cp "$TMP/relicbound.patched.json" "$TARGET/config/relicbound.json"
cp "$TMP/mods-manifest.tsv" "$TARGET/mods-manifest.tsv"
cp "$TMP/client-allowlist-sha256.tsv" "$TARGET/client-allowlist-sha256.tsv"
cp "$TMP/sync-mods.sh" "$TARGET/sync-mods.sh"
chmod +x "$TARGET/sync-mods.sh"

# Presentation-only Styled Player List migration: install the shipped config if
# absent, and replace the generated style only while it still advertises the
# mod name. Custom server headers are preserved byte-for-byte.
if [ -s "$TMP/spl-config.json" ]; then
    mkdir -p "$TARGET/config/styledplayerlist/styles"
    if [ ! -f "$TARGET/config/styledplayerlist/config.json" ]; then
        cp "$TMP/spl-config.json" "$TARGET/config/styledplayerlist/config.json"
        info "installed styledplayerlist config.json"
    fi
    if [ -s "$TMP/spl-default.json" ]; then
        if [ ! -f "$TARGET/config/styledplayerlist/styles/default.json" ]; then
            cp "$TMP/spl-default.json" "$TARGET/config/styledplayerlist/styles/default.json"
            info "installed styledplayerlist default style"
        elif grep -q 'Styled Player List' "$TARGET/config/styledplayerlist/styles/default.json"; then
            cp "$TMP/spl-default.json" "$TARGET/config/styledplayerlist/styles/default.json"
            info "replaced generated styledplayerlist default header"
        fi
    fi
fi

info "Installing/verifying server mods via sync-mods.sh..."
(cd "$TARGET" && sh ./sync-mods.sh) || die "sync-mods.sh failed; fix the reported error and re-run update-server.sh"

if [ -s "$DISABLED_LIST" ]; then
    while IFS= read -r name; do
        [ -n "$name" ] || continue
        if [ -f "$TARGET/mods/$name" ]; then
            mkdir -p "$TARGET/mods-disabled"
            mv -f "$TARGET/mods/$name" "$TARGET/mods-disabled/$name"
            info "kept disabled: $name"
        fi
    done < "$DISABLED_LIST"
fi

grep -Fq "$NEW_JAR_SHA" "$TARGET/config/relicbound.json" \
    || die "updated config/relicbound.json does not contain the new jar hash"
info "Mods updated. Settings and world were not changed. Restart the server with your own method."

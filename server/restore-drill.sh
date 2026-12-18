#!/bin/sh
# Relicbound restore drill (POSIX sh).
#
# Verifies a backup archive without touching the live server directory:
#   1. archive exists
#   2. matching .sha256 sidecar (when present) verifies with sha256sum
#   3. tar -tzf integrity check and unsafe-path/link rejection
#   4. extracts into an isolated scratch directory
#   5. server.properties exists and the world directory named by level-name exists
#   6. prints PASS plus a contents summary
#
# Usage:
#   sh server/restore-drill.sh <backup.tar.gz>
#   sh server/restore-drill.sh <backup.tar.gz> --keep
#   sh server/restore-drill.sh <backup.tar.gz> <scratch-dir> [--keep]
#
# With no scratch dir a fresh mktemp -d is used and removed on success unless
# --keep is given. An explicit scratch-dir is never deleted. Exit status is 0
# only when the drill passes.
set -eu
umask 077

usage() {
    echo "Usage: $0 <backup.tar.gz> [scratch-dir] [--keep]" >&2
    echo "       $0 <backup.tar.gz> --keep" >&2
}

ARCHIVE_ARG=""
SCRATCH_ARG=""
KEEP=0
for arg in "$@"; do
    case "$arg" in
        -h|--help)
            usage
            exit 0
            ;;
        --keep)
            KEEP=1
            ;;
        -*)
            echo "ERROR: unknown option: $arg" >&2
            usage
            exit 2
            ;;
        *)
            if [ -z "$ARCHIVE_ARG" ]; then
                ARCHIVE_ARG=$arg
            elif [ -z "$SCRATCH_ARG" ]; then
                SCRATCH_ARG=$arg
            else
                echo "ERROR: unexpected extra argument: $arg" >&2
                usage
                exit 2
            fi
            ;;
    esac
done

if [ -z "$ARCHIVE_ARG" ]; then
    usage
    exit 2
fi
if [ ! -f "$ARCHIVE_ARG" ]; then
    echo "ERROR: backup archive not found: $ARCHIVE_ARG" >&2
    exit 1
fi

ARCHIVE_DIR=$(CDPATH= cd -- "$(dirname -- "$ARCHIVE_ARG")" && pwd)
ARCHIVE_BASE=$(basename "$ARCHIVE_ARG")
ARCHIVE="$ARCHIVE_DIR/$ARCHIVE_BASE"
SIDECAR="$ARCHIVE.sha256"

# 1. Optional SHA-256 sidecar verification (standard "<hash>  <basename>").
if [ -f "$SIDECAR" ]; then
    if ! (CDPATH= cd -- "$ARCHIVE_DIR" && sha256sum -c "$ARCHIVE_BASE.sha256" >/dev/null); then
        echo "ERROR: SHA-256 verification failed for $ARCHIVE (sidecar $SIDECAR)" >&2
        exit 1
    fi
    echo "[restore-drill] SHA-256 sidecar verified: $SIDECAR"
else
    echo "[restore-drill] WARN: no SHA-256 sidecar at $SIDECAR; skipping checksum" >&2
fi

# 2. Archive readability/integrity.
if ! tar -tzf "$ARCHIVE" >/dev/null 2>&1; then
    echo "ERROR: backup archive is not a readable tar.gz: $ARCHIVE" >&2
    exit 1
fi
ENTRY_COUNT=$(tar -tzf "$ARCHIVE" | wc -l | tr -d ' ')
if [ "$ENTRY_COUNT" -eq 0 ]; then
    echo "ERROR: backup archive is empty: $ARCHIVE" >&2
    exit 1
fi

# 3. Reject absolute paths, ".." components, symlinks/hardlinks and special files.
if ! tar -tzf "$ARCHIVE" | awk '
    /^\// { bad = 1 }
    {
        n = split($0, parts, "/")
        for (i = 1; i <= n; i++) {
            if (parts[i] == "..") bad = 1
        }
    }
    END { exit bad ? 1 : 0 }
'; then
    echo "ERROR: archive contains an unsafe path (absolute or ..): $ARCHIVE" >&2
    exit 1
fi
if ! tar -tvzf "$ARCHIVE" | awk '
    {
        c = substr($1, 1, 1)
        if (c != "-" && c != "d") bad = 1
    }
    END { exit bad ? 1 : 0 }
'; then
    echo "ERROR: archive contains a link or special file (only regular files/dirs allowed): $ARCHIVE" >&2
    exit 1
fi

AUTO_SCRATCH=0
if [ -n "$SCRATCH_ARG" ]; then
    SCRATCH=$SCRATCH_ARG
    # An explicit scratch directory is owned by the caller and never removed.
    mkdir -p "$SCRATCH"
else
    SCRATCH=$(mktemp -d "${TMPDIR:-/tmp}/relicbound-restore-drill.XXXXXX")
    AUTO_SCRATCH=1
fi

cleanup() {
    rc=$?
    trap - EXIT HUP INT TERM
    if [ "$AUTO_SCRATCH" -eq 1 ] && [ "$KEEP" -ne 1 ]; then
        rm -rf "$SCRATCH"
    fi
    exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM

echo "[restore-drill] Extracting $ARCHIVE into $SCRATCH"
if ! tar -xzf "$ARCHIVE" -C "$SCRATCH" --no-same-owner --no-same-permissions; then
    echo "ERROR: extraction failed for $ARCHIVE" >&2
    exit 1
fi

if [ ! -f "$SCRATCH/server.properties" ]; then
    echo "ERROR: extracted backup is missing server.properties" >&2
    exit 1
fi
LEVEL_NAME=$(sed -n 's/^level-name=//p' "$SCRATCH/server.properties" | tail -n 1 | tr -d '\r')
[ -n "$LEVEL_NAME" ] || LEVEL_NAME=world
case "$LEVEL_NAME" in
    /*|*..*|*/*)
        echo "ERROR: unsafe or unsupported level-name in server.properties: $LEVEL_NAME" >&2
        exit 1
        ;;
esac
if [ ! -d "$SCRATCH/$LEVEL_NAME" ]; then
    echo "ERROR: world directory '$LEVEL_NAME' from server.properties is missing in backup" >&2
    exit 1
fi

FILE_COUNT=$(find "$SCRATCH" -type f | wc -l | tr -d ' ')
WORLD_FILES=$(find "$SCRATCH/$LEVEL_NAME" -type f | wc -l | tr -d ' ')

echo "[restore-drill] Archive entries: $ENTRY_COUNT; extracted files: $FILE_COUNT; world '$LEVEL_NAME' files: $WORLD_FILES"
if [ -d "$SCRATCH/$LEVEL_NAME/region" ]; then
    echo "[restore-drill]   world region/: present ($(find "$SCRATCH/$LEVEL_NAME/region" -type f | wc -l | tr -d ' ') files)"
fi
if [ -d "$SCRATCH/config" ]; then
    echo "[restore-drill]   config/: present"
else
    echo "[restore-drill]   config/: absent"
fi
if [ -f "$SCRATCH/EasyAuth/easyauth.db" ]; then
    echo "[restore-drill]   EasyAuth/easyauth.db: present"
fi
if [ -f "$SCRATCH/mods/luckperms/luckperms-h2-v2.mv.db" ]; then
    echo "[restore-drill]   mods/luckperms/luckperms-h2-v2.mv.db: present"
fi
if [ "$AUTO_SCRATCH" -eq 1 ] && [ "$KEEP" -eq 1 ]; then
    echo "[restore-drill] Scratch kept at: $SCRATCH"
fi
echo "PASS: restore drill succeeded for $ARCHIVE (world '$LEVEL_NAME')"

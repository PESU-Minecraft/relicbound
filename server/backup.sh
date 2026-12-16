#!/bin/sh
# Relicbound server backup: tar the world + configs, keep the newest 7.
# POSIX sh, cron-friendly. Override BACKUP_DIR or KEEP via environment.
#
# For a consistent backup while the server is running, quiesce it first from
# the console/RCON, then run this script:
#     save-off
#     save-all flush
#     (wait for "Saved the game")
#     <run backup.sh>
#     save-on
# Or simply stop the server before running the backup.
set -eu
umask 077

BASE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
BACKUP_DIR=${BACKUP_DIR:-"$BASE/backups"}
KEEP=${KEEP:-7}
STAMP=$(date -u +%Y%m%dT%H%M%SZ)
LOG="$BACKUP_DIR/backup.log"
LOCK="$BACKUP_DIR/.backup.lock"

case "$KEEP" in
    ''|*[!0-9]*)
        echo "KEEP must be a positive integer (got: $KEEP)" >&2
        exit 2
        ;;
esac
if [ "$KEEP" -lt 1 ]; then
    echo "KEEP must be at least 1 (got: $KEEP)" >&2
    exit 2
fi

mkdir -p "$BACKUP_DIR"

# Atomic-enough lock: mkdir fails if another cron run still holds it. The
# owning PID is recorded so a killed job cannot wedge future backups forever.
acquire_lock() {
    if mkdir "$LOCK" 2>/dev/null; then
        printf '%s\n' "$$" > "$LOCK/pid"
        return 0
    fi

    old_pid=""
    if [ -f "$LOCK/pid" ]; then
        old_pid=$(cat "$LOCK/pid" 2>/dev/null || true)
    fi
    case "$old_pid" in
        ''|*[!0-9]*) old_pid="" ;;
    esac

    if [ -n "$old_pid" ] && kill -0 "$old_pid" 2>/dev/null; then
        return 1
    fi

    # PID is missing or dead: recover the stale lock and retry once.
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) recovering stale backup lock (pid ${old_pid:-unknown})" >> "$LOG"
    rm -f "$LOCK/pid"
    rmdir "$LOCK" 2>/dev/null || true
    if mkdir "$LOCK" 2>/dev/null; then
        printf '%s\n' "$$" > "$LOCK/pid"
        return 0
    fi
    return 1
}

if ! acquire_lock; then
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) another backup is already running; skipping" >> "$LOG"
    exit 0
fi

ARCHIVE="$BACKUP_DIR/relicbound-$STAMP.tar.gz"
TMP="$ARCHIVE.tmp.$$"
cleanup() {
    rm -f "$TMP"
    # The lock directory owns a pid file, so rmdir alone would leak the lock.
    rm -f "$LOCK/pid"
    rmdir "$LOCK" 2>/dev/null || true
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM

# Follow level-name from server.properties (default: world).
LEVEL_NAME=$(sed -n 's/^level-name=//p' "$BASE/server.properties" 2>/dev/null | tail -n 1)
[ -n "$LEVEL_NAME" ] || LEVEL_NAME=world

# Build the item list as positional parameters so names are never word-split.
set --
for item in "$LEVEL_NAME" config server.properties whitelist.json ops.json \
            banned-ips.json banned-players.json usercache.json eula.txt \
            mods-manifest.tsv \
            EasyAuth/easyauth.db mods/luckperms/luckperms-h2-v2.mv.db; do
    if [ -e "$BASE/$item" ]; then
        set -- "$@" "$item"
    fi
done

if [ $# -eq 0 ]; then
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) nothing to back up under $BASE" >> "$LOG"
    exit 1
fi

# Write to a temp file, then rename, so a failed tar never leaves a truncated
# archive that looks like a valid backup.
if ! tar -czf "$TMP" -C "$BASE" "$@"; then
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) tar failed; no archive created" >> "$LOG"
    exit 1
fi
mv "$TMP" "$ARCHIVE"

SIZE=$(wc -c < "$ARCHIVE" | tr -d ' ')
echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) created $ARCHIVE (${SIZE} bytes)" >> "$LOG"

# Rotate: keep the newest $KEEP archives, delete the rest. -1t gives newest
# first and `while IFS= read -r` keeps filenames with spaces intact.
ls -1t "$BACKUP_DIR"/relicbound-*.tar.gz 2>/dev/null | tail -n +$((KEEP + 1)) | while IFS= read -r old; do
    rm -f -- "$old"
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) rotated out $old" >> "$LOG"
done

echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) backup complete" >> "$LOG"

#!/bin/sh
# Relicbound server backup: tar the world + configs, keep the newest 3 by default.
# POSIX sh, cron-friendly. Override SERVER_DIR, BACKUP_DIR, KEEP or MIN_FREE_MB
# via environment.
#
# Disk budget: this is sized for a 100 GB total storage server. The default keeps
# only the newest 3 archives (pair with an 8-12h or daily schedule + an off-host
# copy for real retention). Before archiving, a free-space preflight floor of
# MIN_FREE_MB (default 5120 MB = 5 GB) protects against filling the 100 GB disk:
# if free space is below the floor it first rotates out all but the newest archive,
# re-checks, and skips the backup with a non-zero exit if space is still too low.
#
# RCON is disabled in the shipped server.properties (enable-rcon=false). For a
# consistent backup on a live server, use server/quiesce-backup.sh (systemd
# stop/start, console FIFO save quiesce, or custom hooks), or stop the server
# before running this script.
set -eu
umask 077

BASE=${SERVER_DIR:-$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)}
BACKUP_DIR=${BACKUP_DIR:-"$BASE/backups"}
KEEP=${KEEP:-3}
MIN_FREE_MB=${MIN_FREE_MB:-5120}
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

case "$MIN_FREE_MB" in
    ''|*[!0-9]*)
        echo "MIN_FREE_MB must be a non-negative integer (got: $MIN_FREE_MB)" >&2
        exit 2
        ;;
esac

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
TMP_SHA="$ARCHIVE.sha256.tmp.$$"
TMP_LIST="$BACKUP_DIR/.relicbound-list.$$"
cleanup() {
    rm -f "$TMP" "$TMP_SHA" "$TMP_LIST"
    # The lock directory owns a pid file, so rmdir alone would leak the lock.
    rm -f "$LOCK/pid"
    rmdir "$LOCK" 2>/dev/null || true
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM

log() {
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) $*" >> "$LOG"
}

# Follow level-name from server.properties (default: world).
LEVEL_NAME=$(sed -n 's/^level-name=//p' "$BASE/server.properties" 2>/dev/null | tail -n 1 | tr -d '\r')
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
    log "nothing to back up under $BASE"
    exit 1
fi

# Free-space preflight: never risk filling the 100 GB disk. If we are below the
# floor, first shed old archives down to the newest 1, then re-check.
free_mb() {
    df -Pk "$BACKUP_DIR" | awk 'NR==2 {print int($4/1024)}'
}

# Remove an archive together with its SHA-256 sidecar.
rotate_out() {
    old=$1
    why=$2
    rm -f -- "$old" "$old.sha256"
    log "rotated out $old ($why)"
}

AVAIL_MB=$(free_mb)
if [ "$AVAIL_MB" -lt "$MIN_FREE_MB" ]; then
    log "low disk space: ${AVAIL_MB} MB free < MIN_FREE_MB=${MIN_FREE_MB} MB; rotating old archives down to newest 1"
    ls -1t "$BACKUP_DIR"/relicbound-*.tar.gz 2>/dev/null | tail -n +2 | while IFS= read -r old; do
        rotate_out "$old" "low disk space"
    done
    AVAIL_MB=$(free_mb)
    if [ "$AVAIL_MB" -lt "$MIN_FREE_MB" ]; then
        msg="$(date -u +%Y-%m-%dT%H:%M:%SZ) skipping backup: only ${AVAIL_MB} MB free < MIN_FREE_MB=${MIN_FREE_MB} MB"
        echo "$msg" >> "$LOG"
        echo "$msg" >&2
        exit 1
    fi
fi

# Write to a temp file, then verify and rename, so a failed tar never leaves a
# truncated archive that looks like a valid backup.
if ! tar -czf "$TMP" -C "$BASE" "$@"; then
    log "tar failed; no archive created"
    rm -f "$TMP"
    exit 1
fi

# Verify the temp archive is readable and contains the expected entries before
# publishing it (catches truncated/corrupt tarballs and bad level-name).
if ! tar -tzf "$TMP" >/dev/null 2>&1; then
    rm -f "$TMP"
    msg="$(date -u +%Y-%m-%dT%H:%M:%SZ) backup verification failed: temp archive is unreadable; no archive created"
    echo "$msg" >> "$LOG"
    echo "$msg" >&2
    exit 1
fi
if ! tar -tzf "$TMP" > "$TMP_LIST" 2>/dev/null; then
    rm -f "$TMP" "$TMP_LIST"
    msg="$(date -u +%Y-%m-%dT%H:%M:%SZ) backup verification failed: temp archive is unreadable; no archive created"
    echo "$msg" >> "$LOG"
    echo "$msg" >&2
    exit 1
fi
if ! awk -v world="$LEVEL_NAME" '
    $0 == "server.properties" { props = 1 }
    $0 == world || $0 == world "/" || index($0, world "/") == 1 { worldseen = 1 }
    END { exit !(props && worldseen) }
' "$TMP_LIST"; then
    rm -f "$TMP" "$TMP_LIST"
    msg="$(date -u +%Y-%m-%dT%H:%M:%SZ) backup verification failed: missing server.properties or ${LEVEL_NAME}/ entry; no archive created"
    echo "$msg" >> "$LOG"
    echo "$msg" >&2
    exit 1
fi
rm -f "$TMP_LIST"

mv "$TMP" "$ARCHIVE"

# Publish the SHA-256 sidecar atomically (standard "<hash>  <basename>" format).
if ! HASH=$(sha256sum "$ARCHIVE" | awk '{print $1}'); then
    rm -f "$ARCHIVE" "$TMP_SHA"
    msg="$(date -u +%Y-%m-%dT%H:%M:%SZ) backup failed: could not compute SHA-256 for $ARCHIVE"
    echo "$msg" >> "$LOG"
    echo "$msg" >&2
    exit 1
fi
case "$HASH" in
    ''|*[!0-9a-f]*)
        rm -f "$ARCHIVE" "$TMP_SHA"
        msg="$(date -u +%Y-%m-%dT%H:%M:%SZ) backup failed: invalid SHA-256 result for $ARCHIVE"
        echo "$msg" >> "$LOG"
        echo "$msg" >&2
        exit 1
        ;;
esac
if [ "${#HASH}" -ne 64 ]; then
    rm -f "$ARCHIVE" "$TMP_SHA"
    msg="$(date -u +%Y-%m-%dT%H:%M:%SZ) backup failed: invalid SHA-256 length for $ARCHIVE"
    echo "$msg" >> "$LOG"
    echo "$msg" >&2
    exit 1
fi
if ! printf '%s  %s\n' "$HASH" "$(basename "$ARCHIVE")" > "$TMP_SHA"; then
    rm -f "$ARCHIVE" "$TMP_SHA"
    msg="$(date -u +%Y-%m-%dT%H:%M:%SZ) backup failed: could not write SHA-256 sidecar for $ARCHIVE"
    echo "$msg" >> "$LOG"
    echo "$msg" >&2
    exit 1
fi
if ! mv "$TMP_SHA" "$ARCHIVE.sha256"; then
    rm -f "$ARCHIVE" "$TMP_SHA" "$ARCHIVE.sha256"
    msg="$(date -u +%Y-%m-%dT%H:%M:%SZ) backup failed: could not publish SHA-256 sidecar for $ARCHIVE"
    echo "$msg" >> "$LOG"
    echo "$msg" >&2
    exit 1
fi

SIZE=$(wc -c < "$ARCHIVE" | tr -d ' ')
log "created $ARCHIVE (${SIZE} bytes) with SHA-256 sidecar"

# Rotate: keep the newest $KEEP archives, delete the rest (plus sidecars). -1t
# gives newest first and `while IFS= read -r` keeps filenames with spaces intact.
ls -1t "$BACKUP_DIR"/relicbound-*.tar.gz 2>/dev/null | tail -n +$((KEEP + 1)) | while IFS= read -r old; do
    rotate_out "$old" "retention KEEP=$KEEP"
done

log "backup complete"

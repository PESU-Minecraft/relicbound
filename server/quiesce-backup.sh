#!/bin/sh
# Relicbound consistent backup wrapper (POSIX sh).
#
# Quiesces the live Minecraft server, runs server/backup.sh, then always resumes
# the server via an EXIT trap (even when the backup fails) so a failed backup
# never leaves the server stopped or saves disabled. RCON is disabled in the
# shipped server.properties (enable-rcon=false), so this wrapper uses one of:
#
#   (a) CONSOLE_FIFO=<fifo>
#       Write "save-off", "save-all flush", wait QUIESCE_WAIT_SECONDS (default 3),
#       run the backup, then write "save-on" on exit. The FIFO must be the live
#       server console/stdin pipe.
#
#   (b) QUIESCE_CMD=<cmd> RESUME_CMD=<cmd>
#       Custom hooks for Crafty/console wrappers (both required). Each is run
#       with `sh -c`; RESUME_CMD runs from the EXIT trap after quiesce succeeded.
#
#   (c) Default (no CONSOLE_FIFO or hooks)
#       Stop SYSTEMCTL_UNIT (default pesu-mc-s4) with systemd, run the backup,
#       then start it again. Override SYSTEMCTL if needed (tests use hooks).
#
# Environment:
#   BACKUP_SCRIPT  backup script to run (default: ./backup.sh next to this file)
#   CONSOLE_FIFO   path to server console FIFO mode (a)
#   QUIESCE_CMD / RESUME_CMD  custom hook commands mode (b)
#   SYSTEMCTL      systemctl binary (default: systemctl)
#   SYSTEMCTL_UNIT systemd unit name (default: pesu-mc-s4)
#   QUIESCE_WAIT_SECONDS  seconds to wait after save-all flush (default: 3)
#
# Any extra arguments are passed through to BACKUP_SCRIPT. Exit status is the
# backup script's status (or nonzero if quiesce/resume fails).
#
# Usage:
#   sh server/quiesce-backup.sh
#   CONSOLE_FIFO=/run/pesu-mc-s4/console.fifo sh server/quiesce-backup.sh
#   QUIESCE_CMD='crafty stop mc' RESUME_CMD='crafty start mc' sh server/quiesce-backup.sh
set -eu
umask 077

if [ "${1:-}" = "-h" ] || [ "${1:-}" = "--help" ]; then
    awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"
    exit 0
fi

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
BACKUP_SCRIPT=${BACKUP_SCRIPT:-"$SCRIPT_DIR/backup.sh"}
SYSTEMCTL=${SYSTEMCTL:-systemctl}
SYSTEMCTL_UNIT=${SYSTEMCTL_UNIT:-pesu-mc-s4}
QUIESCE_WAIT_SECONDS=${QUIESCE_WAIT_SECONDS:-3}

case "$QUIESCE_WAIT_SECONDS" in
    ''|*[!0-9]*)
        echo "QUIESCE_WAIT_SECONDS must be a non-negative integer (got: $QUIESCE_WAIT_SECONDS)" >&2
        exit 2
        ;;
esac

if [ -n "${CONSOLE_FIFO:-}" ]; then
    MODE=fifo
elif [ -n "${QUIESCE_CMD:-}" ] || [ -n "${RESUME_CMD:-}" ]; then
    if [ -z "${QUIESCE_CMD:-}" ] || [ -z "${RESUME_CMD:-}" ]; then
        echo "ERROR: QUIESCE_CMD and RESUME_CMD must both be set for custom hooks" >&2
        exit 2
    fi
    MODE=custom
else
    MODE=systemd
fi

if [ ! -f "$BACKUP_SCRIPT" ]; then
    echo "ERROR: backup script not found: $BACKUP_SCRIPT" >&2
    exit 2
fi

QUIESCED=0

resume() {
    if [ "$QUIESCED" -ne 1 ]; then
        return 0
    fi
    # Clear first so a resume failure can never trigger a double start.
    QUIESCED=0
    case "$MODE" in
        fifo)
            if ! printf 'save-on\n' > "$CONSOLE_FIFO"; then
                echo "ERROR: failed to send save-on to $CONSOLE_FIFO" >&2
                return 1
            fi
            echo "[quiesce-backup] sent save-on to $CONSOLE_FIFO"
            ;;
        custom)
            if ! sh -c "$RESUME_CMD"; then
                echo "ERROR: RESUME_CMD failed: $RESUME_CMD" >&2
                return 1
            fi
            echo "[quiesce-backup] RESUME_CMD completed"
            ;;
        systemd)
            if ! "$SYSTEMCTL" start "$SYSTEMCTL_UNIT"; then
                echo "ERROR: failed to start systemd unit $SYSTEMCTL_UNIT" >&2
                return 1
            fi
            echo "[quiesce-backup] started systemd unit $SYSTEMCTL_UNIT"
            ;;
    esac
    return 0
}

on_exit() {
    rc=$?
    trap - EXIT HUP INT TERM
    if [ "$QUIESCED" -eq 1 ]; then
        if ! resume; then
            if [ "$rc" -eq 0 ]; then
                rc=1
            fi
            echo "ERROR: server resume failed after backup" >&2
        fi
    fi
    exit "$rc"
}

trap on_exit EXIT
trap 'exit 130' HUP INT TERM

echo "[quiesce-backup] mode=$MODE; quiescing server before backup"
case "$MODE" in
    fifo)
        if [ ! -p "$CONSOLE_FIFO" ]; then
            echo "ERROR: CONSOLE_FIFO is not a FIFO: $CONSOLE_FIFO" >&2
            exit 2
        fi
        if ! printf 'save-off\n' > "$CONSOLE_FIFO"; then
            echo "ERROR: failed to send save-off to $CONSOLE_FIFO" >&2
            exit 1
        fi
        QUIESCED=1
        if ! printf 'save-all flush\n' > "$CONSOLE_FIFO"; then
            echo "ERROR: failed to send save-all flush to $CONSOLE_FIFO" >&2
            exit 1
        fi
        if [ "$QUIESCE_WAIT_SECONDS" -gt 0 ]; then
            sleep "$QUIESCE_WAIT_SECONDS"
        fi
        echo "[quiesce-backup] saves disabled and flush requested"
        ;;
    custom)
        if ! sh -c "$QUIESCE_CMD"; then
            echo "ERROR: QUIESCE_CMD failed: $QUIESCE_CMD" >&2
            exit 1
        fi
        QUIESCED=1
        echo "[quiesce-backup] QUIESCE_CMD completed"
        ;;
    systemd)
        if ! "$SYSTEMCTL" stop "$SYSTEMCTL_UNIT"; then
            echo "ERROR: failed to stop systemd unit $SYSTEMCTL_UNIT" >&2
            exit 1
        fi
        QUIESCED=1
        echo "[quiesce-backup] stopped systemd unit $SYSTEMCTL_UNIT"
        ;;
esac

BACKUP_RC=0
if sh "$BACKUP_SCRIPT" "$@"; then
    BACKUP_RC=0
else
    BACKUP_RC=$?
fi
if [ "$BACKUP_RC" -ne 0 ]; then
    echo "ERROR: backup script failed with exit $BACKUP_RC; resuming server" >&2
else
    echo "[quiesce-backup] backup completed successfully"
fi
exit "$BACKUP_RC"

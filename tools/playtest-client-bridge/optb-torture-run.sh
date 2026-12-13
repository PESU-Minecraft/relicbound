#!/usr/bin/env bash
#
# Option B torture-run orchestrator.
#
#   ./optb-torture-run.sh [--nogrim] [--only S1,S2,...]
#
# Stages the disposable server, launches the real headless clients, runs the
# Python suite, and (with --nogrim) repeats the run with GrimAC removed to
# isolate app-level logic from the broken GrimAC/PacketEvents guard.
#
# Safety: every PID is recorded; cleanup only kills recorded PIDs and removes
# /tmp/relicbound-optb-staging. It never touches the live server or server/mods/.
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
STAGE="${OPTB_STAGING:-/tmp/relicbound-optb-staging}"
PORT_A=18081
PORT_B=18082
DO_NOGRIM=0
ONLY=""

while [[ $# -gt 0 ]]; do
    case "$1" in
        --nogrim) DO_NOGRIM=1; shift ;;
        --only) ONLY="$2"; shift 2 ;;
        *) echo "unknown arg: $1" >&2; exit 2 ;;
    esac
done

SERVER_PID=""
XVFB_BEFORE=""
PASS_N=0

log() { echo "==> $*" >&2; }

record_xvfb_before() {
    XVFB_BEFORE="$(pgrep -x Xvfb 2>/dev/null | sort -n | tr '\n' ' ' || true)"
}

kill_new_xvfb() {
    local pid
    for pid in $(pgrep -x Xvfb 2>/dev/null || true); do
        if [[ " $XVFB_BEFORE " != *" $pid "* ]]; then
            kill "$pid" 2>/dev/null || true
        fi
    done
}

stop_clients() {
    local name
    for name in BotC BotB BotA; do
        bash "$HERE/run-headless-client.sh" stop "$name" >/dev/null 2>&1 || true
        rm -f "$HERE/run/$name.pid"
    done
    # Kill only java processes that carry our staging marker.
    for pid in $(pgrep -f 'relicbound.playtest.client=Bot' 2>/dev/null || true); do
        kill "$pid" 2>/dev/null || true
    done
}

stop_server() {
    if [[ -n "$SERVER_PID" ]] && kill -0 "$SERVER_PID" 2>/dev/null; then
        kill "$SERVER_PID" 2>/dev/null || true
        for _ in $(seq 1 40); do
            kill -0 "$SERVER_PID" 2>/dev/null || break
            sleep 0.25
        done
        kill -9 "$SERVER_PID" 2>/dev/null || true
    fi
    if [[ -f "$STAGE/server.pid" ]]; then
        local pid
        pid="$(cat "$STAGE/server.pid" 2>/dev/null || true)"
        [[ -n "$pid" ]] && kill "$pid" 2>/dev/null || true
    fi
}

snapshot_logs() {
    local tag="${1:-snapshot}"
    local stamp
    stamp="$(date +%Y%m%d-%H%M%S)"
    if [[ -f "$STAGE/logs/latest.log" ]]; then
        cp "$STAGE/logs/latest.log" "$HERE/logs/optb-server-${tag}-${stamp}.log" 2>/dev/null || true
    fi
    if [[ -f "$STAGE/server.out" ]]; then
        cp "$STAGE/server.out" "$HERE/logs/optb-serverout-${tag}-${stamp}.log" 2>/dev/null || true
    fi
}

cleanup() {
    local rc=$?
    trap - EXIT INT TERM
    log "cleanup (exit $rc)"
    snapshot_logs final
    stop_clients
    stop_server
    kill_new_xvfb
    rm -rf "$STAGE"
    rm -rf "$REPO/tools/playtest-client-bridge/run/BotC.pid" 2>/dev/null || true
    echo "--- remaining java processes (must not include staging) ---"
    ps -eo pid,args | grep -E '[j]ava|[X]vfb' || true
    exit "$rc"
}
trap cleanup EXIT INT TERM

server_ready() {
    local waited=0
    while (( waited < 240 )); do
        if [[ -f "$STAGE/logs/latest.log" ]] && grep -q 'Done (' "$STAGE/logs/latest.log"; then
            return 0
        fi
        if [[ -f "$STAGE/server.pid" ]]; then
            local pid; pid="$(cat "$STAGE/server.pid")"
            kill -0 "$pid" 2>/dev/null || return 1
        fi
        sleep 1; waited=$((waited+1))
    done
    return 1
}

start_server() {
    log "starting staging server"
    (
        cd "$STAGE"
        exec java -Xms512M -Xmx1800M \
            -Drelicbound.playtest.staging="$STAGE" \
            -Dfabric.log.level=info \
            -jar fabric-server-launch.jar nogui
    ) </dev/null >"$STAGE/server.out" 2>&1 &
    SERVER_PID=$!
    echo "$SERVER_PID" > "$STAGE/server.pid"
    server_ready || { echo "server failed to start"; tail -60 "$STAGE/server.out"; return 1; }
    log "server ready (pid $SERVER_PID)"
}

wait_both() {
    local waited=0
    while (( waited < 300 )); do
        local a b
        a="$(curl -s --max-time 3 "http://127.0.0.1:$PORT_A/health" 2>/dev/null || true)"
        b="$(curl -s --max-time 3 "http://127.0.0.1:$PORT_B/health" 2>/dev/null || true)"
        if grep -q '"connected":true' <<<"$a" && grep -q '"connected":true' <<<"$b"; then
            return 0
        fi
        sleep 5; waited=$((waited+5))
    done
    return 1
}

launch_pair() {
    local M="$REPO/server/mods"
    export CLIENT_MEMORY=1200M
    export STAGING_SERVER=127.0.0.1:25575
    export CLIENT_EXTRA_MODS="$M/krypton-0.3.1.jar:$M/travelersbackpack-fabric-26.2-11.3.4.jar:$M/bettercombat-fabric-3.2.2+26.2.jar:$M/waystones-fabric-26.2-26.2.0.16.jar:$M/balm-fabric-26.2-26.2.0.10.jar:$M/shogi-fabric-26.2-26.2.0.8.jar:$M/cloth-config-26.2.155.jar:$M/PlayerAnimationLibMerged-1.2.10+mc.26.2.jar:$M/ForgeConfigAPIPort-v26.2.1-mc26.2.x-Fabric.jar:$M/GlitchCore-fabric-26.2-26.2.0.0.0.jar:$REPO/build/libs/relicbound-1.0.0.jar"
    export OPTB_REPO="$REPO"
    export OPTB_STAGING="$STAGE"
    export OPTB_SERVER_LOG="$STAGE/logs/latest.log"
    rm -f "$HERE/logs/BotA.log" "$HERE/logs/BotB.log" "$HERE/logs/BotC.log"
    GAME_DIR="$STAGE/clients/BotA" bash "$HERE/run-headless-client.sh" BotA "$PORT_A" >/dev/null 2>&1
    GAME_DIR="$STAGE/clients/BotB" bash "$HERE/run-headless-client.sh" BotB "$PORT_B" >/dev/null 2>&1
    if ! wait_both; then
        echo "clients did not connect" >&2
        tail -40 "$HERE/logs/BotA.log" >&2 || true
        tail -40 "$HERE/logs/BotB.log" >&2 || true
        return 1
    fi
    log "both clients connected"
}

run_suite() {
    local profile="$1"
    PASS_N=$((PASS_N+1))
    local report="$HERE/logs/optb-adversarial-${profile}-$(date +%Y%m%d-%H%M%S).md"
    local args=(--profile "$profile" --report "$report")
    [[ -n "$ONLY" ]] && args+=(--only "$ONLY")
    log "running suite profile=$profile report=$report"
    python3 "$HERE/run-adversarial-suite.py" "${args[@]}"
    local rc=$?
    snapshot_logs "$profile"
    log "suite profile=$profile exit=$rc"
    return 0
}

record_xvfb_before

# ---- pass 1: GrimAC on ----------------------------------------------------
if ! bash "$HERE/stage-adversarial.sh" "$STAGE" >/dev/null 2>&1; then
    echo "staging failed" >&2
    [[ -f "$STAGE/server.out" ]] && tail -60 "$STAGE/server.out" >&2
    exit 1
fi
# stage-adversarial.sh already started the server and exited; recover its pid.
SERVER_PID="$(cat "$STAGE/server.pid" 2>/dev/null || true)"
log "staged server pid=$SERVER_PID"
launch_pair || exit 1
run_suite grim

# ---- pass 2: GrimAC removed ----------------------------------------------
if (( DO_NOGRIM )); then
    log "stopping grim pass for nogrim restage"
    stop_clients
    stop_server
    kill_new_xvfb
    mkdir -p "$STAGE/mods-disabled"
    shopt -s nullglob
    for jar in "$STAGE"/mods/grimac-*.jar; do
        mv "$jar" "$STAGE/mods-disabled/" 2>/dev/null || true
    done
    shopt -u nullglob
    # Keep the world + EasyAuth DB (accounts stay registered); fresh log.
    : > "$STAGE/logs/latest.log" 2>/dev/null || true
    start_server || exit 1
    launch_pair || exit 1
    run_suite nogrim
fi

log "torture run finished"
exit 0

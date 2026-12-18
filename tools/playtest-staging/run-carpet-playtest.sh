#!/usr/bin/env bash
#
# Relicbound 26.2 — live Carpet staging playtest.
#
# Boots a disposable Fabric 26.2 server in /tmp/relicbound-carpet-staging, loads the
# built Relicbound jar plus Fabric API and Fabric Carpet, then drives real
# Carpet fake players through the duel / sumo / queue / party / spectate /
# kit-editor / combat-log / tournament surfaces. Every scenario is scored
# PASS/FAIL and the server log is audited for unexpected errors.
#
# Reliability notes (26.2 + Carpet):
#   * FakeClientConnection.send() is a no-op, so anything a bot receives via
#     ServerPlayer#sendSystemMessage is dropped. Command *return values* are the
#     oracle: `execute store result score ... run <cmd>` (NOT `store success`,
#     which in 26.2 means "the command executed", not "returned > 0").
#   * Carpet can recase offline names (PRA -> Pra); always use the real name the
#     server logged. never assume the requested spelling.
#   * `/player <name> stop` only stops the action pack. A genuine disconnect is
#     `/player <name> kill` -> EntityPlayerMPFake#kill -> onDisconnect next tick,
#     which fires ServerPlayConnectionEvents.DISCONNECT.
#   * 26.2 gamerule ids are snake_case (spawn_mobs, random_tick_speed, ...).
#   * Vault state lives in world/data/relicbound_duel_snapshots.json; the file is
#     written synchronously on every snapshot/restore and deleted when empty.
#
# The staging directory is always removed on exit (unless PLAYTEST_KEEP=1);
# the live server and server/mods are never touched.
#
# Usage: tools/playtest-staging/run-carpet-playtest.sh
#
set -uo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
STAGE="/tmp/relicbound-carpet-staging"
CACHE="${PLAYTEST_CACHE:-/tmp/opencode/playtest-cache}"
PORT=25575
MC_VERSION="26.2"
LOADER_VERSION="0.20.1"
XMX="${PLAYTEST_XMX:-2G}"
LOG="$STAGE/logs/latest.log"
LAST_LOG="/tmp/opencode/carpet-playtest-last.log"
MOD_JAR="$REPO_ROOT/build/libs/relicbound-1.0.0.jar"
SNAP_FILE="$STAGE/world/data/relicbound_duel_snapshots.json"
STATS_FILE="$STAGE/world/data/relicbound_duel_stats.json"

SERVER_PID=""
SEND_FD=""
SINCE=0
PASS_COUNT=0
FAIL_COUNT=0
FAILED_NAMES=()
LOG_SCAN_FAILED=0
LIVE_BOTS=()
BOOTSTRAP=""
declare -A REAL_NAME=()

# ----------------------------------------------------------------------
# teardown
# ----------------------------------------------------------------------

cleanup() {
    local code=$?
    trap - EXIT INT TERM
    echo
    echo "--- teardown"
    if [[ -n "$SERVER_PID" ]] && kill -0 "$SERVER_PID" 2>/dev/null; then
        if [[ -n "$SEND_FD" ]]; then
            printf 'stop\n' >&"$SEND_FD" 2>/dev/null || true
        fi
        for _ in $(seq 1 120); do
            kill -0 "$SERVER_PID" 2>/dev/null || break
            sleep 0.25
        done
        if kill -0 "$SERVER_PID" 2>/dev/null; then
            echo "  server did not stop cleanly; killing $SERVER_PID"
            kill -9 "$SERVER_PID" 2>/dev/null || true
        fi
        wait "$SERVER_PID" 2>/dev/null || true
    fi
    # Belt and braces: no staging JVM may survive this script. The tag is
    # unique to this script, so the live server can never match.
    local stray
    for stray in $(pgrep -f "relicbound.playtest.staging=$STAGE" 2>/dev/null || true); do
        kill -9 "$stray" 2>/dev/null || true
    done
    if [[ -n "$SEND_FD" ]]; then
        exec {SEND_FD}>&- 2>/dev/null || true
    fi
    if [[ -f "$LOG" ]]; then
        cp "$LOG" "$LAST_LOG" 2>/dev/null || true
        echo "  kept a copy of the server log at $LAST_LOG"
    fi
    if pgrep -f "relicbound.playtest.staging=$STAGE" >/dev/null 2>&1; then
        echo "  WARNING: a staging JVM is still running"
    else
        echo "  no staging JVM remains"
    fi
    if [[ "${PLAYTEST_KEEP:-0}" == "1" ]]; then
        echo "  PLAYTEST_KEEP=1: leaving $STAGE in place for inspection"
    else
        rm -rf "$STAGE"
        echo "  removed $STAGE"
    fi
    exit "$code"
}
trap cleanup EXIT INT TERM

# ----------------------------------------------------------------------
# helpers
# ----------------------------------------------------------------------

die() { echo "FATAL: $*" >&2; exit 1; }

send() {
    [[ -n "$SEND_FD" ]] || die "server stdin is not open"
    printf '%s\n' "$1" >&"$SEND_FD"
}

# Rows of the log written since scenario_start().
log_since() { tail -n +$((SINCE + 1)) "$LOG" 2>/dev/null; }

# Wait for a regex in the part of the log written since scenario_start().
need() {
    local pattern="$1" timeout="${2:-60}" label="${3:-$1}"
    local start=$SECONDS
    while (( SECONDS - start < timeout )); do
        if log_since | grep -aqE "$pattern"; then
            return 0
        fi
        sleep 0.25
    done
    echo "  MISSING after ${timeout}s: $label"
    return 1
}

# Wait until the pattern has appeared at least N times since scenario_start().
need_n() {
    local pattern="$1" wanted="$2" timeout="${3:-60}" label="${4:-$1}"
    local start=$SECONDS count=0
    while (( SECONDS - start < timeout )); do
        count=$(log_since | grep -acE "$pattern")
        if (( count >= wanted )); then
            return 0
        fi
        sleep 0.25
    done
    echo "  MISSING after ${timeout}s: $label (wanted $wanted, got $count)"
    return 1
}

# Passes only when the pattern is absent for the whole window.
expect_absent() {
    local pattern="$1" timeout="${2:-4}" label="${3:-$1}"
    local start=$SECONDS
    while (( SECONDS - start < timeout )); do
        if log_since | grep -aqE "$pattern"; then
            echo "  UNEXPECTED: $label"
            return 1
        fi
        sleep 0.25
    done
    return 0
}

scenario_start() {
    SINCE=$(wc -l < "$LOG" 2>/dev/null || echo 0)
}

# Start a fresh log window inside one scenario (e.g. unrated vs rated phase).
phase_start() { scenario_start; }

dump_window() {
    echo "--- scenario log window (filtered)"
    log_since | grep -avE 'Failed to deliver packet|StacklessClosedChannel|^\s+at |has the following entity data|has -?[0-9]+ \[' \
        | tail -40 | sed 's/^/    /'
}

pass() {
    PASS_COUNT=$((PASS_COUNT + 1))
    printf 'PASS  %s\n' "$1"
}

fail() {
    FAIL_COUNT=$((FAIL_COUNT + 1))
    FAILED_NAMES+=("$1")
    printf 'FAIL  %s\n' "$1"
    dump_window
}

run_scenario() {
    local name="$1"
    shift
    echo
    echo "=== $name"
    scenario_start
    if "$@"; then
        pass "$name"
    else
        fail "$name"
    fi
    reset_state
}

# Real in-game name for a bot key. Carpet can resolve a requested name to an
# existing Mojang account with different capitalisation, so never assume the
# name we asked for is the name the server uses.
real() { printf '%s' "${REAL_NAME[$1]:-$1}"; }

# Run a command with a real return-code oracle:
#   execute store result score <holder> pt run <command>
# In 26.2 `store success` stores 1 for any command that merely executed, so it
# cannot distinguish "returned 0" from "returned 1". `store result` stores the
# actual return value and is the only reliable oracle here.
score_probe() { # holder command...
    local holder="$1"
    shift
    send "execute store result score $holder pt run $*"
    send "scoreboard players get $holder pt"
}

expect_score() { # holder value timeout label
    need "\\b$1 has $2 \\[pt\\]" "${3:-10}" "${4:-$1=$2}"
}

# Last observed value of a score holder (for proof lines only).
read_score() {
    log_since | grep -aE "\\b$1 has -?[0-9]+ \\[pt\\]" | tail -1 \
        | sed -E 's/.* has (-?[0-9]+) .*/\1/'
}

# Last observed `data get entity` value (for proof lines only).
read_data() {
    log_since | grep -aE "\\b$1 has the following entity data:" | tail -1 \
        | sed -E 's/.*entity data: //'
}

# Poll the server for a player position that proves the duel arena was entered
# (sky slots live at x >= 1024).
expect_in_arena() { # player timeout
    local player="$1" timeout="${2:-25}" start=$SECONDS before
    while (( SECONDS - start < timeout )); do
        before=$(wc -l < "$LOG" 2>/dev/null || echo 0)
        send "data get entity $player Pos"
        sleep 0.5
        if tail -n +$((before + 1)) "$LOG" 2>/dev/null \
                | grep -aqE "$player has the following entity data: .*\\[[0-9]{4,}"; then
            return 0
        fi
    done
    echo "  $player never reached a duel arena within ${timeout}s"
    return 1
}

# Poll a player's game mode (0 survival, 1 creative, 2 adventure, 3 spectator).
expect_gamemode() { # player mode timeout label
    local player="$1" mode="$2" timeout="${3:-10}" label="${4:-$1 mode=$2}"
    local start=$SECONDS before
    while (( SECONDS - start < timeout )); do
        before=$(wc -l < "$LOG" 2>/dev/null || echo 0)
        send "execute if entity $player run data get entity $player playerGameType"
        sleep 0.5
        if tail -n +$((before + 1)) "$LOG" 2>/dev/null \
                | grep -aqE "$player has the following entity data: $mode$"; then
            return 0
        fi
    done
    echo "  MISSING after ${timeout}s: $label"
    return 1
}

# Poll a player's current game mode using a fresh log window. Prints the mode
# (0 survival, 1 creative, 2 adventure, 3 spectator) so a scenario can assert
# that spectating restored the player's *original* mode.
read_gamemode() { # player timeout
    local player="$1" timeout="${2:-10}" start=$SECONDS before mode
    before=$(wc -l < "$LOG" 2>/dev/null || echo 0)
    send "data get entity $player playerGameType"
    while (( SECONDS - start < timeout )); do
        mode=$(tail -n +$((before + 1)) "$LOG" 2>/dev/null \
            | grep -aoE "$player has the following entity data: [0-9]+" | tail -1 \
            | sed -E 's/.*: ([0-9]+)$/\1/')
        if [[ -n "$mode" ]]; then
            printf '%s' "$mode"
            return 0
        fi
        sleep 0.25
    done
    echo "  could not read $player's game mode within ${timeout}s" >&2
    return 1
}

# How many of an item does the player currently hold?
# `clear <player> <item> 0` is vanilla's count-only form (maxCount 0 means
# "report, do not remove"), which makes it a safe, repeatable inventory probe.
expect_item_count() { # player item expected timeout label holder
    local player="$1" item="$2" expected="$3" timeout="${4:-12}" label="$5" holder="$6"
    score_probe "$holder" "clear $player $item 0"
    expect_score "$holder" "$expected" "$timeout" "$label"
}

# How many vault snapshots (world/data/relicbound_duel_snapshots.json) mention name?
vault_count_name() {
    local name="$1"
    [[ -f "$SNAP_FILE" ]] || { echo 0; return; }
    python3 - "$SNAP_FILE" "$name" <<'PY' 2>/dev/null || echo 0
import json, sys
try:
    data = json.load(open(sys.argv[1]))
except Exception:
    print(0); raise SystemExit
name = sys.argv[2].lower()
n = 0
if isinstance(data, list):
    for entry in data:
        if isinstance(entry, dict) and str(entry.get("name", "")).lower() == name:
            n += 1
print(n)
PY
}

vault_has_name() { [[ "$(vault_count_name "$1")" != "0" ]]; }

# UUID of a pending snapshot (used to find the Carpet playerdata file).
vault_uuid_name() {
    local name="$1"
    [[ -f "$SNAP_FILE" ]] || return 1
    python3 - "$SNAP_FILE" "$name" <<'PY' 2>/dev/null
import json, sys
try:
    data = json.load(open(sys.argv[1]))
except Exception:
    raise SystemExit(1)
name = sys.argv[2].lower()
if isinstance(data, list):
    for entry in data:
        if isinstance(entry, dict) and str(entry.get("name", "")).lower() == name:
            print(entry.get("uuid", ""))
            raise SystemExit(0)
raise SystemExit(1)
PY
}

# How many of an item are encoded in the pending snapshot for this player?
vault_item_count_name() {
    local name="$1" item="$2"
    [[ -f "$SNAP_FILE" ]] || { echo 0; return; }
    python3 - "$SNAP_FILE" "$name" "$item" <<'PY' 2>/dev/null || echo 0
import json, sys
try:
    data = json.load(open(sys.argv[1]))
except Exception:
    print(0); raise SystemExit
name = sys.argv[2].lower()
needle = sys.argv[3]
n = 0
if isinstance(data, list):
    for entry in data:
        if isinstance(entry, dict) and str(entry.get("name", "")).lower() == name:
            n += json.dumps(entry).count(needle)
print(n)
PY
}

wait_vault_gone() { # name timeout
    local name="$1" timeout="${2:-30}" start=$SECONDS
    while (( SECONDS - start < timeout )); do
        if ! vault_has_name "$name"; then
            return 0
        fi
        sleep 0.5
    done
    echo "  vault snapshot for $name still pending after ${timeout}s"
    return 1
}

wait_vault_present() { # name timeout
    local name="$1" timeout="${2:-10}" start=$SECONDS
    while (( SECONDS - start < timeout )); do
        if vault_has_name "$name"; then
            return 0
        fi
        sleep 0.5
    done
    echo "  no vault snapshot for $name after ${timeout}s"
    return 1
}

# Stop bots, leave duels/parties/queues, cancel events, clear dropped items.
# Carpet's `stop` only parks the action pack; `kill` is the real disconnect.
reset_state() {
    local b name
    if [[ ${#LIVE_BOTS[@]} -gt 0 ]]; then
        for b in "${LIVE_BOTS[@]}"; do
            name=$(real "$b")
            send "execute as $name run duel leave"
        done
        sleep 0.5
        for b in "${LIVE_BOTS[@]}"; do
            name=$(real "$b")
            send "execute as $name run queue leave"
        done
        send "relics stop"
        sleep 1
        for b in "${LIVE_BOTS[@]}"; do
            name=$(real "$b")
            send "execute as $name run party leave"
        done
        sleep 0.5
        for b in "${LIVE_BOTS[@]}"; do
            name=$(real "$b")
            send "player $name kill"
        done
        sleep 1.25
        LIVE_BOTS=()
    fi
    send "relics stop"
    sleep 0.5
    send "kill @e[type=item]"
    sleep 0.5
    scenario_start
}

# Spawn a bot and remember the server-side name (which Carpet may recase).
spawn_bot() {
    local key="$1" before line actual start=$SECONDS
    before=$(wc -l < "$LOG" 2>/dev/null || echo 0)
    send "player $key spawn"
    while (( SECONDS - start < 30 )); do
        line=$(tail -n +$((before + 1)) "$LOG" 2>/dev/null \
            | grep -aE "[A-Za-z0-9_]+\\[local\\] logged in" | head -1)
        if [[ -n "$line" ]]; then
            actual=$(printf '%s' "$line" | grep -oE "[A-Za-z0-9_]+\\[local\\] logged in" \
                | head -1 | cut -d'[' -f1)
            REAL_NAME[$key]="$actual"
            need "\\b${actual} joined the game" 10 "$key join" || return 1
            echo "  spawned $key as $actual"
            return 0
        fi
        sleep 0.25
    done
    echo "  $key did not spawn"
    return 1
}

# Fatal PvP hit through the real /damage command.
kill_with() { # victim killer
    send "damage $1 100 minecraft:player_attack by $2"
}

# ----------------------------------------------------------------------
# dependency bootstrap (cache only; never writes into server/)
# ----------------------------------------------------------------------

prepare_cache() {
    mkdir -p "$CACHE"

    if [[ ! -f "$CACHE/fabric-installer.jar" ]]; then
        echo "--- fetching Fabric installer"
        curl -fsSL --max-time 180 \
            -o "$CACHE/fabric-installer.jar" \
            "https://maven.fabricmc.net/net/fabricmc/fabric-installer/1.0.1/fabric-installer-1.0.1.jar" \
            || die "could not download the Fabric installer"
    fi

    if [[ ! -f "$CACHE/fabric-carpet-26.2.jar" ]]; then
        echo "--- fetching Fabric Carpet $MC_VERSION from Modrinth"
        local json url
        json=$(curl -fsSL --max-time 120 \
            "https://api.modrinth.com/v2/project/carpet/version?game_versions=%5B%22${MC_VERSION}%22%5D&loaders=%5B%22fabric%22%5D") \
            || die "could not query Modrinth for Carpet"
        url=$(printf '%s' "$json" \
            | grep -oE '"url"[[:space:]]*:[[:space:]]*"[^"]+"' \
            | head -1 | sed -E 's/.*"([^"]+)"$/\1/')
        [[ -n "$url" ]] || die "no Carpet $MC_VERSION build found on Modrinth"
        curl -fsSL --max-time 180 -o "$CACHE/fabric-carpet-26.2.jar" "$url" \
            || die "could not download Carpet"
    fi

    local bootstrap="$CACHE/bootstrap-$MC_VERSION"
    if [[ ! -f "$bootstrap/fabric-server-launch.jar" || ! -f "$bootstrap/server.jar" ]]; then
        echo "--- installing Fabric $LOADER_VERSION server bootstrap (cached afterwards)"
        rm -rf "$bootstrap"
        mkdir -p "$bootstrap"
        java -jar "$CACHE/fabric-installer.jar" server \
            -dir "$bootstrap" -mcversion "$MC_VERSION" -loader "$LOADER_VERSION" \
            -downloadMinecraft >"$CACHE/installer.log" 2>&1 \
            || { tail -30 "$CACHE/installer.log"; die "Fabric server install failed"; }
    fi
    BOOTSTRAP="$bootstrap"
}

find_fabric_api() {
    local jar
    jar=$(find "$HOME/.gradle/caches/modules-2/files-2.1/net.fabricmc.fabric-api/fabric-api" \
        -name "fabric-api-*+${MC_VERSION}.jar" 2>/dev/null \
        | grep -v sources | sort | tail -1)
    [[ -n "$jar" ]] || die "Fabric API ${MC_VERSION} not found in the Gradle cache (run ./gradlew build first)"
    printf '%s\n' "$jar"
}

# ----------------------------------------------------------------------
# server bootstrap
# ----------------------------------------------------------------------

prepare_stage() {
    echo "--- preparing $STAGE"
    rm -rf "$STAGE"
    mkdir -p "$STAGE/mods" "$STAGE/config"

    # Hard-link the immutable Fabric server bootstrap to keep start-up fast.
    cp -al "$BOOTSTRAP/." "$STAGE/" 2>/dev/null || cp -a "$BOOTSTRAP/." "$STAGE/"

    local api
    api=$(find_fabric_api)
    echo "--- fabric api: $api"
    cp "$api" "$STAGE/mods/"
    cp "$CACHE/fabric-carpet-26.2.jar" "$STAGE/mods/"
    cp "$MOD_JAR" "$STAGE/mods/"

    # Staging-only config: Carpet fake players can never answer the client
    # modpack handshake, and scheduled Relicbound events would fight the scenarios.
    cat > "$STAGE/config/relicbound.json" <<'EOF'
{
  "enableClientModCheck": false,
  "minEventIntervalMinutes": 600,
  "maxEventIntervalMinutes": 900,
  "minPlayersForAutoEvent": 50
}
EOF

    cat > "$STAGE/eula.txt" <<'EOF'
eula=true
EOF

    cat > "$STAGE/server.properties" <<EOF
server-port=$PORT
online-mode=false
enable-status=false
motd=Relicbound Carpet Playtest
max-players=20
view-distance=6
simulation-distance=4
spawn-protection=0
allow-flight=true
enforce-secure-profile=false
sync-chunk-writes=false
level-name=world
level-type=minecraft:flat
generator-settings={"layers":[{"block":"minecraft:air","height":1}],"biome":"minecraft:plains"}
generate-structures=false
difficulty=peaceful
gamemode=survival
EOF

    mkfifo "$STAGE/console.fifo"
    # Read-write open keeps the FIFO alive and gives us a writer for console
    # commands while the server reads the same FIFO as stdin.
    exec {SEND_FD}<>"$STAGE/console.fifo"
}

start_server() {
    echo "--- starting staging server on port $PORT (max heap $XMX)"
    (
        cd "$STAGE" || exit 1
        exec java -Xms512M -Xmx"$XMX" \
            -Drelicbound.playtest.staging="$STAGE" \
            -Dfabric.log.level=info \
            -jar fabric-server-launch.jar nogui
    ) <"$STAGE/console.fifo" >"$STAGE/server.out" 2>&1 &
    SERVER_PID=$!

    local start=$SECONDS
    while (( SECONDS - start < 180 )); do
        if [[ -f "$LOG" ]] && grep -q 'Done (' "$LOG"; then
            echo "--- server ready in $((SECONDS - start))s (pid $SERVER_PID)"
            return 0
        fi
        if ! kill -0 "$SERVER_PID" 2>/dev/null; then
            echo "--- server exited during startup; tail follows"
            tail -60 "$STAGE/server.out" 2>/dev/null
            return 1
        fi
        sleep 0.5
    done
    echo "--- server did not become ready within 180s"
    tail -60 "$STAGE/server.out" 2>/dev/null
    return 1
}

prepare_world() {
    echo "--- flattening spawn area and calming the world"
    # 26.2 gamerule ids are snake_case; the old doMobSpawning/doDaylightCycle
    # spellings are gone and merely spam "Incorrect argument" into the log.
    send "gamerule spawn_mobs false"
    send "gamerule spawn_patrols false"
    send "gamerule spawn_wandering_traders false"
    send "gamerule advance_weather false"
    send "gamerule advance_time false"
    send "gamerule random_tick_speed 0"
    send "gamerule keep_inventory true"
    send "difficulty peaceful"
    send "time set noon"
    send "weather clear"
    # Keep the test platform loaded even before the first bot joins; without
    # this the fill can race the spawn-chunk load and silently do nothing.
    send "forceload add -16 -16 16 16"
    sleep 0.5
    send "setworldspawn 0 100 0"
    send "fill -14 99 -14 14 99 14 minecraft:stone"
    send "fill -14 100 -14 14 106 14 minecraft:air"
    send "carpet allowSpawningOfflinePlayers true"
    send "scoreboard objectives add pt dummy"
    sleep 1.5
    need "Set the world spawn point" 15 "world spawn command" || return 1
    # Prove the floor exists before any bot can fall out of the world.
    send "scoreboard players set FLOOR pt 0"
    send "execute store result score FLOOR pt run execute if block 0 99 0 minecraft:stone"
    send "scoreboard players get FLOOR pt"
    expect_score FLOOR 1 10 "test platform present at 0,99,0" || return 1
    send "kill @e[type=item]"
    sleep 0.5
    return 0
}

# ----------------------------------------------------------------------
# scenarios
# ----------------------------------------------------------------------

scenario_boot() {
    grep -qE "Loading Minecraft $MC_VERSION with Fabric Loader $LOADER_VERSION" "$LOG" \
        || { echo "  wrong loader banner"; return 1; }
    grep -qE "Loading [0-9]+ mods:" "$LOG" || { echo "  no mod list in log"; return 1; }
    grep -qE "^[[:space:]]*- carpet |^- fabric-carpet |Carpet Mod" "$LOG" \
        || { echo "  Carpet not loaded"; return 1; }
    grep -q "relicbound" "$LOG" || { echo "  Relicbound not loaded"; return 1; }
    grep -q "Duel system ready" "$LOG" || { echo "  duel system did not initialise"; return 1; }

    # A real mod command proves the Brigadier tree is live.
    send "relic status"
    need "Relicbound|Event|Tournament" 15 "relic status response" || return 1
    return 0
}

# The whole scorecard depends on `execute store result` reflecting the actual
# command return value. Prove that here with known 0/1 outcomes.
scenario_oracle() {
    local A
    spawn_bot TOK || return 1
    LIVE_BOTS+=(TOK)
    A=$(real TOK)
    sleep 1

    score_probe O1 "execute as $A run tourney join"
    expect_score O1 0 10 "oracle: /tourney join with no signup returns 0" || return 1
    score_probe O2 "execute as $A run party list"
    expect_score O2 0 10 "oracle: /party list with no party returns 0" || return 1
    score_probe O3 "execute as $A run kit edit sword"
    expect_score O3 1 10 "oracle: /kit edit sword returns 1" || return 1
    score_probe O4 "execute as $A run kit save"
    expect_score O4 1 10 "oracle: unchanged /kit save returns 1" || return 1
    wait_vault_gone "$A" 10 || return 1
    score_probe O5 "execute as $A run tourney leave"
    expect_score O5 0 10 "oracle: /tourney leave with no signup returns 0" || return 1
    return 0
}

# Requested duel (unrated) + ranked queue (Elo) + vault restore.
scenario_duel_1v1() {
    local A B
    spawn_bot PRA || return 1
    spawn_bot PRB || return 1
    A=$(real PRA); B=$(real PRB)
    LIVE_BOTS+=(PRA PRB)
    send "give $A minecraft:diamond 10"
    send "give $B minecraft:emerald 5"
    sleep 1

    # --- unrated request duel: A must win ---
    send "execute as $A run duel $B sword"
    sleep 1
    score_probe REQ "execute as $B run duel accept $A"
    expect_score REQ 1 10 "duel request delivered + accepted" || return 1
    expect_in_arena "$A" 25 || return 1
    expect_in_arena "$B" 10 || return 1
    sleep 6
    kill_with "$B" "$A"          # victim B, killer A -> A wins
    wait_vault_gone "$A" 30 || return 1
    wait_vault_gone "$B" 15 || return 1
    expect_item_count "$A" minecraft:diamond 10 10 "PRA diamond inventory restored" c1 || return 1
    expect_item_count "$B" minecraft:emerald 5 10 "PRB emerald inventory restored" c2 || return 1

    # --- ranked queue: fresh window so a stale unrated restore cannot satisfy
    # the second set of waits. `clear <player> <item> 0` is a COUNT-ONLY probe
    # in vanilla (maxCount 0 never removes items), so the 10 diamonds / 5
    # emeralds are still there for the rated bout; do not re-give them. ---
    phase_start
    score_probe Q1 "execute as $A run queue join ranked_sword"
    expect_score Q1 1 10 "PRA joined ranked_sword queue" || return 1
    score_probe Q2 "execute as $B run queue join ranked_sword"
    expect_score Q2 1 10 "PRB joined ranked_sword queue" || return 1
    expect_in_arena "$A" 30 || return 1
    expect_in_arena "$B" 10 || return 1
    sleep 6
    kill_with "$B" "$A"          # A wins the rated duel too
    wait_vault_gone "$A" 30 || return 1
    wait_vault_gone "$B" 15 || return 1
    expect_item_count "$A" minecraft:diamond 10 10 "PRA inventory restored after rated duel" c3 || return 1
    expect_item_count "$B" minecraft:emerald 5 10 "PRB inventory restored after rated duel" c4 || return 1

    local start=$SECONDS
    while (( SECONDS - start < 25 )); do
        if [[ -f "$STATS_FILE" ]] && python3 - "$STATS_FILE" "$A" "$B" 2>/dev/null <<'PY'
import json, sys
data = json.load(open(sys.argv[1]))
winner, loser = sys.argv[2], sys.argv[3]
players = {p.get("name"): p for p in data.get("players", [])}
a, b = players.get(winner), players.get(loser)
assert a and b, f"missing stats for {winner}/{loser}: {sorted(players)}"
ra = a.get("ratings", {}).get("sword", 1400)
rb = b.get("ratings", {}).get("sword", 1400)
assert ra > 1400 and rb < 1400, f"Elo not settled: {winner}={ra} {loser}={rb}"
assert a.get("wins", 0) >= 2, f"{winner} wins={a.get('wins')}"
assert b.get("losses", 0) >= 2, f"{loser} losses={b.get('losses')}"
print(f"  Elo {winner}={ra} {loser}={rb}, wins={a.get('wins')}/{b.get('wins')}")
PY
        then
            return 0
        fi
        sleep 1
    done
    echo "  duel stats file never reflected the rated result"
    return 1
}

# Best-of-three sumo with a real ring-out via the kill plane.
scenario_sumo_bo3() {
    local A B
    spawn_bot PSA || return 1
    spawn_bot PSB || return 1
    A=$(real PSA); B=$(real PSB)
    LIVE_BOTS+=(PSA PSB)
    sleep 1

    send "execute as $A run duel $B sumo"
    sleep 1
    score_probe SUMO "execute as $B run duel accept $A"
    expect_score SUMO 1 10 "sumo duel accepted" || return 1
    expect_in_arena "$A" 30 || return 1
    expect_in_arena "$B" 10 || return 1
    sleep 6

    # Ring-out round 1: drop below the sumo kill plane.
    send "execute as $B at @s run tp @s ~ ~-12 ~"
    sleep 0.5
    expect_absent "\\[DuelVault\\] Restored duel snapshot for $A" 2 \
        "match must not finish after a single Bo3 round" || return 1

    # Round 2 starts after a 3s round countdown; ring-out again to take the set.
    sleep 5
    send "execute as $B at @s run tp @s ~ ~-12 ~"
    wait_vault_gone "$A" 30 || return 1
    wait_vault_gone "$B" 15 || return 1
    return 0
}

# Queue/party: 2v2 parties, 3-player rejection, restore for all four.
scenario_party_2v2() {
    local b A B C D
    for b in P2A P2B P2C P2D; do
        spawn_bot "$b" || return 1
        LIVE_BOTS+=("$b")
        send "give $(real "$b") minecraft:diamond 2"
    done
    A=$(real P2A); B=$(real P2B); C=$(real P2C); D=$(real P2D)
    sleep 1

    # Two-player party is allowed into a 2v2 queue.
    score_probe PA "execute as $A run party invite $B"
    expect_score PA 1 10 "P2A invited P2B" || return 1
    score_probe PB "execute as $B run party accept $A"
    expect_score PB 1 10 "P2B accepted P2A" || return 1

    # Only the party leader may queue a team. A non-leader must be rejected
    # outright, and the leader's single command must queue the teammate too.
    score_probe QPN "execute as $B run queue join 2v2_sword"
    expect_score QPN 0 10 "non-leader P2B refused by 2v2 queue" || return 1
    score_probe QPA "execute as $A run queue join 2v2_sword"
    expect_score QPA 1 10 "2-player party allowed into 2v2 queue" || return 1
    score_probe QPB "execute as $B run queue join 2v2_sword"
    expect_score QPB 0 10 "P2B was auto-queued by the party leader" || return 1
    score_probe QPL "execute as $A run queue leave"
    expect_score QPL 1 10 "P2A left the 2v2 queue" || return 1
    score_probe QPL2 "execute as $B run queue leave"
    expect_score QPL2 0 10 "leader dequeue removed the whole party" || return 1

    # Grow the same party to three; a 2v2 queue must refuse it.
    score_probe PC "execute as $A run party invite $C"
    expect_score PC 1 10 "P2C invited into the first party" || return 1
    score_probe PD "execute as $C run party accept $A"
    expect_score PD 1 10 "P2C joined the first party" || return 1
    score_probe BIG "execute as $A run queue join 2v2_sword"
    expect_score BIG 0 10 "3-player party refused by 2v2 queue" || return 1

    # Back to two. The leader alone queues P2A + P2B atomically; P2C and P2D
    # are solo queuers, so matchmaking pairs them as the opposing team.
    score_probe PLEAVE "execute as $C run party leave"
    expect_score PLEAVE 1 10 "P2C left the 3-player party" || return 1
    score_probe Q_A "execute as $A run queue join 2v2_sword"
    expect_score Q_A 1 10 "P2A (leader) queued the party" || return 1
    score_probe Q_A2 "execute as $B run queue join 2v2_sword"
    expect_score Q_A2 0 10 "P2B queued automatically with the leader" || return 1
    score_probe Q_C "execute as $C run queue join 2v2_sword"
    expect_score Q_C 1 10 "P2C joined 2v2 queue" || return 1
    score_probe Q_D "execute as $D run queue join 2v2_sword"
    expect_score Q_D 1 10 "P2D joined 2v2 queue" || return 1
    expect_in_arena "$A" 35 || return 1
    expect_in_arena "$B" 10 || return 1
    expect_in_arena "$C" 10 || return 1
    expect_in_arena "$D" 10 || return 1
    sleep 6
    # Eliminate team A (A then B); the match ends when the whole team is out.
    kill_with "$A" "$D"
    sleep 1
    expect_gamemode "$A" 3 10 "P2A eliminated into spectator mode" || return 1
    kill_with "$B" "$C"
    for b in "$A" "$B" "$C" "$D"; do
        wait_vault_gone "$b" 35 || return 1
    done
    for b in "$A" "$B" "$C" "$D"; do
        expect_item_count "$b" minecraft:diamond 2 10 "2v2 inventory restored for $b" "d_$b" || return 1
    done
    return 0
}

# Spectator vaulting must not restore early, and both player-accessible
# entrypoints (/spec and /duel spectate) must work for a non-OP fake player.
# Vanilla 26.2 registers its own OP-only `/spectate <target> [<player>]` root;
# the mod deliberately uses `/spec` to avoid that Brigadier collision.
scenario_spectate() {
    local A B V BASE_GM
    spawn_bot PSS || return 1
    spawn_bot PST || return 1
    spawn_bot PSV || return 1
    A=$(real PSS); B=$(real PST); V=$(real PSV)
    LIVE_BOTS+=(PSS PST PSV)
    send "give $V minecraft:emerald 4"
    sleep 1
    BASE_GM=$(read_gamemode "$V" 10) || return 1
    echo "  [proof] PSV baseline game mode = $BASE_GM (Carpet default, not assumed)"

    send "execute as $A run duel $B sword"
    sleep 1
    score_probe SPEC "execute as $B run duel accept $A"
    expect_score SPEC 1 10 "spectate-target duel accepted" || return 1
    expect_in_arena "$A" 30 || return 1
    sleep 1

    # --- /spec <player>: non-OP bot enters spectator, inventory is vaulted ---
    score_probe SPECT "execute as $V run spec $A"
    expect_score SPECT 1 10 "PSV started spectating via /spec" || return 1
    expect_gamemode "$V" 3 10 "PSV entered spectator mode via /spec" || return 1
    wait_vault_present "$V" 10 || return 1
    echo "  [proof] relicbound_duel_snapshots.json records $V ($(vault_count_name "$V") entry)"
    expect_absent "\\[DuelVault\\] Restored duel snapshot for $V" 3 \
        "spectator inventory must stay vaulted while spectating" || return 1
    score_probe SPSTOP "execute as $V run spec"
    expect_score SPSTOP 1 10 "PSV stopped spectating via bare /spec" || return 1
    wait_vault_gone "$V" 15 || return 1
    expect_gamemode "$V" "$BASE_GM" 10 "bare /spec restored PSV's game mode ($BASE_GM)" || return 1
    expect_item_count "$V" minecraft:emerald 4 10 "PSV inventory restored after /spec" e1 || return 1

    # --- /duel spectate <player>: same lifecycle through the alias ---
    # Fresh window: the previous /spec stop legitimately restored the snapshot.
    phase_start
    score_probe DSPECT "execute as $V run duel spectate $A"
    expect_score DSPECT 1 10 "PSV started spectating via /duel spectate" || return 1
    expect_gamemode "$V" 3 10 "PSV entered spectator mode via /duel spectate" || return 1
    wait_vault_present "$V" 10 || return 1
    echo "  [proof] relicbound_duel_snapshots.json records $V ($(vault_count_name "$V") entry)"
    expect_absent "\\[DuelVault\\] Restored duel snapshot for $V" 3 \
        "spectator inventory must stay vaulted via /duel spectate" || return 1
    score_probe DSPSTOP "execute as $V run spec"
    expect_score DSPSTOP 1 10 "PSV stopped the /duel spectate session" || return 1
    wait_vault_gone "$V" 15 || return 1
    expect_gamemode "$V" "$BASE_GM" 10 "PSV restored to game mode $BASE_GM after /duel spectate" || return 1
    expect_item_count "$V" minecraft:emerald 4 10 "PSV inventory restored after /duel spectate" e2 || return 1

    sleep 5
    kill_with "$B" "$A"
    wait_vault_gone "$A" 30 || return 1
    wait_vault_gone "$B" 15 || return 1
    return 0
}

# Combat-log behaviour, split into the two production paths:
#
#  A. `/duel leave` -> DuelManager.forfeit -> DuelMatch.forfeit -> finishNow,
#     the exact method the DISCONNECT handler calls. Both vaults must restore
#     immediately.
#  B. Abrupt loss via `/player <name> kill`. Carpet's fake player has a
#     FakeClientConnection with no netty channel, so Fabric's
#     ServerPlayConnectionEvents.DISCONNECT (delivered on connection close)
#     never fires; the entity is removed and DuelMatch.tickFighting sees
#     !isAlive()/isRemoved(), eliminates it, and restores the opponent after the
#     5s endgame. The logger's snapshot must survive for restoreOnJoin.
#
# This is a harness limitation, not a production bug: the real DISCONNECT hook
# is wired in RelicboundMod (line 459) and the GameTest exercises
# DuelManager.onPlayerDisconnect directly.
scenario_combat_log() {
    local A B UUID
    spawn_bot PCL || return 1
    spawn_bot PCM || return 1
    A=$(real PCL); B=$(real PCM)
    LIVE_BOTS+=(PCL PCM)
    send "give $A minecraft:diamond 3"
    sleep 1

    # --- A. explicit forfeit (/duel leave) ---
    send "execute as $A run duel $B sword"
    sleep 1
    score_probe CLOG "execute as $B run duel accept $A"
    expect_score CLOG 1 10 "combat-log duel accepted" || return 1
    expect_in_arena "$A" 30 || return 1
    expect_in_arena "$B" 10 || return 1
    sleep 6
    echo "  [forfeit path] /duel leave while fighting"
    score_probe CLEAVE "execute as $A run duel leave"
    expect_score CLEAVE 1 10 "combat logger left the duel" || return 1
    wait_vault_gone "$A" 15 || return 1
    wait_vault_gone "$B" 15 || return 1
    expect_item_count "$A" minecraft:diamond 3 10 "forfeit restored the logger's items" e2a || return 1

    # --- B. abrupt loss (/player kill, no Fabric DISCONNECT for fake players) ---
    phase_start
    send "execute as $A run duel $B sword"
    sleep 1
    score_probe CLOG2 "execute as $B run duel accept $A"
    expect_score CLOG2 1 10 "abrupt-loss duel accepted" || return 1
    expect_in_arena "$A" 30 || return 1
    expect_in_arena "$B" 10 || return 1
    sleep 6
    echo "  [abrupt path] snapshot before kill encodes $(vault_item_count_name "$A" minecraft:diamond) diamond(s)"
    [[ "$(vault_item_count_name "$A" minecraft:diamond)" != "0" ]] \
        || { echo "  the vault did not capture the logger's diamonds"; return 1; }
    UUID=$(vault_uuid_name "$A") || true
    send "player $A kill"
    need "\\b$A lost connection|\\b$A left the game" 15 "combat logger actually disconnected" || return 1
    wait_vault_gone "$B" 25 || return 1
    # The match ends through tickFighting, not the (unavailable) DISCONNECT
    # event, so the offline logger's snapshot must still be pending.
    if ! vault_has_name "$A"; then
        echo "  the logger's snapshot was consumed while offline; cannot verify restoreOnJoin"
        return 1
    fi
    echo "  [abrupt path] logger snapshot survived the disconnect"
    # Carpet loads its saved playerdata AFTER Fabric JOIN, which would overwrite
    # the JOIN-time vault restore. Drop only this bot's staging playerdata so the
    # production restoreOnJoin result is observable.
    if [[ -n "$UUID" ]]; then
        # 26.2 stores playerdata under world/players/data (not world/playerdata).
        local datafile="$STAGE/world/players/data/$UUID.dat"
        if [[ -f "$datafile" ]]; then
            echo "  [abrupt path] dropping staging playerdata $UUID.dat (Carpet reloads it after JOIN)"
            rm -f "$datafile" "$datafile"_old
        else
            echo "  [abrupt path] playerdata $UUID.dat not found (files: $(ls -1 "$STAGE/world/players/data" 2>/dev/null | head -3 | tr '\n' ' '))"
        fi
    else
        echo "  [abrupt path] could not read the snapshot UUID"
    fi
    sleep 1
    spawn_bot PCL || return 1
    A=$(real PCL)
    wait_vault_gone "$A" 20 || return 1
    need "\\[DuelVault\\] Restored duel snapshot for $A" 10 "restoreOnJoin ran for the logger" || return 1
    expect_item_count "$A" minecraft:diamond 3 10 "restoreOnJoin returned the logger's items" e2b || return 1
    return 0
}

# Kit editor: removing or adding items must be rejected, leaving restores.
scenario_kit_editor() {
    local A
    spawn_bot PKE || return 1
    A=$(real PKE)
    LIVE_BOTS+=(PKE)
    send "give $A minecraft:emerald 6"
    sleep 1

    score_probe KEDIT "execute as $A run kit edit sword"
    expect_score KEDIT 1 10 "kit editor opened" || return 1
    sleep 1

    # Confirm the kit actually put the sword in hotbar.0, then remove it.
    send "data get entity $A Inventory"
    sleep 0.75
    if ! log_since | grep -aE "Slot: 0b, id: \"minecraft:diamond_sword\"" >/dev/null; then
        echo "  sword kit did not place a diamond sword in hotbar.0"
        return 1
    fi
    send "item replace entity $A hotbar.0 with minecraft:air"
    sleep 1
    score_probe KSAVE "execute as $A run kit save"
    expect_score KSAVE 0 10 "missing kit item rejected" || return 1

    # Add an item that is not part of the kit, then save again.
    send "give $A minecraft:netherite_ingot 1"
    sleep 1
    score_probe KSAVE2 "execute as $A run kit save"
    expect_score KSAVE2 0 10 "extra kit item rejected" || return 1

    score_probe KLEAVE "execute as $A run duel leave"
    expect_score KLEAVE 1 10 "kit editor closed" || return 1
    wait_vault_gone "$A" 15 || return 1
    expect_item_count "$A" minecraft:emerald 6 10 "kit editor restored originals" e3 || return 1
    expect_item_count "$A" minecraft:netherite_ingot 0 10 "duped netherite did not survive" e4 || return 1
    return 0
}

# 4-bot bracket: signup, mutual exclusion, 3 bouts, champion + inventory restore.
scenario_tournament() {
    local b A
    for b in PT1 PT2 PT3 PT4; do
        spawn_bot "$b" || return 1
        LIVE_BOTS+=("$b")
        send "give $(real "$b") minecraft:diamond 3"
    done
    sleep 1

    send "relics start tourney_bracket sword"
    need "PvP Bracket Tournament starting in" 20 "bracket signup opens" || return 1
    need "Arena prepared" 30 "bracket arena pre-placed" || return 1

    for b in PT1 PT2 PT3 PT4; do
        score_probe "J_$b" "execute as $(real "$b") run tourney join"
        expect_score "J_$b" 1 10 "$b joined the bracket" || return 1
    done

    # Mutual exclusion while the tournament is live. Result 0 is the oracle;
    # /queue's rejection text is a player message and is dropped by Carpet.
    A=$(real PT1)
    score_probe MDUEL "execute as $A run duel $(real PT2) sword"
    expect_score MDUEL 0 10 "duels blocked during tournament" || return 1
    need "Finish your tournament before you duel" 10 "duel command refusal visible" || return 1
    score_probe MKIT "execute as $A run kit edit sword"
    expect_score MKIT 0 10 "kit editor blocked during tournament" || return 1
    need "Finish your tournament before you edit a kit" 10 "kit command refusal visible" || return 1
    score_probe MQUEUE "execute as $A run queue join unranked_sword"
    expect_score MQUEUE 0 10 "queue blocked during tournament" || return 1

    send "relics skip"
    need "PvP Bracket Tournament started" 60 "bracket started" || return 1

    local bout winner victim label champion="" attempt
    for attempt in 1 2 3; do
        need_n "(Semifinals|Finals): [A-Za-z0-9_]+ vs [A-Za-z0-9_]+" "$attempt" 90 \
            "bout $attempt announcement" || return 1
        bout=$(log_since | grep -aoE '(Semifinals|Finals): [A-Za-z0-9_]+ vs [A-Za-z0-9_]+' | tail -1)
        label=${bout%%:*}
        winner=$(printf '%s' "$bout" | sed -E 's/^[^:]+: ([A-Za-z0-9_]+) vs ([A-Za-z0-9_]+)$/\1/')
        victim=$(printf '%s' "$bout" | sed -E 's/^[^:]+: ([A-Za-z0-9_]+) vs ([A-Za-z0-9_]+)$/\2/')
        echo "  $label: $winner vs $victim -> $winner advances"
        sleep 7
        kill_with "$victim" "$winner"
        need_n "was eliminated from the bracket" "$attempt" 30 "bout $attempt resolved" || return 1
        champion="$winner"
    done
    need "Bracket complete" 60 "bracket champion announced" || return 1
    need "champion: $champion" 10 "champion is $champion" || return 1
    sleep 2

    # The champion receives a 6-diamond prize on top of the restored 3.
    expect_item_count "$champion" minecraft:diamond 9 15 "champion prize + restore" t1 || return 1
    for b in PT1 PT2 PT3 PT4; do
        [[ "$(real "$b")" == "$champion" ]] && continue
        expect_item_count "$(real "$b")" minecraft:diamond 3 15 "$b inventory restored" "t_$b" || return 1
    done
    return 0
}

# ----------------------------------------------------------------------
# log audit
# ----------------------------------------------------------------------

scan_log() {
    echo
    echo "--- log audit"
    # Expected, benign lines: fake-player connection noise, the deliberate
    # /spectate collision proof, and the disconnect lines our own /player kill
    # produces. Anything else that looks like an error fails the audit.
    local noise='StacklessClosedChannelException|Failed to deliver packet|Can.t keep up|Connection reset|lost connection|Disconnecting [A-Za-z0-9_]+|closed channel|Channel closed|Rejected execution|No player was found|left the game|You are not a spectator|commands.spectate'
    local bad
    bad=$(grep -anE "ERROR|Exception|NullPointerException|Unknown or incomplete command|No pending duel request|No arena is available|Could not start the duel|Failed to start|An unexpected error occurred" "$LOG" 2>/dev/null \
        | grep -avE "$noise" || true)
    if [[ -n "$bad" ]]; then
        echo "  unexpected log lines:"
        printf '%s\n' "$bad" | head -30 | sed 's/^/    /'
        LOG_SCAN_FAILED=1
    else
        echo "  no unexpected errors or stack traces"
    fi
    local warns
    warns=$(grep -acE "WARN" "$LOG" 2>/dev/null || true)
    echo "  warnings in log: ${warns:-0} (expected fake-player / lag noise only)"
}

# ----------------------------------------------------------------------
# main
# ----------------------------------------------------------------------

echo "Relicbound — Carpet staging playtest"
echo "repo: $REPO_ROOT"

[[ -f "$MOD_JAR" ]] || die "missing $MOD_JAR (run ./gradlew build first)"
prepare_cache
prepare_stage || die "could not prepare the staging directory"
start_server || die "staging server did not start"
prepare_world || die "world preparation failed"

run_scenario "boot / Carpet / mod load" scenario_boot
run_scenario "harness result-code oracle" scenario_oracle
run_scenario "1v1 request duel + ranked queue Elo + vault restore" scenario_duel_1v1
run_scenario "Best-of-three sumo ring-out" scenario_sumo_bo3
run_scenario "2v2 queue party + 3-player rejection + restore" scenario_party_2v2
run_scenario "spectate vault lifecycle" scenario_spectate
run_scenario "combat-log disconnect forfeit" scenario_combat_log
run_scenario "kit editor anti-dupe" scenario_kit_editor
run_scenario "4-bot tournament bracket + mutual exclusion" scenario_tournament

scan_log

echo
echo "================ CARPET PLAYTEST SCORECARD ================"
printf 'passed: %d\nfailed: %d\n' "$PASS_COUNT" "$FAIL_COUNT"
if (( FAIL_COUNT > 0 )); then
    printf 'failed scenarios:\n'
    printf '  - %s\n' "${FAILED_NAMES[@]}"
fi
if (( LOG_SCAN_FAILED > 0 )); then
    echo "log audit: FAIL (unexpected errors; see above)"
else
    echo "log audit: PASS"
fi
echo "==========================================================="

if (( FAIL_COUNT > 0 || LOG_SCAN_FAILED > 0 )); then
    exit 1
fi
exit 0

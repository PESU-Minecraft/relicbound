#!/usr/bin/env bash
#
# Launch one disposable, headless Fabric 26.2 client with the playtest bridge.
#
#   run-headless-client.sh <username> [bridgePort]   # start (background)
#   run-headless-client.sh stop <username>           # stop
#   run-headless-client.sh status <username>         # status
#
# The client connects straight to the staging server with --quickPlayMultiplayer.
# Nothing here touches the live server, the production pack or the allowlist.
#
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GRADLE_CACHE="${GRADLE_CACHE:-$HOME/.gradle/caches}"
LOOM_DIR="${LOOM_DIR:-$GRADLE_CACHE/fabric-loom/26.2}"
MODULES="${MODULES_CACHE:-$GRADLE_CACHE/modules-2/files-2.1}"
BRIDGE_JAR="$HERE/build/playtest-client-bridge.jar"

STAGING_SERVER="${STAGING_SERVER:-127.0.0.1:25575}"
DEFAULT_PORT="${BRIDGE_PORT:-25601}"
MEMORY="${CLIENT_MEMORY:-2G}"
ASSETS_DIR="${MC_ASSETS_DIR:-$GRADLE_CACHE/fabric-loom/assets}"
ASSET_INDEX="${MC_ASSET_INDEX:-26.2-32}"
MC_VERSION="${MC_VERSION:-26.2}"

die() { echo "ERROR: $*" >&2; exit 1; }
note() { echo "==> $*"; }

ACTION="start"
NAME=""
if [[ "${1:-}" == "stop" || "${1:-}" == "status" ]]; then
    ACTION="$1"
    NAME="${2:-}"
else
    NAME="${1:-}"
    if [[ -n "${2:-}" ]]; then
        DEFAULT_PORT="$2"
    fi
fi

[[ -n "$NAME" ]] || die "usage: $(basename "$0") <username> [bridgePort] | stop|status <username>"
[[ "$NAME" =~ ^[A-Za-z0-9_]{1,16}$ ]] || die "username must be 1-16 chars of [A-Za-z0-9_]"

GAME_DIR="${GAME_DIR:-$HERE/run/$NAME}"
LOG_DIR="$HERE/logs"
LOG="$LOG_DIR/$NAME.log"
PID_FILE="$HERE/run/$NAME.pid"
BRIDGE_PORT="$DEFAULT_PORT"

is_running() {
    [[ -f "$PID_FILE" ]] || return 1
    local pid
    pid="$(cat "$PID_FILE" 2>/dev/null || true)"
    [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null
}

kill_client() {
    local signal="$1"
    pkill "-$signal" -f "relicbound.playtest.client=$NAME" 2>/dev/null || true
    if [[ -f "$PID_FILE" ]]; then
        local pid
        pid="$(cat "$PID_FILE" 2>/dev/null || true)"
        if [[ -n "$pid" ]]; then
            kill "-$signal" "$pid" 2>/dev/null || true
        fi
    fi
}

case "$ACTION" in
    status)
        if is_running; then
            echo "$NAME: running (pid $(cat "$PID_FILE"), log $LOG)"
            exit 0
        fi
        echo "$NAME: not running"
        exit 1
        ;;
    stop)
        if ! is_running; then
            echo "$NAME: not running"
            rm -f "$PID_FILE"
            exit 0
        fi
        note "Stopping $NAME"
        kill_client TERM
        for _ in $(seq 1 40); do
            is_running || break
            sleep 0.25
        done
        if is_running; then
            note "Client did not exit cleanly; sending SIGKILL"
            kill_client KILL
        fi
        rm -f "$PID_FILE"
        echo "$NAME: stopped"
        exit 0
        ;;
esac

# ----------------------------------------------------------------------
# Start: verify prerequisites (read-only; never installs anything)
# ----------------------------------------------------------------------
command -v xvfb-run >/dev/null 2>&1 || die "xvfb-run is missing. Install the 'xvfb' OS package (also provides Xvfb) and re-run."
command -v Xvfb >/dev/null 2>&1 || die "Xvfb is missing. Install the 'xvfb' OS package."
[[ -f "$BRIDGE_JAR" ]] || die "bridge jar missing: $BRIDGE_JAR (run tools/playtest-client-bridge/build-bridge.sh first)"

MC_JAR=""
for candidate in \
    "$LOOM_DIR/minecraft-merged-26.2.jar" \
    "$LOOM_DIR/minecraft-merged.jar"; do
    if [[ -f "$candidate" ]]; then
        MC_JAR="$candidate"
        break
    fi
done
[[ -n "$MC_JAR" ]] || die "cached Minecraft $MC_VERSION merged jar not found under $LOOM_DIR"

LOADER_JAR="$(find "$MODULES/net.fabricmc/fabric-loader" -type f -name 'fabric-loader-*.jar' -print -quit 2>/dev/null)"
[[ -n "$LOADER_JAR" ]] || die "cached fabric-loader jar not found"

if [[ ! -f "$ASSETS_DIR/indexes/$ASSET_INDEX.json" ]]; then
    die "Minecraft assets/index $ASSET_INDEX not found at $ASSETS_DIR.
       Set MC_ASSETS_DIR=/path/to/assets, or populate the Loom asset cache once
       (e.g. by running the client through the project's normal dev task later).
       No assets were downloaded by this script."
fi

if is_running; then
    die "$NAME is already running (pid $(cat "$PID_FILE")); stop it first"
fi

# ----------------------------------------------------------------------
# Build the runtime classpath from the already-cached Loom/Gradle jars.
# ----------------------------------------------------------------------
LIB_GROUPS=(org.lwjgl com.mojang com.google.guava com.google.code.gson
    org.apache.commons org.apache.logging.log4j org.slf4j it.unimi.dsi
    net.java.jinput net.java.jutils net.sf.jopt-simple net.fabricmc io.netty
    org.joml ca.weblite com.github.oshi com.ibm.icu org.xerial blue.endless
    org.ow2.asm net.java.dev.jna commons-io commons-codec)

CP_PARTS=("$LOADER_JAR" "$MC_JAR")
for group in "${LIB_GROUPS[@]}"; do
    root="$MODULES/$group"
    [[ -d "$root" ]] || continue
    while IFS= read -r jar; do
        [[ -n "$jar" ]] || continue
        # Fabric API is loaded from <gameDir>/mods as the single umbrella jar;
        # keeping the individual module jars on the classpath would risk
        # duplicate mod ids once Loader expands the umbrella's nested jars.
        if [[ "$jar" == */net.fabricmc.fabric-api/* ]]; then
            continue
        fi
        CP_PARTS+=("$jar")
    done < <(find "$root" -type f -name '*.jar' \
        ! -name '*-sources.jar' ! -name '*-javadoc.jar' 2>/dev/null | sort)
done
CP="$(IFS=:; echo "${CP_PARTS[*]}")"

# ----------------------------------------------------------------------
# Stage the bridge + Fabric API umbrella + optional extra client mods.
# ----------------------------------------------------------------------
FAPI_UMBRELLA="$(find "$MODULES/net.fabricmc.fabric-api/fabric-api" -type f -name 'fabric-api-*.jar' ! -name '*-sources.jar' -print -quit 2>/dev/null)"
[[ -n "$FAPI_UMBRELLA" ]] || die "cached fabric-api umbrella jar not found"
MODS_DIR="$GAME_DIR/mods"
mkdir -p "$MODS_DIR"
rm -f "$MODS_DIR"/*.jar
ln -s "$BRIDGE_JAR" "$MODS_DIR/$(basename "$BRIDGE_JAR")" 2>/dev/null || cp "$BRIDGE_JAR" "$MODS_DIR/"
ln -s "$FAPI_UMBRELLA" "$MODS_DIR/$(basename "$FAPI_UMBRELLA")" 2>/dev/null || cp "$FAPI_UMBRELLA" "$MODS_DIR/"

# CLIENT_EXTRA_MODS is a colon-separated list of jars (or a directory of
# jars) staged alongside the bridge and Fabric API. Staging only.
if [[ -n "${CLIENT_EXTRA_MODS:-}" ]]; then
    IFS=':' read -r -a extra_mods <<<"$CLIENT_EXTRA_MODS"
    for extra in "${extra_mods[@]}"; do
        [[ -n "$extra" ]] || continue
        extra="$(realpath "$extra" 2>/dev/null || printf '%s' "$extra")"
        if [[ -d "$extra" ]]; then
            while IFS= read -r jarfile; do
                [[ -n "$jarfile" ]] || continue
                ln -s "$jarfile" "$MODS_DIR/$(basename "$jarfile")" 2>/dev/null \
                    || cp "$jarfile" "$MODS_DIR/"
            done < <(find "$extra" -maxdepth 1 -type f -name '*.jar' | sort)
        elif [[ -f "$extra" ]]; then
            ln -s "$extra" "$MODS_DIR/$(basename "$extra")" 2>/dev/null \
                || cp "$extra" "$MODS_DIR/"
        else
            die "CLIENT_EXTRA_MODS entry not found: $extra"
        fi
    done
fi

# ----------------------------------------------------------------------
# Low-impact video/audio defaults (only written when absent, so an explicit
# options.txt from the harness always wins).
# ----------------------------------------------------------------------
if [[ ! -f "$GAME_DIR/options.txt" ]]; then
    cat > "$GAME_DIR/options.txt" <<'EOF'
version:4325
renderDistance:2
simulationDistance:5
maxFps:20
enableVsync:false
graphicsMode:0
ao:false
particles:2
clouds:false
entityShadows:false
soundCategory_master:0.0
soundCategory_music:0.0
soundCategory_ambient:0.0
soundCategory_weather:0.0
narrator:0
guiScale:1
pauseOnLostFocus:false
tutorialStep:none
skipMultiplayerWarning:true
joinedFirstServer:true
onboardAccessibility:false
EOF
fi

# ----------------------------------------------------------------------
# Extract Linux natives once into the per-client game directory.
# ----------------------------------------------------------------------
NATIVES_DIR="$GAME_DIR/natives"
mkdir -p "$GAME_DIR" "$NATIVES_DIR" "$LOG_DIR" "$HERE/run"
if [[ -z "$(ls -A "$NATIVES_DIR" 2>/dev/null || true)" ]]; then
    note "Extracting Linux natives into $NATIVES_DIR"
    while IFS= read -r native_jar; do
        [[ -n "$native_jar" ]] || continue
        unzip -o -q "$native_jar" -d "$NATIVES_DIR" || true
    done < <(find "$MODULES" -type f -name '*-natives-linux.jar' 2>/dev/null | sort)
fi

UUID="$(
    python3 - "$NAME" <<'PY' 2>/dev/null || echo "00000000-0000-0000-0000-000000000000"
import sys, uuid
print(uuid.uuid5(uuid.NAMESPACE_DNS, "relicbound-playtest:" + sys.argv[1]))
PY
)"

JAVA_ARGS=(
    "-Xms512M"
    "-Xmx$MEMORY"
    "-Djava.library.path=$NATIVES_DIR"
    "-Dfabric.development=true"
    "-Dfabric.defaultModDistributionNamespace=official"
    "-Dfabric.defaultMixinRemapType=static"
    "-Drelicbound.playtest.bridgePort=$BRIDGE_PORT"
    "-Drelicbound.playtest.client=$NAME"
    "-Dlog4j2.formatMsgNoLookups=true"
    "-cp" "$CP"
    "net.fabricmc.loader.impl.launch.knot.KnotClient"
)

GAME_ARGS=(
    "--username" "$NAME"
    "--uuid" "$UUID"
    "--accessToken" "0"
    "--userType" "legacy"
    "--version" "$MC_VERSION"
    "--gameDir" "$GAME_DIR"
    "--assetsDir" "$ASSETS_DIR"
    "--assetIndex" "$ASSET_INDEX"
    "--width" "1280"
    "--height" "720"
    "--quickPlayMultiplayer" "$STAGING_SERVER"
)

note "Launching headless client '$NAME'"
echo "    server        : $STAGING_SERVER"
echo "    bridge        : http://127.0.0.1:$BRIDGE_PORT"
echo "    game dir      : $GAME_DIR"
echo "    mods          : $MODS_DIR (bridge + Fabric API)"
echo "    log           : $LOG"
echo "    memory        : -Xmx$MEMORY"
echo "    soft GL       : LIBGL_ALWAYS_SOFTWARE=1 (llvmpipe)"

nohup xvfb-run -a -s "-screen 0 1280x720x24" \
    env LIBGL_ALWAYS_SOFTWARE=1 \
        GALLIUM_DRIVER=llvmpipe \
        MESA_GL_VERSION_OVERRIDE=4.5 \
        MESA_GLSL_VERSION_OVERRIDE=450 \
        MESA_LOADER_DRIVER_OVERRIDE=llvmpipe \
    java "${JAVA_ARGS[@]}" "${GAME_ARGS[@]}" \
    >>"$LOG" 2>&1 &

CLIENT_PID=$!
echo "$CLIENT_PID" > "$PID_FILE"

sleep 3
if kill -0 "$CLIENT_PID" 2>/dev/null; then
    echo "$NAME: started (pid $CLIENT_PID)"
    echo "    tail -f $LOG"
else
    rm -f "$PID_FILE"
    echo "$NAME: exited immediately; last log lines:" >&2
    tail -n 40 "$LOG" >&2 || true
    exit 1
fi

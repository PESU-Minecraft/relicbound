#!/bin/sh
# One-command bootstrap for the PESU MC S4 / Relicbound Fabric 26.2 server.
#
# Run this from the server bundle folder (normally chaos-protocol-26.2/server/):
#   ./setup-server.sh
#
# It checks Java 25, downloads/installs the Fabric 26.2 server runtime and
# vanilla server jar, SHA-512-verifies every server mod, configures the bind
# IP/ports and voice-chat host, accepts the EULA, runs the static preflight,
# generates the world on first boot, installs the preloaded parkour dimension,
# and then optionally starts the server.
#
# Environment overrides:
#   JAVA_BIN=/path/to/java  XMS=6G  XMX=8G  RELICBOUND_JAR=/path/to/relicbound-1.0.0.jar
#   NON_INTERACTIVE=1  EULA_ACCEPT=1  SKIP_FIRST_BOOT=1  FIRST_BOOT_TIMEOUT=900
#   BIND_IP=127.0.0.1  SERVER_PORT=25565  VOICE_HOST=127.0.0.1  VOICE_PORT=24454
set -eu

BASE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cd "$BASE"

MC_VERSION="26.2"
LOADER_VERSION="0.20.1"
INSTALLER_VERSION="1.1.2"
INSTALLER_JAR="fabric-installer-${INSTALLER_VERSION}.jar"
INSTALLER_URL="https://maven.fabricmc.net/net/fabricmc/fabric-installer/${INSTALLER_VERSION}/${INSTALLER_JAR}"
INSTALLER_SHA512="3cbe7b69498c44d814fc95e71cd9ce9c12c45a9e1dcf01085cb3e9aaf6fe63134b701065167be1fa6e4c2df19dfa5400bc5b6b1b7fb5e99e334d24dcdca55c20"
CACHE_DIR="$BASE/.setup-cache"
PROPS="$BASE/server.properties"
VOICE_PROPS="$BASE/config/voicechat/voicechat-server.properties"
BOOT_LOG="$BASE/setup-first-boot.log"
BOOT_PID=""

info() { printf '[setup] %s\n' "$*"; }
warn() { printf '[setup] WARN: %s\n' "$*" >&2; }
die() { printf '[setup] ERROR: %s\n' "$*" >&2; exit 1; }

usage() {
    cat <<'EOF'
Usage: ./setup-server.sh [options]

Generates a ready-to-run PESU MC S4 / Relicbound Fabric 26.2 server in this
folder: Fabric runtime + vanilla server jar, all server mods, configs, first-boot
world generation, parkour dimension, EULA, and placeholder IP/port setup.

Options:
  --non-interactive      Use defaults/env values; never prompt.
  --accept-eula          Accept https://aka.ms/MinecraftEULA without prompting.
  --bind-ip ADDRESS      server-ip to bind (default 127.0.0.1; 0.0.0.0 = all interfaces).
  --port PORT            Minecraft game port (default 25565).
  --voice-host HOST      Public IP/domain clients use for Simple Voice Chat (default 127.0.0.1).
  --voice-port PORT      Simple Voice Chat UDP port (default 24454).
  --skip-first-boot      Skip automatic first boot/world generation.
  --start                Start the server after setup finishes.
  --no-start             Do not start the server after setup finishes.
  -h, --help             Show this help.

Environment equivalents: NON_INTERACTIVE, EULA_ACCEPT, BIND_IP, SERVER_PORT,
VOICE_HOST, VOICE_PORT, SKIP_FIRST_BOOT, FIRST_BOOT_TIMEOUT, JAVA_BIN, XMS, XMX,
RELICBOUND_JAR.
EOF
}

NON_INTERACTIVE="${NON_INTERACTIVE:-0}"
case "${EULA_ACCEPT:-0}" in 1|true|TRUE|yes|YES) EULA_ACCEPT=1 ;; *) EULA_ACCEPT=0 ;; esac
SKIP_FIRST_BOOT="${SKIP_FIRST_BOOT:-0}"
BIND_IP_ARG="${BIND_IP:-}"
PORT_OPT="${SERVER_PORT:-}"
VOICE_HOST_OPT="${VOICE_HOST:-}"
VOICE_PORT_OPT="${VOICE_PORT:-}"
START_AFTER="auto"
FIRST_BOOT_TIMEOUT="${FIRST_BOOT_TIMEOUT:-900}"

while [ "$#" -gt 0 ]; do
    case "$1" in
        -h|--help) usage; exit 0 ;;
        --non-interactive) NON_INTERACTIVE=1 ;;
        --accept-eula) EULA_ACCEPT=1 ;;
        --skip-first-boot) SKIP_FIRST_BOOT=1 ;;
        --start) START_AFTER=1 ;;
        --no-start) START_AFTER=0 ;;
        --bind-ip)
            [ "$#" -ge 2 ] || die "--bind-ip requires a value"
            BIND_IP_ARG=$2; shift
            ;;
        --bind-ip=*) BIND_IP_ARG=${1#*=} ;;
        --port)
            [ "$#" -ge 2 ] || die "--port requires a value"
            PORT_OPT=$2; shift
            ;;
        --port=*) PORT_OPT=${1#*=} ;;
        --voice-host)
            [ "$#" -ge 2 ] || die "--voice-host requires a value"
            VOICE_HOST_OPT=$2; shift
            ;;
        --voice-host=*) VOICE_HOST_OPT=${1#*=} ;;
        --voice-port)
            [ "$#" -ge 2 ] || die "--voice-port requires a value"
            VOICE_PORT_OPT=$2; shift
            ;;
        --voice-port=*) VOICE_PORT_OPT=${1#*=} ;;
        *) usage >&2; die "unknown option: $1" ;;
    esac
    shift
done

prop_value() {
    file=$1
    key=$2
    [ -f "$file" ] || return 0
    awk -v k="$key" 'index($0, k "=") == 1 { v = substr($0, length(k) + 2) } END { if (v != "") print v }' "$file"
}

set_prop() {
    file=$1
    key=$2
    val=$3
    [ -f "$file" ] || die "missing config file: $file"
    tmp="$file.setup.$$"
    awk -v k="$key" -v v="$val" '
        BEGIN { done = 0 }
        index($0, k "=") == 1 {
            if (!done) { print k "=" v; done = 1 }
            next
        }
        { print }
        END { if (!done) print k "=" v }
    ' "$file" > "$tmp"
    cat "$tmp" > "$file"
    rm -f "$tmp"
}

valid_port() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    [ "$1" -ge 1 ] && [ "$1" -le 65535 ]
}

validate_bind_ip() {
    case "$1" in
        '') return 1 ;;
        \**) return 1 ;;
        *[!A-Za-z0-9._:-]*) return 1 ;;
    esac
    return 0
}

validate_host() {
    case "$1" in ''|*[!A-Za-z0-9._:-]*) return 1 ;; esac
    return 0
}

ask() {
    # ask <prompt> <default> -> sets REPLY
    prompt=$1
    def=$2
    if [ "$NON_INTERACTIVE" = 1 ]; then
        REPLY=$def
        return 0
    fi
    printf '%s [%s]: ' "$prompt" "$def"
    if IFS= read -r REPLY; then :; else REPLY=""; fi
    [ -n "$REPLY" ] || REPLY=$def
}

check_requirements() {
    JAVA_BIN="${JAVA_BIN:-java}"
    command -v "$JAVA_BIN" >/dev/null 2>&1 || die "Java 25 was not found. Install Temurin/Microsoft OpenJDK 25 or set JAVA_BIN=/path/to/java."
    JVER=$("$JAVA_BIN" -version 2>&1 | head -n 1 || true)
    case "$JVER" in
        *'version "25'*|*'version 25'*) : ;;
        *) die "Java 25 is required for Minecraft ${MC_VERSION}, but JAVA_BIN=$JAVA_BIN reports: ${JVER:-unknown}. Install JDK 25 or set JAVA_BIN=/path/to/java25/bin/java." ;;
    esac
    info "Using Java: $JVER"

    for tool in curl sha512sum tar awk; do
        command -v "$tool" >/dev/null 2>&1 || die "Required tool '$tool' not found. On Debian/Ubuntu install curl/coreutils; on macOS with Homebrew: brew install coreutils curl."
    done

    for f in "$PROPS" "$VOICE_PROPS" "$BASE/mods-manifest.tsv" "$BASE/sync-mods.sh" \
             "$BASE/preflight-world.sh" "$BASE/install-parkour-dimension.sh" \
             "$BASE/parkour-world/parkour-regions.tar.gz"; do
        [ -f "$f" ] || die "Missing server bundle file: $f. Run setup-server.sh from a complete server bundle."
    done
}

accept_eula() {
    if [ -f "$BASE/eula.txt" ] && grep -qi '^[[:space:]]*eula[[:space:]]*=[[:space:]]*true' "$BASE/eula.txt"; then
        info "Minecraft EULA already accepted (eula.txt)."
        return 0
    fi
    if [ "$EULA_ACCEPT" != 1 ]; then
        if [ "$NON_INTERACTIVE" = 1 ]; then
            die "Minecraft EULA not accepted. Review https://aka.ms/MinecraftEULA and re-run with --accept-eula."
        fi
        printf 'Accept the Minecraft EULA (https://aka.ms/MinecraftEULA)? [y/N]: '
        if IFS= read -r ans; then :; else ans=""; fi
        case "$ans" in
            y|Y|yes|YES) EULA_ACCEPT=1 ;;
            *) die "Minecraft EULA not accepted; setup stopped." ;;
        esac
    fi
    printf 'eula=true\n' > "$BASE/eula.txt"
    info "Accepted Minecraft EULA (eula.txt)."
}

install_fabric() {
    if [ -s "$BASE/fabric-server-launch.jar" ] && [ -s "$BASE/server.jar" ]; then
        info "Fabric runtime already present (fabric-server-launch.jar + server.jar); skipping installer."
        return 0
    fi
    mkdir -p "$CACHE_DIR"
    INSTALLER="$CACHE_DIR/$INSTALLER_JAR"
    if [ ! -f "$INSTALLER" ] || [ "$(sha512sum "$INSTALLER" | awk '{print $1}')" != "$INSTALLER_SHA512" ]; then
        info "Downloading Fabric installer ${INSTALLER_VERSION}..."
        tmp="$INSTALLER.tmp.$$"
        if ! curl -fL --retry 3 --connect-timeout 20 -o "$tmp" "$INSTALLER_URL"; then
            rm -f "$tmp"
            die "Could not download Fabric installer from $INSTALLER_URL"
        fi
        actual=$(sha512sum "$tmp" | awk '{print $1}')
        if [ "$actual" != "$INSTALLER_SHA512" ]; then
            rm -f "$tmp"
            die "Fabric installer SHA-512 mismatch (got $actual)"
        fi
        mv "$tmp" "$INSTALLER"
    fi

    info "Installing Fabric ${MC_VERSION} (loader ${LOADER_VERSION}) and vanilla server jar..."
    LOG="$CACHE_DIR/fabric-installer.log"
    if ! "$JAVA_BIN" -jar "$INSTALLER" server -dir "$BASE" -mcversion "$MC_VERSION" -loader "$LOADER_VERSION" -downloadMinecraft > "$LOG" 2>&1; then
        tail -n 40 "$LOG" >&2 || true
        die "Fabric server install failed (see $LOG)"
    fi
    [ -s "$BASE/fabric-server-launch.jar" ] || die "Fabric installer did not create fabric-server-launch.jar (see $LOG)"
    [ -s "$BASE/server.jar" ] || die "Fabric installer did not create server.jar (see $LOG)"
    info "Fabric server runtime installed."
}

sync_mods() {
    if [ -n "${RELICBOUND_JAR:-}" ]; then
        [ -f "$RELICBOUND_JAR" ] || die "RELICBOUND_JAR does not exist: $RELICBOUND_JAR"
        mkdir -p "$BASE/mods"
        if [ "$RELICBOUND_JAR" != "$BASE/mods/relicbound-1.0.0.jar" ]; then
            cp "$RELICBOUND_JAR" "$BASE/mods/relicbound-1.0.0.jar"
        fi
    fi
    if [ ! -f "$BASE/relicbound-1.0.0.jar" ] && [ ! -f "$BASE/mods/relicbound-1.0.0.jar" ] && \
       [ ! -f "$BASE/dist/relicbound-1.0.0.jar" ] && [ ! -f "$BASE/../dist/relicbound-1.0.0.jar" ]; then
        die "relicbound-1.0.0.jar not found. Run setup-server.sh from the repo's server/ folder, copy dist/relicbound-1.0.0.jar beside this script or into mods/, or set RELICBOUND_JAR=/path/to/relicbound-1.0.0.jar."
    fi
    info "Downloading and SHA-512-verifying server mods from mods-manifest.tsv (first run downloads ~hundreds of MB)..."
    if ! sh "$BASE/sync-mods.sh"; then
        die "sync-mods.sh failed; fix the reported file/network error and re-run setup-server.sh."
    fi
}

configure_server() {
    cur_ip=$(prop_value "$PROPS" server-ip)
    case "$cur_ip" in
        ''|*YOUR_SERVER_IP_HERE*) def_ip="127.0.0.1" ;;
        *) def_ip=$cur_ip ;;
    esac
    cur_port=$(prop_value "$PROPS" server-port)
    if valid_port "$cur_port"; then def_port=$cur_port; else def_port=25565; fi
    cur_vhost=$(prop_value "$VOICE_PROPS" voice_host)
    case "$cur_vhost" in
        ''|*YOUR_SERVER_IP_HERE*) def_vhost="127.0.0.1" ;;
        *) def_vhost=$cur_vhost ;;
    esac
    cur_vport=$(prop_value "$VOICE_PROPS" port)
    if valid_port "$cur_vport"; then def_vport=$cur_vport; else def_vport=24454; fi

    if [ -n "$BIND_IP_ARG" ]; then BIND_IP=$BIND_IP_ARG; else ask "Server bind IP (0.0.0.0 = all interfaces; 127.0.0.1 = local only)" "$def_ip"; BIND_IP=$REPLY; fi
    validate_bind_ip "$BIND_IP" || die "Invalid bind IP '$BIND_IP'. Use an IP like 127.0.0.1, 0.0.0.0, or a specific interface address (not *)."

    if [ -n "$PORT_OPT" ]; then SERVER_PORT=$PORT_OPT; else ask "Minecraft server port" "$def_port"; SERVER_PORT=$REPLY; fi
    valid_port "$SERVER_PORT" || die "Invalid server port '$SERVER_PORT' (expected 1-65535)."

    if [ -n "$VOICE_HOST_OPT" ]; then VOICE_HOST=$VOICE_HOST_OPT; else ask "Public IP/domain clients use for voice chat" "$def_vhost"; VOICE_HOST=$REPLY; fi
    validate_host "$VOICE_HOST" || die "Invalid voice host '$VOICE_HOST' (use an IP, hostname, or hostname:port without spaces)."

    if [ -n "$VOICE_PORT_OPT" ]; then VOICE_PORT=$VOICE_PORT_OPT; else ask "Simple Voice Chat UDP port" "$def_vport"; VOICE_PORT=$REPLY; fi
    valid_port "$VOICE_PORT" || die "Invalid voice port '$VOICE_PORT' (expected 1-65535)."

    if [ "$BIND_IP" = "0.0.0.0" ] || [ "$BIND_IP" = "::" ]; then VOICE_BIND="*"; else VOICE_BIND=$BIND_IP; fi

    set_prop "$PROPS" server-ip "$BIND_IP"
    set_prop "$PROPS" server-port "$SERVER_PORT"
    set_prop "$PROPS" query.port "$SERVER_PORT"
    set_prop "$VOICE_PROPS" bind_address "$VOICE_BIND"
    set_prop "$VOICE_PROPS" voice_host "$VOICE_HOST"
    set_prop "$VOICE_PROPS" port "$VOICE_PORT"

    if grep -q 'YOUR_SERVER_IP_HERE' "$PROPS" "$VOICE_PROPS"; then
        die "A YOUR_SERVER_IP_HERE placeholder remains in server.properties or config/voicechat/voicechat-server.properties; edit it manually."
    fi
    info "Configured server-ip=${BIND_IP}, server-port=${SERVER_PORT}, voice_host=${VOICE_HOST}, voice-port=${VOICE_PORT}."
}

ensure_state_files() {
    [ -f "$BASE/ops.json" ] || printf '[]\n' > "$BASE/ops.json"
    [ -f "$BASE/whitelist.json" ] || printf '[]\n' > "$BASE/whitelist.json"
}

run_preflight() {
    info "Running launch-readiness preflight..."
    if ! sh "$BASE/preflight-world.sh" "$@"; then
        die "preflight-world.sh reported FAIL. Fix the issue above before starting the server."
    fi
}

cleanup_boot() {
    if [ -n "$BOOT_PID" ] && kill -0 "$BOOT_PID" 2>/dev/null; then
        printf 'stop\n' >> "$BASE/server.in" 2>/dev/null || true
        sleep 5
        kill "$BOOT_PID" 2>/dev/null || true
    fi
}

first_boot() {
    if [ -f "$BASE/world/level.dat" ]; then
        info "World already exists (world/level.dat); skipping first-boot generation."
        if [ ! -f "$BASE/world/dimensions/relicbound/parkour/region/r.0.0.mca" ]; then
            info "Installing preloaded parkour dimension into existing world..."
            sh "$BASE/install-parkour-dimension.sh" "$BASE/world" || die "install-parkour-dimension.sh failed"
        fi
        return 0
    fi
    if [ "$SKIP_FIRST_BOOT" = 1 ]; then
        warn "Skipping first boot (--skip-first-boot). Run ./start.sh once to generate world/, then run: sh install-parkour-dimension.sh world"
        return 0
    fi

    if [ -e "$BASE/world" ]; then
        die "world/ exists but world/level.dat is missing. Move or remove the incomplete world/ directory, then re-run setup-server.sh."
    fi
    info "Starting first boot to generate world/ (can take several minutes; log: $BOOT_LOG)..."
    : > "$BOOT_LOG"
    "$BASE/run-server.sh" > "$BOOT_LOG" 2>&1 &
    BOOT_PID=$!
    trap 'cleanup_boot' INT TERM

    elapsed=0
    while ! grep -q 'Done (' "$BOOT_LOG" 2>/dev/null; do
        if ! kill -0 "$BOOT_PID" 2>/dev/null; then
            wait "$BOOT_PID" 2>/dev/null || true
            BOOT_PID=""
            tail -n 60 "$BOOT_LOG" >&2 || true
            die "Server exited during first boot before reaching Done (see $BOOT_LOG)."
        fi
        if [ "$elapsed" -ge "$FIRST_BOOT_TIMEOUT" ]; then
            cleanup_boot
            BOOT_PID=""
            tail -n 60 "$BOOT_LOG" >&2 || true
            die "Timed out waiting for first boot after ${FIRST_BOOT_TIMEOUT}s (see $BOOT_LOG)."
        fi
        sleep 2
        elapsed=$((elapsed + 2))
    done

    info "World generated; applying starter world border and stopping first boot..."
    printf 'worldborder center 0 0\n' >> "$BASE/server.in"
    sleep 1
    printf 'worldborder set 20000\n' >> "$BASE/server.in"
    sleep 1
    printf 'stop\n' >> "$BASE/server.in"
    waited=0
    while kill -0 "$BOOT_PID" 2>/dev/null; do
        if [ "$waited" -ge 180 ]; then
            warn "First-boot shutdown is taking too long; terminating launcher."
            kill "$BOOT_PID" 2>/dev/null || true
            break
        fi
        sleep 2
        waited=$((waited + 2))
    done
    status=0
    wait "$BOOT_PID" || status=$?
    BOOT_PID=""
    trap - INT TERM
    if [ "$status" -ne 0 ]; then
        warn "First-boot process exited with status $status; check $BOOT_LOG."
    fi
    [ -f "$BASE/world/level.dat" ] || die "First boot did not create world/level.dat (see $BOOT_LOG)."

    info "Installing preloaded parkour dimension into world/..."
    sh "$BASE/install-parkour-dimension.sh" "$BASE/world" || die "install-parkour-dimension.sh failed"
    info "First boot complete."
}

main() {
    info "PESU MC S4 / Relicbound server setup in $BASE"
    check_requirements
    configure_server
    accept_eula
    install_fabric
    sync_mods
    ensure_state_files
    run_preflight
    first_boot
    if [ -f "$BASE/world/level.dat" ]; then
        run_preflight "$BASE/world"
    fi

    info "Setup complete."
    printf '\n  Start server:  cd %s && ./start.sh\n' "$BASE"
    printf '  Console FIFO:  printf '\''list\\n'\'' >> %s/server.in\n' "$BASE"
    printf '  Stop server:   printf '\''stop\\n'\'' >> %s/server.in\n' "$BASE"
    printf '  Memory:        XMS=4G XMX=6G ./start.sh  (defaults: 6G/8G)\n\n'

    if [ "$START_AFTER" = "auto" ]; then
        if [ "$NON_INTERACTIVE" = 0 ]; then
            printf 'Start the server now? [Y/n]: '
            if IFS= read -r ans; then :; else ans="n"; fi
            case "$ans" in ''|y|Y|yes|YES) START_AFTER=1 ;; *) START_AFTER=0 ;; esac
        else
            START_AFTER=0
        fi
    fi
    if [ "$START_AFTER" = 1 ]; then
        info "Starting server (Ctrl+C to stop)..."
        exec "$BASE/start.sh"
    fi
    info "Done. Run ./start.sh when ready."
}

main

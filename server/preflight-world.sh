#!/bin/sh
# Relicbound launch-readiness preflight (POSIX sh).
#
# Static checks against the server bundle plus optional world-state checks:
#   sh server/preflight-world.sh [WORLD_DIR]
#   WORLD_DIR=/srv/minecraft/pesu-mc-s4/world sh server/preflight-world.sh
#
# Override SERVER_DIR to point at another server bundle (tests/fixtures).
# Checks:
#   - server.properties: wover\:normal, distances 12/12, max-players=100,
#     max-world-size>=20000, whitelist disabled by default, rcon/query disabled, op level 2
#   - OPAC default player config has all four party sharing flags true; a world
#     serverconfig copy (when present) must match
#   - parkour archive contains the 4 expected region files; world parkour region
#     files are present/non-empty when installed; install script exists
#   - relicbound.json sky arena coords 1600/230/-1600 and operator next steps
#   - optional worldborder.dat NBT (via python3 stdlib) diameter >= ~19000 and
#     centered near 0,0
# Prints PASS/WARN/FAIL lines and a summary; exits nonzero if any FAIL.
set -eu

usage() {
    echo "Usage: $0 [WORLD_DIR]" >&2
    echo "       WORLD_DIR=<path> $0" >&2
}

case "${1:-}" in
    -h|--help)
        usage
        exit 0
        ;;
esac
if [ "$#" -gt 1 ]; then
    usage
    exit 2
fi

BASE=${SERVER_DIR:-$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)}
if [ "$#" -eq 1 ]; then
    WORLD_DIR=$1
else
    WORLD_DIR=${WORLD_DIR:-}
fi

PASS_COUNT=0
WARN_COUNT=0
FAIL_COUNT=0

pass() {
    PASS_COUNT=$((PASS_COUNT + 1))
    printf 'PASS: %s\n' "$*"
}
warn() {
    WARN_COUNT=$((WARN_COUNT + 1))
    printf 'WARN: %s\n' "$*"
}
fail() {
    FAIL_COUNT=$((FAIL_COUNT + 1))
    printf 'FAIL: %s\n' "$*"
}
info() {
    printf 'INFO: %s\n' "$*"
}

PROPS="$BASE/server.properties"
prop() {
    key=$1
    sed -n "s/^[[:space:]]*${key}[[:space:]]*=[[:space:]]*//p" "$PROPS" 2>/dev/null | tail -n 1 | tr -d '\r'
}

check_prop_eq() {
    key=$1
    expected=$2
    label=${3:-$1}
    value=$(prop "$key")
    if [ "$value" = "$expected" ]; then
        pass "server.properties $label=$expected"
    else
        fail "server.properties $label expected '$expected' (got '${value:-<missing>}')"
    fi
}

# --- server.properties -----------------------------------------------------
if [ ! -f "$PROPS" ]; then
    fail "missing server.properties at $PROPS"
else
    LEVEL_TYPE=$(prop level-type)
    LEVEL_TYPE_NORM=$(printf '%s' "$LEVEL_TYPE" | sed 's/\\:/:/g')
    if [ "$LEVEL_TYPE_NORM" = "wover:normal" ]; then
        pass "server.properties level-type=$LEVEL_TYPE (wover:normal)"
    else
        fail "server.properties level-type expected 'wover\\:normal' / 'wover:normal' (got '${LEVEL_TYPE:-<missing>}')"
    fi
    check_prop_eq simulation-distance 12 "simulation-distance"
    check_prop_eq view-distance 12 "view-distance"
    check_prop_eq max-players 100 "max-players"
    check_prop_eq white-list false "white-list"
    check_prop_eq enforce-whitelist false "enforce-whitelist"
    check_prop_eq enable-rcon false "enable-rcon"
    check_prop_eq enable-query false "enable-query"

    MAX_WORLD_SIZE=$(prop max-world-size)
    case "$MAX_WORLD_SIZE" in
        ''|*[!0-9]*)
            fail "server.properties max-world-size expected integer >= 20000 (got '${MAX_WORLD_SIZE:-<missing>}')"
            ;;
        *)
            if [ "$MAX_WORLD_SIZE" -ge 20000 ]; then
                pass "server.properties max-world-size=$MAX_WORLD_SIZE (>=20000)"
            else
                fail "server.properties max-world-size expected >=20000 (got $MAX_WORLD_SIZE)"
            fi
            ;;
    esac

    OP_LEVEL=$(prop op-permission-level)
    if [ "$OP_LEVEL" = "2" ]; then
        pass "server.properties op-permission-level=2"
    else
        fail "server.properties op-permission-level expected 2 (got '${OP_LEVEL:-<missing>}')"
    fi
fi

# --- OPAC default player config (and optional world copy) ------------------
OPAC_FLAGS="shareLocationWithParty shareLocationWithMutualAllyParties receiveLocationsFromParty receiveLocationsFromMutualAllyParties"
toml_flag_true() {
    file=$1
    key=$2
    awk -v k="$key" '
        $0 ~ "^[[:space:]]*" k "[[:space:]]*=[[:space:]]*true([[:space:]]*(#.*)?)?[[:space:]]*$" { found = 1 }
        END { exit found ? 0 : 1 }
    ' "$file"
}
missing_toml_flags() {
    file=$1
    out=""
    for key in $OPAC_FLAGS; do
        if ! toml_flag_true "$file" "$key"; then
            out="$out $key"
        fi
    done
    printf '%s' "$out"
}

OPAC_DEFAULT="$BASE/defaultconfigs/openpartiesandclaims-default-player-config.toml"
if [ ! -f "$OPAC_DEFAULT" ]; then
    fail "missing OPAC default player config: $OPAC_DEFAULT"
else
    MISSING=$(missing_toml_flags "$OPAC_DEFAULT")
    if [ -z "$MISSING" ]; then
        pass "OPAC default player config sets all four party sharing flags true"
    else
        fail "OPAC default player config flags not true:$MISSING ($OPAC_DEFAULT)"
    fi
fi

# --- parkour dimension -----------------------------------------------------
EXPECTED_REGIONS="r.0.-1.mca r.0.0.mca r.1.1.mca r.1.2.mca"
PARKOUR_ARCHIVE="$BASE/parkour-world/parkour-regions.tar.gz"
if [ ! -f "$PARKOUR_ARCHIVE" ]; then
    fail "missing parkour archive: $PARKOUR_ARCHIVE"
else
    if ! PARKOUR_LIST=$(tar -tzf "$PARKOUR_ARCHIVE" 2>/dev/null); then
        fail "parkour archive is unreadable: $PARKOUR_ARCHIVE"
    else
        MISSING=""
        for region in $EXPECTED_REGIONS; do
            if ! printf '%s\n' "$PARKOUR_LIST" | grep -Fxq "$region"; then
                MISSING="$MISSING $region"
            fi
        done
        if [ -z "$MISSING" ]; then
            pass "parkour archive contains all 4 expected region files"
        else
            fail "parkour archive missing region files:$MISSING"
        fi
    fi
fi

INSTALL_PARKOUR="$BASE/install-parkour-dimension.sh"
if [ ! -f "$INSTALL_PARKOUR" ]; then
    fail "missing install-parkour-dimension.sh at $INSTALL_PARKOUR"
elif [ -x "$INSTALL_PARKOUR" ]; then
    pass "install-parkour-dimension.sh exists and is executable"
else
    warn "install-parkour-dimension.sh exists but is not executable"
fi

# --- optional WORLD_DIR checks ---------------------------------------------
WORLD_OK=0
if [ -n "$WORLD_DIR" ]; then
    if [ -d "$WORLD_DIR" ]; then
        WORLD_OK=1
    else
        fail "WORLD_DIR does not exist or is not a directory: $WORLD_DIR"
    fi
else
    info "WORLD_DIR not set; skipping world-state checks (pass [WORLD_DIR] or set WORLD_DIR)"
fi

if [ "$WORLD_OK" -eq 1 ]; then
    WORLD_OPAC="$WORLD_DIR/serverconfig/openpartiesandclaims-default-player-config.toml"
    if [ -f "$WORLD_OPAC" ]; then
        MISSING=$(missing_toml_flags "$WORLD_OPAC")
        if [ -z "$MISSING" ]; then
            pass "world OPAC serverconfig copy matches defaults (four flags true)"
        else
            fail "world OPAC serverconfig copy is stale; flags not true:$MISSING ($WORLD_OPAC)"
        fi
    else
        warn "world OPAC serverconfig copy not found: $WORLD_OPAC (fresh worlds seed from defaultconfigs)"
    fi

    WORLD_PARKOUR="$WORLD_DIR/dimensions/relicbound/parkour/region"
    if [ -d "$WORLD_PARKOUR" ]; then
        MISSING=""
        EMPTY=""
        for region in $EXPECTED_REGIONS; do
            if [ ! -f "$WORLD_PARKOUR/$region" ]; then
                MISSING="$MISSING $region"
            elif [ ! -s "$WORLD_PARKOUR/$region" ]; then
                EMPTY="$EMPTY $region"
            fi
        done
        if [ -z "$MISSING$EMPTY" ]; then
            pass "world parkour region has all 4 non-empty .mca files"
        else
            fail "world parkour regions incomplete at $WORLD_PARKOUR (missing:${MISSING:- none}; empty:${EMPTY:- none})"
        fi
    else
        warn "world parkour region directory not found: $WORLD_PARKOUR (run install-parkour-dimension.sh <world>)"
    fi
fi

# --- sky arena coordinates from relicbound.json ----------------------------
RELIC_CONFIG="$BASE/config/relicbound.json"
ARENA_X=""
ARENA_Y=""
ARENA_Z=""
if [ ! -f "$RELIC_CONFIG" ]; then
    fail "missing server config: $RELIC_CONFIG"
else
    if command -v python3 >/dev/null 2>&1; then
        PARSED=""
        if PARSED=$(python3 - "$RELIC_CONFIG" <<'PY'
import json
import sys

try:
    with open(sys.argv[1], "r", encoding="utf-8") as f:
        cfg = json.load(f)
except Exception:
    sys.exit(1)
for key in ("arenaX", "arenaY", "arenaZ"):
    if key not in cfg:
        sys.exit(1)
print(cfg["arenaX"], cfg["arenaY"], cfg["arenaZ"])
PY
        ); then
            ARENA_X=$(printf '%s\n' "$PARSED" | awk '{print $1}')
            ARENA_Y=$(printf '%s\n' "$PARSED" | awk '{print $2}')
            ARENA_Z=$(printf '%s\n' "$PARSED" | awk '{print $3}')
        else
            ARENA_X=""
            ARENA_Y=""
            ARENA_Z=""
        fi
    else
        ARENA_X=$(sed -n 's/.*"arenaX"[[:space:]]*:[[:space:]]*\(-\{0,1\}[0-9][0-9]*\).*/\1/p' "$RELIC_CONFIG" | head -n 1)
        ARENA_Y=$(sed -n 's/.*"arenaY"[[:space:]]*:[[:space:]]*\(-\{0,1\}[0-9][0-9]*\).*/\1/p' "$RELIC_CONFIG" | head -n 1)
        ARENA_Z=$(sed -n 's/.*"arenaZ"[[:space:]]*:[[:space:]]*\(-\{0,1\}[0-9][0-9]*\).*/\1/p' "$RELIC_CONFIG" | head -n 1)
    fi
    if [ "$ARENA_X" = "1600" ] && [ "$ARENA_Y" = "230" ] && [ "$ARENA_Z" = "-1600" ]; then
        pass "relicbound.json sky arena coords arenaX/Y/Z=1600/230/-1600"
    else
        fail "relicbound.json sky arena coords expected arenaX/Y/Z=1600/230/-1600 (got ${ARENA_X:-?}/${ARENA_Y:-?}/${ARENA_Z:-?})"
    fi
fi

# --- optional worldborder.dat NBT verification -----------------------------
if [ "$WORLD_OK" -eq 1 ]; then
    WB_FILE="$WORLD_DIR/data/worldborder.dat"
    if [ ! -f "$WB_FILE" ]; then
        warn "worldborder.dat not found at $WB_FILE; apply worldborder center 0 0 / worldborder set 20000 on first boot"
    elif ! command -v python3 >/dev/null 2>&1; then
        warn "worldborder.dat present but python3 is unavailable; verify with /worldborder get"
    else
        WB_OUT=""
        if WB_OUT=$(python3 - "$WB_FILE" <<'PY'
import gzip
import struct
import sys


def fail(message):
    print("ERR " + message)
    sys.exit(2)


path = sys.argv[1]
try:
    with open(path, "rb") as f:
        raw = f.read()
    data = gzip.decompress(raw) if raw[:2] == b"\x1f\x8b" else raw
except Exception as exc:
    fail("read: %s" % exc)

pos = 0


def read(fmt):
    global pos
    size = struct.calcsize(fmt)
    if pos + size > len(data):
        raise ValueError("truncated NBT")
    value = struct.unpack_from(fmt, data, pos)[0]
    pos += size
    return value


def read_string():
    global pos
    length = read(">H")
    if pos + length > len(data):
        raise ValueError("truncated string")
    value = data[pos:pos + length].decode("utf-8", "replace")
    pos += length
    return value


def payload(tag):
    global pos
    if tag == 1:
        return read(">b")
    if tag == 2:
        return read(">h")
    if tag == 3:
        return read(">i")
    if tag == 4:
        return read(">q")
    if tag == 5:
        return read(">f")
    if tag == 6:
        return read(">d")
    if tag == 7:
        length = read(">i")
        if length < 0 or pos + length > len(data):
            raise ValueError("bad byte array")
        value = data[pos:pos + length]
        pos += length
        return value
    if tag == 8:
        return read_string()
    if tag == 9:
        element = read(">b")
        length = read(">i")
        if length < 0 or length > 10000000:
            raise ValueError("bad list length")
        return [payload(element) for _ in range(length)]
    if tag == 10:
        out = {}
        while True:
            child = read(">b")
            if child == 0:
                break
            name = read_string()
            out[name] = payload(child)
        return out
    if tag == 11:
        length = read(">i")
        if length < 0 or pos + 4 * length > len(data):
            raise ValueError("bad int array")
        pos += 4 * length
        return None
    if tag == 12:
        length = read(">i")
        if length < 0 or pos + 8 * length > len(data):
            raise ValueError("bad long array")
        pos += 8 * length
        return None
    raise ValueError("unsupported tag %d" % tag)


try:
    root_type = read(">b")
    if root_type != 10:
        raise ValueError("root is not a compound")
    read_string()
    root = payload(root_type)
except Exception as exc:
    fail("parse: %s" % exc)

found = {}


def walk(node):
    if isinstance(node, dict):
        for key, value in node.items():
            if key in ("BorderSize", "BorderCenterX", "BorderCenterZ") and key not in found:
                found[key] = value
            walk(value)
    elif isinstance(node, list):
        for item in node:
            walk(item)


walk(root)
try:
    size = float(found["BorderSize"])
    center_x = float(found["BorderCenterX"])
    center_z = float(found["BorderCenterZ"])
except Exception as exc:
    fail("missing border fields: %s" % exc)
print("%.6f %.6f %.6f" % (size, center_x, center_z))
PY
        ); then
            WB_SIZE=$(printf '%s\n' "$WB_OUT" | awk '{print $1}')
            WB_CX=$(printf '%s\n' "$WB_OUT" | awk '{print $2}')
            WB_CZ=$(printf '%s\n' "$WB_OUT" | awk '{print $3}')
            if awk -v v="$WB_SIZE" 'BEGIN { exit !(v + 0 >= 19000) }'; then
                pass "worldborder.dat diameter=${WB_SIZE} (>=19000)"
            else
                fail "worldborder.dat diameter=${WB_SIZE} is below ~19000; run worldborder set 20000"
            fi
            if awk -v x="$WB_CX" -v z="$WB_CZ" 'BEGIN { ax = x < 0 ? -x : x; az = z < 0 ? -z : z; exit !(ax <= 1000 && az <= 1000) }'; then
                pass "worldborder.dat centered near 0,0 (center ${WB_CX}, ${WB_CZ})"
            else
                fail "worldborder.dat center (${WB_CX}, ${WB_CZ}) is not near 0,0; run worldborder center 0 0"
            fi
        else
            warn "worldborder.dat present but could not be parsed as NBT with python3; verify with /worldborder get"
        fi
    fi
fi

# --- operator next steps ---------------------------------------------------
if [ -n "$ARENA_X" ] && [ -n "$ARENA_Y" ] && [ -n "$ARENA_Z" ]; then
    AX=$ARENA_X; AY=$ARENA_Y; AZ=$ARENA_Z
else
    AX=1600; AY=230; AZ=-1600
fi
CLAIM_X1=1400
CLAIM_Z1=-1800
CLAIM_X2=1800
CLAIM_Z2=-1400
case "$AX" in
    ''|*[!0-9-]*) ;;
    *)
        case "$AZ" in
            ''|*[!0-9-]*) ;;
            *)
                if [ "$AX" -eq 1600 ] && [ "$AZ" -eq -1600 ]; then
                    CLAIM_X1=1400
                    CLAIM_Z1=-1800
                    CLAIM_X2=1800
                    CLAIM_Z2=-1400
                else
                    CLAIM_X1=$((AX - 200))
                    CLAIM_Z1=$((AZ - 200))
                    CLAIM_X2=$((AX + 200))
                    CLAIM_Z2=$((AZ + 200))
                fi
                ;;
        esac
        ;;
esac

echo
echo "Operator next steps (server console as OP):"
echo "  worldborder center 0 0"
echo "  worldborder set 20000"
echo "  worldborder get"
echo "  # OPAC sky-arena admin claim reservation around (${AX}, ${AY}, ${AZ}):"
echo "  /oclaims admin-mode"
echo "  /oclaims claim from-block-pos ${CLAIM_X1} ${CLAIM_Z1} to-block-pos ${CLAIM_X2} ${CLAIM_Z2} in minecraft:overworld"
echo "  # (adjust the claim bounds to cover the full protected sky-arena zone; see /oclaims help)"
echo "  # Chunky pre-gen: inner launch hub only (do not bulk-pre-gen the full border):"
echo "  chunky world minecraft:overworld"
echo "  chunky center 0 0"
echo "  chunky radius 2500"
echo "  chunky start"
echo "  chunky progress"
echo "  # Nether: chunky world minecraft:the_nether; chunky center 0 0; chunky radius 1250; chunky start; chunky progress"
echo "  # End:    chunky world minecraft:the_end; chunky center 0 0; chunky radius 1500; chunky start; chunky progress"

echo
printf 'Summary: PASS=%s WARN=%s FAIL=%s\n' "$PASS_COUNT" "$WARN_COUNT" "$FAIL_COUNT"
if [ "$FAIL_COUNT" -ne 0 ]; then
    echo "PREFLIGHT RESULT: FAIL"
    exit 1
fi
echo "PREFLIGHT RESULT: PASS"
exit 0

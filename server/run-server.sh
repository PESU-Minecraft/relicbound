#!/usr/bin/env bash
# Launch the self-contained PESU MC S4 Fabric 26.2 server from this folder.
#
# Console commands (same FIFO approach as the live server):
#   printf 'stop\n' >> "$(dirname "$0")/server.in"
#   printf 'list\n' >> "$(dirname "$0")/server.in"
#
# Optional environment overrides:
#   JAVA_BIN=/path/to/java   XMS=6G   XMX=8G
set -uo pipefail

DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR" || exit 1

JAVA_BIN="${JAVA_BIN:-java}"
XMS="${XMS:-6G}"
XMX="${XMX:-8G}"
FIFO="$DIR/server.in"

if ! command -v "$JAVA_BIN" >/dev/null 2>&1; then
  echo "[run-server.sh] Java 25 not found (JAVA_BIN=$JAVA_BIN)" >&2
  exit 127
fi

if grep -q 'YOUR_SERVER_IP_HERE' "$DIR/server.properties" \
    "$DIR/config/voicechat/voicechat-server.properties" 2>/dev/null; then
  echo "[run-server.sh] Replace YOUR_SERVER_IP_HERE placeholders first (run ./setup-server.sh, or edit server.properties and config/voicechat/voicechat-server.properties manually; see server/README.md)." >&2
  exit 2
fi

if [ ! -f "$DIR/fabric-server-launch.jar" ]; then
  echo "[run-server.sh] Missing fabric-server-launch.jar. Run ./setup-server.sh first (see server/README.md)." >&2
  exit 2
fi

# (Re)create the FIFO used as the console input queue.
if [ ! -p "$FIFO" ]; then
  rm -f "$FIFO"
  mkfifo "$FIFO"
fi

COPID=""
cleanup() {
  if [ -n "$COPID" ]; then
    kill "$COPID" 2>/dev/null || true
  fi
  rm -f "$FIFO"
}
trap cleanup EXIT INT TERM

# tail -n +1 -f gives us a long-lived reader on the FIFO; every append becomes a console line.
# (-n +1 avoids GNU tail discarding the first line written to a fresh FIFO.)
coproc INTAIL { exec tail -n +1 -f "$FIFO"; }
COPID=$INTAIL_PID

"$JAVA_BIN" \
  -Djava.net.preferIPv4Stack=true \
  -Xms"$XMS" -Xmx"$XMX" \
  -XX:+UseG1GC \
  -XX:+ParallelRefProcEnabled \
  -XX:MaxGCPauseMillis=200 \
  -XX:+UnlockExperimentalVMOptions \
  -XX:+DisableExplicitGC \
  -XX:+AlwaysPreTouch \
  -XX:G1NewSizePercent=30 \
  -XX:G1MaxNewSizePercent=40 \
  -XX:G1HeapRegionSize=8M \
  -XX:G1ReservePercent=20 \
  -XX:G1HeapWastePercent=5 \
  -XX:G1MixedGCCountTarget=4 \
  -XX:InitiatingHeapOccupancyPercent=15 \
  -XX:G1MixedGCLiveThresholdPercent=90 \
  -XX:G1RSetUpdatingPauseTimePercent=5 \
  -XX:SurvivorRatio=32 \
  -XX:+PerfDisableSharedMem \
  -XX:MaxTenuringThreshold=1 \
  -Dusing.aikars.flags=https://mcflags.emc.gs \
  -Daikars.new.flags=true \
  -jar fabric-server-launch.jar nogui \
  <&"${INTAIL[0]}"

STATUS=$?
echo "[run-server.sh] java exited with status $STATUS"
exit "$STATUS"

#!/usr/bin/env bash
# One-command launcher for the bundled PESU MC S4 server.
set -euo pipefail
DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
exec "$DIR/run-server.sh" "$@"

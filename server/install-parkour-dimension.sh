#!/bin/sh
# Installs the two preloaded relicbound:parkour regions (Parkour Line and
# Tryzz's Parkour Spiral) into a Minecraft world without touching the
# world's normal Overworld region folder.
#
# Usage:
#   sh server/install-parkour-dimension.sh <world_dir>
#
# Example:
#   sh server/install-parkour-dimension.sh /srv/minecraft/world
#
# The archive contains only:
#   r.0.-1.mca  r.0.0.mca   (Parkour Spiral, around 0,0)
#   r.1.1.mca   r.1.2.mca   (Parkour Line, around 1000,1000)
# They are extracted into:
#   <world_dir>/dimensions/relicbound/parkour/region/
# so the Overworld <world_dir>/dimensions/minecraft/overworld/region/ is never
# modified.

set -eu

if [ "$#" -ne 1 ]; then
    echo "Usage: sh $0 <world_dir>" >&2
    exit 2
fi

WORLD_DIR=$1
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ARCHIVE="$SCRIPT_DIR/parkour-world/parkour-regions.tar.gz"

if [ ! -f "$ARCHIVE" ]; then
    echo "ERROR: missing archive: $ARCHIVE" >&2
    exit 1
fi

if [ ! -d "$WORLD_DIR" ]; then
    echo "ERROR: world directory does not exist: $WORLD_DIR" >&2
    exit 1
fi

if [ ! -f "$WORLD_DIR/level.dat" ]; then
    echo "WARNING: $WORLD_DIR/level.dat was not found; is this the world root?" >&2
fi

DEST="$WORLD_DIR/dimensions/relicbound/parkour/region"
mkdir -p "$DEST"

# Extract only the four region files, flat, into the custom dimension folder.
tar -xzf "$ARCHIVE" -C "$DEST"

echo "[relicbound] Installed preloaded parkour regions into:"
echo "  $DEST"
echo "[relicbound] Overworld regions were not touched ($WORLD_DIR/dimensions/minecraft/overworld/region)."
echo "[relicbound] Restart the server (or reload the dimension) so the new chunks are discovered."

#!/bin/sh
# Populate server/mods with every server-required mod from the client pack
# (dist/PESU-MC-S4-26.2.mrpack), plus the Relicbound server extras.
# Verifies SHA-512 for every file. Safe to re-run; already-correct jars are skipped.
#
# `local:` manifest entries are resolved relative to this script's directory
# first, then fall back to:
#   $BASE/<local path>  $BASE/<filename>  $MODS/<filename>  $BASE/dist/<filename>  $BASE/../dist/<filename>
# so a standalone server deploy works whether the local JAR sits beside
# server.properties, is already staged in mods/, or remains in dist/.
set -eu

BASE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
MANIFEST="$BASE/mods-manifest.tsv"
MODS="$BASE/mods"
TAB=$(printf '\t')

[ -f "$MANIFEST" ] || { echo "missing $MANIFEST" >&2; exit 1; }
mkdir -p "$MODS"

# Every manifest filename is recorded here, then used to prune stale jars
# only after all rows have verified successfully.
expected="$BASE/.mods-expected.$$"
: > "$expected"
trap 'rm -f "$expected"' EXIT
trap 'exit 130' HUP INT TERM

fail=0
while IFS=$TAB read -r file size sha512 source url; do
    case "$file" in
        ''|\#*) continue ;;
    esac
    printf '%s\n' "$file" >> "$expected"

    dest="$MODS/$file"
    if [ -f "$dest" ]; then
        actual=$(sha512sum "$dest" | awk '{print $1}')
        if [ "$actual" = "$sha512" ]; then
            echo "ok    $file"
            continue
        fi
        echo "warn  $file has a different hash; replacing"
    fi

    tmp="$dest.download.$$"
    case "$url" in
        local:*)
            local_rel=${url#local:}
            src=""
            for candidate in "$BASE/$local_rel" "$BASE/$file" "$MODS/$file" "$BASE/dist/$file" "$BASE/../dist/$file"; do
                if [ -f "$candidate" ] && [ "$candidate" != "$dest" ]; then
                    src=$candidate
                    break
                fi
            done
            if [ -z "$src" ]; then
                echo "ERROR $file: local source not found: $BASE/$local_rel (also checked $BASE/$file, $MODS/$file, $BASE/dist/$file, $BASE/../dist/$file)" >&2
                if [ "$file" = "relicbound-1.0.0.jar" ]; then
                    echo "HINT: on a server-only clone, copy dist/relicbound-1.0.0.jar into server/ or server/mods/ before re-running sync-mods.sh" >&2
                fi
                fail=1
                continue
            fi
            cp "$src" "$tmp"
            ;;
        *)
            echo "get   $file"
            if ! curl -fL --retry 3 --connect-timeout 20 -o "$tmp" "$url"; then
                echo "ERROR $file: download failed" >&2
                rm -f "$tmp"
                fail=1
                continue
            fi
            ;;
    esac

    actual=$(sha512sum "$tmp" | awk '{print $1}')
    if [ "$actual" != "$sha512" ]; then
        echo "ERROR $file: SHA-512 mismatch (got $actual)" >&2
        rm -f "$tmp"
        fail=1
        continue
    fi

    mv "$tmp" "$dest"
    echo "done  $file"
done < "$MANIFEST"

if [ "$fail" -ne 0 ]; then
    echo "One or more mods failed verification." >&2
    exit 1
fi

# Prune only after the full manifest succeeded, so a transient download
# failure can never delete a jar that is still required.
for jar in "$MODS"/*.jar; do
    [ -e "$jar" ] || continue
    name=${jar##*/}
    if ! grep -Fqx -e "$name" "$expected"; then
        rm -f -- "$jar"
        echo "prune $name"
    fi
done

echo "Server mods are complete."

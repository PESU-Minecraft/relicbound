#!/usr/bin/env bash
#
# Compile the dev-only Relicbound playtest client bridge with plain javac.
#
# This deliberately does NOT touch Gradle (no daemon, no ./gradlew): it reuses
# the Minecraft 26.2 / Fabric Loader / Fabric API / Gson jars that Loom has
# already cached under ~/.gradle/caches.
#
# Output: build/playtest-client-bridge.jar
#
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GRADLE_CACHE="${GRADLE_CACHE:-$HOME/.gradle/caches}"
LOOM_DIR="${LOOM_DIR:-$GRADLE_CACHE/fabric-loom/26.2}"
MODULES="${MODULES_CACHE:-$GRADLE_CACHE/modules-2/files-2.1}"
OUT="$HERE/build"
CLASSES="$OUT/classes"
JAR="$OUT/playtest-client-bridge.jar"
JAVA_RELEASE="${JAVA_RELEASE:-25}"

die() { echo "ERROR: $*" >&2; exit 1; }
note() { echo "==> $*"; }

[[ -x "$(command -v javac)" ]] || die "javac not found on PATH (need a JDK 25)"
[[ -d "$HERE/src/main/java" ]] || die "missing src/main/java"
[[ -d "$HERE/src/main/resources" ]] || die "missing src/main/resources"

# ----------------------------------------------------------------------
# Locate the cached Minecraft 26.2 named/merged jar.
# ----------------------------------------------------------------------
MC_JAR=""
for candidate in \
    "$LOOM_DIR/minecraft-merged-26.2.jar" \
    "$LOOM_DIR/minecraft-merged.jar"; do
    if [[ -f "$candidate" ]]; then
        MC_JAR="$candidate"
        break
    fi
done
[[ -n "$MC_JAR" ]] || die "cached Minecraft 26.2 merged jar not found under $LOOM_DIR"

find_one() {
    local root="$1" pattern="$2"
    [[ -d "$root" ]] || return 0
    find "$root" -type f -name "$pattern" \
        ! -name '*-sources.jar' ! -name '*-javadoc.jar' \
        -print -quit 2>/dev/null
}

LOADER_JAR="$(find_one "$MODULES/net.fabricmc/fabric-loader" 'fabric-loader-*.jar')"
GSON_JAR="$(find_one "$MODULES/com.google.code.gson/gson" 'gson-*.jar')"
AUTHLIB_JAR="$(find_one "$MODULES/com.mojang/authlib" 'authlib-*.jar')"
SLF4J_JAR="$(find_one "$MODULES/org.slf4j/slf4j-api" 'slf4j-api-*.jar')"

[[ -n "$LOADER_JAR" ]] || die "cached fabric-loader jar not found"
[[ -n "$GSON_JAR" ]] || die "cached gson jar not found"
[[ -n "$AUTHLIB_JAR" ]] || die "cached authlib jar not found (needed by Fabric chat events)"
[[ -n "$SLF4J_JAR" ]] || die "cached slf4j-api jar not found"

# Every Fabric API module jar exposes its classes at the top level, so a plain
# javac compile can link ClientReceiveMessageEvents / ClientTickEvents directly.
FAPI_JARS=()
while IFS= read -r jar; do
    [[ -n "$jar" ]] && FAPI_JARS+=("$jar")
done < <(find "$MODULES/net.fabricmc.fabric-api" -type f -name '*.jar' \
    ! -name '*-sources.jar' ! -name '*-javadoc.jar' 2>/dev/null | sort)
(( ${#FAPI_JARS[@]} > 0 )) || die "no cached Fabric API jars found under $MODULES/net.fabricmc.fabric-api"

# ----------------------------------------------------------------------
# Compile
# ----------------------------------------------------------------------
CP_PARTS=("$MC_JAR" "$LOADER_JAR" "$GSON_JAR" "$AUTHLIB_JAR" "$SLF4J_JAR")

# MC signatures pull in a handful of compile-only types (brigadier,
# datafixerupper, netty buffer, jspecify/jetbrains annotations). Include the
# matching cached groups so javac can resolve every referenced symbol.
for group in com.mojang io.netty org.jspecify org.jetbrains com.google.errorprone com.google.guava \
    it.unimi.dsi org.apache.commons com.ibm.icu org.joml com.github.oshi ca.weblite \
    net.java.jinput net.java.jutils net.sf.jopt-simple org.xerial blue.endless; do
    root="$MODULES/$group"
    [[ -d "$root" ]] || continue
    while IFS= read -r jar; do
        [[ -n "$jar" ]] && CP_PARTS+=("$jar")
    done < <(find "$root" -type f -name '*.jar' \
        ! -name '*-sources.jar' ! -name '*-javadoc.jar' 2>/dev/null | sort)
done
CP_PARTS+=("${FAPI_JARS[@]}")
CP="$(IFS=:; echo "${CP_PARTS[*]}")"

mapfile -t SOURCES < <(find "$HERE/src/main/java" -type f -name '*.java' | sort)
(( ${#SOURCES[@]} > 0 )) || die "no Java sources found"

note "Cleaning $OUT"
rm -rf "$CLASSES" "$JAR"
mkdir -p "$CLASSES"

note "Compiling ${#SOURCES[@]} source file(s) with javac --release $JAVA_RELEASE"
javac --release "$JAVA_RELEASE" -encoding UTF-8 -Xlint:all,-classfile,-serial -cp "$CP" -d "$CLASSES" "${SOURCES[@]}"

note "Copying resources"
cp -R "$HERE/src/main/resources/." "$CLASSES/"

note "Packaging $JAR"
jar --create --file "$JAR" -C "$CLASSES" .

# ----------------------------------------------------------------------
# Validate the artifact
# ----------------------------------------------------------------------
JAR_LISTING="$(unzip -l "$JAR")"
grep -q 'fabric.mod.json' <<<"$JAR_LISTING" \
    || die "packaged jar does not contain fabric.mod.json"
grep -q 'com/relicbound/playtest/PlaytestClientBridgeMod.class' <<<"$JAR_LISTING" \
    || die "packaged jar does not contain PlaytestClientBridgeMod.class"

SIZE="$(du -h "$JAR" | cut -f1)"
echo
echo "OK: built $JAR ($SIZE)"
echo "    Minecraft jar : $MC_JAR"
echo "    Fabric Loader : $LOADER_JAR"
echo "    Fabric API    : ${#FAPI_JARS[@]} module jars"
echo "    Classpath     : ${#CP_PARTS[@]} entries"
echo "    Classes       : $(find "$CLASSES" -name '*.class' | wc -l | tr -d ' ')"

#!/usr/bin/env bash
# Build with a local Java-enabled IntelliJ distribution or an explicit SDK classpath.
set -euo pipefail
cd "$(dirname "$0")"
home="${1:-${IDEA_HOME:-}}"
if [ -d "$home/Contents/lib" ]; then home="$home/Contents"; fi
if [ -n "${IDEA_SDK_CP:-}" ]; then
    libs="$IDEA_SDK_CP"
elif [ -n "$home" ] && [ -d "$home/lib" ] && [ -d "$home/plugins/java/lib" ]; then
    libs="$home/lib/*:$home/lib/modules/*:$home/plugins/java/lib/*:$home/plugins/java/lib/modules/*"
else
    echo 'Usage: bash build.sh "/Applications/IntelliJ IDEA.app"' >&2
    exit 2
fi
compile() {
    if command -v javac >/dev/null; then
        javac -proc:none -source 21 -target 21 -encoding UTF-8 "$@"
    else
        java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -source 21 -target 21 -encoding UTF-8 "$@"
    fi
}
pack() {
    if command -v jar >/dev/null; then jar "$@"
    else java -m jdk.jartool/sun.tools.jar.Main "$@"; fi
}
if [ "${2:-}" = test ] && [ ! -f tests/Checks.java ]; then
    echo 'Local test source tests/Checks.java is missing.' >&2
    exit 2
fi
mkdir -p out dist
temp="$(mktemp -d "$PWD/out/build.XXXXXX")"
trap 'rm -rf "$temp"' EXIT
mkdir -p "$temp/classes" "$temp/ControllerMap/lib"
compile -cp "$libs" -d "$temp/classes" src/main/java/dev/controllermap/*.java
pack --create --file "$temp/ControllerMap/lib/controller-map.jar" -C "$temp/classes" . -C src/main/resources .
if [ "${2:-}" = test ]; then
    mkdir -p "$temp/tests" "$temp/idea/bin" "$temp/idea/log"
    touch "$temp/idea/bin/idea.properties"
    compile -cp "$temp/classes:$libs" -d "$temp/tests" tests/Checks.java
    java -Djava.awt.headless=true -Didea.home.path="$temp/idea" -Didea.config.path="$temp/idea/config" \
        -Didea.system.path="$temp/idea/system" -Didea.log.path="$temp/idea/log" \
        -cp "$temp/tests:$temp/classes:$libs" dev.controllermap.Checks
fi
(cd "$temp" && zip -q -r "$temp/plugin.zip" ControllerMap)
mv "$temp/plugin.zip" dist/ControllerMap-0.3.0.zip
echo "Built: $PWD/dist/ControllerMap-0.3.0.zip"

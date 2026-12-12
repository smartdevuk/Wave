#!/bin/sh
# Requires a JDK with the bundled HTTP server module (e.g. JDK 17 or 21).
set -eu
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
javac --release 8 -encoding UTF-8 -Xlint:-options -d "$work" \
    app/src/main/java/uk/smartdev/wave/Sonos.java tests/SonosTest.java
java -cp "$work" uk.smartdev.wave.SonosTest

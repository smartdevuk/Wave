#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
javac --release 8 -encoding UTF-8 -Xlint:-options -d "$work" \
    app/src/main/java/uk/smartdev/wave/Sonos.java tests/SonosV2Test.java
java -cp "$work" uk.smartdev.wave.SonosV2Test

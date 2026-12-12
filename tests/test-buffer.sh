#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
src=app/src/main/java/uk/smartdev/wave
javac --release 8 -encoding UTF-8 -Xlint:-options -d "$work" \
    "$src/PlexBuffer.java" tests/PlexBufferTest.java
java -cp "$work" uk.smartdev.wave.PlexBufferTest

#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
src=app/src/main/java/uk/smartdev/wave
javac --release 8 -encoding UTF-8 -Xlint:-options -d "$work" \
    "$src/Sonos.java" "$src/MusicCatalog.java" "$src/MusicBatch.java" tests/MusicBatchTest.java
java -cp "$work" uk.smartdev.wave.MusicBatchTest

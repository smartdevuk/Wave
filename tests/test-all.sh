#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
tests/test-sonos.sh
tests/test-sonos-v2.sh
tests/test-catalog.sh
tests/test-batch.sh
tests/test-quickmix.sh
tests/test-buffer.sh
tests/test-mp3.sh
javac --release 8 -encoding UTF-8 -Xlint:-options -d "$work" \
    app/src/main/java/uk/smartdev/wave/Relay.java tests/RelayTest.java \
    app/src/main/java/uk/smartdev/wave/PlexRelay.java tests/PlexRelayTest.java \
    app/src/main/java/uk/smartdev/wave/EpisodeRelay.java tests/EpisodeRelayTest.java
java -cp "$work" uk.smartdev.wave.RelayTest
java -cp "$work" uk.smartdev.wave.EpisodeRelayTest
java -cp "$work" uk.smartdev.wave.PlexRelayTest

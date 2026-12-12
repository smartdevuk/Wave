#!/bin/sh
# Needs JDK 17 or 21, FFmpeg and Python 3.
set -eu
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
javac --release 8 -Xlint:-options -d "$work" -classpath 'app/libs/*' \
    app/src/main/java/uk/smartdev/wave/Mp3.java tests/Mp3Test.java
java -cp "$work:app/libs/*" uk.smartdev.wave.Mp3Test "$work/tone.mp3"
python3 - "$work/tone.mp3" <<'PY'
import array, math, subprocess, sys

data = open(sys.argv[1], "rb").read()
assert b"Xing" not in data[:192] and b"Info" not in data[:192]
offset = 0
for i in range(593):
    offset += 626 + ((data[offset + 2] >> 1) & 1)
for start, frames in [(0, 1199), (offset, 606)]:
    decoded = subprocess.run(["ffmpeg", "-v", "error", "-xerror", "-f", "mp3",
                              "-i", "pipe:0", "-f", "s16le", "pipe:1"],
                             input=data[start:], stdout=subprocess.PIPE, check=True)
    pcm = array.array("h", decoded.stdout)
    if sys.byteorder != "little":
        pcm.byteswap()
    assert len(pcm) == frames * 1152 * 2, len(pcm)
    for ch, frequency, amplitude in [(0, 440, 20000), (1, 660, 10000)]:
        samples = pcm[2 * 44100 + ch:4 * 44100:2]
        rms = math.sqrt(sum(x*x for x in samples) / len(samples))
        crossings = sum(a < 0 <= b for a, b in zip(samples, samples[1:]))
        print("Start byte %d, channel %d: %d Hz, %.2f dBFS RMS" %
              (start, ch, crossings, 20 * math.log10(rms / 32768)))
        assert abs(frequency - crossings) <= 1
        assert 0.9 < rms * math.sqrt(2) / amplitude < 1.04
print("MP3 tests passed")
PY

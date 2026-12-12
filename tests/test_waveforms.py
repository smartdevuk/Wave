"""Run with python3 tests/test_waveforms.py. Requires FFmpeg on PATH."""
import hashlib
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
import wave

SCRIPT = Path(__file__).resolve().parents[1] / 'tools' / 'build_waveforms.py'


def write_song(path, levels):
    path.parent.mkdir(exist_ok=True, parents=True)
    with wave.open(str(path), 'wb') as stream:
        stream.setparams((2, 2, 8000, 0, 'NONE', ''))
        # One second per step. A mono downmix would cancel this signal.
        for level in levels:
            stream.writeframes(struct.pack('<hh', level, -level) * 8000)


class WaveformsTest(unittest.TestCase):
    def test_format_signal_cache_and_updates(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            folder = root / 'Café'
            song = folder / 'Mix' / 'Song + 1.wav'
            write_song(song, [0, 3200, 8000, 0])
            output = root / 'index.waveforms'
            cmd = [sys.executable, str(SCRIPT), str(folder), '--prefix', 'Café', '-o', str(output)]
            subprocess.run(cmd, check=True)
            data = output.read_bytes()
            self.assertEqual(44 + 292, len(data))
            self.assertEqual(b'WAVEAMP1' + struct.pack('>I', 1), data[:12])
            self.assertEqual(hashlib.sha256(data[44:]).digest(), data[12:44])
            self.assertEqual(hashlib.sha256('café/mix/song + 1.wav'.encode()).digest(), data[44:76])
            self.assertEqual(4000, int.from_bytes(data[76:80], 'big'))
            self.assertNotIn(b'Song', data)
            # Java's WaveformIndexTest uses this exact body as its fixture.
            self.assertEqual(bytes(64) + bytes([161])*64 + bytes([255])*64 + bytes(64), data[80:])
            result = subprocess.run(cmd, stdout=subprocess.PIPE, check=True)
            self.assertIn(b'1 cached', result.stdout)
            self.assertEqual(data, output.read_bytes())
            write_song(song, [0, 0])
            write_song(folder / 'Other' / song.name, [5000])
            subprocess.run(cmd, check=True)
            records = output.read_bytes()[44:]
            self.assertLess(records[:32], records[292:324])
            self.assertEqual(584, len(records))
            self.assertIn(struct.pack('>I', 2000) + bytes(256), records)
            self.assertIn(struct.pack('>I', 1000) + bytes([255])*256, records)


if __name__ == '__main__':
    unittest.main()

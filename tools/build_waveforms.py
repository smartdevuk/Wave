#!/usr/bin/env python3
"""Make a SoYes seek-bar index from a mounted Sonos share, using Python 3.9+ and FFmpeg.

    python3 tools/build_waveforms.py "/mnt/music" -o Wave.waveforms

For /mnt/media/music mounted under the share //server/media, pass --prefix music
if analysing just that folder. Re-run with the same output to reuse the .cache
sidecar. Only the .waveforms file is needed on Android. No audio is copied.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
from itertools import islice
import math
import os
from pathlib import Path
import shutil
import sqlite3
import struct
import subprocess
import sys
import tempfile
import unicodedata

# Big-endian WAVEAMP1: magic, u32 count, SHA-256 of the sorted record body.
# Each record: SHA-256 of the share-relative path, u32 duration ms, 256 bytes.
MAGIC = b'WAVEAMP1'
BINS = 256
LIMIT = 100_000
MAX_SECONDS = 4 * 3600
FORMATS = set('.aac .aif .aiff .alac .flac .m4a .m4b .mp3 .mp4 .ogg .opus .wav .wma'.split())
# Keep channels separate when measuring RMS. Coarse 50 ms windows avoid
# transferring entire PCM streams to Python and also work with VBR files.
RMS = 'lavfi.astats.Overall.RMS_level'
FILTER = ('aresample=8000,asetnsamples=n=400:p=0,'
          'astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none,'
          f'ametadata=mode=print:key={RMS}:file=-')


def path_id(relative):
    return sha256(unicodedata.normalize('NFC', relative.lower()).encode('utf-8')).digest()


def analyse(path):
    data = subprocess.check_output([
        'ffmpeg', '-nostdin', '-loglevel', 'error', '-threads', '1', '-filter_threads', '1',
        '-protocol_whitelist', 'file,pipe', '-i', str(path), '-map', '0:a:0',
        '-t', str(MAX_SECONDS + 1), '-af', FILTER, '-f', 'null', '-'
    ], timeout=600, stderr=subprocess.DEVNULL)
    tag = (RMS + '=').encode('ascii')
    power = [10.0 ** (min(float(s[len(tag):]), 0) / 10)
             for s in data.splitlines() if s.startswith(tag)]
    frames = len(power)
    if not 0 < frames <= MAX_SECONDS * 20:
        raise ValueError('empty, unsupported or longer than four hours')
    levels = []
    for i in range(BINS):
        start = i * frames // BINS
        end = max(start + 1, (i + 1) * frames // BINS)
        levels.append(math.sqrt(sum(power[start:end]) / (end-start)))
    reference = sorted(levels)[int(0.98 * BINS)] or max(levels) or 1.0
    bars = bytes(round(255 * math.sqrt(min(1.0, value/reference))) for value in levels)
    return struct.pack('>I', frames * 50) + bars


def songs(root, prefix):
    def fail(error):
        raise error

    for base, folders, files in os.walk(root, onerror=fail):
        folders.sort()
        for name in sorted(files):
            path = Path(base) / name
            if path.suffix.lower() not in FORMATS or path.is_symlink():
                continue
            stat = path.stat()
            key = path_id(prefix + path.relative_to(root).as_posix())
            yield path, key, stat.st_size, stat.st_mtime_ns


def write_index(output, records):
    if not records:
        raise ValueError('No usable music found. The existing index was left unchanged.')
    body = b''.join(key + records[key] for key in sorted(records))
    tmp = tempfile.NamedTemporaryFile(dir=output.parent, delete=False)
    temp = Path(tmp.name)
    try:
        with tmp as out:
            out.write(MAGIC + struct.pack('>I', len(records)) + sha256(body).digest())
            out.write(body)
        temp.replace(output)
    finally:
        temp.unlink(missing_ok=True)


def build(root, output, prefix, jobs):
    output.parent.mkdir(parents=True, exist_ok=True)
    if output.exists() and output.stat().st_size:
        with output.open('rb') as old:
            if old.read(len(MAGIC)) != MAGIC:
                raise ValueError('Refusing to replace an unrelated file.')
    stream = songs(root.resolve(), prefix)
    records = {}
    skipped = reused = 0
    cache = sqlite3.connect(str(output) + '.cache')
    try:
        cache.execute('CREATE TABLE IF NOT EXISTS amp1 (id BLOB PRIMARY KEY, size INTEGER, stamp INTEGER, levels BLOB)')
        with ThreadPoolExecutor(max_workers=jobs) as pool:
            while batch := list(islice(stream, max(8, 2*jobs))):
                tasks = []
                for path, key, size, stamp in batch:
                    if key in records:
                        raise ValueError(f'Ambiguous path after case or Unicode normalization: {path}')
                    if len(records) >= LIMIT:
                        raise ValueError(f'Limit of {LIMIT:,} songs exceeded.')
                    row = cache.execute('SELECT levels FROM amp1 WHERE id=? AND size=? AND stamp=?',
                                        (key, size, stamp)).fetchone()
                    if row and isinstance(row[0], bytes) and len(row[0]) == BINS + 4:
                        records[key] = row[0]
                        reused += 1
                    else:
                        records[key] = None
                        tasks.append((path, key, size, stamp, pool.submit(analyse, path)))
                for path, key, size, stamp, task in tasks:
                    try:
                        records[key] = task.result()
                    except (subprocess.SubprocessError, ValueError, OverflowError) as error:
                        del records[key]
                        skipped += 1
                        print(f'Skipped {path} ({type(error).__name__})', file=sys.stderr)
                        continue
                    cache.execute('INSERT OR REPLACE INTO amp1 VALUES (?,?,?,?)',
                                  (key, size, stamp, records[key]))
                cache.commit()
                print(f'\r{len(records):,} tracks, {reused:,} cached, {skipped:,} skipped', end='', flush=True)
    finally:
        cache.close()
    write_index(output, records)
    print(f'\nImport {output} in SoYes.')


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('folder', type=Path, help='The music share as a directory on this computer')
    parser.add_argument('-o', '--output', type=Path, default=Path('Wave.waveforms'))
    parser.add_argument('--prefix', default='', help='Path of the folder relative to the network share')
    parser.add_argument('--jobs', type=int, default=min(4, os.cpu_count() or 1), help='Concurrent decodes (1–16)')
    args = parser.parse_args()
    if not args.folder.is_dir() or not 1 <= args.jobs <= 16 or not shutil.which('ffmpeg'):
        parser.error('Check that the music folder is accessible, --jobs is 1–16, and FFmpeg is installed on PATH.')
    prefix = args.prefix.replace(chr(92), '/').strip('/')
    if prefix and any(part in ('', '.', '..') for part in prefix.split('/')):
        parser.error('Use a share-relative folder for --prefix.')
    try:
        build(args.folder, args.output, prefix + '/' if prefix else '', args.jobs)
    except KeyboardInterrupt:
        parser.exit(130, '\nStopped. Run again with the same output to resume.\n')
    except (OSError, sqlite3.Error, ValueError) as error:
        parser.exit(1, f'\n{error}\n')


if __name__ == '__main__':
    main()

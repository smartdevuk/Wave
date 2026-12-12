#!/usr/bin/env python3
"""Restore verified album thumbnails from the release APK or the chart's HTTPS URLs."""
import argparse
from contextlib import ExitStack
from hashlib import sha256
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'app/src/main/assets'
PICKS = ASSETS / 'picks'
APK = ROOT / 'downloads/Wave-2.10.0.apk'
MAX = 2 * 1024 * 1024
SOURCES = {
    'deezer': (r'[0-9]{1,15}', r'https://cdn-images\.dzcdn\.net/images/cover/[0-9a-f]{32}/250x250-000000-80-0-0\.jpg'),
    'spotify': (r'[A-Za-z0-9]{22}', r'https://image-cdn-(fa|ak)\.spotifycdn\.com/image/[0-9a-f]{40}'),
}


def catalog():
    names = {}
    for line in (ASSETS / 'charts/covers.tsv').read_text(encoding='utf-8').splitlines():
        _, _, provider, key, url = line.split('\t')
        if provider not in SOURCES:
            raise ValueError('Unrecognised artwork provider')
        pattern, address = SOURCES[provider]
        if not re.fullmatch(pattern, key) or not re.fullmatch(address, url):
            raise ValueError('Invalid album ID or image address')
        name = f'{provider}-{key}.jpg'
        if name in names:
            raise ValueError(f'Duplicate entry for {name}')
        names[name] = url
    hashes = {}
    for line in Path(__file__).with_name('covers.sha256').read_text(encoding='ascii').splitlines():
        digest, name = line.split()
        if name in hashes or not re.fullmatch('[0-9a-f]{64}', digest):
            raise ValueError('Invalid checksum manifest')
        hashes[name] = digest
    if len(names) != 100 or names.keys() != hashes.keys():
        raise ValueError('Expected 100 matching thumbnails and checksums')
    return {name: (names[name], hashes[name]) for name in names}


def verified(data, digest):
    return len(data) <= MAX and sha256(data).hexdigest() == digest


def bundled(archive, name, digest):
    if archive is not None:
        try:
            info = archive.getinfo('assets/picks/' + name)
            if 0 < info.file_size <= MAX:
                with archive.open(info) as source:
                    data = source.read(MAX + 1)
                if verified(data, digest):
                    return data
        except (KeyError, OSError, RuntimeError, zipfile.BadZipFile):
            pass
    return None


def download(url, digest):
    # Disable .curlrc so a local redirect or proxy option cannot change the request.
    args = ['curl', '--disable', '--proto', '=https', '--max-redirs', '0', '--silent',
            '--show-error', '--fail', '--max-time', '30', '--max-filesize', str(MAX),
            '--write-out', '%{http_code}', '--', url]
    with subprocess.Popen(args, stdout=subprocess.PIPE) as process:
        response = process.stdout.read(MAX + 4)
        if len(response) > MAX + 3:
            process.kill()
            raise ValueError('Thumbnail exceeds 2 MiB')
        if process.wait() or response[-3:] != b'200' or not verified(response[:-3], digest):
            raise ValueError(f'Failed to verify {url}')
        return response[:-3]


def restore(check):
    entries = catalog()
    missing = []
    for name, (_, digest) in entries.items():
        path = PICKS / name
        if path.is_file() and not path.is_symlink():
            with path.open('rb') as source:
                if verified(source.read(MAX + 1), digest):
                    continue
        missing.append(name)
    if not missing:
        return
    if check:
        raise ValueError(f'{len(missing)} missing or incorrect thumbnails, starting with {missing[0]}')
    if PICKS.is_symlink():
        raise ValueError('Expected a local picks directory')
    PICKS.mkdir(parents=True, exist_ok=True)
    with ExitStack() as stack:
        archive = None
        if APK.is_file():
            try:
                archive = stack.enter_context(zipfile.ZipFile(APK))
            except zipfile.BadZipFile:
                pass
        for name in missing:
            url, digest = entries[name]
            data = bundled(archive, name, digest) or download(url, digest)
            temp = tempfile.NamedTemporaryFile(dir=PICKS, delete=False)
            try:
                with temp:
                    temp.write(data)
                Path(temp.name).replace(PICKS / name)
            finally:
                Path(temp.name).unlink(missing_ok=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true', help='Offline verification only. Never write or download files.')
    try:
        restore(parser.parse_args().check)
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        parser.exit(1, f'Album artwork error: {error}\n')
    print('Verified all 100 album thumbnails.')

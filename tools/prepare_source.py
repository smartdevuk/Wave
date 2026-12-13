#!/usr/bin/env python3
"""Prepare a standalone Android build directory without an APK, JPEGs or prebuilt JARs.

Run from an extracted source ZIP or a checkout. The input is left untouched.
Python 3.9+ and the JDK 17 or 21 tools javac and jar must be on PATH.
"""
import argparse
from hashlib import sha256
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'third-party/jump3r-1.0.5-sources.jar'
DIGEST = 'bbd353fcb01d6192b7faf00939cbb4f65e31c6911de4972007af0dd9775614e9'
SOURCE_FILE = re.compile(r'de/sciss/jump3r/(?:mp3|mpg)/[A-Za-z0-9_]+\.java')


def compile_encoder(target):
    if sha256(SOURCE.read_bytes()).hexdigest() != DIGEST:
        raise ValueError('The bundled Jump3r source does not match third-party/README.md')
    with tempfile.TemporaryDirectory(prefix='soyes-encoder-') as tmp:
        scratch = Path(tmp)
        classes = scratch / 'classes'
        classes.mkdir()
        with ZipFile(SOURCE) as upstream:
            names = sorted(n for n in upstream.namelist() if SOURCE_FILE.fullmatch(n))
            if len(set(names)) != 71 or len(names) != 71:
                raise ValueError('Expected 71 Jump3r Java sources')
            for name in names:
                upstream.extract(name, scratch)
        subprocess.run(['javac', '--release', '8', '-encoding', 'UTF-8', '-d',
                        'classes', *names], cwd=scratch, check=True)
        subprocess.run(['jar', 'cf', str(target), '-C', 'classes', 'de'],
                       cwd=scratch, check=True)
        print('Recompiled the MP3 library from the 71 included Java files.')


def prepare(output):
    if output.exists():
        raise FileExistsError(f'Choose a new directory. {output} already exists.')
    if not shutil.which('javac') or not shutil.which('jar'):
        raise FileNotFoundError('Put the bin directory of JDK 17 or 21 on PATH.')
    sources = [ROOT / name for name in ('app/src', 'tests', 'third-party')]
    if any(output.is_relative_to(folder) for folder in sources):
        raise ValueError('Choose an output directory outside the source folders.')
    output.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=output.parent, prefix='soyes-build-') as tmp:
        build = Path(tmp)/'source'
        for folder in sources:
            shutil.copytree(folder, build/folder.relative_to(ROOT),
                            ignore=shutil.ignore_patterns('picks', '__pycache__', '*.pyc', '*.class'))
        # Android embeds the attribution files verbatim. Keep a Windows
        # checkout consistent with an archive extracted on Linux.
        for notice in (build/'app/src/main/assets/charts').glob('*.md'):
            notice.write_bytes(notice.read_bytes().replace(b'\r\n', b'\n'))
        for entry in ('app/build.gradle', 'build.gradle', 'gradle.properties',
                      'settings.gradle', 'build-local.sh', 'LICENSE'):
            shutil.copy2(ROOT/entry, build/entry)
        (build/'tools').mkdir()
        shutil.copy2(ROOT/'tools/build_waveforms.py', build/'tools/build_waveforms.py')
        libraries = build/'app/libs'
        libraries.mkdir()
        compile_encoder(libraries/'jump3r-1.0.5-core.jar')
        build.rename(output)
    print(f'Prepared {output}')
    print('Run gradle -PsoyesDistribution :app:assembleRelease inside that directory.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, help='A new build directory, e.g. out/source')
    prepare(parser.parse_args().output.resolve())

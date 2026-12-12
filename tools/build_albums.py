#!/usr/bin/env python3
"""Refresh the album reference. Requires Python 3, lxml and curl."""
import argparse
from datetime import datetime, timezone
from hashlib import sha256
from pathlib import Path
import subprocess
from lxml import html

SOURCE = "https://kworb.net/spotify/albums.html"
ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets/charts"


def extract(raw):
    page = html.fromstring(raw.decode("utf-8"))
    rows = page.xpath("//table[.//th[normalize-space(.)='Streams']]//tr[td]")
    if len(rows) < 100:
        raise ValueError("Chart unavailable or table changed")
    lines = []
    previous = None
    for row in rows[:100]:
        cells = row.xpath("./td")
        link, = cells[0].xpath(".//a")
        title = link.text_content().strip()
        credit = cells[0].text_content().strip()
        if not title or not credit.endswith(" - " + title):
            raise ValueError(f"Unexpected artist credit {credit!r}")
        artist = credit[:-len(title)-3].strip()
        streams = int(cells[1].text_content().strip().replace(",", ""))
        if not artist or streams <= 0 or previous is not None and streams > previous:
            raise ValueError(f"Unexpected rank {len(lines) + 1}")
        previous = streams
        lines.append((" ".join(artist.split()), " ".join(title.split())))
    if len(set(lines)) != 100:
        raise ValueError("Unexpected duplicate chart entry")
    return "".join(artist + "\t" + title + "\n" for artist, title in lines).encode("utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--html", type=Path, help="Read a previously saved chart")
    parser.add_argument("--output", type=Path, default=ASSETS)
    args = parser.parse_args()
    if args.html:
        raw = args.html.read_bytes()
        date = datetime.fromtimestamp(args.html.stat().st_mtime, tz=timezone.utc).date()
    else:
        raw = subprocess.check_output(["curl", "--fail", "--silent", "--show-error",
                                       "--max-time", "30", "--location", SOURCE])
        date = datetime.now(timezone.utc).date()
    data = extract(raw)
    notes = f"""# Album picks

This offline reference uses the first 100 entries in [Kworb’s worldwide all-time Spotify album chart]({SOURCE}), retrieved on {date} UTC. Kworb compiles these estimates independently. The snapshot includes the compilations, EPs and alternate editions that appear on that chart. Streams can contribute to multiple releases.

Each row of `albums.tsv` contains the artist and album title separated by a tab. The first row has the highest total stream count. The file contains no audio, artwork or listener information.

Wave compares these credits with albums in the local Sonos index. It groups matching editions of the same album and randomly picks up to eight. Tag differences can prevent a match. The app makes no calls to Spotify or Kworb.

Use `python3 tools/build_albums.py` from the project root to update this snapshot. The script needs Python 3, lxml and curl.

SHA-256 of the UTF-8 reference file is `{sha256(data).hexdigest()}`.
"""
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / "albums.tsv").write_bytes(data)
    (args.output / "ALBUMS.md").write_text(notes, encoding="utf-8")


if __name__ == "__main__":
    main()

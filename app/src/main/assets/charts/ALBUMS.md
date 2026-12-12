# Album picks

This offline reference uses the first 100 entries in [Kworb’s worldwide all-time Spotify album chart](https://kworb.net/spotify/albums.html), retrieved on 2026-12-12 UTC. Kworb compiles these estimates independently. The snapshot includes the compilations, EPs and alternate editions that appear on that chart. Streams can contribute to multiple releases.

Each row of `albums.tsv` contains the artist and album title separated by a tab. The first row has the highest total stream count. The file contains no audio, artwork or listener information.

Wave compares these credits with albums in the local Sonos index. It groups matching editions of the same album and randomly picks up to eight. Tag differences can prevent a match. The app makes no calls to Spotify or Kworb.

Use `python3 tools/build_albums.py` from the project root to update this snapshot. The script needs Python 3, lxml and curl.

SHA-256 of the UTF-8 reference file is `59f09935bde2030b1f37de32f70b8371caa4307eeb09724d75610eeb406dd24c`.

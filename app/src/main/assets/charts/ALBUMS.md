# Album picks

This offline reference uses the first 100 entries in [Kworb’s worldwide all-time Spotify album chart](https://kworb.net/spotify/albums.html), retrieved on 2026-12-12 UTC. Kworb compiles these estimates independently. The snapshot includes the compilations, EPs and alternate editions that appear on that chart. Streams can contribute to multiple releases.

Each row of `albums.tsv` contains the artist and album title separated by a tab. The first row has the highest total stream count. The file contains no audio, artwork or listener information.

SoYes compares these credits with albums in the local Sonos index. It groups matching editions of the same album and randomly picks up to eight. Tag differences can prevent a match. Matching requires no network calls to chart services.

The separate [cover reference](covers.tsv) lists the chart artist, title, thumbnail provider, album ID and HTTPS thumbnail URL. It includes 97 [Deezer](https://www.deezer.com/) and three [Spotify](https://open.spotify.com/) album listings. The app matches the artist and album locally, including edition aliases. For entries that share a chart slot, the exact edition takes priority.

The release APK includes one small backup thumbnail per entry, so picks also work with online artwork off. A working cover from your Sonos library takes priority. Open **Global top 100 → Sources** for provider links. All cover images belong to their respective rights holders. Before building, run `python3 tools/fetch_covers.py` to restore the verified thumbnails from the release APK or their providers.

When refreshing the chart, check each new artist and album in the provider's catalogue and update `covers.tsv`. The keys are credits, so a reordered chart keeps the same artwork. `PopularAlbumsTest` checks all 100 titles, unique HTTPS thumbnail references and edition matching.

Use `python3 tools/build_albums.py` from the project root to update this snapshot. The script needs Python 3, lxml and curl.

SHA-256 of the UTF-8 reference file is `59f09935bde2030b1f37de32f70b8371caa4307eeb09724d75610eeb406dd24c`.

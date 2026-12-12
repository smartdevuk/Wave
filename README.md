# Wave for Android

Play music and podcasts through Sonos, group rooms and control the queue from one Android app. Wave also streams eligible audio from other apps on your phone.

**[Download Wave 2.5.0 for Android](https://github.com/smartdevuk/Wave/raw/refs/heads/main/downloads/Wave-2.5.0.apk)** · [SHA-256 checksum](downloads/SHA256SUMS) · [Watch the 32-second walkthrough](media/demo.mp4?raw=1) · [User guide](GUIDE.md)

Android 10 or later. Connect to the same home network as your speakers. Already using Wave? Install the signed APK over your current version to keep your playlists, subscriptions and play counts.

<p align="center">
  <img src="media/demo.gif" width="30%" alt="Wave in motion, from choosing music to controlling playback and grouping speakers">
  <img src="media/sonos.png" width="30%" alt="Sonos playback controls with queue shuffle and nearby tracks">
  <img src="media/rooms.png" width="30%" alt="Rooms panel with group and individual volume controls">
</p>

## Play something

- **Music** — Search artists, songs and albums as you type. Tap a genre for a mix, or hold it to preview the selection. Hold tracks and albums to build playlists. Play from the beginning, shuffle, or tap any song to start there.
- **Sonos** — See up to ten tracks around the current song and tap one to jump. Open the whole queue to move or remove songs. Use **Rooms** beside the volume slider to add or remove rooms and set their levels.
- **Podcasts** — Subscribe by search, feed URL or OPML. Choose phone or Sonos playback. The phone player has chapters, speed control, bookmarks, downloads, Up next and Recent.
- **Stream** — Send eligible Android media audio to a speaker or group. Capture requires Android approval. Some apps block capture and the stream has a short delay.

<p align="center">
  <img src="media/music.png" width="30%" alt="Quick play, playlists and a five-song preview of Most played">
  <img src="media/search.png" width="30%" alt="Live matches grouped by artist, track and album">
  <img src="media/podcasts.png" width="30%" alt="Podcast playing on the phone with a queue of upcoming episodes">
</p>

[See the full ranking](media/ranking.png) · [Preview a mix](media/mix.png) · [Open a playlist](media/playlist.png) · [Ten-track preview](media/queue10.png) · [Full queue](media/queue.png) · [Stream from the phone](media/stream.png)

The screenshots and walkthrough show Wave’s Android views with simulated speakers and sample music. The walkthrough shows version 2.3. The Music and ranking screenshots show 2.4. The Sonos player and ten-track queue show 2.5.

## Find music you already own

Wave reads the music library indexed by Sonos. No Plex server or Spotify account is required. A private index on your phone lets you search during the initial scan and resume after an interruption.

**Most played** counts library tracks played through Wave. **UK hits** matches current and historical charts against your library, including 1980s and 1990s selections. **Album picks** shuffles up to eight albums you own from a snapshot of the worldwide Spotify top 100 by total streams.

Both rankings show five songs. **Play all** starts the full selection in order. **View all** opens up to 100 songs on a separate page where you can start partway through, shuffle the selection or save it. **Shuffle queue** on the Sonos player includes older tracks already in that queue.

Album picks uses the same chart on every installation. Each phone matches it against its own speakers and keeps the artwork they supply. For missing images, tap **Get covers** beside Album picks or enable **Settings & help → Online album artwork**. All 100 chart entries have a [thumbnail reference](app/src/main/assets/charts/ALBUMS.md). Wave requests matching images as you scroll and caches them on your phone.

Online artwork is optional. Chart thumbnails come from Deezer or Spotify by image ID. When a direct thumbnail is unavailable Wave can search [MusicBrainz](https://musicbrainz.org/) by artist and album name for a cover from the [Cover Art Archive](https://coverartarchive.org/).

The chart providers receive no track list or listening history. [How indexing, chart matching and storage work](GUIDE.md#music)

## Build and test

Use JDK 21, Android SDK Platform 35 and Build Tools 35.0.0. Set `ANDROID_HOME` and run the following commands on Linux.

```sh
./build-local.sh
./tests/test-all.sh
```

The local build produces `out/Wave.apk` with your own signing key. Android requires the original certificate for an in-place update. See [build instructions](GUIDE.md#building) and [Android tests](GUIDE.md#verification).

## Credits

Wave is an independent project and has no affiliation with Sonos. Local controls depend on speaker firmware and network settings.

- [Jump3r MP3 encoder, source and LGPL notices](third-party/README.md)
- [UK Top 10 data, Wikipedia contributors and CC BY-SA 4.0 attribution](app/src/main/assets/charts/SOURCES.md)
- [All-time Spotify album chart snapshot and Kworb attribution](app/src/main/assets/charts/ALBUMS.md)
- [Apple Music UK Top 100 feed](https://rss.marketingtools.apple.com/api/v2/gb/music/most-played/100/songs.json)

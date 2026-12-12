# Wave for Android

Play music and podcasts through Sonos, group rooms and control the queue from one Android app. Wave also streams eligible audio from other apps on your phone.

**[Download Wave 2.7.0 for Android](https://github.com/smartdevuk/Wave/raw/refs/heads/main/downloads/Wave-2.7.0.apk)** · [SHA-256 checksum](downloads/SHA256SUMS) · [Watch the 32-second walkthrough](media/demo.mp4?raw=1) · [User guide](GUIDE.md)

Android 10 or later. Connect to the same home network as your speakers. Already using Wave? Install the signed APK over your current version to keep your playlists, subscriptions and play counts.

<p align="center">
  <img src="media/demo.gif" width="30%" alt="Wave in motion, from choosing music to controlling playback and grouping speakers">
  <img src="media/sonos.png" width="30%" alt="Sonos waveform, playback controls, group volume and queue">
  <img src="media/rooms.png" width="30%" alt="Rooms panel with group and individual volume controls">
</p>

## Play something

- **Music** — Search artists, songs and albums as you type. Tap a genre for a mix, or hold it to preview the selection. Hold tracks and albums to build playlists. Play from the beginning, shuffle, or tap any song to start there.
- **Sonos** — Drag the wave to seek. Tap the room name to group speakers or adjust individual levels. Tap a song in the ten-track preview to play it, or hold a library song or the current cover to add it to a playlist.
- **Podcasts** — Subscribe by search, feed URL or OPML. Choose phone or Sonos playback. The phone player has chapters, speed control, bookmarks, downloads, Up next and Recent.
- **Stream** — Send eligible Android media audio to a speaker or group. Capture requires Android approval. Some apps block capture and the stream has a short delay.

<p align="center">
  <img src="media/music.png" width="30%" alt="Quick play, playlists and a five-song preview of Most played">
  <img src="media/search.png" width="30%" alt="Live matches grouped by artist, track and album">
  <img src="media/podcasts.png" width="30%" alt="Podcast playing on the phone with a queue of upcoming episodes">
</p>

[Album picks offline](media/album-picks.png) · [See the full ranking](media/ranking.png) · [Preview a mix](media/mix.png) · [Open a playlist](media/playlist.png) · [Save a song](media/save.png) · [Ten-track preview](media/queue10.png) · [Full queue](media/queue.png) · [Stream from the phone](media/stream.png)

The screenshots and walkthrough show Wave’s Android views with simulated speakers and sample music. The walkthrough shows version 2.3. The Music overview and ranking screenshots show 2.4. The Sonos player, Album picks and playlist chooser show 2.6. The queue preview is unchanged from 2.5. The music source screens show 2.7.

**[Sonos waveforms](GUIDE.md#sonos-waveforms)** use the audio in a downloaded or relayed podcast, a linked music folder or a file of measurements you can make on a computer. When Wave cannot read a track, a repeating pattern shows playback progress.

## Find music you already own

**Sonos is the default music source.** No Plex account or extra server is required. If your collection is bigger than the Sonos index, choose **Settings & help → Music source → Plex Media Server**. [Set up Plex with a shared music folder](GUIDE.md#using-plex).

Wave can browse Plex, search its tracks and build mixes from the same files your speakers can already access. The speakers play directly from the share. Changing libraries leaves your queue, group and volume alone. Separate local indexes let you search during the first scan and resume after an interruption.

<p align="center">
  <img src="media/music-source.png" width="30%" alt="Music source settings with the Sonos library selected">
  <img src="media/plex-connect.png" width="30%" alt="Connect to Plex through a browser or manually">
  <img src="media/shared-folders.png" width="30%" alt="Match a Plex folder to the existing Sonos music share">
</p>

**Most played** counts library tracks played through Wave. **UK hits** matches current and historical charts against your library, including 1980s and 1990s selections. **Album picks** shuffles up to eight albums you own from a snapshot of the worldwide Spotify top 100 by total streams.

Both rankings show five songs. **Play all** starts the full selection in order. **View all** opens up to 100 songs on a separate page where you can start partway through, shuffle the selection or save it. **Shuffle queue** on the Sonos player includes older tracks already in that queue.

**Album picks** uses your own library’s artwork first. The APK includes [all 100 backup thumbnails](app/src/main/assets/charts/ALBUMS.md), so the shelf works without internet access. Each household sees only albums from its own library.

**Online album artwork** is on by default. To fill other gaps on screen, Wave can send the artist and album name to [MusicBrainz](https://musicbrainz.org/) and fetch images from the [Cover Art Archive](https://coverartarchive.org/). You can turn this off in **Settings & help**. Wave remembers your choice across updates.

The chart providers receive no track list or listening history. [How indexing, chart matching and storage work](GUIDE.md#music)

## Build and test

Use JDK 21, Android SDK Platform 35 and Build Tools 35.0.0. Set `ANDROID_HOME` and run these commands on Linux with Python 3. The first step restores verified thumbnail assets from the release APK in this repository.

```sh
python3 tools/fetch_covers.py
./build-local.sh
./tests/test-all.sh
```

The local build produces `out/Wave.apk` with your own signing key. Android requires the original certificate for an in-place update. See [build instructions](GUIDE.md#building) and [Android tests](GUIDE.md#verification).

## Credits

Wave is an independent project with no affiliation with Sonos or Plex. Local controls depend on speaker firmware and network settings.

- [Jump3r MP3 encoder, source and LGPL notices](third-party/README.md)
- [UK Top 10 data, Wikipedia contributors and CC BY-SA 4.0 attribution](app/src/main/assets/charts/SOURCES.md)
- [All-time Spotify album chart snapshot and Kworb attribution](app/src/main/assets/charts/ALBUMS.md)
- [Apple Music UK Top 100 feed](https://rss.marketingtools.apple.com/api/v2/gb/music/most-played/100/songs.json)

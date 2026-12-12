# SoYes for Android

**Start an album in the kitchen. Add the living room. Turn down just the kitchen.** SoYes puts the song, the queue and room controls on your phone. It works with an existing Sonos system on the same home network.

**[Download SoYes 3.0.0 for Android](https://github.com/smartdevuk/Wave/raw/refs/heads/main/downloads/SoYes-3.0.0.apk)** · [SHA-256 checksums](downloads/SHA256SUMS) · [Setup and user guide](GUIDE.md)

[Windows](https://github.com/smartdevuk/SoYes) · [macOS](https://github.com/smartdevuk/SoYes-Mac) · [Linux and Chromebook](https://github.com/smartdevuk/SoYes-Linux)

<p align="center">
  <img src="media/sonos.png" width="31%" alt="Sonos player with the song artwork, waveform, volume control and queue">
  <img src="media/rooms.png" width="31%" alt="Room picker with a volume slider for each speaker">
  <img src="media/music.png" width="31%" alt="Quick Play mixes, playlists and listening history on the Music tab">
</p>

## Install or update

You’ll need Android 10 or later. Open the downloaded APK and choose **Install** on a new phone or **Update** if Wave is already installed. Use the official Sonos app to set up speakers, add music services and install firmware updates.

**Wave is now SoYes.** Version 3 brings a dark interface with mint controls, photographic Quick Play tiles and the same visual style as the desktop apps. We kept the original Android package and signing certificate so you can update directly from the published Wave builds. **Keep Wave installed** to retain playlists, podcast subscriptions, downloads, listening history and Plex settings. If Android rejects the update, [check the installation notes](GUIDE.md#install-or-update) before deleting any data.

## Pick a room and a song

1. Join your speakers’ Wi-Fi. Tap the room name on **Sonos** to choose a group or adjust an individual speaker.
2. Open **Music**. Tap a **Quick Play** mix to start up to 24 songs or hold it to preview and save the selection. You can also search by artist, track or album.
3. On **Sonos**, drag the waveform to seek, tap a song in the queue to play it or hold a library track to save it to a playlist. Open **View all** to reorder the queue.
4. [Swipe down for Android media controls](GUIDE.md#android-media-controls) to pause, skip or change group volume while using another app.

[Link your music folder or import measurements](GUIDE.md#sonos-waveforms) for a waveform drawn from the audio. A repeating pattern shows progress when SoYes can’t read the track. Sound settings include room EQ, loudness and a sleep timer. Compatible speakers also offer speech enhancement and night mode.

## Explore your library

SoYes starts with the **Sonos music library**. For a collection larger than the speakers can index, open **Settings & help → Music source** and select **Plex Media Server**.

- **[Plex at home](GUIDE.md#using-plex)** lets you browse your Plex catalogue and map its folders to a network share the speakers already know. Once tracks have finished queuing, the speakers can keep playing with the phone off.
- **[Plex at another house](GUIDE.md#remote-plex-playback)** sends music through the listener’s phone to their speakers. Keep the phone connected to the speakers’ Wi-Fi with internet access. You can lock the screen. SoYes remembers your chosen Plex Home profile, server and library and [retries after a restart](GUIDE.md#automatic-plex-reconnection).
- **[Most played and UK hits](GUIDE.md#most-played-and-uk-hits)** bring back frequently played songs and match your music with hits by decade. **Album picks** rotates up to eight albums you own from a snapshot of Spotify’s worldwide top 100.
- **[Playlists](GUIDE.md#playlists)** stay on this phone. You can copy a Sonos or Plex playlist and edit the copy without changing the original.

## Podcasts, radio and other apps

<p align="center">
  <img src="media/podcasts.png" width="31%" alt="Podcast player on Android with playback speed and Up next">
  <img src="media/stream.png" width="31%" alt="Stream controls for sending eligible phone audio to Sonos">
</p>

**[Podcasts](GUIDE.md#podcasts)** — Search by show name, paste a feed address or import subscriptions with OPML. Listen on Sonos or use the phone player for downloads, speed controls, bookmarks and chapters.

**[Radio and favourites](GUIDE.md#sonos)** — Open the Sonos tab for stations, shows and other favourites exposed by your system. Some services require their own app.

**[Stream phone audio](GUIDE.md#stream-phone-audio)** — Share eligible audio from another Android app with a room or group. Android asks for permission, some apps block capture and there’s a short delay.

## Artwork and privacy

SoYes checks your own covers first. It includes [100 fallback covers](app/src/main/assets/charts/ALBUMS.md) for Album picks. **Online album artwork** is enabled by default. For missing covers SoYes may send artist and album names to [MusicBrainz](https://musicbrainz.org/) and request images from the [Cover Art Archive](https://coverartarchive.org/). You can switch this off in **Settings & help**.

Chart matching happens on your phone. Chart providers don’t receive your track list or listening history. [Data and device access](GUIDE.md#data-and-device-access)

## Build and test

On Linux, use JDK 21, Android SDK Platform 35, Build Tools 35.0.0, Python 3, zip and FFmpeg. Set `ANDROID_HOME` to your SDK directory. The first step restores verified thumbnail assets from a release APK in this repository.

```sh
python3 tools/fetch_covers.py
./build-local.sh
./tests/test-all.sh
```

The local build produces `out/SoYes.apk` signed with your own key. Test it on a separate device or emulator if you have the published release installed. See [build instructions](GUIDE.md#building) and [Android tests](GUIDE.md#verification).

## Credits and previous releases

SoYes is independent of Sonos and Plex. Local controls depend on speaker firmware and network settings. Screenshots show simulated rooms and listening data.

- [Space Grotesk font and SIL Open Font License](app/src/main/assets/licenses/SpaceGrotesk-OFL.txt)
- [Jump3r MP3 encoder, source and LGPL notices](third-party/README.md)
- [UK Top 10 data, Wikipedia contributors and CC BY-SA 4.0 attribution](app/src/main/assets/charts/SOURCES.md)
- [All-time Spotify album chart snapshot and Kworb attribution](app/src/main/assets/charts/ALBUMS.md)
- [Apple Music UK Top 100 feed](https://rss.marketingtools.apple.com/api/v2/gb/music/most-played/100/songs.json)

The repository keeps its original name so existing links still work. [Earlier Wave APKs](downloads/) · [Wave 2.7 video with sound](https://github.com/smartdevuk/Wave/raw/refs/heads/main/media/demo.mp4) · [Wave 2.7 animation](media/demo.gif)

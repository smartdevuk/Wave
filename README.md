# SoYes for Android

[SoYes website](https://soyes.app/) · [Screenshots](https://soyes.app/#screenshots) · [All releases](https://github.com/smartdevuk/Wave/releases)

Free and open source. [MIT licence](LICENSE) for the SoYes code. No SoYes account or subscription is required.

**Start an album in the kitchen. Add the living room. Turn down just the kitchen.** SoYes puts the song, the queue and room controls on your phone. It works with an existing Sonos system on the same home network.

**[Download SoYes 3.6.0 for Android](https://github.com/smartdevuk/Wave/releases/download/v3.6.0/SoYes-3.6.0.apk)** · [SHA-256 checksums](downloads/SHA256SUMS) · [Setup and user guide](GUIDE.md)

[Windows](https://github.com/smartdevuk/SoYes) · [macOS](https://github.com/smartdevuk/SoYes-Mac) · [Linux and Chromebook](https://github.com/smartdevuk/SoYes-Linux)

<p align="center">
  <img src="media/sonos.png" width="31%" alt="Sonos player with the song artwork, waveform, volume control and queue">
  <img src="media/rooms.png" width="31%" alt="Room picker with a volume slider for each speaker">
  <img src="media/music.png" width="31%" alt="Quick Play mixes, playlists and listening history on the Music tab">
</p>

## Install or update

**Already on 3.1 through 3.5.1?** Open the signed 3.6.0 APK and choose **Update**. It keeps your settings, playlists, podcasts and history. On 3.0.0, keep your original installation. SoYes 3.6.0 uses a different app ID and signing key and runs alongside 3.0.0 with separate data. To tell the two icons apart, open **Settings & help → About SoYes** and check the version. Both apps control the same speakers, so a change to a real group or queue is shared. Close the other app before starting a stream.

You’ll need Android 10 or later. Open the downloaded APK and choose **Install** or **Update**. Use the official Sonos app to set up speakers, add music services and install firmware updates.

For future updates, install the same edition over your current copy to preserve your data. If Android rejects an update, [check the installation notes](GUIDE.md#install-or-update) before deleting any data.

Open **Settings & help → Updates** to [check for a newer version](GUIDE.md#check-for-updates). Daily checks are optional. You choose when to download and install.

## One evening with SoYes

- **You have 20 minutes.** Tap **Fit to time** beside Quick Play. Choose a genre, review the whole songs that fit, then play or save them.
- **Someone’s at the door.** Choose **Quiet for a moment**. Restore brings back the earlier levels for speakers that nobody else changed.
- **You’ve set the rooms just right.** Save a scene with individual levels, an optional Sonos favourite, EQ and a sleep timer. Check the levels before you run it.
- **Watch a film with Sonos.** Tap **Video**. Preview the picture while scrubbing, skip 10 seconds, watch full screen and [measure your speaker delay](GUIDE.md#video-sync).

<p align="center">
  <img src="media/house.png" width="31%" alt="Around the house with three groups and separate transport controls">
  <img src="media/scenes.png" width="31%" alt="Saving the living room and kitchen at different levels">
  <img src="media/video.png" width="31%" alt="Video tab with room selection, built-in timing clip and YouTube search">
</p>

Tap **Video → Try the 20s clip**. Check the speaker volume first. Adjust the picture until the chime sounds as the dot crosses the centre. The clip is included in the app.

**[Watch YouTube in SoYes](GUIDE.md#watch-youtube-in-soyes).** Choose a room and open **Video**. Search by name or paste a link, including a start time. Pick a video and choose **Measure** to match three chimes to your speakers, or **Play on** to start watching. Switch to full screen, scrub or jump ten seconds in either direction. Your YouTube picture delay is saved per room, up to seven seconds. Use **Share → SoYes** to bring in a link from YouTube or ADiOS.

**Syncing with Sonos** shows how long until the picture starts. Watch the ring count down in seconds and milliseconds after pressing Play or jumping to another scene. This works for both local files and YouTube.

**Android tablets** keep the room mixer beside your music when the window is wide enough. An iPad can use the [desktop app’s temporary browser remote](https://github.com/smartdevuk/SoYes/blob/main/GUIDE.md#listen-together).

[![SoYes in landscape with the queue on the left and a live room mixer on the right](media/tablet.png)](media/tablet.png)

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
  <img src="media/podcasts.png" width="31%" alt="Android podcast player with Jump to, skip controls and Up next">
  <img src="media/stream.png" width="31%" alt="Stream controls for sending eligible phone audio to Sonos">
</p>

**[Podcasts](GUIDE.md#podcasts)** — Search by show name, paste a feed address or import subscriptions with OPML. Playing an episode opens the controls straight away. Already partway through an episode? Choose **Start at** from its menu, or tap **Jump to** on the phone or Sonos player. Enter the time from your car or choose **Halfway**. The phone player also supports downloads, speed controls, bookmarks and chapters.

**[Radio and favourites](GUIDE.md#sonos)** — Open the Sonos tab for stations, shows and other favourites exposed by your system. Some services require their own app.

**[Stream phone audio](GUIDE.md#stream-phone-audio)** — Share eligible audio from another Android app with a room or group. Android asks for permission, some apps block capture and there’s a short delay.

## Artwork and privacy

YouTube receives submitted searches and video IDs. Thumbnails and streams load from Google’s servers. SoYes uses an unofficial, signed-out interface that can change. It needs a recorded public video with a compatible H.264 picture and AAC soundtrack. Live streams, protected videos and videos that require signing in are unavailable. Some public videos can also be unavailable on a particular connection. Only the soundtrack goes to your selected Sonos room over local HTTP. Use a trusted network.

SoYes checks your own covers first. It includes [100 fallback covers](app/src/main/assets/charts/ALBUMS.md) for Album picks. **Online album artwork** is enabled by default. For missing covers SoYes may send artist and album names to [MusicBrainz](https://musicbrainz.org/) and request images from the [Cover Art Archive](https://coverartarchive.org/). You can switch this off in **Settings & help**.

Chart matching happens on your phone. Chart providers don’t receive your track list or listening history. [Data and device access](GUIDE.md#data-and-device-access)

## Build and test

**Build from source without an old APK.** With JDK 17 or 21 and Python 3.9+, run `python3 tools/prepare_source.py out/source`. The helper recompiles the included Jump3r sources and prepares a new directory without the optional album thumbnails. It works from a Git checkout or an extracted source ZIP. [Build the standalone copy](GUIDE.md#standalone-source-build).

**Build with the same fallback covers as the release.** On Linux, use JDK 21, Android SDK Platform 35, Build Tools 35.0.0, Python 3, zip and FFmpeg. Set `ANDROID_HOME` to your SDK directory. The first step restores verified thumbnails from a release APK in this repository.

```sh
python3 tools/fetch_covers.py
SOYES_DISTRIBUTION=1 ./build-local.sh
./tests/test-all.sh
```

The local build produces `out/SoYes.apk` signed with your own key. It targets the distribution ID. Use a separate device or emulator if you already have the official release installed. See [build instructions](GUIDE.md#building) and [Android tests](GUIDE.md#verification).

## Credits

SoYes is independent of Sonos and Plex. Local controls depend on speaker firmware and network settings. Screenshots show simulated rooms and listening data.

- [Space Grotesk font and SIL Open Font License](app/src/main/assets/licenses/SpaceGrotesk-OFL.txt)
- [Jump3r MP3 encoder, source and LGPL notices](third-party/README.md)
- [UK Top 10 data, Wikipedia contributors and CC BY-SA 4.0 attribution](app/src/main/assets/charts/SOURCES.md)
- [All-time Spotify album chart snapshot and Kworb attribution](app/src/main/assets/charts/ALBUMS.md)
- [Apple Music UK Top 100 feed](https://rss.marketingtools.apple.com/api/v2/gb/music/most-played/100/songs.json)

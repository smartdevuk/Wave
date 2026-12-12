<p align="center">
  <a href="https://github.com/smartdevuk/Wave/raw/refs/heads/main/media/demo.mp4"><img src="media/demo.gif" width="100%" alt="Wave for Android. A song plays in three Sonos rooms as the listener drags the playhead along its waveform."></a>
</p>

**Wave is an everyday alternative to the Sonos app on Android.** Start an album in the kitchen, add the living room and turn down just the kitchen. When a song catches your ear, hold it in the queue to save it to a playlist. The music keeps playing.

**[Download Wave 2.10.0 for Android](https://github.com/smartdevuk/Wave/raw/refs/heads/main/downloads/Wave-2.10.0.apk)** · [32-second demo with sound](https://github.com/smartdevuk/Wave/raw/refs/heads/main/media/demo.mp4) · [User guide](GUIDE.md) · [SHA-256](downloads/SHA256SUMS)

You’ll need Android 10 or later and an existing Sonos system on the same home network. Keep the official Sonos app for setup, firmware updates and managing music services. Already using Wave? Install the signed APK over your current version to keep your playlists, subscriptions and play counts.

## One screen for the song, the rooms and the queue

<p align="center">
  <img src="media/sonos.png" width="31%" alt="Now playing with a measured waveform, group volume and the current song highlighted in the queue">
  <img src="media/rooms.png" width="31%" alt="Three rooms grouped together with separate volume sliders and a fourth room ready to join">
  <img src="media/save.png" width="31%" alt="Saving the playing song to Evening mix from the queue">
</p>

- **[Swipe down to control Sonos](GUIDE.md#android-media-controls).** Pause or resume, jump to the previous or next song and adjust the playing group’s volume without reopening Wave. The Android media card shows the track, cover, room and volume.
- **Follow the music.** Tap or drag the waveform to skip ahead. The white line marks your place.
- **Move between rooms.** Tap the room name to add or remove speakers, adjust one room or switch groups. The volume slider on the player controls the whole group.
- **Choose what’s next.** Tap a song in the [ten-track preview](media/queue10.png) to jump to it. Open the [full queue](media/queue.png) to reorder or remove tracks. Hold a library song or the current cover to save it to a Wave playlist.
- **Fine-tune the sound.** Adjust bass and treble by room or set a sleep timer. A compatible Beam also gives you speech enhancement and night mode.

The demo uses Wave 2.7’s Android interface, simulated rooms and an original instrumental, *Winding Roads*. The waveform comes from the track itself. [Link a music folder or import measurements](GUIDE.md#sonos-waveforms) to see the shape of your own songs. When Wave can’t read the audio, a repeating pattern shows playback progress.

## Pick something to play

<p align="center">
  <img src="media/music.png" width="31%" alt="Genre shortcuts, a playlist and the five most played songs">
  <img src="media/search.png" width="31%" alt="Search results for light across artists, songs and albums">
  <img src="media/podcasts.png" width="31%" alt="Phone podcast player with episode artwork, speed controls and Up next">
</p>

**Your music.** See results as you type, tap a genre to start a mix or hold it to [preview the selection](media/mix.png). [Your playlists](media/playlist.png) sit just below Quick play. Start at the beginning, shuffle or tap any song to begin there.

**Most played and UK hits.** Revisit the songs you play most in Wave or find the hits you own from the ’80s, ’90s and other eras. Both lists show five songs, with **Play all** and [View all](media/ranking.png) for up to 100. [Album picks](media/album-picks.png) shuffles up to eight albums you own from a snapshot of Spotify’s 100 most streamed albums worldwide.

**[Podcasts](GUIDE.md#podcasts).** Search for a show, paste a feed or import subscriptions with OPML. Play an episode on Sonos or listen on your phone with downloads, speed controls, bookmarks and chapters. On the [Sonos tab](GUIDE.md#sonos), play saved radio stations or open a supported podcast favourite to choose an episode.

**[Audio from other apps](GUIDE.md#stream-phone-audio).** Use [Stream](media/stream.png) to share eligible Android audio with a room or group. Android asks for permission, some apps block capture and there’s a short delay.

## Sonos by default, Plex if you want it

Wave starts with your **Sonos music library**. For larger collections, choose **Plex Media Server** under **Settings & help → Music source**.

- **[Plex at home](GUIDE.md#using-plex)** lets you browse the full Plex catalogue. Your speakers read the shared files directly, so you can close Wave once the queue is ready.
- **[Plex at another house](GUIDE.md#remote-plex-playback)** works without a local copy of the music. Choose your Plex Home profile once. Wave sends the opening audio to Sonos while the rest of the song downloads. Keep the phone on their Wi-Fi. You can lock the screen.

Wave remembers the profile, server and music library. After a reboot it [reconnects automatically](GUIDE.md#automatic-plex-reconnection), even if the server has moved to a new address. During remote playback it tries to keep the next two tracks ready for short interruptions.

[Choose a music source](media/music-source.png) · [Select a profile](media/plex-profiles.png) · [Remote playback](media/plex-remote.png) · [Match shared folders](media/shared-folders.png) · [Search large libraries](GUIDE.md#search-and-large-libraries)

## Artwork and privacy

Wave looks for covers in your library first. The app includes [100 fallback covers](app/src/main/assets/charts/ALBUMS.md) for Album picks, so those work offline. **Online album artwork** is on by default. For missing covers, Wave can send artist and album names to [MusicBrainz](https://musicbrainz.org/) and fetch images from the [Cover Art Archive](https://coverartarchive.org/). You can turn this off in **Settings & help**.

Wave matches charts on your phone. Chart providers never receive your track list or listening history. [Data and device access](GUIDE.md#data-and-device-access)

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
